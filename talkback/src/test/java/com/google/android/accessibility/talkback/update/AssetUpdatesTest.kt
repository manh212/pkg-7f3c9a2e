package com.google.android.accessibility.talkback.update

import java.io.IOException
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class AssetUpdatesTest {
  private fun pack(category: String, name: String, hash: String) =
    JSONObject().put("category", category).put("file", name).put("size", 42L).put("sha256", hash)

  @Test fun selectsOnlyPreviouslyDownloadedChangedPacks() {
    val old = "a".repeat(64)
    val next = "b".repeat(64)
    val manifest = JSONObject().put("packs", JSONArray()
      .put(pack("native_libs", "libopencv_java4.so", next))
      .put(pack("aitts", "unchanged.bin", old))
      .put(pack("aitts", "never_downloaded.bin", next))
      .put(pack("models", "damaged.bin", next)))
    val cached = mapOf(
      ("native_libs" to "libopencv_java4.so") to old,
      ("aitts" to "unchanged.bin") to old,
      ("models" to "damaged.bin") to null
    )
    val selected = AssetUpdates.matchingUpdates(manifest, cached)
    assertEquals(listOf("libopencv_java4.so", "damaged.bin"), selected.map { it.file })
    assertEquals(selected, AssetUpdates.decode(AssetUpdates.encode(selected)))
  }

  @Test fun refusesDuplicateAndUnsafePackRecords() {
    val item = pack("native_libs", "libopencv_java4.so", "a".repeat(64))
    val duplicate = JSONObject().put("packs", JSONArray().put(item).put(item))
    assertThrows(IOException::class.java) { AssetUpdates.matchingUpdates(duplicate, emptyMap()) }
    val invalid = JSONObject().put("packs", JSONArray().put(pack("models", "../other", "a".repeat(64))))
    assertThrows(IOException::class.java) { AssetUpdates.matchingUpdates(invalid, emptyMap()) }
  }

  @Test fun cachedPacksAreIncludedInUpdateCountAndSignature() {
    val a = AssetUpdates.Pack("native_libs", "libopencv_java4.so", 42, "a".repeat(64))
    val b = a.copy(sha256 = "b".repeat(64))
    val old = Updater.AvailableUpdates(null, emptyList(), assetUpdates = listOf(a))
    val next = Updater.AvailableUpdates(null, emptyList(), assetUpdates = listOf(b))
    assertEquals(1, old.totalCount)
    org.junit.Assert.assertNotEquals(old.signature(), next.signature())
  }
}
