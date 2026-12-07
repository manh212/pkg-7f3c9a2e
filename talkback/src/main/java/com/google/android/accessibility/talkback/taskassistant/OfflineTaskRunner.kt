package com.google.android.accessibility.talkback.taskassistant

import android.os.Handler
import android.view.accessibility.AccessibilityEvent
import com.google.android.accessibility.talkback.TalkBackService
import java.util.concurrent.Executor

interface AssistantOfflineSession {
  val active: Boolean
  fun diagnostics(): String
  fun start(goal: String): Boolean
  fun event(event: AccessibilityEvent)
  fun cancel()
  fun revise(text: String): Boolean
}

internal class OfflineTaskRunner(
  private val service: TalkBackService,
  private val main: Handler,
  private val worker: Executor,
  private val reader: TaskScreenReader,
  private val canOperate: () -> Boolean,
  private val announce: (String) -> Unit,
  private val apps: () -> List<TaskApp> = { emptyList() },
  private val askConfirm: ((String, () -> Unit) -> Boolean)? = null,
  private val onTailHandoff: ((String) -> Unit)? = null,
  private val quickVoice: (String, (Boolean) -> Unit) -> Boolean = { command, completion ->
    service.processVoiceCommandFromAssistant(command) { completion(it) }
  },
  private val cancelQuickVoice: () -> Unit = { service.cancelVoiceCommandFromAssistant() },
) {
  private var current: AssistantOfflineSession? = null
  private fun session(): AssistantOfflineSession? = current ?: AssistantRuntimeBridge.available()?.offline(
    service, main, worker, reader, canOperate, announce, apps, askConfirm, onTailHandoff, quickVoice, cancelQuickVoice,
  )?.also { current = it }
  val active: Boolean get() = current?.active == true
  fun diagnostics(): String = current?.diagnostics().orEmpty()
  fun start(goal: String): Boolean = session()?.start(goal) == true
  fun revise(text: String): Boolean = current?.revise(text) == true
  fun event(event: AccessibilityEvent) { current?.event(event) }
  fun cancel() { current?.cancel(); current = null }
}

