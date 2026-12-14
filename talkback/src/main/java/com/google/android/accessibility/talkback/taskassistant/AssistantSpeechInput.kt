package com.google.android.accessibility.talkback.taskassistant

import com.google.android.accessibility.talkback.appstore.MeridianReaderGate
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.google.android.accessibility.talkback.assistantvoice.AssistantSoundEffects
import com.google.android.accessibility.talkback.dictation.AudioCapture
import com.google.android.accessibility.talkback.dictation.SpeechTranscriber
import com.google.android.libraries.accessibility.utils.log.LogUtils
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.function.Consumer

class AssistantSpeechInput internal constructor(
  private val context: Context,
  private val detectorFactory: (Context) -> AssistantVoiceActivity,
  private val preparationExecutor: Executor?,
) {
  constructor(context: Context) : this(context, { app ->
    val file = AssistantRecognition.voiceActivityModel(app)
      ?: error("Hãy cập nhật Trợ lý Meridian trong Kho để nhận biết khi ngừng nói")
    AssistantVoiceActivity(SileroSpeechProbability(file))
  }, null)

  private val main = Handler(Looper.getMainLooper())
  private val timers = Handler(Looper.getMainLooper())
  private val worker = Executors.newSingleThreadExecutor()
  private var capture: CaptureSession? = null
  private var captureStateListener: Consumer<Boolean>? = null
  @Volatile private var transcriber: SpeechTranscriber? = null
  @Volatile private var generation = 0L
  private var finish: (() -> Unit)? = null
  private var stopWatching: Runnable? = null

  private fun stopWatchingReader() {
    stopWatching?.run()
    stopWatching = null
  }

  private class CaptureSession(val listener: Consumer<Boolean>?) {
    var recorder: AudioCapture? = null
    var detector: AssistantVoiceActivity? = null
    var started = false
    var ended = false
    var feedbackToken = 0L
    var startedAt = 0L
    @Volatile var lastSpeechAt = 0L
    var lastTraceAt = 0L
  }

  fun setCaptureStateListener(listener: Consumer<Boolean>?) { captureStateListener = listener }
  fun startText(done: Consumer<String?>): Boolean = start { done.accept(it.getOrNull()) }

  fun start(done: (Result<String>) -> Unit): Boolean {
    cancel()
    if (!MeridianReaderGate.isEnabled(context) || !AssistantRecognition.ready(context)) return false
    val token = generation
    stopWatching = MeridianReaderGate.watch(context) { if (generation == token) cancel() }
    val session = CaptureSession(captureStateListener)
    capture = session
    AssistantInteraction.setBusy("speech-input", true)
    trace("turn=$token; phase=preparing")

    fun stop(reason: String) {
      if (token != generation || capture !== session) return
      val recorder = session.recorder
      if (recorder == null) {
        cancel()
        done(Result.failure(IllegalStateException("Micro chưa sẵn sàng. Hãy thử lại")))
        return
      }
      capture = null
      finish = null
      timers.removeCallbacksAndMessages(null)
      trace("turn=$token; stop=$reason; elapsed=${SystemClock.uptimeMillis() - session.startedAt}; silence=${SystemClock.uptimeMillis() - session.lastSpeechAt}")
      timers.postDelayed({
        if (token == generation) {
          cancel()
          done(Result.failure(IllegalStateException("Nhận giọng nói quá lâu. Hãy thử lại")))
        }
      }, 45_000)
      recorder.stop { pcm ->
        runCatching { session.detector?.close() }
        main.post {
          captureEnded(session)
          if (token != generation) return@post
          worker.execute {
            val result = runCatching {
              check(token == generation && MeridianReaderGate.isEnabled(context)) { "Đã hủy" }
              val engine = AssistantRecognition.newEngine(context)
                ?: error("Hãy cập nhật Trợ lý Meridian trong Kho ứng dụng")
              transcriber = engine
              try {
                if (token != generation || !MeridianReaderGate.isEnabled(context)) { engine.cancel(); error("Đã hủy") }
                engine.transcribe(AudioCapture.toFloats(pcm), "vi")?.trim()
                  ?.takeIf(AssistantLanguage::usable) ?: error("Chưa nghe rõ, hãy nói lại.")
              } finally {
                if (transcriber === engine) transcriber = null
              }
            }
            main.post {
              if (token == generation) {
                timers.removeCallbacksAndMessages(null)
                AssistantInteraction.setBusy("speech-input", false)
                trace("turn=$token; phase=result; success=${result.isSuccess}")
                stopWatchingReader()
                if (MeridianReaderGate.isEnabled(context)) done(result)
              }
            }
          }
        }
      }
    }

    finish = { stop("manual") }
    (preparationExecutor ?: worker).execute {
      val prepared = runCatching {
        AssistantRuntimeBridge.refresh()
        detectorFactory(context)
      }
      main.post {
        if (token != generation || capture !== session) { prepared.getOrNull()?.close(); return@post }
        if (!MeridianReaderGate.isEnabled(context)) { prepared.getOrNull()?.close(); cancel(); return@post }
        if (prepared.isFailure) {
          stopWatchingReader()
          capture = null
          finish = null
          AssistantInteraction.setBusy("speech-input", false)
          trace("turn=$token; phase=prepare_failed; error=${prepared.exceptionOrNull()?.javaClass?.simpleName}")
          done(Result.failure(prepared.exceptionOrNull()!!))
          return@post
        }
        val detector = prepared.getOrThrow()
        session.detector = detector
        val endpoint = AssistantSpeechEndpoint(SystemClock.uptimeMillis())
        val recorder = AudioCapture(
          onLimit = { main.post { stop("capture_limit_or_failure") } },
          onSpeech = {
            if (token == generation) {
              session.lastSpeechAt = SystemClock.uptimeMillis()
              endpoint.speech(session.lastSpeechAt)
            }
          },
          speechClassifier = { pcm, length ->
            val speech = detector.accept(pcm, length)
            val now = SystemClock.uptimeMillis()
            if (now - session.lastTraceAt >= 1000L) {
              session.lastTraceAt = now
              trace("turn=$token; vad=$speech; probability=${detector.probability}; levelDb=${detector.levelDb.toInt()}; noiseDb=${detector.noiseDb.toInt()}")
            }
            speech
          },
        )
        session.recorder = recorder
        if (!recorder.start()) {
          stopWatchingReader()
          capture = null
          finish = null
          detector.close()
          AssistantInteraction.setBusy("speech-input", false)
          trace("turn=$token; phase=microphone_failed")
          done(Result.failure(IllegalStateException("Không mở được micro. Hãy thử lại")))
          return@post
        }
        session.startedAt = SystemClock.uptimeMillis()
        session.lastSpeechAt = session.startedAt
        session.started = true
        session.listener?.accept(true)
        session.feedbackToken = AssistantSoundEffects.captureStarted(context)
        trace("turn=$token; phase=listening; detector=silero")
        val silence = object : Runnable {
          override fun run() {
            if (capture !== session || token != generation) return
            if (endpoint.shouldFinish(SystemClock.uptimeMillis())) stop("speech_ended")
            else timers.postDelayed(this, 100)
          }
        }
        timers.post(silence)
      }
    }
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
    stopWatchingReader()
    generation++
    timers.removeCallbacksAndMessages(null)
    val session = capture
    capture = null
    finish = null
    session?.recorder?.stop {
      runCatching { session.detector?.close() }
      main.post { captureEnded(session) }
    }
    if (session != null) trace("turn=${generation - 1}; stop=cancelled; started=${session.started}")
    transcriber?.cancel()
    AssistantInteraction.setBusy("speech-input", false)
  }

  fun close() { cancel(); worker.shutdown() }

  companion object {
    private val history = ArrayDeque<String>()
    private fun trace(value: String) {
      synchronized(history) {
        history.addLast("${System.currentTimeMillis()} $value")
        while (history.size > 48) history.removeFirst()
      }
      LogUtils.d("AssistantSpeechInput", "%s", value)
    }
    @JvmStatic fun diagnostics(): String = synchronized(history) { history.joinToString("\n") }
  }
}
