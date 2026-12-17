package com.google.android.accessibility.talkback.aitts

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.util.LruCache
import com.google.android.accessibility.utils.output.InternalAiTts
import com.google.android.libraries.accessibility.utils.log.LogUtils
import java.io.Closeable
import java.nio.FloatBuffer
import java.nio.LongBuffer
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Native ONNX Runtime FP32 16-step synthesizer (`enc.onnx`, `cfm.onnx`, `dec.onnx`) producing
 * 24 kHz mono PCM audio, tuned for low screen-reader latency.
 */
internal class AiTtsSynthesizer(private val context: Context) : Closeable {
  companion object {
    private const val TAG = "AiTtsSynthesizer"
    const val SAMPLE_RATE = 24_000
    private const val ENC_DIM = 256
    private const val LATENT_DIM = 32
    private const val SPEAKER_DIM = 192
    private const val STEPS_LOW = 8
    private const val STEPS_MEDIUM = 12
    private const val STEPS_HIGH = 16
    private const val CFG_LOW = 2.8f
    private const val CFG_MEDIUM = 3.0f
    private const val CFG_HIGH = 3.0f
    private const val PEAK_HEADROOM = 0.92f
    private const val EDGE_FADE_SAMPLES = 96 // 4 ms smooth fade-in/out to prevent chunk clicks
    private const val MIN_SYLLABLE_MS = 160.0
    private const val MIN_SYLLABLE_MS_FAST = 125.0
    private const val MAX_CACHE_BYTES = 8 * 1024 * 1024 // 8 MB (~175s) short-utterance PCM cache
    private const val MAX_CACHE_CHARS = 80
  }

  private val lock = Any()
  private var env: OrtEnvironment? = null
  private var encSession: OrtSession? = null
  private var cfmSession: OrtSession? = null
  private var decSession: OrtSession? = null

  private val shortCache =
    object : LruCache<String, ShortArray>(MAX_CACHE_BYTES) {
      override fun sizeOf(key: String, value: ShortArray): Int = value.size * 2
    }

  fun ensureLoaded(): Boolean =
    synchronized(lock) {
      if (encSession != null && cfmSession != null && decSession != null) return true
      if (!AiVoiceModels.isTtsReady(context)) return false
      return runCatching {
        val environment = env ?: OrtEnvironment.getEnvironment().also { env = it }
        val threads = (Runtime.getRuntime().availableProcessors() / 2).coerceIn(2, 4)
        try {
          val enc = createSessionSafe(
            environment,
            AiVoiceModels.ttsFile(context, AiVoiceModels.TtsPart.ENC).absolutePath,
            threads,
          )
          val cfm = createSessionSafe(
            environment,
            AiVoiceModels.ttsFile(context, AiVoiceModels.TtsPart.CFM).absolutePath,
            threads,
          )
          val dec = createSessionSafe(
            environment,
            AiVoiceModels.ttsFile(context, AiVoiceModels.TtsPart.DEC).absolutePath,
            threads,
          )
          encSession = enc
          cfmSession = cfm
          decSession = dec
          true
        } catch (t: Throwable) {
          releaseLocked()
          throw t
        }
      }.onFailure {
        LogUtils.e(TAG, it, "Failed to load AI TTS sessions")
      }.getOrDefault(false)
    }

