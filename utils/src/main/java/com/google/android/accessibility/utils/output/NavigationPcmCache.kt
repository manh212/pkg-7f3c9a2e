package com.google.android.accessibility.utils.output

import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import android.os.Process
import com.google.android.accessibility.utils.BatteryUsageTracker
import com.google.android.accessibility.utils.PerformanceHintHelper
import com.google.android.accessibility.utils.LatencyExperiments
import com.google.android.accessibility.utils.Performance
import com.google.android.accessibility.utils.Performance.PreparedSpeechWork
import com.google.android.libraries.accessibility.utils.log.LogUtils
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.util.ArrayDeque
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicLongArray

class NavigationPcmCache(context: Context) {
  class PreparationNotifier @JvmOverloads constructor(
    val flags: Int, val generation: Long, val localOnly: Boolean = false,
  ) : SpeechCacheManager.LoadSpeechResultNotifier {
    override fun onFinished(speechInfo: SpeechCachePlayer.SpeechInfo?, success: Boolean?) {}
  }

  private data class Identity(val engine: String, val voice: String, val locale: String,
    val outputRate: Int, val configuration: Long)
  private data class Key(val identity: Identity, val text: String, val pitch: Int, val rate: Int)
  private enum class Work {
    QUEUED, WAITING_FOR_INPUT, WAITING_FOR_ENGINE, NO_VOICE, DIFFERENT_LANGUAGE,
    EXPIRED, SUPERSEDED, QUEUE_FULL, IDENTITY_MISS, TEXT_MISS,
    // Q11f: the failure-cause split for the single `failures` total. `failures` is still
    // counted exactly as before; each cause below is counted alongside it at its own site.
    FAILURE_SYNTH, FAILURE_TIMEOUT, FAILURE_ON_ERROR, FAILURE_OVERSIZE, FAILURE_EXCEPTION,
    ENGINE_STOPPED, INIT_TIMEOUT, SYNTH_TIMEOUT, CAPTURED_WHILE_PENDING,
    MISS_NEVER_REQUESTED, MISS_REQUESTED, BACKGROUND_UNAVAILABLE, INVALID_OUTPUT,
    HIT_WEB_PREDICTION, HIT_CAPTURED, HIT_PREDICTED, STORED_WEB_PREDICTION,
    FLUSH_STALLED, RETRIED_OFFLINE, TIMEOUT_NO_AUDIO, TIMEOUT_PARTIAL, TIMEOUT_RETRY,
    YIELDED_TO_TOUCH, LATE_START, YIELDED_TO_SPEECH
  }

  private class Request(
    val key: Key, val voice: Voice, val params: Bundle,
    val foreground: TextToSpeech, val epoch: Long, val generation: Long,
    val origin: PreparedPcmStore.Origin,
    val queuedAt: Long,
    val retried: Boolean = false,
  ) {
    val id = "nav_pcm_" + nextId.incrementAndGet()
    val bytes = ByteArrayOutputStream()
    var file: File? = null
    var timeout: Runnable? = null
    @Volatile var startedAt = 0L
    @Volatile var firstAudioReceived = false
    var flushed = false
    var lastProgressAt = 0L
    var rate = 0
    var encoding = 0
    var channels = 0
  }

  private val appContext = context.applicationContext
  private val thread = HandlerThread("NavigationPcm").apply { start() }
  private val handler = Handler(thread.looper).apply {
    post {
      PerformanceHintHelper.registerWorkerThread(Process.myTid())
      cleanupOrphanTempFiles()
    }
  }
  private val cache = PreparedPcmStore<Key>(MAX_CACHE_BYTES, MAX_CACHE_ENTRIES)
  private val queue = ArrayDeque<Request>()
  private val epoch = AtomicLong()
  private val configuration = AtomicLong()
  private val hits = AtomicLong()
  private val misses = AtomicLong()
  private val prepared = AtomicLong()
  private val captured = AtomicLong()
  private val cancelled = AtomicLong()
  private val work = AtomicLongArray(Work.entries.size)
  @Volatile private var identity: Identity? = null
  @Volatile private var closed = false
  private class Foreground(val id: String?, val start: Long) {
    @Volatile var lastAudio = -1L
  }
  private val foregroundState = java.util.concurrent.atomic.AtomicReference<Foreground?>()
  private var selectedVoice: Voice? = null
  private var engine: TextToSpeech? = null
  private var engineName: String? = null
  private var ready = false
  @Volatile private var pendingGeneration = Long.MIN_VALUE
  private val latestGeneration = AtomicLong(0L)
  @Volatile private var active: Request? = null
  private val failures = AtomicLong()
  @Volatile private var waitingForRelease = false
  private var consecutiveTimeouts = 0
  private var disabledUntil = 0L
  private var timeoutResets = 0

  private fun resetAfterTimeout() {
    queue.clear()
    resetBackgroundEngine(timeoutBackoffMs(timeoutResets))
    timeoutResets = (timeoutResets + 1).coerceAtMost(4)
  }
  private var engineGeneration = 0L
  private var initTimeout: Runnable? = null
  private val pump = Runnable { startNext() }

