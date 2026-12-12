/*
 * Copyright 2026 Backtalk contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License"); you may not
 * use this file except in compliance with the License. You may obtain a copy of
 * the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS, WITHOUT
 * WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied. See the
 * License for the specific language governing permissions and limitations under
 * the License.
 */

package com.google.android.accessibility.utils.output

import java.util.concurrent.ConcurrentHashMap
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Changes the sample rate of interleaved float audio with a Kaiser-windowed sinc filter, a piece at
 * a time, so that speech can be converted as it arrives. Speech from an engine at 11 or 22 kHz
 * becomes the output's rate without the harshness of simple interpolation.
 */
class SincResampler(
  private val inRate: Int,
  private val outRate: Int,
  private val channels: Int,
) {
  private val table: Array<FloatArray> =
    if (inRate == outRate) {
      emptyArray()
    } else {
      val key = (inRate.toLong() shl 32) or (outRate.toLong() and 0xffffffffL)
      kernelCache.computeIfAbsent(key) {
        kernel(min(1.0, outRate.toDouble() / inRate) * CUTOFF)
      }
    }

  // Input frames not yet used up, interleaved, starting with zeros so the first frames have
  // history. Positions are kept as whole numbers, so that converting in pieces gives exactly the
  // frames converting at once would.
  private var buffer = FloatArray(HALF_TAPS * channels)
  private var bufferFrames = HALF_TAPS
  // Input frames dropped from the start of the buffer, and output frames made, so far.
  private var dropped = 0L
  private var outIndex = 0L

  /** Converts [input], interleaved frames, and returns as many output frames as it can so far. */
  fun process(input: FloatArray): FloatArray {
    if (inRate == outRate) return input
    if (input.isEmpty()) return EMPTY_FLOAT_ARRAY
    append(input)
    return render(stereoFromMono = false)
  }

  /**
   * Converts [input] directly to interleaved stereo output. For mono input at a different sample
   * rate, this fuses resampling and mono-to-stereo expansion into a single exact-sized allocation.
   */
  fun processToStereo(input: FloatArray): FloatArray {
    if (inRate == outRate) return LowLatencyAudio.toStereo(input, channels)
    if (input.isEmpty()) return EMPTY_FLOAT_ARRAY
    append(input)
    return if (channels == 1) {
      render(stereoFromMono = true)
    } else {
      LowLatencyAudio.toStereo(render(stereoFromMono = false), channels)
    }
  }

  /** Returns the output frames still held back for the filter, after the last input. */
  fun flush(): FloatArray {
    if (inRate == outRate) return EMPTY_FLOAT_ARRAY
    appendZeros(HALF_TAPS)
    return render(stereoFromMono = false)
  }

  /** Flushes remaining filter frames directly into interleaved stereo output. */
  fun flushToStereo(): FloatArray {
    if (inRate == outRate) return EMPTY_FLOAT_ARRAY
    appendZeros(HALF_TAPS)
    return if (channels == 1) {
      render(stereoFromMono = true)
    } else {
      LowLatencyAudio.toStereo(render(stereoFromMono = false), channels)
    }
  }

  private fun append(input: FloatArray) {
    val frames = input.size / channels
    if (frames <= 0) return
    val required = (bufferFrames + frames) * channels
    if (required > buffer.size) {
      buffer = buffer.copyOf(maxOf(buffer.size * 2, required))
    }
    System.arraycopy(input, 0, buffer, bufferFrames * channels, frames * channels)
    bufferFrames += frames
  }

  private fun appendZeros(frames: Int) {
    val required = (bufferFrames + frames) * channels
    if (required > buffer.size) {
      buffer = buffer.copyOf(maxOf(buffer.size * 2, required))
    } else {
      buffer.fill(0f, bufferFrames * channels, required)
    }
    bufferFrames += frames
  }

  /** The input frame, in the buffer, that output frame [index] centres on. */
  private fun center(index: Long): Int = (HALF_TAPS + index * inRate / outRate - dropped).toInt()

  /** Renders every output frame whose filter fits in the buffer, then drops used input. */
  private fun render(stereoFromMono: Boolean): FloatArray {
    val maxDiv = bufferFrames.toLong() - 2L * HALF_TAPS + dropped
    if (maxDiv <= 0L) return EMPTY_FLOAT_ARRAY
    val numerator = maxDiv * outRate - 1L
    if (numerator < 0L) return EMPTY_FLOAT_ARRAY
    val endOutIndex = numerator / inRate + 1L
    val outFramesLong = endOutIndex - outIndex
    if (outFramesLong <= 0L) return EMPTY_FLOAT_ARRAY
    val outFrames = outFramesLong.toInt()

    val buf = buffer
    val tbl = table
    val inR = inRate.toLong()
    val outR = outRate.toLong()
    val drop = dropped
    var idx = outIndex
    val out: FloatArray

    if (channels == 1) {
      out = FloatArray(if (stereoFromMono) outFrames * 2 else outFrames)
      var outPos = 0
      for (f in 0 until outFrames) {
        val prod = idx * inR
        val center = (HALF_TAPS + prod / outR - drop).toInt()
        val phase = ((prod % outR) * PHASES / outR).toInt()
        val taps = tbl[phase]
        val first = center - HALF_TAPS + 1
        var sum = 0f
        for (t in 0 until FULL_TAPS) {
          sum += taps[t] * buf[first + t]
        }
        if (stereoFromMono) {
          out[outPos] = sum
          out[outPos + 1] = sum
          outPos += 2
        } else {
          out[outPos] = sum
          outPos++
        }
        idx++
      }
    } else {
      val ch = channels
      out = FloatArray(outFrames * ch)
      var outPos = 0
      for (f in 0 until outFrames) {
        val prod = idx * inR
        val center = (HALF_TAPS + prod / outR - drop).toInt()
        val phase = ((prod % outR) * PHASES / outR).toInt()
        val taps = tbl[phase]
        val firstBase = (center - HALF_TAPS + 1) * ch
        for (c in 0 until ch) {
          var sum = 0f
          var bufIndex = firstBase + c
          for (t in 0 until FULL_TAPS) {
            sum += taps[t] * buf[bufIndex]
            bufIndex += ch
          }
          out[outPos++] = sum
        }
        idx++
      }
    }
    outIndex = idx

    // Keep only the history the next output frame needs.
    val keepFrom = center(outIndex) - HALF_TAPS + 1
    if (keepFrom > 0) {
      System.arraycopy(buffer, keepFrom * channels, buffer, 0, (bufferFrames - keepFrom) * channels)
      bufferFrames -= keepFrom
      dropped += keepFrom
    }
    return out
  }

  companion object {
    private const val HALF_TAPS = 16
    private const val FULL_TAPS = HALF_TAPS * 2
    private val EMPTY_FLOAT_ARRAY = FloatArray(0)
    private const val PHASES = 256
    private const val CUTOFF = 0.95
    private const val KAISER_BETA = 8.0
    private val kernelCache = ConcurrentHashMap<Long, Array<FloatArray>>()

    /** Filter taps for each fractional position between input frames. */
    private fun kernel(cutoff: Double): Array<FloatArray> =
      Array(PHASES) { phase ->
        val fraction = phase.toDouble() / PHASES
        val taps = FloatArray(HALF_TAPS * 2)
        var sum = 0.0
        val values = DoubleArray(HALF_TAPS * 2) { i ->
          val x = (i - HALF_TAPS + 1) - fraction
          val value = cutoff * sinc(cutoff * x) * kaiser(x / HALF_TAPS)
          sum += value
          value
        }
        // Each phase passes steady signals unchanged.
        for (i in taps.indices) taps[i] = (values[i] / sum).toFloat()
        taps
      }

    private fun sinc(x: Double): Double = if (abs(x) < 1e-9) 1.0 else sin(PI * x) / (PI * x)

    private fun kaiser(x: Double): Double {
      if (abs(x) > 1) return 0.0
      return besselI0(KAISER_BETA * sqrt(1 - x * x)) / besselI0(KAISER_BETA)
    }

    private fun besselI0(x: Double): Double {
      var sum = 1.0
      var term = 1.0
      var k = 1
      while (term > 1e-10 * sum) {
        term *= (x / (2 * k)) * (x / (2 * k))
        sum += term
        k++
      }
      return sum
    }
  }
}
