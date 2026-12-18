package com.google.android.accessibility.talkback.aitts

import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Configuration
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.speech.tts.Voice
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.utils.LatencyExperiments
import com.google.android.accessibility.utils.SharedPreferencesUtils
import com.google.android.accessibility.utils.output.VoiceProfiles
import com.google.android.accessibility.utils.output.FailoverTextToSpeech
import com.google.android.accessibility.utils.output.InternalAiTts
import com.google.android.accessibility.utils.output.LowLatencyAudio
import com.google.android.libraries.accessibility.utils.log.LogUtils
import vn.nghetruyen.app.audio.localtts.LocalTtsModel
import vn.nghetruyen.app.audio.localtts.TurboLocalTtsBridge
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.roundToInt

/**
 * Exclusive built-in AI Voice engine implementing [InternalAiTts.Provider].
 *
 * Uses 48 kHz native output with all per-model runtime optimizations, adaptive Vietnamese
 * sentence chunking, natural inter-chunk pause alignment, and automatic Low-tier-first download.
 */
object AiTtsEngine : InternalAiTts.Provider {
  private const val TAG = "AiTtsEngine"
  private const val IDLE_TRACK_RELEASE_MS = 15_000L
  private const val CHUNK_MAX_CHARS = 140
  private const val STARTUP_PIECES = 2

  @Volatile private var appContext: Context? = null
  @Volatile private var synthesizer: AiTtsSynthesizer? = null
  private val cloning = AtomicBoolean(false)
  private val buffering = SpeechBufferPolicy()

  private fun sharedSynth(app: Context): AiTtsSynthesizer =
    synthesizer ?: synchronized(this) {
      synthesizer ?: AiTtsSynthesizer(app).also { synthesizer = it }
    }

  internal fun prepareClone(context: Context, model: LocalTtsModel, voiceId: String, active: () -> Boolean) {
    require(model.id == TurboLocalTtsBridge.MODEL_HIGH_ID)
    sharedSynth(context.applicationContext).prepareClone(model, voiceId, active)
  }

  internal fun <T> withCloneResources(encode: () -> T): T {
    check(cloning.compareAndSet(false, true)) { "Đang xử lý một mẫu giọng khác." }
    try {
      warmVersion.incrementAndGet()
      predictionVersion.incrementAndGet()
      synthesizer?.close()
      return encode()
    } finally {
      cloning.set(false)
    }
  }

  private val warmVersion = AtomicLong()
  private val predictionVersion = AtomicLong()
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

  private val memoryCallbacks = object : ComponentCallbacks2 {
    override fun onConfigurationChanged(newConfig: Configuration) {}
    override fun onLowMemory() {
      synthesizer?.trimCache()
      if (!speaking.get()) synthesizer?.close()
    }
    override fun onTrimMemory(level: Int) {
      if (level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL ||
        level >= ComponentCallbacks2.TRIM_MEMORY_COMPLETE) {
        synthesizer?.trimCache()
        if (!speaking.get()) synthesizer?.close()
      } else if (level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW || level >= ComponentCallbacks2.TRIM_MEMORY_MODERATE) {
        synthesizer?.trimCache()
      }
    }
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
    val trace: AiVoiceTrace?,
    val playbackEnded: AtomicBoolean = AtomicBoolean(false),
    val synthesisFailed: AtomicBoolean = AtomicBoolean(false),
  )

  private val END_MARKER = ShortArray(0)

  @JvmStatic
  fun register(context: Context) {
    val app = context.applicationContext
    appContext = app
    sharedSynth(app)
    AiVoiceModels.addTtsListener(prewarmListener)
    app.registerComponentCallbacks(memoryCallbacks)
    InternalAiTts.register(this)
    prewarmAsync(app)
  }

  internal fun runtimeStatus(): String =
    synthesizer?.let { "${it.status()} readerCacheBytes=${it.cache.bytes}" } ?: "unloaded"

  override fun clearReaderCache() {
    predictionVersion.incrementAndGet()
    synthesizer?.trimCache()
  }

