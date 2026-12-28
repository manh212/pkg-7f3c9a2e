package com.google.android.accessibility.talkback.aitts

import java.text.Normalizer
import java.util.Locale

internal object DongLaoTextNormalizer {
  private val ZERO_WIDTH = Regex("[\\u200B-\\u200D\\uFEFF]")
  private val EMOTION_TAG = Regex("<\\|emotion_\\d+\\|>")
  private val VIE_CUE_TAG = Regex("<\\|emotion_[123]\\|>")
  private val PAUSE_PUNCT = Regex("[—–•·|]+")
  private val URL_REGEX = Regex("(?i)\\b(?:https?://|www\\.)([a-z0-9-]+(?:\\.[a-z0-9-]+)+)(?:[/?#][^\\s,;]*?(?=[.,;!?]*(?:\\s|$)))?")
  private val EMAIL_REGEX = Regex("(?i)\\b([a-z0-9._%+-]+)@([a-z0-9-]+(?:\\.[a-z0-9-]+)+)\\b")
  private val NOISE_SYMBOLS = Regex("[@#*~^_`]+")
  private val REPEATED_PUNCT = Regex("([,.;:!?])\\1+")
  private val SPACE_BEFORE_PUNCT = Regex("\\s+([,.;:!?])")

  private val DOTTED_PHRASES = listOf(
    Regex("(?i)\\btp\\.?\\s*hcm\\b") to "thành phố Hồ Chí Minh",
    Regex("(?i)\\bđ/c\\b") to "địa chỉ",
    Regex("(?i)\\bv\\.v\\.(?=\\s|$|[,;!?])") to "vân vân",
    Regex("(?i)\\bwi-fi\\b") to "oai phai",
    Regex("\\bTS\\.(?=\\s)") to "tiến sĩ",
    Regex("\\bBS\\.(?=\\s)") to "bác sĩ",
    Regex("\\bGS\\.(?=\\s)") to "giáo sư",
    Regex("\\bTP\\.(?=\\s)") to "thành phố",
    Regex("\\bTX\\.(?=\\s)") to "thị xã",
  )

  private val DATE_DMY = Regex("(?i)(?:\\b(ngày)\\s+)?(?<![\\d/])(\\d{1,2})[/-](\\d{1,2})[/-](\\d{4})(?![\\d/])")
  private val TIME_FULL = Regex("(?i)(?<![\\d/])(\\d{1,2})\\s*[:hg]\\s*(\\d{2})(?:\\s*(?:phút|ph|p)(?![\\p{L}\\d]))?(?:\\s*[:p]\\s*(\\d{2})(?:\\s*(?:giây|s)(?![\\p{L}\\d]))?)?(?![\\d])")
  private val TIME_HOUR = Regex("(?<![\\d/\\p{L}])(\\d{1,2})\\s*[hHg](?![\\p{L}\\d])(?:(?i)\\s*giờ(?![\\p{L}\\d]))?")
  private val TIME_MIN = Regex("(?i)(?<![\\d/\\p{L}])(\\d{1,4})\\s*(?:ph|p)(?![\\p{L}\\d])(?:\\s*phút(?![\\p{L}\\d]))?")
  private val TIME_SEC = Regex("(?i)(?<![\\d/\\p{L}])(\\d{1,4})\\s*s(?![\\p{L}\\d])(?:\\s*giây(?![\\p{L}\\d]))?")
  private val PREV_WORD = Regex("([\\p{L}]+)\\s*$")
  private val MODEL_PREFIXES = hashSetOf("iphone", "galaxy", "note", "pixel", "redmi", "xiaomi", "pro", "plus", "ultra", "max", "mini", "series")

  private val DUP_HOUR = Regex("(?i)(\\d+\\s+giờ)(?:\\s+giờ)+(?![\\p{L}\\d])")
  private val DUP_MIN = Regex("(?i)(\\d+\\s+phút)(?:\\s+phút)+(?![\\p{L}\\d])")
  private val DUP_SEC = Regex("(?i)(\\d+\\s+giây)(?:\\s+giây)+(?![\\p{L}\\d])")
  private val DUP_DAY = Regex("(?i)(?<![\\p{L}\\d])ngày\\s+ngày(?=\\s+\\d)")

