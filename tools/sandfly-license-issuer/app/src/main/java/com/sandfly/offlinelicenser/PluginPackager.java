package com.sandfly.offlinelicenser;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;
import org.json.JSONObject;

final class PluginPackager {
  private static final Pattern PLUGIN_ID = Pattern.compile("[a-z0-9_-]{2,64}");
  private static final Pattern GRADLE_APP_ID =
      Pattern.compile("(?:applicationId|namespace)\\s*(?:=|\\s)\\s*[\"']([^\"']+)[\"']");
  private static final Pattern GRADLE_VERSION_CODE =
      Pattern.compile("versionCode\\s*(?:=|\\s)\\s*(\\d+)");
  private static final Pattern GRADLE_VERSION_NAME =
      Pattern.compile("versionName\\s*(?:=|\\s)\\s*[\"']([^\"']+)[\"']");
  private static final Pattern XML_APP_NAME =
      Pattern.compile("<string\\s+name=\"app_name\"[^>]*>([^<]+)</string>");
  private static final Pattern HTML_TITLE =
      Pattern.compile("<title[^>]*>([^<]+)</title>", Pattern.CASE_INSENSITIVE);

  static final class PackagedPlugin {
    final String id;
    final String type;
    final int versionCode;
    final String versionName;
    final int minHostApi;
    final String fileName;
    final long bytes;
    final String sha256;
    final File file;

    PackagedPlugin(
        String id,
        String type,
        int versionCode,
        String versionName,
        int minHostApi,
        String fileName,
        long bytes,
        String sha256,
        File file) {
      this.id = id;
      this.type = type;
      this.versionCode = versionCode;
      this.versionName = versionName;
      this.minHostApi = minHostApi;
      this.fileName = fileName;
      this.bytes = bytes;
      this.sha256 = sha256;
      this.file = file;
    }
  }

  static final class InspectedMetadata {
    String id = "";
    String type = "app";
    String name = "";
    String author = "";
    int versionCode = 1;
    String versionName = "1.0.1";
    int minHostApi = 1;
    String summary = "";
    String description = "";
    String highlights = "";
    String changelog = "";
    boolean isSourceZip = false;
  }

  private PluginPackager() {}

  static boolean isValidPluginId(String id) {
    return id != null && PLUGIN_ID.matcher(id.trim()).matches();
  }

  static String sanitizePluginId(String raw) {
    if (raw == null) return "";
    String lower = raw.trim().toLowerCase(Locale.ROOT);
    int dot = lower.lastIndexOf('.');
    if (dot >= 0 && dot < lower.length() - 1) {
      String tail = lower.substring(dot + 1);
      if (tail.equals("app") || tail.equals("android") || tail.equals("plugin")) {
        lower = lower.replace('.', '_');
      } else {
        lower = tail;
      }
    }
    String cleaned = lower.replaceAll("[^a-z0-9_-]+", "_").replaceAll("^_+|_+$", "");
    if (cleaned.length() > 64) cleaned = cleaned.substring(0, 64);
    if (cleaned.length() < 2) cleaned = cleaned.isEmpty() ? "meridian_app" : cleaned + "_app";
    return cleaned;
  }

  static String humanizeFileName(String originalName) {
    if (originalName == null || originalName.trim().isEmpty()) return "Ứng dụng mới";
    String base = originalName.trim();
    int dot = base.lastIndexOf('.');
    if (dot > 0) base = base.substring(0, dot);
    base = base.replaceAll("[-_]+\\d+(\\.\\d+)*$", "");
    base = base.replace('_', ' ').replace('-', ' ').trim();
    if (base.isEmpty()) return "Ứng dụng mới";
    return Character.toUpperCase(base.charAt(0)) + base.substring(1);
  }

