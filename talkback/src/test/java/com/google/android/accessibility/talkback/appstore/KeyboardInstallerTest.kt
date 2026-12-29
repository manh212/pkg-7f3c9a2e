package com.google.android.accessibility.talkback.appstore

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class KeyboardInstallerTest {
  @get:Rule val temp = TemporaryFolder()

  private val app get() = RuntimeEnvironment.getApplication()

  @Before
  fun cleanPlugins() {
    PluginManager.remove(app, KeyboardModule.BRAILLE.splitName)
    PluginManager.remove(app, KeyboardModule.VIETNAMESE.splitName)
  }

  @Test
  fun installsMpkDirectlyMarksReadOnlyAndPreservesPreviousSlot() {
    val v1 = buildMpk("braille_keyboard", versionCode = 1, dexBytes = "dex-v1".toByteArray())
    val v2 = buildMpk("braille_keyboard", versionCode = 2, dexBytes = "dex-v2".toByteArray())

    KeyboardInstaller.install(app, KeyboardModule.BRAILLE, v1, sha256(v1))
    assertTrue(KeyboardModule.BRAILLE.isInstalled(app))
    assertEquals(1, KeyboardModule.BRAILLE.revision(app))

    KeyboardInstaller.install(app, KeyboardModule.BRAILLE, v2, sha256(v2))
    assertEquals(2, KeyboardModule.BRAILLE.revision(app))

    val activeDex = File(app.noBackupFilesDir, "meridian-plugins/braille_keyboard/v2/classes.dex")
    val prevDex = File(app.noBackupFilesDir, "meridian-plugins/braille_keyboard/v1/classes.dex")
    assertTrue(activeDex.isFile)
    assertFalse(activeDex.canWrite())
    assertTrue(prevDex.isFile)
  }

  @Test
  fun rejectsTamperedArchiveOrWrongPluginId() {
    val mpk = buildMpk("vietnamese_keyboard", versionCode = 1, dexBytes = "dex".toByteArray())

    assertThrows(IOException::class.java) {
      KeyboardInstaller.install(app, KeyboardModule.BRAILLE, mpk, sha256(mpk))
    }
    assertThrows(IOException::class.java) {
      KeyboardInstaller.install(app, KeyboardModule.VIETNAMESE, mpk, "0".repeat(64))
    }
    assertFalse(KeyboardModule.VIETNAMESE.isInstalled(app))
  }

  @Test
  fun opensBundledPluginAssetFromExtractedMpk() {
    val lexicon = "xin chào\nviệt nam\n".toByteArray()
    val mpk =
      buildMpk(
        "vietnamese_keyboard",
        versionCode = 1,
        dexBytes = "dex".toByteArray(),
        assets = mapOf("assets/vi_keyboard_lexicon.txt" to lexicon),
      )

    KeyboardInstaller.install(app, KeyboardModule.VIETNAMESE, mpk, sha256(mpk))
    val read =
      PluginManager.openAsset(app, "vietnamese_keyboard", "vi_keyboard_lexicon.txt")
        .bufferedReader()
        .use { it.readText() }
    assertEquals("xin chào\nviệt nam\n", read)
  }

  @Test
  fun removesInstalledPluginCleanly() {
    val mpk = buildMpk("braille_keyboard", versionCode = 1, dexBytes = "dex".toByteArray())
    KeyboardInstaller.install(app, KeyboardModule.BRAILLE, mpk, sha256(mpk))
    assertTrue(KeyboardModule.BRAILLE.isInstalled(app))

    KeyboardInstaller.remove(app, KeyboardModule.BRAILLE)
    assertFalse(KeyboardModule.BRAILLE.isInstalled(app))
    assertEquals(0, KeyboardModule.BRAILLE.revision(app))
  }

  private fun buildMpk(
    id: String,
    versionCode: Int,
    dexBytes: ByteArray,
    assets: Map<String, ByteArray> = emptyMap(),
  ): File {
    val file = temp.newFile("$id-$versionCode.mpk")
    val filesJson =
      assets.entries.joinToString(",") { (path, bytes) -> "\"$path\":\"${sha256(bytes)}\"" }
    val manifest = """
      {
        "schema": 1,
        "id": "$id",
        "versionCode": $versionCode,
        "versionName": "1.0.$versionCode",
        "minHostApi": 1,
        "dex": "classes.dex",
        "dexSha256": "${sha256(dexBytes)}",
        "files": {$filesJson}
      }
    """.trimIndent()
    ZipOutputStream(FileOutputStream(file)).use { zos ->
      zos.putNextEntry(ZipEntry("manifest.json"))
      zos.write(manifest.toByteArray(Charsets.UTF_8))
      zos.closeEntry()
      zos.putNextEntry(ZipEntry("classes.dex"))
      zos.write(dexBytes)
      zos.closeEntry()
      for ((path, bytes) in assets) {
        zos.putNextEntry(ZipEntry(path))
        zos.write(bytes)
        zos.closeEntry()
      }
    }
    return file
  }

  private fun sha256(file: File): String = sha256(file.readBytes())

  private fun sha256(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}
