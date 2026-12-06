package com.google.android.accessibility.talkback.taskassistant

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
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.google.android.accessibility.talkback.TalkBackService
import com.google.android.accessibility.talkback.appstore.FeaturePlugins
import com.google.android.accessibility.talkback.assistantvoice.AssistantVoiceSpeaker
import com.google.android.accessibility.talkback.dictation.SandflyDictation
import com.google.android.accessibility.talkback.dictation.SpeechTranscriber
import com.google.android.accessibility.talkback.dictation.ZipformerModels
import com.google.android.accessibility.talkback.licensing.DeviceLicenseManager
import com.google.android.accessibility.utils.SharedPreferencesUtils
import java.io.File
import java.util.concurrent.Executors
import kotlin.math.sqrt

class AssistantWakeService : Service() {
  private val main = Handler(Looper.getMainLooper())
  private val worker = Executors.newSingleThreadExecutor()
  @Volatile private var recording: AudioRecord? = null
  @Volatile private var generation = 0L
  @Volatile private var recognizer: SpeechTranscriber? = null
  private var decoding = false
  @Volatile private var destroyed = false
  private var wakeLock: PowerManager.WakeLock? = null
  private var lastLock = 0L
  private val monitor = object : Runnable {
    override fun run() {
      if (destroyed) return
      if (!AssistantAvailability.available(this@AssistantWakeService) || !AssistantWakeSettings.enabled(this@AssistantWakeService) ||
        AssistantWakeSettings.problem(this@AssistantWakeService) != null ||
        checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED ||
        DeviceLicenseManager.restricted(this@AssistantWakeService)) { stopSelf(); return }
      val audio = getSystemService(AudioManager::class.java)
      val busy = AssistantInteraction.isBusy() || SandflyDictation.isListening ||
        TaskAssistant.hasPendingWork() || com.google.android.accessibility.talkback.appstore.MeridianAssistantIntegration.hasPendingWork() || AssistantVoiceSpeaker.get(this@AssistantWakeService).isSpeaking() ||
        TalkBackService.getInstance()?.speechController?.isSpeaking == true ||
        audio?.mode != AudioManager.MODE_NORMAL || audio.isMicrophoneMute
      if (busy) stopCapture() else if (!decoding && recording == null) startCapture()
      val now = SystemClock.elapsedRealtime()
      if (recording != null && now - lastLock > 8 * 60_000) {
        wakeLock?.acquire(10 * 60_000L)
        lastLock = now
      }
      main.postDelayed(this, 250)
    }
  }

  override fun onCreate() {
    super.onCreate()
    instance = this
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
      .onFailure { destroyed = true; stopSelf() }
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

  @SuppressLint("MissingPermission")
  private fun startCapture() {
    if (destroyed) return
    val token = generation
    val minimum = AudioRecord.getMinBufferSize(16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
    if (minimum <= 0) { stopSelf(); return }
    val recorder = runCatching { AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, 16000,
      AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(minimum, 6400)) }.getOrNull()
    if (recorder == null || recorder.state != AudioRecord.STATE_INITIALIZED) { recorder?.release(); stopSelf(); return }
    if (runCatching { recorder.startRecording() }.isFailure) { recorder.release(); stopSelf(); return }
    recording = recorder
    if (wakeLock?.isHeld != true) { wakeLock?.acquire(10 * 60_000L); lastLock = SystemClock.elapsedRealtime() }
    worker.execute {
      val segment = WakeAudioSegmenter()
      var samples: FloatArray? = null
      var failed = false
      try {
        val buffer = ShortArray(1600)
        while (!destroyed && token == generation && recording === recorder) {
          val count = recorder.read(buffer, 0, buffer.size)
          if (count <= 0) { failed = true; break }
          samples = segment.accept(buffer, count)
          if (samples != null) break
        }
      } finally {
        runCatching { recorder.stop() }
        recorder.release()
      }
      main.post {
        if (token != generation || destroyed) return@post
        if (recording === recorder) recording = null
        wakeLock?.takeIf { it.isHeld }?.release()
        if (failed) { stopSelf(); return@post }
        val utterance = samples ?: return@post
        decoding = true
        worker.execute {
          val text = runCatching {
            if (token != generation || destroyed || AssistantInteraction.isBusy()) return@runCatching null
            val engine = FeaturePlugins.newEngine(this, FeaturePlugins.DICTATION, FeaturePlugins.ZIPFORMER_CLASS,
              SpeechTranscriber::class.java, arrayOf(File::class.java), ZipformerModels.get(this).directory)
            recognizer = engine
            try { engine?.transcribe(utterance, "vi") } finally { recognizer = null }
          }.getOrNull()
          utterance.fill(0f)
          main.post {
            decoding = false
            if (token == generation && !destroyed && !AssistantInteraction.isBusy() &&
              text != null && AssistantWakeSettings.matches(text, AssistantWakeSettings.phrase(this))) {
              generation++
              MeridianVoiceInteractionService.wake()
            }
          }
        }
      }
    }
  }

  private fun stopCapture() {
    generation++
    val previous = recording
    recording = null
    runCatching { previous?.stop() }
    recognizer?.cancel()
    wakeLock?.takeIf { it.isHeld }?.release()
  }

  override fun onDestroy() {
    destroyed = true
    main.removeCallbacksAndMessages(null)
    stopCapture()
    if (instance === this) instance = null
    worker.shutdown()
    super.onDestroy()
  }
  override fun onBind(intent: Intent?): IBinder? = null

  companion object {
    private const val CHANNEL = "assistant_wake"
    private const val ID = 49103
    private const val STOP = "assistant.wake.STOP"
    @Volatile private var instance: AssistantWakeService? = null
    @JvmStatic fun yieldMicrophone() { instance?.let { service ->
      if (Looper.myLooper() == Looper.getMainLooper()) service.stopCapture() else service.main.post { service.stopCapture() }
    } }
    fun start(context: Context): Boolean = runCatching {
      ContextCompat.startForegroundService(context, Intent(context, AssistantWakeService::class.java))
      true
    }.getOrDefault(false)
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
