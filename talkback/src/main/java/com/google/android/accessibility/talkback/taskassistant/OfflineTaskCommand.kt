package com.google.android.accessibility.talkback.taskassistant

import java.text.Normalizer
import java.util.Locale

internal sealed interface OfflineTaskCommand {
  data class Click(val label: String) : OfflineTaskCommand
  data class Open(val label: String) : OfflineTaskCommand
  data class LongClick(val label: String) : OfflineTaskCommand
  data class Focus(val label: String) : OfflineTaskCommand
  data class Input(val text: String, val label: String = "", val append: Boolean = false) : OfflineTaskCommand
  data class ClearInput(val label: String = "") : OfflineTaskCommand
  data class Toggle(val label: String, val checked: Boolean) : OfflineTaskCommand
  data class Item(val index: Int, val video: Boolean = false) : OfflineTaskCommand
  data class ScreenItem(val index: Int) : OfflineTaskCommand
  data object ReadScreen : OfflineTaskCommand
  data class Search(val query: String) : OfflineTaskCommand
  data class Media(val playing: Boolean) : OfflineTaskCommand
  data class Sequence(val commands: List<OfflineTaskCommand>) : OfflineTaskCommand
  data class Scroll(val forward: Boolean, val count: Int) : OfflineTaskCommand
  data class Drag(val label: String, val direction: String) : OfflineTaskCommand
  data object Back : OfflineTaskCommand
  data object Home : OfflineTaskCommand
  data object Recents : OfflineTaskCommand
  data class Wait(val millis: Long) : OfflineTaskCommand
  data class QuickVoice(val command: String) : OfflineTaskCommand
  data class ReadLabel(val label: String) : OfflineTaskCommand
  data class HomeWidget(val label: String, val readOnly: Boolean) : OfflineTaskCommand

