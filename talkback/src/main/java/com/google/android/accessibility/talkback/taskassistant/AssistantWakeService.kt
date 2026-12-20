package com.google.android.accessibility.talkback.taskassistant

import com.google.android.accessibility.talkback.appstore.MeridianReaderGate
import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.google.android.accessibility.talkback.TalkBackService
import com.google.android.accessibility.talkback.assistantvoice.AssistantVoiceSpeaker
import com.google.android.accessibility.talkback.dictation.SandflyDictation
import com.google.android.accessibility.talkback.dictation.SpeechTranscriber
import com.google.android.accessibility.utils.SharedPreferencesUtils
import com.google.android.accessibility.utils.monitor.PassiveMicrophoneCapture
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.sqrt

class AssistantWakeService : Service() {
  private val main = Handler(Looper.getMainLooper())
  private val worker = Executors.newSingleThreadExecutor()
  @Volatile private var recording: WakeRecording? = null
  private val generation = AtomicLong()
  private val audioControl = WakeAudioControl<WakeRecording>({ token ->
    token == generation.get() && !destroyed
  }, failed = { error -> fail("audio_control", error) })
  private val cancellationQueued = AtomicBoolean()
  @Volatile private var recognizer: SpeechTranscriber? = null
  private var decoding = false
  @Volatile private var destroyed = false
  @Volatile private var foregroundReady = false
  @Volatile private var phase = "starting"
  @Volatile private var busyReason = ""
  private var wakeLock: PowerManager.WakeLock? = null
  @Volatile private var lastLock = 0L
  @Volatile private var resumeCaptureAtMs = 0L
  private val monitor = object : Runnable {
    override fun run() {
      if (destroyed) return
      if (!AssistantAvailability.available(this@AssistantWakeService) || !AssistantWakeSettings.enabled(this@AssistantWakeService)) {
        stopCapture()
        stopSelf()
        return
      }
      val problem = if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
        "microphone_permission" else AssistantWakeSettings.problem(this@AssistantWakeService)
      if (problem != null) { fail("unavailable:$problem"); return }
      val audio = getSystemService(AudioManager::class.java)
      val reasons = buildList {
        if (AssistantInteraction.isBusy()) add("interaction")
        if (SandflyDictation.isListening) add("dictation")
        if (TaskAssistant.hasPendingWork()) add("task")
        if (com.google.android.accessibility.talkback.appstore.MeridianAssistantIntegration.hasPendingWork()) add("query")
        if (isSpeechActive()) add("speech")
        if (audio == null || audio.mode != AudioManager.MODE_NORMAL) add("audio_mode")
        if (audio?.isMicrophoneMute == true) add("microphone_muted")
      }
      busyReason = reasons.joinToString(",")
      val now = SystemClock.elapsedRealtime()
      if (reasons.isNotEmpty()) {
        if ("speech" in reasons) {
          resumeCaptureAtMs = maxOf(resumeCaptureAtMs, now + SPEECH_RESUME_COOLDOWN_MS)
        }
        trace("paused:$busyReason")
        stopCapture()
      } else if (!decoding && recording == null) {
        if (now >= resumeCaptureAtMs) {
          startCapture()
        } else {
          busyReason = "speech_cooldown"
          trace("paused:speech_cooldown")
        }
      }
      if (recording != null && now - lastLock > 8 * 60_000) {
        wakeLock?.acquire(10 * 60_000L)
        lastLock = now
      }
      main.postDelayed(this, 250)
    }
  }

  private var stopWatching: Runnable? = null