  fun synthesizeChunk(
    chunk: String,
    voiceId: String,
    embedding: FloatArray,
    speed: Float,
    pitch: Float,
    seed: Int,
    quality: Int = InternalAiTts.QUALITY_MEDIUM,
    isActive: () -> Boolean,
  ): ShortArray? {
    if (!isActive() || chunk.isBlank()) return ShortArray(0)
    val clampedSpeed = speed.coerceIn(0.5f, 3.0f)
    val clampedPitch = pitch.coerceIn(0.8f, 1.25f)
    val q = InternalAiTts.clampQuality(quality)
    val cacheKey = if (chunk.length <= MAX_CACHE_CHARS) {
      "$voiceId|q$q|${(clampedSpeed * 100).roundToInt()}|${(clampedPitch * 100).roundToInt()}|$chunk"
    } else null
    cacheKey?.let { key -> shortCache.get(key)?.let { return it } }

    if (!ensureLoaded()) return null
    val audioFloat = synchronized(lock) {
      val environment = env ?: return null
      val enc = encSession ?: return null
      val cfm = cfmSession ?: return null
      val dec = decSession ?: return null
      runInference(
        environment = environment,
        enc = enc,
        cfm = cfm,
        dec = dec,
        normChunk = chunk,
        spk = embedding,
        modelSpeed = (clampedSpeed / clampedPitch).coerceIn(0.4f, 3.5f),
        seed = seed,
        quality = q,
        isActive = isActive,
      )
    } ?: return null

    if (!isActive()) return null
    val pitched = shiftPitch(audioFloat, clampedPitch)
    val pcm = floatToCleanPcm16(pitched)
    cacheKey?.let { if (pcm.isNotEmpty()) shortCache.put(it, pcm) }
    return pcm
  }