  companion object {
    private const val NUMBER = "(\\d{1,2}|mot|nhat|hai|ba|bon|nam|sau|bay|tam|chin|muoi|dau\\s+tien)"
    private val leadingPoliteness = Regex("^(?:hay|vui\\s+long|ban|(?:meridian|tro\\s+ly)(?:\\s+oi)?|giup\\s+(?:toi|minh)|gium\\s+(?:toi|minh)|cho\\s+(?:toi|minh))\\s+")
    private val trailingPoliteness = Regex("\\s+(?:giup\\s+(?:toi|minh)|gium\\s+(?:toi|minh)|cho\\s+(?:toi|minh)|giup|gium|di|nhe|nha|voi|nao)$")

    private val backCmd = Regex("^(?:quay\\s+lai|tro\\s+lai|tro\\s+ve|lui\\s+lai|quay\\s+ve|back)$")
    private val homeWidgetRead = Regex("^(?:doc|xem)\\s+(?:tien\\s+ich|widget)\\s+(.+)$")
    private val homeWidgetOpen = Regex("^(?:mo|nhan|bam|cham|chon|dung)\\s+(?:tien\\s+ich|widget)\\s+(.+)$")
    private val readLabelCmd = Regex("^(?:doc|xem)\\s+(?:muc|noi\\s+dung)\\s+(.+)$")
    private val pageFlipCmd = Regex("^(?:lat\\s+sang\\s+|chuyen\\s+sang\\s+|vuot\\s+sang\\s+)?(?:trang\\s+(sau|tiep(?:\\s+theo)?|truoc)|trai|phai)$")
    private val homeCmd = Regex("^(?:(?:ve|ra|mo|vao|den|toi|di\\s+ve|quay\\s+ve|tro\\s+ve)\\s+)?(?:man\\s+hinh\\s+chinh|trang\\s+chu|home)(?:\\s+(?:cua\\s+)?dien\\s+thoai)?$")
    private val recentsCmd = Regex("^(?:mo\\s+)?(?:ung\\s+dung\\s+gan\\s+day|da\\s+nhiem|gan\\s+day|recents)$")
    private val waitCmd = Regex("^(?:cho|doi|tam\\s+dung)\\s+(\\d{1,2}|mot|hai|ba|bon|nam|sau|bay|tam|chin|muoi)\\s*(?:giay|s)$")
    private val clearInput = Regex("^(?:xoa\\s+(?:het|tat\\s+ca|trang)(?:\\s+(?:trong\\s+)?o\\s+(.+))?|xoa\\s+(?:o|van\\s+ban)(?:\\s+(.+))?)$")
    private val quickDeviceOrWeb = Regex("^(?:(?:bat|tat)\\s+(?:den\\s+pin|den\\s+flash|wifi|wi\\s*fi|bluetooth|du\\s+lieu\\s+di\\s+dong|4g|5g|diem\\s+phat\\s+song|phat\\s+wifi|khong\\s+lam\\s+phien|xoay\\s+man\\s+hinh|xoay\\s+tu\\s+dong|tiet\\s+kiem\\s+pin|che\\s+do\\s+may\\s+bay|giao\\s+dien\\s+toi|che\\s+do\\s+toi|dinh\\s+vi|gps|nfc)|(?:do\\s+sang(?:\\s+man\\s+hinh)?|tang\\s+do\\s+sang|giam\\s+do\\s+sang|am\\s+luong|toc\\s+do(?:\\s+(?:doc|noi))?|hen\\s+gio|dat\\s+hen\\s+gio|bao\\s+thuc|tim(?:\\s+kiem)?\\s+tren\\s+(?:google|youtube)|tra\\s+google|mo\\s+youtube\\s+tim)\\b.*)$")
    private val explicitYouTubeSearch = Regex("tim(?:\\s+kiem)?\\s+tren\\s+youtube\\s+(.+)", RegexOption.DOT_MATCHES_ALL)

    private val open = Regex("(?:mo|vao)\\s+(?:ung\\s+dung\\s+)?(.+)")
    private val focus = Regex("(?:di\\s+chuyen\\s+tieu\\s+diem|chuyen\\s+tieu\\s+diem|dat\\s+tieu\\s+diem|tieu\\s+diem)(?:\\s+(?:den|toi|vao|o))?(?:\\s+(?:nut|muc|cai))*\\s+(.+)")
    private val longClick = Regex("(?:nhan\\s+giu|bam\\s+giu|giu)(?:\\s+(?:vao|nut|muc))*\\s+(.+)")
    private val input = Regex("(?:nhap|dien|viet|soan|go)(?:\\s+(?:noi\\s+dung|chu|tin\\s+nhan))?(?:\\s+la)?\\s*[:;,]?\\s+(.+)", RegexOption.DOT_MATCHES_ALL)
    private val namedInput = Regex("(?:nhap|dien|go)\\s+(?:vao\\s+)?o\\s+(.+?)(?:\\s*[:;,]\\s*|\\s+(?:voi\\s+)?noi\\s+dung\\s+)(.+)", RegexOption.DOT_MATCHES_ALL)
    private val append = Regex("(?:them|viet\\s+them|nhap\\s+them)\\s+(.+)", RegexOption.DOT_MATCHES_ALL)
    private val toggle = Regex("(bat|tat)(?:\\s+(?:nut|tuy\\s+chon|cong\\s+tac|cai))?\\s+(.+)")
    private val item = Regex("(?:mo|chon|bam|nhan|cham|phat)(?:\\s+vao)?\\s+(muc|ket\\s+qua(?:\\s+tim\\s+kiem)?|video)(?:\\s+thu)?\\s+$NUMBER(?:\\s+tren\\s+man\\s+hinh(?:\\s+hien\\s+tai)?)?")
    private val screenClick = Regex("nhap(?:\\s+vao)?\\s+(?:muc|nut)(?:\\s+thu)?\\s+$NUMBER(?:\\s+tren\\s+man\\s+hinh(?:\\s+hien\\s+tai)?)?")
    private val namedScreenClick = Regex("nhap(?:\\s+(?:vao|nut|muc|cai))*\\s+(.+)")
    private val readScreen = Regex("(?:(?:doc|xem|cho toi biet) )?(?:tren )?man hinh(?: hien tai)?(?: (?:co gi|co nhung gi|dang co gi))?|(?:doc|xem) (?:het |tat ca |toan bo )?(?:noi dung (?:tren |cua )?)?man hinh(?: hien tai)?")
    private val search = Regex("tim(?:\\s+kiem)?\\s+(.+)", RegexOption.DOT_MATCHES_ALL)
    private val connector = Regex("\\s*[,;]\\s*|\\s+(?:xong\\s+roi|sau\\s+do|tiep\\s+theo|roi|va)\\s+")
    private val quoted = Regex("\"[^\"]*\"|“[^”]*”", RegexOption.DOT_MATCHES_ALL)
    private val commandStart = Regex("^(?:nhan|bam|cham|chon|mo|vao|tim|nhap|dien|viet|soan|go|them|bat|tat|cuon|vuot|giu|keo|quay|tro|lui|ve|cho|doi|xoa|di\\s+chuyen|chuyen\\s+tieu\\s+diem|dat\\s+tieu\\s+diem|doc|xem|ung\\s+dung\\s+gan\\s+day|man\\s+hinh\\s+chinh|trang\\s+chu|do\\s+sang|tang|giam|am\\s+luong|toc\\s+do|hen\\s+gio|dat\\s+hen\\s+gio|bao\\s+thuc|tra\\s+google)\\b")
    private val verbStart = Regex("\\b(?:nhan|bam|cham|chon|mo|vao|tim|nhap|dien|viet|soan|go|them|bat|tat|cuon|vuot|giu|keo|di\\s+chuyen\\s+tieu\\s+diem|chuyen\\s+tieu\\s+diem|dat\\s+tieu\\s+diem|quay\\s+lai|tro\\s+lai|tro\\s+ve|ve\\s+man\\s+hinh\\s+chinh|ve\\s+trang\\s+chu|cho|doi|xoa\\s+het|xoa\\s+tat\\s+ca)\\b")
    private val click = Regex("(?:bam|nhan|cham|chon)(?:\\s+(?:vao|nut|muc|cai))*\\s+(.+)")
    private val scroll = Regex("(?:cuon|vuot)\\s+(len|xuong)(?:\\s+(\\d{1,2}|mot|hai|ba|bon|nam)\\s+lan)?")
    private val drag = Regex("(?:keo|vuot)(?:\\s+(?:vao|nut|muc))*\\s+(.+?)\\s+(len|xuong|(?:sang|qua)\\s+trai|(?:sang|qua)\\s+phai|trai|phai)")

    fun parse(goal: String): OfflineTaskCommand? {
      val raw = Normalizer.normalize(goal.trim(), Normalizer.Form.NFC)
      val folded = fold(raw)
      if (raw.length != folded.length) return null
      googleGoal(raw)?.let { return it }
      youtubeGoal(raw)?.let { return it }
      val protected = quoted.findAll(raw).map { it.range }.toList()
      val parts = mutableListOf<OfflineTaskCommand>()
      var start = 0
      for (separator in connector.findAll(folded)) {
        if (protected.any { separator.range.first in it }) continue
        val tail = folded.substring(separator.range.last + 1).trimStart()
        val before = segment(raw.substring(start, separator.range.first))
        if (!commandStart.containsMatchIn(tail)) {
          if (before?.lastOrNull() !is Input && before?.lastOrNull() !is Search &&
              separator.value.trim() !in setOf(",", ";", "va")) return null
          continue
        }
        if (before?.lastOrNull() is Input || before?.lastOrNull() is Search) {
          if (segment(raw.substring(separator.range.last + 1).trimStart()) == null) continue
        }
        parts += before ?: return null
        if (parts.size >= 20) return null
        start = separator.range.last + 1
      }
      parts += segment(raw.substring(start)) ?: return null
      if (parts.size > 20) return null
      return parts.singleOrNull() ?: Sequence(parts)
    }

    private fun googleGoal(raw: String): OfflineTaskCommand? {
      val request = Regex("^(?:mở|vào)(?: ứng dụng)? google[, ]+(?:(?:rồi|sau đó) )?(?:(?:nhấn|bấm|chọn)(?: vào)?(?: nút| ô)? tìm kiếm[, ]+(?:(?:rồi|sau đó) )?)?(gõ|nhập|tìm(?: kiếm)?)\\s+(.+)$",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)).matchEntire(raw) ?: return null
      val value = request.groupValues[2].trim()
      if (value.isBlank() || connector.containsMatchIn(fold(value))) return null
      return if (request.groupValues[1].startsWith("tìm", ignoreCase = true)) Sequence(listOf(Open("Google"), Search(content(value))))
        else Sequence(listOf(Open("Google"), Click("Tìm kiếm"), Input(content(value))))
    }