  override fun onCreate() {
    super.onCreate()
    instance = this
    recordState(this, "starting")
    val manager = getSystemService(NotificationManager::class.java)
    manager.createNotificationChannel(NotificationChannel(CHANNEL, "Đánh thức trợ lý", NotificationManager.IMPORTANCE_LOW))
    val stop = PendingIntent.getService(this, 0, Intent(this, AssistantWakeService::class.java).setAction(STOP),
      PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    val settings = PendingIntent.getActivity(this, 1, Intent(this, AssistantSystemSettingsActivity::class.java),
      PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    val notification = NotificationCompat.Builder(this, CHANNEL)
      .setSmallIcon(android.R.drawable.ic_btn_speak_now).setContentTitle("Đánh thức Trợ lý Meridian")
      .setContentText("Đang chờ từ đánh thức trên điện thoại").setContentIntent(settings)
      .setOngoing(true).setOnlyAlertOnce(true).addAction(0, "Dừng nghe nền", stop).build()
    runCatching { ServiceCompat.startForeground(this, ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE) }
      .onFailure { fail("foreground", it); return }
    foregroundReady = true
    stopWatching = MeridianReaderGate.watch(this) { stopCapture(); stopSelf() }
    recordState(this, "running")
    wakeLock = getSystemService(PowerManager::class.java)?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "$packageName:assistant-wake")
      ?.apply { setReferenceCounted(false) }
  }

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    if (intent?.action == STOP) {
      SharedPreferencesUtils.getSharedPreferences(this).edit().putBoolean(AssistantWakeSettings.ENABLED, false).apply()
      stopSelf()
    } else { main.removeCallbacks(monitor); main.post(monitor) }
    return START_NOT_STICKY
  }

  private fun trace(next: String) {
    if (phase == next) return
    phase = next
    AssistantRequestTrace.note("wake=$next")
  }

  private fun fail(stage: String, error: Throwable? = null) {
    destroyed = true
    recordState(this, "failed", stage + (error?.javaClass?.simpleName?.let { ":$it" } ?: ""))
    stopSelf()
  }

  private fun isSpeechActive(): Boolean =
    AssistantVoiceSpeaker.get(this).isSpeaking() ||
      TalkBackService.getInstance()?.speechController?.isSpeaking == true ||
      PassiveMicrophoneCapture.isSpeechPending()

  private class WakeRecording(
    val recorder: AudioRecord,
    private val passive: PassiveMicrophoneCapture.Registration,
    private val echo: AcousticEchoCanceler?,
    private val noise: NoiseSuppressor?,
  ) : AutoCloseable {
    private var closed = false

    @Synchronized override fun close() {
      if (closed) return
      closed = true
      try {
        runCatching { echo?.release() }
        runCatching { noise?.release() }
        runCatching { recorder.stop() }
        recorder.release()
      } finally {
        passive.close()
      }
    }
  }

  private fun startCapture() {
    if (destroyed) return
    audioControl.start({ generation.incrementAndGet() }, ::createCapture, ::readCapture)
  }

  @SuppressLint("MissingPermission")
  private fun createCapture(token: Long): WakeRecording? {
    if (destroyed || token != generation.get() || !MeridianReaderGate.isEnabled(this)) return null
    val minimum = AudioRecord.getMinBufferSize(16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
    if (minimum <= 0) { fail("audio_buffer:$minimum"); return null }
    val created = runCatching { AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, 16000,
      AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(minimum, 6400)) }
    val recorder = created.getOrNull()
    if (recorder == null || recorder.state != AudioRecord.STATE_INITIALIZED) {
      recorder?.release()
      fail("audio_initialization", created.exceptionOrNull())
      return null
    }
    val sessionId = recorder.audioSessionId
    if (sessionId <= 0) { recorder.release(); fail("audio_session:$sessionId"); return null }
    val echo = runCatching { AcousticEchoCanceler.create(sessionId) }.getOrNull()
    val noise = runCatching { NoiseSuppressor.create(sessionId) }.getOrNull()
    runCatching { echo?.setEnabled(true) }
    runCatching { noise?.setEnabled(true) }
    val passive = PassiveMicrophoneCapture.register(sessionId, MediaRecorder.AudioSource.VOICE_RECOGNITION) { pauseForSpeech() }
    if (passive == null) {
      runCatching { echo?.release() }
      runCatching { noise?.release() }
      recorder.release()
      trace("paused:speech")
      return null
    }
    val capture = WakeRecording(recorder, passive, echo, noise)
    if (!MeridianReaderGate.isEnabled(this) || token != generation.get()) { capture.close(); return null }
    val started = runCatching { recorder.startRecording() }
    if (started.isFailure || recorder.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
      capture.close()
      fail("audio_start", started.exceptionOrNull())
      return null
    }
    return capture
  }