  private fun cleanupOrphanTempFiles() {
    val cutoffMs = System.currentTimeMillis() - ORPHAN_TEMP_FILE_AGE_MS
    runCatching {
      appContext.cacheDir.listFiles { _, name ->
        name.startsWith("nav-pcm-") && name.endsWith(".wav")
      }?.forEach { file ->
        if (file.lastModified() < cutoffMs) file.delete()
      }
    }
  }

  private fun resetBackgroundEngine(backoffMs: Long) {
    initTimeout?.let { handler.removeCallbacks(it) }
    initTimeout = null
    ready = false
    engineGeneration++
    runCatching { engine?.stop() }
    runCatching { engine?.shutdown() }
    engine = null
    engineName = null
    consecutiveTimeouts = 0
    if (backoffMs > 0L) {
      disabledUntil = SystemClock.uptimeMillis() + backoffMs
    }
  }

  /**
   * Hashes of keys ever queued for preparation, so a TEXT_MISS can say whether its text was
   * ever prepared. Q11a. Keyed by [Key.hashCode] (identity + text + pitch + rate), which is
   * what [find] recomputes for the lookup, so the two agree. Cleared whenever the store is
   * cleared (identity change, [invalidate], [shutdown], [resetStatistics]) and when it
   * reaches [MAX_EVER_QUEUED_KEYS], so it stays bounded. A concurrent set: [prepare] writes
   * it on the handler thread while [find] reads it on the speaking thread. Diagnostics only.
   */
  private val everQueuedKeys = ConcurrentHashMap.newKeySet<Int>()

  @JvmOverloads
  fun prepare(
    foreground: TextToSpeech, engineName: String, text: CharSequence,
    locale: Locale, params: Bundle, outputRate: Int, generation: Long, localOnly: Boolean = false,
  ) {
    if (closed || !LatencyExperiments.preparePcm() || text.isEmpty() || text.length > 1200
      || isMaskedSensitiveText(text)) {
      // Q11d: only the too-long text is a counted drop. The same early return also covers
      // closed / feature-off / empty, which are not counted: an empty text is not a
      // preparation that could ever have hit, and a disabled feature prepares nothing.
      if (text.length > 1200 && !closed && LatencyExperiments.preparePcm()) {
        Performance.getInstance().onPreparedSpeechWork(PreparedSpeechWork.PREPARE_DROP_TEXT_TOO_LONG)
      }
      return
    }
    advanceGeneration(generation)
    if (text.length > MAX_PREFETCH_TEXT_CHARS || generation < latestGeneration.get()) return
    val requestedEpoch = epoch.get()
    val requestedConfiguration = configuration.get()
    val spoken = text.toString()
    val parameters = Bundle(params)
    val queuedAt = SystemClock.uptimeMillis()
    handler.post {
      // Q11d: the guard below used to return silently for every cause. Split it so each
      // drop is counted once, by its first matching cause: a closed cache or a disabled
      // feature is never counted; a passed generation beats an epoch mismatch.
      if (closed || !LatencyExperiments.preparePcm()) return@post
      if (SystemClock.uptimeMillis() < disabledUntil) {
        note(Work.BACKGROUND_UNAVAILABLE)
        return@post
      }
      if (generation < latestGeneration.get() || generation < pendingGeneration) {
        Performance.getInstance().onPreparedSpeechWork(PreparedSpeechWork.PREPARE_DROP_STALE_GENERATION)
        return@post
      }
      if (requestedEpoch != epoch.get() || requestedConfiguration != configuration.get()) {
        Performance.getInstance().onPreparedSpeechWork(PreparedSpeechWork.PREPARE_DROP_EPOCH)
        return@post
      }
      fun duplicate(request: Request): Boolean =
        request.foreground === foreground && request.generation == generation &&
          request.epoch == requestedEpoch && request.key.identity.configuration == requestedConfiguration &&
          request.key.identity.engine == engineName && request.key.identity.locale == locale.toLanguageTag() &&
          request.key.identity.outputRate == outputRate && request.key.text == spoken &&
          request.key.pitch == parameters.getInt("pitch", 100) &&
          request.key.rate == parameters.getInt("rate", 100)
      if (active?.let { duplicate(it) } == true || queue.any { duplicate(it) }) {
        Performance.getInstance().onPreparedSpeechWork(PreparedSpeechWork.PREPARE_DROP_DEDUP)
        return@post
      }
      val voice = try { foreground.voice } catch (failure: RuntimeException) { null }
      if (voice == null || !canPrepareVoice(voice, localOnly)) {
        note(Work.NO_VOICE)
        return@post
      }
      if (voice.locale.language != locale.language) {
        note(Work.DIFFERENT_LANGUAGE)
        return@post
      }
      if (requestedConfiguration != configuration.get() || requestedEpoch != epoch.get()) {
        // Q11d: the second epoch/configuration guard site — same counter as the first.
        Performance.getInstance().onPreparedSpeechWork(PreparedSpeechWork.PREPARE_DROP_EPOCH)
        return@post
      }
      if (generation < latestGeneration.get()) return@post
      val current = Identity(engineName, voice.name, locale.toLanguageTag(), outputRate, requestedConfiguration)
      synchronized(this) {
        if (closed || requestedConfiguration != configuration.get()
          || generation < latestGeneration.get()) return@post
        if (identity != current) {
          cache.clear()
          everQueuedKeys.clear()
          identity = current
        }
      }
      val key = Key(current, spoken, parameters.getInt("pitch", 100), parameters.getInt("rate", 100))
      if (generation < latestGeneration.get()) return@post
      discardSuperseded(generation)
      if (cache.contains(key) || active?.key == key || queue.any { it.key == key }) {
        Performance.getInstance().onPreparedSpeechWork(PreparedSpeechWork.PREPARE_DROP_DEDUP)
        return@post
      }
      if (queue.size >= MAX_QUEUE_SIZE) {
        note(Work.QUEUE_FULL)
        return@post
      }
      val origin = if (localOnly) PreparedPcmStore.Origin.WEB else PreparedPcmStore.Origin.PREDICTED
      queue.addLast(Request(key, voice, parameters, foreground, requestedEpoch, generation, origin, queuedAt))
      // Q11a: remember that this key was queued, so a later TEXT_MISS can say whether
      // its text was ever prepared. Bounded by MAX_EVER_QUEUED_KEYS (see everQueuedKeys).
      if (everQueuedKeys.size >= MAX_EVER_QUEUED_KEYS) everQueuedKeys.clear()
      everQueuedKeys.add(key.hashCode())
      BatteryUsageTracker.onPcmPrefetch()
      note(Work.QUEUED)
      schedule(0)
    }
  }

