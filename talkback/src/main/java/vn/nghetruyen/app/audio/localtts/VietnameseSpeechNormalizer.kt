package vn.nghetruyen.app.audio.localtts

import java.util.Locale

internal object VietnameseSpeechNormalizer {

    internal const val CACHE_REVISION = "std-letters-symbols-v5-fp32codec"

    private val DIGITS = arrayOf("không", "một", "hai", "ba", "bốn", "năm", "sáu", "bảy", "tám", "chín")
    private val SCALES = arrayOf("", "nghìn", "triệu", "tỷ", "nghìn tỷ", "triệu tỷ")

    // Standard Vietnamese letter names (Kiểu tên chữ cái chuẩn: a, á, ớ, bê, xê, dê, đê...)
    private val LETTER_MAP = mapOf(
        'ă' to "á",
        'â' to "ớ",
        'b' to "bê",
        'c' to "xê",
        'd' to "dê",
        'đ' to "đê",
        'f' to "ép",
        'g' to "giê",
        'h' to "hát",
        'j' to "di",
        'k' to "ca",
        'l' to "e lờ",
        'm' to "em mờ",
        'n' to "en nờ",
        'p' to "pê",
        'q' to "qui",
        'r' to "e rờ",
        's' to "ét",
        't' to "tê",
        'v' to "vê",
        'w' to "vê kép",
        'x' to "ích",
        'z' to "dét",
    )

    private val Y_SPELL_PREFIX_WORDS = setOf("chữ", "hoa", "cái", "tự")
    private val DATE_PREFIX_WORDS = setOf("ngày", "mùng", "mồng", "hôm", "sáng", "chiều", "tối", "đêm", "lễ", "dịp")

    private val TAG_REGEX = Regex("""<en>|</en>|<\|emotion_[123]\|>""", RegexOption.IGNORE_CASE)
    private val TECHNICAL_TOKEN_REGEX = Regex("""\S+""")
    private val TECHNICAL_EXT_REGEX = Regex("""^(.+)\.([A-Za-z][A-Za-z0-9]{1,4})$""")
    private val TECHNICAL_SPLIT_REGEX = Regex("""[_\-/\\]+""")

    private val PHONE_INTL_REGEX = Regex("""(?<![\p{L}\d])\+84(?:[ .-]?\d){9,10}(?![\p{L}\d])""")
    private val PHONE_LOCAL_REGEX = Regex("""(?<![\p{L}\d])0[1-9]\d?(?:[ .-]?\d{2,4}){2,4}(?![\p{L}\d])""")
    private val PHONE_HOTLINE_REGEX = Regex("""(?<![\p{L}\d])1[89]00(?:[ .-]?\d){4,6}(?![\p{L}\d])""")

    private val FULL_DATE_REGEX = Regex("""(?<!\d)(\d{1,2})([/\-.])(\d{1,2})\2(\d{4})(?!\d)""")
    private val ISO_DATE_REGEX = Regex("""(?<!\d)(\d{4})-(\d{1,2})-(\d{1,2})(?!\d)""")
    private val MONTH_YEAR_REGEX = Regex("""(?<!\d)(\d{1,2})/(\d{4})(?!\d)""")
    private val DAY_MONTH_REGEX = Regex("""(?<!\d)(\d{1,2})/(\d{1,2})(?!\d)""")

    private val TIME_HMS_REGEX = Regex("""(?<!\d)(\d{1,2}):(\d{2}):(\d{2})(?!\d)""")
    private val TIME_HM_REGEX = Regex("""(?<!\d)(\d{1,2}):(\d{2})(?:\s*(AM|PM|a\.m\.|p\.m\.))?(?![\p{L}\d])""", RegexOption.IGNORE_CASE)
    private val TIME_H_SHORT_REGEX = Regex("""(?<![\p{L}\d])(\d{1,2})[hH](\d{2})(?![\p{L}\d])""")
    private val TIME_H_ONLY_REGEX = Regex("""(?<![\p{L}\d])(\d{1,2})[hH](?![\p{L}\d])""")

    private val VERSION_V_REGEX = Regex("""(?<![\p{L}\d])[vV](\d+(?:\.\d+)+)(?![\p{L}\d])""")
    private val VERSION_MULTI_DOT_REGEX = Regex("""(?<![\p{L}\d])(\d+(?:\.\d+){2,})(?![\p{L}\d])""")

    private val CURRENCY_PREFIX_REGEX = Regex("""(?<![\p{L}\d])([\$€£¥₫])\s*(\d+(?:[.,]\d+)*)(?![\p{L}\d])""")
    private val NETWORK_GEN_REGEX = Regex("""(?<![\p{L}\d])([2-6])G(?![\p{L}\d])""")
    private val RESOLUTION_K_REGEX = Regex("""(?<![\p{L}\d])([248])K(?![\p{L}\d])""")

