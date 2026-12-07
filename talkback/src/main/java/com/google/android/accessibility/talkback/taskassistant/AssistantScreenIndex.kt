package com.google.android.accessibility.talkback.taskassistant

object AssistantScreenIndex {
  fun items(screen: TaskScreen): List<TaskNode> = AssistantRuntimeBridge.call("AssistantScreenIndex", "items", screen)
  fun describe(screen: TaskScreen): String = AssistantRuntimeBridge.call("AssistantScreenIndex", "describe", screen)
}