  override fun prepareReaderSpeech(context: Context, text: String, generation: Long) {
    val app = context.applicationContext
    val synth = synthesizer ?: return
    val version = predictionVersion.get()
    fun current() = !cloning.get() && version == predictionVersion.get() && LatencyExperiments.isCurrentPreparation(generation)
    if (!current() || text.isBlank()) return
    synthWorker.execute {
      if (!current()) return@execute
      val trace = AiVoiceTrace.start("prediction")
      try {
        val profile = VoiceProfiles.activeId(SharedPreferencesUtils.getSharedPreferences(app))
        val quality = InternalAiTts.getActiveQuality(app)
        val model = AiVoiceModels.resolveModel(app, quality) ?: return@execute
        trace?.selected(quality, model)
        if (!synth.loaded(model) || !current()) {
          trace?.mark("prediction_skipped")
          return@execute
        }
        val voice = AiVoiceRegistry.resolveVoiceId(app, InternalAiTts.getActiveVoice(app))
        if (!current()) return@execute
        val session = synth.cache.activateIfCurrent(
          ReaderAudioCache.Voice(profile, voice, model.id, model.revision), ::current,
        ) ?: return@execute
        val normalized = synth.prepareText(text, model, trace)
        val pieces = TurboLocalTtsBridge.splitSpeech(normalized, CHUNK_MAX_CHARS).take(STARTUP_PIECES)
        for (piece in pieces) {
          val result = synth.synthesizeClip(piece.text, voice, model, trace, session) {
            current() && synth.cache.active(session)
          }
          if (result == null) {
            trace?.mark("prediction_dropped")
            return@execute
          }
        }
        trace?.mark("prediction_ready", "generation=$generation pieces=${pieces.size} bytes=${synth.cache.bytes}")
      } catch (failure: Exception) {
        trace?.mark("prediction_failed", "type=${failure.javaClass.simpleName}")
      } catch (_: OutOfMemoryError) {
        synth.trimCache()
        trace?.mark("prediction_memory_pressure")
      }
    }
  }