  private fun readCapture(token: Long, capture: WakeRecording) {
    val published = synchronized(this) {
      if (destroyed || token != generation.get()) false else {
        recording = capture
        true
      }
    }
    if (!published) { capture.close(); return }
    val recorder = capture.recorder
    trace("listening")
    if (wakeLock?.isHeld != true) { wakeLock?.acquire(10 * 60_000L); lastLock = SystemClock.elapsedRealtime() }
    worker.execute {
      val segment = WakeAudioSegmenter()
      var samples: FloatArray? = null
      var failed = false
      try {
        val buffer = ShortArray(1600)
        while (!destroyed && token == generation.get() && recording === capture) {
          val count = recorder.read(buffer, 0, buffer.size)
          if (count <= 0) { failed = true; break }
          samples = segment.accept(buffer, count)
          if (samples != null) break
        }
      } catch (error: RuntimeException) {
        failed = true
        if (token == generation.get() && !destroyed) AssistantRequestTrace.note("wake=audio_read_failed:${error.javaClass.simpleName}")
      } finally {
        capture.close()
        if (token == generation.get()) wakeLock?.takeIf { it.isHeld }?.release()
      }
      main.post {
        if (token != generation.get() || destroyed) return@post
        if (recording === capture) recording = null
        if (failed) { fail("audio_read"); return@post }
        val utterance = samples ?: return@post
        decoding = true
        trace("decoding samples=${utterance.size}")
        worker.execute {
          val text = runCatching {
            if (token != generation.get() || destroyed || !MeridianReaderGate.isEnabled(this) || AssistantInteraction.isBusy() || isSpeechActive()) return@runCatching null
            val engine = AssistantRecognition.newEngine(this)
              ?: error("Assistant recognizer unavailable")
            recognizer = engine
            try { engine.transcribe(utterance, "vi") } finally { recognizer = null }
          }.onFailure { AssistantRequestTrace.note("wake=decode_failed:${it.javaClass.simpleName}") }.getOrNull()
          utterance.fill(0f)
          main.post {
            decoding = false
            if (token == generation.get() && !destroyed) {
              AssistantRequestTrace.note("wake=decoded chars=${text?.length ?: 0} matched=${text != null && AssistantWakeSettings.matches(text, AssistantWakeSettings.phrase(this@AssistantWakeService))}")
            }
            if (token == generation.get() && !destroyed && !AssistantInteraction.isBusy() && !isSpeechActive() &&
              text != null && AssistantWakeSettings.matches(text, AssistantWakeSettings.phrase(this))) {
              generation.incrementAndGet()
              val opened = MeridianVoiceInteractionService.wake(this@AssistantWakeService)
              AssistantRequestTrace.note("wake=matched opened=$opened")
            }
          }
        }
      }
    }
  }

  private fun pauseForSpeech() {
    resumeCaptureAtMs = maxOf(resumeCaptureAtMs, SystemClock.elapsedRealtime() + SPEECH_RESUME_COOLDOWN_MS)
    stopCapture()
  }

  private fun stopCapture() {
    val previous = synchronized(this) {
      generation.incrementAndGet()
      val capture = recording
      recording = null
      capture
    }
    val decoder = recognizer?.takeIf { cancellationQueued.compareAndSet(false, true) }
    if (previous == null && decoder == null) return
    audioControl.release(previous) {
      try {
        decoder?.cancel()
      } finally {
        if (decoder != null) cancellationQueued.set(false)
        if (recording == null) wakeLock?.takeIf { it.isHeld }?.release()
      }
    }
  }

