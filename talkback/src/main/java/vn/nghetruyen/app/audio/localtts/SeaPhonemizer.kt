package vn.nghetruyen.app.audio.localtts

import androidx.annotation.Keep

@Keep
object SeaPhonemizer {
  @Volatile private var loaded = false

  @Synchronized
  fun ensureLoaded(): Boolean {
    if (loaded) return true
    return runCatching {
      System.loadLibrary("sea_g2p_rs")
      System.loadLibrary("nghetruyen_g2p")
      loaded = true
      true
    }.getOrDefault(false)
  }

  @JvmStatic external fun open(dictPath: String): Long

  @JvmStatic external fun close(handle: Long)

  @JvmStatic external fun normalize(handle: Long, text: String): String

  @JvmStatic external fun phonemize(handle: Long, text: String): String
}