    private fun youtubeGoal(raw: String): OfflineTaskCommand? {
      val folded = fold(raw)
      val song = Regex("^(?:mo|phat) (?:bai hat |nhac |video )?(.+?) (?:tren|bang) youtube[.!?]?$").matchEntire(folded)
      if (song != null) {
        val range = song.groups[1]!!.range
        return Sequence(listOf(Open("YouTube"), Search(content(raw.substring(range))), Item(1, true)))
      }
      val search = Regex("^(?:mo|vao)(?: ung dung)? youtube (?:vao )?tim(?: kiem)? (.+)$").matchEntire(folded) ?: return null
      var query = raw.substring(search.groups[1]!!.range).trim()
      val tail = Regex("(?: (?:bam|nhan|cham) (?:nut )?tim kiem)? (?:mo|phat|chon) video (?:thu )?$NUMBER[.!?]?$").find(fold(query))
      val steps = mutableListOf<OfflineTaskCommand>(Open("YouTube"))
      if (tail != null && quoted.findAll(query).none { tail.range.first in it.range }) {
        val index = ordinal(tail.groupValues[1]) ?: return null
        query = query.substring(0, tail.range.first).trim()
        Regex("\\s+(?:xong roi|sau do|tiep theo|roi|va)$").find(fold(query))?.let {
          query = query.substring(0, it.range.first).trim()
        }
        if (query.isBlank()) return null
        steps += Search(content(query))
        steps += Item(index, true)
      } else {
        steps += Search(content(query))
      }
      return Sequence(steps)
    }

