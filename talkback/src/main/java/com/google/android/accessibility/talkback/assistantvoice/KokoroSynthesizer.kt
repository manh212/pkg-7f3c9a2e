package com.google.android.accessibility.talkback.assistantvoice

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import android.content.Context
import java.io.Closeable
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.LongBuffer
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

internal class KokoroSynthesizer(private val context: Context) : Closeable {
  private val lock = Any()
  private var env: OrtEnvironment? = null
  private var session: OrtSession? = null
  private var phonemes: KokoroPhonemes? = null
  private var voicePack: FloatArray? = null
  private var speedIsScalar = true
  private var warmedUp = false

  fun ensureLoaded(models: AssistantVoiceModels): Boolean =
    synchronized(lock) {
      if (session != null && phonemes != null && voicePack != null) return true
      if (!models.isInstalled()) return false
      return runCatching {
        val loadedVoice = loadVoicePack() ?: return false
        val loadedPhonemes =
          KokoroPhonemes.open(context, models.file(AssistantVoiceModels.Part.G2P_DICT).absolutePath)
            ?: return false
        val ortEnv = OrtEnvironment.getEnvironment()
        val modelPath = models.file(AssistantVoiceModels.Part.MODEL).absolutePath
        val ortSession = createOptimizedSession(ortEnv, modelPath)
        val speedInfo = ortSession.inputInfo["speed"]?.info as? TensorInfo
        speedIsScalar = speedInfo?.shape?.isEmpty() ?: true
        env = ortEnv
        session = ortSession
        phonemes = loadedPhonemes
        voicePack = loadedVoice
        warmedUp = false
        true
      }.getOrElse {
        closeLocked()
        false
      }
    }

  private fun createOptimizedSession(ortEnv: OrtEnvironment, modelPath: String): OrtSession {
    val cores = Runtime.getRuntime().availableProcessors()
    val intraThreads = min(6, max(2, cores - 2))
    fun buildOptions(useXnnpack: Boolean): OrtSession.SessionOptions =
      OrtSession.SessionOptions().apply {
        setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
        setIntraOpNumThreads(intraThreads)
        setInterOpNumThreads(1)
        setMemoryPatternOptimization(true)
        setCPUArenaAllocator(true)
        runCatching { addConfigEntry("session.intra_op.allow_spinning", "0") }
        if (useXnnpack) {
          addXnnpack(mapOf("intra_op_num_threads" to intraThreads.toString()))
        }
      }
    return runCatching {
      buildOptions(useXnnpack = true).use { opts -> ortEnv.createSession(modelPath, opts) }
    }.getOrElse {
      buildOptions(useXnnpack = false).use { opts -> ortEnv.createSession(modelPath, opts) }
    }
  }

  fun warmUpInference() {
    synchronized(lock) {
      if (warmedUp || session == null) return
      warmedUp = true
      synthesizePcm16("a")
    }
  }

  fun synthesizePcm16(sentence: String, speed: Float = DEFAULT_SPEED): ShortArray? =
    synchronized(lock) {
      val ortEnv = env ?: return null
      val ortSession = session ?: return null
      val g2p = phonemes ?: return null
      val pack = voicePack ?: return null
      val tokenIds = g2p.encodeSentence(sentence)
      if (tokenIds.size < 3) return null
      val phonemeCount = tokenIds.size - 2
      val styleRow = selectStyleRow(pack, phonemeCount)
      return runCatching {
        val idsTensor =
          OnnxTensor.createTensor(
            ortEnv,
            LongBuffer.wrap(tokenIds),
            longArrayOf(1L, tokenIds.size.toLong()),
          )
        val styleTensor =
          OnnxTensor.createTensor(
            ortEnv,
            FloatBuffer.wrap(styleRow),
            longArrayOf(1L, STYLE_DIM.toLong()),
          )
        val speedTensor =
          if (speedIsScalar) {
            OnnxTensor.createTensor(ortEnv, speed)
          } else {
            OnnxTensor.createTensor(ortEnv, FloatBuffer.wrap(floatArrayOf(speed)), longArrayOf(1L))
          }
        idsTensor.use { ids ->
          styleTensor.use { style ->
            speedTensor.use { spd ->
              val inputs = mapOf("input_ids" to ids, "ref_s" to style, "speed" to spd)
              ortSession.run(inputs).use { results ->
                val raw = extractWaveform(results[0].value) ?: return null
                floatToPcm16(raw)
              }
            }
          }
        }
      }.getOrNull()
    }

  override fun close() {
    synchronized(lock) { closeLocked() }
  }

  private fun closeLocked() {
    runCatching { session?.close() }
    session = null
    runCatching { phonemes?.close() }
    phonemes = null
    voicePack = null
    warmedUp = false
  }

  private fun loadVoicePack(): FloatArray? =
    runCatching {
      val bytes = com.google.android.accessibility.talkback.licensing.ServerAssetVault.openAsset(
        context, "assistant_voice", "thuc_trinh.f32", "aitts_voice"
      ).use { it.readBytes() }
      val floats = FloatArray(bytes.size / 4)
      ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().get(floats)
      if (floats.size < STYLE_DIM) null else floats
    }.getOrNull()

  private fun selectStyleRow(pack: FloatArray, phonemeCount: Int): FloatArray {
    val maxRows = pack.size / STYLE_DIM
    val rowIndex = (min(phonemeCount, maxRows) - 1).coerceAtLeast(0)
    val start = rowIndex * STYLE_DIM
    return pack.copyOfRange(start, start + STYLE_DIM)
  }

  private fun extractWaveform(value: Any?): FloatArray? =
    when (value) {
      is FloatArray -> value
      is Array<*> -> (value.firstOrNull() as? FloatArray)
      else -> null
    }

  private fun floatToPcm16(samples: FloatArray): ShortArray {
    if (samples.isEmpty()) return ShortArray(0)
    var peak = 0f
    for (s in samples) {
      val a = abs(s)
      if (a > peak) peak = a
    }
    val scale = if (peak > 0.98f) 0.95f / peak else 1.0f
    val pcm = ShortArray(samples.size)
    for (i in samples.indices) {
      val v = (samples[i] * scale).coerceIn(-1f, 1f)
      pcm[i] = (v * Short.MAX_VALUE).toInt().toShort()
    }
    return pcm
  }

  companion object {
    const val SAMPLE_RATE = 24_000
    const val STYLE_DIM = 256
    private const val DEFAULT_SPEED = 1.0f
  }
}
