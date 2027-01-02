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
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import android.speech.tts.Voice
import androidx.core.os.UserManagerCompat
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.utils.LatencyExperiments
import com.google.android.accessibility.utils.SharedPreferencesUtils
import com.google.android.accessibility.utils.output.VoiceProfiles
import com.google.android.accessibility.utils.output.SpeechArchive
import com.google.android.accessibility.utils.output.SpeechCompressor
import com.google.android.accessibility.utils.output.SpeechEqualizer
import vn.nghetruyen.app.audio.localtts.LocalTtsRuntimeBackend
import com.google.android.accessibility.utils.output.FailoverTextToSpeech
import com.google.android.accessibility.utils.output.InternalAiTts
import com.google.android.accessibility.utils.output.LowLatencyAudio
import com.google.android.libraries.accessibility.utils.log.LogUtils
import vn.nghetruyen.app.audio.localtts.LocalTtsModel
import vn.nghetruyen.app.audio.localtts.TurboLocalTtsBridge
import java.io.File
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

object AiTtsEngine : InternalAiTts.Provider {
  private const val TAG = "AiTtsEngine"
  private const val IDLE_TRACK_RELEASE_MS = 15_000L
  private const val WAKE_LOCK_TIMEOUT_MS = 60_000L
  private const val OWNER_TALKBACK = "talkback"

  @Volatile private var appContext: Context? = null
  @Volatile private var remoteClient: AiTtsRemoteClient? = null
  private val readerCache = ReaderAudioCache()
  @Volatile private var prediction: ReaderPrediction? = null
  private val playingPackets = ConcurrentHashMap<String, UtterancePacket>()
  private val navigationQueue = NavigationQueue()
  private val cloning = AtomicBoolean(false)
  private val buffering = SpeechBufferPolicy()
  private val wakeLockUsers = AtomicInteger(0)
  @Volatile private var wakeLock: PowerManager.WakeLock? = null

  private fun client(app: Context): AiTtsRemoteClient =
    remoteClient ?: synchronized(this) {
      remoteClient ?: AiTtsRemoteClient(app.applicationContext).also { remoteClient = it }
    }

