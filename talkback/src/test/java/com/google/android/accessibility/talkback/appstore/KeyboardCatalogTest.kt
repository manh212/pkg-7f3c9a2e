package com.google.android.accessibility.talkback.appstore

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class KeyboardCatalogTest {
  private val base = KeyboardCatalog.BaseRelease(100003000, "dev")
  private val checksum = "a".repeat(64)

  @Test
  fun assignsIndependentRevisionsAndFixedDownloadNames() {
    val releases = KeyboardCatalog.parse(json(), base)

    assertEquals("braille_keyboard-3.apk", releases.getValue(KeyboardModule.BRAILLE).fileName)
    assertEquals("vietnamese_keyboard-7.apk", releases.getValue(KeyboardModule.VIETNAMESE).fileName)
    assertEquals(checksum, releases.getValue(KeyboardModule.BRAILLE).sha256)
  }

  @Test
  fun rejectsCatalogForAnotherBaseOrReleaseChannel() {
    assertThrows(IllegalArgumentException::class.java) {
      KeyboardCatalog.parse(json(), base.copy(version = 100003001))
    }
    assertThrows(IllegalArgumentException::class.java) {
      KeyboardCatalog.parse(json(), base.copy(channel = "stable"))
    }
  }

  @Test
  fun rejectsInvalidChecksumAndPackageSize() {
    assertThrows(IllegalArgumentException::class.java) {
      KeyboardCatalog.parse(json().replace(checksum, "bad"), base)
    }
    assertThrows(IllegalArgumentException::class.java) {
      KeyboardCatalog.parse(json().replace("200000", "200000000000"), base)
    }
  }

  private fun json() = """
    {
      "schema": 1, "versionCode": 100003000, "channel": "dev",
      "modules": {
        "braille_keyboard": {"revision": 3, "bytes": 200000, "sha256": "$checksum"},
        "vietnamese_keyboard": {"revision": 7, "bytes": 300000, "sha256": "$checksum"}
      }
    }
  """.trimIndent()
}
