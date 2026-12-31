package vn.nghetruyen.app.audio.localtts

import kotlin.math.*

internal class UnusableSpeech : RuntimeException()

internal object TurboAudioQuality {
    private val markup = Regex("<\\|emotion_\\d+\\|>|</?en>", RegexOption.IGNORE_CASE)
    private val vowels = "aeiouyæɐɑɒɔəɘɛɜɤɯɵøœʉʊʌɪɨɚɝᵻᵿ"
    data class Assessment(val suspect: Boolean, val syllables: Int, val bursts: Int, val frames: Int,
        val ended: Boolean, val empty: Boolean, val earlyEnd: Boolean)

    fun syllables(phones: String): Int = phones.replace(markup, "").split(Regex("\\s+")).sumOf { word ->
        var count = 0
        var inVowel = false
        var consonant = true
        for (c in word) {
            when {
                c in vowels -> { if (!inVowel && consonant) count++; inVowel = true; consonant = false }
                c in "ːˈˌ" || c.isDigit() -> { inVowel = false; if (c in "ˈˌ" && count > 0) consonant = true }
                else -> { inVowel = false; consonant = true }
            }
        }
        if (word.any(Char::isLetter)) count.coerceAtLeast(1) else 0
    }

    fun isClone(voice: String) = voice.startsWith("preset_") || voice.startsWith("custom_") ||
        voice == "Ngọc Huyền" || voice == "Đức Trí"

    fun completePrompt(voice: String, phones: String, text: String = "", vowels: Map<Char, Int> = emptyMap()): String {
        val trimmed = phones.trim()
        if (!isClone(voice) || trimmed.isEmpty() || trimmed.contains("<|")) return phones
        val key = text.trim().singleOrNull()?.lowercaseChar()?.let { if (it == 'y') 'i' else it }
        if (key != null && key in "ioe") {
            val symbol = when (key) {
                'i' -> "i"
                'o' -> "ɔ"
                else -> "ɛ"
            }
            return when (vowels[key]) {
                1 -> "ˈ$symbol."
                2 -> "${symbol}ː."
                3 -> "ˈ${symbol}ː."
                else -> "$symbol."
            }
        }
        if (trimmed.last() in ".,;:!?…") return phones
        return if (syllables(trimmed) in 1..3) "$trimmed." else phones
    }

    fun guardShort(voice: String, phones: String): Boolean =
        isClone(voice) && !phones.contains("<|") && syllables(phones) in 1..3

    fun needsRetry(audio: FloatArray, phones: String, cap: Int, frames: Int, ended: Boolean): Boolean {
        val check = assess(audio, 48000, phones, cap, frames, ended)
        if (check.suspect) return true
        if (check.syllables == 1 && frames >= 11 || check.syllables == 2 && frames >= 15) return true
        if (check.syllables == 3 && frames >= 20) return true
        if (audio.size < 960) return true
        var peak = 0.0
        var tail = 0.0
        for (start in 0..(audio.size - 960) step 960) {
            var energy = 0.0
            for (i in start until start + 960) {
                val x = audio[i].toDouble()
                energy += x * x
            }
            peak = maxOf(peak, energy)
            tail = energy
        }
        return !peak.isFinite() || peak < 1e-5 || tail > peak * 0.08
    }

    fun frameLimit(phones: String): Int {
        if (phones.contains("<|emotion_")) return expressionFrameLimit(phones)
        val stripped = phones.replace(markup, "")
        val count = stripped.codePointCount(0, stripped.length)
        val hasCue = phones.contains("<|emotion_")
        val cues = Regex("<\\|emotion_[123]\\|>").findAll(phones).count()
        var limit = 24 + count * 2
        if (!hasCue) {
            val n = syllables(phones).coerceAtLeast(1)
            if (n <= 4 && count <= 24 * n) limit = minOf(limit, 13 + 5 * (n - 1))
        }
        return minOf(300, limit + cues * 38)
    }