  /**
   * Looks up prepared PCM for [text]. [chunkIndex] is the chunk of the fragment being
   * spoken (0 for a single-chunk utterance), threaded from
   * FailoverTextToSpeech.speakInChunks so a TEXT_MISS can say which chunk missed. The
   * fragment index is NOT threaded: it is known only in
   * SpeechControllerImpl.processNextFragmentInternal and reaching here would need changing
   * the public FailoverTextToSpeech.speak() signatures, so the fragment slice is sized
   * instead by the FRAGMENTS_PREPARED / FRAGMENTS_SPOKEN counters (Q11b).
   */
  @JvmOverloads
  fun find(
    text: CharSequence, engineName: String, locale: Locale?, params: Bundle, outputRate: Int,
    chunkIndex: Int, voiceName: String? = null,
  ): FloatArray? {
    if (!LatencyExperiments.preparePcm() || closed) return null
    val current = identity
    if (current == null || current.engine != engineName ||
      (voiceName != null && current.voice != voiceName) ||
      current.outputRate != outputRate || current.configuration != configuration.get() ||
      current.locale != locale?.toLanguageTag()) {
      misses.incrementAndGet()
      note(Work.IDENTITY_MISS)
      return null
    }
    val key = Key(current, text.toString(), params.getInt("pitch", 100), params.getInt("rate", 100))
    val result = cache.lookup(key)
    if (result == null) {
      misses.incrementAndGet()
      note(if (everQueuedKeys.contains(key.hashCode())) Work.MISS_REQUESTED
           else Work.MISS_NEVER_REQUESTED)
      note(Work.TEXT_MISS)
      // Q11a: classify the miss without logging raw text. The hash is diagnostics-only
      // (String.hashCode, not crypto). everQueued splits the miss into "never prepared"
      // (false) vs "prepared then dropped / expired / evicted / stale" (true); a
      // prepared-but-different text — the transform bucket — shows up as everQueued
      // false for the spoken text while its prepared twin was queued under another hash.
      LogUtils.d(TAG,
        "NavigationPcmCache TEXT_MISS textHash=%d pitch=%d rate=%d chunk=%d everQueued=%s",
        text.toString().hashCode(), params.getInt("pitch", 100), params.getInt("rate", 100),
        chunkIndex, everQueuedKeys.contains(key.hashCode()))
    } else {
      hits.incrementAndGet()
      note(when (result.origin) {
        PreparedPcmStore.Origin.WEB -> Work.HIT_WEB_PREDICTION
        PreparedPcmStore.Origin.CAPTURED -> Work.HIT_CAPTURED
        PreparedPcmStore.Origin.PREDICTED -> Work.HIT_PREDICTED
      })
      BatteryUsageTracker.onPcmPrefetchHit()
    }
    return result?.samples
  }

  fun advanceGeneration(generation: Long) {
    if (closed || generation <= latestGeneration.getAndAccumulate(generation, ::maxOf)) return
    handler.post {
      if (!closed) discardSuperseded(latestGeneration.get())
    }
  }

