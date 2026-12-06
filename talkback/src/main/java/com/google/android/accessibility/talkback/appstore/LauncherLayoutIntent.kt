package com.google.android.accessibility.talkback.appstore

import com.google.android.accessibility.talkback.actor.voicecommands.VoiceCommandMatcher
import com.google.android.accessibility.talkback.actor.voicecommands.VietnameseNumbers
import java.text.Normalizer

object LauncherLayoutIntent {
  data class Request(val label: String, val move: Boolean, val page: Int, val row: Int, val column: Int)

  fun parse(text: String): Request? {
    val raw = Normalizer.normalize(text.trim(), Normalizer.Form.NFC).replace(Regex("\\s+"), " ")
    val folded = VoiceCommandMatcher.stripDiacritics(raw.lowercase(java.util.Locale.ROOT))
    val pattern = Regex("^(di chuyen|chuyen|dua|dat|them) (?:giup |ho |gium )?(?:toi |minh )?(?:ung dung )?(.+?) (?:len|vao|den|tai|o) (?:man hinh chinh|hang (.+?) cot (.+?))(?: trang (.+?))?(?: giup toi| ho toi| nhe)?[.!?]?$")
    val match = pattern.matchEntire(folded) ?: return null
    fun number(index: Int): Int = match.groupValues[index].takeIf(String::isNotBlank)?.let {
      VietnameseNumbers.convert(it).toIntOrNull()
    } ?: 0
    val row = number(3)
    val column = number(4)
    val page = number(5)
    if (row !in 0..100 || column !in 0..100 || page !in 0..100) return null
    if (match.groupValues[3].isNotBlank() && (row == 0 || column == 0)) return null
    if (match.groupValues[5].isNotBlank() && page == 0) return null
    return Request(raw.substring(match.groups[2]!!.range).trim(), match.groupValues[1] != "them" && match.groupValues[1] != "dua", page, row, column)
  }
}
