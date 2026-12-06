package com.google.android.accessibility.talkback.taskassistant

import android.app.DirectAction
import android.os.Build
import android.os.CancellationSignal
import android.os.Handler
import android.os.Looper
import android.service.voice.VoiceInteractionSession
import java.util.concurrent.Executor

object MeridianDirectActions {
  private val main = Handler(Looper.getMainLooper())
  private val executor = Executor { main.post(it) }
  private var session: VoiceInteractionSession? = null
  private var activity: VoiceInteractionSession.ActivityId? = null
  private var sourcePackage = ""
  private var token = -1L
  private var revision = 0L
  private var executionGeneration = 0L
  private var actions = emptyList<DirectAction>()
  private var pending: CancellationSignal? = null
  private var completion: ((Boolean) -> Unit)? = null

  @Synchronized fun discover(owner: VoiceInteractionSession, id: VoiceInteractionSession.ActivityId, packageName: String, contextToken: Long) {
    if (Build.VERSION.SDK_INT < 29 || packageName.isBlank()) return
    clear()
    session = owner; activity = id; sourcePackage = packageName; token = contextToken
    refresh(owner, id, contextToken)
  }

  @Synchronized fun refresh(owner: VoiceInteractionSession, id: VoiceInteractionSession.ActivityId, contextToken: Long) {
    if (Build.VERSION.SDK_INT < 29 || owner !== session || id != activity || contextToken != token) return
    revision++
    val version = revision
    actions = emptyList()
    runCatching {
      owner.requestDirectActions(id, null, executor) { result -> synchronized(this) {
        if (version == revision && contextToken == token && token == MeridianAssistContext.token()) {
          actions = result.filter { it.id.isNotBlank() && it.id.length <= 256 }.take(20)
        }
      } }
    }
  }

  @Synchronized fun nodes(packageName: String): List<TaskNode> {
    if (Build.VERSION.SDK_INT < 29 || sourcePackage != packageName || token != MeridianAssistContext.token()) return emptyList()
    return actions.mapIndexed { index, action -> TaskNode("direct_${revision}_$index", action.id, "", "DirectAction", setOf("direct_action")) }
  }

  @android.annotation.SuppressLint("NewApi")
  @Synchronized fun perform(packageName: String, node: String, done: (Boolean) -> Unit) {
    cancelPending()
    val execution = executionGeneration
    main.post {
      if (execution != executionGeneration) { done(false); return@post }
      val item = synchronized(this) {
        val nodes = nodes(packageName)
        val index = nodes.indexOfFirst { it.id == node }
        if (index < 0 || session == null || Build.VERSION.SDK_INT < 29) null else session!! to actions[index]
      }
      if (item == null) { done(false); return@post }
      if (!AssistantAvailability.available(item.first.context) ||
        item.first.context.getSystemService(android.app.KeyguardManager::class.java)?.isKeyguardLocked == true) {
        done(false); return@post
      }
      val version = revision
      val signal = CancellationSignal()
      pending = signal
      completion = done
      val finish: (Boolean) -> Unit = { success ->
        val callback = completion
        completion = null
        pending = null
        callback?.invoke(success && version == revision)
      }
      main.postDelayed({ if (pending === signal) { signal.cancel(); finish(false) } }, 10_000L)
      runCatching {
        item.first.performDirectAction(item.second, null, signal, executor) { _ -> if (pending === signal) finish(true) }
      }.onFailure { if (pending === signal) finish(false) }
    }
  }

  @Synchronized fun cancelPending() {
    executionGeneration++
    pending?.cancel(); pending = null
    val callback = completion; completion = null
    callback?.invoke(false)
  }

  @Synchronized fun clear() {
    revision++
    cancelPending()
    actions = emptyList(); sourcePackage = ""; token = -1
    session = null; activity = null
  }
}
