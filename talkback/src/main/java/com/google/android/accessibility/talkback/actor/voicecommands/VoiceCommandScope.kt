package com.google.android.accessibility.talkback.actor.voicecommands

object VoiceCommandScope {
  @JvmStatic fun cancel(text: String): Boolean {
    val value = plain(text).replace(Regex("\\b(ban|hay|vui long|lam on|giup|ho|gium|toi|minh|nhe|voi)\\b"), " ")
      .replace(Regex("\\s+"), " ").trim()
    return Regex("^(huy|dung|thoi|xong)( (lai|yeu cau|tac vu|nhiem vu|tro ly|tin nhan|cuoc goi|nghe))?$|^khong lam nua$")
      .matches(value)
  }

  @JvmStatic fun negatedAction(text: String): Boolean =
    Regex("^(dung|khong|chua)(?: (?:hay|giup|ho|toi|minh))* (mo|goi|gui|xoa|bat|tat|tang|giam|chuyen|dat)\\b")
      .containsMatchIn(plain(text))

  private fun plain(text: String) = VoiceCommandMatcher.stripDiacritics(VoiceCommandMatcher.normalize(text))
}