  private fun runInference(
    environment: OrtEnvironment,
    enc: OrtSession,
    cfm: OrtSession,
    dec: OrtSession,
    normChunk: String,
    spk: FloatArray,
    modelSpeed: Float,
    seed: Int,
    quality: Int,
    isActive: () -> Boolean,
  ): FloatArray? {
    val steps = when (quality) {
      InternalAiTts.QUALITY_LOW -> STEPS_LOW
      InternalAiTts.QUALITY_HIGH -> STEPS_HIGH
      else -> STEPS_MEDIUM
    }
    val cfgWeight = when (quality) {
      InternalAiTts.QUALITY_LOW -> CFG_LOW
      InternalAiTts.QUALITY_HIGH -> CFG_HIGH
      else -> CFG_MEDIUM
    }
    val encoded = AiTextNormalizer.encodeText(normChunk)
    val n = encoded.ids.size
    if (n == 0) return FloatArray(0)

    val idsLong = LongArray(n) { encoded.ids[it].toLong() }
    val tonesLong = LongArray(n) { encoded.tones[it].toLong() }

    val spkTensor = OnnxTensor.createTensor(
      environment,
      FloatBuffer.wrap(spk),
      longArrayOf(1L, SPEAKER_DIM.toLong()),
    )
    try {
      // 1. Encoder pass
      val hFlat: FloatArray
      val logDur: FloatArray
      val idsTensor = OnnxTensor.createTensor(environment, LongBuffer.wrap(idsLong), longArrayOf(1L, n.toLong()))
      val tonesTensor = OnnxTensor.createTensor(environment, LongBuffer.wrap(tonesLong), longArrayOf(1L, n.toLong()))
      try {
        enc.run(mapOf("ids" to idsTensor, "tones" to tonesTensor, "spk" to spkTensor)).use { out ->
          hFlat = extractFloatArray(out.get("h").get() as OnnxTensor)
          logDur = extractFloatArray(out.get("logdur").get() as OnnxTensor)
        }
      } finally {
        idsTensor.close()
        tonesTensor.close()
      }

      if (!isActive()) return null

      // 2. Duration expansion
      val dur0 = IntArray(n) { i ->
        max(1, ((exp(logDur[i].toDouble()) - 1.0) / modelSpeed.toDouble()).roundToInt())
      }
      val syllableFloorMs = if (modelSpeed >= 1.5f) MIN_SYLLABLE_MS_FAST else MIN_SYLLABLE_MS
      val minFrames = AiTextNormalizer.pyRound(syllableFloorMs / 40.0 / modelSpeed.toDouble())
      val dur = AiTextNormalizer.joinDurations(
        AiTextNormalizer.floorDurations(dur0, encoded, minFrames),
        encoded,
      )
      var totalFrames = 0
      for (d in dur) totalFrames += d
      if (totalFrames <= 0) return FloatArray(0)

      val cond = FloatArray(ENC_DIM * totalFrames)
      for (c in 0 until ENC_DIM) {
        var o = 0
        val cOffN = c * n
        val cOffT = c * totalFrames
        for (i in 0 until n) {
          val v = hFlat[cOffN + i]
          val repeat = dur[i]
          for (d in 0 until repeat) {
            cond[cOffT + o] = v
            o++
          }
        }
      }

      // 3. Initial Gaussian noise (mulberry32 + Box-Muller, frame-major)
      val rng = MulberryGaussian(seed)
      val x = FloatArray(LATENT_DIM * totalFrames)
      for (t in 0 until totalFrames) {
        for (l in 0 until LATENT_DIM) {
          x[l * totalFrames + t] = rng.nextGaussian()
        }
      }

      // 4. FP32 CFM flow with quality-selected steps & CFG weight
      val condTensor = OnnxTensor.createTensor(
        environment,
        FloatBuffer.wrap(cond),
        longArrayOf(1L, ENC_DIM.toLong(), totalFrames.toLong()),
      )
      val wTensor = OnnxTensor.createTensor(
        environment,
        FloatBuffer.wrap(floatArrayOf(cfgWeight)),
        longArrayOf(1L),
      )
      val xShape = longArrayOf(1L, LATENT_DIM.toLong(), totalFrames.toLong())
      val tShape = longArrayOf(1L)
      val tArr = FloatArray(1)
      val cfmInputs = HashMap<String, OnnxTensor>(5).apply {
        put("cond", condTensor)
        put("spk", spkTensor)
        put("w", wTensor)
      }
      try {
        val invSteps = 1.0f / steps.toFloat()
        for (k in 0 until steps) {
          if (!isActive()) return null
          tArr[0] = k * invSteps
          val tTensor = OnnxTensor.createTensor(environment, FloatBuffer.wrap(tArr), tShape)
          val xTensor = OnnxTensor.createTensor(environment, FloatBuffer.wrap(x), xShape)
          cfmInputs["t"] = tTensor
          cfmInputs["x"] = xTensor
          try {
            cfm.run(cfmInputs).use { out ->
              val vBuf = (out.get("v").get() as OnnxTensor).floatBuffer
              for (i in x.indices) {
                x[i] += vBuf.get(i) * invSteps
              }
            }
          } finally {
            tTensor.close()
            xTensor.close()
          }
        }
      } finally {
        condTensor.close()
        wTensor.close()
      }

      if (!isActive()) return null

      // 5. Vocoder decoder + optimized 3x5 iSTFT
      val mag: FloatArray
      val phase: FloatArray
      val frames: Int
      val zTensor = OnnxTensor.createTensor(environment, FloatBuffer.wrap(x), xShape)
      try {
        dec.run(mapOf("z" to zTensor)).use { out ->
          val magTensor = out.get("mag").get() as OnnxTensor
          val phaseTensor = out.get("phase").get() as OnnxTensor
          frames = magTensor.info.shape[2].toInt()
          mag = extractFloatArray(magTensor)
          phase = extractFloatArray(phaseTensor)
        }
      } finally {
        zTensor.close()
      }

      if (!isActive()) return null
      return AiIstft.istft(mag, phase, frames)
    } finally {
      spkTensor.close()
    }
  }

  private fun extractFloatArray(tensor: OnnxTensor): FloatArray {
    val fb = tensor.floatBuffer
    val out = FloatArray(fb.remaining())
    fb.get(out)
    return out
  }

