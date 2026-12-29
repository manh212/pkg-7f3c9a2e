package com.google.android.accessibility.talkback.aitts

import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.withSign

internal class VieNeuClarity {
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

  private val highPass40 = Biquad(0.99630444, -1.99260889, 0.99630444, -1.99259523, 0.99262254)
  private val shelf2500 = Biquad(1.27591287, -1.98736472, 0.80811037, -1.49590254, 0.59256106)
  private val presence3800 = Biquad(1.02097547, -1.50878982, 0.69586618, -1.50878982, 0.71684165)
  private val shelf6700 = Biquad(1.31780825, -1.20068346, 0.41299112, -0.72590486, 0.25602077)
  private val highPass5400 = Biquad(0.60319724, -1.20639449, 0.60319724, -1.04220229, 0.37058668)
  private var highPower = 0.0
  private var totalPower = 0.0
  private var amount = 1.0

  fun apply(input: Float): Float {
    val clean = highPass40.step(input.toDouble())
    val high = highPass5400.step(clean)
    highPower += 0.012579 * (high * high - highPower)
    totalPower += 0.012579 * (clean * clean - totalPower)
    val ratio = highPower / (totalPower + 0.000035)
    val excess = ((ratio - 0.32) * 1.9).coerceIn(0.0, 1.0)
    val target = 1.0 - 0.62 * excess
    amount += (if (target < amount) 0.024295 else 0.0010005) * (target - amount)
    val bright = shelf6700.step(presence3800.step(shelf2500.step(clean)))
    return (clean + amount * (bright - clean)).toFloat()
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
    private const val KNEE = 30800f
    private const val ROOM = 1600f
  }
}
