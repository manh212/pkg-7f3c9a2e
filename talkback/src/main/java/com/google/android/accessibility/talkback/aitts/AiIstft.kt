package com.google.android.accessibility.talkback.aitts

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Exact 1920-point (128 x 15 = 128 x 3 x 5) Inverse STFT matching the AI Voice neural vocoder
 * output (hop = 480, bins = 961, periodic Hann window, center = true).
 *
 * Uses Cooley-Tukey 128 x (3 x 5) factorization with zero modulo operations in inner loops and
 * precomputed window tables (exact within machine epsilon ~3.5e-15 vs direct DFT).
 */
internal object AiIstft {
  private const val RADIX = 128
  private const val GROUPS = 15
  private const val FFT_SIZE = RADIX * GROUPS // 1920
  private const val HOP = 480
  private const val BINS = FFT_SIZE / 2 + 1 // 961

  private val windowNorm = DoubleArray(FFT_SIZE) { n ->
    (0.5 - 0.5 * cos(2.0 * PI * n / FFT_SIZE)) / FFT_SIZE
  }
  private val windowSq = DoubleArray(FFT_SIZE) { n ->
    val w = 0.5 - 0.5 * cos(2.0 * PI * n / FFT_SIZE)
    w * w
  }

  private val reverse = IntArray(RADIX) { n ->
    var x = n
    var b = 0
    for (bit in 0 until 7) {
      b = (b shl 1) or (x and 1)
      x = x shr 1
    }
    b
  }

  private val rootsReal = DoubleArray(FFT_SIZE) { n -> cos(2.0 * PI * n / FFT_SIZE) }
  private val rootsImag = DoubleArray(FFT_SIZE) { n -> sin(2.0 * PI * n / FFT_SIZE) }

  // 5-point and 15-point twiddles for the 3x5 second stage
  private val W5_R1 = cos(2.0 * PI / 5.0)
  private val W5_I1 = sin(2.0 * PI / 5.0)
  private val W5_R2 = cos(4.0 * PI / 5.0)
  private val W5_I2 = sin(4.0 * PI / 5.0)
  private val S3 = sin(2.0 * PI / 3.0) // sqrt(3)/2

  private val w15Real = DoubleArray(15) { k -> cos(2.0 * PI * k / 15.0) }
  private val w15Imag = DoubleArray(15) { k -> sin(2.0 * PI * k / 15.0) }