  private fun floatToCleanPcm16(audio: FloatArray): ShortArray {
    if (audio.isEmpty()) return ShortArray(0)
    var peak = 0f
    for (v in audio) {
      if (v.isFinite()) {
        val a = abs(v)
        if (a > peak) peak = a
      }
    }
    // Peak-normalize with -0.7 dB headroom (like official infer.py 0.99/peak) so neither
    // 16-bit quantization nor 24->48 kHz sinc upsampling ever clips/buzzes.
    val scale = if (peak > PEAK_HEADROOM) PEAK_HEADROOM / peak else 1f
    val fade = if (audio.size > EDGE_FADE_SAMPLES * 3) EDGE_FADE_SAMPLES else 0
    val lastIdx = audio.size - 1
    return ShortArray(audio.size) { i ->
      val raw = audio[i]
      var v = if (raw.isFinite()) raw * scale else 0f
      if (fade > 0) {
        if (i < fade) {
          v *= i.toFloat() / fade.toFloat()
        } else if (i > lastIdx - fade) {
          v *= (lastIdx - i).toFloat() / fade.toFloat()
        }
      }
      (v.coerceIn(-1f, 1f) * 32767f).roundToInt().toShort()
    }
  }

  private fun shiftPitch(audio: FloatArray, ratio: Float): FloatArray {
    if (abs(ratio - 1f) < 0.005f || audio.isEmpty()) return audio
    val outLen = max(1, (audio.size / ratio).roundToInt())
    val output = FloatArray(outLen)
    val lastIdx = audio.size - 1
    for (i in 0 until outLen) {
      val pos = i * ratio
      val first = min(floor(pos).toInt(), lastIdx)
      val second = min(first + 1, lastIdx)
      output[i] = audio[first] + (audio[second] - audio[first]) * (pos - first)
    }
    return output
  }

  private class MulberryGaussian(seed: Int) {
    private var a: Int = seed

    private fun nextUniform(): Double {
      a += 0x6D2B79F5
      var t = a
      t = (t xor (t ushr 15)) * (t or 1)
      t = t xor (t + ((t xor (t ushr 7)) * (t or 61)))
      val u = (t xor (t ushr 14)).toLong() and 0xFFFFFFFFL
      return u.toDouble() / 4294967296.0
    }

    fun nextGaussian(): Float {
      val r = sqrt(-2.0 * ln(nextUniform() + 1e-12))
      val th = 2.0 * PI * nextUniform()
      return (r * cos(th)).toFloat()
    }
  }

  private fun createSessionSafe(
    environment: OrtEnvironment,
    modelPath: String,
    threads: Int,
  ): OrtSession {
    val xnnOpts = OrtSession.SessionOptions().apply {
      setIntraOpNumThreads(threads)
      setInterOpNumThreads(1)
      setExecutionMode(OrtSession.SessionOptions.ExecutionMode.SEQUENTIAL)
      setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
      setMemoryPatternOptimization(true)
      setCPUArenaAllocator(true)
      runCatching { addConfigEntry("session.intra_op.allow_spinning", "0") }
      runCatching { addConfigEntry("session.inter_op.allow_spinning", "0") }
      runCatching {
        addXnnpack(mapOf("intra_op_num_threads" to threads.toString()))
      }
    }
    try {
      return environment.createSession(modelPath, xnnOpts)
    } catch (t: Throwable) {
      LogUtils.w(TAG, "XNNPACK session failed, retrying on CPU: %s", t.message)
    } finally {
      xnnOpts.close()
    }
    val cpuOpts = OrtSession.SessionOptions().apply {
      setIntraOpNumThreads(threads)
      setInterOpNumThreads(1)
      setExecutionMode(OrtSession.SessionOptions.ExecutionMode.SEQUENTIAL)
      setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
      setMemoryPatternOptimization(true)
      setCPUArenaAllocator(true)
      runCatching { addConfigEntry("session.intra_op.allow_spinning", "0") }
      runCatching { addConfigEntry("session.inter_op.allow_spinning", "0") }
    }
    return try {
      environment.createSession(modelPath, cpuOpts)
    } finally {
      cpuOpts.close()
    }
  }

  private fun releaseLocked() {
    runCatching { encSession?.close() }
    runCatching { cfmSession?.close() }
    runCatching { decSession?.close() }
    encSession = null
    cfmSession = null
    decSession = null
  }

  override fun close() {
    synchronized(lock) {
      releaseLocked()
      shortCache.evictAll()
    }
  }
}
