package com.google.android.accessibility.talkback.actor.voicecommands

import java.text.Normalizer

object VoiceGestureIntent {
  data class Assignment(val gesture: String, val action: String)
  @JvmStatic fun parse(text: String): Assignment? {
    val raw = Normalizer.normalize(text.trim(), Normalizer.Form.NFC)
    val value = VoiceCommandMatcher.stripDiacritics(raw.lowercase(java.util.Locale.ROOT))
    if (!Regex("^(toi muon |gan |dat |doi |chinh |cu chi )").containsMatchIn(value) || !value.contains("cu chi")) return null
    val gesture = Regex("vuot (?:sang )?(trai|phai|len|xuong)(?: (?:roi|va) (?:vuot )?(?:sang )?(trai|phai|len|xuong))?").find(value) ?: return null
    val tail = raw.substring(gesture.range.last + 1).trim().trimStart(',', ':', '=')
    if (tail.isBlank()) return null
    return Assignment(raw.substring(gesture.range), tail.replace(Regex("^(để|là|thành|cho)\\s+", RegexOption.IGNORE_CASE), ""))
  }
}
