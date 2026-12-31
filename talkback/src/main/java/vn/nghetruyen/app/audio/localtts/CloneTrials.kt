package vn.nghetruyen.app.audio.localtts

import java.text.Normalizer
import java.util.Locale
import kotlin.math.abs
import kotlin.math.sqrt
import org.json.JSONObject

internal object CloneTrials {
    const val LIMIT = 24
    const val REFINEMENTS = 8
    const val VALIDATION_LIMIT = 4
    const val FINALISTS_LIMIT = 2
    val screening = listOf("Buổi sáng nắng nhẹ trải dài trên con đường nhỏ ven sông.", "Hôm qua tôi gặp lại một người bạn cũ.")
    val validation = listOf("Chiều nay mẹ về lúc mấy giờ?")
    data class Option(val source: Int, val sampling: VoiceSampling)
    data class Result(val option: Option, val scores: List<Double>, val attempts: Int = 0,
                      val brightnessMatch: Double? = null, val balance: VoiceBalance? = null,
                      val shortChecks: Int = 0) {
        val mean = scores.average()
        val rank = mean - 0.25 * sqrt(scores.map { (it - mean) * (it - mean) }.average())
    }

    val playbackOrder = compareByDescending<Result> {
        it.rank + 0.04 * (it.brightnessMatch ?: 0.0) + 0.022 * it.shortChecks
    }.thenByDescending { it.mean }

    fun schedule(sources: Int): List<Option> {
        require(sources in 1..LIMIT)
        val profiles = listOf(
            Triple(10, 0.55f, 0.95f) to 1.00f,
            Triple(8, 0.45f, 0.95f) to 1.00f,
            Triple(10, 0.55f, 0.95f) to 1.08f,
        )
        val choices = linkedSetOf<Option>()
        for (style in listOf(16, 17)) {
            for ((triple, penalty) in profiles) {
                val (topK, temperature, topP) = triple
                for (source in 0 until sources) {
                    choices.add(
                        Option(
                            source,
                            VoiceSampling(
                                style = style,
                                topK = topK,
                                temperature = temperature,
                                topP = topP,
                                penalty = penalty,
                                useReference = true,
                            ),
                        )
                    )
                }
            }
        }
        return choices.toList()
    }

    private fun refine(initial: List<Option>, ranked: List<Result>, sources: Int): List<Option> {
        if (ranked.isEmpty() || sources <= 0) return emptyList()
        val choices = LinkedHashSet(initial)
        val limit = initial.size + REFINEMENTS
        val winners = ranked.take(4)
        for (step in 0..11) {
            for (item in winners) {
                val p = item.option.sampling
                val raw = when (step) {
                    0 -> p.copy(temperature = p.temperature - 0.04f)
                    1 -> p.copy(temperature = p.temperature + 0.04f)
                    2 -> p.copy(topK = p.topK - 2)
                    3 -> p.copy(topK = p.topK + 2)
                    4 -> p.copy(penalty = p.penalty - 0.04f)
                    5 -> p.copy(penalty = p.penalty + 0.04f)
                    6 -> p.copy(topP = p.topP - 0.025f)
                    7 -> p.copy(topP = p.topP + 0.025f)
                    8 -> p.copy(temperature = p.temperature - 0.02f)
                    9 -> p.copy(temperature = p.temperature + 0.02f)
                    10 -> p.copy(topK = p.topK - 4)
                    else -> p.copy(topK = p.topK + 4)
                }
                val adjusted = raw.copy(
                    topK = raw.topK.coerceIn(4, 32),
                    temperature = raw.temperature.coerceIn(0.25f, 0.85f),
                    topP = raw.topP.coerceIn(0.85f, 1.0f),
                    penalty = raw.penalty.coerceIn(1.00f, 1.30f),
                    useReference = true,
                )
                choices.add(item.option.copy(sampling = adjusted))
                if (choices.size == limit) return choices.drop(initial.size)
            }
        }
        return choices.drop(initial.size)
    }

    fun tuning(s: VoiceSampling, balance: VoiceBalance? = null): JSONObject = JSONObject()
        .put("style_token_id", s.style)
        .put("top_k", s.topK)
        .put("temperature", s.temperature.toDouble())
        .put("top_p", s.topP.toDouble())
        .put("repetition_penalty", s.penalty.toDouble())
        .put("use_ref_codes", s.useReference)
        .apply {
            if (balance != null) {
                put("tone", balance.tone.json())
                put("brightness_db", balance.brightness)
            }
        }

    private val word = Regex("[\\p{L}\\p{M}\\p{N}]+")
    private fun words(value: String) =
        word.findAll(Normalizer.normalize(value, Normalizer.Form.NFC).lowercase(Locale.ROOT)).map { it.value }.toList()

    fun matches(text: String, heard: String?): Boolean {
        if (heard.isNullOrBlank()) return false
        val expected = words(text)
        if (expected.isEmpty()) return false
        val actual = words(heard)
        if (expected.size <= 4) return expected == actual
        if (actual.size !in (expected.size - 1)..(expected.size + 1)) return false
        val dp = IntArray(actual.size + 1)
        for (i in expected.indices) {
            var prev = 0
            for (j in actual.indices) {
                val cur = dp[j + 1]
                dp[j + 1] = if (expected[i] == actual[j]) prev + 1 else maxOf(cur, dp[j])
                prev = cur
            }
        }
        return dp[actual.size] >= expected.size - 1
    }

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

    fun measureBrightness(original: Result, target: Double?, levels: List<Double>): Result {
        if (target == null || levels.size < screening.size + validation.size) return original
        return original.copy(brightnessMatch = VoiceBrightness.match(target, VoiceBrightness.median(levels)))
    }

    fun selectTop(
        sources: Int,
        active: () -> Boolean,
        progress: (Int) -> Unit,
        score: (Option, String) -> Double?,
    ): List<Result> {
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
        val initial = schedule(sources)
        val screened = mutableListOf<Result>()
        fun screen(options: List<Option>, from: Int, span: Int) {
            for ((index, option) in options.withIndex()) {
                evaluate(option, screening, emptyList())?.let { screened.add(it) }
                progress(from + (index + 1) * span / options.size)
            }
        }
        screen(initial, 40, 28)
        val extra = refine(initial, screened.sortedByDescending { it.rank }, sources)
        screen(extra, 68, 12)
        val candidates = screened.sortedByDescending { it.rank }.take(VALIDATION_LIMIT)
        val finalists = mutableListOf<Result>()
        for ((i, item) in candidates.withIndex()) {
            val candidate = evaluate(item.option, validation, item.scores)
            if (candidate != null) finalists.add(candidate)
            progress(80 + (i + 1) * 19 / candidates.size)
        }
        if (!active()) throw InterruptedException()
        return finalists.sortedWith(compareByDescending<Result> { it.mean }.thenByDescending { it.rank })
            .take(FINALISTS_LIMIT)
            .map { it.copy(attempts = initial.size + extra.size) }
    }
}
