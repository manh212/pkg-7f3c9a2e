package com.google.android.accessibility.talkback.aitts

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.io.Closeable
import java.io.File
import java.nio.FloatBuffer
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

class DongLaoAudioSr(modelFile: File, maxThreads: Int) : Closeable {
  private val env: OrtEnvironment = OrtEnvironment.getEnvironment()
  private val options: OrtSession.SessionOptions
  private val session: OrtSession

  init {
    val opts = OrtSession.SessionOptions()
    try {
      opts.setIntraOpNumThreads(maxThreads.coerceIn(1, 4))
      opts.setInterOpNumThreads(1)
      opts.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
      opts.addConfigEntry("session.intra_op.allow_spinning", "0")
      options = opts
      session = env.createSession(modelFile.absolutePath, opts)
    } catch (e: Throwable) {
      runCatching { opts.close() }
      throw e
    }
  }

  @Synchronized fun enhance24kTo48k(pcm24k: ShortArray, fadeIn: Boolean): ShortArray {
    if (pcm24k.isEmpty()) return ShortArray(0)
    val input = FloatArray(pcm24k.size) { pcm24k[it] * INV_PCM }
    val enhanced = enhanceFloat24kTo48k(input)
    return quantize(enhanced, fadeIn)
  }

  private fun enhanceFloat24kTo48k(input: FloatArray): FloatArray {
    val w = upsample2xKaiser(input)
    val n = w.size
    val padded = max(2 * N_FFT, ((n + HOP - 1) / HOP) * HOP)
    val wp = FloatArray(padded)
    System.arraycopy(w, 0, wp, 0, n)

    val refSize = padded + 2 * PAD
    val ref = FloatArray(refSize)
    for (i in 0 until PAD) {
      ref[PAD - 1 - i] = wp[1 + i]
    }
    System.arraycopy(wp, 0, ref, PAD, padded)
    for (i in 0 until PAD) {
      ref[PAD + padded + i] = wp[padded - 2 - i]
    }

    val frames = (refSize - N_FFT) / HOP + 1
    val mag = FloatArray(frames * N_BINS)
    val re = FloatArray(N_FFT)
    val im = FloatArray(N_FFT)
    for (t in 0 until frames) {
      val base = t * HOP
      for (i in 0 until N_FFT) {
        re[i] = ref[base + i] * HANN[i]
        im[i] = 0f
      }
      fft(re, im, false)
      val outBase = t * N_BINS
      for (k in 0 until N_BINS) {
        mag[outBase + k] = hypot(re[k], im[k])
      }
    }

    val spec = runModel(mag, frames)
    val hiFull = FloatArray(refSize)
    val envFull = FloatArray(refSize)
    val stride = 2 * NB
    for (t in 0 until frames) {
      java.util.Arrays.fill(re, 0f)
      java.util.Arrays.fill(im, 0f)
      val specBase = t * stride
      for (k in KCUT until N_BINS) {
        val b = k - K0
        val rv = spec[specBase + b]
        val iv = spec[specBase + NB + b]
        re[k] = rv
        im[k] = iv
        if (k < N_FFT / 2) {
          re[N_FFT - k] = rv
          im[N_FFT - k] = -iv
        }
      }
      fft(re, im, true)
      val base = t * HOP
      for (i in 0 until N_FFT) {
        val wv = HANN[i]
        hiFull[base + i] += re[i] * wv
        envFull[base + i] += wv * wv
      }
    }

    val out = FloatArray(n)
    for (i in 0 until n) {
      val e = envFull[PAD + i]
      val hi = if (e > 1e-8f) hiFull[PAD + i] / e else 0f
      out[i] = wp[i] + hi
    }
    return out
  }

  private fun runModel(mag: FloatArray, frames: Int): FloatArray {
    val shape = longArrayOf(1L, frames.toLong(), N_BINS.toLong())
    OnnxTensor.createTensor(env, FloatBuffer.wrap(mag), shape).use { inputTensor ->
      session.run(mapOf("mag" to inputTensor)).use { result ->
        val outTensor = result[0] as OnnxTensor
        val fb = outTensor.floatBuffer
        val out = FloatArray(fb.remaining())
        fb.get(out)
        return out
      }
    }
  }

  override fun close() {
    runCatching { session.close() }
    runCatching { options.close() }
  }

