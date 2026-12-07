package com.google.android.accessibility.talkback.taskassistant

import java.text.Normalizer
import java.util.Locale

object AssistantLanguage {
  @JvmStatic fun key(text: String): String =
    Normalizer.normalize(text, Normalizer.Form.NFC).lowercase(Locale.ROOT)
      .replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()

  @JvmStatic fun usable(text: String): Boolean = text.isNotBlank() &&
    !Regex("<<[^>]*>>|<\\|[^>]*\\|>|\\[(?:unk|noise|silence)]", RegexOption.IGNORE_CASE).containsMatchIn(text) &&
    text.any(Char::isLetterOrDigit)

  @JvmStatic fun query(text: String): String = key(text)
    .replace(Regex("^(?:(?:thế|vậy|còn|vậy thì|thế thì)\\s+)+"), "")
    .replace(Regex("\\s+(?:nhỉ|vậy|thế|đấy|ạ)$"), "")

  @JvmStatic fun pluginCommand(text: String): String {
    val words = query(text)
    return if (Regex("(?:(?:vị trí|địa chỉ) (?:của )?(?:tôi|mình)(?: hiện tại| bây giờ)?|(?:tôi|mình) (?:hiện tại |bây giờ )?(?:đang )?)\\s*ở đâu").matches(words) ||
      words in setOf("vị trí hiện tại ở đâu", "địa chỉ hiện tại ở đâu", "tôi đang ở đâu", "mình đang ở đâu")) "Tôi đang ở đâu" else text
  }

  fun informationQuestion(text: String): Boolean = Regex(
    "^(?:ngày (?:mai|kia)|hôm (?:nay|qua)|mấy giờ|bây giờ là mấy giờ|tại sao|vì sao|thứ mấy|bao nhiêu|thế nào)\\b")
    .containsMatchIn(query(text))

  @JvmStatic fun affirmative(text: String): Boolean = key(text) in setOf(
    "có", "đúng", "đúng rồi", "ok", "okay", "ô kê", "chính xác", "chính xác rồi", "đồng ý", "ừ", "vâng", "dạ", "bấm đi", "nhấn đi", "tiếp tục")

  @JvmStatic fun negative(text: String): Boolean = key(text) in setOf(
    "không", "không đúng", "sai", "sai rồi", "không phải", "đừng bấm", "đừng nhấn", "không đồng ý")

  fun aliases(text: String): Set<String> {
    val name = key(text)
    return when (name) {
      "tìm kiếm", "search", "tìm", "search settings", "tìm trong cài đặt" -> setOf("tìm kiếm", "search", "search settings", "tìm trong cài đặt")
      "cài đặt", "settings" -> setOf("cài đặt", "settings")
      "trang chủ", "home" -> setOf("trang chủ", "home")
      "thư viện", "library" -> setOf("thư viện", "library")
      "tiếp theo", "next" -> setOf("tiếp theo", "next")
      "quay lại", "trở về", "back" -> setOf("quay lại", "trở về", "back")
      else -> setOf(name)
    }
  }
}