    data class PartialPlan(
      val commands: List<OfflineTaskCommand>,
      val remainderText: String,
    )

    data class Suggestion(
      val displayAction: String,
      val resolvedCommand: String,
    )

    /**
     * When a multi-clause command has valid leading offline steps followed by an unrecognized
     * natural-language tail (e.g. "Vào trung tâm trợ giúp, rồi gửi cho nhà phát triển..."),
     * returns the valid prefix steps so they execute immediately, plus the remainder text for AI.
     */
    fun parsePartial(goal: String): PartialPlan? {
      val raw = Normalizer.normalize(goal.trim(), Normalizer.Form.NFC)
      val folded = fold(raw)
      if (raw.length != folded.length) return null
      val protected = quoted.findAll(raw).map { it.range }.toList()
      val parts = mutableListOf<OfflineTaskCommand>()
      var start = 0
      for (separator in connector.findAll(folded)) {
        if (protected.any { separator.range.first in it }) continue
        val chunk = raw.substring(start, separator.range.first).trim()
        val parsed = segment(chunk)
        if (parsed == null) {
          return if (parts.isNotEmpty()) {
            PartialPlan(parts.toList(), raw.substring(start).trim())
          } else null
        }
        parts += parsed
        if (parts.size >= 20) break
        start = separator.range.last + 1
      }
      val tailText = raw.substring(start).trim()
      if (tailText.isNotEmpty()) {
        val tailParsed = segment(tailText)
        if (tailParsed != null) {
          parts += tailParsed
          return null // Fully parseable; normal parse() handles it.
        }
        if (parts.isNotEmpty()) {
          return PartialPlan(parts.toList(), tailText)
        }
      }
      return null
    }

    /**
     * Suggests a high-confidence near-match offline command when the user's phrasing is
     * slightly outside exact rules, so the assistant can ask "Có phải bạn muốn ... không?".
     */
    @JvmStatic
    fun suggest(goal: String): Suggestion? {
      val raw = stripPoliteness(Normalizer.normalize(goal.trim(), Normalizer.Form.NFC))
      val folded = fold(raw).trimEnd('.', '!', '?').trim()
      if (folded.length < 4 || folded.length > 80) return null
      if (parse(raw) != null) return null

      val candidates = listOf(
        Triple(listOf("man hinh chinh", "trang chu", "man hinh goc", "ra ngoai"), "về màn hình chính", "về màn hình chính"),
        Triple(listOf("ung dung gan day", "da nhiem", "cac ung dung dang mo"), "mở ứng dụng gần đây", "mở ứng dụng gần đây"),
        Triple(listOf("quay lai", "tro ve", "tro lai", "lui lai"), "quay lại trang trước", "quay lại"),
        Triple(listOf("cuon xuong", "vuot xuong", "keo xuong"), "cuộn xuống", "cuộn xuống"),
        Triple(listOf("cuon len", "vuot len", "keo len"), "cuộn lên", "cuộn lên"),
      )
      for ((phrases, display, resolved) in candidates) {
        if (phrases.any { phrase -> folded.contains(phrase) || tokenOverlap(folded, phrase) >= 0.70 }) {
          return Suggestion(display, resolved)
        }
      }
      return null
    }

