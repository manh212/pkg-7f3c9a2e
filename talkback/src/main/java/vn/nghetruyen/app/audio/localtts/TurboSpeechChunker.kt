package vn.nghetruyen.app.audio.localtts

internal object TurboSpeechChunker {
    enum class Boundary(val pauseMillis: Int) { MINOR(300), SENTENCE(500), PARAGRAPH(700) }
    data class Chunk(val text: String, val boundary: Boundary)
    private val tokens = Regex("<en>.*?</en>[^\\s<]*|<\\|emotion_[123]\\|>[^\\s<]*|\\S+", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val connectors = "và nhưng hoặc song rồi nên vì nếu khi để do bởi".split(' ').toSet()
    private val pairs = setOf("sau khi", "trước khi", "trong khi", "mỗi khi", "đến khi", "tới khi", "cho nên", "cho đến", "bởi vì", "nếu như", "tuy nhiên", "thế nhưng", "vì vậy", "vì thế", "do đó", "sau đó")
    private val numbers = "không một mốt hai ba bốn tư năm lăm sáu bảy tám chín mười mươi trăm nghìn ngàn triệu tỷ tỉ linh lẻ phẩy chấm".split(' ').toSet()
    private val closing = ")] }\"'’”»".filterNot(Char::isWhitespace).toSet()
    private fun key(word: String) = word.trim('"', '\'', '“', '”', '‘', '’', '(', ')', '[', ']', '«', '»', '…', '.', ',', ';', ':', '!', '?').lowercase(java.util.Locale.ROOT)
    private fun ending(text: String): Boundary = if (text.trimEnd().trimEnd { it in closing }.lastOrNull()?.let { it in ".!?…" } == true) Boundary.SENTENCE else Boundary.MINOR

    private fun sentences(text: String, quotes: Boolean): Pair<List<Chunk>, Boolean> {
        val output = mutableListOf<Chunk>()
        var start = 0
        var index = 0
        var depth = 0
        var quoted = false
        while (index < text.length) {
            if (text.startsWith("<en>", index, true)) {
                val end = text.indexOf("</en>", index + 4, true)
                if (end >= 0) { index = end + 5; continue }
            }
            if (text.startsWith("<|emotion_", index)) {
                val end = text.indexOf("|>", index + 2)
                if (end >= 0) { index = end + 2; continue }
            }
            val c = text[index]
            if (quotes) when (c) {
                '"' -> quoted = !quoted
                '(', '[', '{', '“', '«' -> depth++
                ')', ']', '}', '”', '»' -> depth = (depth - 1).coerceAtLeast(0)
            }
            val newline = c == '\n' || c == '\r'
            if (newline || c in ".!?…" && depth == 0 && !quoted) {
                var end = index + 1
                if (!newline) {
                    while (end < text.length && text[end] in ".!?…") end++
                    while (end < text.length && text[end] in closing) end++
                }
                if (newline || end == text.length || text[end].isWhitespace()) {
                    val fragment = text.substring(start, end).trim()
                    if (fragment.isNotEmpty()) output += Chunk(fragment, if (newline) Boundary.PARAGRAPH else Boundary.SENTENCE)
                    else if (newline && output.isNotEmpty()) output[output.lastIndex] = output.last().copy(boundary = Boundary.PARAGRAPH)
                    start = end
                    index = end
                    continue
                }
            }
            index++
        }
        text.substring(start).trim().takeIf(String::isNotEmpty)?.let { output += Chunk(it, ending(it)) }
        return output to (depth == 0 && !quoted)
    }

    private fun longPieces(chunk: Chunk, maximum: Int): List<Chunk> {
        val words = tokens.findAll(chunk.text).map { it.value }.toList()
        if (words.isEmpty()) return emptyList()
        val slack = minOf(15, maximum / 8)
        val output = mutableListOf<Chunk>()
        var start = 0
        while (start < words.size) {
            val rest = words.subList(start, words.size).joinToString(" ")
            if (rest.length <= maximum + slack) { output += Chunk(rest, chunk.boundary); break }
            val parts = (rest.length + maximum - 1) / maximum
            val target = rest.length.toDouble() / parts
            var length = 0
            var natural = -1
            var ordinary = -1
            var fallback = start + 1
            var naturalDistance = Double.POSITIVE_INFINITY
            var ordinaryDistance = Double.POSITIVE_INFINITY
            for (end in start + 1 until words.size) {
                length += words[end - 1].length + if (end == start + 1) 0 else 1
                if (length > maximum) break
                fallback = end
                val previous = key(words[end - 1])
                val current = key(words[end])
                val next = words.getOrNull(end + 1)?.let(::key).orEmpty()
                val insidePair = "$previous $current" in pairs
                val numberBoundary = (previous in numbers || previous.all(Char::isDigit) && previous.isNotEmpty()) &&
                    (current in numbers || current.all(Char::isDigit) && current.isNotEmpty())
                val distance = kotlin.math.abs(length - target)
                val punctuation = words[end - 1].lastOrNull()?.let { it in ",;:" } == true
                if (!insidePair && length >= maximum / 3 && (punctuation || (current in connectors || "$current $next" in pairs) && previous !in connectors) && distance < naturalDistance) {
                    natural = end; naturalDistance = distance
                }
                if (!insidePair && !numberBoundary && distance < ordinaryDistance) { ordinary = end; ordinaryDistance = distance }
            }
            val end = when { natural > start -> natural; ordinary > start -> ordinary; else -> fallback }
            output += Chunk(words.subList(start, end).joinToString(" "), Boundary.MINOR)
            start = end
        }
        return output
    }

    fun split(text: String, maximum: Int = 140): List<Chunk> {
        require(maximum >= 32)
        val source = text.trim()
        if (source.isEmpty()) return emptyList()
        val first = sentences(source, true)
        val sentences = if (first.second) first.first else sentences(source, false).first
        val slack = minOf(15, maximum / 8)
        val result = mutableListOf<Chunk>()
        for (sentence in sentences) for (part in longPieces(sentence, maximum)) {
            val previous = result.lastOrNull()
            val total = (previous?.text?.length ?: 0) + 1 + part.text.length
            if (previous != null && previous.boundary != Boundary.PARAGRAPH &&
                (total <= maximum || part.text.length <= slack && total <= maximum + slack)) {
                result[result.lastIndex] = Chunk(previous.text + " " + part.text, part.boundary)
            } else result += part
        }
        return result
    }

    fun splitScreenReader(text: String, firstMaximum: Int = 96, restMaximum: Int = 128): List<Chunk> {
        val base = split(text, restMaximum)
        if (base.isEmpty()) return base
        val first = base[0]
        if (first.text.length <= firstMaximum + 8) return base
        val headParts = longPieces(first, firstMaximum)
        if (headParts.size <= 1) return base
        val out = ArrayList<Chunk>(base.size + headParts.size - 1)
        out.addAll(headParts)
        for (i in 1 until base.size) out.add(base[i])
        return out
    }
}
