package com.sandfly.offlinelicenser;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;
import org.json.JSONObject;

final class PluginPackager {
  private static final Pattern PLUGIN_ID = Pattern.compile("[a-z0-9_-]{2,64}");
  private static final long MAX_INPUT_BYTES = 32L * 1024L * 1024L;

  static final class PackagedPlugin {
    final String id;
    final int versionCode;
    final String versionName;
    final int minHostApi;
    final String fileName;
    final long bytes;
    final String sha256;
    final File file;

    PackagedPlugin(
        String id,
        int versionCode,
        String versionName,
        int minHostApi,
        String fileName,
        long bytes,
        String sha256,
        File file) {
      this.id = id;
      this.versionCode = versionCode;
      this.versionName = versionName;
      this.minHostApi = minHostApi;
      this.fileName = fileName;
      this.bytes = bytes;
      this.sha256 = sha256;
      this.file = file;
    }
  }

  private PluginPackager() {}

  static boolean isValidPluginId(String id) {
    return id != null && PLUGIN_ID.matcher(id.trim()).matches();
  }

  static PackagedPlugin packageFromFile(
      File input,
      String originalName,
      String pluginId,
      int versionCode,
      String versionName,
      int minHostApi,
      File outputDir)
      throws Exception {
    if (!input.isFile() || input.length() <= 0 || input.length() > MAX_INPUT_BYTES) {
      throw new IllegalArgumentException("Tệp gói không hợp lệ hoặc vượt quá 32 MB.");
    }
    String lower = originalName == null ? input.getName().toLowerCase(Locale.ROOT) : originalName.toLowerCase(Locale.ROOT);
    if (lower.endsWith(".mpk")) {
      return packageExistingMpk(input, pluginId, outputDir);
    }
    if (lower.endsWith(".apk")) {
      return packageFromApk(input, pluginId, versionCode, versionName, minHostApi, outputDir);
    }
    throw new IllegalArgumentException("Chỉ hỗ trợ tệp .apk hoặc .mpk.");
  }

  private static PackagedPlugin packageExistingMpk(File input, String expectedId, File outputDir)
      throws Exception {
    JSONObject manifest = null;
    boolean hasDex = false;
    try (ZipInputStream zip = new ZipInputStream(new FileInputStream(input))) {
      ZipEntry entry;
      while ((entry = zip.getNextEntry()) != null) {
        if ("manifest.json".equals(entry.getName())) {
          manifest = new JSONObject(new String(readAll(zip, 65536), StandardCharsets.UTF_8));
        } else if ("classes.dex".equals(entry.getName())) {
          hasDex = true;
        }
        zip.closeEntry();
      }
    }
    if (manifest == null || !hasDex) {
      throw new IllegalArgumentException("Tệp .mpk thiếu manifest.json hoặc classes.dex.");
    }
    String id = manifest.getString("id").trim();
    if (!PLUGIN_ID.matcher(id).matches()) {
      throw new IllegalArgumentException("Mã gói trong .mpk không hợp lệ.");
    }
    if (expectedId != null && !expectedId.isEmpty() && !expectedId.equals(id)) {
      throw new IllegalArgumentException("Mã gói trong .mpk (" + id + ") không khớp với " + expectedId + ".");
    }
    int versionCode = manifest.getInt("versionCode");
    String versionName = manifest.optString("versionName", String.valueOf(versionCode));
    int minHostApi = manifest.optInt("minHostApi", 1);
    String fileName = id + "-" + versionCode + ".mpk";
    outputDir.mkdirs();
    File out = new File(outputDir, fileName);
    copyFile(input, out);
    String sha = sha256File(out);
    return new PackagedPlugin(id, versionCode, versionName, minHostApi, fileName, out.length(), sha, out);
  }

