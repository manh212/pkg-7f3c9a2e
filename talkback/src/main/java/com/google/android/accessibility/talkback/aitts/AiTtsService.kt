package com.google.android.accessibility.talkback.aitts

import android.app.Service
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.Intent
import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import android.os.ParcelFileDescriptor
import com.google.android.libraries.accessibility.utils.log.LogUtils
import java.io.BufferedOutputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.locks.ReentrantLock
import vn.nghetruyen.app.audio.localtts.DefaultVoicePack
import vn.nghetruyen.app.audio.localtts.FrameWindow
import vn.nghetruyen.app.audio.localtts.LocalTtsCatalog
import vn.nghetruyen.app.audio.localtts.LocalTtsModel
import vn.nghetruyen.app.audio.localtts.LocalTtsRuntimeBackend
import vn.nghetruyen.app.audio.localtts.TurboLocalTtsBridge
import com.google.android.accessibility.utils.output.InternalAiTts

class AiTtsService : Service() {
  private val synthLock = ReentrantLock()
  @Volatile private var synthesizer: AiTtsSynthesizer? = null
  private val cancelledTokens = ConcurrentHashMap<Long, AtomicBoolean>()
  private val activeOps = AtomicInteger(0)
  private val synthExecutor = Executors.newSingleThreadExecutor { task ->
    Thread(task, "aitts-service-worker").apply { isDaemon = true }
  }

  private fun getSynth(): AiTtsSynthesizer =
    synthesizer ?: synchronized(this) {
      synthesizer ?: AiTtsSynthesizer(applicationContext).also { synthesizer = it }
    }

