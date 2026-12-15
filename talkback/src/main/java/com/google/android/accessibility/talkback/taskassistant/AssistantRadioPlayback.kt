package com.google.android.accessibility.talkback.taskassistant

import org.json.JSONObject

internal object AssistantRadioPlayback {
  private val transportTools = setOf(
    "tool:meridian_radio/radio_toggle_pause",
    "tool:meridian_radio/radio_stop",
    "tool:meridian_radio/radio_now_playing",
  )
  private val legacyIdle = setOf(
    "Hiện không có kênh Radio hay Truyền hình nào đang phát",
    "Hiện chưa có kênh nào đang phát",
    "Không có kênh Radio nào đang phát",
  )

  fun isSilent(tool: String, result: JSONObject): Boolean {
    if (tool !in transportTools) return false
    val reply = result.optString("message").trim().trimEnd('.')
    return (reply.isEmpty() && result.optJSONObject("data")?.optString("radio_playback") == "idle") ||
      legacyReply(reply)
  }

  fun silenceLegacyShortcut(plugin: String, command: String, output: String): Boolean =
    plugin == "meridian_radio" && command in setOf("stop_radio", "announce_now_playing") &&
      legacyReply(output)

  private fun legacyReply(output: String): Boolean {
    val reply = output.trim().trimEnd('.')
    return legacyIdle.any { reply.equals(it, ignoreCase = true) }
  }

  fun normalize(tool: String, result: JSONObject) {
    if (isSilent(tool, result)) {
      result.put("status", "success").put("message", "").put("data", JSONObject().put("radio_playback", "idle"))
    }
  }
}