    private fun tokenOverlap(a: String, b: String): Double {
      val ta = a.split(Regex("\\s+")).filter { it.isNotBlank() }.toSet()
      val tb = b.split(Regex("\\s+")).filter { it.isNotBlank() }.toSet()
      if (ta.isEmpty() || tb.isEmpty()) return 0.0
      val common = ta.intersect(tb).size.toDouble()
      return common / minOf(ta.size, tb.size).toDouble()
    }

    private fun segment(text: String): List<OfflineTaskCommand>? {
      val raw = stripPoliteness(text.trim())
      if (raw.isEmpty()) return null
      val single = parseSingle(raw)
      if (single is Sequence) return single.commands
      if (single is Input || single is Search || single is QuickVoice) return listOf(single)
      if (single == Home || single == Back || single == Recents || single is Media ||
          single is Wait || single is Item || single is Scroll) return listOf(single)
      val folded = fold(raw)
      if (raw.length != folded.length) return null
      val protected = quoted.findAll(raw).map { it.range }.toList()
      for (match in verbStart.findAll(folded)) {
        val pos = match.range.first
        if (pos == 0 || protected.any { pos in it }) continue
        val head = parseSingle(raw.substring(0, pos)) ?: continue
        if (head is Input || head is Search || head is QuickVoice) continue
        val tail = parse(raw.substring(pos)) ?: continue
        val commands = listOf(head) + (if (tail is Sequence) tail.commands else listOf(tail))
        if (commands.size > 20) return null
        return commands
      }
      return single?.let { listOf(it) }
    }

    private fun stripPoliteness(text: String): String {
      var cur = text.trim()
      repeat(3) {
        val folded = fold(cur)
        if (folded.length != cur.length) return cur
        val lead = leadingPoliteness.find(folded)
        if (lead != null && lead.range.last + 1 < cur.length) {
          cur = cur.substring(lead.range.last + 1).trim()
          return@repeat
        }
        val trail = trailingPoliteness.find(folded)
        if (trail != null && trail.range.first > 0) {
          cur = cur.substring(0, trail.range.first).trim()
          return@repeat
        }
        return cur
      }
      return cur
    }

