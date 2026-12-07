package com.google.android.accessibility.talkback.taskassistant

import org.json.JSONObject

object TaskPrompt {
  const val MAX_LOCAL_BYTES = 16_000
  fun local(goal: String, screen: TaskScreen, apps: List<TaskApp>, history: List<String>): String = AssistantRuntimeBridge.call<String>("TaskPrompt", "local", goal, screen, apps, history)
}
