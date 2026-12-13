package com.google.android.accessibility.talkback.monitor

import java.text.Normalizer
import java.util.Locale

internal object LiveCommentFilter {
  private const val COMMENT_SEPARATOR = " đã bình luận: "

  private val IGNORED_EXACT = setOf(
    "trả lời", "reply", "thích", "like", "không thích", "dislike",
    "xem thêm", "view more", "ẩn", "hide", "đã thích", "liked",
    "tác giả", "creator", "chủ phòng", "host", "mod", "quản trị viên",
    "ghim", "pinned", "bình luận", "comment", "comments",
    "thêm bình luận...", "add comment...", "add a comment...",
    "viết bình luận...", "write a comment...", "bình luận công khai...",
    "nói gì đó...", "say something...", "gửi", "send",
    "theo dõi", "follow", "đang follow", "following",
    "đăng ký", "đã đăng ký", "subscribe", "subscribed",
    "chia sẻ", "share", "lưu", "save", "trang chủ", "home",
    "bạn bè", "friends", "hộp thư", "inbox", "hồ sơ", "profile",
    "phản hồi", "replies", "bình luận hàng đầu", "top comments",
    "mới nhất", "newest first", "phù hợp nhất", "most relevant",
    "tất cả bình luận", "all comments", "shorts", "video",
    "quà", "gift", "cửa hàng", "shop", "mua ngay", "buy now",
    "khám phá", "explore", "trực tiếp", "live",
    "quảng cáo", "được tài trợ", "sponsored", "ad",
  )

  private val IGNORED_PROMO_AND_SYSTEM_CONTAINS = arrayOf(
    "quảng cáo",
    "quảng bá",
    "được tài trợ",
    "sponsored",
    "promoted",
    "mua ngay",
    "buy now",
    "đặt hàng",
    "order now",
    "thêm vào giỏ",
    "add to cart",
    "giỏ hàng",
    "xem sản phẩm",
    "sản phẩm được ghim",
    "tiktok shop",
    "shop now",
    "khuyến mãi",
    "ưu đãi",
    "giảm giá",
    "flash sale",
    "voucher",
    "mã giảm",
    "freeship",
    "miễn phí vận chuyển",
    "chào mừng đến với tiktok live",
    "welcome to tiktok live",
    "nguyên tắc cộng đồng",
    "community guidelines",
  )

  private val AUTHOR_EVENT_MARKERS = arrayOf(
    " đã tham gia",
    " vừa tham gia",
    " joined",
    " đã thích phiên live",
    " đã thích live",
    " thích phiên live",
    " liked the live",
    " đã thả tim",
    " thả tim",
    " đã tặng",
    " đã gửi quà",
    " sent a gift",
    " đã chia sẻ phiên live",
    " shared the live",
  )

  private val TIME_PATTERN = Regex(
    "^(\\d+[smhdw]|\\d+\\s*(giây|phút|giờ|ngày|tuần|tháng|năm)(\\s*trước)?|vừa xong|just now|\\d+\\s*(sec|min|hr|day|wk|mo|yr)s?(\\s*ago)?|\\d{1,2}:\\d{2})$",
    RegexOption.IGNORE_CASE,
  )

  private val COUNT_PATTERN = Regex("^[\\d.,]+[kKmMbBnN]?$")

  private val BADGE_PATTERN = Regex(
    "^(lv\\.?\\s*\\d+|cấp\\s*\\d+|top\\s*\\d+|no\\.?\\s*\\d+|\\d+\\s*xu|\\d+\\s*coins?)$",
    RegexOption.IGNORE_CASE,
  )

  private val REPLY_PROMPT_PATTERN = Regex(
    "^(xem|view|ẩn|hide)\\s+\\d+.*",
    RegexOption.IGNORE_CASE,
  )

  private val VIEWER_COUNT_PATTERN = Regex(
    "^([\\d.,]+\\s*(k|m|n|tr)?\\s*(người xem|đang xem|người đang xem|mắt xem|lượt xem|viewers?|watching)|(người xem|đang xem|lượt xem|viewers?)\\s*:?\\s*[\\d.,]+\\s*(k|m|n|tr)?)$",
    RegexOption.IGNORE_CASE,
  )

  private val YT_LIKE_COUNT_PATTERN = Regex(
    "^[\\d.,]+\\s*(k|m|n|tr)?\\s*(lượt thích|likes?)$",
    RegexOption.IGNORE_CASE,
  )

  private val HAS_LETTER_OR_DIGIT = Regex("[\\p{L}\\p{N}]")
  private val HASHTAG_PATTERN = Regex("#\\S+")
  private val WHITESPACE_PATTERN = Regex("\\s+")
  private val REPEATED_CHAR_PATTERN = Regex("([\\p{L}])\\1{2,}")
  private val NON_ALNUM_PATTERN = Regex("[^\\p{L}\\p{N}\\s]+")
  private val VIETNAMESE_CHAR_PATTERN = Regex(
    "[ăâđêôơưàáảãạằắẳẵặầấẩẫậèéẻẽẹềếểễệìíỉĩịòóỏõọồốổỗộờớởỡợùúủũụừứửữựỳýỷỹỵ]",
    RegexOption.IGNORE_CASE,
  )
  private val FOREIGN_SCRIPT_PATTERN = Regex("[\\p{IsHan}\\p{IsHiragana}\\p{IsKatakana}\\p{IsHangul}\\p{IsCyrillic}\\p{IsArabic}\\p{IsThai}]")
  private val ASCII_WORD_PATTERN = Regex("[A-Za-z]{3,}")

