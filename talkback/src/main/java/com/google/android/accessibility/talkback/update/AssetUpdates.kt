package com.google.android.accessibility.talkback.update

import android.content.Context
import com.google.android.accessibility.talkback.licensing.DeviceLicenseManager
import com.google.android.accessibility.talkback.licensing.ServerAssetVault
import java.io.ByteArrayOutputStream
import java.io.IOException
import org.json.JSONArray
import org.json.JSONObject

internal object AssetUpdates {
  data class Pack(val category: String, val file: String, val size: Long, val sha256: String)

  private val segment = Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,120}")
  private val digest = Regex("[a-f0-9]{64}")
  private const val MAX_MANIFEST_SIZE = 8 * 1024 * 1024

  private fun valid(pack: Pack): Boolean =
    segment.matches(pack.category) && segment.matches(pack.file) &&
      !pack.category.contains("..") && !pack.file.contains("..") &&
      ServerAssetVault.featureForCategory(pack.category).isNotEmpty() &&
      pack.size > 0 && digest.matches(pack.sha256)

  private fun parse(list: JSONArray): List<Pack> {
    val packs = (0 until list.length()).map { index ->
      val item = list.getJSONObject(index)
      Pack(item.getString("category"), item.getString("file"),
        item.getLong("size"), item.getString("sha256"))
    }
    if (packs.any { !valid(it) } || packs.distinctBy { it.category to it.file }.size != packs.size) {
      throw IOException("Danh sách dữ liệu không hợp lệ.")
    }
    return packs
  }

  internal fun matchingUpdates(
    manifest: JSONObject,
    cached: Map<Pair<String, String>, String?>,
  ): List<Pack> = parse(manifest.getJSONArray("packs")).filter {
    val key = it.category to it.file
    cached.containsKey(key) && cached[key] != it.sha256
  }

  fun fetch(context: Context): List<Pack> {
    val cached = ServerAssetVault.listCachedPacks(context)
      .filter { DeviceLicenseManager.allowsPlugin(context, ServerAssetVault.featureForCategory(it[0]), null) }
      .associate { (category, file) ->
        (category to file) to ServerAssetVault.cachedPackDigest(context, category, file)
      }
    if (cached.isEmpty()) return emptyList()
    val connection = ServerAssetVault.openVpsAssetConnection(
      context, "https://vps.meridian.local/api/v1/assets/manifest"
    )
    val manifest = try {
      connection.connectTimeout = 10_000
      connection.readTimeout = 15_000
      if (connection.responseCode != 200) throw IOException("Không kiểm tra được dữ liệu tính năng.")
      val bytes = ByteArrayOutputStream()
      connection.inputStream.use { input ->
        val buffer = ByteArray(8192)
        while (true) {
          val count = input.read(buffer)
          if (count < 0) break
          if (bytes.size() + count > MAX_MANIFEST_SIZE) throw IOException("Danh sách dữ liệu quá lớn.")
          bytes.write(buffer, 0, count)
        }
      }
      VpsDistribution.verifyEnvelope(JSONObject(bytes.toString("UTF-8")).getJSONObject("signed_manifest").toString())
    } finally {
      connection.disconnect()
    }
    return matchingUpdates(manifest, cached)
  }

  fun install(context: Context, pack: Pack) {
    check(valid(pack))
    ServerAssetVault.updateCachedPack(context, pack.category, pack.file, pack.sha256, pack.size)
  }

  fun encode(packs: List<Pack>): String = JSONArray().apply {
    packs.forEach { pack ->
      put(JSONObject().put("category", pack.category).put("file", pack.file)
        .put("size", pack.size).put("sha256", pack.sha256))
    }
  }.toString()

  fun decode(json: String): List<Pack> = parse(JSONArray(json))
}
