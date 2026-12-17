package com.google.android.accessibility.talkback.aitts

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.Build
import java.io.IOException
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.ln1p
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Extracts a 192-dimensional speaker embedding from a user audio file using native ONNX Runtime
 * (`campplus.onnx`). Performs 16 kHz mono decoding, best 18-second speech segment selection within
 * the first 75 seconds, 70 Hz high-pass filtering, 80-bin mel filterbank with stationary-noise
 * suppression, and CMVN normalization.
 */
internal object AiVoiceCloner {
  private const val SAMPLE_RATE = 16_000
  private const val MAX_SECONDS = 75
  private const val WINDOW_SIZE = 400
  private const val HOP = 160
  private const val FFT_SIZE = 512
  private const val MEL_BINS = 80

  private fun mel(hz: Double): Double = 1127.0 * ln1p(hz / 700.0)

  private val window = DoubleArray(WINDOW_SIZE) { i ->
    (0.5 - 0.5 * cos(2.0 * PI * i / (WINDOW_SIZE - 1))).pow(0.85)
  }

  private val melFilters: Array<List<Pair<Int, Double>>> = Array(MEL_BINS) { band ->
    val start = mel(20.0)
    val step = (mel(8000.0) - start) / (MEL_BINS + 1)
    val center = start + step * (band + 1)
    val list = ArrayList<Pair<Int, Double>>()
    for (bin in 0 until FFT_SIZE / 2) {
      val w = max(0.0, 1.0 - abs(mel(bin * SAMPLE_RATE.toDouble() / FFT_SIZE) - center) / step)
      if (w > 0.0) list.add(bin to w)
    }
    list
  }

  @Throws(IOException::class)
  fun extractEmbedding(context: Context, uri: Uri, isActive: () -> Boolean): FloatArray {
    if (!AiVoiceModels.isCloneReady(context)) {
      throw IOException("Dữ liệu giọng nói chưa sẵn sàng.")
    }
    val pcm16k = decodeToMono16k(context, uri, isActive)
    return extractEmbeddingFromPcm16k(context, pcm16k, isActive)
  }

  @Throws(IOException::class)
  fun extractEmbeddingFromPcm16k(
    context: Context,
    pcm16k: FloatArray,
    isActive: () -> Boolean,
  ): FloatArray {
    if (!AiVoiceModels.isCloneReady(context)) {
      throw IOException("Dữ liệu giọng nói chưa sẵn sàng.")
    }
    if (!isActive()) throw IOException("Đã hủy.")
    val (segment, noiseLimit) = prepareSample(pcm16k)
    val (features, frames) = speakerFeatures(segment, noiseLimit)
    if (!isActive()) throw IOException("Đã hủy.")

    val env = OrtEnvironment.getEnvironment()
    val threads = (Runtime.getRuntime().availableProcessors() / 2).coerceIn(2, 4)
    val modelPath = AiVoiceModels.cloneFile(context).absolutePath
    val session = createSessionSafe(env, modelPath, threads)
    session.use { s ->
      val inputName = s.inputNames.first()
      val outputName = s.outputNames.first()
      val tensor = OnnxTensor.createTensor(
        env,
        FloatBuffer.wrap(features),
        longArrayOf(1L, frames.toLong(), MEL_BINS.toLong()),
      )
      tensor.use { t ->
        s.run(mapOf(inputName to t)).use { res ->
          val outTensor = res.get(outputName).get() as OnnxTensor
          val fb = outTensor.floatBuffer
          val emb = FloatArray(fb.remaining())
          fb.get(emb)
          if (emb.size != 192 || emb.any { !it.isFinite() }) {
            throw IOException("Không trích xuất được đặc trưng giọng nói.")
          }
          return emb
        }
      }
    }
  }

