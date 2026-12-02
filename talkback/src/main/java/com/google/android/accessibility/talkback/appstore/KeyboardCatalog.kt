package com.google.android.accessibility.talkback.appstore

import android.content.Context
import com.google.android.accessibility.talkback.actor.gemini.local.ModelDownloader
import io.meridian.licensing.DistributionEndpoints
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import org.json.JSONObject

internal class KeyboardCatalog(private val context: Context) {
  data class Release(
    val module: KeyboardModule,
    val revision: Int,
    val versionName: String,
    val minHostApi: Int,
    val fileName: String,
    val bytes: Long,
    val sha256: String,
    val name: String? = null,
    val author: String? = null,
    val summary: String? = null,
    val description: String? = null,
    val highlights: String? = null,
    val changelog: String? = null,
  )

  private val root =
    DistributionEndpoints.webOrigin() +
      "/" +
      DistributionEndpoints.dataRepository() +
      "/releases/download/$CATALOG_TAG"

  fun fetch(): Map<KeyboardModule, Release> {
    val connection = URL("$root/catalog.json").openConnection() as HttpURLConnection
    try {
      connection.connectTimeout = 15_000
      connection.readTimeout = 15_000
      connection.useCaches = false
      val bytes =
        connection.inputStream.use { input ->
          val output = ByteArrayOutputStream()
          val buffer = ByteArray(1024)
          while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            if (output.size() + count > MAX_CATALOG_BYTES) {
              throw IOException("Plugin catalog too large")
            }
            output.write(buffer, 0, count)
          }
          output.toByteArray()
        }
      return parse(bytes.toString(Charsets.UTF_8), PluginManager.HOST_API_VERSION)
    } finally {
      connection.disconnect()
    }
  }

  fun download(release: Release, progress: (Long) -> Unit = {}): File {
    val directory = File(context.cacheDir, "plugin-store/$CATALOG_TAG")
    directory.mkdirs()
    val file = File(directory, release.fileName)
    val result =
      ModelDownloader()
        .download(
          "$root/${release.fileName}",
          file,
          release.bytes,
          release.sha256,
          progress,
          { false },
        )
    if (result != ModelDownloader.Result.Done) throw IOException("Plugin download failed: $result")
    return file
  }

  companion object {
    const val CATALOG_TAG = "plugins-v1"
    private const val MAX_CATALOG_BYTES = 131_072
    private const val MAX_PACKAGE_BYTES = 32L * 1024 * 1024
    private val sha256Pattern = Regex("[a-f0-9]{64}")
    private val fileNamePattern = Regex("[a-zA-Z0-9._-]+\\.mpk")

    private fun JSONObject.optNonBlank(key: String): String? =
      optString(key, "").trim().ifEmpty { null }

    internal fun parse(
      json: String,
      hostApiVersion: Int = PluginManager.HOST_API_VERSION,
    ): Map<KeyboardModule, Release> {
      val catalog = JSONObject(json)
      require(catalog.getInt("schema") == 2) { "Unsupported plugin catalog schema" }
      val plugins = catalog.getJSONObject("plugins")
      return KeyboardModule.values()
        .mapNotNull { module ->
          val item = plugins.optJSONObject(module.splitName) ?: return@mapNotNull null
          val versionCode = item.getInt("versionCode")
          val versionName = item.optString("versionName", versionCode.toString())
          val minHostApi = item.optInt("minHostApi", 1)
          val fileName = item.optString("fileName", "${module.splitName}-$versionCode.mpk")
          val bytes = item.getLong("bytes")
          val sha256 = item.getString("sha256")
          require(
            versionCode > 0 &&
              minHostApi >= 1 &&
              bytes in 1..MAX_PACKAGE_BYTES &&
              sha256.matches(sha256Pattern) &&
              fileName.matches(fileNamePattern)
          ) {
            "Invalid catalog entry for ${module.splitName}"
          }
          if (minHostApi > hostApiVersion) return@mapNotNull null
          module to
            Release(
              module = module,
              revision = versionCode,
              versionName = versionName,
              minHostApi = minHostApi,
              fileName = fileName,
              bytes = bytes,
              sha256 = sha256,
              name = item.optNonBlank("name"),
              author = item.optNonBlank("author"),
              summary = item.optNonBlank("summary"),
              description = item.optNonBlank("description"),
              highlights = item.optNonBlank("highlights"),
              changelog = item.optNonBlank("changelog"),
            )
        }
        .toMap()
    }
  }
}