  private fun discardSuperseded(generation: Long) {
    if (generation <= pendingGeneration) return
    pendingGeneration = generation
    val iterator = queue.iterator()
    while (iterator.hasNext()) {
      if (iterator.next().generation < generation) {
        iterator.remove()
        note(Work.SUPERSEDED)
        BatteryUsageTracker.onPcmPrefetchWasted("superseded")
      }
    }
    val running = active
    if (running != null && running.generation < generation) {
      note(Work.SUPERSEDED)
      cancelActiveRequest()
    }
    if (queue.isEmpty()) handler.removeCallbacks(pump)
    else schedule(INPUT_QUIET_MS)
  }

  fun captureConfiguration(): Long = configuration.get()

  fun onInput() {
    if (closed) return
    val contact = LatencyExperiments.preparationInputIsActive(0)
    if (waitingForRelease && !contact) {
      waitingForRelease = false
      resumePreparation()
    }
    val running = active ?: return
    if (latestGeneration.get() > pendingGeneration) {
      handler.post { if (!closed) discardSuperseded(latestGeneration.get()) }
      return
    }
    if (!contact || running.firstAudioReceived || running.voice.isNetworkConnectionRequired ||
      running.startedAt == 0L ||
      SystemClock.uptimeMillis() - running.startedAt < FOREGROUND_SPEECH_QUIET_MS) return
    handler.post {
      if (closed || active !== running || running.firstAudioReceived ||
        !LatencyExperiments.preparationInputIsActive(0)) return@post
      note(Work.YIELDED_TO_TOUCH)
      cancelActiveRequest()
      if (queue.isNotEmpty()) schedule(INPUT_QUIET_MS)
    }
  }

  /**
   * Passively stores already-resampled stereo float PCM produced by foreground TTS playback,
   * avoiding duplicate synthesis when the user swipes back or revisits a recently spoken item.
   */
  @JvmOverloads
  fun putCaptured(
    text: CharSequence,
    engineName: String,
    locale: Locale?,
    params: Bundle,
    outputRate: Int,
    stereo: FloatArray,
    voiceName: String? = null,
    captureConfig: Long = configuration.get(),
  ): Boolean {
    if (closed || captureConfig != configuration.get() || !LatencyExperiments.preparePcm()
      || text.isEmpty() || text.length > MAX_PASSIVE_CAPTURE_TEXT_CHARS
      || locale == null || stereo.isEmpty() || isMaskedSensitiveText(text)) {
      return false
    }
    if (stereo.size.toLong() * 4 > MAX_CACHE_BYTES || !stereo.any { it != 0f }) {
      return false
    }
    val config = captureConfig
    val localeTag = locale.toLanguageTag()
    val current = synchronized(this) {
      if (closed || config != configuration.get()) return false
      identity ?: run {
        if (voiceName.isNullOrEmpty()) return false
        Identity(engineName, voiceName, localeTag, outputRate, config).also { identity = it }
      }
    }
    if (current.engine != engineName || (voiceName != null && current.voice != voiceName) ||
      current.outputRate != outputRate || current.configuration != config ||
      current.locale != localeTag) return false
    val key = Key(current, text.toString(), params.getInt("pitch", 100), params.getInt("rate", 100))
    if (cache.contains(key)) return false
    if (config != configuration.get()) return false
    if (!cache.put(key, stereo, PreparedPcmStore.Origin.CAPTURED)) return false
    if (everQueuedKeys.size >= MAX_EVER_QUEUED_KEYS) everQueuedKeys.clear()
    everQueuedKeys.add(key.hashCode())
    captured.incrementAndGet()
    val running = active
    if (running != null && running.key == key) {
      handler.post {
        if (!closed && active === running && cache.contains(key)) {
          note(Work.CAPTURED_WHILE_PENDING)
          cancelActiveRequest()
          schedule(0)
        }
      }
    }
    return true
  }

  fun onForegroundSpeech(id: String?) {
    val speech = Foreground(id, SystemClock.uptimeMillis())
    foregroundState.set(speech)
    val running = active ?: return
    if (closed || running.firstAudioReceived || running.voice.isNetworkConnectionRequired) return
    handler.postAtTime({
      if (closed || active !== running || foregroundState.get() !== speech
          || speech.lastAudio >= 0L) return@postAtTime
      if (!yieldSpeculation(running.firstAudioReceived, running.voice.isNetworkConnectionRequired,
          running.startedAt, SystemClock.uptimeMillis())) return@postAtTime
      note(Work.YIELDED_TO_SPEECH)
      cancelActiveRequest()
      if (queue.isNotEmpty()) schedule(maxOf(INPUT_QUIET_MS, foregroundWait(SystemClock.uptimeMillis())))
    }, running.startedAt + SPECULATION_GRACE_MS)
  }

  fun pendingFlush(foreground: TextToSpeech): String? =
    active?.takeIf { it.foreground === foreground && !it.voice.isNetworkConnectionRequired }?.id

