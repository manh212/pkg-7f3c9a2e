package com.google.android.accessibility.talkback.taskassistant

interface AssistantSpeechTurn {
  fun speech(now: Long)
  fun shouldFinish(now: Long): Boolean
}

internal class AssistantSpeechEndpoint(startedAt: Long) :
  AssistantSpeechTurn by AssistantRuntimeBridge.runtime().speechTurn(startedAt)