  private val UNIT_COMPOUND = listOf(
    Regex("(?i)\\b3g\\b") to "ba gờ",
    Regex("(?i)\\b4g\\b") to "bốn gờ",
    Regex("(?i)\\b5g\\b") to "năm gờ",
    Regex("(?i)\\b6g\\b") to "sáu gờ",
    Regex("(?i)\\bkm/h\\b") to "ki lô mét trên giờ",
    Regex("(?i)\\bm/s\\b") to "mét trên giây",
    Regex("(?i)\\bkwh\\b") to "ki lô oát giờ",
    Regex("(?i)\\bmah\\b") to "mi li am pe giờ",
    Regex("(?i)(\\d+(?:[.,]\\d+)?)\\s*m(?:²|2)(?![\\p{L}\\d])") to "$1 mét vuông",
    Regex("(?i)(\\d+(?:[.,]\\d+)?)\\s*m(?:³|3)(?![\\p{L}\\d])") to "$1 mét khối",
    Regex("(\\d+(?:[.,]\\d+)?)\\s*°\\s*C\\b") to "$1 độ xê",
    Regex("(\\d+(?:[.,]\\d+)?)\\s*°\\s*F\\b") to "$1 độ ép",
    Regex("(\\d+(?:[.,]\\d+)?)\\s*GB(?![\\p{L}\\d])") to "$1 ghi ga bai",
    Regex("(\\d+(?:[.,]\\d+)?)\\s*MB(?![\\p{L}\\d])") to "$1 mê ga bai",
    Regex("(\\d+(?:[.,]\\d+)?)\\s*KB(?![\\p{L}\\d])") to "$1 ki lô bai",
    Regex("(\\d+(?:[.,]\\d+)?)\\s*TB(?![\\p{L}\\d])") to "$1 tê ra bai",
    Regex("(?i)(\\d+(?:[.,]\\d+)?)\\s*kg(?![\\p{L}\\d])") to "$1 ki lô gam",
    Regex("(?i)(\\d+(?:[.,]\\d+)?)\\s*km(?![\\p{L}\\d])") to "$1 ki lô mét",
    Regex("(?i)(\\d+(?:[.,]\\d+)?)\\s*cm(?![\\p{L}\\d])") to "$1 xăng ti mét",
    Regex("(?i)(\\d+(?:[.,]\\d+)?)\\s*mm(?![\\p{L}\\d])") to "$1 mi li mét",
    Regex("(?i)(\\d+(?:[.,]\\d+)?)\\s*ml(?![\\p{L}\\d])") to "$1 mi li lít",
    Regex("(?i)(\\d+(?:[.,]\\d+)?)\\s*mg(?![\\p{L}\\d])") to "$1 mi li gam",
    Regex("(?i)(\\d+(?:[.,.]\\d+)*)\\s*(?:vnđ|vnd|đ)(?![\\p{L}\\d])") to "$1 đồng",
  )

  private val SINGLE_LETTER_NAMES = hashMapOf(
    "b" to "bê",
    "c" to "xê",
    "d" to "dê",
    "f" to "ép",
    "g" to "gờ",
    "h" to "hát",
    "j" to "giây",
    "k" to "ca",
    "l" to "e lờ",
    "m" to "em mờ",
    "n" to "en nờ",
    "p" to "pê",
    "q" to "quy",
    "r" to "e rờ",
    "s" to "ét",
    "t" to "tê",
    "v" to "vê",
    "w" to "vê kép",
    "x" to "ích",
    "z" to "dét",
  )

  private val TOKEN = Regex("[\\p{L}\\p{N}]+")
  private val WHITESPACE = Regex("\\s+")

