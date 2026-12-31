package com.google.android.accessibility.talkback.aitts

import vn.nghetruyen.app.audio.localtts.VoiceTone
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlin.math.withSign

internal class VieNeuClarity(
  brightness: Double = 0.35,
  tone: VoiceTone = VoiceTone(),
  private val transparentMode: Boolean = brightness == 0.0 && tone.isTransparent,
) {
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
  private fun peak(hz: Double, gain: Double, q: Double): Biquad {
    val angle = 2.0 * Math.PI * hz / 48000.0
    val a = 10.0.pow(gain / 40.0)
    val alpha = sin(angle) / (2.0 * q)
    val inv = 1.0 / (1.0 + alpha / a)
    val mid = -2.0 * cos(angle) * inv
    return Biquad((1.0 + alpha * a) * inv, mid, (1.0 - alpha * a) * inv,
      mid, (1.0 - alpha / a) * inv)
  }

  private val warmth = peak(tone.warmthHz, tone.warmthDb, 1.1)
  private val antiMud = peak(380.0, -0.6, 1.35)
  private val presence = peak(tone.presenceHz, tone.presenceDb, 1.05)
  private val sibilanceBand = run {
    val angle = 2.0 * Math.PI * tone.sibilanceHz / 48000.0
    val alpha = sin(angle) / 3.4
    val inv = 1.0 / (1.0 + alpha)
    Biquad(alpha * inv, 0.0, -alpha * inv, -2.0 * cos(angle) * inv, (1.0 - alpha) * inv)
  }
  private val maxCut = 1.0 - 10.0.pow(-tone.reductionDb / 20.0)
  private val threshold = 10.0.pow(tone.thresholdDb / 20.0)
  private val slope = 1.0 - 1.0 / tone.ratio
  private val makeup = 10.0.pow(tone.makeupDb / 20.0)
  private var sibilancePower = 0.0
  private var totalPower = 0.0
  private var deEssAmount = 0.0
  private var voiceEnv = 0.0
  private var levelGain = 1.0
  private var limEnv = 0.0
  private var limGain = 1.0

  private val shelf = brightness.takeIf { it > 0.0 }?.let {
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

  private fun apply(input: Float): Float {
    val clean = highPass65.step(input.toDouble())
    val body = antiMud.step(warmth.step(clean))
    val present = presence.step(body)
    val shaped = shelf?.step(present) ?: present
    val deEssed = if (maxCut == 0.0) {
      shaped
    } else {
      val sibilant = sibilanceBand.step(shaped)
      sibilancePower += 0.00692 * (sibilant * sibilant - sibilancePower)
      totalPower += 0.00692 * (shaped * shaped - totalPower)
      val ratio = sibilancePower / (totalPower + 0.000025)
      val excess = ((ratio - 0.16) * 2.5).coerceIn(0.0, 1.0)
      val target = maxCut * excess
      deEssAmount += (if (target > deEssAmount) 0.008 else 0.0016) * (target - deEssAmount)
      shaped - deEssAmount * sibilant
    }

    val peakSample = abs(deEssed)
    voiceEnv += (if (peakSample > voiceEnv) COMP_ENV_ATTACK else COMP_ENV_RELEASE) * (peakSample - voiceEnv)
    val targetGain = if (voiceEnv > threshold) makeup * (threshold / voiceEnv).pow(slope) else makeup
    levelGain += (if (targetGain < levelGain) COMP_GAIN_ATTACK else COMP_GAIN_RELEASE) * (targetGain - levelGain)
    return (deEssed * levelGain).toFloat()
  }

  fun toPcm16(samples: FloatArray): ShortArray {
    val out = ShortArray(samples.size)
    if (transparentMode) {
      for (i in samples.indices) {
        val clean = highPass65.step(samples[i].coerceIn(-1f, 1f).toDouble())
        val av = abs(clean)
        limEnv += (if (av > limEnv) LIM_ATTACK else LIM_RELEASE) * (av - limEnv)
        val targetLim = if (limEnv > LIM_CEILING) LIM_CEILING / limEnv else 1.0
        limGain += (if (targetLim < limGain) 0.25 else 0.002) * (targetLim - limGain)
        val finalVal = (clean * limGain).coerceIn(-0.98, 0.98)
        out[i] = (finalVal * 32767.0).roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
      }
      return out
    }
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
    private const val LIM_CEILING = 0.7943282347242815 // -2.0 dBFS
    private const val LIM_ATTACK = 0.04081054851185535 // 1 - exp(-1 / (0.0005 * 48000))
    private const val LIM_RELEASE = 0.0003471619753039991 // 1 - exp(-1 / (0.060 * 48000))
    private const val COMP_ENV_ATTACK = 0.01721162247394997 // 1 - exp(-1 / (0.0012 * 48000))
    private const val COMP_ENV_RELEASE = 0.0002314545861822974 // 1 - exp(-1 / (0.090 * 48000))
    private const val COMP_GAIN_ATTACK = 0.01379282269925435 // 1 - exp(-1 / (0.0015 * 48000))
    private const val COMP_GAIN_RELEASE = 0.0002603828290982373 // 1 - exp(-1 / (0.080 * 48000))

    fun transparent(): VieNeuClarity = VieNeuClarity(brightness = 0.0, transparentMode = true)
  }
}