    private val UNIT_SUFFIX_REGEX = Regex(
        """(?<![\p{L}\d])((?:(?<=^|[\s(\[{=,:;])-)?\d+(?:[.,]\d+)*)\s*(Gbps|Mbps|kbps|Kbps|TB|tb|GB|gb|MB|mb|KB|kb|GHz|MHz|kHz|KHz|Hz|mAh|fps|FPS|km/h|m/s|km²|km2|m²|m2|m³|m3|km|cm|mm|kg|mg|ml|mL|ms|px|°C|℃|°F|℉|°|%|VNĐ|VND|vnd|USD|usd|₫|đ)(?![\p{L}\d])"""
    )
    private val TIGHT_UNIT_SUFFIX_REGEX = Regex(
        """(?<![\p{L}\d])((?:(?<=^|[\s(\[{=,:;])-)?\d+(?:[.,]\d+)*)(tr|g|l|L|m|s|k|K|W|V)(?![\p{L}\d])"""
    )

    private val ALPHANUM_REGEX = Regex("""(?<![\p{L}\d])(?=[\p{L}\d]*[\p{L}])(?=[\p{L}\d]*\d)[\p{L}\d]+(?![\p{L}\d])""")
    private val ALPHANUM_RUN_REGEX = Regex("""[\p{L}]+|\d+""")

    private val RANGE_REGEX = Regex("""(?<![\p{L}\d])(\d+(?:[.,]\d+)*)-(\d+(?:[.,]\d+)*)(?![\p{L}\d])""")
    private val FRACTION_REGEX = Regex("""(?<![\p{L}\d])(\d+)/(\d+)(?![\p{L}\d])""")
    private val NEGATIVE_NUM_REGEX = Regex("""(?<=^|[\s(\[{=,:;])-(\d+(?:[.,]\d+)*)(?![\p{L}\d])""")
    private val NUMBER_REGEX = Regex("""(?<![\p{L}\d])(\d+(?:[.,]\d+)*)(?![\p{L}\d])""")