  fun onForegroundFlush(id: String?) {
    if (closed || id == null) return
    handler.post {
      val request = active?.takeIf { it.id == id } ?: return@post
      if (closed || request.flushed) return@post
      request.flushed = true
      request.lastProgressAt = SystemClock.uptimeMillis()
      armTimeout(request)
    }
  }

  fun onForegroundAudio(id: String) {
    val current = foregroundState.get() ?: return
    if (current.id != id) return
    val first = current.lastAudio < 0L
    current.lastAudio = SystemClock.uptimeMillis()
    if (first) resumePreparation()
  }

  fun onForegroundFinished(id: String?) {
    val current = foregroundState.get() ?: return
    if (current.id == id && foregroundState.compareAndSet(current, null)) resumePreparation()
  }

  private fun resumePreparation() {
    if (!closed) handler.post {
      if (!closed && active == null && queue.isNotEmpty()) schedule(foregroundWait(SystemClock.uptimeMillis()))
    }
  }

  internal fun foregroundWait(now: Long): Long {
    val current = foregroundState.get() ?: return 0L
    return foregroundDelay(now, current.start, current.lastAudio)
  }

  private fun shouldYield(): Boolean =
    LatencyExperiments.preparationInputIsActive(INPUT_QUIET_MS) || foregroundWait(SystemClock.uptimeMillis()) > 0

  private fun cancelActiveRequest() {
    val request = active ?: return
    active = null
    cancelled.incrementAndGet()
    BatteryUsageTracker.onPcmPrefetchWasted("cancelled")
    runCatching { engine?.stop() }
    request.timeout?.let { handler.removeCallbacks(it) }
    request.file?.delete()
  }

  private fun cancelPreparation() {
    if (closed) return
    epoch.incrementAndGet()
    handler.post {
      queue.clear()
      handler.removeCallbacks(pump)
      cancelActiveRequest()
    }
  }

  @Synchronized fun invalidate() {
    configuration.incrementAndGet()
    identity = null
    cache.clear()
    everQueuedKeys.clear()
    cancelPreparation()
  }

  @Synchronized fun shutdown() {
    if (closed) return
    closed = true
    epoch.incrementAndGet()
    cache.clear()
    everQueuedKeys.clear()
    handler.post {
      handler.removeCallbacks(pump)
      initTimeout?.let { handler.removeCallbacks(it) }
      initTimeout = null
      active?.timeout?.let { handler.removeCallbacks(it) }
      active?.file?.delete()
      active = null
      queue.clear()
      runCatching { engine?.stop() }
      runCatching { engine?.shutdown() }
      engine = null
      thread.quitSafely()
    }
  }

  fun resetStatistics() {
    hits.set(0)
    misses.set(0)
    prepared.set(0)
    captured.set(0)
    cancelled.set(0)
    failures.set(0)
    everQueuedKeys.clear()
    Work.entries.forEach { work.set(it.ordinal, 0) }
  }

  fun summary(): String =
    "Navigation PCM cache: hits=${hits.get()}, misses=${misses.get()}, " +
      "prepared=${prepared.get()}, captured=${captured.get()}, cancelled=${cancelled.get()}, failures=${failures.get()}, bytes=${cache.byteCount()}\n" +
      "Navigation PCM work: " + Work.entries.joinToString { "${it.name}=${work.get(it.ordinal)}" }

  private fun note(reason: Work) {
    work.incrementAndGet(reason.ordinal)
  }

  private fun schedule(delay: Long) {
    if (closed || active != null) return
    handler.removeCallbacks(pump)
    handler.postDelayed(pump, delay)
  }

