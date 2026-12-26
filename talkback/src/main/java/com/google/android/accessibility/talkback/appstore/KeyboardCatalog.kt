package com.google.android.accessibility.talkback.appstore

import android.content.Context
import com.google.android.accessibility.talkback.actor.gemini.local.ModelDownloader
import com.google.android.accessibility.talkback.update.VpsDistribution
import java.io.File
import java.io.IOException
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
    val category: String? = null,
    val updatedAt: Long? = null,
    val releasedAt: Long? = null,
    val permissions: List<String> = emptyList(),
  ) {
    val isCompatible: Boolean
      get() = minHostApi <= PluginManager.HOST_API_VERSION
  }

  data class PluginRelease(
    val id: String,
    val type: String,
    val module: KeyboardModule?,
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
    val category: String? = null,
    val updatedAt: Long? = null,
    val releasedAt: Long? = null,
    val permissions: List<String> = emptyList(),
  ) {
    val isCompatible: Boolean
      get() = minHostApi <= PluginManager.HOST_API_VERSION

    fun toKeyboardRelease(): Release? {
      val mod = module ?: return null
      return Release(
        module = mod,
        revision = revision,
        versionName = versionName,
        minHostApi = minHostApi,
        fileName = fileName,
        bytes = bytes,
        sha256 = sha256,
        name = name,
        author = author,
        summary = summary,
        description = description,
        highlights = highlights,
        changelog = changelog,
        category = category,
        updatedAt = updatedAt,
        releasedAt = releasedAt,
        permissions = permissions,
      )
    }
  }

  fun fetch(): Map<KeyboardModule, Release> =
    fetchAll().values.mapNotNull { pr -> pr.toKeyboardRelease()?.let { pr.module!! to it } }.toMap()

  fun fetchAll(includeIncompatible: Boolean = false): Map<String, PluginRelease> {
    val manifest = VpsDistribution.catalog(context)
    val releases = parseAll(manifest.getJSONObject("catalog").toString(), PluginManager.HOST_API_VERSION, includeIncompatible)
    for (release in releases.values) {
      val file = VpsDistribution.artifact(manifest, release.fileName)
      if (file.size != release.bytes || file.sha256 != release.sha256) throw IOException("Danh mục không khớp bản kê đã ký.")
    }
    return releases
  }

  fun download(release: Release, progress: (Long) -> Unit = {}): File =
    downloadFile(release.fileName, release.bytes, release.sha256, progress)

  fun downloadPlugin(release: PluginRelease, progress: (Long) -> Unit = {}): File =
    downloadFile(release.fileName, release.bytes, release.sha256, progress)

  private fun downloadFile(
    fileName: String,
    bytes: Long,
    sha256: String,
    progress: (Long) -> Unit,
  ): File {
    val manifest = VpsDistribution.catalog(context)
    val verified = VpsDistribution.artifact(manifest, fileName)
    if (verified.size != bytes || verified.sha256 != sha256) throw IOException("Gói đã thay đổi. Hãy kiểm tra lại.")
    val directory = File(context.cacheDir, "plugin-store/$CATALOG_TAG")
    directory.mkdirs()
    val file = File(directory, fileName)
    val result =
      ModelDownloader { url -> VpsDistribution.authorizedFileConnection(context, url.toString()) }
        .download(
          VpsDistribution.fileUrl(fileName),
          file,
          bytes,
          sha256,
          progress,
          { false },
        )
    if (result != ModelDownloader.Result.Done) throw IOException("Plugin download failed: $result")
    return file
  }

  companion object {
    const val CATALOG_TAG = "plugins-v1"
    private val sha256Pattern = Regex("[a-f0-9]{64}")
    private val pluginIdPattern = Regex("[a-z0-9_-]{2,64}")
    private val fileNamePattern = Regex("[a-zA-Z0-9._-]+\\.mpk")

    private fun JSONObject.optNonBlank(key: String): String? =
      optString(key, "").trim().ifEmpty { null }

    private fun JSONObject.optPositiveLong(key: String): Long? =
      optLong(key, 0L).takeIf { it > 0L }

    private fun JSONObject.optStringList(key: String): List<String> {
      val array = optJSONArray(key) ?: return emptyList()
      val out = mutableListOf<String>()
      for (i in 0 until array.length()) {
        val value = array.optString(i, "").trim()
        if (value.isNotEmpty()) out += value
      }
      return out
    }

    internal fun parse(
      json: String,
      hostApiVersion: Int = PluginManager.HOST_API_VERSION,
    ): Map<KeyboardModule, Release> =
      parseAll(json, hostApiVersion)
        .values
        .mapNotNull { pr -> pr.toKeyboardRelease()?.let { pr.module!! to it } }
        .toMap()

    private val supportedTypes = setOf(
      PluginManager.TYPE_KEYBOARD,
      PluginManager.TYPE_APP,
      PluginManager.TYPE_WEBAPP,
      PluginManager.TYPE_SCRIPT,
      PluginManager.TYPE_FEATURE,
    )

    internal fun parseAll(
      json: String,
      hostApiVersion: Int = PluginManager.HOST_API_VERSION,
      includeIncompatible: Boolean = false,
    ): Map<String, PluginRelease> {
      val catalog = JSONObject(json)
      require(catalog.getInt("schema") == 2) { "Unsupported plugin catalog schema" }
      val plugins = catalog.getJSONObject("plugins")
      val modulesById = KeyboardModule.values().associateBy { it.splitName }
      val out = LinkedHashMap<String, PluginRelease>()
      val keys = plugins.keys()
      while (keys.hasNext()) {
        val pluginId = keys.next()
        require(pluginId.matches(pluginIdPattern)) { "Invalid plugin id: $pluginId" }
        if (!includeIncompatible && pluginId == FeaturePlugins.VISION && hostApiVersion >= FeaturePlugins.STANDALONE_API) continue
        val item = plugins.optJSONObject(pluginId) ?: continue
        val module = modulesById[pluginId]
        val versionCode = item.getInt("versionCode")
        val versionName = item.optString("versionName", versionCode.toString())
        val minHostApi = item.optInt("minHostApi", 1)
        val fileName = item.optString("fileName", "$pluginId-$versionCode.mpk")
        val bytes = item.getLong("bytes")
        val sha256 = item.getString("sha256")
        val defaultType = if (module != null) PluginManager.TYPE_KEYBOARD else PluginManager.TYPE_APP
        if (!includeIncompatible && minHostApi > hostApiVersion) continue
        val type =
          if (item.optBoolean("feature") && minHostApi >= 3 && module == null) {
            PluginManager.TYPE_FEATURE
          } else {
            item.optNonBlank("type") ?: defaultType
          }
        if (type !in supportedTypes) continue
        require(
          versionCode > 0 &&
            minHostApi >= 1 &&
            bytes > 0L &&
            sha256.matches(sha256Pattern) &&
            fileName.matches(fileNamePattern)
        ) {
          "Invalid catalog entry for $pluginId"
        }
        out[pluginId] =
          PluginRelease(
            id = pluginId,
            type = type,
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
            category = item.optNonBlank("category"),
            updatedAt = item.optPositiveLong("updatedAt"),
            releasedAt = item.optPositiveLong("releasedAt"),
            permissions = item.optStringList("permissions"),
          )
      }
      return out
    }
  }
}
