package com.google.android.accessibility.talkback.aitts

import android.content.Context
import java.nio.charset.StandardCharsets
import java.text.Normalizer
import java.util.Locale
import kotlin.math.floor
import kotlin.math.min
import org.json.JSONObject

/**
 * Full Vietnamese text normalizer, lexicon expander (3,800+ acronyms, teencode/abbreviations,
 * measurements, currencies, and symbols from `assets/aitts/vi_lexicon.json`), symbol encoder,
 * duration adjuster, and sentence chunker for the native FP32 AI Voice synthesizer.
 */
internal object AiTextNormalizer {
  const val JOIN = '\u203F'
  private const val LEXICON_ASSET = "aitts/vi_lexicon.json"

  val SYMBOLS = arrayOf(
    "<pad>", "<unk>",
    "a", "ă", "â", "b", "c", "d", "đ", "e", "ê", "f", "g", "h", "i", "j", "k", "l", "m",
    "n", "o", "ô", "ơ", "p", "q", "r", "s", "t", "u", "ư", "v", "w", "x", "y", "z",
    "0", "1", "2", "3", "4", "5", "6", "7", "8", "9",
    ",", ".", "!", "?", ";", ":", "-", "…", "\"", "'", "(", ")",
  )

  private val SYMBOL_IDS: Map<String, Int> = SYMBOLS.withIndex().associate { it.value to it.index }

  private val TONE_MARKS = mapOf(
    '\u0300' to 2, // huyền
    '\u0301' to 3, // sắc
    '\u0309' to 4, // hỏi
    '\u0303' to 5, // ngã
    '\u0323' to 6, // nặng
  )

  private val VOWELS = setOf("a", "ă", "â", "e", "ê", "i", "o", "ô", "ơ", "u", "ư", "y")
  private val DIGITS = arrayOf("không", "một", "hai", "ba", "bốn", "năm", "sáu", "bảy", "tám", "chín")

  private val LETTER_NAMES = mapOf(
    'A' to "ây", 'B' to "bê", 'C' to "xê", 'D' to "dê", 'Đ' to "đê", 'E' to "e",
    'F' to "ép", 'G' to "gờ", 'H' to "hát", 'I' to "ai", 'J' to "chây", 'K' to "kây",
    'L' to "lờ", 'M' to "em mờ", 'N' to "en nờ", 'O' to "ô", 'P' to "pê", 'Q' to "kiu",
    'R' to "rờ", 'S' to "ét", 'T' to "ti", 'U' to "u", 'V' to "vi", 'W' to "vê kép",
    'X' to "ít", 'Y' to "i", 'Z' to "dét",
  )

  private class Lexicon(
    val acronymsExact: Map<String, String>,
    val abbreviationsLower: Map<String, String>,
    val hardcodedAcronyms: Set<String>,
    val measurements: Map<String, String>,
    val measurementsLower: Map<String, String>,
    val currencySymbols: List<Pair<String, String>>,
    val lettersLower: Map<Char, String>,
  )

  @Volatile private var lexicon: Lexicon? = null