  fun normalize(raw: String?): String {
    if (raw.isNullOrEmpty()) return ""
    return raw
      .replace(HASHTAG_PATTERN, "")
      .replace("@", "")
      .replace(WHITESPACE_PATTERN, " ")
      .trim()
      .take(300)
  }

  fun stripEmojis(raw: String?): String {
    if (raw.isNullOrEmpty()) return ""
    val sb = StringBuilder(raw.length)
    var index = 0
    while (index < raw.length) {
      val codePoint = raw.codePointAt(index)
      val charCount = Character.charCount(codePoint)
      val type = Character.getType(codePoint)
      val isEmojiOrFormat =
        type == Character.OTHER_SYMBOL.toInt() ||
          codePoint == 0xFE0F ||
          codePoint == 0xFE0E ||
          codePoint == 0x200D ||
          (codePoint in 0x1F000..0x1FAFF) ||
          (codePoint in 0x2600..0x27BF) ||
          (codePoint in 0x1F3FB..0x1F3FF)
      if (!isEmojiOrFormat) {
        sb.appendCodePoint(codePoint)
      }
      index += charCount
    }
    return sb.toString().replace(WHITESPACE_PATTERN, " ").trim()
  }

  fun cleanAuthorName(rawName: String?): String {
    if (rawName.isNullOrEmpty()) return ""
    val nfkc = Normalizer.normalize(rawName, Normalizer.Form.NFKC)
    val sb = StringBuilder(nfkc.length)
    var index = 0
    while (index < nfkc.length) {
      val codePoint = nfkc.codePointAt(index)
      val charCount = Character.charCount(codePoint)
      if (Character.isLetterOrDigit(codePoint)) {
        sb.appendCodePoint(codePoint)
      } else if (
        Character.isWhitespace(codePoint) ||
          codePoint == '_'.code ||
          codePoint == '-'.code ||
          codePoint == '.'.code
      ) {
        sb.append(' ')
      }
      index += charCount
    }
    return sb.toString().replace(WHITESPACE_PATTERN, " ").trim()
  }

  fun fuzzyKey(raw: String?): String {
    val clean = stripEmojis(raw)
    if (clean.isEmpty()) return ""
    val nfkc = Normalizer.normalize(clean, Normalizer.Form.NFKC).lowercase(Locale.ROOT)
    val collapsed = nfkc
      .replace(NON_ALNUM_PATTERN, " ")
      .replace(REPEATED_CHAR_PATTERN, "$1")
      .replace(WHITESPACE_PATTERN, " ")
      .trim()
    return collapsed.ifEmpty { clean.lowercase(Locale.ROOT) }
  }

  fun matchesVipKeyword(text: String?, keywords: List<String>): Boolean {
    if (text.isNullOrBlank() || keywords.isEmpty()) return false
    val lower = text.lowercase(Locale.ROOT)
    return keywords.any { kw -> kw.isNotEmpty() && lower.contains(kw.lowercase(Locale.ROOT)) }
  }

  fun isLikelyForeign(text: String?): Boolean {
    if (text.isNullOrBlank()) return false
    val body = extractCommentBody(text)
    if (body.length < 3) return false
    if (FOREIGN_SCRIPT_PATTERN.containsMatchIn(body)) return true
    if (VIETNAMESE_CHAR_PATTERN.containsMatchIn(body)) return false
    return ASCII_WORD_PATTERN.findAll(body).count() >= 2
  }

  fun extractCommentBody(text: String): String {
    val sepIndex = text.indexOf(COMMENT_SEPARATOR)
    return if (sepIndex >= 0) {
      text.substring(sepIndex + COMMENT_SEPARATOR.length).trim()
    } else {
      text.trim()
    }
  }

  fun isQuestionOrSubstantive(text: String): Boolean {
    val body = extractCommentBody(text)
    val lower = body.lowercase(Locale.ROOT)
    return body.contains('?') ||
      body.length >= 16 ||
      lower.contains("giá") ||
      lower.contains("bao nhiêu") ||
      lower.contains("ship") ||
      lower.contains("chốt")
  }

