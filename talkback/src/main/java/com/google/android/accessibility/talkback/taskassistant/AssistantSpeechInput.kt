package com.google.android.accessibility.talkback.taskassistant

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.google.android.accessibility.talkback.appstore.FeaturePlugins
import com.google.android.accessibility.talkback.dictation.AudioCapture
import com.google.android.accessibility.talkback.dictation.SpeechTranscriber
import com.google.android.accessibility.talkback.dictation.ZipformerModels
import java.io.File
import java.util.concurrent.Executors

class AssistantSpeechInput(private val context: Context) {
  private val main = Handler(Looper.getMainLooper())
  private val worker = Executors.newSingleThreadExecutor()
  private var capture: AudioCapture? = null
  @Volatile private var transcriber: SpeechTranscriber? = null
  @Volatile private var generation = 0L
  private var lastSpeech = 0L
  private var heardSpeech = false
  private var finish: (() -> Unit)? = null

  fun start(done: (Result<String>) -> Unit): Boolean {
    cancel()
    if (!ZipformerModels.get(context).isInstalled() || !FeaturePlugins.isOfflineDictationInstalled(context)) return false
    val token = generation
    AssistantInteraction.setBusy("speech-input", true)
    lastSpeech = SystemClock.uptimeMillis()
    heardSpeech = false
    fun stop() {
      if (token != generation) return
      val recording = capture ?: return
      capture = null
      main.removeCallbacksAndMessages(null)
      main.postDelayed({
        if (token == generation) { cancel(); done(Result.failure(IllegalStateException("Nhận giọng nói quá lâu. Hãy thử lại"))) }
      }, 45_000)
      recording.stop stopped@ { pcm ->
        if (token != generation) return@stopped
        worker.execute {
          val result = runCatching {
            check(token == generation) { "Đã hủy" }
            val engine = FeaturePlugins.newEngine(context, FeaturePlugins.DICTATION, FeaturePlugins.ZIPFORMER_CLASS,
              SpeechTranscriber::class.java, arrayOf(File::class.java), ZipformerModels.get(context).directory)
              ?: error("Chưa cài Nhập giọng nói ngoại tuyến trong Kho ứng dụng")
            transcriber = engine
            try { engine.transcribe(AudioCapture.toFloats(pcm), "vi")?.trim()?.takeIf { it.isNotEmpty() }
              ?: error("Chưa nghe rõ. Hãy nói lại") } finally { transcriber = null }
          }
          main.post { if (token == generation) {
            main.removeCallbacksAndMessages(null)
            AssistantInteraction.setBusy("speech-input", false)
            done(result)
          } }
        }
      }
    }
    finish = ::stop
    capture = AudioCapture(onLimit = { main.post { stop() } }, onSpeech = {
      main.post { if (token == generation) { heardSpeech = true; lastSpeech = SystemClock.uptimeMillis() } }
    })
    if (capture?.start() != true) { cancel(); return false }
    val silence = object : Runnable {
      override fun run() {
        if (capture == null || token != generation) return
        val elapsed = SystemClock.uptimeMillis() - lastSpeech
        if (elapsed > if (heardSpeech) 1500L else 8000L) stop() else main.postDelayed(this, 200)
      }
    }
    main.post(silence)
    main.postDelayed({ stop() }, 20_000)
    return true
  }

  fun stop() { finish?.invoke() }
  fun cancel() {
    generation++
    main.removeCallbacksAndMessages(null)
    capture?.cancel()
    capture = null
    finish = null
    transcriber?.cancel()
    AssistantInteraction.setBusy("speech-input", false)
  }
  fun close() { cancel(); worker.shutdown() }
}
