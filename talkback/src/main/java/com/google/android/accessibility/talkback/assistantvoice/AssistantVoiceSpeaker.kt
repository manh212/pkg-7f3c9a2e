package com.google.android.accessibility.talkback.assistantvoice

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.atomic.AtomicLong

class AssistantVoiceSpeaker private constructor(context: Context) {
  private val appContext = context.applicationContext
  private val models = AssistantVoiceModels.get(appContext)
  private val synthesizer = KokoroSynthesizer(appContext)
  private val audioManager = appContext.getSystemService(AudioManager::class.java)
  private val main = Handler(Looper.getMainLooper())

  private val synthExecutor =
    Executors.newSingleThreadExecutor { Thread(it, "assistant-voice-synth").apply { isDaemon = true } }
  private val playExecutor =
    Executors.newSingleThreadExecutor { Thread(it, "assistant-voice-play").apply { isDaemon = true } }

  private val generation = AtomicLong(0L)
  @Volatile private var activeOwner: String? = null
  @Volatile private var activeTrack: AudioTrack? = null

  private val shortCache =
    object : LruCache<String, ShortArray>(MAX_CACHE_BYTES) {
      override fun sizeOf(key: String, value: ShortArray): Int = value.size * 2
    }

  private val idleUnloadRunnable = Runnable { synthesizer.close() }

  fun isAvailable(): Boolean = AssistantVoicePrefs.isEnabled(appContext) && models.isInstalled()

  private fun isInActiveCall(): Boolean {
    val mode = audioManager?.mode ?: return false
    return mode == AudioManager.MODE_IN_CALL ||
      mode == AudioManager.MODE_IN_COMMUNICATION ||
      mode == AudioManager.MODE_RINGTONE
  }

  fun warmUp() {
    if (!isAvailable()) return
    cancelIdleUnload()
    synthExecutor.execute {
      if (isAvailable()) {
        if (synthesizer.ensureLoaded(models)) {
          synthesizer.warmUpInference()
        }
        scheduleIdleUnload()
      }
    }
  }

  /**
   * Pre-synthesizes upcoming phrases into the in-memory PCM cache when the synth thread is idle.
   * Immediately yields if a real [speak] or [stop] call arrives.
   */
  fun prefetch(vararg texts: String) {
    if (!isAvailable() || isInActiveCall() || texts.isEmpty()) return
    val snapshotGen = generation.get()
    val chunks =
      texts
        .asSequence()
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .flatMap { KokoroPhonemes.splitForFastPlayback(it).asSequence() }
        .filter { it.length <= MAX_CACHE_CHARS }
        .distinct()
        .toList()
    if (chunks.isEmpty()) return
    cancelIdleUnload()
    synthExecutor.execute {
      if (generation.get() != snapshotGen || isInActiveCall()) return@execute
      if (!synthesizer.ensureLoaded(models)) return@execute
      for (chunk in chunks) {
        if (generation.get() != snapshotGen || isInActiveCall()) break
        if (shortCache.get(chunk) != null) continue
        val pcm = synthesizer.synthesizePcm16(chunk)
        if (pcm != null && pcm.isNotEmpty()) {
          shortCache.put(chunk, pcm)
        }
      }
      scheduleIdleUnload()
    }
  }

  fun speak(ownerToken: String, text: String, interrupt: Boolean, fallback: Runnable?): Boolean =
    speak(
      ownerToken = ownerToken,
      text = text,
      interrupt = interrupt,
      onDone = null,
      fallback = fallback?.let { { it.run() } },
    )

  fun speak(
    ownerToken: String,
    text: String,
    interrupt: Boolean = false,
    onDone: (() -> Unit)? = null,
    fallback: (() -> Unit)? = null,
  ): Boolean {
    val trimmed = text.trim()
    if (trimmed.isEmpty()) {
      onDone?.let { main.post(it) }
      return true
    }
    if (!isAvailable() || isInActiveCall()) {
      fallback?.invoke()
      return false
    }
    val sentences = KokoroPhonemes.splitForFastPlayback(trimmed)
    if (sentences.isEmpty()) {
      fallback?.invoke()
      return false
    }
    cancelIdleUnload()
    val token =
      if (interrupt) {
        generation.incrementAndGet().also { interruptPlayback() }
      } else {
        generation.get()
      }
    activeOwner = ownerToken

    val audioQueue = LinkedBlockingQueue<ShortArray>(PREFETCH_CAPACITY)
    val sentinel = ShortArray(0)

    synthExecutor.execute {
      var loaded = false
      var synthesizedAny = false
      try {
        if (generation.get() != token) return@execute
        loaded = synthesizer.ensureLoaded(models)
        if (!loaded) return@execute
        for (sentence in sentences) {
          if (generation.get() != token || isInActiveCall()) break
          val cached = if (sentence.length <= MAX_CACHE_CHARS) shortCache.get(sentence) else null
          val pcm =
            cached
              ?: synthesizer.synthesizePcm16(sentence)?.also {
                if (sentence.length <= MAX_CACHE_CHARS && it.isNotEmpty()) {
                  shortCache.put(sentence, it)
                }
              }
          if (pcm != null && pcm.isNotEmpty()) {
            synthesizedAny = true
            audioQueue.put(pcm)
          }
        }
      } finally {
        audioQueue.put(sentinel)
        if ((!loaded || !synthesizedAny) && generation.get() == token && fallback != null) {
          main.post(fallback)
        }
      }
    }

    playExecutor.execute {
      var playedAny = false
      try {
        while (true) {
          val pcm = audioQueue.take()
          if (pcm === sentinel) break
          if (generation.get() != token || isInActiveCall()) continue
          if (writeNonBlocking(pcm, token)) {
            playedAny = true
          }
        }
      } finally {
        if (playedAny && generation.get() == token && onDone != null) {
          main.post(onDone)
        }
        scheduleIdleUnload()
      }
    }
    return true
  }

