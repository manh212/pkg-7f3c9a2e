package com.google.android.accessibility.talkback.aitts

import java.util.Locale
import java.util.function.BooleanSupplier

internal object DongLaoKeyBank {
  val KEYS: List<String> = listOf(
    "a", "ă", "â", "b", "c", "d", "đ", "e", "ê", "f", "g", "h", "i", "j", "k", "l", "m",
    "n", "o", "ô", "ơ", "p", "q", "r", "s", "t", "u", "ư", "v", "w", "x", "y", "z",
    "0", "1", "2", "3", "4", "5", "6", "7", "8", "9",
    "xóa", "dấu cách", "xuống dòng", "chấm", "phẩy",
  )

  private val PINNED_SET: Set<String> = KEYS.mapTo(HashSet(KEYS.size)) { it.lowercase(Locale.ROOT) }

  fun isPinned(text: String): Boolean {
    val trimmed = text.trim()
    if (trimmed.isEmpty()) return false
    if (trimmed.codePointCount(0, trimmed.length) <= 2) return true
    return trimmed.lowercase(Locale.ROOT) in PINNED_SET
  }

  fun nextMissing(voice: String, cache: DongLaoAudioCache): String? {
    for (key in KEYS) {
      if (!cache.contains(voice, key)) return key
    }
    return null
  }

  @Throws(InterruptedException::class)
  fun warmNext(
    model: DongLaoTeacherRuntime,
    voice: String,
    cache: DongLaoAudioCache,
    check: BooleanSupplier,
  ): Boolean {
    val target = nextMissing(voice, cache) ?: return false
    if (!check.asBoolean) return true
    val parts = ArrayList<ShortArray>(8)
    var total = 0
    var overflow = false
    model.synthesize(target, voice, check) { samples ->
      if (!overflow) {
        if (total + samples.size <= DongLaoAudioCache.MAX_ENTRY_SAMPLES) {
          parts.add(samples)
          total += samples.size
        } else {
          parts.clear()
          overflow = true
        }
      }
    }
    if (!overflow && total > 0 && check.asBoolean) {
      val combined = ShortArray(total)
      var offset = 0
      for (part in parts) {
        System.arraycopy(part, 0, combined, offset, part.size)
        offset += part.size
      }
      cache.put(voice, target, combined)
    }
    return nextMissing(voice, cache) != null
  }
}