  private fun acquireWakeLock(app: Context) {
    if (wakeLockUsers.getAndIncrement() == 0) {
      val pm = app.getSystemService(PowerManager::class.java) ?: return
      val lock = wakeLock ?: synchronized(this) {
        wakeLock ?: pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Meridian:AiTtsSpeech").apply {
          setReferenceCounted(false)
        }.also { wakeLock = it }
      }
      runCatching { lock.acquire(WAKE_LOCK_TIMEOUT_MS) }
    }
  }

  private fun releaseWakeLock() {
    val remaining = wakeLockUsers.updateAndGet { if (it > 0) it - 1 else 0 }
    if (remaining == 0) {
      runCatching {
        wakeLock?.takeIf { it.isHeld }?.release()
      }
    }
  }

  internal fun prepareClone(context: Context, model: LocalTtsModel, voiceId: String, active: () -> Boolean) {
    require(model.id == TurboLocalTtsBridge.MODEL_HIGH_ID)
    client(context.applicationContext).prepareClone(model, voiceId, active)
  }

  internal fun <T> withCloneResources(encode: () -> T): T {
    check(cloning.compareAndSet(false, true)) { "Đang xử lý một mẫu giọng khác." }
    try {
      stopPreview()
      warmVersion.incrementAndGet()
      predictionVersion.incrementAndGet()
      prediction?.cancel()
      remoteClient?.trimMemory(true)
      return encode()
    } finally {
      cloning.set(false)
    }
  }

  private val warmVersion = AtomicLong()
  private val predictionVersion = AtomicLong()
  private val speaking = AtomicBoolean(false)
  private val activePlayCount = AtomicInteger(0)
  private val synthesizing = AtomicBoolean(false)
  private val pendingSpeech = AtomicInteger(0)
  private val globalGeneration = AtomicLong(0L)
  private val ownerGenerations = ConcurrentHashMap<String, AtomicLong>()
  private val previewGeneration = AtomicLong(0L)
  private val downloadBridgeMap =
    ConcurrentHashMap<InternalAiTts.DownloadListener, (AiVoiceModels.DownloadState) -> Unit>()

  private val trackLock = Any()
  private val previewTrackLock = Any()
  private val activeLowLatencyStreams = ConcurrentHashMap<String, LowLatencyAudio.SpeechStream>()
  @Volatile private var previewTrack: AudioTrack? = null
  private var pooledTrack: AudioTrack? = null
  private var pooledUsage: Int = -1
  private val mainHandler = Handler(Looper.getMainLooper())
  private val wavLock = ReentrantLock()
  private val releaseIdleTrackTask = Runnable { releasePooledTrack() }

  private fun ownerGen(owner: String): AtomicLong =
    ownerGenerations.getOrPut(owner) { AtomicLong(0L) }

  private fun isPacketCurrent(owner: String, myOwnerGen: Long, myGlobalGen: Long): Boolean =
    globalGeneration.get() == myGlobalGen && ownerGen(owner).get() == myOwnerGen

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

  private val auxPlayWorker =
    Executors.newSingleThreadExecutor { r ->
      Thread({
        runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO) }
        r.run()
      }, "ai-tts-aux-playback").apply { isDaemon = true }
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
          remoteClient?.trimMemory(includeReader && !speaking.get())
        } finally {
          wavLock.unlock()
        }
      }
    }
  }

  private val memoryCallbacks = object : ComponentCallbacks2 {
    override fun onConfigurationChanged(newConfig: Configuration) {}
    override fun onLowMemory() {
      readerCache.clear()
      releaseIdleModels(true)
    }
    override fun onTrimMemory(level: Int) {
      if (level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL ||
        level >= ComponentCallbacks2.TRIM_MEMORY_COMPLETE) {
        onLowMemory()
      } else if (level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW || level >= ComponentCallbacks2.TRIM_MEMORY_MODERATE) {
        readerCache.clear()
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
            "/voice-tone-v3"),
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
    val owner: String,
    val ownerGen: Long,
    val globalGen: Long,
    val utteranceId: String?,
    val sourceText: String,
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
    client(app)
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
    "${remoteClient?.status() ?: "unloaded"} readerCacheBytes=${readerCache.bytes}"

  override fun clearReaderCache() {
    prediction?.cancel()
    predictionVersion.incrementAndGet()
    readerCache.clear()
  }

  internal fun forgetVoice(voiceId: String) {
    prediction?.cancel()
    predictionVersion.incrementAndGet()
    readerCache.forgetVoice(voiceId)
    remoteClient?.forgetVoice(voiceId)
  }

  override fun prepareReaderSpeech(context: Context, text: String, generation: Long) {
    val app = context.applicationContext
    val ticket = AiVoiceModels.checkVoicePack(app)
    if (!AiVoiceModels.permits(ticket)) return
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
        val voice = AiVoiceRegistry.resolveVoiceId(app, InternalAiTts.getActiveVoice(app))
        if (!current()) return@execute
        val session = readerCache.activateIfCurrent(
          ReaderAudioCache.Voice(profile, voice, model.id, model.revision), ::current,
        ) ?: return@execute
        archive(app, readerCache, session, text)
        if (readerCache.ready(session, text) != null) return@execute
        val work = ReaderPrediction(session, text)
        prediction = work
        try {
          val pieces = readerPieces(app, session, text, model, false, trace)
          val ahead = buffering.capacity(model.id + "/" + model.revision, 1f)
          for (piece in pieces.take(ahead)) {
            if (!current()) break
            val trimmed = piece.text.trim()
            if (trimmed.isEmpty()) continue
            val existing = readerCache.get(session, trimmed)
            if (existing != null) continue
            val result = client(app).synthesizeClip(
              text = trimmed,
              voiceId = voice,
              model = model,
              allowReuseLoaded = false,
              streamRate = null,
              onStreamPcm = null,
            ) {
              !cloning.get() && readerCache.active(session) &&
                work.useful(current(), SystemClock.uptimeMillis())
            }
            if (result == null) {
              trace?.mark("prediction_dropped")
              return@execute
            }
            readerCache.put(session, trimmed, result)
            trace?.mark("prediction_ready", "generation=$generation bytes=${readerCache.bytes}")
          }
        } finally {
          prediction = null
        }
      } catch (failure: Exception) {
        trace?.mark("prediction_failed", "type=${failure.javaClass.simpleName}")
      } catch (_: OutOfMemoryError) {
        readerCache.clear()
        trace?.mark("prediction_memory_pressure")
      }
    }
  }

  private fun isFastTier(model: LocalTtsModel): Boolean =
    model.id == TurboLocalTtsBridge.MODEL_LOW_ID

  private fun readerPieces(
    app: Context,
    session: ReaderAudioCache.Session?,
    text: String,
    model: LocalTtsModel,
    allowReuseLoaded: Boolean,
    trace: AiVoiceTrace?,
  ): List<TurboLocalTtsBridge.SpeechPiece> {
    if (session != null) readerCache.plan(session, text)?.let {
      trace?.mark("plan_hit")
      return it
    }
    val normalized = client(app).prepareText(text, model, allowReuseLoaded) ?: return emptyList()
    val pieces = TurboLocalTtsBridge.splitSpeechForScreenReader(normalized)
    if (session != null) readerCache.remember(session, text, pieces)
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
          client(app).prewarm(model, voice)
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
    globalGeneration.incrementAndGet()
    ownerGenerations.values.forEach { it.incrementAndGet() }
    navigationQueue.stop()
    playingPackets.values.forEach { it.queue.offer(END_MARKER) }
    playingPackets.clear()
    speaking.set(false)
    activeLowLatencyStreams.entries.toList().forEach { (key, stream) ->
      if (activeLowLatencyStreams.remove(key, stream)) {
        runCatching { stream.stop() }
      }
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

  override fun stop(owner: String?) {
    if (owner.isNullOrEmpty()) {
      stop()
      return
    }
    if (owner == OWNER_TALKBACK) {
      prediction?.stopClaimed()
      predictionVersion.incrementAndGet()
      navigationQueue.stop()
    }
    ownerGen(owner).incrementAndGet()
    playingPackets.remove(owner)?.queue?.offer(END_MARKER)
    activeLowLatencyStreams.remove(owner)?.let { stream ->
      runCatching { stream.stop() }
    }
    if (owner == OWNER_TALKBACK) {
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
    speaking.set(activePlayCount.get() > 0 && playingPackets.isNotEmpty())
  }

  override fun release() {
    stop()
    stopPreview()
    readerCache.clear()
    releasePooledTrack()
    remoteClient?.release()
    wakeLockUsers.set(0)
    runCatching { wakeLock?.takeIf { it.isHeld }?.release() }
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
    val owner = callback.owner().ifBlank { OWNER_TALKBACK }
    val origin = if (owner == OWNER_TALKBACK) callback.navigationUptimeMs() else -1L
    val trace = AiVoiceTrace.start("speech", origin)
    trace?.mark("request", "owner=$owner scope=${callback.qualitySource()} global=${AiVoiceTrace.tierName(InternalAiTts.getGlobalQuality(context))} flush=$flush chars=${text.length} navigationOrigin=$origin")
    val app = context.applicationContext
    appContext = app
    if (!isLicensed(app)) {
      callback.onDone(utteranceId, false)
      return
    }
    val ticket = AiVoiceModels.checkVoicePack(app)
    val priority = if (owner == OWNER_TALKBACK) navigationQueue.priority(origin) else NavigationQueue.Priority.CONTINUE
    if (priority == NavigationQueue.Priority.STALE) {
      trace?.mark("stale_navigation")
      callback.onDone(utteranceId, true)
      return
    }
    val replaceNavigation = priority == NavigationQueue.Priority.NEW
    if (flush || replaceNavigation) stop(owner)
    if (owner == OWNER_TALKBACK && origin > 0) navigationQueue.begin(origin)
    if (isBlankUtterance(text)) {
      trace?.mark("blank_text")
      callback.onStart(utteranceId)
      callback.onDone(utteranceId, true)
      return
    }
    val myOwnerGen = ownerGen(owner).get()
    val myGlobalGen = globalGeneration.get()

    fun startVerified() {
      if (!isPacketCurrent(owner, myOwnerGen, myGlobalGen) || !AiVoiceModels.permits(ticket) || !isLicensed(app)) {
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
        callback.onDone(utteranceId, false)
        return
      }
      enqueueSynthesis(
        app = app,
        owner = owner,
        myOwnerGen = myOwnerGen,
        myGlobalGen = myGlobalGen,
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
      ticket.whenReady { synthWorker.execute { startVerified() } }
    }
  }

  @JvmStatic
  fun stopPreview() {
    previewGeneration.incrementAndGet()
    releasePreviewTrack()
  }

  internal fun currentReaderGeneration(): Long = ownerGen(OWNER_TALKBACK).get()

  internal fun currentPreviewGeneration(): Long = previewGeneration.get()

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
      acquireWakeLock(app)
      try {
        if (!ticket.await() || !active()) return@execute
        trace?.mark("prepare", "queueMs=${SystemClock.uptimeMillis() - queuedAt}")
        wavLock.lockInterruptibly()
        try {
          if (!active()) return@execute
          val remote = client(app)
          val prepared = remote.prepareText(text, model, allowReuseLoaded = true) ?: return@execute
          val pieces = TurboLocalTtsBridge.splitSpeechForScreenReader(prepared)
          if (pieces.isEmpty()) return@execute
          val tempo = VoiceTempo(clampedRate, clampedPitch)
          var previousTail = 0
          var produced = false
          var tempoEnded = false
          var writtenFrames = 0L
          for (i in pieces.indices) {
            if (!active()) break
            val clip = remote.synthesizeClip(
              text = pieces[i].text,
              voiceId = voiceId,
              model = model,
              allowReuseLoaded = true,
              streamRate = null,
              onStreamPcm = null,
              isActive = ::active,
            ) ?: return@execute
            if (!active()) break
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
                  return@execute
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
          completed = produced
        } finally {
          wavLock.unlock()
        }
      } catch (e: Throwable) {
        trace?.mark("preview_error", "type=${e.javaClass.simpleName}")
        if (e !is Exception && e !is OutOfMemoryError && e !is LinkageError) throw e
        LogUtils.e(TAG, e, "AI TTS preview error")
      } finally {
        releaseWakeLock()
        releasePreviewTrack()
        val cancelled = previewGeneration.get() != myPreviewGen
        if (cancelled) {
          trace?.mark("cancelled", "previewGeneration=$myPreviewGen current=${previewGeneration.get()}")
        } else {
          trace?.mark("output_end", "success=$completed previewGeneration=$myPreviewGen")
        }
        onDone?.invoke(completed)
      }
    }
  }

  private fun enqueueSynthesis(
    app: Context,
    owner: String,
    myOwnerGen: Long,
    myGlobalGen: Long,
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
    val remote = client(app)
    val profileId = callback.readerProfileId()
    val session = if (owner == OWNER_TALKBACK) {
      profileId?.let {
        readerCache.activate(ReaderAudioCache.Voice(it, voiceId, model.id, model.revision))
      }
    } else null
    if (owner == OWNER_TALKBACK) {
      prediction?.claim(session, text)
      predictionVersion.incrementAndGet()
    }
    val usage = streamToUsage(stream)
    val clampedVolume = volume.coerceIn(0f, 2f)
    val clampedRate = rate.coerceIn(0.5f, 3.0f)
    val clampedPitch = pitch.coerceIn(0.5f, 2.0f)
    val modelKey = model.id + "/" + model.revision
    val capacity = buffering.capacity(modelKey, clampedRate)
    val chunkQueue = LinkedBlockingQueue<ShortArray>(capacity)
    val saved = session?.takeIf { clampedVolume > 0f }?.let {
      archive(app, readerCache, it, text)?.let { disk -> SavedLabel(disk, text) }
    }
    val (prebufMs, waitMs) = when (buffering.startup(modelKey, clampedRate)) {
      1 -> 180 to 50L
      2 -> 240 to 100L
      else -> 320 to 160L
    }
    val packet = UtterancePacket(
      owner = owner,
      ownerGen = myOwnerGen,
      globalGen = myGlobalGen,
      utteranceId = utteranceId,
      sourceText = text,
      usage = usage,
      volume = clampedVolume,
      callback = callback,
      queue = chunkQueue,
      trace = trace,
      saved = saved,
      prebufferTargetMs = prebufMs,
      prebufferWaitMs = waitMs,
    )
    val targetPlayWorker = if (owner == OWNER_TALKBACK) playWorker else auxPlayWorker

    val queuedAt = SystemClock.uptimeMillis()
    trace?.mark("queued", "owner=$owner gen=$myOwnerGen usage=$usage rate=$clampedRate pitch=$clampedPitch volume=$clampedVolume customVoice=${TurboLocalTtsBridge.isCustomVoiceId(voiceId)}")
    val plan = session?.let { readerCache.plan(it, text) }
    val ready = session?.let { readerCache.ready(it, text) }
    if (ready != null) {
      saved?.ready(ready)
      trace?.mark("cache_hit", "early=true samples=${ready.pcm.size}")
      targetPlayWorker.execute {
        if (isPacketCurrent(owner, myOwnerGen, myGlobalGen)) {
          try {
            val pcm = VoiceTempo(clampedRate, clampedPitch).process(ready.pcm, true)
            if (pcm.isNotEmpty()) chunkQueue.offer(pcm)
          } catch (_: Exception) {
            packet.synthesisFailed.set(true)
          }
          chunkQueue.offer(END_MARKER)
        }
        playPacket(packet)
      }
      return
    }
    fun active() = isPacketCurrent(owner, myOwnerGen, myGlobalGen) && !packet.playbackEnded.get()
    fun send(pcm: ShortArray) {
      while (active()) {
        if (chunkQueue.offer(pcm, 10L, TimeUnit.MILLISECONDS)) return
      }
    }
    val first = if (session != null && plan != null && plan.size > 1) {
      readerCache.get(session, plan.first().text.trim())
    } else null
    val prefixEmitted = AtomicBoolean(false)
    val prefixCancelled = AtomicBoolean(false)
    val prefix = first?.let { clip ->
      FutureTask<VoiceTempo> {
        val tempo = VoiceTempo(clampedRate, clampedPitch)
        if (active() && !prefixCancelled.get() && prefixEmitted.compareAndSet(false, true)) {
          val initial = tempo.process(clip.pcm, false)
          if (initial.isNotEmpty()) send(initial)
        }
        tempo
      }.also { targetPlayWorker.execute(it) }
    }
    val allowReuseLoaded = owner != OWNER_TALKBACK
    val symbolOnly = !hasSpeakableChars(text)
    pendingSpeech.incrementAndGet()
    dispatchSynthesis(urgent) {
      pendingSpeech.decrementAndGet()
      synthesizing.set(true)
      acquireWakeLock(app)
      try {
        if (!active()) return@dispatchSynthesis
        trace?.mark("prepare", "queueMs=${SystemClock.uptimeMillis() - queuedAt}")
        val restored = session?.let { readerCache.ready(it, text) }
        if (restored != null) {
          prefixCancelled.set(true)
          prefix?.cancel(false)
          if (prefixEmitted.compareAndSet(false, true)) {
            saved?.ready(restored)
            val pcm = VoiceTempo(clampedRate, clampedPitch).process(restored.pcm, true)
            if (pcm.isNotEmpty()) send(pcm)
            return@dispatchSynthesis
          }
        }
        val pieces = plan ?: readerPieces(app, session, text, model, allowReuseLoaded, trace)
        val usePrefix = prefix != null && (!prefixCancelled.get() || prefixEmitted.get())
        if (prefix != null && !prefixCancelled.get()) prefix.run()
        val tempo = if (usePrefix) runCatching { prefix?.get() }.getOrNull() ?: VoiceTempo(clampedRate, clampedPitch) else VoiceTempo(clampedRate, clampedPitch)
        val tierFast = isFastTier(model)
        val buffered = ArrayList<ShortArray>(3)
        var startAfter = 1
        trace?.mark("split", "chunks=${pieces.size} navigation=$navigation cacheEnabled=${session != null}")
        if (pieces.isEmpty()) {
          if (symbolOnly) {
            packet.noSpeakableContent.set(true)
          } else {
            packet.synthesisFailed.set(true)
          }
          return@dispatchSynthesis
        }
        var previousTail = if (usePrefix && first != null) first.trailing else 0
        var producedAudio = usePrefix && first != null
        var tempoEnded = false
        var rangeCursor = 0
        val startIndex = if (!usePrefix || first == null) 0 else 1
        for (i in startIndex until pieces.size) {
          if (!active()) break
          val piece = pieces[i]
          val pieceTrimmed = piece.text.trim()
          if (pieceTrimmed.isNotEmpty()) {
            val foundAt = text.indexOf(pieceTrimmed, rangeCursor)
            val startPos = if (foundAt >= 0) foundAt else rangeCursor.coerceAtMost(text.length)
            val endPos = (startPos + pieceTrimmed.length).coerceAtMost(text.length)
            if (endPos > startPos) {
              runCatching { callback.onRangeStart(utteranceId, startPos, endPos) }
              rangeCursor = endPos
            }
          }
          trace?.mark("chunk", "index=$i chars=${piece.text.length}")
          val started = SystemClock.elapsedRealtime()
          val cached = session?.let { readerCache.get(it, pieceTrimmed) }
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
          val streamedCount = AtomicInteger(0)
          val streamChunk = cached == null && buffered.isEmpty() &&
            buffering.shouldStreamChunk(i, modelKey, clampedRate, piece.text)
          val clip = cached ?: try {
            remote.synthesizeClip(
              text = pieceTrimmed,
              voiceId = voiceId,
              model = model,
              allowReuseLoaded = allowReuseLoaded,
              streamRate = if (streamChunk) clampedRate else null,
              onStreamPcm = if (streamChunk) { rawPcm ->
                if (active()) {
                  streamedCount.addAndGet(rawPcm.size)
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
              } else null,
              isActive = ::active,
            )?.also { built ->
              if (session != null && pieceTrimmed.isNotEmpty()) {
                readerCache.put(session, pieceTrimmed, built)
              }
            }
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
          val sent = streamedCount.get()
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
          if (!producedAudio) {
            if (symbolOnly) packet.noSpeakableContent.set(true) else packet.synthesisFailed.set(true)
          }
        }
      } catch (e: Throwable) {
        packet.synthesisFailed.set(true)
        trace?.mark("synthesis_error", "type=${e.javaClass.simpleName}")
        if (e !is Exception && e !is OutOfMemoryError && e !is LinkageError) throw e
        LogUtils.e(TAG, e, "AI TTS synthesis error")
      } finally {
        synthesizing.set(false)
        send(END_MARKER)
        releaseWakeLock()
      }
    }
    targetPlayWorker.execute { playPacket(packet) }
  }

  private fun applyEffects(
    pcm: ShortArray,
    eqFilter: SpeechEqualizer.Filter?,
    compFilter: SpeechCompressor.Filter?,
    volume: Float,
  ): ShortArray {
    if (eqFilter == null && compFilter == null) {
      return if (volume == 1f) pcm else applyVolume(pcm, volume)
    }
    val floats = FloatArray(pcm.size) { pcm[it] / 32768f }
    val afterEq = eqFilter?.process(floats) ?: floats
    val afterComp = compFilter?.process(afterEq) ?: afterEq
    return ShortArray(afterComp.size) { i ->
      (afterComp[i] * volume * 32767f).roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
    }
  }

  private fun playWithAudioTrackFallback(
    packet: UtterancePacket,
    startupPcm: ShortArray,
    reachedEnd: Boolean,
    eqGains: IntArray?,
    compSettings: SpeechCompressor.Settings?,
    isCurrent: () -> Boolean,
    trace: AiVoiceTrace?,
  ): Boolean {
    val track = obtainOrCreateTrack(packet.usage)
    if (!isCurrent()) return false
    val eqFilter = eqGains?.let { SpeechEqualizer.Filter(it, AiTtsSynthesizer.SAMPLE_RATE, 1) }
    val compFilter = compSettings?.let { SpeechCompressor.Filter(it, AiTtsSynthesizer.SAMPLE_RATE, 1) }
    trace?.mark("play", "route=AudioTrack bufferFrames=${track.bufferSizeInFrames}")
    var totalFramesWritten = 0L
    val startHead = runCatching { track.playbackHeadPosition.toLong() and 0xFFFFFFFFL }.getOrDefault(0L)
    if (track.playState != AudioTrack.PLAYSTATE_PLAYING) {
      track.play()
    }
    val firstOut = applyEffects(startupPcm, eqFilter, compFilter, packet.volume)
    writeAll(track, firstOut, trace, isCurrent)
    totalFramesWritten += firstOut.size
    if (isCurrent() && firstOut.isNotEmpty()) packet.saved?.submitted()
    var endHit = reachedEnd
    while (!endHit && isCurrent()) {
      val pcm = packet.queue.poll(25L, TimeUnit.MILLISECONDS) ?: continue
      if (pcm === END_MARKER) {
        endHit = true
        break
      }
      if (!isCurrent()) break
      val outputPcm = applyEffects(pcm, eqFilter, compFilter, packet.volume)
      writeAll(track, outputPcm, null, isCurrent)
      totalFramesWritten += outputPcm.size
    }
    if (isCurrent() && totalFramesWritten > 0L) {
      val durationMs = (totalFramesWritten * 1000L) / AiTtsSynthesizer.SAMPLE_RATE
      val drainDeadline = SystemClock.uptimeMillis() + durationMs.coerceAtMost(8_000L) + 400L
      val targetHead = startHead + totalFramesWritten
      while (isCurrent() && SystemClock.uptimeMillis() < drainDeadline) {
        val head = runCatching { track.playbackHeadPosition.toLong() and 0xFFFFFFFFL }.getOrDefault(targetHead)
        if (head >= targetHead) break
        Thread.sleep(15L)
      }
    }
    runCatching {
      track.pause()
      track.flush()
    }
    if (trace != null) runCatching {
      trace.mark("track_writes_end", "head=${track.playbackHeadPosition} written=$totalFramesWritten")
    }
    return isCurrent()
  }

  private fun playPacket(packet: UtterancePacket) {
    val trace = packet.trace
    fun isCurrent() = isPacketCurrent(packet.owner, packet.ownerGen, packet.globalGen)
    if (!isCurrent()) {
      trace?.mark("cancel_before_playback")
      packet.playbackEnded.set(true)
      packet.callback.onDone(packet.utteranceId, false)
      return
    }
    val app = appContext
    if (app != null) acquireWakeLock(app)
    if (packet.owner == OWNER_TALKBACK) {
      mainHandler.removeCallbacks(releaseIdleTrackTask)
    }
    playingPackets[packet.owner] = packet
    activePlayCount.incrementAndGet()
    speaking.set(true)
    var success = true
    var openedStream: LowLatencyAudio.SpeechStream? = null

    try {
      trace?.mark("waiting_for_pcm")
      var firstChunk: ShortArray? = null
      while (isCurrent()) {
        val next = packet.queue.poll(25L, TimeUnit.MILLISECONDS) ?: continue
        if (next === END_MARKER) {
          firstChunk = END_MARKER
          break
        }
        firstChunk = next
        break
      }
      val initialPcm = firstChunk
      if (initialPcm == null || initialPcm === END_MARKER || !isCurrent()) {
        if (isCurrent()) {
          if (shouldTreatEmptyPcmAsSuccess(packet.noSpeakableContent.get(), packet.synthesisFailed.get())) {
            trace?.mark("no_speakable_content")
            packet.callback.onStart(packet.utteranceId)
          } else {
            trace?.mark("no_pcm")
            success = false
          }
        } else {
          success = false
        }
        return
      }

      val prebuffered = ArrayList<ShortArray>(4)
      prebuffered.add(initialPcm)
      var prebufferedSamples = initialPcm.size
      var reachedEnd = false
      val prebufferTarget = AiTtsSynthesizer.SAMPLE_RATE * packet.prebufferTargetMs / 1000
      while (isCurrent() && prebufferedSamples < prebufferTarget) {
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
        while (isCurrent() && prebufferedSamples < prebufferTarget) {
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
      if (!isCurrent()) {
        success = false
        return
      }
      val prefs = app?.let { SharedPreferencesUtils.getSharedPreferences(it) }
      val eqGains = prefs?.let { SpeechEqualizer.inUse(it) }
      val compSettings = prefs?.let { SpeechCompressor.inUse(it) }
      var llStream: LowLatencyAudio.SpeechStream? = null
      val llDone = CountDownLatch(1)
      val llSuccess = AtomicBoolean(false)
      val llStartedAudio = AtomicBoolean(false)
      if (app != null && isLowLatencyEnabled(app)) {
        val attrs = AudioAttributes.Builder()
          .setUsage(packet.usage)
          .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
          .build()
        val player = runCatching { LowLatencyAudio.get(app, attrs) }.getOrNull()
        if (player != null) {
          val streamId = packet.utteranceId ?: "ai-tts-${packet.owner}-${packet.ownerGen}"
          val listener = object : LowLatencyAudio.StreamListener {
            override fun onAudioSubmitted(id: String, uptimeMs: Long) {
              llStartedAudio.set(true)
              packet.saved?.submitted()
              trace?.mark("audio_submitted", "route=mixer", uptimeMs)
            }
            override fun onStarted(id: String) {
              llStartedAudio.set(true)
              trace?.mark("mixer_started")
            }
            override fun onRange(id: String, start: Int, end: Int) {
              packet.callback.onRangeStart(packet.utteranceId, start, end)
            }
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
            player.openStream(streamId, packet.volume, 0f, eqGains, compSettings, listener)
          }.getOrNull()
        }
      }

      if (llStream != null) {
        openedStream = llStream
        activeLowLatencyStreams[packet.owner] = llStream
        trace?.mark("play", "route=mixer")
        if (!isCurrent()) {
          llStream.stop()
          success = false
          return
        }
        llStream.begin(AiTtsSynthesizer.SAMPLE_RATE, AudioFormat.ENCODING_PCM_16BIT, 1)
        llStream.write(shortsToLittleEndianBytes(startupPcm))
        var lastProgress = SystemClock.uptimeMillis()
        var lastQueued = Long.MAX_VALUE
        var mixerFailed = false
        while (!reachedEnd && isCurrent() && llDone.count != 0L) {
          val queued = llStream.queuedMillis()
          if (queued < lastQueued) lastProgress = SystemClock.uptimeMillis()
          lastQueued = queued
          if (queued > 1200L && packet.queue.peek() !== END_MARKER) {
            if (SystemClock.uptimeMillis() - lastProgress > 5000L) {
              trace?.mark("mixer_no_progress")
              mixerFailed = true
              break
            }
            llDone.await(12L, TimeUnit.MILLISECONDS)
            continue
          }
          lastProgress = SystemClock.uptimeMillis()
          val pcm = packet.queue.poll(10L, TimeUnit.MILLISECONDS) ?: continue
          if (pcm === END_MARKER) {
            reachedEnd = true
            break
          }
          if (!isCurrent()) break
          llStream.write(shortsToLittleEndianBytes(pcm))
        }
        if (isCurrent() && !mixerFailed) {
          llStream.end()
          val waitDeadline = SystemClock.uptimeMillis() + 30_000L
          while (isCurrent() && SystemClock.uptimeMillis() < waitDeadline) {
            if (llDone.await(8L, TimeUnit.MILLISECONDS)) break
          }
          if (isCurrent() && !llSuccess.get()) {
            if (llDone.count != 0L) trace?.mark("mixer_timeout")
            mixerFailed = true
          }
        } else if (!isCurrent()) {
          runCatching { llStream.stop() }
          success = false
        }
        if (mixerFailed && isCurrent()) {
          activeLowLatencyStreams.remove(packet.owner, llStream)
          runCatching { llStream.stop() }
          openedStream = null
          trace?.mark("mixer_fallback_audiotrack", "started=${llStartedAudio.get()}")
          success = playWithAudioTrackFallback(
            packet = packet,
            startupPcm = if (!llStartedAudio.get()) startupPcm else ShortArray(0),
            reachedEnd = reachedEnd,
            eqGains = eqGains,
            compSettings = compSettings,
            isCurrent = ::isCurrent,
            trace = trace,
          )
        }
      } else {
        success = playWithAudioTrackFallback(
          packet = packet,
          startupPcm = startupPcm,
          reachedEnd = reachedEnd,
          eqGains = eqGains,
          compSettings = compSettings,
          isCurrent = ::isCurrent,
          trace = trace,
        )
      }
    } catch (e: Exception) {
      trace?.mark("playback_error", "type=${e.javaClass.simpleName}")
      LogUtils.e(TAG, e, "AI TTS playback error")
      success = false
      if (packet.owner == OWNER_TALKBACK) releasePooledTrack()
    } finally {
      openedStream?.let { stream ->
        activeLowLatencyStreams.remove(packet.owner, stream)
        runCatching { stream.stop() }
      }
      playingPackets.remove(packet.owner, packet)
      packet.playbackEnded.set(true)
      val remainingPlays = activePlayCount.decrementAndGet().coerceAtLeast(0)
      if (remainingPlays == 0) {
        speaking.set(false)
        if (packet.owner == OWNER_TALKBACK) scheduleIdleTrackRelease()
      }
      val cancelled = !isCurrent()
      val completed = !cancelled && success && !packet.synthesisFailed.get()
      if (cancelled) {
        trace?.mark("cancelled", "owner=${packet.owner} ownerGen=${packet.ownerGen}")
      } else {
        trace?.mark("output_end", "success=$completed owner=${packet.owner} ownerGen=${packet.ownerGen}")
      }
      releaseWakeLock()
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
    val caller = Thread.currentThread()
    if (caller.isInterrupted) return false
    fun active() = AiVoiceModels.permits(ticket) && !caller.isInterrupted && !cloning.get()
    acquireWakeLock(app)
    return runCatching {
      try {
        wavLock.lockInterruptibly()
      } catch (_: InterruptedException) {
        caller.interrupt()
        return false
      }
      try {
        if (!active()) return false
        val resolvedVoice = AiVoiceRegistry.resolveVoiceId(app, voiceId)
        val ok = client(app).synthesizeToWavFile(
          text = text,
          voiceId = resolvedVoice,
          quality = quality,
          outFile = outFile,
          isActive = ::active,
        )
        if (ok) trace?.mark("wav_ready", "path=${outFile.name}")
        ok
      } finally {
        wavLock.unlock()
      }
    }.onFailure {
      trace?.mark("wav_failed", "type=${it.javaClass.simpleName}")
      LogUtils.e(TAG, it, "Failed to synthesize WAV")
    }.also {
      releaseWakeLock()
    }.getOrDefault(false)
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

internal fun hasSpeakableChars(text: String): Boolean =
  text.any { it.isLetterOrDigit() }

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
