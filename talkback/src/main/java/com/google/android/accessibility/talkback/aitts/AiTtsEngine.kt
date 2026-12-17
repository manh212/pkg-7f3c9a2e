package com.google.android.accessibility.talkback.aitts

import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.speech.tts.Voice
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.utils.SharedPreferencesUtils
import com.google.android.accessibility.utils.output.FailoverTextToSpeech
import com.google.android.accessibility.utils.output.InternalAiTts
import com.google.android.accessibility.utils.output.LowLatencyAudio
import com.google.android.libraries.accessibility.utils.log.LogUtils
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.roundToInt

/**
 * Exclusive built-in AI Voice engine implementing [InternalAiTts.Provider].
 *
 * Optimized for screen-reader responsiveness:
 * - Background pre-warming of ONNX sessions and Vietnamese lexicon.
 * - Persistent low-latency [AudioTrack] reused across rapid swipes (fast pause+flush on stop).
 * - 2-thread producer-consumer pipeline so chunk N+1 synthesizes while chunk N plays.
 * - Adaptive short first chunk (56 chars) for fast time-to-first-audio.
 */
object AiTtsEngine : InternalAiTts.Provider {
  private const val TAG = "AiTtsEngine"
  private const val IDLE_TRACK_RELEASE_MS = 15_000L
  private const val FIRST_CHUNK_MAX_CHARS = 88
  private const val NEXT_CHUNK_MAX_CHARS = 120
  private const val INTER_CHUNK_GAP_SAMPLES = 2160 // 90 ms natural pause between chunks

  @Volatile private var appContext: Context? = null
  @Volatile private var synthesizer: AiTtsSynthesizer? = null
  private val speaking = AtomicBoolean(false)
  private val generation = AtomicLong(0L)
  private val downloadBridgeMap =
    ConcurrentHashMap<InternalAiTts.DownloadListener, (AiVoiceModels.DownloadState) -> Unit>()

  private val trackLock = Any()
  @Volatile private var activeLowLatencyStream: LowLatencyAudio.SpeechStream? = null
  private var pooledTrack: AudioTrack? = null
  private var pooledUsage: Int = -1
  private val mainHandler = Handler(Looper.getMainLooper())
  private val releaseIdleTrackTask = Runnable { releasePooledTrack() }

