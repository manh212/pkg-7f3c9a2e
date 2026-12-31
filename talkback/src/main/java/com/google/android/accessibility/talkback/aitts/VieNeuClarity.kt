package com.google.android.accessibility.talkback.aitts

import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.withSign

internal object VieNeuClarity {
  private const val KNEE = 30200f
  private const val ROOM = 1800f

  fun toPcm16(samples: FloatArray): ShortArray {
    val out = ShortArray(samples.size)
    for (i in samples.indices) {
      val clamped = samples[i].coerceIn(-1f, 1f)
      var scaled = clamped * 32768f
      val magnitude = abs(scaled)
      if (magnitude > KNEE) {
        val excess = magnitude - KNEE
        scaled = (KNEE + ROOM * excess / (ROOM + excess)).withSign(scaled)
      }
      out[i] = scaled.roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
    }
    return out
  }
}