  private fun prewarmAsync(app: Context) {
    val version = warmVersion.incrementAndGet()
    val trace = AiVoiceTrace.start("prewarm")
    trace?.mark("queued", "version=$version")
    synthWorker.execute {
      if (cloning.get() || version != warmVersion.get()) {
        trace?.mark("superseded")
        return@execute
      }
      runCatching {
        val quality = InternalAiTts.getActiveQuality(app)
        val model = AiVoiceModels.resolveModel(app, quality)
        trace?.selected(quality, model)
        if (model != null) {
          val voice = AiVoiceRegistry.resolveVoiceId(app, InternalAiTts.getActiveVoice(app))
          val synth = sharedSynth(app)
          synth.prewarm(model, voice, trace) { !cloning.get() && version == warmVersion.get() }
        }
      }.onFailure {
        trace?.mark("prewarm_failed", "type=${it.javaClass.simpleName}")
        LogUtils.e(TAG, it, "AI voice prewarm failed")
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

  override fun ensureTtsModelDownloading(context: Context, quality: Int) {
    val app = context.applicationContext
    appContext = app
    AiVoiceModels.ensureQualityDownloading(app, quality)
    if (InternalAiTts.getActiveQuality(app) == quality && AiVoiceModels.isTtsReady(app)) {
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
            AiVoiceModels.isTtsReady(app),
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
            AiVoiceModels.isTtsReady(app),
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
    predictionVersion.incrementAndGet()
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
      putExtra(AiVoiceCloneActivity.EXTRA_QUALITY, InternalAiTts.getGlobalQuality(context))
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
    val origin = callback.navigationUptimeMs()
    val trace = AiVoiceTrace.start("speech", origin)
    trace?.mark("request", "scope=${callback.qualitySource()} global=${AiVoiceTrace.tierName(InternalAiTts.getGlobalQuality(context))} flush=$flush chars=${text.length} navigationOrigin=$origin")
    val app = context.applicationContext
    appContext = app
    if (flush) {
      stop()
    }
    val myGen = generation.get()

    val resolvedQuality =
      if (quality < 0) InternalAiTts.getActiveQuality(app) else InternalAiTts.clampQuality(quality)

    val resolvedVoiceId = AiVoiceRegistry.resolveVoiceId(app, voiceId)
    val model = if (TurboLocalTtsBridge.isCustomVoiceId(resolvedVoiceId)) {
      AiVoiceModels.exactModel(app, resolvedQuality)
    } else {
      AiVoiceModels.resolveModel(app, resolvedQuality)
    }
    trace?.selected(resolvedQuality, model)
    if (model?.id != AiVoiceModels.modelIdForQuality(resolvedQuality)) {
      AiVoiceModels.ensureQualityDownloading(app, resolvedQuality)
    }
    if (model == null) {
      trace?.mark("download_pending")
      callback.onStart(utteranceId)
      callback.onDone(utteranceId, true)
      return
    }
    enqueueSynthesis(
      app = app,
      myGen = myGen,
      text = text,
      voiceId = resolvedVoiceId,
      rate = rate,
      pitch = pitch,
      volume = volume,
      stream = stream,
      model = model,
      trace = trace,
      navigation = origin > 0,
      utteranceId = utteranceId,
      callback = callback,
    )
  }

  /**
   * Speaks [text] using an unsaved or saved cloned [voiceId] (for previewing in Voice Cloning).
   */
  @JvmStatic
  fun speakWithVoiceId(
    context: Context,
    text: String,
    voiceId: String,
    quality: Int,
    rate: Float = 1.0f,
    pitch: Float = 1.0f,
    volume: Float = 1.0f,
    stream: Int = AudioManager.STREAM_MUSIC,
    onDone: ((Boolean) -> Unit)? = null,
  ) {
    val app = context.applicationContext
    appContext = app
    stop()
    val myGen = generation.get()
    val selectedQuality = InternalAiTts.clampQuality(quality)
    val trace = AiVoiceTrace.start("preview")
    val model = AiVoiceModels.exactModel(app, selectedQuality)
    trace?.selected(selectedQuality, model)
    if (model == null) {
      AiVoiceModels.ensureQualityDownloading(app, selectedQuality)
      onDone?.invoke(false)
      return
    }
    val cb = object : InternalAiTts.UtteranceCallback {
      override fun onStart(utteranceId: String?) {}
      override fun onDone(utteranceId: String?, success: Boolean) {
        onDone?.invoke(success)
      }
    }
    enqueueSynthesis(
      app = app,
      myGen = myGen,
      text = text,
      voiceId = voiceId,
      rate = rate,
      pitch = pitch,
      volume = volume,
      stream = stream,
      model = model,
      trace = trace,
      navigation = false,
      utteranceId = "preview",
      callback = cb,
    )
  }

  private fun enqueueSynthesis(
    app: Context,
    myGen: Long,
    text: String,
    voiceId: String,
    rate: Float,
    pitch: Float,
    volume: Float,
    stream: Int,
    model: LocalTtsModel,
    trace: AiVoiceTrace?,
    navigation: Boolean,
    utteranceId: String?,
    callback: InternalAiTts.UtteranceCallback,
  ) {
    warmVersion.incrementAndGet()
    predictionVersion.incrementAndGet()
    val synth = sharedSynth(app)
    val profileId = callback.readerProfileId()
    val session = profileId?.let {
      synth.cache.activate(ReaderAudioCache.Voice(it, voiceId, model.id, model.revision))
    }
    val usage = streamToUsage(stream)
    val clampedVolume = volume.coerceIn(0f, 2f)
    val clampedRate = rate.coerceIn(0.5f, 3.0f)
    val clampedPitch = pitch.coerceIn(0.5f, 2.0f)
    val modelKey = model.id + "/" + model.revision
    val capacity = if (navigation) 8 else buffering.capacity(modelKey, clampedRate)
    val chunkQueue = LinkedBlockingQueue<ShortArray>(capacity)
    val packet = UtterancePacket(myGen, utteranceId, usage, clampedVolume, callback, chunkQueue, trace)

    val queuedAt = SystemClock.uptimeMillis()
    trace?.mark("queued", "generation=$myGen usage=$usage rate=$clampedRate pitch=$clampedPitch volume=$clampedVolume customVoice=${TurboLocalTtsBridge.isCustomVoiceId(voiceId)}")
    synthWorker.execute {
      try {
        if (generation.get() != myGen) {
          trace?.mark("cancel_before_prepare")
          return@execute
        }
        trace?.mark("prepare", "queueMs=${SystemClock.uptimeMillis() - queuedAt}")
        val prepared = synth.prepareText(text, model, trace)
        val pieces = TurboLocalTtsBridge.splitSpeech(prepared, CHUNK_MAX_CHARS)
        val tempo = VoiceTempo(clampedRate, clampedPitch)
        val buffered = ArrayList<ShortArray>(3)
        var startAfter = STARTUP_PIECES
        trace?.mark("split", "chunks=${pieces.size} navigation=$navigation cacheEnabled=${session != null}")
        var previousTail = 0
        for (i in pieces.indices) {
          if (generation.get() != myGen) break
          trace?.mark("chunk", "index=$i chars=${pieces[i].text.length}")
          val started = SystemClock.elapsedRealtime()
          val clip = synth.synthesizeClip(
            chunk = pieces[i].text,
            voiceId = voiceId,
            model = model,
            trace = trace,
            session = session,
            isActive = { generation.get() == myGen && !packet.playbackEnded.get() },
          ) ?: run {
            if (generation.get() == myGen) packet.synthesisFailed.set(true)
            return@execute
          }
          if (generation.get() != myGen) break
          if (!navigation) {
            buffering.observe(modelKey, SystemClock.elapsedRealtime() - started, clip.pcm.size)
            if (i == 0) {
              startAfter = buffering.startup(modelKey, clampedRate)
              trace?.mark("buffer", "startup=$startAfter capacity=$capacity")
            }
          }
          val padding = if (i == 0) 0 else
            (AiTtsSynthesizer.SAMPLE_RATE * pieces[i - 1].pauseMillis / 1000 - previousTail - clip.leading).coerceAtLeast(0)
          previousTail = clip.trailing
          val source = if (padding == 0) clip.pcm else ShortArray(padding + clip.pcm.size).also {
            clip.pcm.copyInto(it, padding)
          }
          val pcm = tempo.process(source, i == pieces.lastIndex)
          trace?.mark("tempo", "index=$i speed=$clampedRate pitch=$clampedPitch input=${source.size} output=${pcm.size}")
          if (pcm.isNotEmpty()) buffered.add(pcm)
          if (i + 1 < minOf(startAfter, pieces.size)) continue
          for (part in buffered) {
            trace?.mark("pcm_ready", "samples=${part.size} sampleRate=${AiTtsSynthesizer.SAMPLE_RATE} depth=${chunkQueue.size}")
            while (generation.get() == myGen && !packet.playbackEnded.get()) {
              if (chunkQueue.offer(part, 25L, TimeUnit.MILLISECONDS)) break
            }
          }
          buffered.clear()
        }
      } catch (e: Throwable) {
        packet.synthesisFailed.set(true)
        trace?.mark("synthesis_error", "type=${e.javaClass.simpleName}")
        if (e !is Exception && e !is OutOfMemoryError && e !is LinkageError) throw e
        LogUtils.e(TAG, e, "AI TTS synthesis error")
      } finally {
        while (generation.get() == myGen && !packet.playbackEnded.get()) {
          if (chunkQueue.offer(END_MARKER, 25L, TimeUnit.MILLISECONDS)) break
        }
      }
    }

    playWorker.execute {
      playPacket(packet)
    }
  }

  private fun playPacket(packet: UtterancePacket) {
    val myGen = packet.gen
    val trace = packet.trace
    if (generation.get() != myGen) {
      trace?.mark("cancel_before_playback")
      packet.playbackEnded.set(true)
      packet.callback.onDone(packet.utteranceId, true)
      return
    }
    mainHandler.removeCallbacks(releaseIdleTrackTask)
    speaking.set(true)
    var success = true
    var openedStream: LowLatencyAudio.SpeechStream? = null

    try {
      trace?.mark("waiting_for_pcm")
      var firstChunk: ShortArray? = null
      while (generation.get() == myGen) {
        val next = packet.queue.poll(25L, TimeUnit.MILLISECONDS) ?: continue
        if (next === END_MARKER) {
          firstChunk = END_MARKER
          break
        }
        firstChunk = next
        break
      }
      val initialPcm = firstChunk
      if (initialPcm == null || initialPcm === END_MARKER || generation.get() != myGen) {
        if (generation.get() == myGen) {
          trace?.mark("no_pcm")
          success = false
        }
        return
      }

      trace?.mark("first_pcm_dequeued", "samples=${initialPcm.size}")
      packet.callback.onStart(packet.utteranceId)
      if (generation.get() != myGen) return
      val app = appContext
      var llStream: LowLatencyAudio.SpeechStream? = null
      val llDone = CountDownLatch(1)
      val llSuccess = AtomicBoolean(false)
      if (app != null && isLowLatencyEnabled(app)) {
        val attrs = AudioAttributes.Builder()
          .setUsage(packet.usage)
          .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
          .build()
        val player = runCatching { LowLatencyAudio.get(app, attrs) }.getOrNull()
        if (player != null) {
          val streamId = packet.utteranceId ?: "ai-tts-$myGen"
          val listener = object : LowLatencyAudio.StreamListener {
            override fun onAudioSubmitted(id: String, uptimeMs: Long) {
              trace?.mark("audio_submitted", "route=mixer", uptimeMs)
            }
            override fun onStarted(id: String) { trace?.mark("mixer_started") }
            override fun onRange(id: String, start: Int, end: Int) {}
            private fun finish(reason: String, completed: Boolean = false) {
              trace?.mark("mixer_end", "reason=$reason completed=$completed")
              llSuccess.set(completed)
              llDone.countDown()
            }
            override fun onFinished(id: String, completed: Boolean) = finish("finished", completed)
            override fun onNoAudio(id: String) = finish("no_audio")
            override fun onStalled(id: String) = finish("stalled")
            override fun onPlayerFailed(id: String) = finish("player_failed")
            override fun onSilent(id: String) = finish("silent")
            override fun onHoldFull(id: String) = finish("hold_full")
          }
          llStream = runCatching {
            player.openStream(streamId, packet.volume, 0f, null, null, listener)
          }.getOrNull()
        }
      }

      if (llStream != null) {
        openedStream = llStream
        activeLowLatencyStream = llStream
        trace?.mark("play", "route=mixer")
        if (generation.get() != myGen) {
          llStream.stop()
          return
        }
        llStream.begin(AiTtsSynthesizer.SAMPLE_RATE, AudioFormat.ENCODING_PCM_16BIT, 1)
        llStream.write(shortsToLittleEndianBytes(initialPcm))
        while (generation.get() == myGen && llDone.count != 0L) {
          val pcm = packet.queue.poll(25L, TimeUnit.MILLISECONDS) ?: continue
          if (pcm === END_MARKER) break
          if (generation.get() != myGen) break
          llStream.write(shortsToLittleEndianBytes(pcm))
        }
        if (generation.get() == myGen) {
          llStream.end()
          val waitDeadline = android.os.SystemClock.uptimeMillis() + 30_000L
          while (generation.get() == myGen && android.os.SystemClock.uptimeMillis() < waitDeadline) {
            if (llDone.await(40L, TimeUnit.MILLISECONDS)) break
          }
          if (generation.get() == myGen && !llSuccess.get()) {
            if (llDone.count != 0L) trace?.mark("mixer_timeout")
            llStream.stop()
            success = false
          }
        } else {
          runCatching { llStream.stop() }
        }
      } else {
        val track = obtainOrCreateTrack(packet.usage)
        if (generation.get() != myGen) return
        trace?.mark("play", "route=AudioTrack bufferFrames=${track.bufferSizeInFrames}")
        if (track.playState != AudioTrack.PLAYSTATE_PLAYING) {
          track.play()
        }
        val firstOut = if (packet.volume == 1f) initialPcm else applyVolume(initialPcm, packet.volume)
        writeAll(track, firstOut, trace) { generation.get() == myGen }
        while (generation.get() == myGen) {
          val pcm = packet.queue.poll(25L, TimeUnit.MILLISECONDS) ?: continue
          if (pcm === END_MARKER) break
          if (generation.get() != myGen) break
          val outputPcm = if (packet.volume == 1f) pcm else applyVolume(pcm, packet.volume)
          writeAll(track, outputPcm) { generation.get() == myGen }
        }
        if (trace != null) runCatching {
          trace.mark("track_writes_end", "head=${track.playbackHeadPosition}")
        }
      }
    } catch (e: Exception) {
      trace?.mark("playback_error", "type=${e.javaClass.simpleName}")
      LogUtils.e(TAG, e, "AI TTS playback error")
      success = false
      releasePooledTrack()
    } finally {
      openedStream?.let { stream ->
        if (activeLowLatencyStream === stream) activeLowLatencyStream = null
        runCatching { stream.stop() }
      }
      packet.playbackEnded.set(true)
      if (generation.get() == myGen) {
        speaking.set(false)
        scheduleIdleTrackRelease()
      }
      val completed = success && !packet.synthesisFailed.get()
      if (generation.get() != myGen) {
        trace?.mark("cancelled", "generation=$myGen current=${generation.get()}")
      } else {
        trace?.mark("output_end", "success=$completed generation=$myGen")
      }
      packet.callback.onDone(packet.utteranceId, completed)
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
      val bufSize = maxOf(minBuf * 2, 32768)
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

  private fun writeAll(track: AudioTrack, data: ShortArray, trace: AiVoiceTrace? = null, isActive: () -> Boolean) {
    var offset = 0
    while (offset < data.size && isActive()) {
      val len = minOf(if (offset == 0) 480 else 4096, data.size - offset)
      val written = track.write(data, offset, len, AudioTrack.WRITE_BLOCKING)
      if (written <= 0) {
        if (!isActive()) break
        trace?.mark("write_failed", "result=$written")
        throw IllegalStateException("AudioTrack write failed: $written")
      }
      if (offset == 0) trace?.mark("audio_submitted", "route=AudioTrack samples=$written")
      offset += written
    }
  }

  /**
   * Synthesizes [text] into a 48 kHz 16-bit mono WAV file for ecosystem apps (e.g. news/book readers).
   */
  @JvmStatic
  @JvmOverloads
  fun synthesizeToWavFile(
    context: Context,
    text: String,
    voiceId: String?,
    outFile: File,
    speed: Float = 1.0f,
    pitch: Float = 1.0f,
    quality: Int = InternalAiTts.QUALITY_DEFAULT,
  ): Boolean {
    val app = context.applicationContext
    val trace = AiVoiceTrace.start("wav")
    val resolvedQuality = if (quality < 0) InternalAiTts.getActiveQuality(app) else InternalAiTts.clampQuality(quality)
    val caller = Thread.currentThread()
    if (caller.isInterrupted) return false
    val model = if (quality < 0) AiVoiceModels.resolveModel(app, resolvedQuality)
      else AiVoiceModels.exactModel(app, resolvedQuality)
    trace?.selected(resolvedQuality, model)
    if (model?.id != AiVoiceModels.modelIdForQuality(resolvedQuality)) {
      AiVoiceModels.ensureQualityDownloading(app, resolvedQuality)
    }
    if (model == null) return false
    return runCatching {
      val synth = sharedSynth(app)
      val resolvedVoiceId = AiVoiceRegistry.resolveVoiceId(app, voiceId)
      val prepared = synth.prepareText(text, model, trace)
      val pieces = TurboLocalTtsBridge.splitSpeech(prepared, CHUNK_MAX_CHARS)
      val pcmParts = ArrayList<ShortArray>(pieces.size * 2)
      var totalSamples = 0
      var previousTail = 0
      for (i in pieces.indices) {
        val clip = synth.synthesizeClip(
          chunk = pieces[i].text,
          voiceId = resolvedVoiceId,
          model = model,
          trace = trace,
          isActive = { !caller.isInterrupted },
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
      if (totalSamples <= 0 || caller.isInterrupted) return false
      writeWav16Mono(outFile, pcmParts, totalSamples, AiTtsSynthesizer.SAMPLE_RATE)
      trace?.mark("wav_ready", "samples=$totalSamples")
      true
    }.onFailure {
      trace?.mark("wav_failed", "type=${it.javaClass.simpleName}")
      LogUtils.e(TAG, it, "Failed to synthesize WAV")
    }.getOrDefault(false)
  }

  private fun writeWav16Mono(outFile: File, parts: List<ShortArray>, totalSamples: Int, sampleRate: Int) {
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

internal class SpeechBufferPolicy {
  private val ratios = mutableMapOf<String, Float>()

  @Synchronized
  fun observe(model: String, elapsedMs: Long, samples: Int) {
    if (elapsedMs < 20 || samples < AiTtsSynthesizer.SAMPLE_RATE / 4) return
    val ratio = (elapsedMs / 1000f * AiTtsSynthesizer.SAMPLE_RATE / samples).coerceAtMost(2f)
    ratios[model] = ratios[model]?.let { it * 0.7f + ratio * 0.3f } ?: ratio
  }

  @Synchronized
  fun startup(model: String, speed: Float): Int {
    val cost = (ratios[model] ?: return 2) * speed
    return when {
      cost < 0.45f -> 1
      cost < 0.85f -> 2
      else -> 3
    }
  }

  fun capacity(model: String, speed: Float): Int = 2 + 2 * startup(model, speed)
}
