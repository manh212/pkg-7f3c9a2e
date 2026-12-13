package com.google.android.accessibility.utils.output

internal class PreparedPcmStore<K>(private val maximumBytes: Int, private val maximumEntries: Int) {
  enum class Origin { CAPTURED, PREDICTED, WEB }
  class Clip(val samples: FloatArray, val origin: Origin)

  private val recent = LinkedHashMap<K, Clip>(8, 0.75f, true)
  private val reused = LinkedHashMap<K, Clip>(8, 0.75f, true)
  private var bytes = 0
  private var reusedBytes = 0

  fun get(key: K): FloatArray? = lookup(key)?.samples

  @Synchronized
  fun lookup(key: K): Clip? {
    reused[key]?.let { return it }
    val clip = recent.remove(key) ?: return null
    reused[key] = clip
    reusedBytes += clip.samples.size * 4
    while (reusedBytes > maximumBytes / 2 || reused.size > maximumEntries / 2) {
      val first = reused.entries.iterator()
      val oldest = first.next()
      reusedBytes -= oldest.value.samples.size * 4
      recent[oldest.key] = oldest.value
      first.remove()
    }
    return clip
  }

  @Synchronized fun contains(key: K): Boolean = recent.containsKey(key) || reused.containsKey(key)
  @Synchronized fun byteCount(): Int = bytes

  @Synchronized
  fun put(key: K, samples: FloatArray, origin: Origin = Origin.PREDICTED): Boolean {
    val size = samples.size.toLong() * 4
    if (size > maximumBytes || maximumEntries <= 0) return false
    recent.remove(key)?.let { bytes -= it.samples.size * 4 }
    reused.remove(key)?.let {
      reusedBytes -= it.samples.size * 4
      bytes -= it.samples.size * 4
    }
    while (bytes + size > maximumBytes || recent.size + reused.size >= maximumEntries) {
      val fromReused = recent.isEmpty()
      val iterator = (if (fromReused) reused else recent).entries.iterator()
      val removed = iterator.next().value.samples.size * 4
      bytes -= removed
      if (fromReused) reusedBytes -= removed
      iterator.remove()
    }
    recent[key] = Clip(samples, origin)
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