  fun formatSingleLine(line: String?, cleanAuthor: Boolean): String {
    val normalized = normalize(line)
    if (normalized.isEmpty()) return ""

    val colonIndex = normalized.indexOf(':')
    if (colonIndex in 1..40) {
      val rawAuthor = normalized.substring(0, colonIndex).trim()
      val body = normalized.substring(colonIndex + 1).trim()
      val author = if (cleanAuthor) cleanAuthorName(rawAuthor) else rawAuthor
      if (author.isNotEmpty() && body.isNotEmpty()) {
        return "$author$COMMENT_SEPARATOR$body"
      }
      if (body.isNotEmpty()) return body
    }

    if (cleanAuthor) {
      val lower = normalized.lowercase(Locale.ROOT)
      for (marker in AUTHOR_EVENT_MARKERS) {
        val markerIndex = lower.indexOf(marker)
        if (markerIndex > 0) {
          val rawAuthor = normalized.substring(0, markerIndex)
          val suffix = normalized.substring(markerIndex)
          val cleaned = cleanAuthorName(rawAuthor)
          if (cleaned.isNotEmpty()) {
            return cleaned + suffix
          }
        }
      }
    }

    return normalized
  }

  fun buildRowSentence(parts: List<String>, cleanAuthor: Boolean): String {
    if (parts.isEmpty()) return ""
    if (parts.size == 1) return formatSingleLine(parts[0], cleanAuthor)
    val first = if (cleanAuthor) cleanAuthorName(parts[0]) else parts[0].trim()
    val sb = StringBuilder()
    if (first.isNotEmpty()) sb.append(first)
    for (index in 1 until parts.size) {
      val next = parts[index]
      if (sb.isEmpty()) {
        sb.append(next)
      } else if (isJoinerText(next) || isGiftOrLikeEvent(next)) {
        sb.append(' ').append(next)
      } else if (index == 1) {
        sb.append(COMMENT_SEPARATOR).append(next)
      } else {
        sb.append(' ').append(next)
      }
    }
    return sb.toString().trim()
  }

  fun isJoinerText(text: String?): Boolean {
    if (text.isNullOrEmpty()) return false
    val lower = text.lowercase(Locale.ROOT)
    return lower.contains("đã tham gia") ||
      lower.contains("vừa tham gia") ||
      lower.contains("vào phòng") ||
      lower.endsWith(" joined") ||
      lower.contains(" joined the live") ||
      lower.contains(" joined")
  }

  fun isViewerCountText(text: String?): Boolean {
    if (text.isNullOrEmpty()) return false
    return VIEWER_COUNT_PATTERN.matches(stripEmojis(text))
  }

  fun isYouTubeLikeCountText(text: String?): Boolean {
    if (text.isNullOrEmpty()) return false
    val clean = stripEmojis(text)
    if (YT_LIKE_COUNT_PATTERN.matches(clean)) return true
    val lower = clean.lowercase(Locale.ROOT)
    return lower.contains("thích video này cùng với") ||
      lower.contains("like this video along with")
  }

  fun isLikeEvent(text: String?): Boolean {
    if (text.isNullOrEmpty()) return false
    val lower = text.lowercase(Locale.ROOT)
    return lower.contains("đã thích phiên live") ||
      lower.contains("đã thích live") ||
      lower.contains("thích phiên live") ||
      lower.contains("liked the live") ||
      lower.contains("tapped the screen") ||
      lower.contains("thả tim") ||
      lower.contains("đã thả tim") ||
      lower.contains("gửi tim")
  }

  fun isGiftOrShareEvent(text: String?): Boolean {
    if (text.isNullOrEmpty()) return false
    val lower = text.lowercase(Locale.ROOT)
    return lower.contains("đã tặng") ||
      lower.contains("đã gửi quà") ||
      lower.contains("sent a gift") ||
      lower.contains("đã chia sẻ phiên live") ||
      lower.contains("shared the live")
  }

  fun isGiftOrLikeEvent(text: String?): Boolean = isLikeEvent(text) || isGiftOrShareEvent(text)

  fun isNoisePart(rawText: String?): Boolean {
    val text = normalize(rawText)
    if (text.isEmpty() || text.length > 300) return true

    val lower = text.lowercase(Locale.ROOT)
    if (lower in IGNORED_EXACT) return true
    if (TIME_PATTERN.matches(text)) return true
    if (COUNT_PATTERN.matches(text)) return true
    if (BADGE_PATTERN.matches(text)) return true
    if (REPLY_PROMPT_PATTERN.matches(text)) return true
    if (!HAS_LETTER_OR_DIGIT.containsMatchIn(text)) return true

    for (promo in IGNORED_PROMO_AND_SYSTEM_CONTAINS) {
      if (lower.contains(promo)) return true
    }
    return false
  }

  fun isValidStreamingLine(rawText: String?, filterNoise: Boolean): Boolean {
    if (rawText.isNullOrBlank()) return false
    val trimmed = rawText.trim()
    if (trimmed.length > 300) return true
    if (filterNoise && isNoisePart(trimmed)) return false
    return HAS_LETTER_OR_DIGIT.containsMatchIn(trimmed)
  }

  fun isValidLine(rawText: String?, filterNoise: Boolean, ignoreShort: Boolean): Boolean {
    val text = normalize(rawText)
    if (text.isEmpty()) return false
    if (filterNoise && isNoisePart(text)) return false
    if (
      ignoreShort &&
        !isJoinerText(text) &&
        !isViewerCountText(text) &&
        !isYouTubeLikeCountText(text)
    ) {
      val body = extractCommentBody(text)
      if (body.length < 3) return false
    }
    return true
  }
}