  static InspectedMetadata inspectFile(File input, String originalName) throws Exception {
    InspectedMetadata meta = new InspectedMetadata();
    String name = originalName == null ? input.getName() : originalName;
    String lower = name.toLowerCase(Locale.ROOT);
    meta.name = humanizeFileName(name);
    meta.id = sanitizePluginId(meta.name);

    if (lower.endsWith(".mpk")) {
      inspectMpk(input, meta);
      return meta;
    }
    if (lower.endsWith(".apk")) {
      inspectApkArchive(input, meta);
      return meta;
    }
    if (lower.endsWith(".zip")) {
      meta.isSourceZip = true;
      inspectSourceZip(input, meta);
      return meta;
    }
    throw new IllegalArgumentException("Chỉ hỗ trợ tệp .apk, .mpk hoặc mã nguồn .zip.");
  }

  private static void inspectMpk(File input, InspectedMetadata meta) throws Exception {
    try (ZipInputStream zip = new ZipInputStream(new FileInputStream(input))) {
      ZipEntry entry;
      while ((entry = zip.getNextEntry()) != null) {
        if ("manifest.json".equals(entry.getName())) {
          JSONObject obj = new JSONObject(new String(readBounded(zip, 262144), StandardCharsets.UTF_8));
          applyJsonMeta(obj, meta);
        } else if ("store-meta.json".equals(entry.getName()) || "assets/store-meta.json".equals(entry.getName())) {
          JSONObject obj = new JSONObject(new String(readBounded(zip, 262144), StandardCharsets.UTF_8));
          applyJsonMeta(obj, meta);
        }
        zip.closeEntry();
      }
    }
  }

  private static void inspectApkArchive(File input, InspectedMetadata meta) throws Exception {
    meta.type = "app";
    try (ZipInputStream zip = new ZipInputStream(new FileInputStream(input))) {
      ZipEntry entry;
      while ((entry = zip.getNextEntry()) != null) {
        String entryName = entry.getName();
        if ("assets/store-meta.json".equals(entryName) || "assets/manifest.json".equals(entryName)) {
          JSONObject obj = new JSONObject(new String(readBounded(zip, 262144), StandardCharsets.UTF_8));
          applyJsonMeta(obj, meta);
        }
        zip.closeEntry();
      }
    }
  }