  private fun createSessionSafe(
    env: OrtEnvironment,
    modelPath: String,
    threads: Int,
  ): OrtSession {
    val xnnOpts = OrtSession.SessionOptions().apply {
      setIntraOpNumThreads(threads)
      setInterOpNumThreads(1)
      setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
      runCatching {
        addXnnpack(mapOf("intra_op_num_threads" to threads.toString()))
      }
    }
    try {
      return env.createSession(modelPath, xnnOpts)
    } catch (_: Throwable) {
      // Fall back to pure CPU if XNNPACK rejects any graph op on this device.
    } finally {
      xnnOpts.close()
    }
    val cpuOpts = OrtSession.SessionOptions().apply {
      setIntraOpNumThreads(threads)
      setInterOpNumThreads(1)
      setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
    }
    return try {
      env.createSession(modelPath, cpuOpts)
    } finally {
      cpuOpts.close()
    }
  }

  private fun decodeToMono16k(context: Context, uri: Uri, isActive: () -> Boolean): FloatArray {
    val extractor = MediaExtractor()
    var codec: MediaCodec? = null
    try {
      extractor.setDataSource(context, uri, null)
      var trackIndex = -1
      var format: MediaFormat? = null
      for (i in 0 until extractor.trackCount) {
        val f = extractor.getTrackFormat(i)
        val mime = f.getString(MediaFormat.KEY_MIME) ?: continue
        if (mime.startsWith("audio/")) {
          trackIndex = i
          format = f
          break
        }
      }
      if (trackIndex < 0 || format == null) {
        throw IOException("Không tìm thấy luồng âm thanh trong tệp.")
      }
      extractor.selectTrack(trackIndex)
      val mime = format.getString(MediaFormat.KEY_MIME)!!
      var sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
      var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
      var pcmEncoding =
        if (Build.VERSION.SDK_INT >= 24 && format.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
          format.getInteger(MediaFormat.KEY_PCM_ENCODING)
        } else {
          AudioFormat.ENCODING_PCM_16BIT
        }

      codec = MediaCodec.createDecoderByType(mime)
      codec.configure(format, null, null, 0)
      codec.start()

      val maxInputSamples = MAX_SECONDS * sampleRate
      val monoRaw = FloatArray(min(maxInputSamples, MAX_SECONDS * 48_000))
      var rawCount = 0
      val info = MediaCodec.BufferInfo()
      var inputDone = false
      var outputDone = false

      while (!outputDone && isActive() && rawCount < monoRaw.size) {
        if (!inputDone) {
          val inIdx = codec.dequeueInputBuffer(10_000L)
          if (inIdx >= 0) {
            val inBuf = codec.getInputBuffer(inIdx)!!
            val sampleSize = extractor.readSampleData(inBuf, 0)
            if (sampleSize < 0) {
              codec.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
              inputDone = true
            } else {
              codec.queueInputBuffer(inIdx, 0, sampleSize, extractor.sampleTime, 0)
              extractor.advance()
            }
          }
        }
        val outIdx = codec.dequeueOutputBuffer(info, 10_000L)
        if (outIdx >= 0) {
          val outBuf = codec.getOutputBuffer(outIdx)
          if (outBuf != null && info.size > 0) {
            outBuf.position(info.offset)
            outBuf.limit(info.offset + info.size)
            val slice = outBuf.slice().order(ByteOrder.LITTLE_ENDIAN)
            if (pcmEncoding == AudioFormat.ENCODING_PCM_FLOAT) {
              val fb = slice.asFloatBuffer()
              val totalFrames = fb.remaining() / max(1, channels)
              for (f in 0 until totalFrames) {
                if (rawCount >= monoRaw.size) break
                var sum = 0f
                for (c in 0 until channels) sum += fb.get()
                monoRaw[rawCount++] = sum / channels
              }
            } else {
              val sb = slice.asShortBuffer()
              val totalFrames = sb.remaining() / max(1, channels)
              for (f in 0 until totalFrames) {
                if (rawCount >= monoRaw.size) break
                var sum = 0f
                for (c in 0 until channels) sum += sb.get() / 32768f
                monoRaw[rawCount++] = sum / channels
              }
            }
          }
          codec.releaseOutputBuffer(outIdx, false)
          if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
            outputDone = true
          }
        } else if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
          val of = codec.outputFormat
          if (of.containsKey(MediaFormat.KEY_SAMPLE_RATE)) sampleRate = of.getInteger(MediaFormat.KEY_SAMPLE_RATE)
          if (of.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) channels = of.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
          if (Build.VERSION.SDK_INT >= 24 && of.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
            pcmEncoding = of.getInteger(MediaFormat.KEY_PCM_ENCODING)
          }
        }
      }

