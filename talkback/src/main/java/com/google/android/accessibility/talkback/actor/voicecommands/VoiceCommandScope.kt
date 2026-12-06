package com.google.android.accessibility.talkback.actor.voicecommands

object VoiceCommandScope {
  @JvmStatic fun cancel(text: String): Boolean = Regex("^(huy|dung|thoi|xong)( (lai|yeu cau|tac vu|tro ly))?$|^khong lam nua$")
    .matches(plain(text))

  @JvmStatic fun negatedAction(text: String): Boolean =
    Regex("^(dung|khong|chua)(?: (?:hay|giup|ho|toi|minh))* (mo|goi|gui|xoa|bat|tat|tang|giam|chuyen|dat)\\b")
      .containsMatchIn(plain(text))

  private fun plain(text: String) = VoiceCommandMatcher.stripDiacritics(VoiceCommandMatcher.normalize(text))
}
