package com.sandfly.offlinelicenser;

import android.util.Base64;
import io.meridian.licensing.DistributionEndpoints;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import javax.net.ssl.HttpsURLConnection;
import org.json.JSONArray;
import org.json.JSONObject;

final class StoreCatalogClient {
  static final String RELEASE_TAG = "plugins-v1";
  static final String CATALOG_ASSET = "catalog.json";
  static final String BUILD_WORKFLOW = "build-plugins.yml";

  static final class AppEntry {
    final String id;
    int versionCode;
    String versionName;
    int minHostApi;
    String fileName;
    long bytes;
    String sha256;
    String name;
    String author;
    String summary;
    String description;
    String highlights;
    String changelog;

    AppEntry(String id) {
      this.id = id;
      this.versionCode = 1;
      this.versionName = "1.0.0";
      this.minHostApi = 1;
      this.fileName = "";
      this.sha256 = "";
      this.name = id;
      this.author = "";
      this.summary = "";
      this.description = "";
      this.highlights = "";
      this.changelog = "";
    }

    JSONObject toJson() throws Exception {
      JSONObject obj = new JSONObject();
      obj.put("versionCode", versionCode);
      obj.put("versionName", versionName);
      obj.put("minHostApi", minHostApi);
      obj.put("fileName", fileName);
      obj.put("bytes", bytes);
      obj.put("sha256", sha256);
      if (!name.isEmpty()) obj.put("name", name);
      if (!author.isEmpty()) obj.put("author", author);
      if (!summary.isEmpty()) obj.put("summary", summary);
      if (!description.isEmpty()) obj.put("description", description);
      if (!highlights.isEmpty()) obj.put("highlights", highlights);
      if (!changelog.isEmpty()) obj.put("changelog", changelog);
      return obj;
    }

    static AppEntry fromJson(String id, JSONObject obj) {
      AppEntry e = new AppEntry(id);
      e.versionCode = obj.optInt("versionCode", 1);
      e.versionName = obj.optString("versionName", String.valueOf(e.versionCode));
      e.minHostApi = obj.optInt("minHostApi", 1);
      e.fileName = obj.optString("fileName", id + "-" + e.versionCode + ".mpk");
      e.bytes = obj.optLong("bytes", 0L);
      e.sha256 = obj.optString("sha256", "");
      e.name = obj.optString("name", id);
      e.author = obj.optString("author", "");
      e.summary = obj.optString("summary", "");
      e.description = obj.optString("description", "");
      e.highlights = obj.optString("highlights", "");
      e.changelog = obj.optString("changelog", "");
      return e;
    }
  }

  private StoreCatalogClient() {}

  static List<AppEntry> fetchCatalog(String token) throws Exception {
    JSONObject catalog = fetchRawCatalog(token);
    JSONObject plugins = catalog.optJSONObject("plugins");
    List<AppEntry> list = new ArrayList<>();
    if (plugins == null) return list;
    Iterator<String> keys = plugins.keys();
    while (keys.hasNext()) {
      String id = keys.next();
      JSONObject item = plugins.optJSONObject(id);
      if (item != null) list.add(AppEntry.fromJson(id, item));
    }
    list.sort((a, b) -> a.name.compareToIgnoreCase(b.name));
    return list;
  }

  static void saveMetadata(String token, AppEntry entry) throws Exception {
    requirePluginId(entry.id);
    JSONObject release = getOrCreateRelease(token);
    JSONObject catalog = fetchRawCatalog(token);
    JSONObject plugins = catalog.optJSONObject("plugins");
    if (plugins == null) {
      plugins = new JSONObject();
      catalog.put("plugins", plugins);
    }
    plugins.put(entry.id, entry.toJson());
    replaceReleaseAsset(
        token,
        release,
        CATALOG_ASSET,
        "application/json",
        catalog.toString(2).getBytes(StandardCharsets.UTF_8));
  }

  static void publishPackage(String token, PluginPackager.PackagedPlugin pkg, AppEntry entry)
      throws Exception {
    requirePluginId(entry.id);
    JSONObject release = getOrCreateRelease(token);
    byte[] pkgBytes = readFileBytes(pkg.file);
    replaceReleaseAsset(token, release, pkg.fileName, "application/octet-stream", pkgBytes);

    entry.versionCode = pkg.versionCode;
    entry.versionName = pkg.versionName;
    entry.minHostApi = pkg.minHostApi;
    entry.fileName = pkg.fileName;
    entry.bytes = pkg.bytes;
    entry.sha256 = pkg.sha256;

    JSONObject refreshed = getOrCreateRelease(token);
    JSONObject catalog = fetchRawCatalog(token);
    JSONObject plugins = catalog.optJSONObject("plugins");
    if (plugins == null) {
      plugins = new JSONObject();
      catalog.put("plugins", plugins);
    }
    plugins.put(entry.id, entry.toJson());
    replaceReleaseAsset(
        token,
        refreshed,
        CATALOG_ASSET,
        "application/json",
        catalog.toString(2).getBytes(StandardCharsets.UTF_8));
  }

