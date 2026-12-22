package com.google.android.accessibility.talkback.licensing;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import com.google.android.accessibility.talkback.update.VpsDistribution;
import io.meridian.licensing.VpsConnection;
import io.meridian.licensing.VpsStore;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutorService;
import java.util.function.Consumer;
import org.json.JSONArray;
import org.json.JSONObject;

public final class AccountSession {
  static final ExecutorService WORKER = Executors.newSingleThreadExecutor();
  private static final Handler MAIN = new Handler(Looper.getMainLooper());
  private static volatile long deadline;
  private static volatile String bearer;
  private static volatile String state = "Chưa xác thực";
  private static volatile String licenseMode = "none";
  private static volatile Long expiresAtSec;
  private static volatile String inactiveReason = "";
  private static volatile long nextCheck;
  private static volatile boolean attestationSent;
  private static volatile java.util.Set<String> entitlements;
  private static volatile String activeDevice = "";
  private static final long PLUGIN_GRACE_MS = 10L * 60L * 1000L;
  private static final String KEY_VERIFIED_AT = "plugin_verified_at";
  private static final String KEY_VERIFIED_ENTS = "plugin_verified_ents";
  private static final String SYNC_FILE = "meridian_vps_session_sync.json";
  private static final long SYNC_RECHECK_MS = 1000L;
  private static final Object SYNC_LOCK = new Object();
  private static volatile long cachedSyncMtime = -1L;
  private static volatile long cachedSyncLength = -1L;
  private static volatile long lastSyncReadElapsed = -SYNC_RECHECK_MS;
  private static volatile SyncSnapshot cachedSync;

  private static final class SyncSnapshot {
    final String device;
    final String username;
    final boolean bound;
    final long verifiedAt;
    final String verifiedEnts;

    SyncSnapshot(String device, String username, boolean bound, long verifiedAt, String verifiedEnts) {
      this.device = device == null ? "" : device;
      this.username = username == null ? "" : username;
      this.bound = bound;
      this.verifiedAt = verifiedAt;
      this.verifiedEnts = verifiedEnts;
    }
  }

  private AccountSession() {}

  private static SharedPreferences prefs(Context context) {
    return context.getSharedPreferences("meridian.vps.account", Context.MODE_PRIVATE);
  }

  private static File syncFile(Context context) {
    Context app = context.getApplicationContext();
    Context target = app != null ? app : context;
    return new File(target.getFilesDir(), SYNC_FILE);
  }

  private static void writeSyncSnapshot(
      Context context, String device, String username, boolean bound, long verifiedAt, String verifiedEnts) {
    Context app = context.getApplicationContext();
    Context target = app != null ? app : context;
    if (!androidx.core.os.UserManagerCompat.isUserUnlocked(target)) return;
    synchronized (SYNC_LOCK) {
      File tmp = null;
      try {
        File dest = syncFile(target);
        File parent = dest.getParentFile();
        if (parent != null && !parent.exists()) parent.mkdirs();
        JSONObject obj = new JSONObject();
        obj.put("device", device == null ? "" : device);
        obj.put("username", username == null ? "" : username);
        obj.put("bound", bound);
        obj.put("verified_at", verifiedAt);
        if (verifiedEnts != null) obj.put("verified_ents", verifiedEnts);
        obj.put("rev", System.nanoTime());
        byte[] bytes = obj.toString().getBytes(StandardCharsets.UTF_8);
        tmp = new File(parent, SYNC_FILE + "." + android.os.Process.myPid() + "." + System.nanoTime() + ".tmp");
        try (FileOutputStream fos = new FileOutputStream(tmp)) {
          fos.write(bytes);
          fos.flush();
          try {
            fos.getFD().sync();
          } catch (Exception ignored) {
          }
        }
        if (!tmp.renameTo(dest)) {
          try (FileOutputStream fos = new FileOutputStream(dest)) {
            fos.write(bytes);
            fos.flush();
          }
          tmp.delete();
        }
        cachedSync = new SyncSnapshot(device, username, bound, verifiedAt, verifiedEnts);
        cachedSyncMtime = dest.lastModified();
        cachedSyncLength = dest.length();
        lastSyncReadElapsed = SystemClock.elapsedRealtime();
      } catch (Exception ignored) {
        if (tmp != null && tmp.exists()) tmp.delete();
      }
    }
  }

