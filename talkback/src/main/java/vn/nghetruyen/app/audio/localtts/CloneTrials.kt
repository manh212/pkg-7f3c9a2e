package vn.nghetruyen.app.audio.localtts

import java.text.Normalizer
import java.util.Locale
import kotlin.math.abs
import kotlin.math.sqrt
import org.json.JSONObject

internal object CloneTrials {
    const val LIMIT = 96
    val screening = listOf("Hôm qua tôi gặp lại một người bạn cũ.", "Chiều nay mẹ về lúc mấy giờ?")
    val validation = listOf("Chúng ta về thôi.", "Buổi sáng nắng nhẹ trải dài trên con đường nhỏ ven sông.", "Cảm ơn.")
    data class Option(val source: Int, val sampling: VoiceSampling)
    data class Result(val option: Option, val scores: List<Double>) {
        val mean = scores.average()
        val rank = mean - 0.25 * sqrt(scores.map { (it - mean) * (it - mean) }.average())
    }

    fun schedule(sources: Int): List<Option> {
        require(sources > 0)
        val result = mutableListOf<Option>()
        for (round in 0 until LIMIT) {
            val k = listOf(10, 8, 32, 16, 25, 20)[round % 6]
            val group = if (round < 3) 0 else 1 + (round - 3) / 3
            val params = VoiceSampling(
                style = if (group < 4) 16 else 17 + group % 2,
                topK = k,
                temperature = listOf(0.65f, 0.55f, 0.72f, 0.8f, 0.48f, 0.61f, 0.68f, 0.76f)[group % 8],
                topP = listOf(0.95f, 0.9f, 0.98f)[group % 3],
                penalty = listOf(1.2f, 1.12f, 1.06f, 1.25f)[group % 4],
                useReference = group % 4 != 2,
            )
            for (s in 0 until sources) {
                val current = if (round < 3) params else params.copy(
                    temperature = (params.temperature + 0.025f * (s % 5 - 2) + 0.001f * round).coerceIn(0.38f, 0.94f),
                    penalty = if (s % 3 == 0) 1.18f else params.penalty,
                    useReference = if (s % 5 == 1) !params.useReference else params.useReference,
                )
                result.add(Option((s + round) % sources, current))
                if (result.size == LIMIT) return result
            }
        }
        return result
    }

    fun tuning(s: VoiceSampling): JSONObject = JSONObject()
        .put("style_token_id", s.style)
        .put("top_k", s.topK)
        .put("temperature", s.temperature.toDouble())
        .put("top_p", s.topP.toDouble())
        .put("repetition_penalty", s.penalty.toDouble())
        .put("use_ref_codes", s.useReference)

    private val word = Regex("[\\p{L}\\p{M}\\p{N}]+")
    private fun words(value: String) =
        word.findAll(Normalizer.normalize(value, Normalizer.Form.NFC).lowercase(Locale.ROOT)).map { it.value }.toList()

    fun matches(text: String, heard: String?): Boolean =
        !heard.isNullOrBlank() && words(text).let { it.isNotEmpty() && it == words(heard) }

    fun verifiedFile(file: java.io.File, bytes: Long, digest: String, poll: () -> Unit): Boolean {
        poll()
        return file.isFile && file.length() == bytes && RemoteModelPackage.hash(file, poll) == digest
    }

    fun cosine(a: FloatArray, b: FloatArray): Double {
        require(a.size == b.size && a.isNotEmpty())
        var aa = 0.0
        var bb = 0.0
        var ab = 0.0
        for (i in a.indices) {
            val x = a[i].toDouble()
            val y = b[i].toDouble()
            aa += x * x
            bb += y * y
            ab += x * y
        }
        val value = ab / sqrt(aa * bb)
        require(value.isFinite())
        return value.coerceIn(-1.0, 1.0)
    }

    fun acceptable(pcm: ShortArray, text: String): Boolean {
        val n = words(text).size
        val seconds = pcm.size / 48000.0
        if (n == 0 || seconds !in (0.07 * n)..(0.56 * n + 0.75) || pcm.size < 9600) return false
        if (pcm.count { abs(it.toInt()) >= 32765 } > pcm.size / 1000) return false
        val energy = DoubleArray(pcm.size / 960) { i ->
            var total = 0.0
            for (j in i * 960 until (i + 1) * 960) {
                val v = pcm[j].toDouble()
                total += v * v
            }
            total / 960
        }
        val peak = energy.maxOrNull() ?: return false
        if (peak < 4000 || energy.last() > peak * 0.08) return false
        val voiced = energy.map { it > peak * 0.0025 }
        if (voiced.count { it } < 5) return false
        val last = voiced.indexOfLast { it }
        var silent = 0
        for (i in voiced.indexOfFirst { it }..last) {
            silent = if (voiced[i]) 0 else silent + 1
            if (silent >= 26) return false
        }
        return !repeated(pcm)
    }

    private fun repeated(pcm: ShortArray): Boolean {
        val wave = DoubleArray(pcm.size / 24) { pcm[it * 24].toDouble() }
        val window = 520
        val stride = 20
        val sums = DoubleArray(wave.size + 1)
        for (i in wave.indices) sums[i + 1] = sums[i] + wave[i] * wave[i]
        for (a in 0..wave.size - 2 * window step 160) {
            val first = sums[a + window] - sums[a]
            if (first < window * 40000.0) continue
            for (b in a + window..wave.size - window step stride) {
                val second = sums[b + window] - sums[b]
                if (second < window * 40000.0) continue
                var dot = 0.0
                for (j in 0 until window) dot += wave[a + j] * wave[b + j]
                if (dot > 0.88 * sqrt(first * second)) return true
            }
        }
        return false
    }

    fun select(
        sources: Int,
        active: () -> Boolean,
        progress: (Int) -> Unit,
        score: (Option, String) -> Double?,
    ): Result? {
        fun evaluate(option: Option, sentences: List<String>, initial: List<Double>): Result? {
            val scores = initial.toMutableList()
            for (text in sentences) {
                if (!active()) throw InterruptedException()
                val s = score(option, text) ?: return null
                if (!s.isFinite() || s !in -1.0..1.0) return null
                scores.add(s)
            }
            return Result(option, scores)
        }
        val screened = schedule(sources).mapIndexedNotNull { index, option ->
            val result = evaluate(option, screening, emptyList())
            progress(20 + (index + 1) * 55 / LIMIT)
            result
        }.sortedByDescending { it.rank }
        val finalists = mutableListOf<Result>()
        for ((i, item) in screened.withIndex()) {
            val candidate = evaluate(item.option, validation, item.scores)
            if (candidate != null) finalists.add(candidate)
            progress(75 + (i + 1) * 24 / screened.size)
        }
        if (!active()) throw InterruptedException()
        return finalists.maxByOrNull { it.rank }
    }
}
