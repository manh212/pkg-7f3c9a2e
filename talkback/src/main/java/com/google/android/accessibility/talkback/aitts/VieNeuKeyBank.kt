package com.google.android.accessibility.talkback.aitts

import vn.nghetruyen.app.audio.localtts.LocalTtsRuntimeBackend
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentHashMap

internal class VieNeuKeyBank(
  private val maxBytes: Long = DEFAULT_MAX_BYTES,
) {
  companion object {
    const val CACHE_VERSION = "v1"
    const val MAX_ENTRY_SAMPLES = 48_000 * 4
    const val DEFAULT_MAX_BYTES = 16L * 1024L * 1024L
    const val SHORT_KEY_MAX_RATE = 1.35f
    const val SHORT_KEY_LEAD_SILENCE_SAMPLES = 960
    const val SHORT_KEY_TAIL_SILENCE_SAMPLES = 1920
    private const val FILE_EXTENSION = ".pcm"
    private const val HEADER_BYTES = 8
    private const val DIR_NAME = "vieneu-keybank"

    fun rootDir(filesDir: File): File = File(filesDir, DIR_NAME)

    fun capRate(text: String, rate: Float): Float =
      if (DongLaoKeyBank.isPinned(text) && rate > SHORT_KEY_MAX_RATE) SHORT_KEY_MAX_RATE else rate

    fun padShortKey(samples: ShortArray, addLead: Boolean, addTail: Boolean): ShortArray {
      val lead = if (addLead) SHORT_KEY_LEAD_SILENCE_SAMPLES else 0
      val tail = if (addTail) SHORT_KEY_TAIL_SILENCE_SAMPLES else 0
      if (lead == 0 && tail == 0) return samples
      val out = ShortArray(lead + samples.size + tail)
      samples.copyInto(out, lead)
      return out
    }
  }

  private val entries = ConcurrentHashMap<String, ReaderAudioCache.Clip>()
  @Volatile private var activeScope: String = ""
  @Volatile private var usedBytes: Long = 0L

  val bytes: Long get() = usedBytes

  private fun safePart(value: String, maxLen: Int): String {
    val clean = value.replace(Regex("[^a-zA-Z0-9_-]"), "_")
    return if (clean.length > maxLen) clean.substring(0, maxLen) else clean
  }

  private fun scopeKey(modelId: String, revision: String, voice: String): String =
    "${CACHE_VERSION}_${safePart(modelId, 32)}_${safePart(revision, 24)}_${safePart(voice, 64)}"

  private fun voiceDir(rootDir: File, modelId: String, revision: String, voice: String): File =
    File(rootDir, scopeKey(modelId, revision, voice))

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

  @Synchronized
  fun activate(modelId: String, revision: String, voice: String): Boolean {
    val scope = scopeKey(modelId, revision, voice)
    if (activeScope == scope) return false
    entries.clear()
    usedBytes = 0L
    activeScope = scope
    return true
  }

  @Synchronized
  fun clear() {
    entries.clear()
    usedBytes = 0L
    activeScope = ""
  }

  fun get(modelId: String, revision: String, voice: String, text: String): ReaderAudioCache.Clip? {
    if (activeScope != scopeKey(modelId, revision, voice)) return null
    if (!DongLaoKeyBank.isPinned(text)) return null
    return entries[DongLaoKeyBank.canonicalKey(text)]
  }

  @Synchronized
  fun put(modelId: String, revision: String, voice: String, text: String, clip: ReaderAudioCache.Clip): Boolean {
    if (!DongLaoKeyBank.isPinned(text)) return false
    if (clip.pcm.isEmpty() || clip.pcm.size > MAX_ENTRY_SAMPLES) return false
    val scope = scopeKey(modelId, revision, voice)
    if (activeScope != scope) return false
    val key = DongLaoKeyBank.canonicalKey(text)
    val cost = clip.pcm.size * 2L
    val prev = entries[key]
    val nextBytes = usedBytes - (prev?.pcm?.size?.times(2L) ?: 0L) + cost
    if (nextBytes > maxBytes) return false
    entries[key] = clip
    usedBytes = nextBytes
    return true
  }

  fun contains(modelId: String, revision: String, voice: String, text: String): Boolean =
    get(modelId, revision, voice, text) != null

  fun nextMissing(modelId: String, revision: String, voice: String): String? {
    if (activeScope != scopeKey(modelId, revision, voice)) return null
    for (key in DongLaoKeyBank.KEYS) {
      if (!contains(modelId, revision, voice, key)) return key
    }
    return null
  }

  fun pruneStaleDirs(rootDir: File, modelId: String, revision: String) {
    if (!rootDir.isDirectory) return
    val expectedPrefix = "${CACHE_VERSION}_${safePart(modelId, 32)}_${safePart(revision, 24)}_"
    val children = rootDir.listFiles() ?: return
    for (child in children) {
      if (!child.name.startsWith(expectedPrefix)) {
        child.deleteRecursively()
      }
    }
  }

  fun loadFromDisk(rootDir: File, modelId: String, revision: String, voice: String): Int {
    activate(modelId, revision, voice)
    pruneStaleDirs(rootDir, modelId, revision)
    val dir = voiceDir(rootDir, modelId, revision, voice)
    if (!dir.isDirectory) return 0
    val files = dir.listFiles() ?: return 0
    var loaded = 0
    for (file in files) {
      if (!file.isFile || !file.name.endsWith(FILE_EXTENSION)) continue
      val hex = file.name.substring(0, file.name.length - FILE_EXTENSION.length)
      val key = decodeKeyName(hex) ?: continue
      if (!DongLaoKeyBank.isPinned(key) || contains(modelId, revision, voice, key)) continue
      val len = file.length()
      val payloadLen = len - HEADER_BYTES
      if (payloadLen <= 0L || payloadLen % 2L != 0L || payloadLen > MAX_ENTRY_SAMPLES * 2L) continue
      val raw = runCatching { file.readBytes() }.getOrNull() ?: continue
      if (raw.size != len.toInt()) continue
      val buf = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN)
      val leading = buf.int.coerceAtLeast(0)
      val trailing = buf.int.coerceAtLeast(0)
      val shorts = ShortArray((raw.size - HEADER_BYTES) / 2)
      buf.asShortBuffer().get(shorts)
      val clip = ReaderAudioCache.Clip(shorts, leading, trailing, LocalTtsRuntimeBackend.XNNPACK)
      if (put(modelId, revision, voice, key, clip)) {
        loaded++
      }
    }
    return loaded
  }

  fun saveToDisk(rootDir: File, modelId: String, revision: String, voice: String, key: String, clip: ReaderAudioCache.Clip) {
    if (clip.pcm.isEmpty() || clip.pcm.size > MAX_ENTRY_SAMPLES) return
    if (!DongLaoKeyBank.isPinned(key)) return
    val dir = voiceDir(rootDir, modelId, revision, voice)
    if (!dir.exists() && !dir.mkdirs()) return
    val canonical = DongLaoKeyBank.canonicalKey(key)
    val name = encodeKeyName(canonical)
    val target = File(dir, name + FILE_EXTENSION)
    val tmp = File(dir, "$name.tmp")
    val bytes = ByteArray(HEADER_BYTES + clip.pcm.size * 2)
    val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    buf.putInt(clip.leading.coerceAtLeast(0))
    buf.putInt(clip.trailing.coerceAtLeast(0))
    buf.asShortBuffer().put(clip.pcm)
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
}
