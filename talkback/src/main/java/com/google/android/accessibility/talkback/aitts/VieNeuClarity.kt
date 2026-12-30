package com.google.android.accessibility.talkback.aitts

import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlin.math.withSign

internal class VieNeuClarity(highTier: Boolean = false) {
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
  private val antiMud280 = Biquad(0.99816348, -1.95694060, 0.96009230, -1.95694060, 0.95825578)
  private val clarity3200 = Biquad(1.06266339, -1.49899954, 0.57819588, -1.49899954, 0.64085928)
  private val hfShape = if (highTier) {
    Biquad(1.03651400, -0.10042024, 0.17955805, -0.05648514, 0.17213695)
  } else {
    Biquad(0.90879632, -0.02070243, 0.15600817, -0.13048215, 0.17458421)
  }
  private val sibilanceBand = Biquad(0.18010549, 0.0, -0.18010549, -1.04854506, 0.63978903)
  private var sibilancePower = 0.0
  private var totalPower = 0.0
  private var deEssAmount = 0.0
  private var voiceEnv = 0.0
  private var levelGain = 1.0

  fun apply(input: Float): Float {
    val clean = highPass65.step(input.toDouble())
    val shaped = hfShape.step(clarity3200.step(antiMud280.step(clean)))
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
    val rms = sqrt(voiceEnv + 1e-12)
    val desiredGain = when {
      rms > 0.018 && rms < 0.12 -> {
        val blend = ((rms - 0.018) / 0.02).coerceAtMost(1.0)
        1.0 + blend * ((0.12 / rms).pow(0.30) - 1.0).coerceAtMost(0.23)
      }
      rms > 0.28 -> (0.28 / rms).pow(0.35)
      else -> 1.0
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