  private static void inspectSourceZip(File input, InspectedMetadata meta) throws Exception {
    boolean hasGradle = false;
    boolean hasHtml = false;
    String htmlTitle = null;
    String gradleAppId = null;
    String xmlAppName = null;
    Integer gradleVerCode = null;
    String gradleVerName = null;
    JSONObject storeMeta = null;
    JSONObject manifestJson = null;
    JSONObject packageJson = null;

    try (ZipInputStream zip = new ZipInputStream(new FileInputStream(input))) {
      ZipEntry entry;
      while ((entry = zip.getNextEntry()) != null) {
        String path = entry.getName();
        if (!entry.isDirectory() && path != null && !path.contains("..")) {
          String base = path.contains("/") ? path.substring(path.lastIndexOf('/') + 1) : path;
          String baseLower = base.toLowerCase(Locale.ROOT);
          if (baseLower.equals("store-meta.json") && storeMeta == null) {
            storeMeta = tryParseJson(readBounded(zip, 262144));
          } else if (baseLower.equals("manifest.json") && manifestJson == null) {
            manifestJson = tryParseJson(readBounded(zip, 262144));
          } else if (baseLower.equals("package.json") && packageJson == null) {
            packageJson = tryParseJson(readBounded(zip, 262144));
          } else if (baseLower.equals("build.gradle") || baseLower.equals("build.gradle.kts")) {
            hasGradle = true;
            String content = new String(readBounded(zip, 262144), StandardCharsets.UTF_8);
            if (gradleAppId == null) {
              Matcher m = GRADLE_APP_ID.matcher(content);
              if (m.find()) gradleAppId = m.group(1).trim();
            }
            if (gradleVerCode == null) {
              Matcher m = GRADLE_VERSION_CODE.matcher(content);
              if (m.find()) {
                try {
                  gradleVerCode = Integer.parseInt(m.group(1));
                } catch (NumberFormatException ignored) {
                }
              }
            }
            if (gradleVerName == null) {
              Matcher m = GRADLE_VERSION_NAME.matcher(content);
              if (m.find()) gradleVerName = m.group(1).trim();
            }
          } else if (baseLower.equals("strings.xml") && path.contains("values") && xmlAppName == null) {
            String content = new String(readBounded(zip, 262144), StandardCharsets.UTF_8);
            Matcher m = XML_APP_NAME.matcher(content);
            if (m.find()) xmlAppName = m.group(1).trim();
          } else if (baseLower.equals("index.html")) {
            hasHtml = true;
            if (htmlTitle == null) {
              String content = new String(readBounded(zip, 131072), StandardCharsets.UTF_8);
              Matcher m = HTML_TITLE.matcher(content);
              if (m.find()) htmlTitle = m.group(1).trim();
            }
          }
        }
        zip.closeEntry();
      }
    }

    meta.type = (!hasGradle && hasHtml) ? "webapp" : "app";
    if (gradleAppId != null && !gradleAppId.isEmpty()) {
      meta.id = sanitizePluginId(gradleAppId);
    }
    if (xmlAppName != null && !xmlAppName.isEmpty()) {
      meta.name = xmlAppName;
    } else if (htmlTitle != null && !htmlTitle.isEmpty()) {
      meta.name = htmlTitle;
    }
    if (gradleVerCode != null && gradleVerCode > 0) {
      meta.versionCode = gradleVerCode;
    }
    if (gradleVerName != null && !gradleVerName.isEmpty()) {
      meta.versionName = gradleVerName;
    }
    if (packageJson != null) {
      String pkgName = packageJson.optString("name", "").trim();
      if (!pkgName.isEmpty()) {
        meta.id = sanitizePluginId(pkgName);
        if (xmlAppName == null && htmlTitle == null) meta.name = pkgName;
      }
      String pkgVer = packageJson.optString("version", "").trim();
      if (!pkgVer.isEmpty()) meta.versionName = pkgVer;
      String desc = packageJson.optString("description", "").trim();
      if (!desc.isEmpty()) meta.summary = desc;
      String author = packageJson.optString("author", "").trim();
      if (!author.isEmpty() && !author.startsWith("{")) meta.author = author;
    }
    if (manifestJson != null) applyJsonMeta(manifestJson, meta);
    if (storeMeta != null) applyJsonMeta(storeMeta, meta);
  }

  private static JSONObject tryParseJson(byte[] bytes) {
    try {
      return new JSONObject(new String(bytes, StandardCharsets.UTF_8));
    } catch (Exception ignored) {
      return null;
    }
  }

