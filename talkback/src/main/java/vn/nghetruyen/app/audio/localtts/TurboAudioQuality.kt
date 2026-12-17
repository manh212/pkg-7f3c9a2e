package vn.nghetruyen.app.audio.localtts

import kotlin.math.*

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
