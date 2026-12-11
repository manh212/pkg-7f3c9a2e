package com.google.android.accessibility.talkback.actor.voicecommands

import java.text.Normalizer
import java.util.Locale

object VoiceCommandPoliteness {
  private const val ACTION_VERBS =
    "mo|vao|bat|tat|tang|giam|chuyen|di chuyen|dat|them|doc|xem|cuon|vuot|goi|nhan|gui|tim|chup|khoa|hen|quay|tro|ve|xoa|sao chep|chep"

  @JvmStatic fun clean(text: String): String {
    var raw = Normalizer.normalize(text.trim(), Normalizer.Form.NFC).replace(Regex("\\s+"), " ")
    fun folded() = VoiceCommandMatcher.stripDiacritics(raw.lowercase(Locale.ROOT))
    val prefix =
      Regex("^(?:(?:meridian oi |tro ly oi |ban |hay |vui long |lam on |giup toi |giup minh |gium toi |gium minh |cho toi |cho minh ))+")
        .find(folded())
    if (prefix != null) raw = raw.substring(prefix.range.last + 1).trim()
    if (!Regex("^($ACTION_VERBS)\\b").containsMatchIn(folded())) return text.trim()
    val interior = Regex("^($ACTION_VERBS) ((?:giup|ho|gium)(?: (?:toi|minh))? )+").find(folded())
    if (interior != null) raw = raw.substring(0, interior.groups[1]!!.range.last + 1) + " " + raw.substring(interior.range.last + 1)
    val suffix = Regex(" (?:giup (?:toi|minh)|ho (?:toi|minh)|gium (?:toi|minh)|nhe|nha|voi)[.!?]?$").find(folded())
    if (suffix != null) raw = raw.substring(0, suffix.range.first)
    return raw
  }
}
