package vn.nghetruyen.app.audio.localtts

internal object TurboCueFrontend {
    private val cue = Regex("<\\|emotion_[123]\\|>")
    fun safeSplitEnd(text: String, proposedEnd: Int): Int {
        val end = proposedEnd.coerceIn(0, text.length)
        val crossing = cue.findAll(text).firstOrNull { end > it.range.first && end <= it.range.last }
        return crossing?.let { if (it.range.first > 0) it.range.first else it.range.last + 1 } ?: end
    }
    fun transform(text: String, transform: (String) -> String): String {
        if (!cue.containsMatchIn(text)) return transform(text)
        val result = StringBuilder()
        var cursor = 0
        fun append(fragment: String, beforeCue: Boolean = true) {
            if (fragment.isBlank()) return
            var phones = transform(fragment).trim()

            if (beforeCue && fragment.trimEnd().lastOrNull()?.isLetterOrDigit() == true) phones = phones.trimEnd('.', ' ')
            if (phones.isBlank()) return
            if (result.isNotEmpty() && phones.first() !in ".,!?;:…)]}\"'’”") result.append(' ')
            result.append(phones)
        }
        for (match in cue.findAll(text)) {
            append(text.substring(cursor, match.range.first))
            if (result.isNotEmpty()) result.append(' ')
            result.append(match.value)
            cursor = match.range.last + 1
        }
        append(text.substring(cursor), beforeCue = false)
        return result.toString()
    }
}
