package com.google.android.accessibility.talkback.aitts

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import java.util.function.BooleanSupplier

internal object DongLaoKeyBank {
  private const val CACHE_VERSION = "v3"
  private const val FILE_EXTENSION = ".pcm"

  val KEYS: List<String> = listOf(
    "a", "ă", "â", "e", "ê", "i", "o", "ô", "ơ", "u", "ư", "đ",
    "bê", "xê", "dê", "đê", "ép", "gờ", "hát", "gi", "ca", "lờ", "e lờ",
    "mờ", "em mờ", "nờ", "en nờ", "pê", "quy", "rờ", "e rờ", "ét", "tê",
    "vê", "vê kép", "ích", "i dài", "dét",
    "xóa", "dấu cách", "xuống dòng", "chữ hoa", "chữ thường",
    "số và ký hiệu", "chữ cái", "xong", "gửi", "tìm kiếm",
    "tiếp theo", "quay lại", "đi", "ẩn bàn phím",
    "0", "1", "2", "3", "4", "5", "6", "7", "8", "9",
    "chấm", "phẩy", "hỏi chấm", "chấm than", "hai chấm", "chấm phẩy",
    "gạch ngang", "a còng",
    "b", "c", "d", "f", "g", "h", "j", "k", "l", "m", "n",
    "p", "q", "r", "s", "t", "v", "w", "x", "y", "z",
  )

  private val PINNED_SET: Set<String> = KEYS.mapTo(HashSet(KEYS.size)) { it.lowercase(Locale.ROOT) }

  fun isPinned(text: String?): Boolean {
    if (text == null) return false
    val trimmed = text.trim()
    if (trimmed.isEmpty()) return false
    if (trimmed.codePointCount(0, trimmed.length) <= 2) return true
    return trimmed.lowercase(Locale.ROOT) in PINNED_SET
  }

  fun canonicalKey(text: String): String = text.trim().lowercase(Locale.ROOT)

  fun nextMissing(voice: String, cache: DongLaoAudioCache): String? {
    for (key in KEYS) {
      if (!cache.contains(voice, key)) return key
    }
    return null
  }

  private fun safePart(value: String, maxLen: Int): String {
    val clean = value.replace(Regex("[^a-zA-Z0-9_-]"), "_")
    return if (clean.length > maxLen) clean.substring(0, maxLen) else clean
  }

  private fun voiceDir(rootDir: File, modelSha: String, voice: String): File {
    val shaPart = safePart(modelSha, 12)
    val voicePart = safePart(voice, 64)
    return File(rootDir, "${CACHE_VERSION}_${shaPart}_${voicePart}")
  }

  private fun encodeKeyName(canonical: String): String {
    val bytes = canonical.toByteArray(Charsets.UTF_8)
    val out = StringBuilder(bytes.size * 2)
    for (b in bytes) {
      val v = b.toInt() and 0xFF
      out.append("0123456789abcdef"[v ushr 4])
      out.append("0123456789abcdef"[v and 0x0F])
    }
    return out.toString()
  }

  private fun decodeKeyName(hex: String): String? {
    if (hex.isEmpty() || hex.length % 2 != 0) return null
    val out = ByteArray(hex.length / 2)
    var i = 0
    while (i < hex.length) {
      val hi = Character.digit(hex[i], 16)
      val lo = Character.digit(hex[i + 1], 16)
      if (hi < 0 || lo < 0) return null
      out[i / 2] = ((hi shl 4) or lo).toByte()
      i += 2
    }
    return String(out, Charsets.UTF_8)
  }

  fun pruneStaleDirs(rootDir: File, modelSha: String) {
    if (!rootDir.isDirectory) return
    val expectedPrefix = "${CACHE_VERSION}_${safePart(modelSha, 12)}_"
    val children = rootDir.listFiles() ?: return
    for (child in children) {
      if (!child.name.startsWith(expectedPrefix)) {
        child.deleteRecursively()
      }
    }
  }

  fun loadFromDisk(rootDir: File, modelSha: String, voice: String, cache: DongLaoAudioCache): Int {
    pruneStaleDirs(rootDir, modelSha)
    val dir = voiceDir(rootDir, modelSha, voice)
    if (!dir.isDirectory) return 0
    val files = dir.listFiles() ?: return 0
    var loaded = 0
    for (file in files) {
      if (!file.isFile || !file.name.endsWith(FILE_EXTENSION)) continue
      val hex = file.name.substring(0, file.name.length - FILE_EXTENSION.length)
      val key = decodeKeyName(hex) ?: continue
      if (!isPinned(key) || cache.contains(voice, key)) continue
      val len = file.length()
      if (len <= 0L || len % 2L != 0L || len > DongLaoAudioCache.MAX_ENTRY_SAMPLES * 2L) continue
      val bytes = runCatching { file.readBytes() }.getOrNull() ?: continue
      if (bytes.size % 2 != 0) continue
      val shorts = ShortArray(bytes.size / 2)
      ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(shorts)
      cache.put(voice, key, shorts)
      loaded++
    }
    return loaded
  }

  fun saveToDisk(rootDir: File, modelSha: String, voice: String, key: String, samples: ShortArray) {
    if (samples.isEmpty() || samples.size > DongLaoAudioCache.MAX_ENTRY_SAMPLES) return
    if (!isPinned(key)) return
    val dir = voiceDir(rootDir, modelSha, voice)
    if (!dir.exists() && !dir.mkdirs()) return
    val canonical = canonicalKey(key)
    val target = File(dir, encodeKeyName(canonical) + FILE_EXTENSION)
    val tmp = File(dir, encodeKeyName(canonical) + ".tmp")
    val bytes = ByteArray(samples.size * 2)
    ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().put(samples)
    runCatching {
      tmp.writeBytes(bytes)
      if (!tmp.renameTo(target)) {
        target.writeBytes(bytes)
        tmp.delete()
      }
    }.onFailure {
      tmp.delete()
    }
  }

  @Throws(InterruptedException::class)
  fun warmNext(
    model: DongLaoTeacherRuntime,
    voice: String,
    cache: DongLaoAudioCache,
    rootDir: File?,
    modelSha: String?,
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
      if (rootDir != null && !modelSha.isNullOrEmpty()) {
        saveToDisk(rootDir, modelSha, voice, target, combined)
      }
    }
    return nextMissing(voice, cache) != null
  }
}