  private static SyncSnapshot readSyncSnapshot(Context context) {
    Context app = context.getApplicationContext();
    Context target = app != null ? app : context;
    if (!androidx.core.os.UserManagerCompat.isUserUnlocked(target)) return null;
    try {
      File dest = syncFile(target);
      if (!dest.isFile()) return null;
      long mtime = dest.lastModified();
      long len = dest.length();
      long nowElapsed = SystemClock.elapsedRealtime();
      SyncSnapshot current = cachedSync;
      if (current != null
          && mtime == cachedSyncMtime
          && len == cachedSyncLength
          && nowElapsed >= lastSyncReadElapsed
          && (nowElapsed - lastSyncReadElapsed) < SYNC_RECHECK_MS) {
        return current;
      }
      synchronized (SYNC_LOCK) {
        if (!dest.isFile()) return null;
        mtime = dest.lastModified();
        len = dest.length();
        nowElapsed = SystemClock.elapsedRealtime();
        current = cachedSync;
        if (current != null
            && mtime == cachedSyncMtime
            && len == cachedSyncLength
            && nowElapsed >= lastSyncReadElapsed
            && (nowElapsed - lastSyncReadElapsed) < SYNC_RECHECK_MS) {
          return current;
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[512];
        try (FileInputStream fis = new FileInputStream(dest)) {
          int n;
          while ((n = fis.read(buf)) > 0) {
            out.write(buf, 0, n);
            if (out.size() > 16384) return current;
          }
        }
        JSONObject obj = new JSONObject(new String(out.toByteArray(), StandardCharsets.UTF_8));
        String ents = obj.has("verified_ents") && !obj.isNull("verified_ents")
            ? obj.optString("verified_ents", null)
            : null;
        SyncSnapshot next = new SyncSnapshot(
            obj.optString("device", ""),
            obj.optString("username", ""),
            obj.optBoolean("bound", false),
            obj.optLong("verified_at", 0L),
            ents);
        SyncSnapshot prev = cachedSync;
        cachedSync = next;
        cachedSyncMtime = mtime;
        cachedSyncLength = len;
        lastSyncReadElapsed = nowElapsed;
        boolean deviceChanged = !activeDevice.isEmpty() && !activeDevice.equals(next.device);
        boolean snapshotChanged = prev != null
            && (!prev.device.equals(next.device) || prev.verifiedAt != next.verifiedAt || prev.bound != next.bound);
        if (next.verifiedAt <= 0L || deviceChanged) {
          bearer = null;
          deadline = 0;
          entitlements = null;
          activeDevice = "";
          nextCheck = 0;
        } else if (snapshotChanged) {
          nextCheck = 0;
        }
        return next;
      }
    } catch (Exception ignored) {
      return cachedSync;
    }
  }

  static String device(Context context) {
    SyncSnapshot snap = readSyncSnapshot(context);
    if (snap != null) return snap.device;
    return prefs(context).getString("device", "");
  }

  static String supportDevice(Context context) {
    SyncSnapshot snap = readSyncSnapshot(context);
    if (snap != null) return snap.bound ? snap.device : "";
    return prefs(context).getBoolean("bound", false) ? prefs(context).getString("device", "") : "";
  }

  static String username(Context context) {
    SyncSnapshot snap = readSyncSnapshot(context);
    if (snap != null) return snap.username;
    return prefs(context).getString("username", "");
  }

  static boolean active() { return bearer != null && SystemClock.elapsedRealtime() < deadline; }
  static boolean allowsFeature(String feature) {
    if (!active()) return false;
    java.util.Set<String> allowed = entitlements;
    if (allowed == null || feature == null || feature.isEmpty()) return true;
    return allowed.contains(feature.toLowerCase(Locale.ROOT));
  }
  static boolean allowsPlugin(Context context, String pluginId, String feature) {
    SyncSnapshot snap = readSyncSnapshot(context);
    java.util.Set<String> allowed;
    if (active()) {
      allowed = entitlements;
    } else {
      boolean bound;
      long verifiedAt;
      String raw;
      if (snap != null) {
        bound = snap.bound;
        verifiedAt = snap.verifiedAt;
        raw = snap.verifiedEnts;
      } else {
        SharedPreferences p = prefs(context);
        bound = p.getBoolean("bound", false);
        verifiedAt = p.getLong(KEY_VERIFIED_AT, 0L);
        raw = p.getString(KEY_VERIFIED_ENTS, null);
      }
      long now = System.currentTimeMillis();
      boolean withinGrace = bound
          && verifiedAt > 0L
          && now >= verifiedAt
          && (now - verifiedAt) <= PLUGIN_GRACE_MS;
      if (!withinGrace) {
        if (device(context).isEmpty()) return false;
        refresh(context);
        return false;
      }
      refresh(context);
      if (raw == null) {
        allowed = null;
      } else {
        java.util.HashSet<String> set = new java.util.HashSet<>();
        for (String part : raw.split(",")) {
          String tok = part.trim().toLowerCase(Locale.ROOT);
          if (!tok.isEmpty()) set.add(tok);
        }
        allowed = set;
      }
    }
    if (allowed == null) return true;
    if (pluginId != null && allowed.contains(pluginId.toLowerCase(Locale.ROOT))) return true;
    return feature != null && !feature.isEmpty() && allowed.contains(feature.toLowerCase(Locale.ROOT));
  }
  private static java.util.Set<String> parseEntitlements(JSONObject reply) {
    if (!reply.has("entitlements") || reply.isNull("entitlements")) return null;
    JSONArray array = reply.optJSONArray("entitlements");
    if (array == null) return null;
    java.util.HashSet<String> set = new java.util.HashSet<>();
    for (int i = 0; i < array.length(); i++) {
      String token = array.optString(i, "").trim().toLowerCase(Locale.ROOT);
      if (!token.isEmpty()) set.add(token);
    }
    return java.util.Collections.unmodifiableSet(set);
  }
  static String status() {
    if (active()) return state;
    return bearer != null ? "Phiên đã hết hạn. Hãy kiểm tra lại." : state;
  }

  static String inactiveReason(Context context) {
    if (inactiveReason != null && !inactiveReason.isEmpty()) return inactiveReason;
    return prefs(context).getString("last_inactive_reason", "");
  }

  static String licenseSummary(Context context) {
    SharedPreferences p = prefs(context);
    String mode = licenseMode;
    Long exp = expiresAtSec;
    String reason = inactiveReason;
    if ("none".equals(mode) && (reason == null || reason.isEmpty()) && p.contains("last_mode")) {
      mode = p.getString("last_mode", "none");
      long savedExp = p.getLong("last_expires_at", -1L);
      exp = savedExp >= 0 ? savedExp : null;
      reason = p.getString("last_inactive_reason", "");
    }
    if ("locked".equals(reason)) {
      return "Tài khoản đang bị khóa";
    }
    if ("device_unlinked".equals(reason)) {
      return "Thiết bị đã bị gỡ liên kết — hãy đăng nhập lại";
    }
    if ("device_trial_used".equals(reason)) {
      return "Chưa kích hoạt — máy này đã dùng lượt dùng thử trên tài khoản khác";
    }
    if ("trial_disabled".equals(reason)) {
      return "Chưa kích hoạt bản quyền (chế độ dùng thử đang tắt)";
    }
    if ("hw_attestation_required".equals(reason)) {
      return "Chưa kích hoạt — thiết bị chưa đạt xác thực dùng thử";
    }
    if ("paid".equals(mode) && exp == null) {
      return "Bản quyền vĩnh viễn";
    }
    if (("trial".equals(mode) || "paid".equals(mode)) && exp != null) {
      long nowSec = System.currentTimeMillis() / 1000L;
      long diffSec = exp - nowSec;
      String dateStr = new java.text.SimpleDateFormat("dd/MM/yyyy", Locale.getDefault())
          .format(new java.util.Date(exp * 1000L));
      String prefix = "trial".equals(mode) ? "Dùng thử" : "Trả phí";
      if (diffSec <= 0 || "expired_trial".equals(reason) || "expired_paid".equals(reason)) {
        return prefix + " — Đã hết hạn (" + dateStr + ")";
      }
      long days = Math.max(1L, (diffSec + 86399L) / 86400L);
      return prefix + " — còn " + days + " ngày (hết hạn " + dateStr + ")";
    }
    if ("expired_trial".equals(reason)) {
      return "Dùng thử — Đã hết hạn";
    }
    if ("expired_paid".equals(reason)) {
      return "Trả phí — Đã hết hạn";
    }
    if ("not_activated".equals(reason)) {
      return "Chưa kích hoạt bản quyền";
    }
    if (p.getBoolean("bound", false)) {
      return "Đã liên kết — đang chờ đồng bộ hạn dùng";
    }
    return "Chưa kích hoạt bản quyền";
  }

  static void logout(Context context) {
    Context app = context.getApplicationContext();
    bearer = null;
    deadline = 0;
    entitlements = null;
    activeDevice = "";
    licenseMode = "none";
    expiresAtSec = null;
    inactiveReason = "";
    state = "Đã đăng xuất";
    nextCheck = 0;
    attestationSent = false;
    prefs(app).edit()
        .remove("device")
        .remove("username")
        .remove("bound")
        .remove("last_mode")
        .remove("last_expires_at")
        .remove("last_inactive_reason")
        .remove(KEY_VERIFIED_AT)
        .remove(KEY_VERIFIED_ENTS)
        .apply();
    app.getSharedPreferences("meridian.role.notifications", Context.MODE_PRIVATE)
        .edit().clear().apply();
    writeSyncSnapshot(app, "", "", false, 0L, null);
    PluginLicenseVault.onVerifiedLicenseState(app, false);
  }

  static void submit(Context context, String action, String name, String password, Consumer<String> callback) {
    Context app = context.getApplicationContext();
    WORKER.execute(() -> {
      String result;
      String deviceId = "";
      try {
        if (!ApkSignatureVerifier.isOfficial(app)) throw new IOException("Bản cài đặt chưa được xác thực.");
        boolean refresh = action.equals("session");
        deviceId = device(app);
        if (refresh && deviceId.isEmpty()) throw new IOException("Hãy đăng nhập hoặc tạo tài khoản.");
        if (!refresh) VpsConnection.ensureAttestedKey();
        VpsConnection c = new VpsConnection(app);
        JSONObject data = new JSONObject();
        String challengePath = "accounts/challenge";
        if (refresh) {
          data.put("device_id", deviceId);
          challengePath = "accounts/session/challenge";
        } else {
          String androidId = Settings.Secure.getString(app.getContentResolver(), Settings.Secure.ANDROID_ID);
          if (androidId == null || !androidId.matches("[0-9a-fA-F]{1,16}")) throw new IOException("Thiếu mã thiết bị.");
          data.put("username", name).put("public_key", c.publicKey()).put("action", action)
              .put("android_id", String.format(Locale.ROOT, "%16s", androidId).replace(' ', '0'));
        }
        JSONObject challenge = c.post(challengePath, data, null);
        c.proof(data, challenge, "account-" + action);
        boolean sentAttestation = false;
        if (!refresh) {
          data.remove("action");
          data.put("password", password).put("label", Build.MODEL);
          JSONArray chain = c.attestationChain();
          if (chain != null) {
            data.put("attestation_chain", chain);
            sentAttestation = true;
          }
        } else if (!attestationSent) {
          JSONArray chain = c.attestationChain();
          if (chain != null) {
            data.put("attestation_chain", chain);
            sentAttestation = true;
          }
        }
        long started = SystemClock.elapsedRealtime();
        JSONObject reply = c.post("accounts/" + action, data, null);
        if (sentAttestation) attestationSent = true;
        VpsDistribution.verifySessionProof(reply, challenge.getString("challenge_id"));
        String assigned = java.util.UUID.fromString(reply.getString("device_id")).toString();
        if (refresh && !deviceId.equals(assigned)) throw new IOException("Thiết bị không khớp.");
        bearer = null;
        deadline = 0;
        entitlements = null;
        activeDevice = "";
        boolean isBound = reply.optBoolean("bound", "active".equals(reply.optString("state")));
        String activeUsername = refresh ? username(app) : name;
        SharedPreferences.Editor editor = prefs(app).edit().putBoolean("bound", isBound);
        if (!refresh) editor.putString("device", assigned).putString("username", name);
        if (!editor.commit())
          throw new IOException("Không lưu được thiết bị.");
        boolean isActive = "active".equals(reply.getString("state"));
        if (isActive) {
          String token = reply.getString("access_token");
          int ttl = reply.getInt("expires_in");
          if (!token.matches("[A-Za-z0-9_-]{43}") || ttl <= 0 || ttl > 120) throw new IOException("Phiên không hợp lệ.");
          java.util.Set<String> parsedEnts = parseEntitlements(reply);
          entitlements = parsedEnts;
          long verifiedNow = System.currentTimeMillis();
          String joinedEnts = parsedEnts == null ? null : android.text.TextUtils.join(",", parsedEnts);
          SharedPreferences.Editor ve = prefs(app).edit().putLong(KEY_VERIFIED_AT, verifiedNow);
          if (joinedEnts == null) ve.remove(KEY_VERIFIED_ENTS);
          else ve.putString(KEY_VERIFIED_ENTS, joinedEnts);
          ve.apply();
          if (!refresh || assigned.equals(device(app))) writeSyncSnapshot(app, assigned, activeUsername, isBound, verifiedNow, joinedEnts);
          deadline = started + ttl * 1000L;
          String m = reply.optString("mode", "paid");
          Long expSec = reply.isNull("expires_at") ? null : reply.getLong("expires_at");
          licenseMode = m;
          expiresAtSec = expSec;
          inactiveReason = "";
          SharedPreferences.Editor le = prefs(app).edit()
              .putString("last_mode", m)
              .putString("last_inactive_reason", "");
          if (expSec == null) le.putLong("last_expires_at", -1L);
          else le.putLong("last_expires_at", expSec);
          le.apply();
          state = licenseSummary(app);
          activeDevice = assigned;
          bearer = token;
        } else {
          String m = reply.optString("mode", "none");
          Long expSec = reply.isNull("expires_at") ? null : reply.getLong("expires_at");
          String reason = reply.optString("inactive_reason", "");
          if (reason.isEmpty() && expSec != null && expSec <= System.currentTimeMillis() / 1000L) {
            reason = "trial".equals(m) ? "expired_trial" : "expired_paid";
          } else if (reason.isEmpty()) {
            reason = "not_activated";
          }
          licenseMode = m;
          expiresAtSec = expSec;
          inactiveReason = reason;
          SharedPreferences.Editor le = prefs(app).edit()
              .putString("last_mode", m)
              .putString("last_inactive_reason", reason)
              .remove(KEY_VERIFIED_AT)
              .remove(KEY_VERIFIED_ENTS);
          if (expSec == null) le.putLong("last_expires_at", -1L);
          else le.putLong("last_expires_at", expSec);
          le.apply();
          if (!refresh || assigned.equals(device(app))) writeSyncSnapshot(app, assigned, activeUsername, isBound, 0L, null);
          state = licenseSummary(app);
        }
        PluginLicenseVault.onVerifiedLicenseState(app, isActive);
        result = status();
      } catch (VpsStore.AuthenticationExpired e) {
        result = action.equals("session") ? "Cần đăng nhập lại." : "Tên đăng nhập hoặc mật khẩu chưa đúng.";
        if (action.equals("session")) { bearer = null; deadline = 0; entitlements = null; activeDevice = ""; state = result; prefs(app).edit().putBoolean("bound", false).remove(KEY_VERIFIED_AT).remove(KEY_VERIFIED_ENTS).apply(); if (deviceId.equals(device(app))) writeSyncSnapshot(app, deviceId, username(app), false, 0L, null); PluginLicenseVault.onVerifiedLicenseState(app, false); }
      } catch (VpsStore.PermissionDenied e) {
        result = "Tài khoản hoặc thiết bị bị chặn.";
        if (action.equals("session")) { bearer = null; deadline = 0; entitlements = null; activeDevice = ""; state = result; prefs(app).edit().putBoolean("bound", false).remove(KEY_VERIFIED_AT).remove(KEY_VERIFIED_ENTS).apply(); if (deviceId.equals(device(app))) writeSyncSnapshot(app, deviceId, username(app), false, 0L, null); PluginLicenseVault.onVerifiedLicenseState(app, false); }
      } catch (Exception e) {
        result = e.getClass() == IOException.class && e.getMessage() != null && e.getMessage().startsWith("Máy chủ HTTPS")
            ? "Chưa cấu hình HTTPS cho máy chủ." : e.getClass() == IOException.class &&
            ("Tên đăng nhập hoặc thiết bị đã được sử dụng.".equals(e.getMessage()) ||
             "Quá nhiều yêu cầu. Hãy thử lại sau.".equals(e.getMessage())) ? e.getMessage() : "Không thể xác thực. Hãy thử lại.";
        if (!active()) { bearer = null; state = result; }
      }
      String message = result;
      if (callback != null) MAIN.post(() -> callback.accept(message));
    });
  }

  public static final class DownloadPermissionDenied extends IOException {
    DownloadPermissionDenied() { super("Tài khoản chưa có quyền tải."); }
  }

  private static final Object DISTRIBUTION_LOCK = new Object();

  public static String distributionBearer(Context context) throws IOException {
    if (Looper.myLooper() == Looper.getMainLooper()) throw new IOException("Yêu cầu tải phải chạy nền.");
    synchronized (DISTRIBUTION_LOCK) {
      return distributionBearerLocked(context);
    }
  }

  private static String distributionBearerLocked(Context context) throws IOException {
    String token = bearer;
    if (token != null && SystemClock.elapsedRealtime() + 10000L < deadline) return token;
    if (device(context).isEmpty()) throw new DownloadPermissionDenied();
    try {
      submit(context, "session", "", "", null);
      WORKER.submit(() -> {}).get(75, java.util.concurrent.TimeUnit.SECONDS);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IOException("Đã hủy xác thực.", e);
    } catch (Exception e) {
      throw new IOException("Không thể xác thực tài khoản.", e);
    }
    token = bearer;
    if (token == null || SystemClock.elapsedRealtime() >= deadline) throw new DownloadPermissionDenied();
    return token;
  }

  static synchronized void refresh(Context context) {
    if (!androidx.core.os.UserManagerCompat.isUserUnlocked(context) || device(context).isEmpty()) return;
    long now = SystemClock.elapsedRealtime();
    if (now < nextCheck) return;
    nextCheck = now + 40000L;
    submit(context, "session", "", "", null);
  }
}
