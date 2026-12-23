package com.google.android.accessibility.talkback.appstore

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Test

class KeyboardCatalogTest {
  private val checksum = "a".repeat(64)

  @Test
  fun parsesUnifiedHostIndependentCatalogEntries() {
    val releases = KeyboardCatalog.parse(json(), hostApiVersion = 1)

    assertEquals("braille_keyboard-3.mpk", releases.getValue(KeyboardModule.BRAILLE).fileName)
    assertEquals(3, releases.getValue(KeyboardModule.BRAILLE).revision)
    assertEquals("vietnamese_keyboard-7.mpk", releases.getValue(KeyboardModule.VIETNAMESE).fileName)
    assertEquals(7, releases.getValue(KeyboardModule.VIETNAMESE).revision)
    assertEquals(checksum, releases.getValue(KeyboardModule.BRAILLE).sha256)
  }

  @Test
  fun filtersOutPluginsRequiringNewerHostApi() {
    val releases = KeyboardCatalog.parse(json(vietnameseMinHostApi = 2), hostApiVersion = 1)

    assertEquals(3, releases.getValue(KeyboardModule.BRAILLE).revision)
    assertFalse(releases.containsKey(KeyboardModule.VIETNAMESE))
  }

  @Test
  fun updateDiscoveryRetainsPackagesBlockedByTheCurrentHost() {
    val newerHostApi = PluginManager.HOST_API_VERSION + 1
    val releases = KeyboardCatalog.parseAll(
      json(vietnameseMinHostApi = newerHostApi),
      hostApiVersion = PluginManager.HOST_API_VERSION,
      includeIncompatible = true,
    )

    assertEquals(newerHostApi, releases.getValue("vietnamese_keyboard").minHostApi)
    assertFalse(releases.getValue("vietnamese_keyboard").isCompatible)
    assertEquals(3, releases.getValue("braille_keyboard").revision)
  }

  @Test
  fun rejectsUnsupportedSchemaOrInvalidMetadata() {
    assertThrows(IllegalArgumentException::class.java) {
      KeyboardCatalog.parse(json().replace("\"schema\": 2", "\"schema\": 1"), hostApiVersion = 1)
    }
    assertThrows(IllegalArgumentException::class.java) {
      KeyboardCatalog.parse(json().replace(checksum, "bad"), hostApiVersion = 1)
    }
    assertThrows(IllegalArgumentException::class.java) {
      KeyboardCatalog.parse(json().replace("200000", "0"), hostApiVersion = 1)
    }
    val large = KeyboardCatalog.parse(json().replace("200000", "2000000000"), hostApiVersion = 1)
    assertEquals(2000000000L, large.getValue(KeyboardModule.BRAILLE).bytes)
    assertThrows(IllegalArgumentException::class.java) {
      KeyboardCatalog.parse(json().replace("braille_keyboard-3.mpk", "../evil.mpk"), hostApiVersion = 1)
    }
  }

  @Test
  fun parsesOptionalStoreMetadataFields() {
    val enriched =
      json()
        .replace(
          "\"versionName\": \"1.0.7\",",
          "\"versionName\": \"1.0.7\", \"name\": \"Bàn phím mới\", \"author\": \"Meridian Team\", \"summary\": \"Tóm tắt ngắn\", \"description\": \"Mô tả chi tiết\", \"highlights\": \"• Tính năng 1\", \"changelog\": \"Sửa lỗi\",",
        )
    val release = KeyboardCatalog.parse(enriched, hostApiVersion = 1).getValue(KeyboardModule.VIETNAMESE)

    assertEquals("Bàn phím mới", release.name)
    assertEquals("Meridian Team", release.author)
    assertEquals("Tóm tắt ngắn", release.summary)
    assertEquals("Mô tả chi tiết", release.description)
    assertEquals("• Tính năng 1", release.highlights)
    assertEquals("Sửa lỗi", release.changelog)
  }

  @Test
  fun recognizesFeaturesOnlyOnCompatibleHosts() {
    val catalog =
      """
        {
          "schema": 2,
          "plugins": {
            "local_llm": {
              "versionCode": 1,
              "type": "app",
              "feature": true,
              "minHostApi": 3,
              "bytes": 200000,
              "sha256": "$checksum"
            }
          }
        }
      """.trimIndent()

    assertFalse(KeyboardCatalog.parseAll(catalog, hostApiVersion = 2).containsKey("local_llm"))
    val release = KeyboardCatalog.parseAll(catalog, hostApiVersion = 3).getValue("local_llm")
    assertEquals(PluginManager.TYPE_FEATURE, release.type)
  }

  private fun json(vietnameseMinHostApi: Int = 1) = """
    {
      "schema": 2,
      "plugins": {
        "braille_keyboard": {
          "versionCode": 3,
          "versionName": "1.0.3",
          "minHostApi": 1,
          "fileName": "braille_keyboard-3.mpk",
          "bytes": 200000,
          "sha256": "$checksum"
        },
        "vietnamese_keyboard": {
          "versionCode": 7,
          "versionName": "1.0.7",
          "minHostApi": $vietnameseMinHostApi,
          "fileName": "vietnamese_keyboard-7.mpk",
          "bytes": 300000,
          "sha256": "$checksum"
        }
      }
    }
  """.trimIndent()

  @Test
  fun parsesOptionalStoreCategoryDatesAndPermissions() {
    val enriched =
      json()
        .replace(
          "\"versionName\": \"1.0.7\",",
          "\"versionName\": \"1.0.7\", \"category\": \"Bàn phím\", \"updatedAt\": 1734800000000, \"releasedAt\": 1730000000000, \"permissions\": [\"Truy cập Internet\", \"Rung thiết bị\"],",
        )
    val release = KeyboardCatalog.parseAll(enriched, hostApiVersion = 1).getValue("vietnamese_keyboard")

    assertEquals("Bàn phím", release.category)
    assertEquals(1734800000000L, release.updatedAt)
    assertEquals(1730000000000L, release.releasedAt)
    assertEquals(listOf("Truy cập Internet", "Rung thiết bị"), release.permissions)
  }
}
