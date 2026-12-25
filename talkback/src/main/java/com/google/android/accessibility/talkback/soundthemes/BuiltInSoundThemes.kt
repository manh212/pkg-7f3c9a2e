package com.google.android.accessibility.talkback.soundthemes

import android.content.Context
import androidx.core.content.ContextCompat
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.zip.ZipInputStream

object BuiltInSoundThemes {
  const val DEFAULT = "titan-tinh-xao"
  private const val DEFAULT_ASSET_VERSION = "2"
  val ids = listOf(DEFAULT, "suong-mai-anh-sang", "anh-mai-moc", "ngoc-bich-pha-le", SoundThemes.BACKTALK)

  fun contains(id: String): Boolean = id in ids

  fun fallbackName(id: String): String = when (id) {
    DEFAULT -> "Titan Tinh Xảo"
    "suong-mai-anh-sang" -> "Sương Mai & Ánh Sáng"
    "anh-mai-moc" -> "Ánh Mai Mộc"
    "ngoc-bich-pha-le" -> "Ngọc Bích & Pha Lê"
    SoundThemes.BACKTALK -> "Meridian"
    else -> id
  }

  fun isLocallyAvailable(context: Context, id: String): Boolean {
    if (id == DEFAULT) return true
    val storage = ContextCompat.createDeviceProtectedStorageContext(context) ?: context
    val target = File(File(storage.filesDir, "sound_theme_defaults/1"), id)
    if (File(target, ".ready").isFile) return true
    return com.google.android.accessibility.talkback.licensing.ServerAssetVault.isCached(
      context, "sound_themes", "$id.zip"
    )
  }

  @Synchronized
  fun directory(context: Context, id: String): File {
    require(contains(id))
    val storage = ContextCompat.createDeviceProtectedStorageContext(context) ?: context
    val root = File(storage.filesDir, "sound_theme_defaults/1").apply { mkdirs() }
    val target = File(root, id)
    val expectedMarker = if (id == DEFAULT) DEFAULT_ASSET_VERSION else "1"
    val ready = File(target, ".ready")
    if (ready.isFile && runCatching { ready.readText().trim() }.getOrNull() == expectedMarker) {
      return target
    }
    val staging = File(root, ".${id}-${UUID.randomUUID()}").apply { mkdirs() }
    try {
      val stream = if (id == DEFAULT) {
        context.assets.open("sound_themes/$id.zip")
      } else {
        try {
          com.google.android.accessibility.talkback.licensing.ServerAssetVault.openAsset(
            context, "sound_themes", "$id.zip", "sound_themes"
          )
        } catch (vaultError: Exception) {
          try {
            context.assets.open("sound_themes/$id.zip")
          } catch (_: Exception) {
            throw vaultError
          }
        }
      }
      ZipInputStream(stream).use { zip ->
        var total = 0L
        var count = 0
        while (true) {
          val entry = zip.nextEntry ?: break
          val name = entry.name
          if (entry.isDirectory || name.contains('/') || name.contains('\\') || name.startsWith('.')) {
            throw IOException("Invalid bundled theme entry")
          }
          if (++count > 110) throw IOException("Too many bundled theme entries")
          val sound = SoundThemes.parseSoundName(name)
          val storedName = sound?.let { SoundThemes.fileName(it.first, it.second, 0L) } ?: name
          File(staging, storedName).outputStream().use { output ->
            val buffer = ByteArray(8192)
            while (true) {
              val read = zip.read(buffer)
              if (read < 0) break
              total += read
              if (total > SoundThemes.MAX_THEME_BYTES) throw IOException("Bundled theme too large")
              output.write(buffer, 0, read)
            }
          }
        }
      }
      check(File(staging, SoundThemeManifest.FILE_NAME).isFile)
      File(staging, ".ready").writeText(expectedMarker)
      if (target.exists()) target.deleteRecursively()
      if (!staging.renameTo(target)) throw IOException("Cannot install bundled theme $id")
      return target
    } finally {
      staging.deleteRecursively()
    }
  }
}
