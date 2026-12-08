package com.google.android.accessibility.talkback.taskassistant

enum class TaskState { IDLE, OBSERVING, PLANNING, EXECUTING, ASKING, CONFIRMING, PAUSED, FINISHED, FAILED, CANCELLED }

enum class TaskExecution { PERFORMED, STALE, FAILED, AMBIGUOUS }

interface TaskHost {
  fun observe(done: (Result<TaskScreen>) -> Unit)
  fun createPrompt(goal: String, screen: TaskScreen, apps: List<TaskApp>, history: List<String>): String =
    TaskProtocol.prompt(goal, screen, apps, history)
  fun toolResult(): String? = null
  fun plan(prompt: String, done: (Result<String>) -> Unit)
  fun resolve(screen: TaskScreen, step: TaskStep): TaskStep? = step
  fun execute(screen: TaskScreen, step: TaskStep, done: (TaskExecution) -> Unit)
  fun ask(question: String, done: (String?) -> Unit) { done(null) }
  fun confirm(question: String, done: (Boolean) -> Unit) { done(false) }
  fun monotonicMillis(): Long = System.nanoTime() / 1_000_000L
  fun changed(state: TaskState, message: String)
  fun cancelOperations()
}

interface AssistantTaskSession {
  val state: TaskState
  val goal: String
  val message: String
  val busy: Boolean
  val active: Boolean
  fun start(request: String)
  fun pause()
  fun resume()
  fun cancel()
}

class TaskEngine(host: TaskHost, apps: List<TaskApp>, conversation: List<String> = emptyList()) :
  AssistantTaskSession by AssistantRuntimeBridge.runtime().engine(host, apps, conversation)
