package vn.nghetruyen.app.audio.localtts

import java.text.Normalizer
import java.util.Locale
import kotlin.math.abs
import kotlin.math.sqrt
import org.json.JSONObject

internal object CloneTrials {
    const val LIMIT = 384
    const val REFINEMENTS = 128
    val screening = listOf("Hôm qua tôi gặp lại một người bạn cũ.", "Chiều nay mẹ về lúc mấy giờ?")
    val validation = listOf("Chúng ta về thôi.", "Buổi sáng nắng nhẹ trải dài trên con đường nhỏ ven sông.", "Cảm ơn.")
    data class Option(val source: Int, val sampling: VoiceSampling)
    data class Result(val option: Option, val scores: List<Double>, val attempts: Int = 0,
                      val brightnessDb: Double = 0.0, val brightnessMatch: Double? = null,
                      val lengthEq: VoiceLengthEq = VoiceLengthEq.NONE) {
        val mean = scores.average()
        val rank = mean - 0.25 * sqrt(scores.map { (it - mean) * (it - mean) }.average())
    }

    fun schedule(sources: Int): List<Option> {
        require(sources in 1..LIMIT / 3)
        val choices = linkedSetOf<Option>()
        for (k in listOf(10, 8, 32)) {
            for (source in 0 until sources) {
                choices.add(Option(source, VoiceSampling(topK = k, temperature = 0.65f)))
            }
        }
        extend(choices, sources, LIMIT, 2026L)
        return choices.toList()
    }

    private fun extend(choices: MutableSet<Option>, sources: Int, size: Int, seed: Long) {
        val random = java.util.Random(seed)
        val keys = intArrayOf(4, 6, 8, 10, 12, 16, 20, 24, 25, 28, 32, 40, 48, 64)
        var index = 0
        while (choices.size < size) {
            val params = VoiceSampling(
                style = 16 + random.nextInt(3),
                topK = keys[random.nextInt(keys.size)],
                temperature = (42 + random.nextInt(49)) / 100f,
                topP = (84 + random.nextInt(16)) / 100f,
                penalty = (104 + random.nextInt(29)) / 100f,
                useReference = random.nextInt(4) != 0,
            )
            if (choices.add(Option(index % sources, params))) index++
        }
    }

    private fun refine(initial: List<Option>, ranked: List<Result>, sources: Int): List<Option> {
        val choices = LinkedHashSet(initial)
        val limit = initial.size + REFINEMENTS
        val winners = ranked.take(16)
        for (step in 0..11) {
            for (item in winners) {
                val p = item.option.sampling
                val adjusted = when (step) {
                    0 -> p.copy(temperature = p.temperature - 0.03f)
                    1 -> p.copy(temperature = p.temperature + 0.03f)
                    2 -> p.copy(topK = maxOf(1, p.topK - 2))
                    3 -> p.copy(topK = minOf(64, p.topK + 2))
                    4 -> p.copy(penalty = maxOf(1f, p.penalty - 0.035f))
                    5 -> p.copy(penalty = p.penalty + 0.035f)
                    6 -> p.copy(topP = p.topP - 0.025f)
                    7 -> p.copy(topP = minOf(1f, p.topP + 0.025f))
                    8 -> p.copy(useReference = !p.useReference)
                    9 -> p.copy(style = if (p.style == 18) 16 else p.style + 1)
                    10 -> p.copy(temperature = p.temperature - 0.06f)
                    else -> p.copy(temperature = p.temperature + 0.06f)
                }
                choices.add(item.option.copy(sampling = adjusted))
                if (choices.size == limit) return choices.drop(initial.size)
            }
        }
        extend(choices, sources, limit, 2027L)
        return choices.drop(initial.size)
    }

    fun tuning(s: VoiceSampling, brightnessDb: Double = 0.0,
               lengthEq: VoiceLengthEq = VoiceLengthEq.NONE): JSONObject = JSONObject()
        .put("length_eq_db", lengthEq.json())
        .put("brightness_db", brightnessDb.also { require(it in 0.0..1.6) })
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

    fun balance(
        original: Result,
        target: Double?,
        levels: List<Double>,
        check: (Double, String) -> Pair<Double, Double>?,
    ): Result {
        val prompts = screening + validation
        if (target == null || levels.size != prompts.size) return original
        val actual = VoiceBrightness.median(levels)
        var best = original.copy(brightnessMatch = VoiceBrightness.match(target, actual))
        for (db in VoiceBrightness.gains(target, actual)) {
            val valid = mutableListOf<Pair<Double, Double>>()
            for (text in prompts) {
                val measurement = check(db, text) ?: break
                if (measurement.first !in -1.0..1.0 || !measurement.second.isFinite()) break
                valid.add(measurement)
            }
            if (valid.size != prompts.size) continue
            val similarity = valid.map { it.first }
            val fit = VoiceBrightness.match(target, VoiceBrightness.median(valid.map { it.second }))
            if (similarity.average() < original.mean - 0.005) continue
            if (fit > requireNotNull(best.brightnessMatch)) {
                best = original.copy(scores = similarity, brightnessDb = db, brightnessMatch = fit)
            }
        }
        return best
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
        val finalists = mutableListOf<Result>()
        for ((i, item) in screened.sortedByDescending { it.rank }.withIndex()) {
            val candidate = evaluate(item.option, validation, item.scores)
            if (candidate != null) finalists.add(candidate)
            progress(80 + (i + 1) * 19 / screened.size)
        }
        if (!active()) throw InterruptedException()
        return finalists.sortedWith(compareByDescending<Result> { it.mean }.thenByDescending { it.rank })
            .take(4)
            .map { it.copy(attempts = initial.size + extra.size) }
    }
}
