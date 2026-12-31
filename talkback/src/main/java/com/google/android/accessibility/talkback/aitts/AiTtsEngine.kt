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
import androidx.core.os.UserManagerCompat
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.utils.LatencyExperiments
import com.google.android.accessibility.utils.SharedPreferencesUtils
import com.google.android.accessibility.utils.output.VoiceProfiles
import com.google.android.accessibility.utils.output.SpeechArchive
import vn.nghetruyen.app.audio.localtts.LocalTtsRuntimeBackend
import com.google.android.accessibility.utils.output.FailoverTextToSpeech
import com.google.android.accessibility.utils.output.InternalAiTts
import com.google.android.accessibility.utils.output.LowLatencyAudio
import com.google.android.libraries.accessibility.utils.log.LogUtils
import vn.nghetruyen.app.audio.localtts.FrameWindow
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
import java.util.concurrent.FutureTask
import java.util.concurrent.LinkedBlockingDeque
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.ReentrantLock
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

  @Volatile private var appContext: Context? = null
  @Volatile private var synthesizer: AiTtsSynthesizer? = null
  @Volatile private var wavSynthesizer: AiTtsSynthesizer? = null
  @Volatile private var prediction: ReaderPrediction? = null
  @Volatile private var playingPacket: UtterancePacket? = null
  private val navigationQueue = NavigationQueue()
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
      stopPreview()
      warmVersion.incrementAndGet()
      predictionVersion.incrementAndGet()
      prediction?.cancel()
      wavSynthesizer?.close()
      synthesizer?.close()
      return encode()
    } finally {
      cloning.set(false)
    }
  }

  private val warmVersion = AtomicLong()
  private val predictionVersion = AtomicLong()
  private val speaking = AtomicBoolean(false)
  private val synthesizing = AtomicBoolean(false)
  private val pendingSpeech = AtomicInteger(0)
  private val generation = AtomicLong(0L)
  private val previewGeneration = AtomicLong(0L)
  private val downloadBridgeMap =
    ConcurrentHashMap<InternalAiTts.DownloadListener, (AiVoiceModels.DownloadState) -> Unit>()

  private val trackLock = Any()
  private val previewTrackLock = Any()
  @Volatile private var activeLowLatencyStream: LowLatencyAudio.SpeechStream? = null
  @Volatile private var previewTrack: AudioTrack? = null
  private var pooledTrack: AudioTrack? = null
  private var pooledUsage: Int = -1
  private val mainHandler = Handler(Looper.getMainLooper())
  private val wavLock = ReentrantLock()
  private val releaseIdleTrackTask = Runnable { releasePooledTrack() }

  private val synthTasks = LinkedBlockingDeque<Runnable>()
  private val synthWorker = ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS, synthTasks,
    java.util.concurrent.ThreadFactory { work ->
      Thread({
        runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO) }
        work.run()
      }, "ai-tts-synth").apply { isDaemon = true }
    })

  private fun dispatchSynthesis(urgent: Boolean, action: () -> Unit) {
    if (urgent) {
      synthWorker.prestartCoreThread()
      synthTasks.addFirst(Runnable { action() })
    } else {
      synthWorker.execute { action() }
    }
  }

  private val playWorker =
    Executors.newSingleThreadExecutor { r ->
      Thread({
        runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO) }
        r.run()
      }, "ai-tts-playback").apply { isDaemon = true }
    }

  private val previewWorker =
    Executors.newSingleThreadExecutor { r ->
      Thread({
        runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO) }
        r.run()
      }, "ai-tts-preview").apply { isDaemon = true }
    }

  private fun releaseIdleModels(includeReader: Boolean) {
    synthWorker.execute {
      if (wavLock.tryLock()) {
        try {
          wavSynthesizer?.close()
          if (includeReader && !speaking.get()) synthesizer?.close()
        } finally {
          wavLock.unlock()
        }
      }
    }
  }

  private val memoryCallbacks = object : ComponentCallbacks2 {
    override fun onConfigurationChanged(newConfig: Configuration) {}
    override fun onLowMemory() {
      synthesizer?.trimCache()
      wavSynthesizer?.trimCache()
      releaseIdleModels(true)
    }
    override fun onTrimMemory(level: Int) {
      if (level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL ||
        level >= ComponentCallbacks2.TRIM_MEMORY_COMPLETE) {
        onLowMemory()
      } else if (level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW || level >= ComponentCallbacks2.TRIM_MEMORY_MODERATE) {
        synthesizer?.trimCache()
        releaseIdleModels(false)
      }
    }
  }

  private val prewarmListener: (AiVoiceModels.DownloadState) -> Unit = { state ->
    if (state is AiVoiceModels.DownloadState.Ready) {
      appContext?.let { prewarmAsync(it) }
    }
  }

  private class SavedLabel(private val archive: SpeechArchive, private val text: String) {
    private var played = false
    private var clip: ReaderAudioCache.Clip? = null

    @Synchronized fun submitted() {
      played = true
      save()
    }

    @Synchronized fun ready(value: ReaderAudioCache.Clip) {
      clip = value
      save()
    }

    private fun save() {
      if (!played) return
      val audio = clip ?: return
      clip = null
      archive.played(text) {
        SpeechArchive.Audio(
          shortsToLittleEndianBytes(audio.pcm), AiTtsSynthesizer.SAMPLE_RATE, 1,
          AudioFormat.ENCODING_PCM_16BIT, audio.leading, audio.trailing, audio.backend.name,
        )
      }
    }
  }

  private fun archive(
    app: Context, cache: ReaderAudioCache, session: ReaderAudioCache.Session, text: String,
  ): SpeechArchive? {
    if (!SpeechArchive.eligible(text)) return null
    val key = session.voice
    val disk = session.archive ?: synchronized(session) {
      session.archive ?: SpeechArchive(
        app, InternalAiTts.ENGINE_ID,
        SpeechArchive.identity(key.profile, key.voice, key.model,
          (if (TurboLocalTtsBridge.isCustomVoiceId(key.voice)) key.revision + "/" +
            vn.nghetruyen.app.audio.localtts.ClonedVoiceStore.cacheKey(app, key.voice) else
            key.revision + "/" + vn.nghetruyen.app.audio.localtts.DefaultVoicePack.cacheRevision()) +
            "/" + vn.nghetruyen.app.audio.localtts.VietnameseSpeechNormalizer.CACHE_REVISION +
            "/uniform-clarity-v1"),
      ).also { session.archive = it }
    }
    if (cache.ready(session, text) == null) {
      disk.restore(text, { cache.active(session) }) { label, audio ->
        if (audio.rate == AiTtsSynthesizer.SAMPLE_RATE && audio.channels == 1 &&
            audio.encoding == AudioFormat.ENCODING_PCM_16BIT && audio.pcm.size % 2 == 0) {
          val pcm = ShortArray(audio.pcm.size / 2)
          ByteBuffer.wrap(audio.pcm).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(pcm)
          val backend = LocalTtsRuntimeBackend.valueOf(audio.backend)
          cache.restore(session, label, ReaderAudioCache.Clip(pcm, audio.leading, audio.trailing, backend))
        }
      }
    }
    return disk
  }

  private class UtterancePacket(
    val gen: Long,
    val utteranceId: String?,
    val usage: Int,
    val volume: Float,
    val callback: InternalAiTts.UtteranceCallback,
    val queue: LinkedBlockingQueue<ShortArray>,
    val trace: AiVoiceTrace?,
    val saved: SavedLabel?,
    val prebufferTargetMs: Int = 120,
    val prebufferWaitMs: Long = 40L,
    val playbackEnded: AtomicBoolean = AtomicBoolean(false),
    val synthesisFailed: AtomicBoolean = AtomicBoolean(false),
    val noSpeakableContent: AtomicBoolean = AtomicBoolean(false),
  )

  private val END_MARKER = ShortArray(0)

  @JvmStatic
  fun register(context: Context) {
    val app = context.applicationContext
    appContext = app
    SpeechArchive.prepare(app)
    sharedSynth(app)
    (app as? android.app.Application)?.let { VoiceDownloadDialog().register(it) }
    AiVoiceModels.addTtsListener(prewarmListener)
    app.registerComponentCallbacks(memoryCallbacks)
    InternalAiTts.register(this)
    if (UserManagerCompat.isUserUnlocked(app)) {
      AiVoiceModels.cleanupLegacyModelsOnce(app)
    }
    prewarmAsync(app)
  }

  internal fun runtimeStatus(): String =
    synthesizer?.let { "${it.status()} readerCacheBytes=${it.cache.bytes}" } ?: "unloaded"

  override fun clearReaderCache() {
    prediction?.cancel()
    predictionVersion.incrementAndGet()
    synthesizer?.trimCache()
  }

  internal fun forgetVoice(voiceId: String) {
    prediction?.cancel()
    predictionVersion.incrementAndGet()
    synthesizer?.forgetVoice(voiceId)
    wavSynthesizer?.forgetVoice(voiceId)
  }

  override fun prepareReaderSpeech(context: Context, text: String, generation: Long) {
    val app = context.applicationContext
    val ticket = AiVoiceModels.checkVoicePack(app)
    if (!AiVoiceModels.permits(ticket)) return
    val synth = synthesizer ?: return
    val version = predictionVersion.get()
    fun current() = AiVoiceModels.permits(ticket) && !cloning.get() && pendingSpeech.get() == 0 && !synthesizing.get() && version == predictionVersion.get() && LatencyExperiments.isCurrentPreparation(generation)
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
        archive(app, synth.cache, session, text)
        if (synth.cache.ready(session, text) != null) return@execute
        val usage = synth.useVoice(model, voice)
        val work = ReaderPrediction(session, text)
        prediction = work
        try {
          val pieces = readerPieces(synth, session, text, model, trace)
          val ahead = buffering.capacity(model.id + "/" + model.revision, 1f)
          for (piece in pieces.take(ahead)) {
            if (!current()) break
            val result = synth.synthesizeClip(piece.text, voice, model, trace, session) {
              !cloning.get() && synth.cache.active(session) &&
                work.useful(current(), SystemClock.uptimeMillis())
            }
            if (result == null) {
              trace?.mark("prediction_dropped")
              return@execute
            }
            trace?.mark("prediction_ready", "generation=$generation bytes=${synth.cache.bytes}")
          }
        } finally {
          prediction = null
          usage.close()
        }
      } catch (failure: Exception) {
        trace?.mark("prediction_failed", "type=${failure.javaClass.simpleName}")
      } catch (_: OutOfMemoryError) {
        synth.trimCache()
        trace?.mark("prediction_memory_pressure")
      }
    }
  }

  private fun isFastTier(model: LocalTtsModel): Boolean =
    model.id == TurboLocalTtsBridge.MODEL_LOW_ID

  private fun readerPieces(
    synth: AiTtsSynthesizer,
    session: ReaderAudioCache.Session?,
    text: String,
    model: LocalTtsModel,
    trace: AiVoiceTrace?,
  ): List<TurboLocalTtsBridge.SpeechPiece> {
    if (session != null) synth.cache.plan(session, text)?.let {
      trace?.mark("plan_hit")
      return it
    }
    val normalized = synth.prepareText(text, model, trace)
    val pieces = TurboLocalTtsBridge.splitSpeechForScreenReader(normalized)
    if (session != null) synth.cache.remember(session, text, pieces)
    return pieces
  }

  private fun prewarmAsync(app: Context) {
    if (!UserManagerCompat.isUserUnlocked(app)) return
    val ticket = AiVoiceModels.checkVoicePack(app)
    ticket.whenReady { ok ->
      if (ok && AiVoiceModels.permits(ticket)) prewarmVerified(app, ticket)
    }
  }

  private fun prewarmVerified(app: Context, ticket: VoicePackGate.Ticket) {
    val version = warmVersion.incrementAndGet()
    val trace = AiVoiceTrace.start("prewarm")
    trace?.mark("queued", "version=$version")
    synthWorker.execute {
      if (!AiVoiceModels.permits(ticket) || cloning.get() || version != warmVersion.get()) {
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
          synth.useVoice(model, voice).use {
            synth.prewarm(model, voice, trace) { AiVoiceModels.permits(ticket) && !cloning.get() && version == warmVersion.get() }
          }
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
    if (!UserManagerCompat.isUserUnlocked(context) || !isLicensed(context)) emptyList()
    else runCatching {
      AiVoiceModels.checkVoicePack(context)
      AiVoiceRegistry.toAndroidVoices(context)
    }.getOrDefault(emptyList())

  override fun getVoiceDisplayLabel(context: Context, voiceId: String): String =
    AiVoiceRegistry.labelFor(context, voiceId)

  override fun ensureTtsModelDownloading(context: Context) {
    if (!UserManagerCompat.isUserUnlocked(context)) return
    val app = context.applicationContext
    appContext = app
    AiVoiceModels.ensureTtsDownloading(app)
    if (AiVoiceModels.isTtsReady(app)) {
      prewarmAsync(app)
    }
  }

  override fun ensureTtsModelDownloading(context: Context, quality: Int) {
    if (!UserManagerCompat.isUserUnlocked(context)) return
    val app = context.applicationContext
    appContext = app
    AiVoiceModels.ensureQualityDownloading(app, quality)
    if (InternalAiTts.getActiveQuality(app) == quality && AiVoiceModels.isTtsReady(app)) {
      prewarmAsync(app)
    }
  }

  override fun isLicensed(context: Context): Boolean =
    com.google.android.accessibility.talkback.licensing.DeviceLicenseManager.isLicensed(context)

  override fun isTtsModelReady(context: Context): Boolean =
    UserManagerCompat.isUserUnlocked(context) && isLicensed(context) && AiVoiceModels.isTtsReady(context)

  override fun getDownloadStatusText(context: Context): String? =
    AiVoiceModels.statusText(context)

  override fun addDownloadListener(context: Context, listener: InternalAiTts.DownloadListener) {
    val app = context.applicationContext
    val wrapper: (AiVoiceModels.DownloadState) -> Unit = { state ->
      when (state) {
        is AiVoiceModels.DownloadState.Downloading ->
          listener.onDownloadStatusChanged(
            AiVoiceModels.DOWNLOAD_LABEL,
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
    prediction?.stopClaimed()
    predictionVersion.incrementAndGet()
    generation.incrementAndGet()
    navigationQueue.stop()
    playingPacket?.queue?.offer(END_MARKER)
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
    if (!isLicensed(context)) {
      mainHandler.post {
        android.widget.Toast.makeText(
          context.applicationContext,
          "Nhân bản giọng nói yêu cầu bản quyền Meridian đang hoạt động.",
          android.widget.Toast.LENGTH_SHORT,
        ).show()
      }
      return
    }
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
    if (!isLicensed(app)) {
      callback.onDone(utteranceId, false)
      return
    }
    val ticket = AiVoiceModels.checkVoicePack(app)
    val priority = navigationQueue.priority(origin)
    if (priority == NavigationQueue.Priority.STALE) {
      trace?.mark("stale_navigation")
      callback.onDone(utteranceId, true)
      return
    }
    val replaceNavigation = priority == NavigationQueue.Priority.NEW
    if (flush || replaceNavigation) stop()
    if (origin > 0) navigationQueue.begin(origin)
    if (isBlankUtterance(text)) {
      trace?.mark("blank_text")
      callback.onStart(utteranceId)
      callback.onDone(utteranceId, true)
      return
    }
    val myGen = generation.get()

    fun startVerified() {
      if (myGen != generation.get() || !AiVoiceModels.permits(ticket) || !isLicensed(app)) {
        callback.onDone(utteranceId, false)
        return
      }
      val resolvedQuality =
        if (quality < 0) InternalAiTts.getActiveQuality(app) else InternalAiTts.clampQuality(quality)

      val resolvedVoiceId = AiVoiceRegistry.resolveVoiceId(app, voiceId)
      val model = if (TurboLocalTtsBridge.isCustomVoiceId(resolvedVoiceId)) {
        AiVoiceModels.exactModel(app, resolvedQuality)
      } else {
        AiVoiceModels.resolveModel(app, resolvedQuality)
      }
      trace?.selected(resolvedQuality, model)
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
        urgent = flush || replaceNavigation,
        utteranceId = utteranceId,
        callback = callback,
      )
    }
    if (ticket.finished) {
      startVerified()
    } else {
      ticket.whenReady { mainHandler.post { startVerified() } }
    }
  }

  @JvmStatic
  fun stopPreview() {
    previewGeneration.incrementAndGet()
    releasePreviewTrack()
  }

  internal fun currentReaderGeneration(): Long = generation.get()

  internal fun currentPreviewGeneration(): Long = previewGeneration.get()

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
    stopPreview()
    if (!isLicensed(app)) {
      onDone?.invoke(false)
      return
    }
    val ticket = AiVoiceModels.checkVoicePack(app)
    val myPreviewGen = previewGeneration.get()
    val selectedQuality = InternalAiTts.clampQuality(quality)
    val trace = AiVoiceTrace.start("preview")
    val model = AiVoiceModels.exactModel(app, selectedQuality)
    trace?.selected(selectedQuality, model)
    if (model == null) {
      onDone?.invoke(false)
      return
    }
    val usage = streamToUsage(stream)
    val clampedVolume = volume.coerceIn(0f, 2f)
    val clampedRate = rate.coerceIn(0.5f, 3.0f)
    val clampedPitch = pitch.coerceIn(0.5f, 2.0f)
    val queuedAt = SystemClock.uptimeMillis()
    trace?.mark("queued", "previewGeneration=$myPreviewGen usage=$usage rate=$clampedRate pitch=$clampedPitch volume=$clampedVolume customVoice=${TurboLocalTtsBridge.isCustomVoiceId(voiceId)}")
    previewWorker.execute {
      fun active() = AiVoiceModels.permits(ticket) && previewGeneration.get() == myPreviewGen && !cloning.get()
      var completed = false
      var track: AudioTrack? = null
      try {
        if (!ticket.await() || !active()) return@execute
        trace?.mark("prepare", "queueMs=${SystemClock.uptimeMillis() - queuedAt}")
        val verifyClone = TurboLocalTtsBridge.isCustomVoiceId(voiceId) &&
          vn.nghetruyen.app.audio.localtts.ClonedVoiceStore.profile(app, voiceId)?.has("clone_search") == true
        fun playWith(synth: AiTtsSynthesizer): Boolean {
          if (!active()) return false
          return synth.useVoice(model, voiceId).use {
            val prepared = synth.prepareText(text, model, trace)
            val pieces = TurboLocalTtsBridge.splitSpeechForScreenReader(prepared)
            if (pieces.isEmpty()) return@use false
            val tempo = VoiceTempo(clampedRate, clampedPitch)
            var previousTail = 0
            var produced = false
            var tempoEnded = false
            var writtenFrames = 0L
            for (i in pieces.indices) {
              if (!active()) break
              val clip = synth.synthesizeClip(
                chunk = pieces[i].text,
                voiceId = voiceId,
                model = model,
                trace = trace,
                isActive = ::active,
              ) ?: return@use false
              if (!active()) break
              if (verifyClone && !CloneOptimizer.verifyPreview(app, pieces[i].text, clip.pcm, ::active)) {
                return@use false
              }
              val padding = if (i == 0 || !produced) 0 else {
                val gap = pieces[i - 1].pauseMillis
                val target = if (gap == 300) 100 else gap
                (AiTtsSynthesizer.SAMPLE_RATE * target / 1000 - previousTail - clip.leading).coerceAtLeast(0)
              }
              previousTail = clip.trailing
              val source = if (padding == 0) {
                clip.pcm
              } else {
                ShortArray(padding + clip.pcm.size).also { clip.pcm.copyInto(it, padding) }
              }
              val isLastPiece = i == pieces.lastIndex
              val pcm = tempo.process(source, isLastPiece)
              if (isLastPiece) tempoEnded = true
              if (pcm.isEmpty()) continue
              val activeTrack = track ?: createPreviewTrack(usage).also { created ->
                synchronized(previewTrackLock) {
                  if (!active()) {
                    runCatching { created.release() }
                    return@use false
                  }
                  previewTrack = created
                }
                created.play()
                track = created
              }
              val outputPcm = if (clampedVolume == 1f) pcm else applyVolume(pcm, clampedVolume)
              writeAll(activeTrack, outputPcm, trace, ::active)
              writtenFrames += outputPcm.size
              produced = true
            }
            if (produced && active()) {
              if (!tempoEnded) {
                val tail = tempo.process(ShortArray(0), true)
                if (tail.isNotEmpty()) {
                  val activeTrack = track
                  if (activeTrack != null) {
                    val outputPcm = if (clampedVolume == 1f) tail else applyVolume(tail, clampedVolume)
                    writeAll(activeTrack, outputPcm, trace, ::active)
                    writtenFrames += outputPcm.size
                  }
                }
              }
              track?.let { activeTrack ->
                runCatching {
                  activeTrack.stop()
                  val drainDeadline = SystemClock.uptimeMillis() + 2_000L
                  while (active() && SystemClock.uptimeMillis() < drainDeadline) {
                    val head = activeTrack.playbackHeadPosition.toLong() and 0xFFFFFFFFL
                    if (head >= writtenFrames) break
                    Thread.sleep(15L)
                  }
                }
              }
            }
            produced
          }
        }
        wavLock.lockInterruptibly()
        try {
          if (!active()) return@execute
          val reader = sharedSynth(app)
          val readerQuality = InternalAiTts.getActiveQuality(app)
          if (!separateWavModel(readerQuality, model.id)) {
            completed = playWith(reader)
          } else {
            val separate = wavSynthesizer ?: AiTtsSynthesizer(app).also { wavSynthesizer = it }
            var ranSeparate = false
            try {
              completed = playWith(separate)
              ranSeparate = true
            } catch (_: OutOfMemoryError) {
              reader.trimCache()
            } catch (error: Exception) {
              trace?.mark("preview_separate_failed", "type=${error.javaClass.simpleName}")
            }
            if (!ranSeparate && active()) {
              separate.close()
              trace?.mark("preview_serial_retry", "model=${model.id}")
              completed = playWith(reader)
            }
          }
        } finally {
          wavLock.unlock()
        }
      } catch (e: Throwable) {
        trace?.mark("preview_error", "type=${e.javaClass.simpleName}")
        if (e !is Exception && e !is OutOfMemoryError && e !is LinkageError) throw e
        LogUtils.e(TAG, e, "AI TTS preview error")
      } finally {
        releasePreviewTrack()
        val cancelled = previewGeneration.get() != myPreviewGen
        if (cancelled) {
          trace?.mark("cancelled", "previewGeneration=$myPreviewGen current=${previewGeneration.get()}")
        } else {
          trace?.mark("output_end", "success=$completed previewGeneration=$myPreviewGen")
        }
        onDone?.invoke(completed || cancelled)
      }
    }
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
    urgent: Boolean = false,
    utteranceId: String?,
    callback: InternalAiTts.UtteranceCallback,
  ) {
    warmVersion.incrementAndGet()
    val synth = sharedSynth(app)
    val voiceUse = synth.useVoice(model, voiceId)
    val profileId = callback.readerProfileId()
    val session = profileId?.let {
      synth.cache.activate(ReaderAudioCache.Voice(it, voiceId, model.id, model.revision))
    }
    prediction?.claim(session, text)
    predictionVersion.incrementAndGet()
    val usage = streamToUsage(stream)
    val clampedVolume = volume.coerceIn(0f, 2f)
    val clampedRate = rate.coerceIn(0.5f, 3.0f)
    val clampedPitch = pitch.coerceIn(0.5f, 2.0f)
    val modelKey = model.id + "/" + model.revision
    val capacity = buffering.capacity(modelKey, clampedRate)
    val chunkQueue = LinkedBlockingQueue<ShortArray>(capacity)
    val saved = session?.takeIf { clampedVolume > 0f }?.let {
      archive(app, synth.cache, it, text)?.let { disk -> SavedLabel(disk, text) }
    }
    val (prebufMs, waitMs) = when (buffering.startup(modelKey, clampedRate)) {
      1 -> 180 to 50L
      2 -> 240 to 100L
      else -> 320 to 160L
    }
    val packet = UtterancePacket(
      myGen,
      utteranceId,
      usage,
      clampedVolume,
      callback,
      chunkQueue,
      trace,
      saved,
      prebufferTargetMs = prebufMs,
      prebufferWaitMs = waitMs,
    )

    val queuedAt = SystemClock.uptimeMillis()
    trace?.mark("queued", "generation=$myGen usage=$usage rate=$clampedRate pitch=$clampedPitch volume=$clampedVolume customVoice=${TurboLocalTtsBridge.isCustomVoiceId(voiceId)}")
    val plan = session?.let { synth.cache.plan(it, text) }
    val ready = session?.let { synth.cache.ready(it, text) }
    if (ready != null) {
      saved?.ready(ready)
      trace?.mark("cache_hit", "early=true samples=${ready.pcm.size}")
      playWorker.execute {
        if (generation.get() == myGen) {
          try {
            val pcm = VoiceTempo(clampedRate, clampedPitch).process(ready.pcm, true)
            if (pcm.isNotEmpty()) chunkQueue.offer(pcm)
          } catch (_: Exception) {
            packet.synthesisFailed.set(true)
          }
          chunkQueue.offer(END_MARKER)
        }
        voiceUse.use { playPacket(packet) }
      }
      return
    }
    fun active() = generation.get() == myGen && !packet.playbackEnded.get()
    fun send(pcm: ShortArray) {
      while (active()) {
        if (chunkQueue.offer(pcm, 10L, TimeUnit.MILLISECONDS)) return
      }
    }
    val first = if (session != null && plan != null && plan.size > 1) {
      synth.cache.get(session, plan.first().text.trim())
    } else null
    val prefix = first?.let { clip ->
      FutureTask<VoiceTempo> {
        val tempo = VoiceTempo(clampedRate, clampedPitch)
        if (active()) {
          val initial = tempo.process(clip.pcm, false)
          if (initial.isNotEmpty()) send(initial)
        }
        tempo
      }.also { playWorker.execute(it) }
    }
    pendingSpeech.incrementAndGet()
    dispatchSynthesis(urgent) {
      pendingSpeech.decrementAndGet()
      synthesizing.set(true)
      try {
        if (!active()) return@dispatchSynthesis
        trace?.mark("prepare", "queueMs=${SystemClock.uptimeMillis() - queuedAt}")
        val restored = session?.let { synth.cache.ready(it, text) }
        if (restored != null) {
          saved?.ready(restored)
          val pcm = VoiceTempo(clampedRate, clampedPitch).process(restored.pcm, true)
          if (pcm.isNotEmpty()) send(pcm)
          return@dispatchSynthesis
        }
        val pieces = plan ?: readerPieces(synth, session, text, model, trace)
        prefix?.run()
        val tempo = prefix?.get() ?: VoiceTempo(clampedRate, clampedPitch)
        val tierFast = isFastTier(model)
        val buffered = ArrayList<ShortArray>(3)
        var startAfter = 1
        trace?.mark("split", "chunks=${pieces.size} navigation=$navigation cacheEnabled=${session != null}")
        if (pieces.isEmpty()) {
          packet.noSpeakableContent.set(true)
          return@dispatchSynthesis
        }
        var previousTail = first?.trailing ?: 0
        var producedAudio = first != null
        var tempoEnded = false
        val startIndex = if (first == null) 0 else 1
        for (i in startIndex until pieces.size) {
          if (!active()) break
          val piece = pieces[i]
          trace?.mark("chunk", "index=$i chars=${piece.text.length}")
          val started = SystemClock.elapsedRealtime()
          val cached = session?.let { synth.cache.get(it, piece.text.trim()) }
          val targetGapMs = if (i == 0 || !producedAudio) 0 else {
            val gap = pieces[i - 1].pauseMillis
            if (tierFast) when (gap) {
              300 -> 30
              500 -> 180
              700 -> 280
              else -> gap
            } else {
              if (gap == 300) 100 else gap
            }
          }
          var streamedPauseApplied = false
          val streamChunk = cached == null && buffered.isEmpty() &&
            buffering.shouldStreamChunk(i, modelKey, clampedRate, piece.text)
          val streamedRawPcm = if (streamChunk) ArrayList<ShortArray>() else null
          val streamClarity = if (streamChunk) synth.clarity(voiceId) else null
          val window = if (streamClarity != null && streamedRawPcm != null) {
            FrameWindow(clampedRate) { samples ->
              if (active()) {
                val rawPcm = streamClarity.toPcm16(samples)
                streamedRawPcm.add(rawPcm)
                val groupInput = if (!streamedPauseApplied && targetGapMs > 0) {
                  streamedPauseApplied = true
                  val pad = (AiTtsSynthesizer.SAMPLE_RATE * targetGapMs / 1000 - previousTail).coerceAtLeast(0)
                  if (pad > 0) ShortArray(pad + rawPcm.size).also { rawPcm.copyInto(it, pad) } else rawPcm
                } else {
                  streamedPauseApplied = true
                  rawPcm
                }
                val group = tempo.process(groupInput, false)
                if (group.isNotEmpty()) {
                  producedAudio = true
                  trace?.mark("frame_group", "samples=${group.size}")
                  send(group)
                }
              }
            }
          } else null
          val clip = cached ?: try {
            synth.synthesizeClip(
              chunk = piece.text,
              voiceId = voiceId,
              model = model,
              trace = trace,
              session = session,
              stream = window,
              streamedPcm = streamedRawPcm,
              streamClarity = streamClarity,
              isActive = ::active,
            )
          } catch (chunkError: Exception) {
            if (!active()) break
            trace?.mark("chunk_error", "index=$i type=${chunkError.javaClass.simpleName}")
            LogUtils.w(TAG, chunkError, "AI TTS chunk synthesis failed at index=%d", i)
            null
          }
          if (!active()) break
          if (clip == null) {
            trace?.mark("chunk_skipped", "index=$i")
            continue
          }
          if (pieces.size == 1) saved?.ready(clip)
          if (cached == null) buffering.observe(modelKey, SystemClock.elapsedRealtime() - started, clip.pcm.size)
          val sent = window?.sent ?: 0
          if (i == 0) {
            val policyStartup = buffering.startup(modelKey, clampedRate)
            startAfter = if (sent > 0 || cached != null || (tierFast && policyStartup < 3)) 1 else policyStartup
            trace?.mark("buffer", "startup=$startAfter capacity=$capacity streamed=$sent")
          }
          val padding = if (i == 0 || !producedAudio) 0 else {
            (AiTtsSynthesizer.SAMPLE_RATE * targetGapMs / 1000 - previousTail - clip.leading).coerceAtLeast(0)
          }
          previousTail = clip.trailing
          val source = when {
            sent > 0 -> clip.pcm.copyOfRange(sent.coerceAtMost(clip.pcm.size), clip.pcm.size)
            padding == 0 -> clip.pcm
            else -> ShortArray(padding + clip.pcm.size).also { clip.pcm.copyInto(it, padding) }
          }
          val isLastPiece = i == pieces.lastIndex
          val pcm = tempo.process(source, isLastPiece)
          if (isLastPiece) tempoEnded = true
          trace?.mark("tempo", "index=$i speed=$clampedRate pitch=$clampedPitch input=${source.size} output=${pcm.size}")
          if (pcm.isNotEmpty()) {
            producedAudio = true
            buffered.add(pcm)
          }
          if (i + 1 < minOf(startAfter, pieces.size)) continue
          for (part in buffered) {
            trace?.mark("pcm_ready", "samples=${part.size} depth=${chunkQueue.size}")
            send(part)
          }
          buffered.clear()
        }
        if (active()) {
          if (producedAudio && !tempoEnded) {
            val tail = tempo.process(ShortArray(0), true)
            if (tail.isNotEmpty()) buffered.add(tail)
          }
          for (part in buffered) {
            trace?.mark("pcm_ready", "samples=${part.size} depth=${chunkQueue.size}")
            send(part)
          }
          buffered.clear()
          if (!producedAudio) packet.synthesisFailed.set(true)
        }
      } catch (e: Throwable) {
        packet.synthesisFailed.set(true)
        trace?.mark("synthesis_error", "type=${e.javaClass.simpleName}")
        if (e !is Exception && e !is OutOfMemoryError && e !is LinkageError) throw e
        LogUtils.e(TAG, e, "AI TTS synthesis error")
      } finally {
        synthesizing.set(false)
        send(END_MARKER)
      }
    }
    playWorker.execute { voiceUse.use { playPacket(packet) } }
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
    playingPacket = packet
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
          if (shouldTreatEmptyPcmAsSuccess(packet.noSpeakableContent.get(), packet.synthesisFailed.get())) {
            trace?.mark("no_speakable_content")
            packet.callback.onStart(packet.utteranceId)
          } else {
            trace?.mark("no_pcm")
            success = false
          }
        }
        return
      }

      val prebuffered = ArrayList<ShortArray>(4)
      prebuffered.add(initialPcm)
      var prebufferedSamples = initialPcm.size
      var reachedEnd = false
      val prebufferTarget = AiTtsSynthesizer.SAMPLE_RATE * packet.prebufferTargetMs / 1000
      while (generation.get() == myGen && prebufferedSamples < prebufferTarget) {
        val readyNext = packet.queue.poll() ?: break
        if (readyNext === END_MARKER) {
          reachedEnd = true
          break
        }
        if (readyNext.isNotEmpty()) {
          prebuffered.add(readyNext)
          prebufferedSamples += readyNext.size
        }
      }
      if (!reachedEnd && prebufferedSamples < prebufferTarget && packet.prebufferWaitMs > 0L) {
        val prebufferDeadline = SystemClock.uptimeMillis() + packet.prebufferWaitMs
        while (generation.get() == myGen && prebufferedSamples < prebufferTarget) {
          val remain = prebufferDeadline - SystemClock.uptimeMillis()
          if (remain <= 0L) break
          val next = packet.queue.poll(minOf(15L, remain), TimeUnit.MILLISECONDS) ?: continue
          if (next === END_MARKER) {
            reachedEnd = true
            break
          }
          if (next.isNotEmpty()) {
            prebuffered.add(next)
            prebufferedSamples += next.size
          }
        }
      }
      val startupPcm = if (prebuffered.size == 1) {
        initialPcm
      } else {
        ShortArray(prebufferedSamples).also { merged ->
          var pos = 0
          for (part in prebuffered) {
            part.copyInto(merged, pos)
            pos += part.size
          }
        }
      }
      trace?.mark("first_pcm_dequeued", "samples=${startupPcm.size} chunks=${prebuffered.size} targetMs=${packet.prebufferTargetMs}")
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
              packet.saved?.submitted()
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
        llStream.write(shortsToLittleEndianBytes(startupPcm))
        var lastProgress = SystemClock.uptimeMillis()
        var lastQueued = Long.MAX_VALUE
        while (!reachedEnd && generation.get() == myGen && llDone.count != 0L) {
          val queued = llStream.queuedMillis()
          if (queued < lastQueued) lastProgress = SystemClock.uptimeMillis()
          lastQueued = queued
          if (queued > 1200L && packet.queue.peek() !== END_MARKER) {
            if (SystemClock.uptimeMillis() - lastProgress > 5000L) {
              trace?.mark("mixer_no_progress")
              success = false
              return
            }
            llDone.await(12L, TimeUnit.MILLISECONDS)
            continue
          }
          lastProgress = SystemClock.uptimeMillis()
          val pcm = packet.queue.poll(10L, TimeUnit.MILLISECONDS) ?: continue
          if (pcm === END_MARKER) break
          if (generation.get() != myGen) break
          llStream.write(shortsToLittleEndianBytes(pcm))
        }
        if (generation.get() == myGen) {
          llStream.end()
          val waitDeadline = android.os.SystemClock.uptimeMillis() + 30_000L
          while (generation.get() == myGen && android.os.SystemClock.uptimeMillis() < waitDeadline) {
            if (llDone.await(8L, TimeUnit.MILLISECONDS)) break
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
        val firstOut = if (packet.volume == 1f) startupPcm else applyVolume(startupPcm, packet.volume)
        writeAll(track, firstOut, trace) { generation.get() == myGen }
        if (generation.get() == myGen && firstOut.isNotEmpty()) packet.saved?.submitted()
        while (!reachedEnd && generation.get() == myGen) {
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
      playingPacket = null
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

  private fun createPreviewTrack(usage: Int): AudioTrack {
    val minBuf = AudioTrack.getMinBufferSize(
      AiTtsSynthesizer.SAMPLE_RATE,
      AudioFormat.CHANNEL_OUT_MONO,
      AudioFormat.ENCODING_PCM_16BIT,
    )
    val bufSize = maxOf(minBuf * 2, 32768)
    val track = AudioTrack.Builder()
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
      .build()
    if (track.state != AudioTrack.STATE_INITIALIZED) {
      runCatching { track.release() }
      throw IllegalStateException("Preview AudioTrack failed to initialize")
    }
    return track
  }

  private fun releasePreviewTrack() {
    val track = synchronized(previewTrackLock) {
      val current = previewTrack
      previewTrack = null
      current
    }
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
    if (!isLicensed(app)) return false
    val ticket = AiVoiceModels.checkVoicePack(app)
    if (!ticket.finished && Looper.myLooper() == Looper.getMainLooper()) return false
    if (!ticket.await() || !AiVoiceModels.permits(ticket)) return false
    val trace = AiVoiceTrace.start("wav")
    val resolvedQuality = if (quality < 0) InternalAiTts.getActiveQuality(app) else InternalAiTts.clampQuality(quality)
    val caller = Thread.currentThread()
    if (caller.isInterrupted) return false
    val model = if (quality < 0) AiVoiceModels.resolveModel(app, resolvedQuality)
      else AiVoiceModels.exactModel(app, resolvedQuality)
    trace?.selected(resolvedQuality, model)
    if (model == null) return false
    fun active() = AiVoiceModels.permits(ticket) && !caller.isInterrupted && !cloning.get()
    fun writeSpeech(synth: AiTtsSynthesizer, resolvedVoiceId: String): Boolean {
      if (!active()) return false
      val prepared = synth.prepareText(text, model, trace)
      val pieces = TurboLocalTtsBridge.splitSpeechForScreenReader(prepared)
      val pcmParts = ArrayList<ShortArray>(pieces.size * 2)
      var totalSamples = 0
      var previousTail = 0
      for (i in pieces.indices) {
        val clip = synth.synthesizeClip(
          chunk = pieces[i].text,
          voiceId = resolvedVoiceId,
          model = model,
          trace = trace,
          isActive = ::active,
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
      writeWav16Mono(outFile, pcmParts, totalSamples, AiTtsSynthesizer.SAMPLE_RATE)
      trace?.mark("wav_ready", "samples=$totalSamples")
      return true
    }
    fun render(synth: AiTtsSynthesizer): Boolean {
      val voice = AiVoiceRegistry.resolveVoiceId(app, voiceId)
      return synth.useVoice(model, voice).use { writeSpeech(synth, voice) }
    }
    return runCatching {
      try {
        wavLock.lockInterruptibly()
      } catch (_: InterruptedException) {
        caller.interrupt()
        return false
      }
      try {
        if (!active()) return false
        val reader = sharedSynth(app)
        val readerQuality = InternalAiTts.getActiveQuality(app)
        if (!separateWavModel(readerQuality, model.id)) return render(reader)
        val separate = wavSynthesizer ?: AiTtsSynthesizer(app).also { wavSynthesizer = it }
        try {
          trace?.mark("wav_separate", "readerQuality=$readerQuality wav=${model.id}")
          if (render(separate)) return true
        } catch (_: OutOfMemoryError) {
          reader.trimCache()
        } catch (error: Exception) {
          if (error is InterruptedException || error is java.util.concurrent.CancellationException) {
            caller.interrupt()
            return false
          }
          if (error is java.io.IOException) throw error
          trace?.mark("wav_separate_failed", "type=${error.javaClass.simpleName}")
        }
        if (!active()) return false
        separate.close()
        trace?.mark("wav_serial_retry", "model=${model.id}")
        render(reader)
      } finally {
        wavLock.unlock()
      }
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

internal fun separateWavModel(readerQuality: Int, model: String) =
  AiVoiceModels.modelIdForQuality(readerQuality) != model

internal fun isBlankUtterance(text: String): Boolean = text.isBlank()

internal fun shouldTreatEmptyPcmAsSuccess(noSpeakableContent: Boolean, synthesisFailed: Boolean): Boolean =
  noSpeakableContent && !synthesisFailed

internal class NavigationQueue {
  enum class Priority { STALE, NEW, CONTINUE }

  @Volatile private var latest = -1L
  @Volatile private var stopped = true

  fun priority(origin: Long): Priority = when {
    origin <= 0 -> Priority.CONTINUE
    origin < latest -> Priority.STALE
    stopped || origin > latest -> Priority.NEW
    else -> Priority.CONTINUE
  }

  fun begin(origin: Long) {
    latest = origin
    stopped = false
  }

  fun stop() { stopped = true }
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

  fun capacity(model: String, speed: Float): Int = 2 + startup(model, speed)

  @Synchronized
  fun canStream(model: String, speed: Float, text: String): Boolean {
    if ((ratios[model] ?: 0f) * speed >= 0.65f) return false
    return text.trim().split(Regex("\\s+"), limit = 4).size >= 4
  }

  @Synchronized
  fun shouldStreamChunk(index: Int, model: String, speed: Float, text: String): Boolean {
    if (canStream(model, speed, text)) return true
    if ((ratios[model] ?: 0f) * speed >= 0.85f) return false
    return index > 0 && text.trim().length >= 20
  }
}