  fun istft(magnitude: FloatArray, phase: FloatArray, frames: Int): FloatArray {
    if (frames <= 0) return FloatArray(0)
    val length = HOP * (frames - 1) + FFT_SIZE
    val signal = DoubleArray(length)
    val weight = DoubleArray(length)
    val spectrumReal = DoubleArray(FFT_SIZE)
    val spectrumImag = DoubleArray(FFT_SIZE)
    val real = DoubleArray(FFT_SIZE)
    val imag = DoubleArray(FFT_SIZE)
    val ar = DoubleArray(GROUPS)
    val ai = DoubleArray(GROUPS)
    val br = DoubleArray(GROUPS)
    val bi = DoubleArray(GROUPS)

    for (frame in 0 until frames) {
      // 1. Conjugate-symmetric spectrum from magnitude & phase
      for (k in 0 until BINS) {
        val offset = k * frames + frame
        val rawM = magnitude[offset].toDouble()
        val m = if (rawM.isFinite()) rawM.coerceIn(0.0, 100.0) else 0.0
        val rawP = phase[offset].toDouble()
        val p = if (rawP.isFinite()) rawP else 0.0
        val r = m * cos(p)
        val i = m * sin(p)
        spectrumReal[k] = r
        spectrumImag[k] = i
        if (k > 0 && k < BINS - 1) {
          spectrumReal[FFT_SIZE - k] = r
          spectrumImag[FFT_SIZE - k] = -i
        }
      }

      // 2. Fifteen 128-point radix-2 IFFTs
      for (q in 0 until GROUPS) {
        val base = q * RADIX
        var input = q
        for (s in 0 until RADIX) {
          val dst = base + reverse[s]
          real[dst] = spectrumReal[input]
          imag[dst] = spectrumImag[input]
          input += GROUPS
        }
        var width = 2
        while (width <= RADIX) {
          val half = width shr 1
          val step = FFT_SIZE / width
          var block = base
          while (block < base + RADIX) {
            var twIdx = 0
            for (j in 0 until half) {
              val a = block + j
              val b = a + half
              val c = rootsReal[twIdx]
              val sVal = rootsImag[twIdx]
              val rb = real[b]
              val ib = imag[b]
              val r = rb * c - ib * sVal
              val i = rb * sVal + ib * c
              real[b] = real[a] - r
              imag[b] = imag[a] - i
              real[a] += r
              imag[a] += i
              twIdx += step
            }
            block += width
          }
          width = width shl 1
        }
      }

      // 3. 128 independent 15-point (3 x 5) IDFTs with twiddle factors + overlap-add
      val frameBase = frame * HOP
      for (r in 0 until RADIX) {
        ar[0] = real[r]
        ai[0] = imag[r]
        var tw = r
        var idx = RADIX + r
        for (q in 1 until GROUPS) {
          val wr = rootsReal[tw]
          val wi = rootsImag[tw]
          val rr = real[idx]
          val ii = imag[idx]
          ar[q] = rr * wr - ii * wi
          ai[q] = rr * wi + ii * wr
          tw += r
          idx += RADIX
        }

        // Three 5-point DFTs (q3 = 0, 1, 2) + 15-point twiddle
        for (q3 in 0 until 3) {
          val x0r = ar[q3]; val x0i = ai[q3]
          val x1r = ar[q3 + 3]; val x1i = ai[q3 + 3]
          val x2r = ar[q3 + 6]; val x2i = ai[q3 + 6]
          val x3r = ar[q3 + 9]; val x3i = ai[q3 + 9]
          val x4r = ar[q3 + 12]; val x4i = ai[q3 + 12]

          val t1r = x1r + x4r; val t1i = x1i + x4i
          val t2r = x2r + x3r; val t2i = x2i + x3i
          val t3r = x1r - x4r; val t3i = x1i - x4i
          val t4r = x2r - x3r; val t4i = x2i - x3i

          val q3Base = q3 * 5
          br[q3Base] = x0r + t1r + t2r
          bi[q3Base] = x0i + t1i + t2i

          val m1r = x0r + W5_R1 * t1r + W5_R2 * t2r
          val m1i = x0i + W5_R1 * t1i + W5_R2 * t2i
          val s1r = W5_I1 * t3r + W5_I2 * t4r
          val s1i = W5_I1 * t3i + W5_I2 * t4i
          val b1r = m1r - s1i; val b1i = m1i + s1r
          val b4r = m1r + s1i; val b4i = m1i - s1r

          val m2r = x0r + W5_R2 * t1r + W5_R1 * t2r
          val m2i = x0i + W5_R2 * t1i + W5_R1 * t2i
          val s2r = W5_I2 * t3r - W5_I1 * t4r
          val s2i = W5_I2 * t3i - W5_I1 * t4i
          val b2r = m2r - s2i; val b2i = m2i + s2r
          val b3r = m2r + s2i; val b3i = m2i - s2r

          if (q3 == 0) {
            br[1] = b1r; bi[1] = b1i
            br[2] = b2r; bi[2] = b2i
            br[3] = b3r; bi[3] = b3i
            br[4] = b4r; bi[4] = b4i
          } else {
            val k1 = q3
            val k2 = q3 * 2
            val k3 = q3 * 3
            val k4 = q3 * 4
            br[q3Base + 1] = b1r * w15Real[k1] - b1i * w15Imag[k1]
            bi[q3Base + 1] = b1r * w15Imag[k1] + b1i * w15Real[k1]
            br[q3Base + 2] = b2r * w15Real[k2] - b2i * w15Imag[k2]
            bi[q3Base + 2] = b2r * w15Imag[k2] + b2i * w15Real[k2]
            br[q3Base + 3] = b3r * w15Real[k3] - b3i * w15Imag[k3]
            bi[q3Base + 3] = b3r * w15Imag[k3] + b3i * w15Real[k3]
            br[q3Base + 4] = b4r * w15Real[k4] - b4i * w15Imag[k4]
            bi[q3Base + 4] = b4r * w15Imag[k4] + b4i * w15Real[k4]
          }
        }

        // Five 3-point DFTs (real part only) + direct overlap-add
        var n0 = r
        var n1 = r + 640  // 5 * 128
        var n2 = r + 1280 // 10 * 128
        for (m5 in 0 until 5) {
          val y0r = br[m5]
          val y1r = br[5 + m5]; val y1i = bi[5 + m5]
          val y2r = br[10 + m5]; val y2i = bi[10 + m5]
          val sum12r = y1r + y2r
          val halfSum = y0r - 0.5 * sum12r
          val s3Diff = S3 * (y1i - y2i)

          val v0 = y0r + sum12r
          val v1 = halfSum - s3Diff
          val v2 = halfSum + s3Diff

          val p0 = frameBase + n0
          signal[p0] += v0 * windowNorm[n0]
          weight[p0] += windowSq[n0]

          val p1 = frameBase + n1
          signal[p1] += v1 * windowNorm[n1]
          weight[p1] += windowSq[n1]

          val p2 = frameBase + n2
          signal[p2] += v2 * windowNorm[n2]
          weight[p2] += windowSq[n2]

          n0 += RADIX
          n1 += RADIX
          n2 += RADIX
        }
      }
    }

    val outLen = length - FFT_SIZE
    val output = FloatArray(outLen)
    val halfFft = FFT_SIZE shr 1
    for (n in 0 until outLen) {
      val idx = n + halfFft
      val w = weight[idx]
      output[n] = if (w > 1e-8) (signal[idx] / w).toFloat() else 0f
    }
    return output
  }
}
