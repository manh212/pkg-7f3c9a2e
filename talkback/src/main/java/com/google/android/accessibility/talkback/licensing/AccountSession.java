package com.google.android.accessibility.talkback.licensing;

import android.content.Context;
import androidx.core.os.UserManagerCompat;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import com.google.android.accessibility.luamemory.LuaMemory;
import com.google.android.accessibility.talkback.update.VpsDistribution;
import io.meridian.licensing.VpsConnection;
import io.meridian.licensing.VpsStore;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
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
  private static final long LEASE_CHECK_INTERVAL_MS = 7L * 24L * 60L * 60L * 1000L;
  private static final long CLOCK_SKEW_TOLERANCE_MS = 2L * 60L * 1000L;
  private static final long HIGH_WATER_PERSIST_STEP_MS = 60L * 1000L;
  private static final String KEY_VERIFIED_AT = "plugin_verified_at";
  private static final String KEY_VERIFIED_ENTS = "plugin_verified_ents";
  private static final String KEY_VERIFIED_ELAPSED = "plugin_verified_elapsed";
  private static final String KEY_VERIFIED_BOOT = "plugin_verified_boot";
  private static final String KEY_HIGH_WATER_WALL = "plugin_high_water_wall";
  private static final String KEY_LEASE_MAC = "plugin_lease_mac";
  private static final String SYNC_FILE = "meridian_vps_session_sync.json";
  private static final long SYNC_RECHECK_MS = 1000L;
  private static final Object SYNC_LOCK = new Object();
  private static volatile long cachedSyncMtime = -1L;
  private static volatile long cachedSyncLength = -1L;
  private static volatile long lastSyncReadElapsed = -SYNC_RECHECK_MS;
  private static volatile SyncSnapshot cachedSync;
  private static volatile long identityEpoch;
  private static int sessionRequests;
  private static SessionIdentity pendingRecheck;
  private static SessionIdentity failedRecheckIdentity;
  private static long nextForcedRecheck;
  private static boolean recheckScheduled;

  static final class SessionIdentity {
    final String device;
    final long epoch;
    SessionIdentity(String device, long epoch) { this.device = device; this.epoch = epoch; }
    boolean same(SessionIdentity other) {
      return other != null && epoch == other.epoch && device.equals(other.device);
    }
  }

  static synchronized SessionIdentity identity(Context context) {
    return new SessionIdentity(device(context), identityEpoch);
  }

  static synchronized boolean isCurrent(Context context, SessionIdentity target) {
    return target != null && !target.device.isEmpty() && target.same(identity(context));
  }

  static boolean backgroundSuppressed(Context context) {
    return !isUserUnlocked(context) || device(context).isEmpty() || !inactiveReason(context).isEmpty();
  }

  static boolean requiresRecheck(int status, String marker, boolean legacyAccount401) {
    return ((status == 401 || status == 403) && "1".equals(marker))
        || (legacyAccount401 && status == 401);
  }

  public static synchronized boolean protectedResponse(Context context, String sentBearer,
      int status, String marker, boolean legacyAccount401) {
    if (!requiresRecheck(status, marker, legacyAccount401) || sentBearer == null
        || !sentBearer.equals(bearer)) return false;
    forceRecheck(context, identity(context));
    return true;
  }

  public static void awaitLicenseRecheck() {
    if (Looper.myLooper() == Looper.getMainLooper()) return;
    try {
      long until = SystemClock.elapsedRealtime() + 75_000L;
      do {
        long remaining = until - SystemClock.elapsedRealtime();
        if (remaining <= 0) return;
        WORKER.submit(() -> {}).get(remaining, java.util.concurrent.TimeUnit.MILLISECONDS);
        synchronized (AccountSession.class) { if (sessionRequests == 0) return; }
      } while (true);
    }
    catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    catch (Exception ignored) {}
  }

  static synchronized void forceRecheck(Context context, SessionIdentity target) {
    if (!isCurrent(context, target) || backgroundSuppressed(context)) return;
    if (sessionRequests > 0) {
      pendingRecheck = target;
      return;
    }
    if (target.same(failedRecheckIdentity) && SystemClock.elapsedRealtime() < nextForcedRecheck) {
      pendingRecheck = target;
      if (!recheckScheduled) {
        recheckScheduled = true;
        Context app = context.getApplicationContext();
        MAIN.postDelayed(() -> {
          synchronized (AccountSession.class) {
            recheckScheduled = false;
            SessionIdentity pending = pendingRecheck;
            pendingRecheck = null;
            if (pending != null && isCurrent(app, pending)) forceRecheck(app, pending);
          }
        }, nextForcedRecheck - SystemClock.elapsedRealtime());
      }
      return;
    }
    submit(context, "session", "", "", null);
  }

  private static final java.util.Map<java.net.HttpURLConnection, ProtectedRequest> PROTECTED_CONNECTIONS =
      java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());

  private static final class ProtectedRequest {
    final Context app;
    final String token;
    ProtectedRequest(Context app, String token) { this.app = app; this.token = token; }
  }

  public static void trackProtectedConnection(Context context, java.net.HttpURLConnection connection, String token) {
    if (context == null || connection == null || token == null) return;
    try {
      java.net.URL origin = new java.net.URL(VpsConnection.resolveOrigin(context));
      java.net.URL target = connection.getURL();
      if (!"https".equals(target.getProtocol()) || !origin.getHost().equalsIgnoreCase(target.getHost())
          || effectivePort(origin) != effectivePort(target)) return;
      PROTECTED_CONNECTIONS.put(connection, new ProtectedRequest(context.getApplicationContext(), token));
    } catch (Exception ignored) {}
  }

  private static int effectivePort(java.net.URL url) {
    return url.getPort() < 0 ? url.getDefaultPort() : url.getPort();
  }

  public static int protectedResponseCode(java.net.HttpURLConnection connection) throws IOException {
    int status = connection.getResponseCode();
    ProtectedRequest tracked = PROTECTED_CONNECTIONS.remove(connection);
    if (tracked != null) protectedResponse(tracked.app, tracked.token, status,
        connection.getHeaderField("X-Meridian-License-Recheck"), true);
    return status;
  }

  private static synchronized void finishSession(Context app, SessionIdentity target, boolean signedResult) {
    sessionRequests--;
    if (isCurrent(app, target)) {
      failedRecheckIdentity = signedResult ? null : target;
      nextForcedRecheck = signedResult ? 0 : SystemClock.elapsedRealtime() + 30_000L;
    }
    if (sessionRequests != 0) return;
    SessionIdentity pending = pendingRecheck;
    pendingRecheck = null;
    if (pending != null && isCurrent(app, pending) && !backgroundSuppressed(app)) {
      forceRecheck(app, pending);
    }
  }

  private static final java.util.concurrent.CopyOnWriteArrayList<Consumer<Boolean>> LICENSE_LISTENERS =
      new java.util.concurrent.CopyOnWriteArrayList<>();

  static void addLicenseListener(Consumer<Boolean> listener) { LICENSE_LISTENERS.addIfAbsent(listener); }
  static void removeLicenseListener(Consumer<Boolean> listener) { LICENSE_LISTENERS.remove(listener); }

  private static void notifyAccountState(Context app, boolean valid) {
    SessionIdentity target = identity(app);
    MAIN.post(() -> {
      LicenseWatchClient.accountStateChanged(app);
      InboxPushClient.accountStateChanged(app);
      if (target.same(identity(app))) {
        for (Consumer<Boolean> listener : LICENSE_LISTENERS) {
          try { listener.accept(valid); } catch (RuntimeException ignored) {}
        }
      }
    });
  }

  private static String computeSnapshotMac(
      String device,
      String mode,
      long expiresAtMs,
      boolean bound,
      String verifiedEnts,
      long verifiedAt,
      long verifiedElapsedMs,
      long highWaterWallMs,
      int bootCount) {
    if (!LuaMemory.INSTANCE.isAvailable()) return "";
    try {
      String canonical =
          (device == null ? "" : device)
              + "|" + (mode == null ? "none" : mode)
              + "|" + expiresAtMs
              + "|" + (bound ? "1" : "0")
              + "|" + (verifiedEnts == null ? "*" : verifiedEnts);
      byte[] hash = MessageDigest.getInstance("SHA-256").digest(canonical.getBytes(StandardCharsets.UTF_8));
      StringBuilder hex = new StringBuilder(64);
      for (byte b : hash) {
        hex.append(String.format(Locale.ROOT, "%02x", b));
      }
      return LuaMemory.computeLeaseMac(hex.toString(), verifiedAt, verifiedElapsedMs, highWaterWallMs, bootCount);
    } catch (Exception ignored) {
      return "";
    }
  }

  private static boolean verifySnapshotMac(
      String storedMac,
      String device,
      String mode,
      long expiresAtMs,
      boolean bound,
      String verifiedEnts,
      long verifiedAt,
      long verifiedElapsedMs,
      long highWaterWallMs,
      int bootCount) {
    if (!LuaMemory.INSTANCE.isAvailable()) return true;
    if (storedMac == null || storedMac.length() != 64) return false;
    String expected = computeSnapshotMac(
        device, mode, expiresAtMs, bound, verifiedEnts,
        verifiedAt, verifiedElapsedMs, highWaterWallMs, bootCount);
    if (expected.length() != 64) return false;
    return MessageDigest.isEqual(
        storedMac.getBytes(StandardCharsets.UTF_8),
        expected.getBytes(StandardCharsets.UTF_8));
  }

  private static final class SyncSnapshot {
    final String device;
    final String username;
    final String mode;
    final boolean bound;
    final long verifiedAt;
    final String verifiedEnts;
    final long expiresAtMs;
    final long verifiedElapsedMs;
    final int bootCount;
    final long highWaterWallMs;
    final String leaseMac;

    SyncSnapshot(
        String device,
        String username,
        String mode,
        boolean bound,
        long verifiedAt,
        String verifiedEnts,
        long expiresAtMs,
        long verifiedElapsedMs,
        int bootCount,
        long highWaterWallMs,
        String leaseMac) {
      this.device = device == null ? "" : device;
      this.username = username == null ? "" : username;
      this.mode = mode == null ? "none" : mode;
      this.bound = bound;
      this.verifiedAt = verifiedAt;
      this.verifiedEnts = verifiedEnts;
      this.expiresAtMs = expiresAtMs;
      this.verifiedElapsedMs = verifiedElapsedMs;
      this.bootCount = bootCount;
      this.highWaterWallMs = highWaterWallMs;
      this.leaseMac = leaseMac == null ? "" : leaseMac;
    }
  }

  private AccountSession() {}

  private static boolean isUserUnlocked(Context context) {
    if (context == null) return false;
    Context app = context.getApplicationContext();
    return androidx.core.os.UserManagerCompat.isUserUnlocked(app != null ? app : context);
  }

  private static SharedPreferences prefs(Context context) {
    return context.getSharedPreferences("meridian.vps.account", Context.MODE_PRIVATE);
  }

  private static File syncFile(Context context) {
    Context app = context.getApplicationContext();
    Context target = app != null ? app : context;
    return new File(target.getFilesDir(), SYNC_FILE);
  }

  private static int currentBootCount(Context context) {
    try {
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
        return Settings.Global.getInt(context.getContentResolver(), Settings.Global.BOOT_COUNT, -1);
      }
    } catch (Exception ignored) {
    }
    return -1;
  }

  private static void writeSyncSnapshot(
      Context context,
      String device,
      String username,
      String mode,
      boolean bound,
      long verifiedAt,
      String verifiedEnts,
      long expiresAtMs,
      long verifiedElapsedMs,
      int bootCount,
      long highWaterWallMs) {
    Context app = context.getApplicationContext();
    Context target = app != null ? app : context;
    if (!androidx.core.os.UserManagerCompat.isUserUnlocked(target)) return;
    synchronized (SYNC_LOCK) {
      File tmp = null;
      try {
        long prevHigh = cachedSync != null ? cachedSync.highWaterWallMs : prefs(target).getLong(KEY_HIGH_WATER_WALL, 0L);
        long monotonicHigh = Math.max(prevHigh, Math.max(highWaterWallMs, verifiedAt));
        String leaseMac = verifiedAt > 0L
            ? computeSnapshotMac(device, mode, expiresAtMs, bound, verifiedEnts, verifiedAt, verifiedElapsedMs, monotonicHigh, bootCount)
            : "";
        File dest = syncFile(target);
        File parent = dest.getParentFile();
        if (parent != null && !parent.exists()) parent.mkdirs();
        JSONObject obj = new JSONObject();
        obj.put("device", device == null ? "" : device);
        obj.put("username", username == null ? "" : username);
        obj.put("mode", mode == null ? "none" : mode);
        obj.put("bound", bound);
        obj.put("verified_at", verifiedAt);
        if (verifiedEnts != null) obj.put("verified_ents", verifiedEnts);
        obj.put("expires_at_ms", expiresAtMs);
        obj.put("verified_elapsed_ms", verifiedElapsedMs);
        obj.put("boot_count", bootCount);
        obj.put("high_water_wall_ms", monotonicHigh);
        if (!leaseMac.isEmpty()) obj.put("lease_mac", leaseMac);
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
        cachedSync = new SyncSnapshot(
            device, username, mode, bound, verifiedAt, verifiedEnts,
            expiresAtMs, verifiedElapsedMs, bootCount, monotonicHigh, leaseMac);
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
            obj.optString("mode", "none"),
            obj.optBoolean("bound", false),
            obj.optLong("verified_at", 0L),
            ents,
            obj.optLong("expires_at_ms", -1L),
            obj.optLong("verified_elapsed_ms", -1L),
            obj.optInt("boot_count", -1),
            obj.optLong("high_water_wall_ms", 0L),
            obj.optString("lease_mac", ""));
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
    if (!isUserUnlocked(context)) return "";
    SyncSnapshot snap = readSyncSnapshot(context);
    if (snap != null) return snap.device;
    try {
      return prefs(context).getString("device", "");
    } catch (IllegalStateException locked) {
      return "";
    }
  }

  static String supportDevice(Context context) {
    if (!isUserUnlocked(context)) return "";
    SyncSnapshot snap = readSyncSnapshot(context);
    if (snap != null) return snap.bound ? snap.device : "";
    try {
      SharedPreferences p = prefs(context);
      return p.getBoolean("bound", false) ? p.getString("device", "") : "";
    } catch (IllegalStateException locked) {
      return "";
    }
  }

  static String username(Context context) {
    if (!isUserUnlocked(context)) return "";
    SyncSnapshot snap = readSyncSnapshot(context);
    if (snap != null) return snap.username;
    try {
      return prefs(context).getString("username", "");
    } catch (IllegalStateException locked) {
      return "";
    }
  }

  public static String currentUsername(Context context) {
    if (context == null) return "";
    String name = username(context);
    return name == null ? "" : name.trim();
  }

  static boolean active() { return bearer != null && SystemClock.elapsedRealtime() < deadline; }
  static boolean hasValidLicense(Context context) {
    return evaluateLease(context, null, null);
  }

  static boolean allowsFeature(Context context, String feature) {
    return evaluateLease(context, null, feature);
  }

  static boolean allowsFeature(String feature) {
    if (!active()) return false;
    java.util.Set<String> allowed = entitlements;
    if (allowed == null || feature == null || feature.isEmpty()) return true;
    return allowed.contains(feature.toLowerCase(Locale.ROOT));
  }

  static boolean allowsPlugin(Context context, String pluginId, String feature) {
    return evaluateLease(context, pluginId, feature);
  }

  private static boolean evaluateLease(Context context, String pluginId, String feature) {
    if (!isUserUnlocked(context)) return false;
    SyncSnapshot snap = readSyncSnapshot(context);
    SharedPreferences p;
    try {
      p = prefs(context);
    } catch (IllegalStateException locked) {
      return false;
    }
    long nowWall = System.currentTimeMillis();
    long nowElapsed = SystemClock.elapsedRealtime();
    int curBoot = currentBootCount(context);

    String mode;
    boolean bound;
    long verifiedAt;
    String raw;
    long expiresAtMs;
    long verifiedElapsedMs;
    int savedBoot;
    long highWaterWallMs;
    String macDevice;
    long macHighWater;
    String storedMac;
    if (snap != null) {
      mode = snap.mode;
      bound = snap.bound;
      verifiedAt = snap.verifiedAt;
      raw = snap.verifiedEnts;
      expiresAtMs = snap.expiresAtMs;
      verifiedElapsedMs = snap.verifiedElapsedMs;
      savedBoot = snap.bootCount;
      macHighWater = snap.highWaterWallMs;
      highWaterWallMs = Math.max(snap.highWaterWallMs, p.getLong(KEY_HIGH_WATER_WALL, 0L));
      macDevice = snap.device;
      storedMac = snap.leaseMac;
    } else {
      mode = p.getString("last_mode", "none");
      bound = p.getBoolean("bound", false);
      verifiedAt = p.getLong(KEY_VERIFIED_AT, 0L);
      raw = p.getString(KEY_VERIFIED_ENTS, null);
      long savedExpSec = p.getLong("last_expires_at", -1L);
      expiresAtMs = savedExpSec > 0L ? savedExpSec * 1000L : -1L;
      verifiedElapsedMs = p.getLong(KEY_VERIFIED_ELAPSED, -1L);
      savedBoot = p.getInt(KEY_VERIFIED_BOOT, -1);
      macHighWater = p.getLong(KEY_HIGH_WATER_WALL, 0L);
      highWaterWallMs = macHighWater;
      macDevice = p.getString("device", "");
      storedMac = p.getString(KEY_LEASE_MAC, "");
    }

    if (!active() && verifiedAt > 0L && !verifySnapshotMac(
        storedMac, macDevice, mode, expiresAtMs, bound, raw,
        verifiedAt, verifiedElapsedMs, macHighWater, savedBoot)) {
      return false;
    }

    boolean isPermanent = "paid".equals(mode) && expiresAtMs <= 0L;

    // Compute tamper-resistant effective wall time (same-boot monotonic + cross-reboot high-water mark).
    long effectiveNowMs = nowWall;
    boolean sameBootMonotonic =
        verifiedAt > 0L
            && savedBoot >= 0
            && curBoot == savedBoot
            && verifiedElapsedMs >= 0L
            && nowElapsed >= verifiedElapsedMs;
    boolean clockRolledBack = false;
    if (verifiedAt > 0L) {
      if (sameBootMonotonic) {
        long monotonicWallMs = verifiedAt + (nowElapsed - verifiedElapsedMs);
        effectiveNowMs = Math.max(effectiveNowMs, monotonicWallMs);
      } else {
        if (nowWall + CLOCK_SKEW_TOLERANCE_MS < verifiedAt) {
          clockRolledBack = true;
        }
        if (highWaterWallMs > 0L && nowWall + CLOCK_SKEW_TOLERANCE_MS < highWaterWallMs) {
          clockRolledBack = true;
        }
      }
      effectiveNowMs = Math.max(effectiveNowMs, Math.max(verifiedAt, highWaterWallMs));
    }

    // Exact license expiry cutoff for time-limited plans (works even completely offline).
    if (expiresAtMs > 0L && effectiveNowMs >= expiresAtMs) {
      bearer = null;
      deadline = 0;
      entitlements = null;
      activeDevice = "";
      Context app = context.getApplicationContext();
      Context target = app != null ? app : context;
      if (verifiedAt > 0L) {
        prefs(target).edit()
            .remove(KEY_VERIFIED_AT)
            .remove(KEY_VERIFIED_ENTS)
            .remove(KEY_LEASE_MAC)
            .putLong(KEY_HIGH_WATER_WALL, Math.max(highWaterWallMs, effectiveNowMs))
            .apply();
        writeSyncSnapshot(
            target, device(target), username(target), mode, bound, 0L, null,
            expiresAtMs, verifiedElapsedMs, savedBoot, Math.max(highWaterWallMs, effectiveNowMs));
        PluginLicenseVault.onVerifiedLicenseState(target, false);
      }
      refresh(context);
      return false;
    }

    java.util.Set<String> allowed;
    if (active()) {
      allowed = entitlements;
    } else if (isPermanent && bound && verifiedAt > 0L) {
      // Permanent licenses are exempt from offline periodic expiry checks.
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
    } else {
      boolean withinWeek = bound
          && !clockRolledBack
          && verifiedAt > 0L
          && effectiveNowMs >= verifiedAt
          && (effectiveNowMs - verifiedAt) <= LEASE_CHECK_INTERVAL_MS;
      if (!withinWeek) {
        if (device(context).isEmpty()) return false;
        refresh(context);
        return false;
      }
      // Advance persistent monotonic high-water mark so rebooting + setting date backward is caught offline.
      if (effectiveNowMs > highWaterWallMs + HIGH_WATER_PERSIST_STEP_MS) {
        Context app = context.getApplicationContext();
        Context target = app != null ? app : context;
        String newMac = computeSnapshotMac(
            macDevice, mode, expiresAtMs, bound, raw,
            verifiedAt, verifiedElapsedMs, effectiveNowMs, savedBoot);
        SharedPreferences.Editor hwEdit = prefs(target).edit()
            .putLong(KEY_HIGH_WATER_WALL, effectiveNowMs);
        if (!newMac.isEmpty()) hwEdit.putString(KEY_LEASE_MAC, newMac);
        hwEdit.apply();
        if (snap != null) {
          writeSyncSnapshot(
              target, snap.device, snap.username, snap.mode, snap.bound, snap.verifiedAt, snap.verifiedEnts,
              snap.expiresAtMs, snap.verifiedElapsedMs, snap.bootCount, effectiveNowMs);
        }
      }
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
    boolean hasPlugin = pluginId != null && !pluginId.isEmpty();
    boolean hasFeature = feature != null && !feature.isEmpty();
    if (!hasPlugin && !hasFeature) return true;
    if (hasPlugin) {
      String pid = pluginId.toLowerCase(Locale.ROOT);
      if (allowed.contains(pid)) return true;
      String inferred = inferredPluginFeature(pid);
      if (inferred != null && allowed.contains(inferred)) return true;
    }
    return hasFeature && allowed.contains(feature.toLowerCase(Locale.ROOT));
  }

  private static String inferredPluginFeature(String pid) {
    if ("offline_ocr".equals(pid)) return "ocr";
    if ("offline_dictation".equals(pid)) return "dictation";
    if ("offline_translation".equals(pid)) return "translation";
    if ("local_llm".equals(pid)) return "ai";
    if (pid.startsWith("a11y_")) return "scripts";
    return null;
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
  static String status() { return state; }

  static String inactiveReason(Context context) {
    if (inactiveReason != null && !inactiveReason.isEmpty()) return inactiveReason;
    if (!isUserUnlocked(context)) return "";
    try {
      return prefs(context).getString("last_inactive_reason", "");
    } catch (IllegalStateException locked) {
      return "";
    }
  }

  static boolean needsSignIn(Context context) {
    String reason = inactiveReason(context);
    return "device_unlinked".equals(reason) || "sign_in_required".equals(reason);
  }

  static String licenseSummary(Context context) {
    if (!isUserUnlocked(context)) return "Chưa mở khóa thiết bị";
    SharedPreferences p;
    try {
      p = prefs(context);
    } catch (IllegalStateException locked) {
      return "Chưa mở khóa thiết bị";
    }
    String mode = licenseMode;
    Long exp = expiresAtSec;
    String reason = inactiveReason;
    if ("none".equals(mode) && (reason == null || reason.isEmpty()) && p.contains("last_mode")) {
      mode = p.getString("last_mode", "none");
      long savedExp = p.getLong("last_expires_at", -1L);
      exp = savedExp >= 0 ? savedExp : null;
      reason = p.getString("last_inactive_reason", "");
    }
    if ("revoked".equals(reason)) return "Đã thu hồi bản quyền";
    if ("sign_in_required".equals(reason)) return "Cần đăng nhập lại";
    if ("access_denied".equals(reason)) return "Máy chủ từ chối xác thực";
    if ("locked".equals(reason)) {
      return "Tài khoản đang bị khóa";
    }
    if ("device_blocked".equals(reason)) {
      return "Thiết bị này đã bị chặn truy cập";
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

  static String connectionFailure(Throwable error) {
    if (error instanceof java.net.SocketTimeoutException) return "Máy chủ phản hồi quá chậm. Hãy thử lại.";
    if (error instanceof java.net.UnknownHostException || error instanceof java.net.SocketException) {
      return "Mất kết nối với máy chủ. Hãy kiểm tra mạng.";
    }
    if (error instanceof javax.net.ssl.SSLException) return "Không xác minh được kết nối bảo mật.";
    return "Chưa xác minh được phiên trực tuyến. Hãy thử lại.";
  }

  static synchronized void logout(Context context) {
    Context app = context.getApplicationContext();
    identityEpoch++;
    pendingRecheck = null;
    bearer = null;
    deadline = 0;
    entitlements = null;
    activeDevice = "";
    licenseMode = "none";
    expiresAtSec = null;
    inactiveReason = "";
    lastSubmitNetworkError = false;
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
        .remove(KEY_LEASE_MAC)
        .apply();
    app.getSharedPreferences("meridian.role.notifications", Context.MODE_PRIVATE)
        .edit().clear().apply();
    long highWater = prefs(app).getLong(KEY_HIGH_WATER_WALL, 0L);
    writeSyncSnapshot(app, "", "", "none", false, 0L, null, -1L, -1L, -1, highWater);
    PluginLicenseVault.onVerifiedLicenseState(app, false);
    com.google.android.accessibility.talkback.update.Updater.clearDeveloperAccess(app);
    notifyAccountState(app, false);
  }

  static synchronized void submit(Context context, String action, String name, String password, Consumer<String> callback) {
    Context app = context.getApplicationContext();
    final boolean refreshRequest = "session".equals(action);
    if (!refreshRequest) {
      identityEpoch++;
      pendingRecheck = null;
    }
    final SessionIdentity target = identity(app);
    if (refreshRequest) sessionRequests++;
    WORKER.execute(() -> {
      String result;
      boolean signedResult = false;
      String deviceId = target.device;
      try {
        if (!ApkSignatureVerifier.isOfficial(app)) throw new IOException("Bản cài đặt chưa được xác thực.");
        boolean refresh = refreshRequest;
        if (refresh && !isCurrent(app, target)) throw new StaleSession();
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
        VpsDistribution.verifySessionProof(reply, challenge.getString("challenge_id"));
        synchronized (AccountSession.class) {
        if (target.epoch != identityEpoch || (refresh && !isCurrent(app, target))) throw new StaleSession();
        if (sentAttestation) attestationSent = true;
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
        if (!refresh) {
          com.google.android.accessibility.talkback.update.Updater.clearDeveloperAccess(app);
        }
        boolean isActive = "active".equals(reply.getString("state"));
        if (isActive) {
          String token = reply.getString("access_token");
          int ttl = reply.getInt("expires_in");
          if (!token.matches("[A-Za-z0-9_-]{43}") || ttl <= 0 || ttl > 3600) throw new IOException("Phiên không hợp lệ.");
          java.util.Set<String> parsedEnts = parseEntitlements(reply);
          entitlements = parsedEnts;
          String m = reply.optString("mode", "paid");
          Long expSec = reply.isNull("expires_at") ? null : reply.getLong("expires_at");
          long expMs = expSec == null ? -1L : expSec * 1000L;
          long serverSec = reply.optLong("server_time", 0L);
          long verifiedNow = serverSec > 1700000000L ? serverSec * 1000L : System.currentTimeMillis();
          long verifiedElapsed = SystemClock.elapsedRealtime();
          int bootCount = currentBootCount(app);
          long highWater = Math.max(prefs(app).getLong(KEY_HIGH_WATER_WALL, 0L), verifiedNow);
          String joinedEnts = parsedEnts == null ? null : android.text.TextUtils.join(",", parsedEnts);
          String leaseMac = computeSnapshotMac(
              assigned, m, expMs, isBound, joinedEnts,
              verifiedNow, verifiedElapsed, highWater, bootCount);
          SharedPreferences.Editor ve = prefs(app).edit()
              .putLong(KEY_VERIFIED_AT, verifiedNow)
              .putLong(KEY_VERIFIED_ELAPSED, verifiedElapsed)
              .putInt(KEY_VERIFIED_BOOT, bootCount)
              .putLong(KEY_HIGH_WATER_WALL, highWater)
              .putString("last_mode", m)
              .putString("last_inactive_reason", "");
          if (expSec == null) ve.putLong("last_expires_at", -1L);
          else ve.putLong("last_expires_at", expSec);
          if (joinedEnts == null) ve.remove(KEY_VERIFIED_ENTS);
          else ve.putString(KEY_VERIFIED_ENTS, joinedEnts);
          if (leaseMac.isEmpty()) ve.remove(KEY_LEASE_MAC);
          else ve.putString(KEY_LEASE_MAC, leaseMac);
          ve.apply();
          if (!refresh || assigned.equals(device(app))) {
            writeSyncSnapshot(
                app, assigned, activeUsername, m, isBound, verifiedNow, joinedEnts,
                expMs, verifiedElapsed, bootCount, highWater);
          }
          deadline = started + ttl * 1000L;
          licenseMode = m;
          expiresAtSec = expSec;
          inactiveReason = "";
          state = licenseSummary(app);
          activeDevice = assigned;
          bearer = token;
        } else {
          com.google.android.accessibility.talkback.update.Updater.clearDeveloperAccess(app);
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
              .remove(KEY_VERIFIED_ENTS)
              .remove(KEY_LEASE_MAC);
          if (expSec == null) le.putLong("last_expires_at", -1L);
          else le.putLong("last_expires_at", expSec);
          le.apply();
          long expMs = expSec == null ? -1L : expSec * 1000L;
          long serverSec = reply.optLong("server_time", 0L);
          long highWater = Math.max(prefs(app).getLong(KEY_HIGH_WATER_WALL, 0L), serverSec > 1700000000L ? serverSec * 1000L : System.currentTimeMillis());
          if (!refresh || assigned.equals(device(app))) {
            writeSyncSnapshot(app, assigned, activeUsername, m, isBound, 0L, null, expMs, -1L, -1, highWater);
          }
          state = licenseSummary(app);
        }
        signedResult = true;
        PluginLicenseVault.onVerifiedLicenseState(app, isActive);
        lastSubmitNetworkError = false;
        result = status();
        notifyAccountState(app, isActive);
        }
      } catch (StaleSession ignored) {
        result = "Tài khoản đã thay đổi.";
      } catch (VpsStore.AuthenticationExpired e) {
        if (target.epoch == identityEpoch) lastSubmitNetworkError = refreshRequest;
        result = refreshRequest ? "Chưa xác minh được tài khoản. Hãy thử lại." : "Tên đăng nhập hoặc mật khẩu chưa đúng.";
        if (refreshRequest && isCurrent(app, target) && !active()) state = result;
      } catch (VpsStore.PermissionDenied e) {
        if (target.epoch == identityEpoch) lastSubmitNetworkError = refreshRequest;
        result = "Máy chủ từ chối xác thực.";
        if (refreshRequest && isCurrent(app, target) && !active()) state = result;
      } catch (Exception e) {
        if (target.epoch == identityEpoch) lastSubmitNetworkError = true;
        result = e.getClass() == IOException.class && e.getMessage() != null && e.getMessage().startsWith("Máy chủ HTTPS")
            ? "Chưa cấu hình HTTPS cho máy chủ." : e.getClass() == IOException.class &&
            ("Tên đăng nhập hoặc thiết bị đã được sử dụng.".equals(e.getMessage()) ||
             "Quá nhiều yêu cầu. Hãy thử lại sau.".equals(e.getMessage())) ? e.getMessage() : connectionFailure(e);
        if ((!refreshRequest || isCurrent(app, target)) && !active()) { bearer = null; state = result; }
      } finally {
        if (refreshRequest) finishSession(app, target, signedResult);
      }
      String message = result;
      if (callback != null) MAIN.post(() -> callback.accept(message));
    });
  }

  private static final class StaleSession extends IOException {}

  private static volatile boolean lastSubmitNetworkError = false;

  public static final class DownloadPermissionDenied extends IOException {
    DownloadPermissionDenied() { super("Tài khoản chưa có quyền tải."); }
  }

  private static final Object DISTRIBUTION_LOCK = new Object();


  public static boolean isCachedDeveloper(Context context) {
    if (context == null) return false;
    Context app = context.getApplicationContext();
    if (!UserManagerCompat.isUserUnlocked(app)) return false;
    try {
      SharedPreferences p = app.getSharedPreferences("meridian.role.notifications", Context.MODE_PRIVATE);
      if (p.getBoolean("is_developer", false)) return true;
      String roleState = p.getString("role_state", "");
      return roleState.startsWith("developer:")
          || roleState.startsWith("owner:")
          || roleState.startsWith("admin:");
    } catch (IllegalStateException ignored) {
      return false;
    }
  }

  public static void setCachedDeveloper(Context context, boolean value) {
    if (context == null) return;
    Context app = context.getApplicationContext();
    if (!UserManagerCompat.isUserUnlocked(app)) return;
    try {
      app.getSharedPreferences("meridian.role.notifications", Context.MODE_PRIVATE)
          .edit()
          .putBoolean("is_developer", value)
          .apply();
    } catch (IllegalStateException ignored) {
    }
  }

  public static void checkDeveloperAsync(Context context, Consumer<Boolean> callback) {
    if (context == null || callback == null) return;
    Context app = context.getApplicationContext();
    WORKER.execute(() -> {
      boolean dev = isCachedDeveloper(app);
      try {
        boolean owner = new ForumCommunityService(app).isOwner();
        boolean supportStaff = false;
        if (!owner) {
          try {
            io.meridian.licensing.VpsStore support = Enrollment.support(app);
            supportStaff = support.get("supportStaff/" + support.uid()).optBoolean("enabled", false);
          } catch (Exception ignored) {}
        }
        dev = owner || supportStaff;
        setCachedDeveloper(app, dev);
      } catch (Exception ignored) {
      }
      callback.accept(dev);
    });
  }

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
    lastSubmitNetworkError = false;
    try {
      synchronized (AccountSession.class) {
        if (sessionRequests == 0) submit(context, "session", "", "", null);
      }
      WORKER.submit(() -> {}).get(75, java.util.concurrent.TimeUnit.SECONDS);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IOException("Đã hủy xác thực.", e);
    } catch (Exception e) {
      throw new IOException("Không thể xác thực tài khoản.", e);
    }
    token = bearer;
    if (token == null || SystemClock.elapsedRealtime() >= deadline) {
      if (lastSubmitNetworkError) {
        throw new IOException(
            state != null && !state.isEmpty() ? state : "Không thể kết nối máy chủ xác thực.");
      }
      throw new DownloadPermissionDenied();
    }
    return token;
  }

  private static boolean refreshing;

  static void refreshIfDue(Context context) {
    if (backgroundSuppressed(context)) return;
    if (!hasValidLicense(context)) refresh(context);
  }

  static synchronized void onReconnected(Context context) {
    if (lastSubmitNetworkError) {
      nextCheck = 0;
      nextForcedRecheck = 0;
      SessionIdentity pending = pendingRecheck;
      pendingRecheck = null;
      if (pending != null && isCurrent(context, pending)) forceRecheck(context, pending);
    }
    refreshIfDue(context);
  }

  static synchronized void refresh(Context context) {
    if (backgroundSuppressed(context)) return;
    long now = SystemClock.elapsedRealtime();
    if (refreshing || sessionRequests > 0 || now < nextCheck) return;
    refreshing = true;
    nextCheck = now + 15L * 60L * 1000L;
    submit(context, "session", "", "", ignored -> {
      synchronized (AccountSession.class) {
        refreshing = false;
      }
    });
  }
}