    private fun expressionFrameLimit(input: String): Int {
        val cues = Regex("<\\|emotion_[123]\\|>")
        val cueCount = cues.findAll(input).count()
        val phones = input.replace(cues, " ")
        val vowels = "aeiouyæɐɑɒɔəɘɛɜɤɯɵøœʉʊʌɪɨɚɝᵻᵿ"
        var syllables = 0
        for (word in phones.split(Regex("\\s+"))) {
            var groups = 0
            var inVowel = false
            var consonant = true
            for (c in word) {
                when {
                    c in vowels -> { if (!inVowel && consonant) groups++; inVowel = true; consonant = false }
                    c in "ːˈˌ" || c.isDigit() -> {
                        inVowel = false
                        if (c in "ˈˌ" && groups > 0) consonant = true
                    }
                    else -> { inVowel = false; consonant = true }
                }
            }
            if (word.any { it.isLetter() }) syllables += groups.coerceAtLeast(1)
        }
        var limit = 24 + 2 * phones.codePointCount(0, phones.length)
        val count = syllables.coerceAtLeast(1)
        if (count <= 4 && phones.codePointCount(0, phones.length) <= 24 * count) limit = minOf(limit, 13 + 5 * (count - 1))
        return minOf(300, limit + cueCount * 38)
    }

    fun edgeSilence(samples: FloatArray, sampleRate: Int): Pair<Int, Int> {
        val hop = maxOf(1, sampleRate / 100)
        val windows = samples.size / hop
        var first = -1
        var last = -1
        val threshold = 10.0.pow(-45.0 / 20)
        for (frame in 0 until windows) {
            var sum = 0.0
            for (i in frame * hop until (frame + 1) * hop) sum += abs(samples[i].toDouble())
            if (sum / hop > threshold) { if (first < 0) first = frame; last = frame }
        }
        return if (first < 0) samples.size to 0 else first * hop to (samples.size - (last + 1) * hop)
    }

    fun pausePadding(previousTail: Int, next: FloatArray, sampleRate: Int, targetMillis: Int): Int =
        (sampleRate * targetMillis / 1000 - previousTail - edgeSilence(next, sampleRate).first).coerceAtLeast(0)

    private fun bursts(samples: FloatArray, sampleRate: Int): Int {
        val hop = maxOf(1, sampleRate / 100)
        val levels = DoubleArray(samples.size / hop) { frame ->
            var sum = 0.0
            for (i in frame * hop until (frame + 1) * hop) sum += samples[i].toDouble() * samples[i]
            sqrt(sum / hop)
        }
        val peak = levels.maxOrNull() ?: 0.0
        if (peak <= 1e-6) return 0
        val threshold = peak * 10.0.pow(-18.0 / 20)
        var start = -1
        var last = -1
        var result = 0
        for (i in levels.indices) if (levels[i] > threshold) {
            if (start < 0) start = i
            else if (i - last > 6) { if (last - start + 1 >= 3) result++; start = i }
            last = i
        }
        if (start >= 0 && last - start + 1 >= 3) result++
        return result
    }

    fun assess(samples: FloatArray, sampleRate: Int, phones: String, cap: Int, frames: Int, ended: Boolean): Assessment {
        val n = syllables(phones)
        val hasCue = phones.contains("<|emotion_")
        val empty = samples.isEmpty() || samples.none { abs(it) > 1e-6f }
        val count = if (!hasCue && n in 1..3) bursts(samples, sampleRate) else 0
        val phoneCount = phones.replace(markup, "").let { it.codePointCount(0, it.length) }
        val early = !hasCue && n > 3 && frames < maxOf(3, ceil(phoneCount * .18).toInt())
        val shortSuspect = !hasCue && n in 1..3 && (count > n || n <= 2 && frames >= cap - 1)
        val cueSuspect = hasCue && n == 0 && frames >= cap - 1
        return Assessment(empty || early || !ended || shortSuspect || cueSuspect, n, count, frames, ended, empty, early)
    }

    fun prefer(next: Assessment, current: Assessment): Boolean = when {
        next.empty != current.empty -> !next.empty
        next.earlyEnd != current.earlyEnd -> !next.earlyEnd
        next.suspect != current.suspect -> !next.suspect
        next.ended != current.ended -> next.ended
        next.bursts != current.bursts -> next.bursts < current.bursts
        next.suspect && next.syllables <= 3 -> next.frames < current.frames
        else -> false
    }
}