  private val EXACT_ACRONYMS = hashMapOf(
    "UBND" to "ủy ban nhân dân",
    "HĐND" to "hội đồng nhân dân",
    "TNHH" to "trách nhiệm hữu hạn",
    "THPT" to "trung học phổ thông",
    "THCS" to "trung học cơ sở",
    "BĐS" to "bất động sản",
    "BHXH" to "bảo hiểm xã hội",
    "BHYT" to "bảo hiểm y tế",
    "CCCD" to "căn cước công dân",
    "CMND" to "chứng minh nhân dân",
    "CSGT" to "cảnh sát giao thông",
    "PCCC" to "phòng cháy chữa cháy",
    "CNTT" to "công nghệ thông tin",
    "MXH" to "mạng xã hội",
    "CLB" to "câu lạc bộ",
    "BGH" to "ban giám hiệu",
    "BCH" to "ban chấp hành",
    "BTC" to "ban tổ chức",
    "TGĐ" to "tổng giám đốc",
    "PTGĐ" to "phó tổng giám đốc",
    "SĐT" to "số điện thoại",
    "STK" to "số tài khoản",
    "NSX" to "ngày sản xuất",
    "HSD" to "hạn sử dụng",
    "PGD" to "phòng giao dịch",
    "PGS" to "phó giáo sư",
    "ThS" to "thạc sĩ",
    "QĐ" to "quyết định",
    "NĐ" to "nghị định",
    "NQ" to "nghị quyết",
    "ĐH" to "đại học",
    "CĐ" to "cao đẳng",
    "OTP" to "ô tê pê",
    "QR" to "quy rờ",
    "SMS" to "ét em ét",
    "GPS" to "gi pi ét",
    "PDF" to "pi đi ép",
    "APK" to "a pê ca",
    "URL" to "u rờ lờ",
    "TV" to "ti vi",
    "ATM" to "a tê em",
    "USB" to "u ét bê",
    "LED" to "lét",
    "LCD" to "eo xi đi",
    "CPU" to "xê pê u",
    "GPU" to "gi pê u",
    "AI" to "ây ai",
    "UI" to "u i",
    "ID" to "ai đi",
    "FAQ" to "hỏi đáp",
    "VIP" to "víp",
    "VAT" to "vê a tê",
    "GDP" to "gi đi pi",
    "FDI" to "ép đi ai",
    "CEO" to "xi i ô",
    "CTO" to "xi ti ô",
    "PR" to "pi a",
    "OK" to "ô kê",
    "BIDV" to "bi ai đi vi",
    "ACB" to "a xê bê",
    "SHB" to "ét hát bê",
    "OCB" to "ô xê bê",
    "MSB" to "em ét bê",
    "HDBank" to "hát đê băng",
    "TPBank" to "ti pi băng",
    "VPBank" to "vi pi băng",
    "MBBank" to "em bi băng",
  )

  private val WORD_LEXICON = hashMapOf(
    "zalo" to "da lô",
    "zalopay" to "da lô pây",
    "vnpay" to "vi en pây",
    "momo" to "mô mô",
    "shopee" to "sóp pi",
    "lazada" to "la da đa",
    "tiki" to "ti ki",
    "grab" to "gờ ráp",
    "vietcombank" to "việt com băng",
    "vietinbank" to "việt tin băng",
    "techcombank" to "tếch com băng",
    "agribank" to "a gờ ri băng",
    "sacombank" to "sa com băng",
    "wifi" to "oai phai",
    "3g" to "ba gờ",
    "4g" to "bốn gờ",
    "5g" to "năm gờ",
    "tphcm" to "thành phố Hồ Chí Minh",
    "sđt" to "số điện thoại",
    "stk" to "số tài khoản",
    "nsx" to "ngày sản xuất",
    "hsd" to "hạn sử dụng",
    "ok" to "ô kê",
    "email" to "i meo",
    "meridian" to "mê ri đi an",
  )

