package com.google.android.accessibility.talkback.actor.voicecommands

object VoiceUtilityIntent {
  enum class Target { LOGS, SUPPORT_LOG, CALL_RECORDER, ACCESSIBILITY }
  @JvmStatic fun parse(text: String): Target? {
    val value = VoiceCommandMatcher.stripDiacritics(VoiceCommandMatcher.normalize(text))
      .replace(Regex("\\b(hay|giup|gium|ho|toi|minh|nhe)\\b"), " ").replace(Regex("\\s+"), " ").trim()
    if (Regex("\\b(khong|dung|chua)\\b").containsMatchIn(value)) return null
    if (Regex("^(mo|xem|vao)\\b").containsMatchIn(value)) {
      if (Regex("\\bnhat ky\\b").containsMatchIn(value)) return Target.LOGS
      if (Regex("\\bghi am cuoc goi\\b").containsMatchIn(value)) return Target.CALL_RECORDER
    }
    if (value.startsWith("gui ") && value.contains("nhat ky") && value.contains("nha phat trien")) return Target.SUPPORT_LOG
    if (Regex("^(bat|mo) talkback$").matches(value)) return Target.ACCESSIBILITY
    return null
  }
}
