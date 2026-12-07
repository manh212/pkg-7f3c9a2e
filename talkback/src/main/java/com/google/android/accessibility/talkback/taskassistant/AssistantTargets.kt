package com.google.android.accessibility.talkback.taskassistant

import org.json.JSONObject

object AssistantTargets {
  data class Match(val node: TaskNode, val uncertain: Boolean)
  fun score(wanted: String, node: TaskNode): Int = AssistantRuntimeBridge.call<Int>("AssistantTargets", "score", wanted, node)
  fun find(screen: TaskScreen, step: TaskStep): Match? = AssistantRuntimeBridge.call<Match?>("AssistantTargets", "find", screen, step)
}
