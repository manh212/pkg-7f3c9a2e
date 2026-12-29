package com.google.android.accessibility.utils.output

internal class AdaptiveAudioBuffer(
  val key: String,
  val profileKey: String?,
  val floor: Int,
  val step: Int,
  val limit: Int,
  private val rate: Int,
  private val block: Int,
  private val remember: (AdaptiveAudioBuffer, Int, Boolean) -> Unit,
) {
  private var previousCount = -1
  private var previousCallback = 0
  private var previousSource: Any? = null
  private var settling = 0
  private var lastGap = -1L
  private var inGap = false
  private var cleanFrames = 0L
  private var cleanWrites = 0
  private var saved = false
  private var smallestAccepted = floor
  private var lastResize = -1L
  private var growths = 0
  private var failedLevel = 0
  private var retrySeconds = 15
  @Volatile var confirmedGaps = 0
    private set
  @Volatile var increases = 0
    private set
  @Volatile var decreases = 0
    private set

  fun restart(size: Int) {
    previousCount = -1
    previousSource = null
    inGap = false
    lastGap = -1L
    settling = maxOf(2, (2 * size + block - 1) / block)
  }

  fun next(
    now: Long,
    count: Int,
    size: Int,
    source: Any?,
    head: Boolean,
    tail: Boolean,
    callback: Int = 0,
  ): Int {
    val oldCount = previousCount
    val resumed = callback > previousCallback
    previousCallback = callback
    val continuous = head && source != null && previousSource === source
    previousSource = if (tail) source else null
    previousCount = count
    if (settling > 0 || oldCount < 0 || count < oldCount || size <= 0) {
      if (settling > 0) settling--
      lastGap = -1L
      inGap = false
      return 0
    }
    val missed = resumed || count > oldCount
    val distinct = resumed || (missed && !inGap)
    inGap = missed
    if (!continuous) return 0
    if (missed) {
      cleanFrames = 0
      cleanWrites = 0
      if (!distinct || !tail) return 0
      if (lastGap >= 0 && now - lastGap < 80L) return 0
      confirmedGaps++
      val repeated = lastGap >= 0 && now - lastGap in 1L..5000L
      lastGap = now
      if (!repeated || (lastResize >= 0 && now - lastResize < 1000L)) return 0
      lastGap = -1L
      return LowLatencyAudio.computeGrowTargetFrames(size, step, limit)
    }
    if (!tail) return 0
    cleanFrames += block
    if (cleanWrites < 10000) cleanWrites++
    if (!saved && cleanFrames >= rate * 10L) {
      saved = true
      remember(this, size, false)
    }
    if (size <= smallestAccepted || cleanFrames < rate.toLong() * retrySeconds) return 0
    return LowLatencyAudio.computeShrinkTargetFrames(
      size, smallestAccepted, step, cleanWrites, now - lastResize, growths,
    )
  }

  fun resized(now: Long, before: Int, target: Int, actual: Int) {
    lastResize = now
    cleanFrames = 0
    cleanWrites = 0
    restart(if (actual > 0) actual else before)
    if (actual <= 0 || actual == before) {
      if (target < before) smallestAccepted = before
      return
    }
    saved = false
    if (actual > before) {
      increases++
      growths++
      retrySeconds = if (failedLevel == before) minOf(600, retrySeconds * 2) else 60
      failedLevel = before
      if (growths >= 2) remember(this, actual, true)
    } else {
      decreases++
      if (actual < failedLevel) retrySeconds = 15
    }
  }

  companion object {
    fun edge(samples: FloatArray, start: Int): Boolean {
      for (i in start until minOf(start + 16, samples.size)) {
        if (kotlin.math.abs(samples[i]) > 0.0001f) return true
      }
      return false
    }

    fun chooseProfile(
      preferred: Int,
      score: Int,
      candidates: List<Int>,
      measured: (Int) -> Int,
    ): Int {
      var best = preferred
      var bestFrames = if (score > 0) score else Int.MAX_VALUE
      for (id in candidates) {
        val frames = measured(id)
        if (frames > 0 && frames < bestFrames) {
          best = id
          bestFrames = frames
        }
      }
      if (score < 0 && best == preferred) {
        return candidates.firstOrNull { it != preferred && measured(it) == 0 } ?: preferred
      }
      return best
    }

    fun initial(default: Int, learned: Int, floor: Int, limit: Int): Int =
      (if (learned in floor..limit) learned else default).coerceIn(floor, limit)
  }
}