  private val synthWorker =
    Executors.newSingleThreadExecutor { r ->
      Thread({
        runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_MORE_FAVORABLE) }
        r.run()
      }, "ai-tts-synth").apply { isDaemon = true }
    }

  private val playWorker =
    Executors.newSingleThreadExecutor { r ->
      Thread({
        runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO) }
        r.run()
      }, "ai-tts-playback").apply { isDaemon = true }
    }

  private val prewarmListener: (AiVoiceModels.DownloadState) -> Unit = { state ->
    if (state is AiVoiceModels.DownloadState.Ready) {
      appContext?.let { prewarmAsync(it) }
    }
  }

  private class UtterancePacket(
    val gen: Long,
    val utteranceId: String?,
    val usage: Int,
    val volume: Float,
    val callback: InternalAiTts.UtteranceCallback,
    val queue: LinkedBlockingQueue<ShortArray>,
  )

  private val END_MARKER = ShortArray(0)

  @JvmStatic
  fun register(context: Context) {
    val app = context.applicationContext
    appContext = app
    if (synthesizer == null) {
      synthesizer = AiTtsSynthesizer(app)
    }
    AiVoiceModels.addTtsListener(prewarmListener)
    InternalAiTts.register(this)
    if (AiVoiceModels.isTtsReady(app)) {
      prewarmAsync(app)
    }
  }

  private fun prewarmAsync(app: Context) {
    synthWorker.execute {
      runCatching {
        AiTextNormalizer.ensureLexiconLoaded(app)
        if (AiVoiceModels.isTtsReady(app)) {
          val synth = synthesizer ?: AiTtsSynthesizer(app).also { synthesizer = it }
          synth.ensureLoaded()
        }
      }
    }
  }

  override fun getDisplayName(context: Context): String =
    context.getString(R.string.ai_tts_engine_name)

  override fun getVoices(context: Context): List<Voice> =
    AiVoiceRegistry.toAndroidVoices(context)

  override fun getVoiceDisplayLabel(context: Context, voiceId: String): String =
    AiVoiceRegistry.labelFor(context, voiceId)

  override fun ensureTtsModelDownloading(context: Context) {
    val app = context.applicationContext
    appContext = app
    AiVoiceModels.ensureTtsDownloading(app)
    if (AiVoiceModels.isTtsReady(app)) {
      prewarmAsync(app)
    }
  }

  override fun isTtsModelReady(context: Context): Boolean =
    AiVoiceModels.isTtsReady(context)

  override fun getDownloadStatusText(context: Context): String? =
    AiVoiceModels.statusText(context)

  override fun addDownloadListener(context: Context, listener: InternalAiTts.DownloadListener) {
    val app = context.applicationContext
    val wrapper: (AiVoiceModels.DownloadState) -> Unit = { state ->
      when (state) {
        is AiVoiceModels.DownloadState.Downloading ->
          listener.onDownloadStatusChanged(
            app.getString(R.string.ai_tts_downloading_model, state.percent),
            state.percent,
            false,
            false,
          )
        is AiVoiceModels.DownloadState.Ready ->
          listener.onDownloadStatusChanged(
            app.getString(R.string.ai_tts_download_ready),
            100,
            true,
            false,
          )
        is AiVoiceModels.DownloadState.Failed ->
          listener.onDownloadStatusChanged(
            app.getString(R.string.ai_tts_download_failed, state.message),
            -1,
            false,
            true,
          )
        is AiVoiceModels.DownloadState.Idle ->
          listener.onDownloadStatusChanged(null, -1, AiVoiceModels.isTtsReady(app), false)
      }
    }
    downloadBridgeMap[listener] = wrapper
    AiVoiceModels.addTtsListener(wrapper)
  }

  override fun removeDownloadListener(listener: InternalAiTts.DownloadListener) {
    downloadBridgeMap.remove(listener)?.let { AiVoiceModels.removeTtsListener(it) }
  }

  override fun isSpeaking(): Boolean = speaking.get()

  override fun stop() {
    generation.incrementAndGet()
    speaking.set(false)
    activeLowLatencyStream?.let { stream ->
      activeLowLatencyStream = null
      runCatching { stream.stop() }
    }
    synchronized(trackLock) {
      val track = pooledTrack
      if (track != null && track.state == AudioTrack.STATE_INITIALIZED) {
        runCatching {
          track.pause()
          track.flush()
        }
      }
    }
    scheduleIdleTrackRelease()
  }

  override fun openCloneVoice(context: Context) {
    val intent = Intent(context, AiVoiceCloneActivity::class.java).apply {
      addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    context.startActivity(intent)
  }

  override fun speak(
    context: Context,
    text: String,
    voiceId: String?,
    rate: Float,
    pitch: Float,
    volume: Float,
    stream: Int,
    flush: Boolean,
    quality: Int,
    utteranceId: String?,
    callback: InternalAiTts.UtteranceCallback,
  ) {
    val app = context.applicationContext
    appContext = app
    if (flush) {
      stop()
    }
    val myGen = generation.get()

    if (!AiVoiceModels.isTtsReady(app)) {
      AiVoiceModels.ensureTtsDownloading(app)
      callback.onStart(utteranceId)
      callback.onDone(utteranceId, true)
      return
    }

    val synth = synthesizer ?: AiTtsSynthesizer(app).also { synthesizer = it }
    val resolvedQuality = if (quality < 0) InternalAiTts.getGlobalQuality(app) else InternalAiTts.clampQuality(quality)
    val resolvedVoiceId = if (voiceId.isNullOrEmpty()) AiVoiceRegistry.selectedVoiceId(app) else voiceId
    val embedding = AiVoiceRegistry.resolveEmbedding(app, resolvedVoiceId)
    val usage = streamToUsage(stream)
    val clampedVolume = volume.coerceIn(0f, 2f)
    val chunkQueue = LinkedBlockingQueue<ShortArray>(8)
    val packet = UtterancePacket(myGen, utteranceId, usage, clampedVolume, callback, chunkQueue)

    // Producer: normalize + split (short first chunk for low TTFA) + synthesize ahead
    synthWorker.execute {
      try {
        if (generation.get() != myGen) return@execute
        AiTextNormalizer.ensureLexiconLoaded(app)
        val normalized = AiTextNormalizer.normalize(text)
        val chunks = AiTextNormalizer.boundedChunks(
          norm = normalized,
          maxChars = NEXT_CHUNK_MAX_CHARS,
          firstChunkMaxChars = FIRST_CHUNK_MAX_CHARS,
        )
        for (i in chunks.indices) {
          if (generation.get() != myGen) break
          val pcm = synth.synthesizeChunk(
            chunk = chunks[i],
            voiceId = resolvedVoiceId,
            embedding = embedding,
            speed = rate,
            pitch = pitch,
            seed = i,
            quality = resolvedQuality,
            isActive = { generation.get() == myGen },
          ) ?: break
          if (generation.get() != myGen) break
          if (pcm.isEmpty()) continue
          while (generation.get() == myGen) {
            if (chunkQueue.offer(pcm, 25L, java.util.concurrent.TimeUnit.MILLISECONDS)) break
          }
        }
      } catch (e: Exception) {
        LogUtils.e(TAG, e, "AI TTS synthesis error")
      } finally {
        // Always unblock consumer
        while (!chunkQueue.offer(END_MARKER)) {
          chunkQueue.poll()
        }
      }
    }

    // Consumer: stream PCM chunks immediately into persistent low-latency AudioTrack
    playWorker.execute {
      playPacket(packet)
    }
  }

  private fun playPacket(packet: UtterancePacket) {
    val myGen = packet.gen
    if (generation.get() != myGen) {
      packet.callback.onDone(packet.utteranceId, true)
      return
    }
    mainHandler.removeCallbacks(releaseIdleTrackTask)
    speaking.set(true)
    packet.callback.onStart(packet.utteranceId)
    var success = true
    var playedAny = false
    val gap = ShortArray(INTER_CHUNK_GAP_SAMPLES)

    try {
      // Wait for the first synthesized PCM chunk BEFORE opening LowLatencyAudio so the output
      // stream never sits idle draining silence or triggering STALL_MS while chunk 0 synthesizes.
      var firstChunk: ShortArray? = null
      while (generation.get() == myGen) {
        val next = packet.queue.poll(25L, java.util.concurrent.TimeUnit.MILLISECONDS) ?: continue
        if (next === END_MARKER) {
          firstChunk = END_MARKER
          break
        }
        firstChunk = next
        break
      }
      val initialPcm = firstChunk
      if (initialPcm == null || initialPcm === END_MARKER || generation.get() != myGen) {
        return
      }

      val app = appContext
      var llStream: LowLatencyAudio.SpeechStream? = null
      val llDone = CountDownLatch(1)
      if (app != null && isLowLatencyEnabled(app)) {
        val attrs = AudioAttributes.Builder()
          .setUsage(packet.usage)
          .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
          .build()
        val player = runCatching { LowLatencyAudio.get(app, attrs) }.getOrNull()
        if (player != null) {
          val streamId = packet.utteranceId ?: "ai-tts-$myGen"
          val listener = object : LowLatencyAudio.StreamListener {
            override fun onAudioSubmitted(id: String, uptimeMs: Long) {}
            override fun onStarted(id: String) {}
            override fun onRange(id: String, start: Int, end: Int) {}
            override fun onFinished(id: String, completed: Boolean) { llDone.countDown() }
            override fun onNoAudio(id: String) { llDone.countDown() }
            override fun onStalled(id: String) { llDone.countDown() }
            override fun onPlayerFailed(id: String) { llDone.countDown() }
            override fun onSilent(id: String) { llDone.countDown() }
            override fun onHoldFull(id: String) { llDone.countDown() }
          }
          llStream = runCatching {
            player.openStream(streamId, packet.volume, 0f, null, null, listener)
          }.getOrNull()
        }
      }

      if (llStream != null) {
        activeLowLatencyStream = llStream
        llStream.begin(AiTtsSynthesizer.SAMPLE_RATE, AudioFormat.ENCODING_PCM_16BIT, 1)
        val gapBytes = shortsToLittleEndianBytes(gap)
        llStream.write(shortsToLittleEndianBytes(initialPcm))
        playedAny = true
        while (generation.get() == myGen) {
          val pcm = packet.queue.poll(25L, java.util.concurrent.TimeUnit.MILLISECONDS) ?: continue
          if (pcm === END_MARKER) break
          if (generation.get() != myGen) break
          llStream.write(gapBytes)
          llStream.write(shortsToLittleEndianBytes(pcm))
        }
        if (generation.get() == myGen) {
          llStream.end()
          val waitDeadline = android.os.SystemClock.uptimeMillis() + 30_000L
          while (generation.get() == myGen && android.os.SystemClock.uptimeMillis() < waitDeadline) {
            if (llDone.await(40L, java.util.concurrent.TimeUnit.MILLISECONDS)) break
          }
        } else {
          runCatching { llStream.stop() }
        }
        if (activeLowLatencyStream === llStream) {
          activeLowLatencyStream = null
        }
      } else {
        val track = obtainOrCreateTrack(packet.usage)
        if (track.playState != AudioTrack.PLAYSTATE_PLAYING) {
          track.play()
        }
        val firstOut = if (packet.volume == 1f) initialPcm else applyVolume(initialPcm, packet.volume)
        writeAll(track, firstOut) { generation.get() == myGen }
        playedAny = true
        while (generation.get() == myGen) {
          val pcm = packet.queue.poll(25L, java.util.concurrent.TimeUnit.MILLISECONDS) ?: continue
          if (pcm === END_MARKER) break
          if (generation.get() != myGen) break
          val outputPcm = if (packet.volume == 1f) pcm else applyVolume(pcm, packet.volume)
          writeAll(track, gap) { generation.get() == myGen }
          writeAll(track, outputPcm) { generation.get() == myGen }
        }
      }
    } catch (e: Exception) {
      LogUtils.e(TAG, e, "AI TTS playback error")
      success = false
      releasePooledTrack()
    } finally {
      if (generation.get() == myGen) {
        speaking.set(false)
        scheduleIdleTrackRelease()
      }
      packet.callback.onDone(packet.utteranceId, success)
    }
  }

  private fun obtainOrCreateTrack(usage: Int): AudioTrack {
    synchronized(trackLock) {
      val existing = pooledTrack
      if (existing != null && pooledUsage == usage && existing.state == AudioTrack.STATE_INITIALIZED) {
        return existing
      }
      releasePooledTrackLocked()
      val minBuf = AudioTrack.getMinBufferSize(
        AiTtsSynthesizer.SAMPLE_RATE,
        AudioFormat.CHANNEL_OUT_MONO,
        AudioFormat.ENCODING_PCM_16BIT,
      )
      val bufSize = maxOf(minBuf * 2, 16384)
      fun buildTrack(lowLatency: Boolean): AudioTrack {
        val builder = AudioTrack.Builder()
          .setAudioAttributes(
            AudioAttributes.Builder()
              .setUsage(usage)
              .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
              .build(),
          )
          .setAudioFormat(
            AudioFormat.Builder()
              .setSampleRate(AiTtsSynthesizer.SAMPLE_RATE)
              .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
              .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
              .build(),
          )
          .setTransferMode(AudioTrack.MODE_STREAM)
          .setBufferSizeInBytes(bufSize)
        if (lowLatency && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
          builder.setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
        }
        return builder.build()
      }
      val fastTrack = runCatching { buildTrack(lowLatency = true) }.getOrNull()
      val track = if (fastTrack != null && fastTrack.state == AudioTrack.STATE_INITIALIZED) {
        fastTrack
      } else {
        runCatching { fastTrack?.release() }
        buildTrack(lowLatency = false)
      }
      if (track.state != AudioTrack.STATE_INITIALIZED) {
        runCatching { track.release() }
        throw IllegalStateException("AudioTrack failed to initialize")
      }
      pooledTrack = track
      pooledUsage = usage
      return track
    }
  }

  private fun scheduleIdleTrackRelease() {
    mainHandler.removeCallbacks(releaseIdleTrackTask)
    mainHandler.postDelayed(releaseIdleTrackTask, IDLE_TRACK_RELEASE_MS)
  }

  private fun releasePooledTrack() {
    synchronized(trackLock) {
      if (!speaking.get()) {
        releasePooledTrackLocked()
      }
    }
  }

  private fun releasePooledTrackLocked() {
    val track = pooledTrack
    pooledTrack = null
    pooledUsage = -1
    if (track != null) {
      runCatching {
        track.pause()
        track.flush()
        track.release()
      }
    }
  }

  private fun isLowLatencyEnabled(context: Context): Boolean {
    return runCatching {
      val prefs = SharedPreferencesUtils.getSharedPreferences(context)
      prefs.getBoolean(
        FailoverTextToSpeech.PREF_LOW_LATENCY_AUDIO_KEY,
        FailoverTextToSpeech.lowLatencyAudioDefault(context),
      )
    }.getOrDefault(true)
  }

  private fun shortsToLittleEndianBytes(src: ShortArray): ByteArray {
    val out = ByteArray(src.size * 2)
    for (i in src.indices) {
      val v = src[i].toInt()
      out[i * 2] = (v and 0xFF).toByte()
      out[i * 2 + 1] = ((v ushr 8) and 0xFF).toByte()
    }
    return out
  }

  private fun applyVolume(src: ShortArray, gain: Float): ShortArray {
    val out = ShortArray(src.size)
    for (i in src.indices) {
      out[i] = (src[i] * gain).roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
    }
    return out
  }

  private fun writeAll(track: AudioTrack, data: ShortArray, isActive: () -> Boolean) {
    var offset = 0
    while (offset < data.size && isActive()) {
      val len = minOf(2048, data.size - offset)
      val written = track.write(data, offset, len, AudioTrack.WRITE_BLOCKING)
      if (written <= 0) break
      offset += written
    }
  }


  /**
   * Speaks [text] using an unsaved [embedding] (for previewing a freshly cloned voice before saving).
   */
  @JvmStatic
  fun speakWithEmbedding(
    context: Context,
    text: String,
    embedding: FloatArray,
    rate: Float = 1.0f,
    pitch: Float = 1.0f,
    volume: Float = 1.0f,
    stream: Int = AudioManager.STREAM_MUSIC,
    onDone: (() -> Unit)? = null,
  ) {
    val app = context.applicationContext
    appContext = app
    stop()
    val myGen = generation.get()
    if (!AiVoiceModels.isTtsReady(app)) {
      AiVoiceModels.ensureTtsDownloading(app)
      onDone?.invoke()
      return
    }
    val synth = synthesizer ?: AiTtsSynthesizer(app).also { synthesizer = it }
    val usage = streamToUsage(stream)
    val clampedVolume = volume.coerceIn(0f, 2f)
    val chunkQueue = LinkedBlockingQueue<ShortArray>(8)
    val cb = object : InternalAiTts.UtteranceCallback {
      override fun onStart(utteranceId: String?) {}
      override fun onDone(utteranceId: String?, success: Boolean) {
        onDone?.invoke()
      }
    }
    val packet = UtterancePacket(myGen, "preview", usage, clampedVolume, cb, chunkQueue)
    synthWorker.execute {
      try {
        if (generation.get() != myGen) return@execute
        AiTextNormalizer.ensureLexiconLoaded(app)
        val normalized = AiTextNormalizer.normalize(text)
        val chunks = AiTextNormalizer.boundedChunks(
          norm = normalized,
          maxChars = NEXT_CHUNK_MAX_CHARS,
          firstChunkMaxChars = FIRST_CHUNK_MAX_CHARS,
        )
        for (i in chunks.indices) {
          if (generation.get() != myGen) break
          val previewKey = "preview-" + embedding.contentHashCode()
          val pcm = synth.synthesizeChunk(
            chunk = chunks[i],
            voiceId = previewKey,
            embedding = embedding,
            speed = rate,
            pitch = pitch,
            seed = i,
            quality = InternalAiTts.getGlobalQuality(app),
            isActive = { generation.get() == myGen },
          ) ?: break
          if (generation.get() != myGen) break
          if (pcm.isEmpty()) continue
          while (generation.get() == myGen) {
            if (chunkQueue.offer(pcm, 25L, java.util.concurrent.TimeUnit.MILLISECONDS)) break
          }
        }
      } catch (e: Exception) {
        LogUtils.e(TAG, e, "AI TTS preview error")
      } finally {
        while (!chunkQueue.offer(END_MARKER)) {
          chunkQueue.poll()
        }
      }
    }
    playWorker.execute {
      playPacket(packet)
    }
  }

  /**
   * Synthesizes [text] into a 24 kHz 16-bit mono WAV file for ecosystem apps (e.g. news/book readers).
   */
  @JvmStatic
  @JvmOverloads
  fun synthesizeToWavFile(
    context: Context,
    text: String,
    voiceId: String?,
    outFile: java.io.File,
    speed: Float = 1.0f,
    pitch: Float = 1.0f,
    quality: Int = InternalAiTts.QUALITY_DEFAULT,
  ): Boolean {
    val app = context.applicationContext
    if (!AiVoiceModels.isTtsReady(app)) {
      AiVoiceModels.ensureTtsDownloading(app)
      return false
    }
    return runCatching {
      AiTextNormalizer.ensureLexiconLoaded(app)
      val synth = synthesizer ?: AiTtsSynthesizer(app).also { synthesizer = it }
      val resolvedVoiceId = if (voiceId.isNullOrEmpty()) AiVoiceRegistry.selectedVoiceId(app) else voiceId
      val embedding = AiVoiceRegistry.resolveEmbedding(app, resolvedVoiceId)
      val normalized = AiTextNormalizer.normalize(text)
      val chunks = AiTextNormalizer.boundedChunks(normalized, maxChars = NEXT_CHUNK_MAX_CHARS, firstChunkMaxChars = NEXT_CHUNK_MAX_CHARS)
      val pcmParts = ArrayList<ShortArray>(chunks.size)
      var totalSamples = 0
      val gap = ShortArray(INTER_CHUNK_GAP_SAMPLES)
      for (i in chunks.indices) {
        val resolvedQuality = if (quality < 0) InternalAiTts.getGlobalQuality(app) else InternalAiTts.clampQuality(quality)
        val pcm = synth.synthesizeChunk(
          chunk = chunks[i],
          voiceId = resolvedVoiceId,
          embedding = embedding,
          speed = speed,
          pitch = pitch,
          seed = i,
          quality = resolvedQuality,
          isActive = { true },
        ) ?: return false
        if (pcm.isNotEmpty()) {
          if (pcmParts.isNotEmpty()) {
            pcmParts.add(gap)
            totalSamples += gap.size
          }
          pcmParts.add(pcm)
          totalSamples += pcm.size
        }
      }
      if (totalSamples <= 0) return false
      writeWav16Mono(outFile, pcmParts, totalSamples, AiTtsSynthesizer.SAMPLE_RATE)
      true
    }.onFailure {
      LogUtils.e(TAG, it, "Failed to synthesize WAV")
    }.getOrDefault(false)
  }

  private fun writeWav16Mono(outFile: java.io.File, parts: List<ShortArray>, totalSamples: Int, sampleRate: Int) {
    outFile.parentFile?.mkdirs()
    val dataBytes = totalSamples * 2
    val header = java.nio.ByteBuffer.allocate(44).order(java.nio.ByteOrder.LITTLE_ENDIAN)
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
    java.io.BufferedOutputStream(java.io.FileOutputStream(outFile)).use { out ->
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

  private fun streamToUsage(stream: Int): Int =
    when (stream) {
      AudioManager.STREAM_ACCESSIBILITY -> AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY
      AudioManager.STREAM_ALARM -> AudioAttributes.USAGE_ALARM
      AudioManager.STREAM_NOTIFICATION -> AudioAttributes.USAGE_NOTIFICATION
      AudioManager.STREAM_RING -> AudioAttributes.USAGE_NOTIFICATION_RINGTONE
      AudioManager.STREAM_VOICE_CALL -> AudioAttributes.USAGE_VOICE_COMMUNICATION
      else -> AudioAttributes.USAGE_MEDIA
    }
}