  fun stop(ownerToken: String? = null) {
    if (ownerToken != null && activeOwner != null && activeOwner != ownerToken) return
    generation.incrementAndGet()
    if (ownerToken == null || activeOwner == ownerToken) {
      activeOwner = null
    }
    interruptPlayback()
    scheduleIdleUnload()
  }

  fun onTrimMemory() {
    shortCache.evictAll()
    if (activeOwner == null) {
      synthExecutor.execute { synthesizer.close() }
    }
  }

  fun release() {
    stop()
    shortCache.evictAll()
    synthExecutor.execute { synthesizer.close() }
    playExecutor.execute { releaseTrack() }
  }

  private fun writeNonBlocking(pcm: ShortArray, token: Long): Boolean {
    val track = obtainTrack() ?: return false
    var offset = 0
    while (offset < pcm.size && generation.get() == token && !isInActiveCall()) {
      val count = minOf(WRITE_CHUNK_SAMPLES, pcm.size - offset)
      val written =
        runCatching { track.write(pcm, offset, count, AudioTrack.WRITE_NON_BLOCKING) }.getOrDefault(-1)
      if (written < 0) return false
      if (written == 0) {
        try {
          Thread.sleep(POLL_SLEEP_MS)
        } catch (_: InterruptedException) {
          return false
        }
      } else {
        offset += written
      }
    }
    return generation.get() == token && !isInActiveCall()
  }

  @Synchronized
  private fun obtainTrack(): AudioTrack? {
    val existing = activeTrack
    if (existing != null && existing.state == AudioTrack.STATE_INITIALIZED) {
      if (existing.playState != AudioTrack.PLAYSTATE_PLAYING) {
        runCatching { existing.play() }
      }
      return existing
    }
    releaseTrack()
    val minBuffer =
      AudioTrack.getMinBufferSize(
        KokoroSynthesizer.SAMPLE_RATE,
        AudioFormat.CHANNEL_OUT_MONO,
        AudioFormat.ENCODING_PCM_16BIT,
      )
    if (minBuffer <= 0) return null
    val attrs =
      AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()
    val format =
      AudioFormat.Builder()
        .setSampleRate(KokoroSynthesizer.SAMPLE_RATE)
        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
        .build()
    val created =
      runCatching {
        val builder =
          AudioTrack.Builder()
            .setAudioAttributes(attrs)
            .setAudioFormat(format)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setBufferSizeInBytes(minBuffer * 2)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
          builder.setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
        }
        builder.build()
      }.getOrNull() ?: return null
    if (created.state != AudioTrack.STATE_INITIALIZED) {
      created.release()
      return null
    }
    created.play()
    activeTrack = created
    return created
  }

  @Synchronized
  private fun interruptPlayback() {
    val track = activeTrack ?: return
    runCatching {
      if (track.playState == AudioTrack.PLAYSTATE_PLAYING) {
        track.pause()
      }
      track.flush()
    }
  }

  @Synchronized
  private fun releaseTrack() {
    val track = activeTrack ?: return
    activeTrack = null
    runCatching {
      track.stop()
      track.release()
    }
  }

  private fun cancelIdleUnload() {
    main.removeCallbacks(idleUnloadRunnable)
  }

  private fun scheduleIdleUnload() {
    main.removeCallbacks(idleUnloadRunnable)
    main.postDelayed(idleUnloadRunnable, IDLE_UNLOAD_MS)
  }

  companion object {
    const val OWNER_ASSISTANT = "task_assistant"
    const val OWNER_TUTORIAL = "tutorial"
    const val OWNER_FIRST_RUN = "first_run"

    private const val PREFETCH_CAPACITY = 5
    private const val WRITE_CHUNK_SAMPLES = 960
    private const val POLL_SLEEP_MS = 10L
    private const val MAX_CACHE_BYTES = 16 * 1024 * 1024
    private const val MAX_CACHE_CHARS = 220
    private const val IDLE_UNLOAD_MS = 150_000L

    @Volatile private var instance: AssistantVoiceSpeaker? = null

    @JvmStatic
    fun get(context: Context): AssistantVoiceSpeaker =
      instance
        ?: synchronized(this) {
          instance ?: AssistantVoiceSpeaker(context).also { instance = it }
        }
  }
}