  companion object {
    const val SAMPLE_RATE_IN = 24000
    const val SAMPLE_RATE_OUT = 48000
    internal const val N_FFT = 2048
    internal const val N_BINS = N_FFT / 2 + 1
    internal const val HOP = 512
    internal const val PAD = (N_FFT - HOP) / 2
    internal const val K0 = 168
    internal const val NB = 857
    internal const val KCUT = 512
    private const val FIR_TAPS = 129
    private const val FIR_HALF = 64
    private const val KAISER_BETA = 9.0
    private const val INV_PCM = 1f / 32768f
    private const val KNEE = 30800f
    private const val ROOM = 1600f
    private const val RAMP_48K = SAMPLE_RATE_OUT / 200

    private val HANN = FloatArray(N_FFT) { i ->
      (0.5 - 0.5 * cos(2.0 * PI * i / N_FFT)).toFloat()
    }

    private val KAISER_CENTER: Float
    private val KAISER_ODD = FloatArray(FIR_HALF / 2)

    private val BIT_REV = IntArray(N_FFT).also { table ->
      val bits = Integer.numberOfTrailingZeros(N_FFT)
      for (i in 0 until N_FFT) {
        table[i] = Integer.reverse(i) ushr (32 - bits)
      }
    }

    private val COS_TABLE = FloatArray(N_FFT / 2) { i ->
      cos(2.0 * PI * i / N_FFT).toFloat()
    }

    private val SIN_TABLE = FloatArray(N_FFT / 2) { i ->
      sin(2.0 * PI * i / N_FFT).toFloat()
    }

    init {
      val taps = DoubleArray(FIR_TAPS)
      val denom = besselI0(KAISER_BETA)
      var sum = 0.0
      for (i in 0 until FIR_TAPS) {
        val m = (i - FIR_HALF).toDouble()
        val sinc = if (m == 0.0) 0.5 else sin(0.5 * PI * m) / (PI * m)
        val r = m / FIR_HALF
        val w = besselI0(KAISER_BETA * sqrt(max(0.0, 1.0 - r * r))) / denom
        val v = sinc * w
        taps[i] = v
        sum += v
      }
      for (i in 0 until FIR_TAPS) {
        taps[i] = (taps[i] / sum) * 2.0
      }
      KAISER_CENTER = taps[FIR_HALF].toFloat()
      for (j in 0 until FIR_HALF / 2) {
        KAISER_ODD[j] = taps[FIR_HALF - (2 * j + 1)].toFloat()
      }
    }

    internal fun besselI0(x: Double): Double {
      val halfX = x * 0.5
      var term = 1.0
      var sum = 1.0
      var k = 1
      while (k <= 40) {
        val ratio = halfX / k
        term *= ratio * ratio
        sum += term
        if (term < sum * 1e-15) break
        k++
      }
      return sum
    }

    internal fun upsample2xKaiser(input: FloatArray): FloatArray {
      val len = input.size
      val out = FloatArray(len * 2)
      val oddCount = KAISER_ODD.size
      for (k in 0 until len) {
        out[2 * k] = KAISER_CENTER * input[k]
        var acc = 0f
        for (j in 0 until oddCount) {
          val left = k - j
          val right = k + 1 + j
          val sum = (if (left >= 0) input[left] else 0f) + (if (right < len) input[right] else 0f)
          acc += KAISER_ODD[j] * sum
        }
        out[2 * k + 1] = acc
      }
      return out
    }

    internal fun fft(re: FloatArray, im: FloatArray, inverse: Boolean) {
      val n = re.size
      for (i in 0 until n) {
        val j = BIT_REV[i]
        if (i < j) {
          val tr = re[i]; re[i] = re[j]; re[j] = tr
          val ti = im[i]; im[i] = im[j]; im[j] = ti
        }
      }
      var len = 2
      while (len <= n) {
        val half = len shr 1
        val step = n / len
        var i = 0
        while (i < n) {
          var twIdx = 0
          for (j in 0 until half) {
            val wr = COS_TABLE[twIdx]
            val wi = if (inverse) SIN_TABLE[twIdx] else -SIN_TABLE[twIdx]
            val uRe = re[i + j]
            val uIm = im[i + j]
            val vRe = re[i + j + half]
            val vIm = im[i + j + half]
            val tRe = wr * vRe - wi * vIm
            val tIm = wr * vIm + wi * vRe
            re[i + j] = uRe + tRe
            im[i + j] = uIm + tIm
            re[i + j + half] = uRe - tRe
            im[i + j + half] = uIm - tIm
            twIdx += step
          }
          i += len
        }
        len = len shl 1
      }
      if (inverse) {
        val invN = 1f / n
        for (i in 0 until n) {
          re[i] *= invN
          im[i] *= invN
        }
      }
    }

    internal fun quantize(samples: FloatArray, fadeIn: Boolean): ShortArray {
      val out = ShortArray(samples.size)
      for (i in samples.indices) {
        var v = samples[i] * 32768f
        if (fadeIn && i < RAMP_48K) {
          val t = i / RAMP_48K.toFloat()
          v *= t * t * (3f - 2f * t)
        }
        val mag = abs(v)
        if (mag > KNEE) {
          val excess = mag - KNEE
          v = Math.copySign(KNEE + ROOM * excess / (ROOM + excess), v)
        }
        out[i] = v.roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
      }
      return out
    }
  }
}
