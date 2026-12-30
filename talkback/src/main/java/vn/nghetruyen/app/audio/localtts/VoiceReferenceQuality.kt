package vn.nghetruyen.app.audio.localtts

import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

internal object VoiceReferenceQuality {
  data class Selection(
    val startSample: Int,
    val endSample: Int,
    val samples: FloatArray,
    val trimmed: Boolean,
    val clippedFrames: Int,
    val score: Double,
  )

  fun selectForCodec(
    wave: FloatArray,
    sampleRate: Int,
    minSeconds: Double = 3.0,
    maxSeconds: Double = 8.0,
    check: () -> Unit = {},
  ): Selection {
    require(sampleRate in 8000..384000 && wave.size >= sampleRate * 3)
    val hop = max(1, sampleRate / 100)
    val n = wave.size / hop
    val levels = DoubleArray(n)
    val freqHz = DoubleArray(n)
    val clipped = BooleanArray(n)
    val clipThreshold = max(6, hop / 25)
    var clippedFrames = 0

    for (i in 0 until n) {
      if (i % 64 == 0) check()
      var power = 0.0
      var delta = 0.0
      var clips = 0
      var sum = 0.0
      val start = i * hop
      val end = start + hop
      for (j in start until end) {
        val value = wave[j].toDouble()
        sum += value
        power += value * value
        if (abs(value) >= 0.999) clips++
        if (j > start) {
          val diff = value - wave[j - 1]
          delta += diff * diff
        }
      }
      val ac = max(0.0, power - sum * sum / hop)
      levels[i] = sqrt(ac / hop)
      if (clips >= clipThreshold) {
        clipped[i] = true
        clippedFrames++
      }
      val ratio = if (ac > 1e-12) min(1.0, 0.5 * sqrt(delta / ac)) else 0.0
      freqHz[i] = (sampleRate / Math.PI) * asin(ratio)
    }

    val minFrames = max(1, (minSeconds * 100).toInt())
    val maxFrames = min(n, max(minFrames, (maxSeconds * 100).toInt()))
    if (n <= maxFrames && clippedFrames == 0) {
      return Selection(0, wave.size, wave, false, 0, 0.0)
    }

    val sorted = levels.sortedArray()
    val typical = max(sorted[n * 9 / 10], sorted.last() * 0.03)
    if (typical <= 0.0001) {
      return Selection(0, wave.size, wave, false, clippedFrames, 0.0)
    }
    val gate = max(typical * 0.05, 0.0001)
    val refLevel = max(typical * 0.75, 1e-6)

    val score = DoubleArray(n + 1)
    val active = IntArray(n + 1)
    for (i in 0 until n) {
      val level = levels[i]
      val frameScore = when {
        clipped[i] -> -3.0
        level < gate -> -0.20
        else -> {
          val levelNorm = min(1.0, level / refLevel)
          val f = freqHz[i]
          val clarity = when {
            f > 6500.0 && levelNorm < 0.55 -> -0.60
            f > 6500.0 -> -0.15
            f in 1200.0..4500.0 -> 0.55 * levelNorm
            f in 700.0..1200.0 -> 0.55 * levelNorm * ((f - 700.0) / 500.0)
            f in 4500.0..6500.0 -> 0.55 * levelNorm * ((6500.0 - f) / 2000.0)
            else -> 0.0
          }
          0.35 + 0.65 * levelNorm + clarity
        }
      }
      val voiced = !clipped[i] && level > gate && frameScore > 0.0
      active[i + 1] = active[i] + if (voiced) 1 else 0
      score[i + 1] = score[i] + frameScore
    }

    fun boundary(i: Int): Double {
      if (i <= 0 || i >= n) return 0.0
      var level = 0.0
      for (j in max(0, i - 2) until min(n, i + 2)) level += levels[j]
      return min(1.0, level / (4.0 * typical))
    }

    val startStep = if (n > 1500) 4 else 2
    val lenStep = if (maxFrames - minFrames > 400) 10 else 5
    var bestStart = 0
    var bestEnd = min(n, maxFrames)
    var bestScore = Double.NEGATIVE_INFINITY
    val minActive = min(100, minFrames / 3)

    var i = 0
    while (i <= n - minFrames) {
      if (i % 64 == 0) check()
      val left = boundary(i)
      val upperLen = min(maxFrames, n - i)
      var length = minFrames
      while (length <= upperLen) {
        val j = i + length
        if (active[j] - active[i] >= minActive) {
          val value = score[j] - score[i] - 50.0 * (left + boundary(j))
          if (value > bestScore) {
            bestScore = value
            bestStart = i
            bestEnd = j
          }
        }
        length += lenStep
      }
      i += startStep
    }

    if (!bestScore.isFinite()) {
      return Selection(0, wave.size, wave, false, clippedFrames, 0.0)
    }

    val startSample = bestStart * hop
    val endSample = min(wave.size, bestEnd * hop)
    val wasTrimmed = startSample > 0 || endSample < wave.size
    val out = if (wasTrimmed) wave.copyOfRange(startSample, endSample) else wave.copyOf()
    val fadeIn = min(out.size, max(1, sampleRate * 3 / 1000))
    val fadeOut = min(out.size, max(1, sampleRate * 30 / 1000))
    for (k in 0 until fadeIn) out[k] *= k.toFloat() / fadeIn
    for (k in 0 until fadeOut) out[out.lastIndex - k] *= k.toFloat() / fadeOut
    return Selection(startSample, endSample, out, wasTrimmed, clippedFrames, bestScore)
  }

