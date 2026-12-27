package com.google.android.accessibility.talkback.aitts

import kotlin.math.*
import vn.nghetruyen.app.audio.localtts.VoiceCloneDsp

internal object DongLaoReference {
  private const val HOP = 240
  private const val FRAME = 1920
  private const val FFT = 512

  fun select(wave: FloatArray, denoise: Boolean, check: () -> Unit): FloatArray =
    candidates(wave, denoise, check).first()

  fun candidates(wave: FloatArray, denoise: Boolean, check: () -> Unit): List<FloatArray> {
    require(wave.size in 72000..720000 && wave.all { it.isFinite() })
    val n = wave.size / HOP
    val levels = DoubleArray(n)
    val quality = DoubleArray(n)
    for (i in 0 until n) {
      if (i % 32 == 0) check()
      var power = 0.0
      var delta = 0.0
      var crossings = 0
      var clips = 0
      var sum = 0.0
      for (j in i * HOP until (i + 1) * HOP) {
        val value = wave[j].toDouble()
        sum += value
        power += value * value
        if (abs(value) >= .998) clips++
        if (j > 0) {
          val diff = value - wave[j - 1]
          delta += diff * diff
          if (value * wave[j - 1] < 0) crossings++
        }
      }
      val ac = max(0.0, power - sum * sum / HOP)
      levels[i] = sqrt(ac / HOP)
      quality[i] = when {
        clips > 1 -> -4.0
        crossings > 86 || delta > ac * 1.1 -> -.4
        else -> 1.0
      }
    }
    val sorted = levels.sortedArray()
    val typical = max(sorted[n * 9 / 10], sorted.last() * .03)
    require(typical > .0001)
    val gate = max(typical * .045, .0001)
    val score = DoubleArray(n + 1)
    val active = IntArray(n + 1)
    for (i in levels.indices) {
      val voiced = levels[i] > gate && quality[i] > 0
      active[i + 1] = active[i] + if (voiced) 1 else 0
      score[i + 1] = score[i] + if (levels[i] < gate) -.15 else quality[i]
    }
    fun boundary(i: Int): Double {
      if (i == 0 || i == n) return 0.0
      var level = 0.0
      for (j in max(0, i - 2) until min(n, i + 2)) level += levels[j]
      return min(1.0, level / (4 * typical))
    }
    data class Span(val start: Int, val end: Int, val score: Double)
    val spans = ArrayList<Span>()
    for (i in 0..n - 296) {
      if (i % 32 == 0) check()
      val left = boundary(i)
      var best = 0.0
      var end = i
      for (length in 296..min(496, n - i) step 8) {
        val j = i + length
        if (active[j] - active[i] < 100) continue
        val value = score[j] - score[i] - 50 * (left + boundary(j))
        if (value > best) {
          best = value
          end = j
        }
      }
      if (best > 0) spans.add(Span(i, end, best))
    }
    require(spans.isNotEmpty())
    val ranked = spans.sortedByDescending { it.score }
    val selected = ArrayList<Span>()
    for (span in ranked) {
      if (span.score < ranked.first().score * .65 || selected.size == 3) break
      if (selected.none { abs(span.start - it.start) < 90 }) selected.add(span)
    }
    return selected.map {
      prepare(wave.copyOfRange(it.start * HOP, it.end * HOP), denoise, check)
    }
  }

  private fun prepare(result: FloatArray, denoise: Boolean, check: () -> Unit): FloatArray {
    if (denoise) suppressNoise(result, check)
    for (i in 0 until 720) {
      result[result.lastIndex - i] *= i / 720f
      if (i < 72) result[i] *= i / 72f
    }
    require(result.size % FRAME == 0)
    return result
  }

  private fun suppressNoise(wave: FloatArray, check: () -> Unit) {
    val hop = FFT / 2
    val window = DoubleArray(FFT) { sin(PI * (it + .5) / FFT) }
    val fft = VoiceCloneDsp.Fourier(FFT)
    val re = DoubleArray(FFT)
    val im = DoubleArray(FFT)
    val starts = (-hop until wave.size step hop).toList()
    val energy = starts.map { offset ->
      var power = 0.0
      for (j in max(0, offset) until min(wave.size, offset + FFT)) power += wave[j] * wave[j]
      power
    }.sorted()
    val quiet = energy[energy.size / 10]
    if (quiet < 1e-7 || quiet > energy[energy.size * 8 / 10] * .04) return
    fun spectrum(offset: Int) {
      check()
      im.fill(0.0)
      for (i in re.indices) re[i] = window[i] * wave.getOrElse(i + offset) { 0f }
      fft.transform(re, im)
    }
    val noise = DoubleArray(FFT)
    var count = 0
    for (offset in starts) {
      if (offset < 0 || offset + FFT > wave.size) continue
      var power = 0.0
      for (j in offset until offset + FFT) power += wave[j] * wave[j]
      if (power > quiet) continue
      spectrum(offset)
      for (k in re.indices) noise[k] += re[k] * re[k] + im[k] * im[k]
      count++
    }
    if (count < 5) return
    val output = FloatArray(wave.size)
    val gain = DoubleArray(FFT) { 1.0 }
    for (offset in starts) {
      spectrum(offset)
      for (k in re.indices) {
        val power = re[k] * re[k] + im[k] * im[k]
        val target = max(.55, sqrt(power / (power + .8 * noise[k] / count + 1e-16)))
        gain[k] = .55 * gain[k] + .45 * target
        re[k] *= gain[k]
        im[k] *= gain[k]
      }
      fft.transform(re, im, true)
      for (i in re.indices) {
        if (i + offset in wave.indices) output[i + offset] += (re[i] * window[i]).toFloat()
      }
    }
    output.copyInto(wave)
  }
}