  private fun startNext() {
    if (closed || active != null || !LatencyExperiments.preparePcm()) return
    if (SystemClock.uptimeMillis() < disabledUntil) { queue.clear(); return }
    discardSuperseded(latestGeneration.get())
    val now = SystemClock.uptimeMillis()
    while (queue.isNotEmpty()) {
      val head = queue.peekFirst() ?: break
      if (!validPending(head.epoch, epoch.get(), now - head.queuedAt)) {
        queue.removeFirst()
        note(Work.EXPIRED)
        BatteryUsageTracker.onPcmPrefetchWasted("expired")
      } else if (cache.contains(head.key)) {
        queue.removeFirst()
        note(Work.CAPTURED_WHILE_PENDING)
      } else break
    }
    waitingForRelease = false
    val request = queue.peekFirst() ?: return
    if (shouldYield()) {
      note(Work.WAITING_FOR_INPUT)
      val fgRemaining = foregroundWait(now)
      waitingForRelease = LatencyExperiments.preparationInputIsActive(0)
      val baseDelay = if (waitingForRelease) RETRY_TOUCH_MS else RETRY_MS
      schedule(maxOf(baseDelay, fgRemaining))
      return
    }
    if (engine == null || engineName != request.key.identity.engine) {
      initTimeout?.let { handler.removeCallbacks(it) }
      initTimeout = null
      runCatching { engine?.shutdown() }
      ready = false
      selectedVoice = null
      consecutiveTimeouts = 0
      engineName = request.key.identity.engine
      val generation = ++engineGeneration
      val watchdog = Runnable {
        if (!closed && generation == engineGeneration && !ready) {
          failures.incrementAndGet()
          note(Work.FAILURE_TIMEOUT)
          note(Work.INIT_TIMEOUT)
          resetAfterTimeout()
        }
      }
      initTimeout = watchdog
      handler.postDelayed(watchdog, ENGINE_INIT_TIMEOUT_MS)
      engine = TextToSpeech(appContext, { status ->
        handler.post {
          if (closed || generation != engineGeneration) return@post
          initTimeout?.let { handler.removeCallbacks(it) }
          initTimeout = null
          ready = status == TextToSpeech.SUCCESS
          if (ready) {
            engine?.setOnUtteranceProgressListener(listener)
            schedule(0)
          } else {
            failures.incrementAndGet()
            note(Work.FAILURE_SYNTH)
            queue.clear()
            resetBackgroundEngine(30_000L)
          }
        }
      }, engineName)
      engine?.setOnUtteranceProgressListener(listener)
      return
    }
    if (!ready) return
    if (shouldYield()) {
      schedule(RETRY_MS)
      return
    }
    queue.removeFirst()
    if (selectedVoice != request.voice &&
      runCatching { engine?.setVoice(request.voice) }.getOrNull() != TextToSpeech.SUCCESS) {
      selectedVoice = null
      note(Work.FAILURE_SYNTH)
      failures.incrementAndGet()
      schedule(0)
      return
    }
    selectedVoice = request.voice
    val file = try { File.createTempFile("nav-pcm-", ".wav", appContext.cacheDir) }
      catch (failure: java.io.IOException) { schedule(0); return }
    request.file = file
    active = request
    if (closed || request.epoch != epoch.get() || request.generation < latestGeneration.get()) {
      active = null
      request.file?.delete()
      request.file = null
      if (!closed) {
        note(Work.EXPIRED)
        schedule(0)
      }
      return
    }
    if (shouldYield()) {
      active = null
      request.file?.delete()
      request.file = null
      queue.addFirst(request)
      schedule(RETRY_MS)
      return
    }
    val params = Bundle(request.params).apply {
      putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, 1f)
    }
    request.startedAt = SystemClock.uptimeMillis()
    val result = try {
      engine?.synthesizeToFile(request.key.text, params, file, request.id)
    } catch (failure: RuntimeException) {
      finish(request.id, false, Work.FAILURE_EXCEPTION)
      return
    }
    if (result != TextToSpeech.SUCCESS) {
      finish(request.id, false, Work.FAILURE_SYNTH)
    } else {
      request.timeout = Runnable {
        if (active === request) {
          val now = SystemClock.uptimeMillis()
          if (deadline(request) > now) {
            armTimeout(request)
            return@Runnable
          }
          runCatching { engine?.stop() }
          if (request.generation < latestGeneration.get() || request.epoch != epoch.get()) {
            finish(request.id, false, Work.SUPERSEDED)
            return@Runnable
          }
          if (request.flushed && now - request.lastProgressAt >= FLUSH_GRACE_MS) {
            finish(request.id, false, Work.FLUSH_STALLED)
            return@Runnable
          }
          note(Work.SYNTH_TIMEOUT)
          note(if (request.firstAudioReceived) Work.TIMEOUT_PARTIAL else Work.TIMEOUT_NO_AUDIO)
          if (request.retried) note(Work.TIMEOUT_RETRY)
          BatteryUsageTracker.onPcmPrefetchWasted("timeout")
          finish(request.id, false, Work.FAILURE_TIMEOUT)
        }
      }
      armTimeout(request)
    }
  }

  private val listener = object : UtteranceProgressListener() {
    override fun onStart(utteranceId: String?) {}
    override fun onBeginSynthesis(id: String, rate: Int, encoding: Int, channels: Int) {
      handler.post {
        active?.takeIf { it.id == id }?.let {
          it.rate = rate; it.encoding = encoding; it.channels = channels
        }
      }
    }
    override fun onAudioAvailable(id: String, audio: ByteArray) {
      if (audio.isEmpty()) return
      handler.post {
        active?.takeIf { it.id == id && it.epoch == epoch.get() }?.let {
          if (it.bytes.size() + audio.size <= 2_000_000) {
            it.bytes.write(audio)
            it.firstAudioReceived = true
            it.lastProgressAt = SystemClock.uptimeMillis()
          } else {
            runCatching { engine?.stop() }
            finish(id, false, Work.FAILURE_OVERSIZE)
          }
        }
      }
    }
    override fun onStop(id: String, interrupted: Boolean) {
      handler.post { finish(id, false, Work.ENGINE_STOPPED) }
    }
    override fun onDone(id: String) { handler.post { finish(id, true) } }
    override fun onError(id: String) { handler.post { finish(id, false, Work.FAILURE_ON_ERROR) } }
  }

  private fun deadline(request: Request): Long =
    synthesisDeadline(request.queuedAt, request.startedAt, request.key.text.length,
      request.voice.isNetworkConnectionRequired, request.firstAudioReceived,
      request.flushed, request.lastProgressAt)

  private fun armTimeout(request: Request) {
    val timeout = request.timeout ?: return
    handler.removeCallbacks(timeout)
    handler.postAtTime(timeout, maxOf(SystemClock.uptimeMillis(), deadline(request)))
  }

  private fun finish(id: String, success: Boolean, failureCause: Work? = null) {
    val request = active?.takeIf { it.id == id } ?: return
    active = null
    request.timeout?.let { handler.removeCallbacks(it) }
    // Q11f: the `failures` total is counted exactly as before; the cause is counted
    // alongside it. Every current false path passes its cause; null is only the
    // default for a future caller.
    if (failureCause == Work.ENGINE_STOPPED || failureCause == Work.SUPERSEDED ||
      failureCause == Work.FLUSH_STALLED) {
      note(requireNotNull(failureCause))
      cancelled.incrementAndGet()
      consecutiveTimeouts = 0
      BatteryUsageTracker.onPcmPrefetchWasted("cancelled")
      request.file?.delete()
      if (!closed && failureCause != Work.SUPERSEDED && queue.size < MAX_QUEUE_SIZE &&
        request.key.identity == identity && request.key.identity.configuration == configuration.get() &&
        canRetryInterrupted(request.retried, request.voice.isNetworkConnectionRequired,
          request.generation, latestGeneration.get(), request.epoch, epoch.get(),
          SystemClock.uptimeMillis() - request.queuedAt) && !cache.contains(request.key)) {
        queue.addFirst(Request(request.key, request.voice, request.params, request.foreground,
          request.epoch, request.generation, request.origin, request.queuedAt, retried = true))
        note(Work.RETRIED_OFFLINE)
      }
      if (!closed) schedule(INPUT_QUIET_MS)
      return
    }
    if (!success) {
      failures.incrementAndGet()
      failureCause?.let { note(it) }
      if (failureCause == Work.FAILURE_TIMEOUT && !request.firstAudioReceived) {
        disabledUntil = maxOf(disabledUntil, SystemClock.uptimeMillis() + FOREGROUND_SPEECH_QUIET_MS)
      }
      if (failureCause == Work.FAILURE_TIMEOUT && !request.firstAudioReceived &&
        !request.voice.isNetworkConnectionRequired &&
        request.startedAt - request.queuedAt > MAX_PENDING_AGE_MS / 2) {
        note(Work.LATE_START)
      } else if (failureCause == Work.FAILURE_TIMEOUT) {
        consecutiveTimeouts++
        if (consecutiveTimeouts >= MAX_CONSECUTIVE_TIMEOUTS) {
          LogUtils.w(TAG, "Background TTS timed out %d times in a row; rebinding engine", consecutiveTimeouts)
          resetAfterTimeout()
        }
      }
    } else {
      consecutiveTimeouts = 0
      timeoutResets = 0
    }
    try {
      var stored = false
      if (success && request.epoch == epoch.get() && !closed &&
        SpatialSoundPlayer.isSupportedFormat(request.rate, request.channels) &&
        AudioDecoder.isSupportedEncoding(request.encoding)) {
        val decoded = AudioDecoder.FloatList()
        AudioDecoder.toFloats(ByteBuffer.wrap(request.bytes.toByteArray()), request.encoding, decoded)
        val samples = decoded.toArray()
        val duration = samples.size.toLong() * 1000 / request.channels / request.rate
        if (duration <= 6000 && samples.any { it != 0f }) {
          val resampler = SincResampler(request.rate, request.key.identity.outputRate, request.channels)
          val converted = resampler.process(samples) + resampler.flush()
          val stereo = LowLatencyAudio.toStereo(converted, request.channels)
          val size = stereo.size * 4
          if (size <= MAX_CACHE_BYTES && request.epoch == epoch.get()) {
            if (request.key.identity.configuration == configuration.get() &&
              cache.put(request.key, stereo, request.origin)) {
              if (request.origin == PreparedPcmStore.Origin.WEB) note(Work.STORED_WEB_PREDICTION)
              stored = true
              prepared.incrementAndGet()
            }
          }
        }
      }
      if (success && !stored && !closed && request.epoch == epoch.get() &&
          request.key.identity.configuration == configuration.get()) note(Work.INVALID_OUTPUT)
    } catch (failure: RuntimeException) {
      // Q11f: decoding / resampling threw after a successful synthesis.
      failures.incrementAndGet()
      note(Work.FAILURE_EXCEPTION)
    } finally {
      request.file?.delete()
      schedule(0)
    }
  }

  companion object {
    internal fun canPrepareVoice(voice: Voice, localOnly: Boolean): Boolean =
      !localOnly || !voice.isNetworkConnectionRequired

    private const val TAG = "NavigationPcmCache"
    private val nextId = AtomicLong()
    private const val MAX_CACHE_BYTES = 32 * 1024 * 1024
    private const val MAX_CACHE_ENTRIES = 192
    private const val MAX_QUEUE_SIZE = 4
    const val MAX_PASSIVE_CAPTURE_TEXT_CHARS = 640
    // Q11a: bound for everQueuedKeys (see the field). Cleared on identity change and
    // when it reaches this size, so a long session cannot grow it without limit.
    private const val MAX_EVER_QUEUED_KEYS = 8192
    internal fun validPending(epoch: Long, activeEpoch: Long, age: Long): Boolean =
      epoch == activeEpoch && age in 0L..MAX_PENDING_AGE_MS

    internal fun canRetryInterrupted(
      retried: Boolean, network: Boolean, generation: Long, current: Long,
      epoch: Long, activeEpoch: Long, age: Long,
    ): Boolean = !retried && !network && generation == current && validPending(epoch, activeEpoch, age)

    private const val FLUSH_GRACE_MS = 120L
    private const val MAX_PENDING_AGE_MS = 1_200L
    /** Maximum utterance length eligible for background PCM prefetch. */
    const val MAX_PREFETCH_TEXT_CHARS = 320
    // Khởi chạy tổng hợp PCM nền sớm hơn ngay sau khi dừng ngón tay để giảm WAITING_FOR_INPUT
    // và tăng tỷ lệ trúng cache PCM (rút ngắn COMPOSED -> FIRST_PCM về ~2-5 ms khi trúng cache).
    private const val INPUT_QUIET_MS = 4L
    private const val RETRY_MS = 2L
    private const val RETRY_TOUCH_MS = 32L

    // Khôi phục ngưỡng timeout theo hợp đồng kiểm thử NavigationPcmCacheTest (2s + 2ms/ký tự, tối
    // đa 4s) để giảm FAILURE_TIMEOUT trên các tin nhắn tiếng Việt dài.
    private const val BASE_SYNTHESIS_TIMEOUT_MS = 2_000L
    private const val SYNTHESIS_TIMEOUT_PER_CHAR_MS = 2L
    private const val MAX_SYNTHESIS_TIMEOUT_MS = 4_000L
    private const val STREAMING_PROGRESS_TIMEOUT_MS = 2_000L
    private const val MAX_TOTAL_SYNTHESIS_MS = 6_000L
    private const val SPECULATION_GRACE_MS = 48L

    internal fun yieldSpeculation(hasPcm: Boolean, network: Boolean, started: Long, now: Long): Boolean =
      !hasPcm && !network && started > 0L && now - started >= SPECULATION_GRACE_MS

    internal fun foregroundDelay(now: Long, start: Long, lastAudio: Long): Long {
      val limit = start + FOREGROUND_SPEECH_QUIET_MS
      val ready = if (lastAudio < start) limit else minOf(limit, maxOf(start + 40L, lastAudio + 16L))
      return (ready - now).coerceIn(0L, FOREGROUND_SPEECH_QUIET_MS)
    }

    internal fun synthesisDeadline(
      queued: Long, started: Long, length: Int, network: Boolean, hasAudio: Boolean,
      flushed: Boolean, progress: Long,
    ): Long {
      val cap = started + MAX_TOTAL_SYNTHESIS_MS
      if (flushed) return minOf(cap, progress + FLUSH_GRACE_MS)
      val initial = started + synthesisTimeoutMs(length)
      if (hasAudio) return minOf(cap, maxOf(initial, progress + STREAMING_PROGRESS_TIMEOUT_MS))
      return if (network) initial else minOf(initial, maxOf(queued + MAX_PENDING_AGE_MS, started + FLUSH_GRACE_MS))
    }
    internal const val FOREGROUND_SPEECH_QUIET_MS = 250L
    private const val ENGINE_INIT_TIMEOUT_MS = 5_000L
    internal const val MAX_CONSECUTIVE_TIMEOUTS = 2
    internal fun timeoutBackoffMs(previousResets: Int): Long =
      (5_000L shl previousResets.coerceIn(0, 4)).coerceAtMost(60_000L)
    private const val ORPHAN_TEMP_FILE_AGE_MS = 10_000L

    internal fun isMaskedSensitiveText(text: CharSequence): Boolean {
      var sawMask = false
      for (i in 0 until text.length) {
        val c = text[i]
        if (c == '\u2022' || c == '*' || c == '\u25CF') {
          sawMask = true
        } else if (!c.isWhitespace()) {
          return false
        }
      }
      return sawMask
    }

    fun synthesisTimeoutMs(textLength: Int): Long =
      minOf(
        MAX_SYNTHESIS_TIMEOUT_MS,
        BASE_SYNTHESIS_TIMEOUT_MS +
          SYNTHESIS_TIMEOUT_PER_CHAR_MS * textLength.coerceAtLeast(0)
      )
  }
}