      if (rawCount == 0) throw IOException("Không giải mã được tệp âm thanh. Hãy thử WAV, MP3 hoặc M4A.")
      if (sampleRate == SAMPLE_RATE) {
        return monoRaw.copyOf(min(rawCount, MAX_SECONDS * SAMPLE_RATE))
      }
      // Linear resampling to 16 kHz
      val outLen = min(((rawCount.toLong() * SAMPLE_RATE) / sampleRate).toInt(), MAX_SECONDS * SAMPLE_RATE)
      val ratio = sampleRate.toDouble() / SAMPLE_RATE.toDouble()
      return FloatArray(outLen) { i ->
        val pos = i * ratio
        val idx0 = min(pos.toInt(), rawCount - 1)
        val idx1 = min(idx0 + 1, rawCount - 1)
        val frac = (pos - idx0).toFloat()
        monoRaw[idx0] + (monoRaw[idx1] - monoRaw[idx0]) * frac
      }
    } finally {
      runCatching { codec?.stop() }
      runCatching { codec?.release() }
      runCatching { extractor.release() }
    }
  }

  private fun prepareSample(samples: FloatArray): Pair<FloatArray, Double> {
    if (samples.size < 5 * SAMPLE_RATE) {
      throw IOException("Hãy chọn đoạn ghi âm dài ít nhất 5 giây.")
    }
    val blockSize = SAMPLE_RATE / 20
    val blocks = samples.size / blockSize
    val levels = DoubleArray(blocks)
    val peaks = DoubleArray(blocks)
    val clipped = IntArray(blocks)
    val filtered = FloatArray(samples.size)
    val highPass = exp(-2.0 * PI * 70.0 / SAMPLE_RATE)
    var previous = 0.0
    var state = 0.0
    for (i in samples.indices) {
      val src = samples[i].toDouble()
      state = highPass * (state + src - previous)
      previous = src
      filtered[i] = state.toFloat()
      val b = i / blockSize
      if (b < blocks) {
        levels[b] += (state * state) / blockSize
        peaks[b] = max(peaks[b], abs(state))
        if (abs(src) >= 0.995) clipped[b]++
      }
    }
    for (i in 0 until blocks) levels[i] = sqrt(levels[i])
    val sorted = levels.sortedArray()
    val quiet = sorted[(blocks * 0.15).toInt().coerceIn(0, blocks - 1)]
    val strong = sorted[(blocks * 0.9).toInt().coerceIn(0, blocks - 1)]
    val gate = max(0.0005, min(strong * 0.6, max(quiet * 2.0, strong * 0.12)))
    val scores = DoubleArray(blocks) { i ->
      val crest = peaks[i] / max(levels[i], 0.00001)
      val speech = min(1.0, max(0.0, (levels[i] / gate - 0.8) / 2.0))
      speech * min(1.0, crest / 2.5) - min(2.0, 30.0 * clipped[i] / blockSize)
    }

    val width = 18 * 20
    var best = 0
    if (blocks > width) {
      var score = 0.0
      for (i in 0 until width) score += scores[i]
      var highest = score
      for (i in width until blocks) {
        score += scores[i] - scores[i - width]
        if (score > highest + 1e-6) {
          highest = score
          best = i - width + 1
        }
      }
    }
    val start = best * blockSize
    val end = min(filtered.size, start + 18 * SAMPLE_RATE)
    val segment = filtered.copyOfRange(start, end)
    val selEnd = min(blocks, best + width)
    val selected = levels.copyOfRange(best, selEnd).sortedArray()
    val typicalVoice = selected[(selected.size * 0.9).toInt().coerceIn(0, selected.lastIndex)]
    if (typicalVoice < 0.0005) {
      throw IOException("Đoạn ghi âm quá nhỏ hoặc im lặng. Hãy chọn đoạn nói rõ hơn.")
    }
    val quietThreshold = selected[(selected.size * 0.15).toInt().coerceIn(0, selected.lastIndex)]
    val noiseLimit = if (quietThreshold < typicalVoice * 0.35) quietThreshold * 1.25 else 0.0
    return segment to noiseLimit
  }

  private fun speakerFeatures(samples: FloatArray, noiseLimit: Double): Pair<FloatArray, Int> {
    val frames = 1 + (samples.size - WINDOW_SIZE) / HOP
    val features = FloatArray(frames * MEL_BINS)
    val means = DoubleArray(MEL_BINS)
    val noise = DoubleArray(MEL_BINS)
    var quietFrames = 0
    val real = DoubleArray(FFT_SIZE)
    val imag = DoubleArray(FFT_SIZE)
    val power = DoubleArray(FFT_SIZE / 2)

    for (frame in 0 until frames) {
      val offset = frame * HOP
      var mean = 0.0
      for (i in 0 until WINDOW_SIZE) mean += samples[offset + i]
      mean /= WINDOW_SIZE
      real.fill(0.0)
      imag.fill(0.0)
      var previous = samples[offset] - mean
      var sumSquares = 0.0
      for (i in 0 until WINDOW_SIZE) {
        val current = samples[offset + i] - mean
        sumSquares += current * current
        real[i] = (current - 0.97 * previous) * window[i]
        previous = current
      }
      fft512(real, imag)
      for (bin in power.indices) {
        power[bin] = real[bin] * real[bin] + imag[bin] * imag[bin]
      }
      val quiet = sumSquares <= noiseLimit * noiseLimit * WINDOW_SIZE
      if (quiet) quietFrames++
      for (band in 0 until MEL_BINS) {
        var energy = 0.0
        for ((bin, weight) in melFilters[band]) energy += power[bin] * weight
        features[frame * MEL_BINS + band] = energy.toFloat()
        if (quiet) noise[band] += energy
      }
    }

    if (quietFrames >= 5) {
      for (band in 0 until MEL_BINS) noise[band] *= 0.9 / quietFrames
    } else {
      noise.fill(0.0)
    }

    val floorVal = 2.0.pow(-23)
    for (i in features.indices) {
      val band = i % MEL_BINS
      val energy = features[i].toDouble()
      val v = ln(max(energy - noise[band], max(0.25 * energy, floorVal)))
      features[i] = v.toFloat()
      means[band] += v
    }
    for (band in 0 until MEL_BINS) means[band] /= frames
    for (i in features.indices) {
      features[i] = (features[i] - means[i % MEL_BINS]).toFloat()
    }
    return features to frames
  }

  private fun fft512(real: DoubleArray, imag: DoubleArray) {
    var reversed = 0
    for (i in 1 until FFT_SIZE) {
      var bit = FFT_SIZE shr 1
      while ((reversed and bit) != 0) {
        reversed = reversed xor bit
        bit = bit shr 1
      }
      reversed = reversed xor bit
      if (i < reversed) {
        val tr = real[i]; real[i] = real[reversed]; real[reversed] = tr
      }
    }
    var size = 2
    while (size <= FFT_SIZE) {
      val half = size / 2
      for (offset in 0 until half) {
        val angle = -2.0 * PI * offset / size
        val c = cos(angle)
        val s = sin(angle)
        var i = offset
        while (i < FFT_SIZE) {
          val j = i + half
          val re = c * real[j] - s * imag[j]
          val im = s * real[j] + c * imag[j]
          real[j] = real[i] - re
          imag[j] = imag[i] - im
          real[i] += re
          imag[i] += im
          i += size
        }
      }
      size *= 2
    }
  }
}
