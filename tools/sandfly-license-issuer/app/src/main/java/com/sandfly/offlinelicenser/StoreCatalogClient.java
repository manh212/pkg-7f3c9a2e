package com.sandfly.offlinelicenser;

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
  static final String SOURCE_RELEASE_TAG = "plugin-sources-v1";
  static final String CATALOG_ASSET = "catalog.json";
  static final String BUILD_WORKFLOW = "build-plugins.yml";
  private static final int MAX_LOG_BYTES = 160 * 1024;

  static final class AppEntry {
    final String id;
    String type;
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
      this.type = "app";
      this.versionCode = 1;
      this.versionName = "1.0.1";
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
      if (type != null && !type.isEmpty()) obj.put("type", type);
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
      e.type = obj.optString("type", "app");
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

  static final class BuildRun {
    final long id;
    final String repoApiRoot;
    final String repoLabel;
    final String workflowName;
    final String displayTitle;
    final String status;
    final String conclusion;
    final String updatedAt;
    final String htmlUrl;

    BuildRun(
        long id,
        String repoApiRoot,
        String repoLabel,
        String workflowName,
        String displayTitle,
        String status,
        String conclusion,
        String updatedAt,
        String htmlUrl) {
      this.id = id;
      this.repoApiRoot = repoApiRoot;
      this.repoLabel = repoLabel;
      this.workflowName = workflowName;
      this.displayTitle = displayTitle;
      this.status = status;
      this.conclusion = conclusion;
      this.updatedAt = updatedAt;
      this.htmlUrl = htmlUrl;
    }

    boolean isRunning() {
      return "queued".equals(status) || "in_progress".equals(status) || "waiting".equals(status);
    }

    boolean isFailure() {
      return "completed".equals(status)
          && ("failure".equals(conclusion)
              || "timed_out".equals(conclusion)
              || "startup_failure".equals(conclusion));
    }

    boolean isSuccess() {
      return "completed".equals(status) && "success".equals(conclusion);
    }

    String statusLabel() {
      if (isRunning()) return "Đang xây dựng";
      if (isSuccess()) return "Thành công";
      if (isFailure()) return "Thất bại";
      if ("cancelled".equals(conclusion)) return "Đã hủy";
      if ("skipped".equals(conclusion)) return "Bỏ qua";
      return status.isEmpty() ? "Không rõ" : status;
    }
  }

  static final class BuildJob {
    final long id;
    final String name;
    final String status;
    final String conclusion;
    final List<String> failedSteps;

    BuildJob(long id, String name, String status, String conclusion, List<String> failedSteps) {
      this.id = id;
      this.name = name;
      this.status = status;
      this.conclusion = conclusion;
      this.failedSteps = failedSteps;
    }

    boolean isFailure() {
      return "failure".equals(conclusion) || "timed_out".equals(conclusion);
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
    JSONObject release = getOrCreateRelease(token, RELEASE_TAG, "Meridian Plugins v1", false);
    JSONObject catalog = fetchRawCatalog(token);
    JSONObject plugins = catalog.optJSONObject("plugins");
    if (plugins == null) {
      plugins = new JSONObject();
      catalog.put("plugins", plugins);
    }
    plugins.put(entry.id, entry.toJson());
    replaceReleaseAssetBytes(
        token,
        release,
        CATALOG_ASSET,
        "application/json",
        catalog.toString(2).getBytes(StandardCharsets.UTF_8));
  }

  static void publishPackage(String token, PluginPackager.PackagedPlugin pkg, AppEntry entry)
      throws Exception {
    requirePluginId(entry.id);
    JSONObject release = getOrCreateRelease(token, RELEASE_TAG, "Meridian Plugins v1", false);
    replaceReleaseAssetFile(token, release, pkg.fileName, "application/octet-stream", pkg.file);

    entry.type = pkg.type;
    entry.versionCode = pkg.versionCode;
    entry.versionName = pkg.versionName;
    entry.minHostApi = pkg.minHostApi;
    entry.fileName = pkg.fileName;
    entry.bytes = pkg.bytes;
    entry.sha256 = pkg.sha256;

    JSONObject refreshed = getOrCreateRelease(token, RELEASE_TAG, "Meridian Plugins v1", false);
    JSONObject catalog = fetchRawCatalog(token);
    JSONObject plugins = catalog.optJSONObject("plugins");
    if (plugins == null) {
      plugins = new JSONObject();
      catalog.put("plugins", plugins);
    }
    plugins.put(entry.id, entry.toJson());
    replaceReleaseAssetBytes(
        token,
        refreshed,
        CATALOG_ASSET,
        "application/json",
        catalog.toString(2).getBytes(StandardCharsets.UTF_8));
  }

  static void deleteApp(String token, String pluginId, String fileName) throws Exception {
    requirePluginId(pluginId);
    JSONObject release = getOrCreateRelease(token, RELEASE_TAG, "Meridian Plugins v1", false);
    if (fileName != null && !fileName.isEmpty()) {
      deleteAssetIfExists(token, release, fileName);
    }
    JSONObject catalog = fetchRawCatalog(token);
    JSONObject plugins = catalog.optJSONObject("plugins");
    if (plugins != null) {
      plugins.remove(pluginId);
    }
    replaceReleaseAssetBytes(
        token,
        release,
        CATALOG_ASSET,
        "application/json",
        catalog.toString(2).getBytes(StandardCharsets.UTF_8));
  }

  static void uploadSourceAndBuild(String token, File zipFile, AppEntry entry) throws Exception {
    requirePluginId(entry.id);
    JSONObject sourceRelease =
        getOrCreateRelease(token, SOURCE_RELEASE_TAG, "Meridian Plugin Sources (v1)", true);
    replaceReleaseAssetFile(
        token, sourceRelease, entry.id + "-source.zip", "application/zip", zipFile);

    JSONObject metaJson = new JSONObject();
    metaJson.put("id", entry.id);
    metaJson.put("type", entry.type == null || entry.type.isEmpty() ? "app" : entry.type);
    metaJson.put("versionCode", entry.versionCode);
    metaJson.put("versionName", entry.versionName);
    metaJson.put("minHostApi", entry.minHostApi);
    metaJson.put("name", entry.name);
    metaJson.put("author", entry.author);
    metaJson.put("summary", entry.summary);
    metaJson.put("description", entry.description);
    metaJson.put("highlights", entry.highlights);
    metaJson.put("changelog", entry.changelog);
    JSONObject refreshedSource =
        getOrCreateRelease(token, SOURCE_RELEASE_TAG, "Meridian Plugin Sources (v1)", true);
    replaceReleaseAssetBytes(
        token,
        refreshedSource,
        entry.id + "-meta.json",
        "application/json",
        metaJson.toString(2).getBytes(StandardCharsets.UTF_8));

    JSONObject dispatch = new JSONObject();
    dispatch.put("ref", "master");
    JSONObject inputs = new JSONObject();
    inputs.put("plugin_id", entry.id);
    if (entry.versionCode > 0) {
      inputs.put("version_code", String.valueOf(entry.versionCode));
    }
    inputs.put("source_release", SOURCE_RELEASE_TAG);
    dispatch.put("inputs", inputs);
    String url =
        DistributionEndpoints.apiDataRepository()
            + "/actions/workflows/"
            + BUILD_WORKFLOW
            + "/dispatches";
    apiJson("POST", url, token, dispatch);
  }

  static List<BuildRun> fetchRecentBuilds(String mainToken, String dataToken) throws Exception {
    List<BuildRun> combined = new ArrayList<>();
    Exception lastError = null;
    try {
      combined.addAll(
          fetchRepoBuilds(
              DistributionEndpoints.apiDataRepository(),
              "Kho dữ liệu (" + DistributionEndpoints.dataRepositoryName() + ")",
              dataToken));
    } catch (Exception e) {
      lastError = e;
    }
    try {
      combined.addAll(
          fetchRepoBuilds(
              DistributionEndpoints.apiRepository(),
              "Kho chính (" + DistributionEndpoints.repositoryName() + ")",
              mainToken));
    } catch (Exception e) {
      lastError = e;
    }
    if (combined.isEmpty() && lastError != null) {
      throw lastError;
    }
    combined.sort((a, b) -> b.updatedAt.compareTo(a.updatedAt));
    return combined;
  }

  private static List<BuildRun> fetchRepoBuilds(String repoApiRoot, String repoLabel, String token)
      throws Exception {
    JSONObject resp = apiJson("GET", repoApiRoot + "/actions/runs?per_page=10", token, null);
    JSONArray arr = resp.optJSONArray("workflow_runs");
    List<BuildRun> out = new ArrayList<>();
    if (arr == null) return out;
    for (int i = 0; i < arr.length(); i++) {
      JSONObject item = arr.optJSONObject(i);
      if (item == null) continue;
      out.add(
          new BuildRun(
              item.getLong("id"),
              repoApiRoot,
              repoLabel,
              item.optString("name", "Workflow"),
              item.optString("display_title", ""),
              item.optString("status", ""),
              item.optString("conclusion", ""),
              item.optString("updated_at", ""),
              item.optString("html_url", "")));
    }
    return out;
  }

  static List<BuildJob> fetchRunJobs(String token, BuildRun run) throws Exception {
    JSONObject resp = apiJson("GET", run.repoApiRoot + "/actions/runs/" + run.id + "/jobs", token, null);
    JSONArray arr = resp.optJSONArray("jobs");
    List<BuildJob> out = new ArrayList<>();
    if (arr == null) return out;
    for (int i = 0; i < arr.length(); i++) {
      JSONObject item = arr.optJSONObject(i);
      if (item == null) continue;
      List<String> failedSteps = new ArrayList<>();
      JSONArray steps = item.optJSONArray("steps");
      if (steps != null) {
        for (int j = 0; j < steps.length(); j++) {
          JSONObject step = steps.optJSONObject(j);
          if (step != null && "failure".equals(step.optString("conclusion"))) {
            failedSteps.add(step.optString("name", "Bước không rõ"));
          }
        }
      }
      out.add(
          new BuildJob(
              item.getLong("id"),
              item.optString("name", "Job"),
              item.optString("status", ""),
              item.optString("conclusion", ""),
              failedSteps));
    }
    return out;
  }

  static String fetchJobLog(String token, BuildRun run, long jobId) throws Exception {
    String url = run.repoApiRoot + "/actions/jobs/" + jobId + "/logs";
    HttpsURLConnection conn = (HttpsURLConnection) new URL(url).openConnection();
    String redirectUrl = null;
    try {
      conn.setInstanceFollowRedirects(false);
      conn.setConnectTimeout(15_000);
      conn.setReadTimeout(30_000);
      conn.setRequestMethod("GET");
      conn.setRequestProperty("Accept", "application/vnd.github+json");
      conn.setRequestProperty("X-GitHub-Api-Version", "2022-11-28");
      conn.setRequestProperty("User-Agent", "Meridian-Admin");
      if (token != null && !token.isEmpty()) {
        conn.setRequestProperty("Authorization", "Bearer " + token);
      }
      int status = conn.getResponseCode();
      if (status == 301 || status == 302 || status == 303 || status == 307 || status == 308) {
        redirectUrl = conn.getHeaderField("Location");
      } else if (status >= 200 && status < 300) {
        return readTailText(conn.getInputStream(), MAX_LOG_BYTES);
      } else {
        throw new IOException("Không tải được nhật ký xây dựng (" + status + ").");
      }
    } finally {
      conn.disconnect();
    }
    if (redirectUrl == null || redirectUrl.isEmpty()) {
      throw new IOException("Không nhận được đường dẫn nhật ký.");
    }
    HttpURLConnection logConn = (HttpURLConnection) new URL(redirectUrl).openConnection();
    try {
      logConn.setConnectTimeout(15_000);
      logConn.setReadTimeout(45_000);
      logConn.setRequestProperty("User-Agent", "Meridian-Admin");
      int status = logConn.getResponseCode();
      if (status < 200 || status >= 300) {
        throw new IOException("Không đọc được nội dung nhật ký (" + status + ").");
      }
      return readTailText(logConn.getInputStream(), MAX_LOG_BYTES);
    } finally {
      logConn.disconnect();
    }
  }

  private static String readTailText(InputStream in, int maxBytes) throws IOException {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    byte[] buf = new byte[8192];
    int read;
    while ((read = in.read(buf)) != -1) {
      out.write(buf, 0, read);
      if (out.size() > maxBytes * 2) {
        byte[] current = out.toByteArray();
        out.reset();
        out.write(current, current.length - maxBytes, maxBytes);
      }
    }
    byte[] all = out.toByteArray();
    if (all.length > maxBytes) {
      return new String(all, all.length - maxBytes, maxBytes, StandardCharsets.UTF_8);
    }
    return new String(all, StandardCharsets.UTF_8);
  }

  private static void requirePluginId(String id) {
    if (!PluginPackager.isValidPluginId(id)) {
      throw new IllegalArgumentException(
          "Mã gói chỉ gồm chữ thường, số, gạch dưới hoặc gạch ngang.");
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
      byte[] bytes = readStream(conn.getInputStream(), 2 * 1024 * 1024);
      JSONObject obj = new JSONObject(new String(bytes, StandardCharsets.UTF_8));
      if (!obj.has("schema")) obj.put("schema", 2);
      if (!obj.has("plugins")) obj.put("plugins", new JSONObject());
      return obj;
    } finally {
      conn.disconnect();
    }
  }

  private static JSONObject getOrCreateRelease(
      String token, String tag, String title, boolean prerelease) throws Exception {
    String tagUrl = DistributionEndpoints.apiDataRepository() + "/releases/tags/" + tag;
    try {
      return apiJson("GET", tagUrl, token, null);
    } catch (IOException notFound) {
      JSONObject create = new JSONObject();
      create.put("tag_name", tag);
      create.put("name", title);
      create.put("draft", false);
      create.put("prerelease", prerelease);
      return apiJson(
          "POST", DistributionEndpoints.apiDataRepository() + "/releases", token, create);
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

  private static void replaceReleaseAssetBytes(
      String token, JSONObject release, String assetName, String contentType, byte[] data)
      throws Exception {
    deleteAssetIfExists(token, release, assetName);
    String uploadUrl = buildUploadUrl(release, assetName);
    HttpsURLConnection conn = (HttpsURLConnection) new URL(uploadUrl).openConnection();
    try {
      conn.setConnectTimeout(20_000);
      conn.setReadTimeout(120_000);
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

  private static void replaceReleaseAssetFile(
      String token, JSONObject release, String assetName, String contentType, File file)
      throws Exception {
    deleteAssetIfExists(token, release, assetName);
    String uploadUrl = buildUploadUrl(release, assetName);
    HttpsURLConnection conn = (HttpsURLConnection) new URL(uploadUrl).openConnection();
    try {
      conn.setConnectTimeout(30_000);
      conn.setReadTimeout(300_000);
      conn.setRequestMethod("POST");
      conn.setDoOutput(true);
      conn.setRequestProperty("Accept", "application/vnd.github+json");
      conn.setRequestProperty("Authorization", "Bearer " + token);
      conn.setRequestProperty("Content-Type", contentType);
      conn.setRequestProperty("User-Agent", "Meridian-Admin");
      conn.setFixedLengthStreamingMode(file.length());
      try (InputStream in = new FileInputStream(file);
          OutputStream out = conn.getOutputStream()) {
        byte[] buf = new byte[32768];
        int read;
        while ((read = in.read(buf)) != -1) {
          out.write(buf, 0, read);
        }
      }
      int status = conn.getResponseCode();
      if (status < 200 || status >= 300) {
        throw new IOException("Không tải được tệp lên kho (" + status + ").");
      }
    } finally {
      conn.disconnect();
    }
  }

  private static String buildUploadUrl(JSONObject release, String assetName) throws Exception {
    String uploadTemplate = release.getString("upload_url");
    int brace = uploadTemplate.indexOf('{');
    String baseUpload = brace >= 0 ? uploadTemplate.substring(0, brace) : uploadTemplate;
    return baseUpload + "?name=" + URLEncoder.encode(assetName, "UTF-8");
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
        throw new IllegalStateException(
            "Token không có quyền truy cập kho " + DistributionEndpoints.dataRepositoryName() + ".");
      }
      if (status < 200 || status >= 300) {
        throw new IOException("Lỗi GitHub (" + status + ").");
      }
      if (status == 204) return new JSONObject();
      byte[] response = readStream(conn.getInputStream(), 2 * 1024 * 1024);
      if (response.length == 0) return new JSONObject();
      return new JSONObject(new String(response, StandardCharsets.UTF_8));
    } finally {
      conn.disconnect();
    }
  }

  private static void apiNoBody(String method, String url, String token) throws Exception {
    apiJson(method, url, token, null);
  }

  private static byte[] readStream(InputStream in, long maxBytes) throws IOException {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    byte[] buf = new byte[8192];
    long total = 0;
    int read;
    while ((read = in.read(buf)) != -1) {
      total += read;
      if (total > maxBytes) throw new IOException("Dữ liệu phản hồi vượt giới hạn.");
      out.write(buf, 0, read);
    }
    return out.toByteArray();
  }
}