  fun selectForSpeaker(
    wave: FloatArray,
    sampleRate: Int,
    check: () -> Unit = {},
    maxSeconds: Double = 30.0,
  ): Selection {
    require(sampleRate in 8000..384000 && wave.size >= sampleRate * 3)
    val hop = max(1, sampleRate / 100)
    val n = wave.size / hop
    val maxFrames = min(n, max(300, (maxSeconds * 100).toInt()))
    val levels = DoubleArray(n)
    val freqHz = DoubleArray(n)
    val clipped = BooleanArray(n)
    val clipThreshold = max(6, hop / 25)
    var clippedFrames = 0

    for (i in 0 until n) {
      if (i % 64 == 0) check()
      var power = 0.0
      var delta = 0.0
      var clips = 0
      var sum = 0.0
      val start = i * hop
      val end = start + hop
      for (j in start until end) {
        val value = wave[j].toDouble()
        sum += value
        power += value * value
        if (abs(value) >= 0.999) clips++
        if (j > start) {
          val diff = value - wave[j - 1]
          delta += diff * diff
        }
      }
      val ac = max(0.0, power - sum * sum / hop)
      levels[i] = sqrt(ac / hop)
      if (clips >= clipThreshold) {
        clipped[i] = true
        clippedFrames++
      }
      val ratio = if (ac > 1e-12) min(1.0, 0.5 * sqrt(delta / ac)) else 0.0
      freqHz[i] = (sampleRate / Math.PI) * asin(ratio)
    }

    val sorted = levels.sortedArray()
    val typical = max(sorted[n * 9 / 10], sorted.last() * 0.03)
    if (typical <= 0.0001) {
      val maxSamples = min(wave.size, (maxSeconds * sampleRate).toInt())
      val out = if (maxSamples < wave.size) wave.copyOf(maxSamples) else wave
      return Selection(0, out.size, out, maxSamples < wave.size, clippedFrames, 0.0)
    }
    val gate = max(typical * 0.05, 0.0001)
    val refLevel = max(typical * 0.75, 1e-6)

    val keep = BooleanArray(n)
    for (i in 0 until n) {
      val level = levels[i]
      if (!clipped[i] && level >= gate) {
        val hiss = freqHz[i] > 6500.0 && level < refLevel * 0.55
        if (!hiss) keep[i] = true
      }
    }

    val padded = keep.copyOf()
    for (i in 0 until n) {
      if (keep[i]) {
        for (j in max(0, i - 2)..min(n - 1, i + 2)) {
          if (!clipped[j]) padded[j] = true
        }
      }
    }

    var idx = 0
    while (idx < n) {
      if (!padded[idx]) {
        idx++
        continue
      }
      var next = idx + 1
      while (next < n && padded[next]) next++
      var gapEnd = next
      while (gapEnd < n && !padded[gapEnd] && !clipped[gapEnd]) gapEnd++
      if (gapEnd < n && padded[gapEnd] && gapEnd - next <= 25) {
        for (k in next until gapEnd) padded[k] = true
      }
      idx = max(next, gapEnd)
    }

    val runs = ArrayList<IntRange>()
    var totalKeptFrames = 0
    var pos = 0
    while (pos < n && totalKeptFrames < maxFrames) {
      if (!padded[pos]) {
        pos++
        continue
      }
      var end = pos + 1
      while (end < n && padded[end]) end++
      if (end - pos >= 8) {
        val take = min(end - pos, maxFrames - totalKeptFrames)
        runs.add(pos until (pos + take))
        totalKeptFrames += take
      }
      pos = end
    }

    if (totalKeptFrames == n && n <= maxFrames && clippedFrames == 0) {
      return Selection(0, wave.size, wave, false, 0, totalKeptFrames.toDouble())
    }
    if (totalKeptFrames < min(n, 300) || runs.isEmpty()) {
      return selectForCodec(
        wave = wave,
        sampleRate = sampleRate,
        minSeconds = 3.0,
        maxSeconds = maxSeconds,
        check = check,
      )
    }

    val totalSamples = runs.sumOf { min(wave.size, (it.last + 1) * hop) - it.first * hop }
    val out = FloatArray(totalSamples)
    val fadeSamples = max(1, sampleRate * 5 / 1000)
    var writePos = 0
    for (runIndex in runs.indices) {
      val run = runs[runIndex]
      val s0 = run.first * hop
      val s1 = min(wave.size, (run.last + 1) * hop)
      val len = s1 - s0
      wave.copyInto(out, writePos, s0, s1)
      val fade = min(fadeSamples, len / 2)
      if (runIndex > 0 || s0 > 0) {
        for (k in 0 until fade) out[writePos + k] *= k.toFloat() / fade
      }
      if (runIndex < runs.lastIndex || s1 < wave.size) {
        for (k in 0 until fade) out[writePos + len - 1 - k] *= k.toFloat() / fade
      }
      writePos += len
    }
    val firstStart = runs.first().first * hop
    val lastEnd = min(wave.size, (runs.last().last + 1) * hop)
    return Selection(
      startSample = firstStart,
      endSample = lastEnd,
      samples = out,
      trimmed = out.size < wave.size || firstStart > 0 || lastEnd < wave.size,
      clippedFrames = clippedFrames,
      score = totalKeptFrames.toDouble(),
    )
  }

  fun selectFrameRange(
    wave: FloatArray,
    sampleRate: Int,
    frameSamples: Int,
    totalFrames: Int,
    minSeconds: Double = 3.0,
    maxSeconds: Double = 8.0,
    maxFrames: Int = 100,
    check: () -> Unit = {},
  ): IntRange {
    require(frameSamples > 0 && totalFrames > 0 && maxFrames > 0)
    val limit = min(maxFrames, totalFrames)
    if (wave.size < sampleRate * 3) {
      return 0 until limit
    }
    val selection = selectForCodec(
      wave = wave,
      sampleRate = sampleRate,
      minSeconds = minSeconds,
      maxSeconds = maxSeconds,
      check = check,
    )
    val startFrame = (selection.startSample / frameSamples).coerceIn(0, totalFrames - 1)
    var endFrame = ((selection.endSample + frameSamples / 2) / frameSamples)
      .coerceIn(startFrame + 1, totalFrames)
    if (endFrame - startFrame > limit) {
      endFrame = startFrame + limit
    }
    return startFrame until endFrame
  }
}