  private val binder = object : Binder() {
    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
      when (code) {
        TRANSACT_PREPARE_TEXT -> {
          data.enforceInterface(DESCRIPTOR)
          val text = data.readString().orEmpty()
          val modelId = data.readString().orEmpty()
          val allowReuseLoaded = data.readInt() != 0
          val result = handlePrepareText(text, modelId, allowReuseLoaded)
          reply?.writeNoException()
          reply?.writeString(result)
          return true
        }
        TRANSACT_SYNTHESIZE_CLIP -> {
          data.enforceInterface(DESCRIPTOR)
          val token = data.readLong()
          val text = data.readString().orEmpty()
          val voiceId = data.readString().orEmpty()
          val modelId = data.readString().orEmpty()
          val allowReuseLoaded = data.readInt() != 0
          val streamFrames = data.readInt() != 0
          val frameRate = data.readFloat()
          val fd = ParcelFileDescriptor.CREATOR.createFromParcel(data)
          val cancelled = AtomicBoolean(false)
          cancelledTokens[token] = cancelled
          synthExecutor.execute {
            handleSynthesizeClip(
              token = token,
              text = text,
              voiceId = voiceId,
              modelId = modelId,
              allowReuseLoaded = allowReuseLoaded,
              streamFrames = streamFrames,
              frameRate = frameRate,
              fd = fd,
              cancelled = cancelled,
            )
          }
          reply?.writeNoException()
          return true
        }
        TRANSACT_SYNTHESIZE_WAV -> {
          data.enforceInterface(DESCRIPTOR)
          val token = data.readLong()
          val text = data.readString().orEmpty()
          val voiceId = data.readString().orEmpty()
          val quality = data.readInt()
          val outPath = data.readString().orEmpty()
          val ok = handleSynthesizeWav(token, text, voiceId, quality, outPath)
          reply?.writeNoException()
          reply?.writeInt(if (ok) 1 else 0)
          return true
        }
        TRANSACT_PREWARM -> {
          data.enforceInterface(DESCRIPTOR)
          val token = data.readLong()
          val modelId = data.readString().orEmpty()
          val voiceId = data.readString().orEmpty()
          val cancelled = AtomicBoolean(false)
          cancelledTokens[token] = cancelled
          synthExecutor.execute {
            handlePrewarm(token, modelId, voiceId, cancelled)
          }
          reply?.writeNoException()
          return true
        }
        TRANSACT_PREPARE_CLONE -> {
          data.enforceInterface(DESCRIPTOR)
          val token = data.readLong()
          val modelId = data.readString().orEmpty()
          val voiceId = data.readString().orEmpty()
          val ok = handlePrepareClone(token, modelId, voiceId)
          reply?.writeNoException()
          reply?.writeInt(if (ok) 1 else 0)
          return true
        }
        TRANSACT_CANCEL -> {
          data.enforceInterface(DESCRIPTOR)
          val token = data.readLong()
          cancelledTokens[token]?.set(true)
          reply?.writeNoException()
          return true
        }
        TRANSACT_FORGET_VOICE -> {
          data.enforceInterface(DESCRIPTOR)
          val voiceId = data.readString().orEmpty()
          DefaultVoicePack.clearCache()
          synthesizer?.forgetVoice(voiceId)
          reply?.writeNoException()
          return true
        }
        TRANSACT_TRIM_MEMORY -> {
          data.enforceInterface(DESCRIPTOR)
          val includeRuntime = data.readInt() != 0
          trimResources(includeRuntime)
          reply?.writeNoException()
          return true
        }
        TRANSACT_RELEASE -> {
          data.enforceInterface(DESCRIPTOR)
          trimResources(true)
          reply?.writeNoException()
          return true
        }
        TRANSACT_STATUS -> {
          data.enforceInterface(DESCRIPTOR)
          val status = synthesizer?.status() ?: "unloaded"
          reply?.writeNoException()
          reply?.writeString(status)
          return true
        }
        else -> return super.onTransact(code, data, reply, flags)
      }
    }
  }

  override fun onBind(intent: Intent?): IBinder = binder

  override fun onLowMemory() {
    super.onLowMemory()
    trimResources(true)
  }

  override fun onTrimMemory(level: Int) {
    super.onTrimMemory(level)
    if (level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL ||
      level >= ComponentCallbacks2.TRIM_MEMORY_COMPLETE) {
      trimResources(true)
    } else if (level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW ||
      level >= ComponentCallbacks2.TRIM_MEMORY_MODERATE) {
      trimResources(false)
    }
  }

  override fun onDestroy() {
    cancelledTokens.values.forEach { it.set(true) }
    cancelledTokens.clear()
    synthesizer?.close()
    synthesizer = null
    synthExecutor.shutdownNow()
    super.onDestroy()
  }

  private fun trimResources(includeRuntime: Boolean) {
    val synth = synthesizer ?: return
    synth.trimCache()
    if (includeRuntime && activeOps.get() == 0 && synthLock.tryLock()) {
      try {
        synth.close()
      } finally {
        synthLock.unlock()
      }
    }
  }

  private fun resolveModelForSingleRuntime(
    requestedModelId: String,
    allowReuseLoaded: Boolean,
  ): LocalTtsModel? {
    val app = applicationContext
    if (allowReuseLoaded) {
      val loadedId = synthesizer?.loadedModelKey()?.first
      if (loadedId != null) {
        LocalTtsCatalog.findById(app, loadedId)?.let { return it }
      }
    }
    return LocalTtsCatalog.findById(app, requestedModelId)
  }

  private fun handlePrepareText(text: String, modelId: String, allowReuseLoaded: Boolean): String? {
    val model = resolveModelForSingleRuntime(modelId, allowReuseLoaded) ?: return null
    val synth = getSynth()
    activeOps.incrementAndGet()
    synthLock.lock()
    return try {
      synth.prepareText(text, model, null)
    } catch (e: Throwable) {
      LogUtils.e(TAG, e, "Remote prepareText failed")
      null
    } finally {
      synthLock.unlock()
      activeOps.decrementAndGet()
    }
  }

  private fun handleSynthesizeClip(
    token: Long,
    text: String,
    voiceId: String,
    modelId: String,
    allowReuseLoaded: Boolean,
    streamFrames: Boolean,
    frameRate: Float,
    fd: ParcelFileDescriptor,
    cancelled: AtomicBoolean,
  ) {
    activeOps.incrementAndGet()
    try {
      ParcelFileDescriptor.AutoCloseOutputStream(fd).use { rawOut ->
        val out = DataOutputStream(BufferedOutputStream(rawOut, 16384))
        val model = resolveModelForSingleRuntime(modelId, allowReuseLoaded)
        if (model == null) {
          out.writeByte(FRAME_ERROR)
          out.flush()
          return
        }
        val synth = getSynth()
        val streamedPcm = if (streamFrames) ArrayList<ShortArray>() else null
        val streamClarity = if (streamFrames) synth.clarity(voiceId) else null
        val writeLock = Any()
        var pipeBroken = false
        val window = if (streamFrames && streamClarity != null && streamedPcm != null) {
          FrameWindow(frameRate) { samples ->
            if (cancelled.get() || pipeBroken) return@FrameWindow
            val pcm = streamClarity.toPcm16(samples)
            if (pcm.isEmpty()) return@FrameWindow
            streamedPcm.add(pcm)
            synchronized(writeLock) {
              try {
                writeFramePcm(out, FRAME_STREAM_PCM, pcm, 0, pcm.size)
                out.flush()
              } catch (_: Exception) {
                pipeBroken = true
                cancelled.set(true)
              }
            }
          }
        } else null

        fun isActive() = !cancelled.get() && !pipeBroken

        synthLock.lock()
        val clip = try {
          synth.useVoice(model, voiceId).use {
            synth.synthesizeClip(
              chunk = text,
              voiceId = voiceId,
              model = model,
              trace = null,
              session = null,
              stream = window,
              streamedPcm = streamedPcm,
              streamClarity = streamClarity,
              isActive = ::isActive,
            )
          }
        } finally {
          synthLock.unlock()
        }

        if (pipeBroken) return
        synchronized(writeLock) {
          if (clip == null) {
            out.writeByte(if (cancelled.get()) FRAME_CANCELLED else FRAME_ERROR)
            out.flush()
            return
          }
          val sent = window?.sent ?: 0
          val start = sent.coerceIn(0, clip.pcm.size)
          val remaining = clip.pcm.size - start
          out.writeByte(FRAME_CLIP_DONE)
          out.writeInt(clip.leading)
          out.writeInt(clip.trailing)
          out.writeByte(clip.backend.ordinal)
          out.writeInt(remaining)
          if (remaining > 0) {
            writeShortArrayLe(out, clip.pcm, start, remaining)
          }
          out.flush()
        }
      }
    } catch (e: Throwable) {
      LogUtils.w(TAG, e, "Remote synthesizeClip failed")
    } finally {
      cancelledTokens.remove(token)
      activeOps.decrementAndGet()
    }
  }

  private fun handleSynthesizeWav(
    token: Long,
    text: String,
    voiceId: String,
    quality: Int,
    outPath: String,
  ): Boolean {
    if (outPath.isBlank()) return false
    val app = applicationContext
    val cancelled = AtomicBoolean(false)
    cancelledTokens[token] = cancelled
    activeOps.incrementAndGet()
    synthLock.lock()
    return try {
      val synth = getSynth()
      val loadedId = synth.loadedModelKey()?.first
      val model = resolveWavModel(app, quality, loadedId) ?: return false
      val resolvedVoice = AiVoiceRegistry.resolveVoiceId(app, voiceId.ifBlank { null })
      val active = { !cancelled.get() && !Thread.currentThread().isInterrupted }
      synth.useVoice(model, resolvedVoice).use {
        if (!active()) return false
        val prepared = synth.prepareText(text, model, null)
        val pieces = TurboLocalTtsBridge.splitSpeechForScreenReader(prepared)
        val pcmParts = ArrayList<ShortArray>(pieces.size * 2)
        var totalSamples = 0
        var previousTail = 0
        for (i in pieces.indices) {
          val clip = synth.synthesizeClip(
            chunk = pieces[i].text,
            voiceId = resolvedVoice,
            model = model,
            trace = null,
            isActive = active,
          ) ?: return false
          if (clip.pcm.isNotEmpty()) {
            if (pcmParts.isNotEmpty()) {
              val padSamples = AiTtsSynthesizer.SAMPLE_RATE * pieces[i - 1].pauseMillis / 1000 - previousTail - clip.leading
              if (padSamples > 0) {
                pcmParts.add(ShortArray(padSamples))
                totalSamples += padSamples
              }
            }
            previousTail = clip.trailing
            pcmParts.add(clip.pcm)
            totalSamples += clip.pcm.size
          }
        }
        if (totalSamples <= 0 || !active()) return false
        writeAiWav16Mono(File(outPath), pcmParts, totalSamples, AiTtsSynthesizer.SAMPLE_RATE)
        true
      }
    } catch (e: Throwable) {
      LogUtils.e(TAG, e, "Remote synthesizeWav failed")
      false
    } finally {
      synthLock.unlock()
      cancelledTokens.remove(token)
      activeOps.decrementAndGet()
    }
  }

  private fun handlePrewarm(token: Long, modelId: String, voiceId: String, cancelled: AtomicBoolean) {
    val model = LocalTtsCatalog.findById(applicationContext, modelId) ?: return
    val synth = getSynth()
    activeOps.incrementAndGet()
    synthLock.lock()
    try {
      synth.useVoice(model, voiceId).use {
        synth.prewarm(model, voiceId, null) { !cancelled.get() }
      }
    } catch (e: Throwable) {
      LogUtils.w(TAG, e, "Remote prewarm failed")
    } finally {
      synthLock.unlock()
      cancelledTokens.remove(token)
      activeOps.decrementAndGet()
    }
  }

  private fun handlePrepareClone(token: Long, modelId: String, voiceId: String): Boolean {
    val model = LocalTtsCatalog.findById(applicationContext, modelId) ?: return false
    val cancelled = AtomicBoolean(false)
    cancelledTokens[token] = cancelled
    val synth = getSynth()
    activeOps.incrementAndGet()
    synthLock.lock()
    return try {
      synth.prepareClone(model, voiceId) { !cancelled.get() }
      true
    } catch (e: Throwable) {
      LogUtils.e(TAG, e, "Remote prepareClone failed")
      false
    } finally {
      synthLock.unlock()
      cancelledTokens.remove(token)
      activeOps.decrementAndGet()
    }
  }

  companion object {
    private const val TAG = "AiTtsService"
    internal const val DESCRIPTOR = "com.google.android.accessibility.talkback.aitts.IAiTtsService"

    internal const val TRANSACT_PREPARE_TEXT = IBinder.FIRST_CALL_TRANSACTION + 1
    internal const val TRANSACT_SYNTHESIZE_CLIP = IBinder.FIRST_CALL_TRANSACTION + 2
    internal const val TRANSACT_SYNTHESIZE_WAV = IBinder.FIRST_CALL_TRANSACTION + 3
    internal const val TRANSACT_PREWARM = IBinder.FIRST_CALL_TRANSACTION + 4
    internal const val TRANSACT_PREPARE_CLONE = IBinder.FIRST_CALL_TRANSACTION + 5
    internal const val TRANSACT_CANCEL = IBinder.FIRST_CALL_TRANSACTION + 6
    internal const val TRANSACT_FORGET_VOICE = IBinder.FIRST_CALL_TRANSACTION + 7
    internal const val TRANSACT_TRIM_MEMORY = IBinder.FIRST_CALL_TRANSACTION + 8
    internal const val TRANSACT_RELEASE = IBinder.FIRST_CALL_TRANSACTION + 9
    internal const val TRANSACT_STATUS = IBinder.FIRST_CALL_TRANSACTION + 10

    internal const val FRAME_STREAM_PCM = 1
    internal const val FRAME_CLIP_DONE = 2
    internal const val FRAME_ERROR = 3
    internal const val FRAME_CANCELLED = 4

    internal fun selectWavModelId(loadedModelId: String?, requestedQuality: Int, fallbackModelId: String?): String? {
      if (!loadedModelId.isNullOrEmpty()) return loadedModelId
      return fallbackModelId
    }

    internal fun resolveWavModel(context: Context, quality: Int, loadedModelId: String?): LocalTtsModel? {
      val resolvedQuality = if (quality < 0) InternalAiTts.getActiveQuality(context) else InternalAiTts.clampQuality(quality)
      val requested = if (quality < 0) {
        AiVoiceModels.resolveModel(context, resolvedQuality)
      } else {
        AiVoiceModels.exactModel(context, resolvedQuality)
      }
      val chosenId = selectWavModelId(loadedModelId, resolvedQuality, requested?.id) ?: return null
      if (chosenId == requested?.id) return requested
      return LocalTtsCatalog.findById(context, chosenId) ?: requested
    }

    internal fun writeFramePcm(out: DataOutputStream, type: Int, pcm: ShortArray, offset: Int, count: Int) {
      out.writeByte(type)
      out.writeInt(count)
      writeShortArrayLe(out, pcm, offset, count)
    }

    internal fun writeShortArrayLe(out: DataOutputStream, pcm: ShortArray, offset: Int, count: Int) {
      val buf = ByteArray(minOf(count * 2, 16384))
      var idx = 0
      while (idx < count) {
        val take = minOf(count - idx, buf.size / 2)
        for (i in 0 until take) {
          val v = pcm[offset + idx + i].toInt()
          buf[i * 2] = (v and 0xFF).toByte()
          buf[i * 2 + 1] = ((v ushr 8) and 0xFF).toByte()
        }
        out.write(buf, 0, take * 2)
        idx += take
      }
    }

    internal fun backendFromOrdinal(ordinal: Int): LocalTtsRuntimeBackend {
      val values = LocalTtsRuntimeBackend.values()
      return if (ordinal in values.indices) values[ordinal] else LocalTtsRuntimeBackend.CPU
    }
  }
}

