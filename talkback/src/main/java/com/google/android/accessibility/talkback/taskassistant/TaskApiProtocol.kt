package com.google.android.accessibility.talkback.taskassistant

import org.json.JSONObject

object TaskApiProtocol {
  fun geminiUrl(model: String): String = AssistantRuntimeBridge.call<String>("TaskApiProtocol", "geminiUrl", model)
  fun geminiRequest(prompt: String, model: String = "gemini", conversationOnly: Boolean = false): JSONObject = AssistantRuntimeBridge.call<JSONObject>("TaskApiProtocol", "geminiRequest", prompt, model, conversationOnly)
  fun response(json: JSONObject, gemini: Boolean): String = AssistantRuntimeBridge.call<String>("TaskApiProtocol", "response", json, gemini)
}