  @Synchronized
  fun ensureLexiconLoaded(context: Context) {
    if (lexicon != null) return
    runCatching {
      val raw = context.applicationContext.assets.open(LEXICON_ASSET).use {
        it.readBytes().toString(StandardCharsets.UTF_8)
      }
      val root = JSONObject(raw)
      val acronymsExact = HashMap<String, String>(4096)
      val acrArr = root.getJSONArray("acronyms")
      for (i in 0 until acrArr.length()) {
        val pair = acrArr.getJSONArray(i)
        val k = pair.getString(0).trim()
        val v = pair.getString(1).trim()
        if (k.isNotEmpty() && v.isNotEmpty()) acronymsExact[k] = v
      }

      val abbreviationsLower = HashMap<String, String>(768)
      val abbrArr = root.getJSONArray("abbreviations")
      for (i in 0 until abbrArr.length()) {
        val pair = abbrArr.getJSONArray(i)
        val k = pair.getString(0).replace("\\.", ".").trim().lowercase(Locale("vi", "VN"))
        val v = pair.getString(1).trim()
        if (k.isNotEmpty() && v.isNotEmpty()) abbreviationsLower[k] = v
      }

      val hardcoded = HashSet<String>(64)
      val hcArr = root.getJSONArray("hardcoded_acronyms")
      for (i in 0 until hcArr.length()) {
        hardcoded.add(hcArr.getString(i))
      }

      val measurements = HashMap<String, String>(64)
      val measurementsLower = HashMap<String, String>(64)
      val measArr = root.getJSONArray("measurement")
      for (i in 0 until measArr.length()) {
        val pair = measArr.getJSONArray(i)
        val k = pair.getString(0).trim()
        val v = pair.getString(1).trim()
        if (k.isNotEmpty() && v.isNotEmpty()) {
          measurements[k] = v
          measurementsLower[k.lowercase(Locale.ROOT)] = v
        }
      }

      val currencySymbols = ArrayList<Pair<String, String>>(80)
      val curArr = root.getJSONArray("currency")
      for (i in 0 until curArr.length()) {
        val pair = curArr.getJSONArray(i)
        val k = pair.getString(0).replace("\\$", "$")
        val v = pair.getString(1).trim()
        if (k.isNotEmpty() && v.isNotEmpty() && k.none { it.isLetterOrDigit() }) {
          currencySymbols.add(k to v)
        }
      }
      // Longer symbols first (e.g. "<>" before "<" and ">")
      currencySymbols.sortByDescending { it.first.length }

      val lettersLower = HashMap<Char, String>(32)
      val letArr = root.getJSONArray("letters")
      for (i in 0 until letArr.length()) {
        val pair = letArr.getJSONArray(i)
        val k = pair.getString(0)
        if (k.length == 1) lettersLower[k[0]] = pair.getString(1)
      }

      lexicon = Lexicon(
        acronymsExact = acronymsExact,
        abbreviationsLower = abbreviationsLower,
        hardcodedAcronyms = hardcoded,
        measurements = measurements,
        measurementsLower = measurementsLower,
        currencySymbols = currencySymbols,
        lettersLower = lettersLower,
      )
    }
  }

  private val WORD_REGEX = Regex("[\\p{L}\\p{N}_]+|[^\\p{L}\\p{N}_\\s]")
  private val TOKEN_REGEX = Regex("[\\p{L}\\p{N}_]+(?:[./&-][\\p{L}\\p{N}_]+)*\\.?")
  private val MONEY_REGEX = Regex("(\\d{1,3}(?:\\.\\d{3})+|\\d+)(?:,(\\d+))?\\s*(đ|vnđ|vnd|đồng)(?![\\p{L}])", RegexOption.IGNORE_CASE)
  private val GROUPED_INT_REGEX = Regex("(?<![\\d.,])(\\d{1,3}(?:\\.\\d{3})+)(?:,(\\d+))?(?![\\d.,]\\d)")
  private val TIME_REGEX = Regex("(?<!\\d)(\\d{1,2}):(\\d{2})(?::(\\d{2}))?(?!\\d)")
  private val DATE_REGEX = Regex("(?<!\\d)(\\d{1,2})/(\\d{1,2})(?:/(\\d{2,4}))?(?!\\d)")
  private val DOT_DEC_REGEX = Regex("(?<![\\d.,])(\\d+)\\.(\\d{1,2})(?![\\d]|\\.\\d)")
  private val COMMA_DEC_REGEX = Regex("(?<![\\d.,])(\\d+),(\\d+)(?![\\d]|,\\d)")
  private val PLAIN_INT_REGEX = Regex("(?<!\\d)(\\d{1,18})(?!\\d)")
  private val TEMP_REGEX = Regex("\\s*°\\s*([CF])(?![\\p{L}\\p{N}_])")
  private val LONE_CAP_REGEX = Regex("(?<![\\p{L}\\p{N}_.])([A-ZĐ])\\s*([.!?;…]+)(?=\\s|$)")
  private val NUM_UNIT_REGEX = Regex("(?<![\\p{L}])(\\d+(?:[.,]\\d+)?)\\s*([A-Za-z][A-Za-z0-9/]{0,4})(?![\\p{L}\\p{N}])")
  private val DUP_DATE_REGEX = Regex("(?<![\\p{L}\\p{N}_])(ngày|tháng) \\1 (?=(?:mùng|mồng|một|hai|ba|bốn|năm|sáu|bảy|tám|chín|mười)(?![\\p{L}\\p{N}_]))", RegexOption.IGNORE_CASE)
  private val WS_REGEX = Regex("\\s+")
  private val SENTENCE_SPLIT_REGEX = Regex("(?<=[.!?;…])\\s+")
  private val CLAUSE_SPLIT_REGEX = Regex("(?<=,)\\s+")

  data class EncodedText(
    val ids: IntArray,
    val tones: IntArray,
    val words: List<String>,
    val w2c: IntArray,
    val joins: Map<Int, String>,
  )