  static void deleteApp(String token, String pluginId, String fileName) throws Exception {
    requirePluginId(pluginId);
    JSONObject release = getOrCreateRelease(token);
    if (fileName != null && !fileName.isEmpty()) {
      deleteAssetIfExists(token, release, fileName);
    }
    JSONObject catalog = fetchRawCatalog(token);
    JSONObject plugins = catalog.optJSONObject("plugins");
    if (plugins != null) {
      plugins.remove(pluginId);
    }
    replaceReleaseAsset(
        token,
        release,
        CATALOG_ASSET,
        "application/json",
        catalog.toString(2).getBytes(StandardCharsets.UTF_8));
  }

  static void uploadSourceAndBuild(String token, File zipFile, AppEntry entry) throws Exception {
    requirePluginId(entry.id);
    byte[] zipBytes = readFileBytes(zipFile);
    String repoPath = "keyboard-modules/" + entry.id + "/source.zip";
    putRepoFile(token, repoPath, zipBytes, "Upload source package for " + entry.id);

    JSONObject metaJson = new JSONObject();
    metaJson.put("id", entry.id);
    metaJson.put("name", entry.name);
    metaJson.put("author", entry.author);
    metaJson.put("summary", entry.summary);
    metaJson.put("description", entry.description);
    metaJson.put("highlights", entry.highlights);
    metaJson.put("changelog", entry.changelog);
    putRepoFile(
        token,
        "keyboard-modules/" + entry.id + "/store-meta.json",
        metaJson.toString(2).getBytes(StandardCharsets.UTF_8),
        "Update store metadata for " + entry.id);

    JSONObject dispatch = new JSONObject();
    dispatch.put("ref", "main");
    JSONObject inputs = new JSONObject();
    inputs.put("plugin_id", entry.id);
    dispatch.put("inputs", inputs);
    String url =
        DistributionEndpoints.apiDataRepository()
            + "/actions/workflows/"
            + BUILD_WORKFLOW
            + "/dispatches";
    apiJson("POST", url, token, dispatch);
  }

  private static void requirePluginId(String id) {
    if (!PluginPackager.isValidPluginId(id)) {
      throw new IllegalArgumentException("Mã gói chỉ gồm chữ thường, số, gạch dưới hoặc gạch ngang.");
    }
  }

  private static JSONObject fetchRawCatalog(String token) throws Exception {
    String url =
        DistributionEndpoints.webOrigin()
            + "/"
            + DistributionEndpoints.dataRepository()
            + "/releases/download/"
            + RELEASE_TAG
            + "/"
            + CATALOG_ASSET;
    HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
    try {
      conn.setConnectTimeout(15_000);
      conn.setReadTimeout(15_000);
      conn.setUseCaches(false);
      conn.setRequestProperty("User-Agent", "Meridian-Admin");
      if (token != null && !token.isEmpty()) {
        conn.setRequestProperty("Authorization", "Bearer " + token);
      }
      int status = conn.getResponseCode();
      if (status == 404) {
        JSONObject empty = new JSONObject();
        empty.put("schema", 2);
        empty.put("plugins", new JSONObject());
        return empty;
      }
      if (status < 200 || status >= 300) {
        throw new IOException("Không tải được danh mục (" + status + ").");
      }
      byte[] bytes = readStream(conn.getInputStream(), 262_144);
      JSONObject obj = new JSONObject(new String(bytes, StandardCharsets.UTF_8));
      if (!obj.has("schema")) obj.put("schema", 2);
      if (!obj.has("plugins")) obj.put("plugins", new JSONObject());
      return obj;
    } finally {
      conn.disconnect();
    }
  }

  private static JSONObject getOrCreateRelease(String token) throws Exception {
    String tagUrl = DistributionEndpoints.apiDataRepository() + "/releases/tags/" + RELEASE_TAG;
    try {
      return apiJson("GET", tagUrl, token, null);
    } catch (IOException notFound) {
      JSONObject create = new JSONObject();
      create.put("tag_name", RELEASE_TAG);
      create.put("name", "Meridian Plugins v1");
      create.put("draft", false);
      create.put("prerelease", false);
      return apiJson("POST", DistributionEndpoints.apiDataRepository() + "/releases", token, create);
    }
  }

