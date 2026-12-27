package com.google.android.accessibility.talkback.aitts

import kotlin.math.*
import vn.nghetruyen.app.audio.localtts.VoiceCloneDsp

internal data class DongLaoPrompt(val values: FloatArray, val tuned: Boolean) {
  val guidance get() = if (tuned) 1.7f else 2f
  fun temperature(default: Float) = if (tuned) .45f else default
}

internal object DongLaoCalibration {
  private const val SIZE = 1024
  private val edges = intArrayOf(4, 10, 17, 26, 39, 54, 74, 99, 135, 184, 256, 360)
  private val window = DoubleArray(SIZE) { .5 - .5 * cos(2 * PI * it / SIZE) }

  fun brighten(wave: FloatArray): FloatArray {
    val filter = DongLaoClarity()
    val output = FloatArray(wave.size) { filter.apply(wave[it]) }
    fun energy(x: FloatArray) = x.sumOf { it.toDouble() * it }
    val scale = min(sqrt(energy(wave) / max(1e-12, energy(output))),
      .98 / max(.001f, output.maxOf { abs(it) })).toFloat()
    for (i in output.indices) output[i] *= scale
    return output
  }

  private data class Features(val spectrum: DoubleArray, val pitch: Double) {
    fun distance(other: Features): Double {
      val spectral = spectrum.indices.sumOf { abs(spectrum[it] - other.spectrum[it]) } / spectrum.size
      val tone = if (pitch > 0 && other.pitch > 0) abs(ln(pitch / other.pitch)) else .3
      return spectral + 2 * tone
    }
  }

  private fun features(wave: FloatArray, check: () -> Unit): Features? {
    val fft = VoiceCloneDsp.Fourier(SIZE)
    val re = DoubleArray(SIZE)
    val im = DoubleArray(SIZE)
    val power = DoubleArray(edges.size - 1)
    val periods = ArrayList<Int>()
    val floor = max(1e-6, wave.maxOf { abs(it) }.toDouble().pow(2) * .0004)
    for (offset in 0..wave.size - SIZE step 480) {
      check()
      var energy = 0.0
      for (i in re.indices) {
        val x = wave[offset + i]
        energy += x * x
        re[i] = window[i] * x
      }
      if (energy < floor * SIZE) continue
      im.fill(0.0)
      fft.transform(re, im)
      for (i in re.indices) re[i] = re[i] * re[i] + im[i] * im[i]
      for (b in power.indices) {
        for (i in edges[b] until edges[b + 1]) power[b] += re[i]
      }
      im.fill(0.0)
      fft.transform(re, im, true)
      var peak = re[0] * .32
      var period = 0
      for (i in 60..340) {
        if (re[i] > peak && re[i] > re[i - 1] && re[i] >= re[i + 1]) {
          peak = re[i]
          period = i
        }
      }
      if (period != 0) periods.add(period)
    }
    val total = power.sum()
    if (!total.isFinite() || total < 1e-6) return null
    for (i in power.indices) power[i] = ln(power[i] / total + 1e-6)
    periods.sort()
    return Features(power, if (periods.size >= 4) 24000.0 / periods[periods.size / 2] else 0.0)
  }

  fun choose(
    reference: FloatArray,
    candidates: List<FloatArray>,
    check: () -> Unit,
    render: (Int, DongLaoPrompt) -> FloatArray,
  ): DongLaoPrompt {
    val target = requireNotNull(features(reference, check))
    var best: DongLaoPrompt? = null
    var distance = Double.POSITIVE_INFINITY
    var id = 0
    fun compare(candidate: DongLaoPrompt) {
      check()
      val trial = render(id++, candidate)
      check()
      if (trial.size !in 24000..95040 || trial.count { abs(it) > .98f } > trial.size / 100) return
      val measured = features(trial, check) ?: return
      val score = target.distance(measured)
      val margin = if (candidate.tuned) 0.0 else .08
      if (score + margin < distance) {
        distance = score
        best = candidate
      }
    }
    for (values in candidates) compare(DongLaoPrompt(values, true))
    compare(DongLaoPrompt(candidates.first(), false))
    return checkNotNull(best) { "No valid calibration audio" }
  }
}