  fun normalize(text: String): String {
    var cleaned = Normalizer.normalize(text, Normalizer.Form.NFC)
    val singleTrimmed = cleaned.trim()
    if (singleTrimmed.length == 1) {
      val letterName = SINGLE_LETTER_NAMES[singleTrimmed.lowercase(Locale.ROOT)]
      if (letterName != null) return "$letterName."
    }
    cleaned = ZERO_WIDTH.replace(cleaned, "")
    cleaned = EMOTION_TAG.replace(cleaned, " ")
    cleaned = cleaned
      .replace('…', '.')
      .replace('“', '"')
      .replace('”', '"')
      .replace('‘', '\'')
      .replace('’', '\'')
    cleaned = PAUSE_PUNCT.replace(cleaned, ", ")
    cleaned = EMAIL_REGEX.replace(cleaned) { m ->
      val user = m.groupValues[1].replace('.', ' ')
      val domain = m.groupValues[2].replace(".", " chấm ")
      "$user a còng $domain"
    }
    cleaned = URL_REGEX.replace(cleaned) { m ->
      m.groupValues[1].replace(".", " chấm ")
    }
    for ((pattern, replacement) in DOTTED_PHRASES) {
      cleaned = pattern.replace(cleaned, replacement)
    }
    cleaned = NOISE_SYMBOLS.replace(cleaned, " ")
    cleaned = DATE_DMY.replace(cleaned) { m ->
      val day = m.groupValues[2]
      val month = m.groupValues[3]
      val year = m.groupValues[4]
      "ngày $day tháng $month năm $year"
    }
    cleaned = TIME_FULL.replace(cleaned) { m ->
      val hour = m.groupValues[1]
      val min = m.groupValues[2]
      val sec = m.groupValues[3]
      if (sec.isNotEmpty()) {
        "$hour giờ $min phút $sec giây"
      } else if (min == "00") {
        "$hour giờ"
      } else {
        "$hour giờ $min phút"
      }
    }
    for ((pattern, replacement) in UNIT_COMPOUND) {
      cleaned = pattern.replace(cleaned, replacement)
    }
    cleaned = TIME_HOUR.replace(cleaned) { m -> "${m.groupValues[1]} giờ" }
    cleaned = TIME_MIN.replace(cleaned) { m -> "${m.groupValues[1]} phút" }
    cleaned = TIME_SEC.replace(cleaned) { m ->
      val prev = PREV_WORD.find(cleaned.substring(0, m.range.first))?.groupValues?.get(1)?.lowercase(Locale.ROOT)
      if (prev != null && prev in MODEL_PREFIXES) m.value else "${m.groupValues[1]} giây"
    }
    cleaned = DUP_HOUR.replace(cleaned, "$1")
    cleaned = DUP_MIN.replace(cleaned, "$1")
    cleaned = DUP_SEC.replace(cleaned, "$1")
    cleaned = DUP_DAY.replace(cleaned, "ngày")
    cleaned = TOKEN.replace(cleaned) { m ->
      val raw = m.value
      EXACT_ACRONYMS[raw] ?: WORD_LEXICON[raw.lowercase(Locale.ROOT)] ?: raw
    }
    cleaned = REPEATED_PUNCT.replace(cleaned, "$1")
    cleaned = SPACE_BEFORE_PUNCT.replace(cleaned, "$1")
    cleaned = WHITESPACE.replace(cleaned, " ").trim()
    if (cleaned.isEmpty()) return "."
    return if (cleaned.last() in listOf('.', '!', '?', '"', '\'')) cleaned else "$cleaned."
  }

  fun normalizePreservingCues(text: String): String {
    if (!VIE_CUE_TAG.containsMatchIn(text)) return normalize(text)
    val result = StringBuilder()
    var cursor = 0
    for (match in VIE_CUE_TAG.findAll(text)) {
      val fragment = text.substring(cursor, match.range.first)
      if (fragment.isNotBlank()) {
        val cleaned = normalize(fragment).trimEnd('.', ' ')
        if (cleaned.isNotEmpty() && cleaned != ".") {
          if (result.isNotEmpty()) result.append(' ')
          result.append(cleaned)
        }
      }
      if (result.isNotEmpty()) result.append(' ')
      result.append(match.value)
      cursor = match.range.last + 1
    }
    val tail = text.substring(cursor)
    if (tail.isNotBlank()) {
      val cleaned = normalize(tail)
      if (cleaned.isNotEmpty() && cleaned != ".") {
        if (result.isNotEmpty()) result.append(' ')
        result.append(cleaned)
      }
    }
    return if (result.isEmpty()) "." else result.toString()
  }
}