  fun isAlnum(ch: Char): Boolean = ch.isLetterOrDigit()

  fun normalize(text: String): String =
    text.split('_')
      .map { normalizePart(it) }
      .filter { it.isNotEmpty() }
      .joinToString(JOIN.toString())

  private fun normalizePart(raw: String): String {
    var t = Normalizer.normalize(raw, Normalizer.Form.NFC)
    t = TEMP_REGEX.replace(t) { m -> " độ ${m.groupValues[1]}" }
    t = t.replace("°", " độ ")
    t = LONE_CAP_REGEX.replace(t) { m ->
      val ch = m.groupValues[1][0]
      (LETTER_NAMES[ch] ?: ch.lowercase()) + m.groupValues[2]
    }

    // Apply time & date before symbols/tokens break ':' and '/'
    t = TIME_REGEX.replace(t) { m ->
      val h = m.groupValues[1].toIntOrNull()
      val min = m.groupValues[2].toIntOrNull()
      val sec = m.groupValues[3].toIntOrNull()
      if (h != null && min != null && h in 0..23 && min in 0..59) {
        buildString {
          append(readInt(h.toString())).append(" giờ")
          if (min > 0 || sec != null) {
            append(' ').append(readInt(min.toString())).append(" phút")
          }
          if (sec != null && sec in 0..59) {
            append(' ').append(readInt(sec.toString())).append(" giây")
          }
        }
      } else {
        m.value
      }
    }
    t = DATE_REGEX.replace(t) { m ->
      val d = m.groupValues[1].toIntOrNull()
      val mo = m.groupValues[2].toIntOrNull()
      val y = m.groupValues[3]
      if (d != null && mo != null && d in 1..31 && mo in 1..12) {
        buildString {
          append(readInt(d.toString())).append(" tháng ").append(readInt(mo.toString()))
          if (y.isNotEmpty()) append(" năm ").append(readInt(y))
        }
      } else {
        m.value
      }
    }

    val lex = lexicon
    if (lex != null) {
      // Expand number + measurement unit (e.g., 5km, 100GB, 30p, 2h)
      t = NUM_UNIT_REGEX.replace(t) { m ->
        val num = m.groupValues[1]
        val unit = m.groupValues[2]
        val spoken = lex.measurements[unit] ?: lex.measurementsLower[unit.lowercase(Locale.ROOT)]
        if (spoken != null) "$num $spoken" else m.value
      }
      // Expand acronyms, hardcoded letter-spelled acronyms, and abbreviations/teencode
      t = TOKEN_REGEX.replace(t) { m ->
        val tok = m.value
        val trimmedDot = if (tok.endsWith(".") && tok.length > 1) tok.dropLast(1) else null
        val exact = lex.acronymsExact[tok] ?: trimmedDot?.let { lex.acronymsExact[it] }
        if (exact != null) {
          if (trimmedDot != null && lex.acronymsExact[tok] == null) "$exact." else exact
        } else if (lex.hardcodedAcronyms.contains(tok)) {
          spellAcronym(tok, lex.lettersLower)
        } else {
          val lower = tok.lowercase(Locale("vi", "VN"))
          val abbr = lex.abbreviationsLower[lower]
          if (abbr != null) {
            abbr
          } else if (trimmedDot != null) {
            val abbrNoDot = lex.abbreviationsLower[trimmedDot.lowercase(Locale("vi", "VN"))]
            if (abbrNoDot != null) "$abbrNoDot." else tok
          } else {
            tok
          }
        }
      }
      // Expand non-alphanumeric currency / math / Greek symbols (fast-path skip plain text)
      var hasSpecial = false
      for (idx in t.indices) {
        val c = t[idx]
        if (!c.isLetterOrDigit() && c != ' ' && c != ',' && c != '.' && c != '?' && c != '!' && c != '-' && c != ':' && c != ';') {
          hasSpecial = true
          break
        }
      }
      if (hasSpecial) {
        for ((sym, spoken) in lex.currencySymbols) {
          if (sym == "/" || sym == ":") continue // keep punctuation/slashes from hurting normal reading
          if (t.contains(sym)) {
            t = t.replace(sym, " $spoken ")
          }
        }
      }
    } else {
      t = t.replace("%", " phần trăm ")
        .replace("&", " và ")
        .replace("+", " cộng ")
        .replace("=", " bằng ")
        .replace("@", " a còng ")
    }

    t = fixNumbers(t)
    t = PLAIN_INT_REGEX.replace(t) { m -> readInt(m.groupValues[1]) }
    t = DUP_DATE_REGEX.replace(t, "$1 ")
    t = Normalizer.normalize(t, Normalizer.Form.NFC)
      .lowercase(Locale("vi", "VN"))
      .replace(WS_REGEX, " ")
      .trim()
    return t
  }

