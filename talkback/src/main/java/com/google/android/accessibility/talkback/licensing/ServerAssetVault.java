package com.google.android.accessibility.talkback.licensing;

import android.content.Context;
import com.google.android.accessibility.luamemory.LuaMemory;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import androidx.annotation.Nullable;
import androidx.core.os.UserManagerCompat;
import io.meridian.licensing.VpsConnection;
import io.meridian.licensing.VpsTlsPinning;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Locale;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.net.ssl.HttpsURLConnection;

/**
 * Fetches optional/proprietary assets (sound themes, BRIR rooms, AI TTS models) from the VPS
 * over pinned TLS, encrypts them at rest with Android Keystore AES-256-GCM, and decrypts only
 * when the device holds an active server license.
 */
public final class ServerAssetVault {
  private static final String KEY_ALIAS = "meridian.server.assets.v1";
  private static final String DIR_NAME = "meridian-encrypted-assets";
  private static final int GCM_IV_LEN = 12;
  private static final int GCM_TAG_BITS = 128;
  private static volatile SecretKey cachedKey;

  private ServerAssetVault() {}

  private static SecretKey key() throws Exception {
    SecretKey k = cachedKey;
    if (k != null) {
      return k;
    }
    synchronized (ServerAssetVault.class) {
      if (cachedKey != null) {
        return cachedKey;
      }
      KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
      ks.load(null);
      if (ks.containsAlias(KEY_ALIAS)) {
        k = (SecretKey) ks.getKey(KEY_ALIAS, null);
      } else {
        KeyGenerator gen =
            KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        gen.init(
            new KeyGenParameterSpec.Builder(
                    KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build());
        k = gen.generateKey();
      }
      cachedKey = k;
      return k;
    }
  }

  private static final java.util.regex.Pattern SAFE_SEGMENT =
      java.util.regex.Pattern.compile("^[A-Za-z0-9][A-Za-z0-9._-]{0,120}$");

  private static void requireSafeSegment(String value) throws IOException {
    if (value == null || !SAFE_SEGMENT.matcher(value).matches() || value.contains("..")) {
      throw new IOException("Invalid asset path segment.");
    }
  }

  private static File encryptedFile(Context context, String category, String fileName) {
    if (category == null || fileName == null
        || !SAFE_SEGMENT.matcher(category).matches()
        || !SAFE_SEGMENT.matcher(fileName).matches()
        || category.contains("..") || fileName.contains("..")) {
      throw new IllegalArgumentException("Invalid asset path segment");
    }
    File root = new File(context.getNoBackupFilesDir(), DIR_NAME + "/" + category);
    if (!root.exists()) {
      root.mkdirs();
    }
    return new File(root, fileName + ".menc");
  }

  private static File shaFile(Context context, String category, String fileName) {
    File enc = encryptedFile(context, category, fileName);
    return new File(enc.getParentFile(), fileName + ".sha256");
  }

  private static volatile boolean openCvLoaded = false;
  private static long nextOpenCvAttempt;

  public static boolean isOpenCvLoaded() {
    return openCvLoaded;
  }

  private static void requirePackLicense(Context context, String feature) throws IOException {
    if (!DeviceLicenseManager.allowsPlugin(context, feature, null)
        || !AccountSession.hasValidLicense(context)
        || (LuaMemory.INSTANCE.isAvailable() && LuaMemory.deriveRuntimeMask(0x1F9C48B2E673A529L) != 0x4B9825D4A451EE52L)) {
      throw new IOException("Cần bản quyền còn hạn để dùng tài nguyên.");
    }
  }

  private static boolean validDigest(String value) {
    return value != null && value.matches("[a-fA-F0-9]{64}");
  }

  private static void writeDigest(File target, String digest) throws IOException {
    android.util.AtomicFile atomic = new android.util.AtomicFile(target);
    FileOutputStream stream = atomic.startWrite();
    try {
      stream.write(digest.getBytes(java.nio.charset.StandardCharsets.UTF_8));
      atomic.finishWrite(stream);
    } catch (IOException failure) {
      atomic.failWrite(stream);
      throw failure;
    }
  }

  private static byte[] readVerified(Context context, String category, String fileName)
      throws Exception {
    File enc = encryptedFile(context, category, fileName);
    byte[] plain = decrypt(enc);
    String actual = sha256Hex(plain);
    File digest = shaFile(context, category, fileName);
    if (digest.isFile()) {
      String expected = new String(readAll(new FileInputStream(digest)),
          java.nio.charset.StandardCharsets.UTF_8).trim();
      if (!validDigest(expected) || !actual.equalsIgnoreCase(expected)) {
        throw new IOException("Cached asset integrity mismatch");
      }
    } else {
      writeDigest(digest, actual);
    }
    return plain;
  }

  private static void installPack(Context context, String category, String fileName, byte[] plain)
      throws IOException {
    try {
      seal(encryptedFile(context, category, fileName), plain);
      writeDigest(shaFile(context, category, fileName), sha256Hex(plain));
    } catch (Exception failure) {
      throw new IOException("Không lưu được gói tài nguyên mã hóa.", failure);
    }
  }

  public static boolean wasDownloaded(Context context, String category, String fileName) {
    if (context == null || !UserManagerCompat.isUserUnlocked(context)) return false;
    return encryptedFile(context, category, fileName).isFile()
        || shaFile(context, category, fileName).isFile();
  }

  @Nullable
  public static synchronized String cachedPackDigest(Context context, String category, String fileName)
      throws IOException {
    Context app = context.getApplicationContext();
    requirePackLicense(app, featureForCategory(category));
    if (!wasDownloaded(app, category, fileName)) return null;
    try {
      File digest = shaFile(app, category, fileName);
      if (isCached(app, category, fileName) && digest.isFile()) {
        String stored = new String(readAll(new FileInputStream(digest)),
            java.nio.charset.StandardCharsets.UTF_8).trim();
        if (validDigest(stored)) return stored.toLowerCase(Locale.ROOT);
      }
      return sha256Hex(readVerified(app, category, fileName));
    } catch (Exception failure) {
      return null;
    }
  }

  public static synchronized void updateCachedPack(Context context, String category, String fileName,
      String expectedSha, long expectedSize) throws IOException {
    Context app = context.getApplicationContext();
    String feature = featureForCategory(category);
    if (feature.isEmpty() || !validDigest(expectedSha) || expectedSize <= 0
        || !wasDownloaded(app, category, fileName)) {
      throw new IOException("Gói cập nhật không hợp lệ hoặc chưa được tải.");
    }
    requirePackLicense(app, feature);
    String digest = cachedPackDigest(app, category, fileName);
    if (expectedSha.equalsIgnoreCase(digest)) {
      try {
        byte[] cached = readVerified(app, category, fileName);
        if (cached.length == expectedSize) return;
      } catch (Exception ignored) {
      }
    }
    byte[] plain = downloadFromVps(app, category, fileName);
    if (plain.length != expectedSize || !expectedSha.equalsIgnoreCase(sha256Hex(plain))) {
      throw new IOException("Bản cập nhật đã thay đổi. Hãy kiểm tra lại.");
    }
    requirePackLicense(app, feature);
    installPack(app, category, fileName, plain);
  }

  public static String featureForCategory(String category) {
    if (category == null) return "";
    switch (category) {
      case "sound_themes":
        return "sound_themes";
      case "brir":
        return "spatial_brir";
      case "aitts":
      case "assistant_voice":
        return "aitts_voice";
      case "models":
        return "assistant";
      case "native_libs":
        return "ocr";
      default:
        return "";
    }
  }

  public static java.util.List<String[]> listCachedPacks(Context context) {
    java.util.List<String[]> result = new java.util.ArrayList<>();
    if (context == null) return result;
    Context app = context.getApplicationContext();
    Context target = app != null ? app : context;
    if (!UserManagerCompat.isUserUnlocked(target)) return result;
    try {
      File root = new File(target.getNoBackupFilesDir(), DIR_NAME);
      File[] categories = root.listFiles();
      if (categories == null) return result;
      Arrays.sort(categories, (a, b) -> a.getName().compareTo(b.getName()));
      for (File catDir : categories) {
        if (!catDir.isDirectory()) continue;
        String category = catDir.getName();
        if (featureForCategory(category).isEmpty()) continue;
        File[] files = catDir.listFiles();
        if (files == null) continue;
        Arrays.sort(files, (a, b) -> a.getName().compareTo(b.getName()));
        java.util.Set<String> names = new java.util.TreeSet<>();
        for (File f : files) {
          if (!f.isFile()) continue;
          String name = f.getName();
          String fileName = name.endsWith(".menc") ? name.substring(0, name.length() - 5)
              : name.endsWith(".sha256") ? name.substring(0, name.length() - 7) : "";
          if (SAFE_SEGMENT.matcher(fileName).matches() && !fileName.contains("..")) {
            names.add(fileName);
          }
        }
        for (String name : names) result.add(new String[] {category, name});
      }
    } catch (IllegalStateException ignored) {
    }
    return result;
  }

  /** Returns true if the encrypted asset is already present locally on device. */
  public static boolean isCached(Context context, String category, String fileName) {
    if (context == null) return false;
    Context app = context.getApplicationContext();
    Context target = app != null ? app : context;
    if (!UserManagerCompat.isUserUnlocked(target)) return false;
    try {
      File enc = encryptedFile(target, category, fileName);
      return enc.isFile() && enc.length() > GCM_IV_LEN;
    } catch (IllegalStateException locked) {
      return false;
    }
  }

  /** Downloads and encrypts an asset into the local vault after verifying license. */
  public static synchronized void downloadToVault(
      Context context, String category, String fileName, String feature) throws IOException {
    Context app = context.getApplicationContext();
    Context target = app != null ? app : context;
    requirePackLicense(target, feature);
    if (wasDownloaded(target, category, fileName)) {
      try {
        readVerified(target, category, fileName);
        return;
      } catch (Exception failure) {
        android.util.Log.w("ServerAssetVault", "Repairing invalid cached asset");
      }
    }
    byte[] downloaded = downloadFromVps(target, category, fileName);
    requirePackLicense(target, feature);
    installPack(target, category, fileName, downloaded);
  }

  /** Queries exact file size in bytes from VPS manifest, or returns -1 if unavailable. */
  public static long queryPackSizeBytes(Context context, String category, String fileName) {
    try {
      Context app = context.getApplicationContext();
      Context target = app != null ? app : context;
      String bearer = AccountSession.distributionBearer(target);
      if (bearer == null || bearer.isEmpty()) return -1L;
      String origin = VpsConnection.resolveOrigin(target);
      URL url = new URL(origin + "/api/v1/assets/manifest");
      HttpsURLConnection conn = (HttpsURLConnection) url.openConnection();
      try {
        VpsTlsPinning.apply(conn);
        conn.setConnectTimeout(8000);
        conn.setReadTimeout(10000);
        conn.setInstanceFollowRedirects(false);
        conn.setRequestProperty("X-Meridian-Proof", AccountSession.downloadProof(target, conn.getURL().toString(), bearer));
        conn.setRequestProperty("Authorization", "Bearer " + bearer);
        conn.setRequestProperty("Accept", "application/json");
        int code = conn.getResponseCode();
        AccountSession.protectedResponse(target, bearer, code,
            conn.getHeaderField("X-Meridian-License-Recheck"), true);
        if (code != 200) return -1L;
        byte[] raw = readAll(conn.getInputStream());
        org.json.JSONObject doc = new org.json.JSONObject(new String(raw, java.nio.charset.StandardCharsets.UTF_8));
        org.json.JSONArray packs = doc.optJSONArray("packs");
        if (packs == null) return -1L;
        for (int i = 0; i < packs.length(); i++) {
          org.json.JSONObject item = packs.optJSONObject(i);
          if (item != null
              && category.equals(item.optString("category"))
              && fileName.equals(item.optString("file"))) {
            return item.optLong("size", -1L);
          }
        }
      } finally {
        conn.disconnect();
      }
    } catch (Exception ignored) {
    }
    return -1L;
  }

  /** Loads libopencv_java4.so from encrypted ServerAssetVault (if licensed) or falls back to bundled OpenCV. */
  public static synchronized boolean ensureOpenCvLoaded(@Nullable Context context) {
    if (openCvLoaded) return true;
    long now = android.os.SystemClock.elapsedRealtime();
    if (context == null && now < nextOpenCvAttempt) return false;
    nextOpenCvAttempt = now + 15_000L;
    Context target = resolveAppContext(context);
    if (target != null) {
      if (DeviceLicenseManager.allowsPlugin(target, "ocr", null)
          && isCached(target, "native_libs", "libopencv_java4.so")) {
        try {
          requirePackLicense(target, "ocr");
          byte[] plain = readVerified(target, "native_libs", "libopencv_java4.so");
          String expectedDigest = sha256Hex(plain);
          File cacheDir = new File(target.getNoBackupFilesDir(), "meridian-native-cache");
          if (!cacheDir.exists()) cacheDir.mkdirs();
          File out = new File(cacheDir, "libopencv_java4.so");
          boolean ready = out.isFile() && sha256Hex(readAll(new FileInputStream(out)))
              .equalsIgnoreCase(expectedDigest);
          if (!ready) {
            File tmp = File.createTempFile("opencv-", ".so", cacheDir);
            try {
              try (FileOutputStream fos = new FileOutputStream(tmp)) {
                fos.write(plain);
                fos.getFD().sync();
              }
              tmp.setReadOnly();
              if (!tmp.renameTo(out)) throw new IOException("Cannot stage OpenCV");
            } finally {
              tmp.delete();
            }
          }
          out.setReadOnly();
          System.load(out.getAbsolutePath());
          openCvLoaded = true;
          return true;
        } catch (Throwable e) {
          android.util.Log.w("ServerAssetVault", "Failed to load cached OpenCV", e);
        }
      }
    }
    try {
      if (org.opencv.android.OpenCVLoader.initLocal()) {
        openCvLoaded = true;
        return true;
      }
    } catch (Throwable ignored) {
    }
    return false;
  }

  /** Opens an encrypted server-delivered asset stream if licensed; downloads from VPS if missing. */
  public static synchronized InputStream openAsset(
      Context context, String category, String fileName, String feature) throws IOException {
    Context app = context.getApplicationContext();
    if (app == null || !UserManagerCompat.isUserUnlocked(app)) {
      throw new IOException("Thiết bị chưa mở khóa.");
    }
    requirePackLicense(app, feature);
    requireSafeSegment(category);
    requireSafeSegment(fileName);
    if (wasDownloaded(app, category, fileName)) {
      try {
        return new ByteArrayInputStream(readVerified(app, category, fileName));
      } catch (Exception failure) {
        android.util.Log.w("ServerAssetVault", "Repairing invalid cached asset");
      }
    }
    byte[] downloaded = downloadFromVps(app, category, fileName);
    requirePackLicense(app, feature);
    installPack(app, category, fileName, downloaded);
    return new ByteArrayInputStream(downloaded);
  }

  /** Fetches the VPS-mirrored voice catalog URL when available, or returns null. */
  public static @Nullable String voiceManifestUrl(Context context) {
    if (context != null) {
      com.google.android.accessibility.talkback.actor.gemini.VpsAiProxy.init(context);
    }
    try {
      String origin = VpsConnection.resolveOrigin(context.getApplicationContext());
      return origin + "/api/v1/assets/voice-manifest";
    } catch (Exception e) {
      return null;
    }
  }

  private static byte[] downloadFromVps(Context context, String category, String fileName)
      throws IOException {
    requireSafeSegment(category);
    requireSafeSegment(fileName);
    String bearer = AccountSession.distributionBearer(context);
    if (bearer == null || bearer.isEmpty()) {
      throw new IOException("Cần phiên đăng nhập hợp lệ để tải tài nguyên từ máy chủ.");
    }
    String origin;
    try {
      origin = VpsConnection.resolveOrigin(context);
    } catch (Exception e) {
      throw new IOException("Máy chủ HTTPS chưa được cấu hình.", e);
    }
    URL url = new URL(origin + "/api/v1/assets/pack/" + category + "/" + fileName);
    HttpsURLConnection conn = (HttpsURLConnection) url.openConnection();
    try {
      VpsTlsPinning.apply(conn);
      conn.setConnectTimeout(15000);
      conn.setReadTimeout(30000);
      conn.setInstanceFollowRedirects(false);
      conn.setRequestProperty("X-Meridian-Proof", AccountSession.downloadProof(context, conn.getURL().toString(), bearer));
      conn.setRequestProperty("Authorization", "Bearer " + bearer);
      conn.setRequestProperty("Accept", "application/octet-stream");
      int code = conn.getResponseCode();
      AccountSession.protectedResponse(context, bearer, code,
          conn.getHeaderField("X-Meridian-License-Recheck"), true);
      if (code != 200) {
        if (code == 401 || code == 403) throw new IOException(AccountSession.denialMessage(
            conn.getHeaderField("X-Meridian-Reason"), code));
        throw new IOException("Máy chủ từ chối tải gói tài nguyên (HTTP " + code + ").");
      }
      String expectedSha = conn.getHeaderField("X-Asset-Sha256");
      if (expectedSha == null || expectedSha.trim().length() != 64) {
        throw new IOException("Thiếu mã băm kiểm tra toàn vẹn từ máy chủ.");
      }
      byte[] bytes = readAll(conn.getInputStream());
      String actual = sha256Hex(bytes);
      if (!actual.equalsIgnoreCase(expectedSha.trim())) {
        throw new IOException("Tệp tài nguyên tải về không khớp chữ ký kiểm tra.");
      }
      if (!DeviceLicenseManager.isLicensed(context)) throw new IOException("Bản quyền đã hết hiệu lực.");
      return bytes;
    } finally {
      conn.disconnect();
    }
  }

  private static void seal(File target, byte[] plain) throws Exception {
    Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
    cipher.init(Cipher.ENCRYPT_MODE, key());
    byte[] iv = cipher.getIV();
    byte[] ct = cipher.doFinal(plain);
    File tmp = File.createTempFile("sealed-", ".tmp", target.getParentFile());
    try {
      try (FileOutputStream out = new FileOutputStream(tmp)) {
        out.write(iv);
        out.write(ct);
        out.getFD().sync();
      }
      if (!tmp.renameTo(target)) throw new IOException("Không thể lưu gói tài nguyên.");
    } finally {
      tmp.delete();
    }
  }

  private static byte[] decrypt(File enc) throws Exception {
    byte[] all = readAll(new FileInputStream(enc));
    if (all.length <= GCM_IV_LEN) {
      throw new IOException("Invalid encrypted asset");
    }
    byte[] iv = Arrays.copyOfRange(all, 0, GCM_IV_LEN);
    byte[] ct = Arrays.copyOfRange(all, GCM_IV_LEN, all.length);
    Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
    cipher.init(Cipher.DECRYPT_MODE, key(), new GCMParameterSpec(GCM_TAG_BITS, iv));
    return cipher.doFinal(ct);
  }

  private static byte[] readAll(InputStream in) throws IOException {
    try (InputStream s = in; ByteArrayOutputStream out = new ByteArrayOutputStream()) {
      byte[] buf = new byte[8192];
      int n;
      while ((n = s.read(buf)) > 0) {
        out.write(buf, 0, n);
      }
      return out.toByteArray();
    }
  }

  private static String sha256Hex(byte[] data) throws IOException {
    try {
      byte[] d = MessageDigest.getInstance("SHA-256").digest(data);
      StringBuilder sb = new StringBuilder(d.length * 2);
      for (byte b : d) {
        sb.append(String.format(Locale.ROOT, "%02x", b));
      }
      return sb.toString();
    } catch (Exception e) {
      throw new IOException(e);
    }
  }

  public static boolean isVpsAssetUrl(@Nullable String url) {
    return url != null && (url.startsWith("https://vps.meridian.local/api/v1/assets/")
        || url.contains("/api/v1/assets/blob/")
        || url.contains("/api/v1/assets/voice-manifest"));
  }

  @Nullable
  private static Context resolveAppContext(@Nullable Context context) {
    if (context != null) {
      return context.getApplicationContext();
    }
    Context ctx = com.google.android.accessibility.talkback.actor.gemini.VpsAiProxy.appContext();
    if (ctx != null) {
      return ctx;
    }
    ctx = com.google.android.accessibility.talkback.appstore.PluginManager.applicationContext();
    if (ctx != null) {
      return ctx;
    }
    com.google.android.accessibility.talkback.TalkBackService service =
        com.google.android.accessibility.talkback.TalkBackService.getInstance();
    return service != null ? service.getApplicationContext() : null;
  }

  public static String resolveAssetUrl(@Nullable Context context, String url) throws IOException {
    Context ctx = resolveAppContext(context);
    if (ctx == null) {
      throw new IOException("Chưa có ngữ cảnh ứng dụng để kết nối máy chủ.");
    }
    String origin;
    try {
      origin = VpsConnection.resolveOrigin(ctx);
    } catch (Exception e) {
      throw new IOException("Máy chủ HTTPS chưa được cấu hình.", e);
    }
    return validateAssetUrl(origin, url);
  }

  static String validateAssetUrl(String origin, String url) throws IOException {
    String resolved = url.startsWith("https://vps.meridian.local/api/v1/assets/")
        ? origin + url.substring("https://vps.meridian.local".length()) : url;
    try {
      java.net.URI expected = new java.net.URI(origin);
      java.net.URI target = new java.net.URI(resolved);
      if (!"https".equalsIgnoreCase(target.getScheme())
          || !expected.getHost().equalsIgnoreCase(target.getHost())
          || (target.getPort() != -1 && target.getPort() != 443)
          || target.getUserInfo() != null || target.getRawFragment() != null
          || target.getRawPath() == null || !target.getRawPath().startsWith("/api/v1/assets/")) {
        throw new IOException("Nguồn tài nguyên không thuộc máy chủ Meridian.");
      }
      return resolved;
    } catch (java.net.URISyntaxException e) {
      throw new IOException("Nguồn tài nguyên không hợp lệ.", e);
    }
  }

  public static HttpsURLConnection openVpsAssetConnection(@Nullable Context context, String url)
      throws IOException {
    if (context != null) {
      com.google.android.accessibility.talkback.actor.gemini.VpsAiProxy.init(context);
    }
    Context ctx = resolveAppContext(context);
    if (ctx == null) {
      throw new IOException("Chưa có ngữ cảnh ứng dụng để xác thực.");
    }
    String resolved = resolveAssetUrl(ctx, url);
    String bearer = AccountSession.distributionBearer(ctx);
    if (bearer == null || bearer.isEmpty()) {
      throw new IOException("Cần phiên đăng nhập hợp lệ để tải dữ liệu từ máy chủ.");
    }
    HttpsURLConnection conn = (HttpsURLConnection) new URL(resolved).openConnection();
    VpsTlsPinning.apply(conn);
    conn.setInstanceFollowRedirects(false);
    conn.setRequestProperty("X-Meridian-Proof", AccountSession.downloadProof(ctx, conn.getURL().toString(), bearer));
    conn.setRequestProperty("Authorization", "Bearer " + bearer);
    ProtectedHttpResponse.trackProtectedConnection(ctx, conn, bearer);
    return conn;
  }

  public static String[] resolveAuthorizedBlob(Context context, String url) throws IOException {
    Context ctx = context.getApplicationContext();
    String resolved = resolveAssetUrl(ctx, url);
    String bearer = AccountSession.distributionBearer(ctx);
    if (bearer == null || bearer.isEmpty()) {
      throw new IOException("Cần phiên đăng nhập hợp lệ để tải mô hình từ máy chủ.");
    }
    return new String[] {resolved, bearer, AccountSession.downloadProof(ctx, resolved, bearer)};
  }
}