  private static void deleteAssetIfExists(String token, JSONObject release, String assetName)
      throws Exception {
    JSONArray assets = release.optJSONArray("assets");
    if (assets == null) return;
    for (int i = 0; i < assets.length(); i++) {
      JSONObject asset = assets.getJSONObject(i);
      if (assetName.equals(asset.optString("name"))) {
        long assetId = asset.getLong("id");
        String delUrl = DistributionEndpoints.apiDataRepository() + "/releases/assets/" + assetId;
        apiNoBody("DELETE", delUrl, token);
      }
    }
  }

  private static void replaceReleaseAsset(
      String token, JSONObject release, String assetName, String contentType, byte[] data)
      throws Exception {
    deleteAssetIfExists(token, release, assetName);
    String uploadTemplate = release.getString("upload_url");
    int brace = uploadTemplate.indexOf('{');
    String baseUpload = brace >= 0 ? uploadTemplate.substring(0, brace) : uploadTemplate;
    String uploadUrl = baseUpload + "?name=" + URLEncoder.encode(assetName, "UTF-8");
    HttpsURLConnection conn = (HttpsURLConnection) new URL(uploadUrl).openConnection();
    try {
      conn.setConnectTimeout(20_000);
      conn.setReadTimeout(60_000);
      conn.setRequestMethod("POST");
      conn.setDoOutput(true);
      conn.setRequestProperty("Accept", "application/vnd.github+json");
      conn.setRequestProperty("Authorization", "Bearer " + token);
      conn.setRequestProperty("Content-Type", contentType);
      conn.setRequestProperty("User-Agent", "Meridian-Admin");
      conn.setFixedLengthStreamingMode(data.length);
      try (OutputStream out = conn.getOutputStream()) {
        out.write(data);
      }
      int status = conn.getResponseCode();
      if (status < 200 || status >= 300) {
        throw new IOException("Không tải được tệp lên kho (" + status + ").");
      }
    } finally {
      conn.disconnect();
    }
  }

  private static void putRepoFile(String token, String path, byte[] data, String message)
      throws Exception {
    String url = DistributionEndpoints.apiDataRepository() + "/contents/" + path;
    String existingSha = null;
    try {
      JSONObject current = apiJson("GET", url, token, null);
      existingSha = current.optString("sha", null);
    } catch (IOException ignored) {
    }
    JSONObject body = new JSONObject();
    body.put("message", message);
    body.put("content", Base64.encodeToString(data, Base64.NO_WRAP));
    if (existingSha != null && !existingSha.isEmpty()) {
      body.put("sha", existingSha);
    }
    apiJson("PUT", url, token, body);
  }

  private static JSONObject apiJson(String method, String url, String token, JSONObject body)
      throws Exception {
    HttpsURLConnection conn = (HttpsURLConnection) new URL(url).openConnection();
    try {
      conn.setInstanceFollowRedirects(false);
      conn.setConnectTimeout(15_000);
      conn.setReadTimeout(30_000);
      conn.setRequestMethod(method);
      conn.setRequestProperty("Accept", "application/vnd.github+json");
      conn.setRequestProperty("X-GitHub-Api-Version", "2022-11-28");
      conn.setRequestProperty("User-Agent", "Meridian-Admin");
      if (token != null && !token.isEmpty()) {
        conn.setRequestProperty("Authorization", "Bearer " + token);
      }
      if (body != null) {
        byte[] bytes = body.toString().getBytes(StandardCharsets.UTF_8);
        conn.setDoOutput(true);
        conn.setRequestProperty("Content-Type", "application/json");
        conn.setFixedLengthStreamingMode(bytes.length);
        try (OutputStream out = conn.getOutputStream()) {
          out.write(bytes);
        }
      }
      int status = conn.getResponseCode();
      if (status == 401 || status == 403) {
        throw new IllegalStateException("Token không có quyền ghi vào kho " + DistributionEndpoints.dataRepositoryName() + ".");
      }
      if (status < 200 || status >= 300) {
        throw new IOException("Lỗi GitHub (" + status + ").");
      }
      if (status == 204) return new JSONObject();
      byte[] response = readStream(conn.getInputStream(), 524_288);
      if (response.length == 0) return new JSONObject();
      return new JSONObject(new String(response, StandardCharsets.UTF_8));
    } finally {
      conn.disconnect();
    }
  }

  private static void apiNoBody(String method, String url, String token) throws Exception {
    apiJson(method, url, token, null);
  }

  private static byte[] readFileBytes(File file) throws IOException {
    try (InputStream in = new FileInputStream(file)) {
      return readStream(in, 34L * 1024L * 1024L);
    }
  }

  private static byte[] readStream(InputStream in, long maxBytes) throws IOException {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    byte[] buf = new byte[8192];
    long total = 0;
    int read;
    while ((read = in.read(buf)) != -1) {
      total += read;
      if (total > maxBytes) throw new IOException("Dữ liệu vượt giới hạn.");
      out.write(buf, 0, read);
    }
    return out.toByteArray();
  }
}
