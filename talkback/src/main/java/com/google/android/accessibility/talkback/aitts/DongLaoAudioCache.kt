package com.google.android.accessibility.talkback.aitts

import java.util.LinkedHashMap

internal class DongLaoAudioCache(
  private val maxBytes: Int = DEFAULT_MAX_BYTES,
  private val maxPinnedBytes: Int = DEFAULT_MAX_PINNED_BYTES,
) {
  private val entries = LinkedHashMap<String, ShortArray>(64, 0.75f, true)
  private val pinnedEntries = HashMap<String, ShortArray>(128)
  private var currentBytes = 0
  private var pinnedBytes = 0

  @Synchronized
  fun get(voice: String, text: String): ShortArray? {
    val key = keyFor(voice, text) ?: return null
    return pinnedEntries[key] ?: entries[key]
  }

  @Synchronized
  fun contains(voice: String, text: String): Boolean = get(voice, text) != null

  @Synchronized
  fun put(voice: String, text: String, samples: ShortArray) {
    if (samples.isEmpty() || samples.size > MAX_ENTRY_SAMPLES) return
    val trimmed = text.trim()
    val key = keyFor(voice, trimmed) ?: return
    val sizeBytes = samples.size * 2
    if (DongLaoKeyBank.isPinned(trimmed) && sizeBytes <= maxPinnedBytes) {
      val existingPinned = pinnedEntries.remove(key)
      if (existingPinned != null) pinnedBytes -= existingPinned.size * 2
      if (pinnedBytes + sizeBytes <= maxPinnedBytes) {
        pinnedEntries[key] = samples
        pinnedBytes += sizeBytes
        val oldLru = entries.remove(key)
        if (oldLru != null) currentBytes -= oldLru.size * 2
        return
      }
      if (existingPinned != null) {
        pinnedEntries[key] = existingPinned
        pinnedBytes += existingPinned.size * 2
      }
    }
    if (sizeBytes > maxBytes) return
    val existing = entries.remove(key)
    if (existing != null) currentBytes -= existing.size * 2
    entries[key] = samples
    currentBytes += sizeBytes
    val iterator = entries.entries.iterator()
    while (currentBytes > maxBytes && iterator.hasNext()) {
      val eldest = iterator.next()
      currentBytes -= eldest.value.size * 2
      iterator.remove()
    }
  }

  @Synchronized
  fun clear() {
    entries.clear()
    pinnedEntries.clear()
    currentBytes = 0
    pinnedBytes = 0
  }

  @Synchronized
  fun sizeBytes(): Int = currentBytes

  @Synchronized
  fun pinnedSizeBytes(): Int = pinnedBytes

  companion object {
    const val DEFAULT_MAX_BYTES = 32 * 1024 * 1024
    const val DEFAULT_MAX_PINNED_BYTES = 8 * 1024 * 1024
    const val MAX_ENTRY_CODEPOINTS = 120
    const val MAX_ENTRY_SAMPLES = 144_000

    fun isCacheableText(text: String): Boolean {
      val trimmed = text.trim()
      if (trimmed.isEmpty()) return false
      return trimmed.codePointCount(0, trimmed.length) <= MAX_ENTRY_CODEPOINTS
    }

    private fun keyFor(voice: String, text: String): String? {
      val trimmed = text.trim()
      if (trimmed.isEmpty()) return null
      if (trimmed.codePointCount(0, trimmed.length) > MAX_ENTRY_CODEPOINTS) return null
      val normalized = if (DongLaoKeyBank.isPinned(trimmed)) DongLaoKeyBank.canonicalKey(trimmed) else trimmed
      return "$voice\u0000$normalized"
    }
  }
}
