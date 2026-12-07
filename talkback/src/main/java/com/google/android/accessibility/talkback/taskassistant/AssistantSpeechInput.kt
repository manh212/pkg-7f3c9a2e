package com.google.android.accessibility.talkback.taskassistant

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.google.android.accessibility.talkback.assistantvoice.AssistantSoundEffects
import com.google.android.accessibility.talkback.dictation.AudioCapture
import com.google.android.accessibility.talkback.dictation.SpeechTranscriber
import java.util.concurrent.Executors
import java.util.function.Consumer

class AssistantSpeechInput(private val context: Context) {
  private val main = Handler(Looper.getMainLooper())
  private val timers = Handler(Looper.getMainLooper())
  private val worker = Executors.newSingleThreadExecutor()
  private var capture: CaptureSession? = null
  private var captureStateListener: Consumer<Boolean>? = null
  @Volatile private var transcriber: SpeechTranscriber? = null
  @Volatile private var generation = 0L
  private var lastSpeech = 0L
  private var heardSpeech = false
  private var finish: (() -> Unit)? = null

  private class CaptureSession(val listener: Consumer<Boolean>?) {
    lateinit var recorder: AudioCapture
    var started = false
    var ended = false
    var feedbackToken = 0L
  }

  fun setCaptureStateListener(listener: Consumer<Boolean>?) {
    captureStateListener = listener
  }

  fun startText(done: Consumer<String?>): Boolean = start { done.accept(it.getOrNull()) }

  fun start(done: (Result<String>) -> Unit): Boolean {
    cancel()
    if (!AssistantRecognition.ready(context)) return false
    val token = generation
    val session = CaptureSession(captureStateListener)
    AssistantInteraction.setBusy("speech-input", true)
    lastSpeech = SystemClock.uptimeMillis()
    heardSpeech = false

    fun stop() {
      if (token != generation || capture !== session) return
      capture = null
      finish = null
      timers.removeCallbacksAndMessages(null)
      timers.postDelayed({
        if (token == generation) {
          cancel()
          done(Result.failure(IllegalStateException("Nhận giọng nói quá lâu. Hãy thử lại")))
        }
      }, 45_000)
      session.recorder.stop { pcm ->
        main.post {
          captureEnded(session)
          if (token != generation) return@post
          worker.execute {
            val result = runCatching {
              check(token == generation) { "Đã hủy" }
              val engine = AssistantRecognition.newEngine(context)
                ?: error("Hãy cập nhật Trợ lý Meridian trong Kho ứng dụng")
              transcriber = engine
              try {
                if (token != generation) {
                  engine.cancel()
                  error("Đã hủy")
                }
                engine.transcribe(AudioCapture.toFloats(pcm), "vi")?.trim()
                  ?.takeIf { it.isNotEmpty() } ?: error("Chưa nghe rõ, hãy nói lại.")
              } finally {
                if (transcriber === engine) transcriber = null
              }
            }
            main.post {
              if (token == generation) {
                timers.removeCallbacksAndMessages(null)
                AssistantInteraction.setBusy("speech-input", false)
                done(result)
              }
            }
          }
        }
      }
    }

    finish = ::stop
    session.recorder = AudioCapture(
      onLimit = { main.post { stop() } },
      onSpeech = {
        main.post {
          if (token == generation) {
            heardSpeech = true
            lastSpeech = SystemClock.uptimeMillis()
          }
        }
      },
    )
    capture = session
    if (!session.recorder.start()) {
      capture = null
      cancel()
      return false
    }
    session.started = true
    session.listener?.accept(true)
    session.feedbackToken = AssistantSoundEffects.captureStarted(context)
    val silence = object : Runnable {
      override fun run() {
        if (capture !== session || token != generation) return
        val elapsed = SystemClock.uptimeMillis() - lastSpeech
        if (elapsed > if (heardSpeech) 1500L else 8000L) stop()
        else timers.postDelayed(this, 200)
      }
    }
    timers.post(silence)
    timers.postDelayed({ stop() }, 20_000)
    return true
  }

  private fun captureEnded(session: CaptureSession) {
    if (!session.started || session.ended) return
    session.ended = true
    session.listener?.accept(false)
    AssistantSoundEffects.captureEnded(context, session.feedbackToken)
  }

  fun stop() { finish?.invoke() }

  fun cancel() {
    generation++
    timers.removeCallbacksAndMessages(null)
    val session = capture
    capture = null
    finish = null
    session?.recorder?.stop { main.post { captureEnded(session) } }
    transcriber?.cancel()
    AssistantInteraction.setBusy("speech-input", false)
  }

  fun close() {
    cancel()
    worker.shutdown()
  }
}