  private static PackagedPlugin packageFromApk(
      File apkFile,
      String pluginId,
      int versionCode,
      String versionName,
      int minHostApi,
      File outputDir)
      throws Exception {
    String id = pluginId == null ? "" : pluginId.trim();
    if (!isValidPluginId(id)) {
      throw new IllegalArgumentException("Mã gói chỉ gồm chữ thường, số, gạch dưới hoặc gạch ngang.");
    }
    if (versionCode <= 0) {
      throw new IllegalArgumentException("Mã phiên bản phải lớn hơn 0.");
    }
    String cleanVersionName = versionName == null || versionName.trim().isEmpty()
        ? "1.0." + versionCode : versionName.trim();
    int api = Math.max(1, minHostApi);

    byte[] dexBytes = null;
    Map<String, byte[]> extraFiles = new LinkedHashMap<>();
    long totalBytes = 0;

    try (ZipInputStream zip = new ZipInputStream(new FileInputStream(apkFile))) {
      ZipEntry entry;
      while ((entry = zip.getNextEntry()) != null) {
        String name = entry.getName();
        if (!entry.isDirectory() && name != null && !name.contains("..")) {
          if ("classes.dex".equals(name)) {
            dexBytes = readAll(zip, MAX_INPUT_BYTES);
            totalBytes += dexBytes.length;
          } else if (name.startsWith("assets/") || name.startsWith("lib/")) {
            byte[] data = readAll(zip, MAX_INPUT_BYTES - totalBytes);
            totalBytes += data.length;
            extraFiles.put(name, data);
          }
        }
        zip.closeEntry();
      }
    }

    if (dexBytes == null || dexBytes.length == 0) {
      throw new IllegalArgumentException("Tệp APK không chứa classes.dex.");
    }

    JSONObject filesJson = new JSONObject();
    for (Map.Entry<String, byte[]> item : extraFiles.entrySet()) {
      filesJson.put(item.getKey(), sha256Bytes(item.getValue()));
    }

    JSONObject manifest = new JSONObject();
    manifest.put("schema", 1);
    manifest.put("id", id);
    manifest.put("versionCode", versionCode);
    manifest.put("versionName", cleanVersionName);
    manifest.put("minHostApi", api);
    manifest.put("dex", "classes.dex");
    manifest.put("dexSha256", sha256Bytes(dexBytes));
    manifest.put("files", filesJson);

    String fileName = id + "-" + versionCode + ".mpk";
    outputDir.mkdirs();
    File out = new File(outputDir, fileName);
    try (ZipOutputStream zos = new ZipOutputStream(new FileOutputStream(out))) {
      writeZipEntry(zos, "manifest.json", manifest.toString(2).getBytes(StandardCharsets.UTF_8));
      writeZipEntry(zos, "classes.dex", dexBytes);
      for (Map.Entry<String, byte[]> item : extraFiles.entrySet()) {
        writeZipEntry(zos, item.getKey(), item.getValue());
      }
    }
    String sha = sha256File(out);
    return new PackagedPlugin(id, versionCode, cleanVersionName, api, fileName, out.length(), sha, out);
  }

  private static void writeZipEntry(ZipOutputStream zos, String name, byte[] data) throws IOException {
    ZipEntry entry = new ZipEntry(name);
    entry.setTime(0L);
    zos.putNextEntry(entry);
    zos.write(data);
    zos.closeEntry();
  }

  private static byte[] readAll(InputStream in, long maxBytes) throws IOException {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    byte[] buf = new byte[8192];
    long total = 0;
    int read;
    while ((read = in.read(buf)) != -1) {
      total += read;
      if (total > maxBytes) throw new IOException("Tệp vượt quá giới hạn dung lượng.");
      out.write(buf, 0, read);
    }
    return out.toByteArray();
  }

  private static void copyFile(File src, File dst) throws IOException {
    if (src.getCanonicalPath().equals(dst.getCanonicalPath())) return;
    try (InputStream in = new FileInputStream(src); FileOutputStream out = new FileOutputStream(dst)) {
      byte[] buf = new byte[8192];
      int read;
      while ((read = in.read(buf)) != -1) out.write(buf, 0, read);
    }
  }

  static String sha256Bytes(byte[] data) throws Exception {
    MessageDigest md = MessageDigest.getInstance("SHA-256");
    return hex(md.digest(data));
  }

  static String sha256File(File file) throws Exception {
    MessageDigest md = MessageDigest.getInstance("SHA-256");
    try (InputStream in = new FileInputStream(file)) {
      byte[] buf = new byte[8192];
      int read;
      while ((read = in.read(buf)) != -1) md.update(buf, 0, read);
    }
    return hex(md.digest());
  }

  private static String hex(byte[] digest) {
    StringBuilder sb = new StringBuilder(digest.length * 2);
    for (byte b : digest) sb.append(String.format(Locale.US, "%02x", b & 0xff));
    return sb.toString();
  }
}