  private fun spellAcronym(word: String, lettersLower: Map<Char, String>): String =
    word.map { ch ->
      val lower = ch.lowercaseChar()
      lettersLower[lower] ?: LETTER_NAMES[ch.uppercaseChar()] ?: lower.toString()
    }.joinToString(" ")

  private fun read3(n: Int, full: Boolean): List<String> {
    val h = n / 100
    val t = (n / 10) % 10
    val u = n % 10
    val w = ArrayList<String>(6)
    if (h > 0 || full) {
      w.add(DIGITS[h])
      w.add("trăm")
    }
    when {
      t > 1 -> {
        w.add(DIGITS[t])
        w.add("mươi")
        when (u) {
          1 -> w.add("mốt")
          4 -> w.add("tư")
          5 -> w.add("lăm")
          in 2..9 -> w.add(DIGITS[u])
        }
      }
      t == 1 -> {
        w.add("mười")
        if (u == 5) w.add("lăm") else if (u > 0) w.add(DIGITS[u])
      }
      u > 0 -> {
        if (h > 0 || full) w.add("linh")
        w.add(DIGITS[u])
      }
    }
    return w
  }

  fun readInt(raw: String): String {
    val s = raw.trimStart('0').ifEmpty { "0" }
    if (s == "0") return "không"
    val units = arrayOf("", "nghìn", "triệu", "tỷ", "nghìn tỷ", "triệu tỷ")
    val groups = ArrayList<Int>()
    var i = s.length
    while (i > 0) {
      val start = (i - 3).coerceAtLeast(0)
      groups.add(0, s.substring(start, i).toInt())
      i -= 3
    }
    val out = ArrayList<String>()
    groups.forEachIndexed { idx, g ->
      if (g == 0) return@forEachIndexed
      val pos = groups.size - 1 - idx
      out.addAll(read3(g, idx > 0))
      if (pos in units.indices && units[pos].isNotEmpty()) out.add(units[pos])
    }
    return out.joinToString(" ")
  }

  private fun readDigits(s: String): String =
    s.map { ch -> DIGITS.getOrElse(ch - '0') { "" } }.filter { it.isNotEmpty() }.joinToString(" ")

  private fun fixNumbers(input: String): String {
    var text = MONEY_REGEX.replace(input) { m ->
      val a = m.groupValues[1].replace(".", "")
      val b = m.groupValues[2]
      "${readInt(a)}${if (b.isNotEmpty()) " phẩy ${readDigits(b)}" else ""} đồng"
    }
    text = GROUPED_INT_REGEX.replace(text) { m ->
      val a = m.groupValues[1].replace(".", "")
      val b = m.groupValues[2]
      "${readInt(a)}${if (b.isNotEmpty()) " phẩy ${readDigits(b)}" else ""}"
    }
    text = DOT_DEC_REGEX.replace(text) { m ->
      "${readInt(m.groupValues[1])} phẩy ${readInt(m.groupValues[2])}"
    }
    text = COMMA_DEC_REGEX.replace(text) { m ->
      val b = m.groupValues[2]
      "${readInt(m.groupValues[1])} phẩy ${if (b.length <= 2) readInt(b) else readDigits(b)}"
    }
    return text
  }

  fun boundedChunks(
    norm: String,
    maxChars: Int = 140,
    firstChunkMaxChars: Int = 56,
  ): List<String> {
    val result = ArrayList<String>()
    for (phrase in splitSentences(norm, maxChars, firstChunkMaxChars)) {
      var chunk = ""
      for (word in phrase.split(WS_REGEX)) {
        if (word.isEmpty()) continue
        val limit = if (result.isEmpty()) firstChunkMaxChars else maxChars
        if (chunk.isNotEmpty() && chunk.length + word.length + 1 > limit) {
          result.add(chunk)
          chunk = ""
        }
        val activeLimit = if (result.isEmpty()) firstChunkMaxChars else maxChars
        if (word.length > activeLimit) {
          if (chunk.isNotEmpty()) result.add(chunk)
          var offset = 0
          while (offset < word.length) {
            val step = if (result.isEmpty()) firstChunkMaxChars else maxChars
            result.add(word.substring(offset, min(word.length, offset + step)))
            offset += step
          }
          chunk = ""
        } else {
          chunk = if (chunk.isEmpty()) word else "$chunk $word"
        }
      }
      if (chunk.isNotEmpty()) result.add(chunk)
    }
    return result
  }

