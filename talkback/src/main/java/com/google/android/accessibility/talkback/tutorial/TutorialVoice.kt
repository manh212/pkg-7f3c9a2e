package com.google.android.accessibility.talkback.tutorial

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.google.android.accessibility.talkback.Feedback
import com.google.android.accessibility.talkback.TalkBackService
import com.google.android.accessibility.talkback.assistantvoice.AssistantVoiceSpeaker
import com.google.android.accessibility.utils.Performance.EVENT_ID_UNTRACKED
import com.google.android.accessibility.utils.output.SpeechController

object TutorialVoice {
  private val handler = Handler(Looper.getMainLooper())
  private var pendingSpeak: Runnable? = null

  @JvmStatic
  fun warmUp(context: Context) {
    runCatching { AssistantVoiceSpeaker.get(context.applicationContext).warmUp() }
  }

  @JvmStatic
  fun speak(
    context: Context,
    text: String,
    interrupt: Boolean = true,
    delayMs: Long = 0L,
    onDone: (() -> Unit)? = null,
  ) {
    val clean = text.trim()
    if (clean.isEmpty()) {
      onDone?.invoke()
      return
    }
    cancelPending()
    val app = context.applicationContext
    val task = Runnable {
      pendingSpeak = null
      speakNowInternal(app, clean, interrupt, onDone)
    }
    if (delayMs > 0L) {
      pendingSpeak = task
      handler.postDelayed(task, delayMs)
    } else {
      task.run()
    }
  }

  @JvmStatic
  fun speakAfterFocus(
    context: Context,
    text: String,
    delayMs: Long = FOCUS_SETTLE_DELAY_MS,
    onDone: (() -> Unit)? = null,
  ) {
    speak(context, text, interrupt = false, delayMs = delayMs, onDone = onDone)
  }

  @JvmStatic
  fun prefetch(context: Context, texts: List<String>) {
    if (texts.isEmpty()) return
    runCatching {
      val speaker = AssistantVoiceSpeaker.get(context.applicationContext)
      if (speaker.isAvailable()) {
        speaker.prefetch(*texts.toTypedArray())
      }
    }
  }

  @JvmStatic
  fun stop(context: Context) {
    cancelPending()
    runCatching {
      AssistantVoiceSpeaker.get(context.applicationContext).stop(AssistantVoiceSpeaker.OWNER_TUTORIAL)
    }
  }

  @JvmStatic
  fun isSpeaking(): Boolean {
    val serviceSpeaking = runCatching { TalkBackService.getInstance()?.speechController?.isSpeaking == true }.getOrDefault(false)
    return serviceSpeaking || pendingSpeak != null
  }

  private fun cancelPending() {
    pendingSpeak?.let { handler.removeCallbacks(it) }
    pendingSpeak = null
  }

  private fun speakNowInternal(
    app: Context,
    text: String,
    interrupt: Boolean,
    onDone: (() -> Unit)?,
  ) {
    val speaker = runCatching { AssistantVoiceSpeaker.get(app) }.getOrNull()
    val serviceSpeaking = runCatching { TalkBackService.getInstance()?.speechController?.isSpeaking == true }.getOrDefault(false)
    val canUseAssistant =
      speaker != null &&
        runCatching { speaker.isAvailable() }.getOrDefault(false) &&
        !serviceSpeaking
    if (canUseAssistant && speaker != null) {
      val used =
        runCatching {
          speaker.speak(
            ownerToken = AssistantVoiceSpeaker.OWNER_TUTORIAL,
            text = text,
            interrupt = interrupt,
            onDone = onDone,
          )
        }.getOrDefault(false)
      if (used) {
        return
      }
    }
    val service = TalkBackService.getInstance()
    if (service != null) {
      val queueMode =
        if (interrupt) SpeechController.QUEUE_MODE_INTERRUPT else SpeechController.QUEUE_MODE_QUEUE
      val options =
        SpeechController.SpeakOptions.create()
          .setQueueMode(queueMode)
          .setCompletedAction { _ -> handler.post { onDone?.invoke() } }
      runCatching {
        service.speechController.speak(text, EVENT_ID_UNTRACKED, options)
        return
      }
    }
    val feedback = TutorialHooks.feedback
    if (feedback != null) {
      val queueMode =
        if (interrupt) SpeechController.QUEUE_MODE_INTERRUPT else SpeechController.QUEUE_MODE_QUEUE
      val options =
        SpeechController.SpeakOptions.create()
          .setQueueMode(queueMode)
          .setCompletedAction { _ -> handler.post { onDone?.invoke() } }
      runCatching {
        if (feedback.returnFeedback(EVENT_ID_UNTRACKED, Feedback.speech(text, options))) return
      }
    }
    if (onDone != null) {
      val estimated = (text.length * 45L).coerceIn(1400L, 6500L)
      handler.postDelayed({ onDone.invoke() }, estimated)
    }
  }

  private const val FOCUS_SETTLE_DELAY_MS = 650L
}