    private val STANDALONE_LETTER_REGEX = Regex("""(?<![\p{L}])(?<![\p{L}]['’])([\p{L}])(?![\p{L}])(?!['’][\p{L}])""")
    private val PROTECTED_VOWEL_REGEX = Regex("""(?<![\p{L}])(?<![\p{L}]['’])([aeiouAEIOU])(?![\p{L}])(?!['’][\p{L}])""")
    private val EN_BLOCK_REGEX = Regex("""<en>.*?</en>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val MULTI_SPACE_REGEX = Regex("""[ \t\u00A0]+""")
    private val SPACE_BEFORE_PUNC_REGEX = Regex(""" +([,.;:!?…])""")
    private val LAST_WORD_REGEX = Regex("""([\p{L}]+)\s*$""")
    private val NEXT_WORD_REGEX = Regex("""^\s*([\p{L}]+)""")
    private val ASCII_WORD_REGEX = Regex("""^[A-Za-z]{2,}$""")
    private val VOWEL_CHECK_REGEX = Regex("""[aeiouyăâêôơưàáảãạằắẳẵặầấẩẫậèéẻẽẹềếểễệìíỉĩịòóỏõọồốổỗộờớởỡợùúủũụừứửữựỳýỷỹỵ]""", RegexOption.IGNORE_CASE)

    fun normalize(input: String): String {
        if (input.isBlank()) return input
        if (!TAG_REGEX.containsMatchIn(input)) return normalizeSegment(input).trim()
        val out = StringBuilder(input.length + 32)
        var cursor = 0
        for (m in TAG_REGEX.findAll(input)) {
            if (m.range.first > cursor) {
                out.append(normalizeSegment(input.substring(cursor, m.range.first)))
            }
            out.append(m.value)
            cursor = m.range.last + 1
        }
        if (cursor < input.length) {
            out.append(normalizeSegment(input.substring(cursor)))
        }
        return out.toString().trim()
    }

    private fun normalizeSegment(input: String): String {
        var text = input.replace('\u00A0', ' ').replace('\u202F', ' ')
        text = replaceTechnicalTokens(text)
        text = replacePhones(text)
        text = replaceDates(text)
        text = replaceTimes(text)
        text = replaceVersions(text)
        text = replaceCurrencyPrefix(text)
        text = NETWORK_GEN_REGEX.replace(text) { "${readInteger(it.groupValues[1])} gờ" }
        text = RESOLUTION_K_REGEX.replace(text) { "${readInteger(it.groupValues[1])} ca" }
        text = replaceUnits(text)
        text = replaceAlphanumeric(text)
        text = replaceRangesAndFractions(text)
        text = NEGATIVE_NUM_REGEX.replace(text) { "âm ${readNumberToken(it.groupValues[1])}" }
        text = NUMBER_REGEX.replace(text) { readNumberToken(it.groupValues[1]) }
        text = replaceSymbols(text)
        text = replaceStandaloneLetters(text)
        return cleanupSpaces(text)
    }

    private fun replaceTechnicalTokens(input: String): String =
        TECHNICAL_TOKEN_REGEX.replace(input) { m ->
            val raw = m.value
            var start = 0
            var end = raw.length
            while (start < end && raw[start] in "([{\"'“«") start++
            while (end > start && raw[end - 1] in ")]}\"'”».,;:!?…") end--
            val core = raw.substring(start, end)
            if (!isTechnicalIdentifier(core)) {
                raw
            } else {
                raw.substring(0, start) + formatTechnicalIdentifier(core) + raw.substring(end)
            }
        }

    private fun isTechnicalIdentifier(token: String): Boolean {
        if (token.length < 16) return false
        var hasLetter = false
        var hasDigit = false
        var sepCount = 0
        var hasUnderscore = false
        for (ch in token) {
            when {
                ch.isDigit() -> hasDigit = true
                ch.isLetter() -> hasLetter = true
                ch == '_' -> {
                    hasUnderscore = true
                    sepCount++
                }
                ch == '-' || ch == '/' || ch == '\\' -> sepCount++
            }
        }
        if (!hasLetter || !hasDigit) return false
        if (sepCount >= 2) return true
        return hasUnderscore && TECHNICAL_EXT_REGEX.matches(token)
    }

    private fun formatTechnicalIdentifier(token: String): String {
        val extMatch = TECHNICAL_EXT_REGEX.matchEntire(token)
        val stem = extMatch?.groupValues?.get(1) ?: token
        val ext = extMatch?.groupValues?.get(2)
        val parts = TECHNICAL_SPLIT_REGEX.split(stem).filter { it.isNotEmpty() }
        val spoken = ArrayList<String>(parts.size + 1)
        for (part in parts) {
            val formatted = formatTechnicalPart(part)
            if (formatted.isNotEmpty()) spoken.add(formatted)
        }
        if (!ext.isNullOrEmpty()) {
            spoken.add("chấm ${formatTechnicalPart(ext)}")
        }
        return spoken.joinToString(", ")
    }

    private fun formatTechnicalPart(part: String): String {
        val runs = ALPHANUM_RUN_REGEX.findAll(part).map { it.value }.toList()
        if (runs.isEmpty()) return part
        return runs.joinToString(" ") { run ->
            if (run[0].isDigit()) {
                formatTechnicalDigits(run)
            } else if (run.length == 1) {
                spellSingleLetter(run[0], spellY = true)
            } else if (run.all { it.isUpperCase() } && !VOWEL_CHECK_REGEX.containsMatchIn(run)) {
                run.map { spellSingleLetter(it, spellY = true) }.joinToString(" ")
            } else {
                run
            }
        }
    }

    private fun formatTechnicalDigits(digits: String): String {
        if (digits.length <= 4) return readDigits(digits)
        val groups = ArrayList<String>((digits.length + 2) / 3)
        var i = 0
        while (i < digits.length) {
            val remaining = digits.length - i
            val step = when {
                remaining == 4 -> 4
                remaining == 5 -> 2
                remaining > 4 && i == 0 && remaining % 3 == 1 -> 4
                else -> minOf(3, remaining)
            }
            groups.add(readDigits(digits.substring(i, i + step)))
            i += step
        }
        return groups.joinToString(", ")
    }

    private fun replacePhones(input: String): String {
        var text = PHONE_INTL_REGEX.replace(input) { m ->
            val raw = m.value.removePrefix("+84")
            val digits = raw.filter(Char::isDigit)
            if (digits.length in 9..10) {
                "cộng tám bốn, ${spellPhoneGroups(raw.trim())}"
            } else {
                m.value
            }
        }
        text = PHONE_HOTLINE_REGEX.replace(text) { m ->
            val digits = m.value.filter(Char::isDigit)
            if (digits.length in 8..10) {
                spellPhoneGroups(m.value)
            } else {
                m.value
            }
        }
        text = PHONE_LOCAL_REGEX.replace(text) { m ->
            val digits = m.value.filter(Char::isDigit)
            if (digits.length in 10..11) {
                spellPhoneGroups(m.value)
            } else {
                m.value
            }
        }
        return text
    }

    private fun spellPhoneGroups(raw: String): String {
        val parts = raw.split(Regex("""[\s.-]+""")).filter { it.isNotEmpty() }
        if (parts.size >= 2) {
            return parts.joinToString(", ") { readDigits(it) }
        }
        val digits = raw.filter(Char::isDigit)
        val chunks = when (digits.length) {
            10 -> listOf(digits.substring(0, 4), digits.substring(4, 7), digits.substring(7))
            11 -> listOf(digits.substring(0, 4), digits.substring(4, 7), digits.substring(7))
            9 -> listOf(digits.substring(0, 3), digits.substring(3, 6), digits.substring(6))
            8 -> listOf(digits.substring(0, 4), digits.substring(4))
            else -> listOf(digits)
        }
        return chunks.joinToString(", ") { readDigits(it) }
    }

    private fun replaceDates(input: String): String {
        var text = FULL_DATE_REGEX.replace(input) { m ->
            val d = m.groupValues[1].toIntOrNull() ?: return@replace m.value
            val mo = m.groupValues[3].toIntOrNull() ?: return@replace m.value
            val y = m.groupValues[4].toIntOrNull() ?: return@replace m.value
            if (d !in 1..31 || mo !in 1..12 || y !in 1000..2999) return@replace m.value
            val prev = previousWord(input, m.range.first)
            val prefix = if (prev == "ngày") "" else "ngày "
            "$prefix${readInteger(d.toString())} tháng ${readMonth(mo)} năm ${readInteger(y.toString())}"
        }
        text = ISO_DATE_REGEX.replace(text) { m ->
            val y = m.groupValues[1].toIntOrNull() ?: return@replace m.value
            val mo = m.groupValues[2].toIntOrNull() ?: return@replace m.value
            val d = m.groupValues[3].toIntOrNull() ?: return@replace m.value
            if (y !in 1900..2999 || mo !in 1..12 || d !in 1..31) return@replace m.value
            val prev = previousWord(text, m.range.first)
            val prefix = if (prev == "ngày") "" else "ngày "
            "$prefix${readInteger(d.toString())} tháng ${readMonth(mo)} năm ${readInteger(y.toString())}"
        }
        text = MONTH_YEAR_REGEX.replace(text) { m ->
            val mo = m.groupValues[1].toIntOrNull() ?: return@replace m.value
            val y = m.groupValues[2].toIntOrNull() ?: return@replace m.value
            if (mo !in 1..12 || y !in 1900..2999) return@replace m.value
            val prev = previousWord(text, m.range.first)
            val prefix = if (prev == "tháng") "" else "tháng "
            "$prefix${readMonth(mo)} năm ${readInteger(y.toString())}"
        }
        text = DAY_MONTH_REGEX.replace(text) { m ->
            val dStr = m.groupValues[1]
            val mStr = m.groupValues[2]
            val d = dStr.toIntOrNull() ?: return@replace m.value
            val mo = mStr.toIntOrNull() ?: return@replace m.value
            if (d !in 1..31 || mo !in 1..12) return@replace m.value
            val prev = previousWord(text, m.range.first)
            val hasLeadingZero = (dStr.length == 2 && dStr[0] == '0') || (mStr.length == 2 && mStr[0] == '0')
            val isDate = prev in DATE_PREFIX_WORDS || d > mo || hasLeadingZero
            if (!isDate) return@replace m.value
            "${readInteger(d.toString())} tháng ${readMonth(mo)}"
        }
        return text
    }

    private fun replaceTimes(input: String): String {
        var text = TIME_HMS_REGEX.replace(input) { m ->
            val h = m.groupValues[1].toIntOrNull() ?: return@replace m.value
            val min = m.groupValues[2].toIntOrNull() ?: return@replace m.value
            val sec = m.groupValues[3].toIntOrNull() ?: return@replace m.value
            if (h !in 0..23 || min !in 0..59 || sec !in 0..59) return@replace m.value
            "${readInteger(h.toString())} giờ ${readInteger(min.toString())} phút ${readInteger(sec.toString())} giây"
        }
        text = TIME_HM_REGEX.replace(text) { m ->
            val h = m.groupValues[1].toIntOrNull() ?: return@replace m.value
            val min = m.groupValues[2].toIntOrNull() ?: return@replace m.value
            if (h !in 0..23 || min !in 0..59) return@replace m.value
            val meridiem = m.groupValues[3].lowercase(Locale.ROOT).replace(".", "")
            val suffix = when (meridiem) {
                "am" -> " sáng"
                "pm" -> if (h in 7..11) " tối" else " chiều"
                else -> ""
            }
            if (min == 0) {
                "${readInteger(h.toString())} giờ$suffix"
            } else {
                "${readInteger(h.toString())} giờ ${readInteger(min.toString())} phút$suffix"
            }
        }
        text = TIME_H_SHORT_REGEX.replace(text) { m ->
            val h = m.groupValues[1].toIntOrNull() ?: return@replace m.value
            val min = m.groupValues[2].toIntOrNull() ?: return@replace m.value
            if (h !in 0..23 || min !in 0..59) return@replace m.value
            if (min == 0) "${readInteger(h.toString())} giờ"
            else "${readInteger(h.toString())} giờ ${readInteger(min.toString())}"
        }
        text = TIME_H_ONLY_REGEX.replace(text) { m ->
            val h = m.groupValues[1].toIntOrNull() ?: return@replace m.value
            if (h !in 0..24) return@replace m.value
            "${readInteger(h.toString())} giờ"
        }
        return text
    }

    private fun replaceVersions(input: String): String {
        var text = VERSION_V_REGEX.replace(input) { m ->
            val parts = m.groupValues[1].split('.')
            "vê " + parts.joinToString(" chấm ") { readVersionSegment(it) }
        }
        text = VERSION_MULTI_DOT_REGEX.replace(text) { m ->
            val token = m.groupValues[1]
            val parts = token.split('.')
            val isThousands = parts.size >= 2 &&
                parts[0].length in 1..3 &&
                !parts[0].startsWith('0') &&
                parts.drop(1).all { it.length == 3 }
            if (isThousands) {
                m.value
            } else {
                parts.joinToString(" chấm ") { readVersionSegment(it) }
            }
        }
        return text
    }

    private fun readVersionSegment(seg: String): String {
        if (seg.length > 1 && seg[0] == '0') return readDigits(seg)
        return readInteger(seg)
    }

    private fun replaceCurrencyPrefix(input: String): String =
        CURRENCY_PREFIX_REGEX.replace(input) { m ->
            val unit = when (m.groupValues[1]) {
                "$" -> "đô la"
                "€" -> "ơ rô"
                "£" -> "bảng Anh"
                "¥" -> "yên"
                "₫" -> "đồng"
                else -> ""
            }
            "${readNumberToken(m.groupValues[2], currencyContext = true)} $unit"
        }

    private fun replaceUnits(input: String): String {
        var text = UNIT_SUFFIX_REGEX.replace(input) { m ->
            val numStr = m.groupValues[1]
            val unit = m.groupValues[2]
            val isCurrency = unit in setOf("VNĐ", "VND", "vnd", "USD", "usd", "₫", "đ")
            val spokenUnit = when (unit) {
                "TB", "tb" -> "terabyte"
                "GB", "gb" -> "gigabyte"
                "MB", "mb" -> "megabyte"
                "KB", "kb" -> "kilobyte"
                "Gbps" -> "gigabit trên giây"
                "Mbps" -> "megabit trên giây"
                "kbps", "Kbps" -> "kilobit trên giây"
                "GHz" -> "gigahertz"
                "MHz" -> "megahertz"
                "kHz", "KHz" -> "kilohertz"
                "Hz" -> "héc"
                "mAh" -> "mi li am pe giờ"
                "fps", "FPS" -> "khung hình trên giây"
                "km/h" -> "ki lô mét trên giờ"
                "m/s" -> "mét trên giây"
                "km²", "km2" -> "ki lô mét vuông"
                "m²", "m2" -> "mét vuông"
                "m³", "m3" -> "mét khối"
                "km" -> "ki lô mét"
                "cm" -> "xen ti mét"
                "mm" -> "mi li mét"
                "kg" -> "ki lô gam"
                "mg" -> "mi li gam"
                "ml", "mL" -> "mi li lít"
                "ms" -> "mi li giây"
                "px" -> "điểm ảnh"
                "°C", "℃" -> "độ xê"
                "°F", "℉" -> "độ ép"
                "°" -> "độ"
                "%" -> "phần trăm"
                "VNĐ", "VND", "vnd", "₫", "đ" -> "đồng"
                "USD", "usd" -> "đô la"
                else -> unit
            }
            "${readSignedNumber(numStr, currencyContext = isCurrency)} $spokenUnit"
        }
        text = TIGHT_UNIT_SUFFIX_REGEX.replace(text) { m ->
            val numStr = m.groupValues[1]
            val unit = m.groupValues[2]
            val isCurrency = unit == "tr" || unit == "k" || unit == "K"
            val spokenUnit = when (unit) {
                "g" -> "gam"
                "l", "L" -> "lít"
                "m" -> "mét"
                "s" -> "giây"
                "k", "K" -> "nghìn"
                "tr" -> "triệu"
                "W" -> "oát"
                "V" -> "vôn"
                else -> unit
            }
            "${readSignedNumber(numStr, currencyContext = isCurrency)} $spokenUnit"
        }
        return text
    }

    private fun replaceAlphanumeric(input: String): String =
        ALPHANUM_REGEX.replace(input) { m ->
            val runs = ALPHANUM_RUN_REGEX.findAll(m.value).map { it.value }.toList()
            runs.joinToString(" ") { run ->
                if (run[0].isDigit()) {
                    if (run.length > 1 && run[0] == '0') readDigits(run) else readInteger(run)
                } else if (run.length == 1) {
                    spellSingleLetter(run[0], spellY = true)
                } else if (run.all { it.isUpperCase() } && !VOWEL_CHECK_REGEX.containsMatchIn(run)) {
                    run.map { spellSingleLetter(it, spellY = true) }.joinToString(" ")
                } else {
                    run
                }
            }
        }

    private fun replaceRangesAndFractions(input: String): String {
        var text = RANGE_REGEX.replace(input) { m ->
            "${readNumberToken(m.groupValues[1])} đến ${readNumberToken(m.groupValues[2])}"
        }
        text = FRACTION_REGEX.replace(text) { m ->
            "${readInteger(m.groupValues[1])} trên ${readInteger(m.groupValues[2])}"
        }
        return text
    }

    private fun replaceSymbols(input: String): String {
        val sb = StringBuilder(input.length + 16)
        for (ch in input) {
            when (ch) {
                '+' -> sb.append(" cộng ")
                '@' -> sb.append(" a còng ")
                '#' -> sb.append(" thăng ")
                '&' -> sb.append(" và ")
                '%' -> sb.append(" phần trăm ")
                '×' -> sb.append(" nhân ")
                '÷' -> sb.append(" chia ")
                '=' -> sb.append(" bằng ")
                '±' -> sb.append(" cộng trừ ")
                '≠' -> sb.append(" không bằng ")
                '≈', '≒' -> sb.append(" xấp xỉ ")
                '≤' -> sb.append(" nhỏ hơn hoặc bằng ")
                '≥' -> sb.append(" lớn hơn hoặc bằng ")
                '√' -> sb.append(" căn ")
                '∞' -> sb.append(" vô cực ")
                '∆', 'Δ' -> sb.append(" đen ta ")
                'π' -> sb.append(" pi ")
                '~' -> sb.append(" ngã ")
                '_' -> sb.append(" gạch dưới ")
                '｜', '|' -> sb.append(", ")
                '°' -> sb.append(" độ ")
                '€' -> sb.append(" ơ rô ")
                '£' -> sb.append(" bảng Anh ")
                '¥' -> sb.append(" yên ")
                '$' -> sb.append(" đô la ")
                '₫' -> sb.append(" đồng ")
                '¢' -> sb.append(" xen ")
                '₹' -> sb.append(" ru pi ")
                '₩', '￦' -> sb.append(" uôn ")
                '₱' -> sb.append(" pê sô ")
                '©' -> sb.append(" bản quyền ")
                '®' -> sb.append(" nhãn hiệu đã đăng ký ")
                '™' -> sb.append(" nhãn hiệu ")
                '→' -> sb.append(" mũi tên phải ")
                '←' -> sb.append(" mũi tên trái ")
                '↑' -> sb.append(" mũi tên lên ")
                '↓' -> sb.append(" mũi tên xuống ")
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    private fun replaceStandaloneLetters(input: String): String {
        val singleCharInput = input.trim().length == 1
        return STANDALONE_LETTER_REGEX.replace(input) { m ->
            val ch = m.groupValues[1][0]
            val spellY = singleCharInput || previousWord(input, m.range.first) in Y_SPELL_PREFIX_WORDS
            spellSingleLetter(ch, spellY = spellY)
        }
    }

    private fun spellSingleLetter(ch: Char, spellY: Boolean = false): String {
        val lower = ch.lowercaseChar()
        if (spellY && lower == 'y') return "i"
        LETTER_MAP[lower]?.let { return it }
        if (ch.isUpperCase()) return lower.toString()
        return ch.toString()
    }

    private fun nextWord(text: String, offset: Int): String {
        if (offset >= text.length) return ""
        val match = NEXT_WORD_REGEX.find(text.substring(offset)) ?: return ""
        return match.groupValues[1].lowercase(Locale.ROOT)
    }

    private fun shouldProtectStandaloneVowel(text: String, match: MatchResult): Boolean {
        val ch = match.groupValues[1][0].lowercaseChar()
        if (ch == 'e' || ch == 'o' || ch == 'u') return true
        if (text.trim().length == 1) return true
        val prev = previousWord(text, match.range.first)
        if (prev in Y_SPELL_PREFIX_WORDS) return true
        val next = nextWord(text, match.range.last + 1)
        if (ch == 'i' && (next == "dài" || next == "ngắn")) return true
        if (ch == 'a' && next == "còng") return true
        val prevAsciiEn = prev.isNotEmpty() && ASCII_WORD_REGEX.matches(prev)
        val nextAsciiEn = next.isNotEmpty() && ASCII_WORD_REGEX.matches(next)
        return !(prevAsciiEn || nextAsciiEn)
    }

    internal fun transformPreservingStandaloneVowels(
        input: String,
        transformChunk: (String) -> String,
        transformVowel: (Char) -> String,
    ): String {
        if (input.isBlank()) return ""
        val enRanges = EN_BLOCK_REGEX.findAll(input).map { it.range }.toList()
        val matches = PROTECTED_VOWEL_REGEX.findAll(input).filter { m ->
            enRanges.none { m.range.first >= it.first && m.range.last <= it.last } &&
                shouldProtectStandaloneVowel(input, m)
        }.toList()
        if (matches.isEmpty()) return transformChunk(input).trim()

        val out = StringBuilder(input.length + 16)
        fun appendPart(part: String, stripSyntheticPeriod: Boolean = false) {
            var trimmed = part.trim()
            if (stripSyntheticPeriod) trimmed = trimmed.trimEnd('.', ' ')
            if (trimmed.isEmpty()) return
            if (out.isNotEmpty() && trimmed.first() !in ".,!?;:…)]}\"'’”" && out.last() !in "([{\"'‘“") out.append(' ')
            out.append(trimmed)
        }
        var cursor = 0
        for (m in matches) {
            if (m.range.first > cursor) {
                val before = input.substring(cursor, m.range.first)
                if (before.isNotBlank()) {
                    val stripPeriod = before.trimEnd().lastOrNull()?.isLetterOrDigit() == true
                    appendPart(transformChunk(before), stripSyntheticPeriod = stripPeriod)
                }
            }
            val hasMore = m.range.last + 1 < input.length && input.substring(m.range.last + 1).isNotBlank()
            appendPart(transformVowel(m.groupValues[1][0].lowercaseChar()), stripSyntheticPeriod = hasMore)
            cursor = m.range.last + 1
        }
        if (cursor < input.length) {
            val tail = input.substring(cursor)
            if (tail.isNotBlank()) appendPart(transformChunk(tail))
        }
        return out.toString()
    }

    internal fun extractVietnameseVowelPhones(phonemize: (String) -> String): Map<Char, String> {
        val pairs = listOf('a' to "đa", 'e' to "đe", 'i' to "đi", 'o' to "đo", 'u' to "đu")
        val raw = pairs.map { (ch, word) -> ch to phonemize(word).trim().trimEnd('.', ' ') }
        if (raw.any { it.second.isEmpty() || it.second.contains(' ') }) return emptyMap()
        val first = raw[0].second
        var prefixLen = 0
        while (prefixLen < first.length && raw.all { prefixLen < it.second.length && it.second[prefixLen] == first[prefixLen] }) {
            prefixLen++
        }
        if (prefixLen <= 0) return emptyMap()
        val result = raw.associate { (ch, phones) -> ch to phones.substring(prefixLen) }
        return if (result.values.all { it.isNotEmpty() }) result else emptyMap()
    }

    private fun cleanupSpaces(input: String): String {
        var text = MULTI_SPACE_REGEX.replace(input, " ")
        text = SPACE_BEFORE_PUNC_REGEX.replace(text, "$1")
        return text
    }

    private fun previousWord(text: String, offset: Int): String {
        if (offset <= 0) return ""
        val prefix = text.substring(0, offset)
        val match = LAST_WORD_REGEX.find(prefix) ?: return ""
        return match.groupValues[1].lowercase(Locale.ROOT)
    }

    private fun readMonth(month: Int): String =
        if (month == 4) "tư" else readInteger(month.toString())

    private fun readSignedNumber(token: String, currencyContext: Boolean = false): String =
        if (token.startsWith('-')) {
            "âm ${readNumberToken(token.substring(1), currencyContext)}"
        } else {
            readNumberToken(token, currencyContext)
        }

    internal fun readNumberToken(token: String, currencyContext: Boolean = false): String {
        if (token.isEmpty()) return ""
        val dotCount = token.count { it == '.' }
        val commaCount = token.count { it == ',' }

        if (dotCount > 0 && commaCount > 0) {
            val lastDot = token.lastIndexOf('.')
            val lastComma = token.lastIndexOf(',')
            val decSep = if (lastComma > lastDot) ',' else '.'
            val thouSep = if (decSep == ',') '.' else ','
            val idx = token.lastIndexOf(decSep)
            val intPart = token.substring(0, idx).replace(thouSep.toString(), "")
            val fracPart = token.substring(idx + 1)
            return "${readInteger(intPart)} phẩy ${readFraction(fracPart)}"
        }

        if (dotCount >= 2) {
            val parts = token.split('.')
            if (parts[0].length in 1..3 && !parts[0].startsWith('0') && parts.drop(1).all { it.length == 3 }) {
                return readInteger(parts.joinToString(""))
            }
            return parts.joinToString(" chấm ") { readVersionSegment(it) }
        }

        if (commaCount >= 2) {
            val parts = token.split(',')
            if (parts[0].length in 1..3 && !parts[0].startsWith('0') && parts.drop(1).all { it.length == 3 }) {
                return readInteger(parts.joinToString(""))
            }
            return parts.joinToString(" phẩy ") { readVersionSegment(it) }
        }

        if (dotCount == 1) {
            val parts = token.split('.')
            val intPart = parts[0]
            val fracPart = parts[1]
            val isThousands = fracPart.length == 3 && intPart.length in 1..3 && !intPart.startsWith('0')
            if (isThousands) {
                return readInteger(intPart + fracPart)
            }
            return "${readInteger(intPart)} phẩy ${readFraction(fracPart)}"
        }

        if (commaCount == 1) {
            val parts = token.split(',')
            val intPart = parts[0]
            val fracPart = parts[1]
            val isThousands = currencyContext && fracPart.length == 3 && intPart.length in 1..3 && !intPart.startsWith('0')
            if (isThousands) {
                return readInteger(intPart + fracPart)
            }
            return "${readInteger(intPart)} phẩy ${readFraction(fracPart)}"
        }

        if (token.length > 1 && token[0] == '0') {
            return readDigits(token)
        }
        return readInteger(token)
    }

    private fun readFraction(frac: String): String {
        if (frac.isEmpty()) return ""
        if (frac.length <= 2 && !frac.startsWith('0')) {
            return readInteger(frac)
        }
        return readDigits(frac)
    }

    internal fun readDigits(digits: String): String =
        digits.filter(Char::isDigit).map { DIGITS[it - '0'] }.joinToString(" ")

    internal fun readInteger(raw: String): String {
        val digits = raw.filter(Char::isDigit)
        if (digits.isEmpty()) return ""
        val trimmed = digits.trimStart('0')
        if (trimmed.isEmpty()) return "không"
        if (trimmed.length > SCALES.size * 3) return readDigits(trimmed)

        val groups = ArrayList<Int>()
        var end = trimmed.length
        while (end > 0) {
            val start = (end - 3).coerceAtLeast(0)
            groups.add(trimmed.substring(start, end).toInt())
            end = start
        }

        val parts = ArrayList<String>()
        var emittedHigher = false
        for (i in groups.size - 1 downTo 0) {
            val g = groups[i]
            if (g == 0) continue
            val chunk = readThreeDigits(g, emittedHigher)
            if (chunk.isNotEmpty()) {
                val scale = SCALES[i]
                parts.add(if (scale.isEmpty()) chunk else "$chunk $scale")
                emittedHigher = true
            }
        }
        return parts.joinToString(" ")
    }

    private fun readThreeDigits(n: Int, needFullHundreds: Boolean): String {
        val h = n / 100
        val t = (n % 100) / 10
        val u = n % 10
        val out = ArrayList<String>(4)
        if (h > 0 || needFullHundreds) {
            out.add("${DIGITS[h]} trăm")
        }
        when {
            t == 0 && u > 0 -> {
                if (h > 0 || needFullHundreds) out.add("linh")
                out.add(DIGITS[u])
            }
            t == 1 -> {
                out.add("mười")
                when (u) {
                    0 -> Unit
                    5 -> out.add("lăm")
                    else -> out.add(DIGITS[u])
                }
            }
            t > 1 -> {
                out.add("${DIGITS[t]} mươi")
                when (u) {
                    0 -> Unit
                    1 -> out.add("mốt")
                    4 -> out.add("tư")
                    5 -> out.add("lăm")
                    else -> out.add(DIGITS[u])
                }
            }
        }
        return out.joinToString(" ")
    }
}
