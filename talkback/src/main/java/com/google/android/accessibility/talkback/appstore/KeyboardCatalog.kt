package com.google.android.accessibility.talkback.appstore

import android.content.Context
import android.content.pm.PackageInfo
import androidx.core.content.pm.PackageInfoCompat
import com.google.android.accessibility.talkback.actor.gemini.local.ModelDownloader
import io.meridian.licensing.DistributionEndpoints
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import org.json.JSONObject

internal class KeyboardCatalog(private val context: Context, private val base: BaseRelease) {
  data class BaseRelease(val version: Long, val channel: String) {
    val tag: String get() = "keyboards-$version-$channel"
  }

  data class Release(val module: KeyboardModule, val revision: Int, val bytes: Long, val sha256: String) {
    val fileName: String get() = "${module.splitName}-$revision.apk"
  }

  private val root = DistributionEndpoints.webOrigin() + "/" +
    DistributionEndpoints.dataRepository() + "/releases/download/${base.tag}"

  fun fetch(): Map<KeyboardModule, Release> {
    val connection = URL("$root/catalog.json").openConnection() as HttpURLConnection
    try {
      connection.connectTimeout = 15_000
      connection.readTimeout = 15_000
      connection.useCaches = false
      val bytes = connection.inputStream.use { input ->
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(1024)
        while (true) {
          val count = input.read(buffer)
          if (count < 0) break
          if (output.size() + count > MAX_CATALOG_BYTES) throw IOException("Keyboard catalog too large")
          output.write(buffer, 0, count)
        }
        output.toByteArray()
      }
      return parse(bytes.toString(Charsets.UTF_8), base)
    } finally {
      connection.disconnect()
    }
  }

  fun download(release: Release, progress: (Long) -> Unit = {}): File {
    val directory = File(context.cacheDir, "keyboard-store/${base.tag}")
    val file = File(directory, release.fileName)
    val result = ModelDownloader().download("$root/${release.fileName}", file, release.bytes,
      release.sha256, progress, { false })
    if (result != ModelDownloader.Result.Done) throw IOException("Keyboard download failed: $result")
    return file
  }

  companion object {
    private const val MAX_CATALOG_BYTES = 32_768
    private const val MAX_PACKAGE_BYTES = 32L * 1024 * 1024
    private val sha256Pattern = Regex("[a-f0-9]{64}")

    fun currentBase(context: Context): BaseRelease =
      baseRelease(context.packageManager.getPackageInfo(context.packageName, 0))

    fun baseRelease(info: PackageInfo): BaseRelease = BaseRelease(
      PackageInfoCompat.getLongVersionCode(info),
      if (info.versionName?.endsWith("-dev") == true) "dev" else "stable",
    )

    internal fun parse(json: String, base: BaseRelease): Map<KeyboardModule, Release> {
      val catalog = JSONObject(json)
      require(catalog.getInt("schema") == 1 &&
      catalog.getLong("versionCode") == base.version && catalog.getString("channel") == base.channel)
      val modules = catalog.getJSONObject("modules")
      return KeyboardModule.values().mapNotNull { module ->
        val item = modules.optJSONObject(module.splitName) ?: return@mapNotNull null
        val revision = item.getInt("revision")
        val bytes = item.getLong("bytes")
        val sha256 = item.getString("sha256")
        require(revision > 0 && bytes in 1..MAX_PACKAGE_BYTES && sha256.matches(sha256Pattern))
        module to Release(module, revision, bytes, sha256)
      }.toMap()
    }
  }
}