internal fun writeAiWav16Mono(outFile: File, parts: List<ShortArray>, totalSamples: Int, sampleRate: Int) {
  outFile.parentFile?.mkdirs()
  val dataBytes = totalSamples * 2
  val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
  header.put("RIFF".toByteArray(Charsets.US_ASCII))
  header.putInt(36 + dataBytes)
  header.put("WAVE".toByteArray(Charsets.US_ASCII))
  header.put("fmt ".toByteArray(Charsets.US_ASCII))
  header.putInt(16)
  header.putShort(1)
  header.putShort(1)
  header.putInt(sampleRate)
  header.putInt(sampleRate * 2)
  header.putShort(2)
  header.putShort(16)
  header.put("data".toByteArray(Charsets.US_ASCII))
  header.putInt(dataBytes)
  BufferedOutputStream(FileOutputStream(outFile)).use { out ->
    out.write(header.array())
    val buf = ByteArray(8192)
    for (part in parts) {
      var idx = 0
      while (idx < part.size) {
        val count = minOf(part.size - idx, buf.size / 2)
        for (j in 0 until count) {
          val v = part[idx + j].toInt()
          buf[j * 2] = (v and 0xFF).toByte()
          buf[j * 2 + 1] = ((v ushr 8) and 0xFF).toByte()
        }
        out.write(buf, 0, count * 2)
        idx += count
      }
    }
  }
}