  private static void applyJsonMeta(JSONObject obj, InspectedMetadata meta) {
    String id = obj.optString("id", "").trim();
    if (isValidPluginId(id)) meta.id = id;
    String type = obj.optString("type", "").trim();
    if (!type.isEmpty()) meta.type = type;
    String name = obj.optString("name", "").trim();
    if (!name.isEmpty()) meta.name = name;
    String author = obj.optString("author", "").trim();
    if (!author.isEmpty()) meta.author = author;
    int vc = obj.optInt("versionCode", 0);
    if (vc > 0) meta.versionCode = vc;
    String vn = obj.optString("versionName", "").trim();
    if (!vn.isEmpty()) meta.versionName = vn;
    int api = obj.optInt("minHostApi", 0);
    if (api > 0) meta.minHostApi = api;
    String summary = obj.optString("summary", "").trim();
    if (!summary.isEmpty()) meta.summary = summary;
    String description = obj.optString("description", "").trim();
    if (!description.isEmpty()) meta.description = description;
    String highlights = obj.optString("highlights", "").trim();
    if (!highlights.isEmpty()) meta.highlights = highlights;
    String changelog = obj.optString("changelog", "").trim();
    if (!changelog.isEmpty()) meta.changelog = changelog;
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
    if (!input.isFile() || input.length() <= 0) {
      throw new IllegalArgumentException("Tệp gói không hợp lệ hoặc trống.");
    }
    String lower =
        originalName == null
            ? input.getName().toLowerCase(Locale.ROOT)
            : originalName.toLowerCase(Locale.ROOT);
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
          manifest = new JSONObject(new String(readBounded(zip, 262144), StandardCharsets.UTF_8));
        } else if ("classes.dex".equals(entry.getName())) {
          hasDex = true;
        }
        zip.closeEntry();
      }
    }
    if (manifest == null) {
      throw new IllegalArgumentException("Tệp .mpk thiếu manifest.json.");
    }
    String type = manifest.optString("type", "keyboard").trim();
    if (type.isEmpty()) type = "keyboard";
    boolean requiresDex = "keyboard".equals(type) || "app".equals(type);
    if (requiresDex && !hasDex) {
      throw new IllegalArgumentException("Tệp .mpk thiếu classes.dex.");
    }
    String id = manifest.getString("id").trim();
    if (!PLUGIN_ID.matcher(id).matches()) {
      throw new IllegalArgumentException("Mã gói trong .mpk không hợp lệ.");
    }
    if (expectedId != null && !expectedId.isEmpty() && !expectedId.equals(id)) {
      throw new IllegalArgumentException(
          "Mã gói trong .mpk (" + id + ") không khớp với " + expectedId + ".");
    }
    int versionCode = manifest.getInt("versionCode");
    String versionName = manifest.optString("versionName", String.valueOf(versionCode));
    int minHostApi = manifest.optInt("minHostApi", 1);
    String fileName = id + "-" + versionCode + ".mpk";
    outputDir.mkdirs();
    File out = new File(outputDir, fileName);
    copyFile(input, out);
    String sha = sha256File(out);
    return new PackagedPlugin(
        id, type, versionCode, versionName, minHostApi, fileName, out.length(), sha, out);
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
      throw new IllegalArgumentException(
          "Mã gói chỉ gồm chữ thường, số, gạch dưới hoặc gạch ngang.");
    }
    if (versionCode <= 0) {
      throw new IllegalArgumentException("Mã phiên bản phải lớn hơn 0.");
    }
    String cleanVersionName =
        versionName == null || versionName.trim().isEmpty()
            ? "1.0." + versionCode
            : versionName.trim();
    int api = Math.max(1, minHostApi);

    outputDir.mkdirs();
    File stagingDir = new File(outputDir, "stage-" + UUID.randomUUID());
    stagingDir.mkdirs();
    try {
      File dexFile = null;
      String dexSha = null;
      Map<String, File> extraFiles = new LinkedHashMap<>();
      Map<String, String> extraHashes = new LinkedHashMap<>();

      try (ZipInputStream zip = new ZipInputStream(new FileInputStream(apkFile))) {
        ZipEntry entry;
        while ((entry = zip.getNextEntry()) != null) {
          String name = entry.getName();
          if (!entry.isDirectory() && name != null && !name.contains("..")) {
            if ("classes.dex".equals(name)) {
              dexFile = new File(stagingDir, "classes.dex");
              dexSha = streamToFileAndHash(zip, dexFile);
            } else if (name.startsWith("assets/") || name.startsWith("lib/")) {
              File target = new File(stagingDir, name);
              File parent = target.getParentFile();
              if (parent != null) parent.mkdirs();
              String hash = streamToFileAndHash(zip, target);
              extraFiles.put(name, target);
              extraHashes.put(name, hash);
            }
          }
          zip.closeEntry();
        }
      }

      if (dexFile == null || dexFile.length() == 0) {
        throw new IllegalArgumentException("Tệp APK không chứa classes.dex.");
      }

      JSONObject filesJson = new JSONObject();
      for (Map.Entry<String, String> item : extraHashes.entrySet()) {
        filesJson.put(item.getKey(), item.getValue());
      }

      JSONObject manifest = new JSONObject();
      manifest.put("schema", 1);
      manifest.put("id", id);
      manifest.put("type", "app");
      manifest.put("versionCode", versionCode);
      manifest.put("versionName", cleanVersionName);
      manifest.put("minHostApi", api);
      manifest.put("dex", "classes.dex");
      manifest.put("dexSha256", dexSha);
      manifest.put("files", filesJson);

      String fileName = id + "-" + versionCode + ".mpk";
      File out = new File(outputDir, fileName);
      try (ZipOutputStream zos = new ZipOutputStream(new FileOutputStream(out))) {
        writeZipBytes(zos, "manifest.json", manifest.toString(2).getBytes(StandardCharsets.UTF_8));
        writeZipFile(zos, "classes.dex", dexFile);
        for (Map.Entry<String, File> item : extraFiles.entrySet()) {
          writeZipFile(zos, item.getKey(), item.getValue());
        }
      }
      String sha = sha256File(out);
      return new PackagedPlugin(
          id, "app", versionCode, cleanVersionName, api, fileName, out.length(), sha, out);
    } finally {
      deleteRecursive(stagingDir);
    }
  }

  private static String streamToFileAndHash(InputStream in, File dest) throws Exception {
    MessageDigest md = MessageDigest.getInstance("SHA-256");
    try (FileOutputStream fos = new FileOutputStream(dest)) {
      byte[] buf = new byte[16384];
      int read;
      while ((read = in.read(buf)) != -1) {
        md.update(buf, 0, read);
        fos.write(buf, 0, read);
      }
    }
    return hex(md.digest());
  }

  private static void writeZipBytes(ZipOutputStream zos, String name, byte[] data)
      throws IOException {
    ZipEntry entry = new ZipEntry(name);
    entry.setTime(0L);
    zos.putNextEntry(entry);
    zos.write(data);
    zos.closeEntry();
  }

  private static void writeZipFile(ZipOutputStream zos, String name, File file)
      throws IOException {
    ZipEntry entry = new ZipEntry(name);
    entry.setTime(0L);
    zos.putNextEntry(entry);
    try (InputStream in = new FileInputStream(file)) {
      byte[] buf = new byte[16384];
      int read;
      while ((read = in.read(buf)) != -1) {
        zos.write(buf, 0, read);
      }
    }
    zos.closeEntry();
  }

  private static byte[] readBounded(InputStream in, int maxBytes) throws IOException {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    byte[] buf = new byte[8192];
    int total = 0;
    int read;
    while ((read = in.read(buf)) != -1) {
      int allowed = Math.min(read, maxBytes - total);
      if (allowed > 0) {
        out.write(buf, 0, allowed);
        total += allowed;
      }
      if (total >= maxBytes) break;
    }
    return out.toByteArray();
  }

  private static void copyFile(File src, File dst) throws IOException {
    if (src.getCanonicalPath().equals(dst.getCanonicalPath())) return;
    try (InputStream in = new FileInputStream(src);
        FileOutputStream out = new FileOutputStream(dst)) {
      byte[] buf = new byte[16384];
      int read;
      while ((read = in.read(buf)) != -1) out.write(buf, 0, read);
    }
  }

  private static void deleteRecursive(File file) {
    if (file == null || !file.exists()) return;
    if (file.isDirectory()) {
      File[] children = file.listFiles();
      if (children != null) {
        for (File child : children) deleteRecursive(child);
      }
    }
    file.delete();
  }

  static String sha256Bytes(byte[] data) throws Exception {
    MessageDigest md = MessageDigest.getInstance("SHA-256");
    return hex(md.digest(data));
  }

  static String sha256File(File file) throws Exception {
    MessageDigest md = MessageDigest.getInstance("SHA-256");
    try (InputStream in = new DigestInputStream(new FileInputStream(file), md)) {
      byte[] buf = new byte[16384];
      while (in.read(buf) != -1) {
      }
    }
    return hex(md.digest());
  }

  private static String hex(byte[] digest) {
    StringBuilder sb = new StringBuilder(digest.length * 2);
    for (byte b : digest) sb.append(String.format(Locale.US, "%02x", b & 0xff));
    return sb.toString();
  }
}
