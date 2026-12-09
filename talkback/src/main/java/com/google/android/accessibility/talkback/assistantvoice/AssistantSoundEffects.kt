package com.google.android.accessibility.talkback.assistantvoice

import android.content.Context
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.annotation.Keep
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.TalkBackService
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

@Keep
object AssistantSoundEffects {
  private const val AI_PULSE_INTERVAL_MS = 3_600L
  private const val CAPTURE_END_GAP_MS = 200L

  @Keep
  enum class Sound(val rawResId: Int, val volume: Float) {
    WAKE_WARM(R.raw.asst_wake_warm, 0.88f),
    WAKE_QUICK(R.raw.asst_wake_quick, 0.84f),
    LISTEN_START(R.raw.asst_listen_start, 0.88f),
    LISTEN_END(R.raw.asst_listen_end, 0.88f),
    ACTION_EXEC(R.raw.asst_action_exec, 0.78f),
    SUCCESS(R.raw.asst_success, 0.86f),
    ERROR(R.raw.asst_error, 0.84f),
    CANCEL(R.raw.asst_cancel, 0.80f),
    AI_WAKE(R.raw.asst_ai_wake, 0.88f),
    AI_THINKING_PULSE(R.raw.asst_ai_thinking, 0.65f),
    AI_STEP(R.raw.asst_ai_step, 0.76f),
    AI_DONE(R.raw.asst_ai_done, 0.88f),
    AI_ERROR(R.raw.asst_ai_error, 0.84f),
  }

  private val mainHandler = Handler(Looper.getMainLooper())
  private val captureSequence = AtomicLong()
  private val terminalSequence = AtomicLong()
  private val captureLock = Any()
  private val captures = mutableSetOf<Long>()
  private var pendingTerminal: Pair<Context, String>? = null
  private var lastCaptureEndedAt = -CAPTURE_END_GAP_MS
  private val thinkingPulseActive = AtomicBoolean(false)
  @Volatile private var pulseContext: Context? = null

  private val pulseRunnable = object : Runnable {
    override fun run() {
      if (!thinkingPulseActive.get()) return
      val context = pulseContext ?: return
      play(context, Sound.AI_THINKING_PULSE)
      if (thinkingPulseActive.get()) mainHandler.postDelayed(this, AI_PULSE_INTERVAL_MS)
    }
  }

  @Keep
  @JvmStatic
  fun play(context: Context, sound: Sound) {
    if (isInActiveCall(context.applicationContext)) return
    TalkBackService.getInstance()?.playOriginalEarcon(sound.rawResId, sound.volume)
  }

  fun captureStarted(context: Context): Long {
    val token = captureSequence.incrementAndGet()
    synchronized(captureLock) {
      captures.add(token)
      pendingTerminal = null
      terminalSequence.incrementAndGet()
    }
    stopAiThinkingPulse()
    play(context, Sound.LISTEN_START)
    return token
  }

  fun captureEnded(context: Context, token: Long) {
    val latest: Boolean
    val terminal = synchronized(captureLock) {
      if (!captures.remove(token)) return
      latest = token == captureSequence.get()
      if (latest) lastCaptureEndedAt = SystemClock.uptimeMillis()
      if (captures.isEmpty()) pendingTerminal.also { pendingTerminal = null } else null
    }
    if (latest) play(context, Sound.LISTEN_END)
    terminal?.let { reportEvent(it.first, it.second) }
  }

  @Keep
  @JvmStatic
  fun reportEvent(context: Context, event: String) {
    when (event) {
      "waiting" -> stopAiThinkingPulse()
      "processing" -> {
        play(context, Sound.ACTION_EXEC)
        startAiThinkingPulse(context)
      }
      "success", "error", "cancel" -> {
        stopAiThinkingPulse()
        val token: Long
        val delay: Long
        synchronized(captureLock) {
          if (captures.isNotEmpty()) {
            pendingTerminal = context.applicationContext to event
            return
          }
          token = terminalSequence.incrementAndGet()
          delay = (lastCaptureEndedAt + CAPTURE_END_GAP_MS - SystemClock.uptimeMillis())
            .coerceAtLeast(0L)
        }
        val sound = when (event) {
          "success" -> Sound.SUCCESS
          "error" -> Sound.ERROR
          else -> Sound.CANCEL
        }
        if (delay == 0L) play(context, sound)
        else mainHandler.postDelayed({
          if (terminalSequence.get() == token) play(context, sound)
        }, delay)
      }
    }
  }

  @JvmStatic
  fun startAiThinkingPulse(context: Context) {
    pulseContext = context.applicationContext
    if (thinkingPulseActive.compareAndSet(false, true)) {
      mainHandler.removeCallbacks(pulseRunnable)
      mainHandler.postDelayed(pulseRunnable, AI_PULSE_INTERVAL_MS)
    }
  }

  @JvmStatic
  fun stopAiThinkingPulse() {
    thinkingPulseActive.set(false)
    pulseContext = null
    mainHandler.removeCallbacks(pulseRunnable)
  }

  private fun isInActiveCall(context: Context): Boolean = runCatching {
    val manager = context.getSystemService(AudioManager::class.java) ?: return false
    manager.mode == AudioManager.MODE_IN_CALL ||
      manager.mode == AudioManager.MODE_IN_COMMUNICATION ||
      manager.mode == AudioManager.MODE_RINGTONE
  }.getOrDefault(false)
}