  private fun splitSentences(norm: String, maxChars: Int, firstChunkMaxChars: Int): List<String> {
    val parts = norm.split(SENTENCE_SPLIT_REGEX).map { it.trim() }.filter { it.isNotEmpty() }
    val out = ArrayList<String>()
    for (p in parts) {
      val limit = if (out.isEmpty()) firstChunkMaxChars else maxChars
      if (p.length <= limit) {
        out.add(p)
        continue
      }
      var cur = ""
      for (piece in p.split(CLAUSE_SPLIT_REGEX)) {
        val activeLimit = if (out.isEmpty()) firstChunkMaxChars else maxChars
        val candidate = if (cur.isEmpty()) piece else "$cur $piece"
        if (candidate.length > activeLimit && cur.isNotEmpty()) {
          out.add(cur.trim())
          cur = piece
        } else {
          cur = candidate
        }
      }
      if (cur.isNotEmpty()) out.add(cur.trim())
    }
    return out
  }

  fun encodeText(norm: String): EncodedText {
    val ids = ArrayList<Int>()
    val tones = ArrayList<Int>()
    val words = ArrayList<String>()
    val w2c = ArrayList<Int>()
    val joins = HashMap<Int, String>()
    var join = false

    for (match in WORD_REGEX.findAll(norm)) {
      val w = match.value
      if (w == JOIN.toString()) {
        join = true
        continue
      }
      if (join && w.isNotEmpty() && isAlnum(w[0])) {
        if (words.isNotEmpty()) joins[words.size] = "join"
        join = false
      }
      words.add(w)
      val n0 = ids.size
      if (w.isNotEmpty() && isAlnum(w[0])) {
        var tone = 1
        val base = StringBuilder()
        val nfd = Normalizer.normalize(w.lowercase(Locale("vi", "VN")), Normalizer.Form.NFD)
        for (ch in nfd) {
          val mark = TONE_MARKS[ch]
          if (mark != null) tone = mark else base.append(ch)
        }
        val nfc = Normalizer.normalize(base.toString(), Normalizer.Form.NFC)
        nfc.forEachIndexed { idx, ch ->
          ids.add(SYMBOL_IDS[ch.toString()] ?: 1)
          tones.add(tone + if (idx == 0) 7 else 0)
        }
      } else {
        ids.add(SYMBOL_IDS[w] ?: 1)
        tones.add(0)
      }
      w2c.add(ids.size - n0)
    }
    return EncodedText(ids.toIntArray(), tones.toIntArray(), words, w2c.toIntArray(), joins)
  }

  fun pyRound(x: Double): Int {
    val f = floor(x)
    val d = x - f
    return if (d > 0.5 || (d == 0.5 && f.toInt() % 2 == 1)) f.toInt() + 1 else f.toInt()
  }

  fun floorDurations(dur: IntArray, enc: EncodedText, minFrames: Int): IntArray {
    if (minFrames <= 0) return dur
    var k = 0
    enc.words.forEachIndexed { i, w ->
      val n = enc.w2c[i]
      var sum = 0
      for (j in 0 until n) sum += dur[k + j]
      if (w.isNotEmpty() && isAlnum(w[0]) && sum < minFrames) {
        val vow = ArrayList<Int>()
        for (j in 0 until n) {
          if (VOWELS.contains(SYMBOLS[enc.ids[k + j]])) vow.add(k + j)
        }
        if (vow.isEmpty() && n > 0) vow.add(k + n - 1)
        if (vow.isNotEmpty()) {
          for (q in 0 until (minFrames - sum)) {
            dur[vow[q % vow.size]]++
          }
        }
      }
      k += n
    }
    return dur
  }

  fun joinDurations(dur: IntArray, enc: EncodedText): IntArray {
    if (enc.joins.isEmpty()) return dur
    var s = 0
    enc.words.forEachIndexed { t, w ->
      val n = enc.w2c[t]
      if (w.isNotEmpty() && isAlnum(w[0]) && enc.joins[t] == "join" && n > 0) {
        dur[s] = min(dur[s], 1)
        for (q in (s + 1) until (s + n)) dur[q] = min(dur[q], 2)
        if (t > 0 && enc.words[t - 1].isNotEmpty() && isAlnum(enc.words[t - 1][0]) && s > 0) {
          dur[s - 1] = min(dur[s - 1], 2)
        }
      }
      s += n
    }
    return dur
  }
}