  override fun onDestroy() {
    stopWatching?.run()
    destroyed = true
    main.removeCallbacksAndMessages(null)
    stopCapture()
    if (instance === this) {
      instance = null
      if (SharedPreferencesUtils.getSharedPreferences(this).getString(STATE, "") != "failed") recordState(this, "stopped")
    }
    worker.shutdown()
    audioControl.shutdown()
    super.onDestroy()
  }
  override fun onBind(intent: Intent?): IBinder? = null

  companion object {
        private const val CHANNEL = "assistant_wake"
    internal const val SPEECH_RESUME_COOLDOWN_MS = 1_500L
    private const val ID = 49103
    private const val STOP = "assistant.wake.STOP"
    @Volatile private var instance: AssistantWakeService? = null
    @JvmStatic fun yieldMicrophone() { instance?.stopCapture() }
    const val STATE = "pref_assistant_wake_service_state"
    private const val FAILURE = "pref_assistant_wake_service_failure"

    private fun recordState(context: Context, state: String, failure: String = "") {
      SharedPreferencesUtils.getSharedPreferences(context).edit().putString(STATE, state).putString(FAILURE, failure).apply()
      AssistantRequestTrace.note("wake=$state" + failure.takeIf { it.isNotBlank() }?.let { " reason=$it" }.orEmpty())
    }

    fun status(context: Context): String {
      if (!AssistantWakeSettings.enabled(context)) return ""
      if (instance?.let { !it.destroyed && it.foregroundReady } == true) return "Nghe nền đang chạy"
      return when (SharedPreferencesUtils.getSharedPreferences(context).getString(STATE, "")) {
        "starting" -> "Đang khởi động nghe nền"
        "failed" -> "Chưa khởi động được nghe nền"
        else -> "Nghe nền chưa chạy"
      }
    }

    fun diagnostics(context: Context): String {
      val prefs = SharedPreferencesUtils.getSharedPreferences(context)
      return "wake_enabled=${AssistantWakeSettings.enabled(context)} wake_running=${instance?.let { !it.destroyed && it.foregroundReady } == true}" +
        " wake_default_assistant=${MeridianVoiceInteractionService.isDefaultAssistant(context)}" +
        " wake_state=${prefs.getString(STATE, "stopped")} wake_failure=${prefs.getString(FAILURE, "")}" +
        " wake_phase=${instance?.phase ?: "stopped"} wake_busy=${instance?.busyReason.orEmpty()}\n"
    }

    fun start(context: Context): Boolean {
      if (!AssistantAvailability.available(context)) return false
      if (instance?.destroyed != false) recordState(context, "starting")
      return runCatching {
        ContextCompat.startForegroundService(context, Intent(context, AssistantWakeService::class.java))
        true
      }.onFailure { recordState(context, "failed", "start:${it.javaClass.simpleName}") }.getOrDefault(false)
    }

  }
}

internal class WakeAudioSegmenter {
  private val samples = ArrayDeque<ShortArray>()
  private var speaking = false
  private var silence = 0
  private var count = 0
  private var noise = 80.0
  fun accept(buffer: ShortArray, size: Int): FloatArray? {
    if (size <= 0) return null
    val rms = sqrt((0 until size).sumOf { buffer[it].toDouble() * buffer[it] } / size)
    val voice = rms > maxOf(220.0, noise * 2.8)
    if (!voice && !speaking) noise += (rms - noise) * 0.05
    samples.addLast(buffer.copyOf(size))
    count += size
    if (voice) { speaking = true; silence = 0 } else if (speaking) silence += size
    if (!speaking) while (count > 6400 && samples.size > 1) count -= samples.removeFirst().size
    if (!speaking || silence < 9600 && count < 96000) return null
    val result = FloatArray(count)
    var offset = 0
    for (part in samples) for (sample in part) result[offset++] = sample / 32768f
    samples.clear(); count = 0; speaking = false; silence = 0
    return result
  }
}
