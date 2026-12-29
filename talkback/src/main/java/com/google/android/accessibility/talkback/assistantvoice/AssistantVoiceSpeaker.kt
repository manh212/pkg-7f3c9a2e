package com.google.android.accessibility.talkback.assistantvoice

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.LruCache
import com.google.android.accessibility.talkback.aitts.VoiceIdleTimer
import java.util.concurrent.Executor
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executors
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import com.google.android.libraries.accessibility.utils.log.LogUtils
import com.google.android.accessibility.utils.monitor.PassiveMicrophoneCapture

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
  private val pendingPlayback = ConcurrentHashMap<Long, AtomicInteger>()
  private val playbackProgress = AssistantPlaybackProgress()
  fun isSpeaking(): Boolean = (pendingPlayback[generation.get()]?.get() ?: 0) > 0

  @Volatile private var activeOwner: String? = null
  @Volatile private var activeTrack: AudioTrack? = null
  private var activeUsage: Int? = null

  private val shortCache =
    object : LruCache<String, ShortArray>(MAX_CACHE_BYTES) {
      override fun sizeOf(key: String, value: ShortArray): Int = value.size * 2
    }

  private val idle = VoiceIdleTimer.create<Unit>(appContext) {
    synthExecutor.execute { unloadIdleVoice() }
  }

  private val voiceWork = Executor { task ->
    idle.begin(Unit)
    synthExecutor.execute {
      try {
        task.run()
      } finally {
        idle.finish(Unit)
      }
    }
  }

  private fun unloadIdleVoice() {
    var expired = false
    idle.expire { _, _ -> expired = true }
    if (!expired) return
    shortCache.evictAll()
    synthesizer.close()
    playExecutor.execute { if (!isSpeaking()) releaseTrack() }
  }

  fun isAvailable(): Boolean = com.google.android.accessibility.talkback.licensing.DeviceLicenseManager.isLicensed(appContext) && AssistantVoicePrefs.isEnabled(appContext) && models.isInstalled()

  fun isModelInstalled(): Boolean = models.isInstalled()

  fun synthesizeToWavFile(
    text: String,
    outFile: File,
    speed: Float = 1.0f,
  ): Boolean {
    val trimmed = text.trim()
    if (trimmed.isEmpty() || !models.isInstalled()) return false
    val sentences = KokoroPhonemes.splitForFastPlayback(trimmed)
    if (sentences.isEmpty()) return false
    idle.begin(Unit)
    val future =
      synthExecutor.submit<Boolean> {
        try {
          if (!synthesizer.ensureLoaded(models)) return@submit false
          val safeSpeed = speed.coerceIn(0.6f, 1.8f)
          val chunks = mutableListOf<ShortArray>()
          for (sentence in sentences) {
            val pcm = synthesizer.synthesizePcm16(sentence, safeSpeed)
            if (pcm != null && pcm.isNotEmpty()) {
              chunks.add(pcm)
            }
          }
          if (chunks.isEmpty()) return@submit false
          outFile.parentFile?.mkdirs()
          writeWavAtomic(outFile, concatPcm(chunks))
          outFile.isFile && outFile.length() > 44L
        } catch (error: Exception) {
          LogUtils.e("AssistantVoice", error, "synthesizeToWavFile failed")
          false
        } finally {
          idle.finish(Unit)
        }
      }
    return runCatching { future.get() }.getOrDefault(false)
  }

  private fun isInActiveCall(): Boolean {
    val mode = audioManager?.mode ?: return false
    return mode == AudioManager.MODE_IN_CALL ||
      mode == AudioManager.MODE_IN_COMMUNICATION ||
      mode == AudioManager.MODE_RINGTONE
  }

  fun warmUp() {
    if (!isAvailable()) return
    voiceWork.execute {
      if (isAvailable()) {
        if (synthesizer.ensureLoaded(models)) {
          synthesizer.warmUpInference()
        }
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
    voiceWork.execute {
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
    val token =
      if (interrupt) {
        generation.incrementAndGet().also { interruptPlayback() }
      } else {
        generation.get()
      }
    activeOwner = ownerToken

    val audioQueue = LinkedBlockingQueue<ShortArray>(PREFETCH_CAPACITY)
    val sentinel = ShortArray(0)
    val fallbackStarted = AtomicBoolean()
    val playbackFailed = AtomicBoolean()
    val failover: () -> Unit = {
      if (fallback != null && fallbackStarted.compareAndSet(false, true)) {
        main.post { if (generation.get() == token) fallback() }
      }
    }

    voiceWork.execute {
      var loaded = false
      var synthesizedAny = false
      var synthesisFailed = false
      try {
        if (generation.get() != token) return@execute
        loaded = synthesizer.ensureLoaded(models)
        if (!loaded) return@execute
        AssistantSpeechChunks.produce(sentences,
          current = { generation.get() == token && !isInActiveCall() },
          synthesize = { sentence ->
            val cached = if (sentence.length <= MAX_CACHE_CHARS) shortCache.get(sentence) else null
            cached ?: synthesizer.synthesizePcm16(sentence)?.also {
              if (sentence.length <= MAX_CACHE_CHARS && it.isNotEmpty()) shortCache.put(sentence, it)
            }
          }, emit = { pcm -> synthesizedAny = true; audioQueue.put(pcm) })
      } catch (error: Exception) {
        synthesisFailed = true
        LogUtils.e("AssistantVoice", error, "Synthesis failed")
      } finally {
        if ((!loaded || !synthesizedAny || synthesisFailed) && generation.get() == token) {
          playbackFailed.set(true)
        }
        audioQueue.put(sentinel)
      }
    }

    playbackStarted(token)
    playExecutor.execute {
      var playedAny = false
      var playedChunks = 0
      var drained = false
      try {
        while (true) {
          val pcm = audioQueue.take()
          if (pcm === sentinel) break
          if (generation.get() != token || isInActiveCall() || playbackFailed.get()) continue
          if (writeNonBlocking(pcm, token, ownerToken)) {
            playedAny = true
            playedChunks++
          } else if (generation.get() == token && !isInActiveCall()) {
            playbackFailed.set(true)
            releaseTrack()
          }
        }
        if (playedAny && playedChunks == sentences.size && !playbackFailed.get()) {
          drained = awaitPlaybackDrain(token)
        }
      } finally {
        if (!drained && generation.get() == token && !isInActiveCall()) {
          releaseTrack()
          failover()
        }
        playbackFinished(token)
        if (drained && !isInActiveCall() && !fallbackStarted.get() &&
          generation.get() == token && onDone != null) {
          main.post { if (generation.get() == token) onDone() }
        }
      }
    }
    return true
  }


  /**
   * Plays a pre-synthesized 24 kHz mono 16-bit WAV file directly via AudioTrack with zero
   * ONNX model loading or synthesis latency.
   */
  fun playPrebakedWav(
    ownerToken: String,
    wavFile: File,
    interrupt: Boolean = true,
    onDone: (() -> Unit)? = null,
  ): Boolean = playWav(ownerToken, wavFile, interrupt, onDone, null)

  private fun playWav(
    ownerToken: String,
    wavFile: File,
    interrupt: Boolean,
    onDone: (() -> Unit)?,
    fallback: (() -> Unit)?,
  ): Boolean {
    if (!isAvailable() || isInActiveCall() || !wavFile.isFile || wavFile.length() <= 44L) {
      return false
    }
    val token =
      if (interrupt) {
        generation.incrementAndGet().also { interruptPlayback() }
      } else {
        generation.get()
      }
    activeOwner = ownerToken
    playbackStarted(token)
    playExecutor.execute {
      var played = false
      try {
        if (generation.get() != token || isInActiveCall()) return@execute
        val pcm = readWavPcm16(wavFile) ?: return@execute
        if (pcm.isNotEmpty() && generation.get() == token && !isInActiveCall()) {
          played = writeNonBlocking(pcm, token, ownerToken) && awaitPlaybackDrain(token)
        }
      } finally {
        playbackFinished(token)
        if (generation.get() == token && !isInActiveCall()) {
          if (!played) releaseTrack()
          val callback = if (played) onDone else fallback
          if (callback != null) main.post { if (generation.get() == token) callback() }
        }
      }
    }
    return true
  }

  /**
   * Plays [wavFile] instantaneously if already pre-synthesized on disk; otherwise synthesizes
   * [text] once, plays it, and saves the resulting 24 kHz WAV file atomically for instant future playback.
   */
  fun speakAndCacheWav(
    ownerToken: String,
    text: String,
    wavFile: File,
    interrupt: Boolean = true,
    onDone: (() -> Unit)? = null,
    fallback: (() -> Unit)? = null,
  ): Boolean {
    if (wavFile.isFile && wavFile.length() > 44L) {
      if (playWav(ownerToken, wavFile, interrupt, onDone, fallback)) return true
    }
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
    val token =
      if (interrupt) {
        generation.incrementAndGet().also { interruptPlayback() }
      } else {
        generation.get()
      }
    activeOwner = ownerToken

    val audioQueue = LinkedBlockingQueue<ShortArray>(PREFETCH_CAPACITY)
    val sentinel = ShortArray(0)
    val fallbackStarted = AtomicBoolean()
    val playbackFailed = AtomicBoolean()
    val failover: () -> Unit = {
      if (fallback != null && fallbackStarted.compareAndSet(false, true)) {
        main.post { if (generation.get() == token) fallback() }
      }
    }

    voiceWork.execute {
      var loaded = false
      var synthesizedAny = false
      var synthesisFailed = false
      val allChunks = mutableListOf<ShortArray>()
      try {
        if (generation.get() != token) return@execute
        loaded = synthesizer.ensureLoaded(models)
        if (!loaded) return@execute
        val complete = AssistantSpeechChunks.produce(sentences,
          current = { generation.get() == token && !isInActiveCall() },
          synthesize = { sentence ->
            val cached = if (sentence.length <= MAX_CACHE_CHARS) shortCache.get(sentence) else null
            cached ?: synthesizer.synthesizePcm16(sentence)?.also {
              if (sentence.length <= MAX_CACHE_CHARS && it.isNotEmpty()) shortCache.put(sentence, it)
            }
          }, emit = { pcm -> synthesizedAny = true; allChunks.add(pcm); audioQueue.put(pcm) })
        if (complete && allChunks.size == sentences.size && generation.get() == token && !wavFile.isFile) {
          writeWavAtomic(wavFile, concatPcm(allChunks))
        }
      } catch (error: Exception) {
        synthesisFailed = true
        LogUtils.e("AssistantVoice", error, "Synthesis failed")
      } finally {
        if ((!loaded || !synthesizedAny || synthesisFailed) && generation.get() == token) {
          playbackFailed.set(true)
        }
        audioQueue.put(sentinel)
      }
    }

    playbackStarted(token)
    playExecutor.execute {
      var playedAny = false
      var playedChunks = 0
      var drained = false
      try {
        while (true) {
          val pcm = audioQueue.take()
          if (pcm === sentinel) break
          if (generation.get() != token || isInActiveCall() || playbackFailed.get()) continue
          if (writeNonBlocking(pcm, token, ownerToken)) {
            playedAny = true
            playedChunks++
          } else if (generation.get() == token && !isInActiveCall()) {
            playbackFailed.set(true)
            releaseTrack()
          }
        }
        if (playedAny && playedChunks == sentences.size && !playbackFailed.get()) {
          drained = awaitPlaybackDrain(token)
        }
      } finally {
        if (!drained && generation.get() == token && !isInActiveCall()) {
          releaseTrack()
          failover()
        }
        playbackFinished(token)
        if (drained && !isInActiveCall() && !fallbackStarted.get() &&
          generation.get() == token && onDone != null) {
          main.post { if (generation.get() == token) onDone() }
        }
      }
    }
    return true
  }

  /**
   * Background pre-synthesis of greeting phrases to permanent 24 kHz WAV files on disk.
   * Immediately yields whenever a real [speak] or [stop] call arrives.
   */
  fun prebakePhrasesToWav(entries: List<Pair<String, File>>) {
    if (!isAvailable() || isInActiveCall() || entries.isEmpty()) return
    val missing = entries.filter { !it.second.isFile || it.second.length() <= 44L }
    if (missing.isEmpty()) return
    val snapshotGen = generation.get()
    voiceWork.execute {
      if (generation.get() != snapshotGen || isInActiveCall() || !isAvailable()) return@execute
      if (!synthesizer.ensureLoaded(models)) return@execute
      for ((text, targetFile) in missing) {
        if (generation.get() != snapshotGen || isInActiveCall() || !isAvailable()) break
        if (targetFile.isFile && targetFile.length() > 44L) continue
        val sentences = KokoroPhonemes.splitForFastPlayback(text.trim())
        if (sentences.isEmpty()) continue
        val chunks = mutableListOf<ShortArray>()
        val complete = runCatching {
          AssistantSpeechChunks.produce(sentences,
            current = { generation.get() == snapshotGen && !isInActiveCall() && isAvailable() },
            synthesize = { synthesizer.synthesizePcm16(it) }, emit = { chunks.add(it) })
        }.getOrDefault(false)
        if (complete && chunks.size == sentences.size && generation.get() == snapshotGen) {
          writeWavAtomic(targetFile, concatPcm(chunks))
        }
      }
    }
  }

  private fun concatPcm(chunks: List<ShortArray>): ShortArray {
    if (chunks.size == 1) return chunks[0]
    var total = 0
    for (c in chunks) total += c.size
    val out = ShortArray(total)
    var pos = 0
    for (c in chunks) {
      System.arraycopy(c, 0, out, pos, c.size)
      pos += c.size
    }
    return out
  }

  private fun writeWavAtomic(target: File, pcm: ShortArray) {
    if (pcm.isEmpty()) return
    runCatching {
      target.parentFile?.mkdirs()
      val tmp = File(target.parentFile, target.name + ".tmp")
      val dataBytes = pcm.size * 2
      val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
        put("RIFF".toByteArray(Charsets.US_ASCII))
        putInt(36 + dataBytes)
        put("WAVE".toByteArray(Charsets.US_ASCII))
        put("fmt ".toByteArray(Charsets.US_ASCII))
        putInt(16) // PCM chunk size
        putShort(1) // AudioFormat = PCM
        putShort(1) // Mono
        putInt(KokoroSynthesizer.SAMPLE_RATE)
        putInt(KokoroSynthesizer.SAMPLE_RATE * 2) // ByteRate
        putShort(2) // BlockAlign
        putShort(16) // BitsPerSample
        put("data".toByteArray(Charsets.US_ASCII))
        putInt(dataBytes)
      }.array()
      val body = ByteBuffer.allocate(dataBytes).order(ByteOrder.LITTLE_ENDIAN)
      for (sample in pcm) body.putShort(sample)
      FileOutputStream(tmp).use { out ->
        out.write(header)
        out.write(body.array())
        out.flush()
      }
      if (!tmp.renameTo(target)) {
        tmp.copyTo(target, overwrite = true)
        tmp.delete()
      }
    }
  }

  private fun readWavPcm16(file: File): ShortArray? =
    runCatching {
      val bytes = file.readBytes()
      if (bytes.size <= 44) return@runCatching null
      val dataLen = (bytes.size - 44) / 2
      val out = ShortArray(dataLen)
      val buf = ByteBuffer.wrap(bytes, 44, dataLen * 2).order(ByteOrder.LITTLE_ENDIAN)
      for (i in 0 until dataLen) {
        out[i] = buf.short
      }
      out
    }.getOrNull()

  fun stop(ownerToken: String? = null) {
    if (ownerToken != null && activeOwner != null && activeOwner != ownerToken) return
    generation.incrementAndGet()
    if (ownerToken == null || activeOwner == ownerToken) {
      activeOwner = null
    }
    interruptPlayback()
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

  private fun playbackStarted(token: Long) {
    idle.begin(Unit)
    PassiveMicrophoneCapture.pauseForSpeech()
    pendingPlayback.compute(token) { _, pending ->
      (pending ?: AtomicInteger()).also { it.incrementAndGet() }
    }
  }

  private fun playbackFinished(token: Long) {
    idle.finish(Unit)
    pendingPlayback.computeIfPresent(token) { _, pending ->
      if (pending.decrementAndGet() == 0) null else pending
    }
  }

  private fun awaitPlaybackDrain(token: Long): Boolean {
    val track = activeTrack ?: return false
    var previousHead: Int? = null
    var progressAt = SystemClock.uptimeMillis()
    while (generation.get() == token && !isInActiveCall()) {
      val head = synchronized(this) {
        if (activeTrack !== track || generation.get() != token) return false
        val position = runCatching { track.playbackHeadPosition }.getOrNull() ?: return false
        if (playbackProgress.isDrained(position)) return true
        position
      }
      if (previousHead != head) {
        previousHead = head
        progressAt = SystemClock.uptimeMillis()
      } else if (SystemClock.uptimeMillis() - progressAt >= PLAYBACK_STALL_MS) {
        LogUtils.w("AssistantVoice", "AudioTrack stopped playing queued PCM")
        return false
      }
      try {
        Thread.sleep(POLL_SLEEP_MS)
      } catch (_: InterruptedException) {
        return false
      }
    }
    return false
  }

  private fun writeNonBlocking(pcm: ShortArray, token: Long, owner: String): Boolean {
    val track = obtainTrack(token, owner) ?: return false
    var offset = 0
    var progressAt = SystemClock.uptimeMillis()
    while (offset < pcm.size && generation.get() == token && !isInActiveCall()) {
      val count = minOf(WRITE_CHUNK_SAMPLES, pcm.size - offset)
      val written =
        synchronized(this) {
          if (generation.get() != token || activeTrack !== track) return false
          runCatching { track.write(pcm, offset, count, AudioTrack.WRITE_NON_BLOCKING) }
            .getOrDefault(-1).also { if (it > 0) playbackProgress.wrote(it) }
        }
      if (written < 0) return false
      if (written == 0) {
        if (SystemClock.uptimeMillis() - progressAt >= PLAYBACK_STALL_MS) {
          LogUtils.w("AssistantVoice", "AudioTrack stopped accepting PCM")
          return false
        }
        try {
          Thread.sleep(POLL_SLEEP_MS)
        } catch (_: InterruptedException) {
          return false
        }
      } else {
        offset += written
        progressAt = SystemClock.uptimeMillis()
      }
    }
    return generation.get() == token && !isInActiveCall()
  }

  @Synchronized
  private fun obtainTrack(token: Long, owner: String): AudioTrack? {
    if (generation.get() != token) return null
    val usage = AssistantVoicePrefs.usage(appContext, owner)
    val existing = activeTrack
    if (existing != null && existing.state == AudioTrack.STATE_INITIALIZED && activeUsage == usage) {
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
        .setUsage(usage)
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
    playbackProgress.reset()
    activeTrack = created
    activeUsage = usage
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
      playbackProgress.reset()
    }
  }

  @Synchronized
  private fun releaseTrack() {
    val track = activeTrack ?: return
    activeTrack = null
    activeUsage = null
    playbackProgress.reset()
    runCatching {
      track.stop()
      track.release()
    }
  }

  companion object {
    const val OWNER_ASSISTANT = "task_assistant"
    const val OWNER_GREETING = "assistant_greeting"
    const val OWNER_TUTORIAL = "tutorial"
    const val OWNER_FIRST_RUN = "first_run"

    private const val PREFETCH_CAPACITY = 5
    private const val WRITE_CHUNK_SAMPLES = 960
    private const val POLL_SLEEP_MS = 10L
    private const val PLAYBACK_STALL_MS = 1500L
    private const val MAX_CACHE_BYTES = 16 * 1024 * 1024
    private const val MAX_CACHE_CHARS = 220

    @Volatile private var instance: AssistantVoiceSpeaker? = null

    @JvmStatic
    fun get(context: Context): AssistantVoiceSpeaker =
      instance
        ?: synchronized(this) {
          instance ?: AssistantVoiceSpeaker(context).also { instance = it }
        }
  }
}
