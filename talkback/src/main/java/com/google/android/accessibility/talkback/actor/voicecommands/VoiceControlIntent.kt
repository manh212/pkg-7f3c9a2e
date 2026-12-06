package com.google.android.accessibility.talkback.actor.voicecommands

object VoiceControlIntent {
  data class Adjustment(
    val kind: VoiceCommandParameters.PercentKind?,
    val absolute: Int? = null,
    val delta: Int? = null,
    val problem: String? = null,
  )

  private val polite = Regex("\\b(vui long|lam on|giup|gium|ho|cho toi|cho minh|toi|minh|ban|hay|nhe|nha|voi)\\b")
  private val permitted = setOf("tang", "giam", "nhanh", "cham", "hon", "toc", "do", "doc", "noi", "giong",
    "am", "luong", "nhac", "video", "phim", "da", "phuong", "tien", "len", "xuong", "ve", "o", "muc",
    "bang", "thanh", "dat", "chinh", "dieu", "them", "bot", "di", "phan", "tram", "%", "lai", "mot", "chut", "va", "roi")

  @JvmStatic @JvmOverloads
  fun parse(text: String, recentKind: VoiceCommandParameters.PercentKind? = null): Adjustment? {
    val raw = VoiceCommandMatcher.stripDiacritics(VoiceCommandMatcher.normalize(text))
    val words = raw.replace(Regex("[?!.,]+$"), "")
    val control = Regex("\\b(toc do|tang toc|giam toc|am luong|doc nhanh|doc cham|noi nhanh|noi cham)\\b").containsMatchIn(words)
    val change = Regex("\\b(tang|giam|nhanh|cham)\\b").containsMatchIn(words)
    val negated = Regex("\\b(khong|dung|chua|cho co)\\b").containsMatchIn(words)
    if (negated && (control || change && recentKind != null) && !Regex("^(nhan|gui|viet|go|tim|mo|noi rang)\\b").containsMatchIn(words)) {
      return Adjustment(null, problem = "Đã giữ nguyên cài đặt")
    }
    val cleaned = polite.replace(words, " ").replace(Regex("\\s+"), " ").trim()
    if (!Regex("^(tang|giam|dat|chinh|dieu chinh|toc do|am luong|doc nhanh|doc cham|noi nhanh|noi cham)\\b").containsMatchIn(cleaned)) return null
    if (!control && !change) return null
    if (Regex("[-−]\\s*\\d").containsMatchIn(text)) return Adjustment(null, problem = "Mức phần trăm không được âm")
    val converted = VietnameseNumbers.convert(cleaned.replace("một chút", "").replace("mot chut", ""))
    val tokens = converted.replace("%", " % ").split(Regex("\\s+")).filter(String::isNotEmpty)
    if (tokens.any { it !in permitted && !it.matches(Regex("\\d+")) }) return null
    val speed = Regex("\\b(toc do|tang toc|giam toc|doc nhanh|doc cham|noi nhanh|noi cham)\\b").containsMatchIn(cleaned)
    val volume = Regex("\\bam luong\\b").containsMatchIn(cleaned)
    if (speed && volume) return Adjustment(null, problem = "Hãy nêu một cài đặt: tốc độ đọc hoặc âm lượng")
    val media = Regex("\\b(nhac|video|phim|da phuong tien)\\b").containsMatchIn(cleaned)
    if (volume && media && Regex("\\b(giong|doc|noi)\\b").containsMatchIn(cleaned)) {
      return Adjustment(null, problem = "Hãy nêu một cài đặt: âm lượng giọng đọc hoặc âm lượng nhạc")
    }
    val kind = when {
      speed -> VoiceCommandParameters.PercentKind.SPEECH_RATE
      volume && media -> VoiceCommandParameters.PercentKind.MEDIA_VOLUME
      volume -> VoiceCommandParameters.PercentKind.SPEECH_VOLUME
      else -> recentKind
    } ?: return Adjustment(null, problem = "Bạn muốn chỉnh tốc độ đọc hay âm lượng?")
    val numbers = tokens.filter { it.matches(Regex("\\d+")) }
    if (numbers.size > 1) return Adjustment(null, problem = "Hãy nêu một mức phần trăm")
    val number = numbers.singleOrNull()?.toIntOrNull()
    if (numbers.isNotEmpty() && number == null) return Adjustment(kind, problem = "Mức phần trăm chưa hợp lệ")
    val up = tokens.any { it == "tang" || it == "nhanh" }
    val down = tokens.any { it == "giam" || it == "cham" }
    if (up && down) return Adjustment(kind, problem = "Bạn muốn tăng hay giảm?")
    val absolute = number != null && (tokens.any { it in setOf("len", "xuong", "ve", "bang", "thanh", "muc", "dat", "chinh") } || !up && !down)
    if (absolute) {
      val range = if (kind == VoiceCommandParameters.PercentKind.SPEECH_RATE) 1..999 else 0..100
      return if (number!! in range) Adjustment(kind, absolute = number)
        else Adjustment(kind, problem = if (range.last == 999) "Tốc độ đọc phải từ 1 đến 999 phần trăm" else "Âm lượng phải từ 0 đến 100 phần trăm")
    }
    if (!up && !down) return Adjustment(kind, problem = "Bạn muốn đặt mức bao nhiêu?")
    val step = number ?: 10
    if (step !in 1..999) return Adjustment(kind, problem = "Mức thay đổi phải từ 1 đến 999")
    return Adjustment(kind, delta = if (up) step else -step)
  }
}
