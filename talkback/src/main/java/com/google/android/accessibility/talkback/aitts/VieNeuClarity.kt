package com.google.android.accessibility.talkback.aitts

import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlin.math.withSign

internal class VieNeuClarity(highTier: Boolean = false, private val brightness: Double? = null) {
  private class Biquad(
    private val b0: Double,
    private val b1: Double,
    private val b2: Double,
    private val a1: Double,
    private val a2: Double,
  ) {
    private var s1 = 0.0
    private var s2 = 0.0

    fun step(input: Double): Double {
      val out = input * b0 + s1
      s1 = input * b1 - out * a1 + s2
      s2 = input * b2 - out * a2
      return out
    }
  }

  private val highPass65 = Biquad(0.99400166, -1.98800332, 0.99400166, -1.98796734, 0.98803930)
  // Chest warmth (+1.5 dB @ 155 Hz, Q=1.1) and tight anti-mud cut (-1.5 dB @ 350 Hz, Q=1.4)
  private val warmth155 = Biquad(1.00158116, -1.98281576, 0.98164279, -1.98281576, 0.98322395)
  private val antiMud350 = Biquad(0.99722133, -1.96289921, 0.96773976, -1.96289921, 0.96496108)
  // Articulate presence (+2.6 dB @ 3.3 kHz, Q=1.05)
  private val clarity3300 = Biquad(1.05112385, -1.55019632, 0.65587166, -1.55019632, 0.70699551)
  // Normal tier: bright vocal air (+1.3 dB @ 9.0 kHz) while gently rolling off >13.2 kHz INT8 grit.
  // High tier: smooth open air shelf (+1.6 dB @ 9.5 kHz).
  private val normalAir9000 = if (highTier) null else Biquad(1.03251015, -0.61124854, 0.56475927, -0.61124854, 0.59726942)
  private val hfShape = if (highTier) {
    Biquad(1.11543807, -0.47098369, 0.18525434, -0.32195364, 0.15166236)
  } else {
    Biquad(0.88673377, 0.23117343, 0.16281606, 0.10712116, 0.17360211)
  }
  private val sibilanceBand = Biquad(0.18010549, 0.0, -0.18010549, -1.04854506, 0.63978903)
  private var sibilancePower = 0.0
  private var totalPower = 0.0
  private var deEssAmount = 0.0
  private var voiceEnv = 0.0
  private var levelGain = 1.0
  private var desiredGain = 1.0
  private var levelCountdown = 0

  private val shelf = brightness?.takeIf { it > 0.0 }?.let {
    val a = 10.0.pow(it / 40.0)
    val w = 2.0 * Math.PI * 2400.0 / 48000.0
    val c = kotlin.math.cos(w)
    val b = sqrt(2.0 * a) * kotlin.math.sin(w)
    val scale = a + 1 - (a - 1) * c + b
    Biquad(
      a * (a + 1 + (a - 1) * c + b) / scale,
      -2 * a * (a - 1 + (a + 1) * c) / scale,
      a * (a + 1 + (a - 1) * c - b) / scale,
      2 * (a - 1 - (a + 1) * c) / scale,
      (a + 1 - (a - 1) * c - b) / scale,
    )
  }

  fun apply(input: Float): Float {
    if (brightness != null) return shelf?.step(input.toDouble())?.toFloat() ?: input
    val clean = highPass65.step(input.toDouble())
    val body = antiMud350.step(warmth155.step(clean))
    val present = clarity3300.step(body)
    val bright = normalAir9000?.step(present) ?: present
    val shaped = hfShape.step(bright)
    val sibilant = sibilanceBand.step(shaped)
    sibilancePower += 0.00692 * (sibilant * sibilant - sibilancePower)
    totalPower += 0.00692 * (shaped * shaped - totalPower)
    val ratio = sibilancePower / (totalPower + 0.000025)
    val excess = ((ratio - 0.05) * 5.0).coerceIn(0.0, 1.0)
    val target = 0.52 * excess
    deEssAmount += (if (target > deEssAmount) 0.0138 else 0.00083) * (target - deEssAmount)
    val deEssed = shaped - deEssAmount * sibilant

    // Gentle 1-pole speech leveler: lifts quiet syllables/endings without raising silence floor
    // and softly tames hot peaks before the limiter.
    val sq = deEssed * deEssed
    voiceEnv += (if (sq > voiceEnv) 0.0026 else 0.00017) * (sq - voiceEnv)
    if (levelCountdown == 0) {
      levelCountdown = 63
      val rms = sqrt(voiceEnv + 1e-12)
      desiredGain = when {
        rms > 0.018 && rms < 0.12 -> {
          val blend = ((rms - 0.018) / 0.02).coerceAtMost(1.0)
          1.0 + blend * ((0.12 / rms).pow(0.30) - 1.0).coerceAtMost(0.23)
        }
        rms > 0.28 -> (0.28 / rms).pow(0.35)
        else -> 1.0
      }
    } else {
      levelCountdown--
    }
    levelGain += (if (desiredGain < levelGain) 0.0035 else 0.0005) * (desiredGain - levelGain)
    return (deEssed * levelGain).toFloat()
  }

  fun toPcm16(samples: FloatArray): ShortArray {
    val out = ShortArray(samples.size)
    for (i in samples.indices) {
      val clamped = samples[i].coerceIn(-1f, 1f)
      var scaled = apply(clamped) * 32768f
      val magnitude = abs(scaled)
      if (magnitude > KNEE) {
        val excess = magnitude - KNEE
        scaled = (KNEE + ROOM * excess / (ROOM + excess)).withSign(scaled)
      }
      out[i] = scaled.roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
    }
    return out
  }

  companion object {
    private const val KNEE = 30200f
    private const val ROOM = 1800f
  }
}
