package com.google.android.accessibility.talkback.actor.voicecommands

object VoiceUtilityIntent {
  enum class Target { LOGS, SUPPORT_LOG, CALL_RECORDER, ACCESSIBILITY }
  @JvmStatic fun parse(text: String): Target? {
    val value = VoiceCommandMatcher.stripDiacritics(VoiceCommandMatcher.normalize(text))
      .replace(Regex("\\b(hay|giup|gium|ho|toi|minh|nhe)\\b"), " ").replace(Regex("\\s+"), " ").trim()
    if (Regex("\\b(khong|dung|chua)\\b").containsMatchIn(value)) return null
    if (Regex("^(mo|xem|vao)\\b").containsMatchIn(value)) {
      if (Regex("^(mo|xem|vao) (?:phan )?nhat ky(?: go loi)?$").matches(value)) return Target.LOGS
      if (Regex("^(mo|xem|vao) (?:phan )?ghi am cuoc goi$").matches(value)) return Target.CALL_RECORDER
    }
    if (Regex("^gui (?:ban )?nhat ky(?: moi nhat)? (?:cho|den) nha phat trien$").matches(value)) return Target.SUPPORT_LOG
    if (Regex("^(bat|mo) talkback$").matches(value)) return Target.ACCESSIBILITY
    return null
  }
}
