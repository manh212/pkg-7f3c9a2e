package com.google.android.accessibility.talkback.actor.voicecommands

object VoiceBrightnessIntent {
  fun parse(text: String): VoiceControlIntent.Adjustment? {
    val plain = VoiceCommandMatcher.stripDiacritics(VoiceCommandMatcher.normalize(text))
    val target = Regex("\\b(do sang(?: man hinh)?|anh sang man hinh)\\b")
    if (!target.containsMatchIn(plain)) return null
    if (Regex("[-−]\\s*\\d").containsMatchIn(text)) {
      return VoiceControlIntent.Adjustment(null, problem = "Mức phần trăm không được âm")
    }
    return VoiceControlIntent.parse(target.replace(plain, "am luong"))
  }
}