    private fun parseSingle(goal: String): OfflineTaskCommand? {
      val raw = stripPoliteness(goal.trim())
      if (raw.isEmpty() || raw.lowercase(Locale.ROOT).startsWith("nhắn ")) return null
      val folded = fold(raw)
      if (raw.length != folded.length) return null
      fun MatchResult.part(index: Int): String = groups[index]?.range?.let { raw.substring(it) }?.trim().orEmpty()

      val command = folded.trimEnd('.', '!', '?').trimEnd()
      if (readScreen.matches(command)) return ReadScreen
      if (raw.lowercase(Locale.ROOT).startsWith("nhấp ")) {
        screenClick.matchEntire(command)?.let { return ScreenItem(ordinal(it.groupValues[1]) ?: return null) }
        val label = namedScreenClick.matchEntire(command)?.part(1) ?: return null
        return if (fillerOnly(label)) null else Click(label)
      }
      if (backCmd.matches(command)) return Back
      homeWidgetRead.matchEntire(command)?.let {
        val label = it.part(1)
        if (!fillerOnly(label)) return HomeWidget(label, readOnly = true)
      }
      homeWidgetOpen.matchEntire(command)?.let {
        val label = it.part(1)
        if (!fillerOnly(label)) return HomeWidget(label, readOnly = false)
      }
      readLabelCmd.matchEntire(command)?.let {
        val label = it.part(1)
        if (!fillerOnly(label)) return ReadLabel(label)
      }
      pageFlipCmd.matchEntire(command)?.let {
        val forward = it.groupValues[1].startsWith("sau") || it.groupValues[1].startsWith("tiep") || command.endsWith("trai")
        return Scroll(forward, 1)
      }
      if (Regex("^tam dung(?: phat)?(?: video|nhac)?$").matches(command)) return Media(false)
      if (Regex("^(?:phat|tiep tuc phat)(?: tiep| lai)?(?: video|nhac)?$").matches(command)) return Media(true)
      if (homeCmd.matches(command)) return Home
      if (recentsCmd.matches(command)) return Recents
      waitCmd.matchEntire(command)?.let {
        val sec = ordinal(it.groupValues[1]) ?: return null
        if (sec in 1..10) return Wait(sec * 1000L)
      }
      clearInput.matchEntire(command)?.let {
        val label = it.part(1).ifBlank { it.part(2) }
        return ClearInput(label)
      }
      explicitYouTubeSearch.matchEntire(command)?.let {
        val query = content(it.part(1))
        if (query.isNotBlank()) return Sequence(listOf(Open("YouTube"), Search(query)))
      }
      if (quickDeviceOrWeb.matches(command)) {
        return QuickVoice(raw.trimEnd('.', '!', '?').trim())
      }

      namedInput.matchEntire(folded)?.let { return Input(content(it.part(2)), it.part(1)) }
      append.matchEntire(folded)?.let { return Input(content(it.part(1)), append = true) }
      input.matchEntire(folded)?.let { return Input(content(it.part(1))) }

      item.matchEntire(command)?.let {
        val index = ordinal(it.groupValues[2]) ?: return null
        return if (it.groupValues[1] == "muc") ScreenItem(index) else Item(index, it.groupValues[1] == "video")
      }
      search.matchEntire(command)?.let {
        val query = it.part(1)
        if (fold(query) == "tai khoan") return null
        return Search(content(if (fold(query).startsWith("tai khoan ")) query.substring("tai khoan ".length) else query))
      }
      focus.matchEntire(command)?.let {
        val label = it.part(1)
        if (!fillerOnly(label)) return Focus(label)
      }
      longClick.matchEntire(command)?.let {
        val label = it.part(1)
        if (!fillerOnly(label)) return LongClick(label)
      }
      toggle.matchEntire(command)?.let {
        if (!fillerOnly(it.part(2))) return Toggle(it.part(2), it.groupValues[1] == "bat")
      }
      click.matchEntire(command)?.let {
        val label = it.part(1)
        if (!fillerOnly(label)) return Click(label)
      }
      open.matchEntire(command)?.let {
        val label = it.part(1)
        if (!fillerOnly(label)) return Open(label)
      }
      drag.matchEntire(command)?.let {
        val label = it.part(1)
        if (!fillerOnly(label)) return Drag(label, it.groupValues[2].substringAfterLast(' '))
      }
      scroll.matchEntire(command)?.let {
        val count = ordinal(it.groupValues[2].ifBlank { "mot" }) ?: return null
        if (count <= 10) return Scroll(it.groupValues[1] == "xuong", count)
      }
      return null
    }

    private fun content(text: String): String {
      val trimmed = text.trim()
      return if (trimmed.length >= 2 && ((trimmed.startsWith("\"") && trimmed.endsWith("\"")) ||
          (trimmed.startsWith("“") && trimmed.endsWith("”")))) trimmed.substring(1, trimmed.length - 1)
      else trimmed
    }

    private fun fillerOnly(text: String): Boolean =
      fold(text).split(Regex("\\s+")).all { it.isBlank() || it in setOf("vao", "nut", "muc", "o", "cai", "cong", "tac", "tuy", "chon") }

    private fun ordinal(word: String): Int? = word.toIntOrNull() ?: when (word.replace(Regex("\\s+"), " ")) {
      "mot", "nhat", "dau tien" -> 1
      "hai" -> 2
      "ba" -> 3
      "bon" -> 4
      "nam" -> 5
      "sau" -> 6
      "bay" -> 7
      "tam" -> 8
      "chin" -> 9
      "muoi" -> 10
      else -> null
    }

    private fun fold(text: String): String {
      val stripped = Normalizer.normalize(text, Normalizer.Form.NFD).replace(Regex("\\p{Mn}+"), "")
      val lower = stripped.replace('đ', 'd').replace('Đ', 'd').lowercase(Locale.ROOT)
      return lower
    }
  }
}

