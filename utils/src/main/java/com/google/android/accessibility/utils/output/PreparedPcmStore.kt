package com.google.android.accessibility.utils.output

internal class PreparedPcmStore<K>(private val maximumBytes: Int, private val maximumEntries: Int) {
  private val recent = LinkedHashMap<K, FloatArray>(8, 0.75f, true)
  private val reused = LinkedHashMap<K, FloatArray>(8, 0.75f, true)
  private var bytes = 0
  private var reusedBytes = 0

  @Synchronized
  fun get(key: K): FloatArray? {
    reused[key]?.let { return it }
    val samples = recent.remove(key) ?: return null
    reused[key] = samples
    reusedBytes += samples.size * 4
    while (reusedBytes > maximumBytes / 2 || reused.size > maximumEntries / 2) {
      val first = reused.entries.iterator()
      val oldest = first.next()
      reusedBytes -= oldest.value.size * 4
      recent[oldest.key] = oldest.value
      first.remove()
    }
    return samples
  }

  @Synchronized fun contains(key: K): Boolean = recent.containsKey(key) || reused.containsKey(key)
  @Synchronized fun byteCount(): Int = bytes

  @Synchronized
  fun put(key: K, samples: FloatArray): Boolean {
    val size = samples.size.toLong() * 4
    if (size > maximumBytes || maximumEntries <= 0) return false
    recent.remove(key)?.let { bytes -= it.size * 4 }
    reused.remove(key)?.let {
      reusedBytes -= it.size * 4
      bytes -= it.size * 4
    }
    while (bytes + size > maximumBytes || recent.size + reused.size >= maximumEntries) {
      val fromReused = recent.isEmpty()
      val iterator = (if (fromReused) reused else recent).entries.iterator()
      val removed = iterator.next().value.size * 4
      bytes -= removed
      if (fromReused) reusedBytes -= removed
      iterator.remove()
    }
    recent[key] = samples
    bytes += size.toInt()
    return true
  }

  @Synchronized
  fun clear() {
    recent.clear()
    reused.clear()
    reusedBytes = 0
    bytes = 0
  }
}
