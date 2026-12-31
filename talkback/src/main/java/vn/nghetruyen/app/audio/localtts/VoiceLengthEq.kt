package vn.nghetruyen.app.audio.localtts

import kotlin.math.abs
import kotlin.math.round
import kotlin.math.sqrt
import org.json.JSONArray

internal data class VoiceLengthEq(val single: Double, val pair: Double, val sentence: Double) {
    init {
        require(listOf(single, pair, sentence).all { it in 0.0..3.6 })
    }

    fun offset(words: Int) = when (words) {
        0 -> 0.0
        1 -> single
        2 -> pair
        else -> sentence
    }

    fun json(): JSONArray = JSONArray().put(single).put(pair).put(sentence)

    companion object {
        val NONE = VoiceLengthEq(0.0, 0.0, 0.0)
        private val probes = listOf("Hôm qua tôi về", "Buổi sáng trời xanh",
            "Cảm ơn rất nhiều", "Chúng ta về thôi", "Xin chào các bạn", "Đọc tin nhắn mới")

        fun read(values: JSONArray): VoiceLengthEq {
            require(values.length() == 3)
            fun db(i: Int) = (values.get(i) as Number).toDouble()
            return VoiceLengthEq(db(0), db(1), db(2))
        }

        fun fromGaps(one: Double?, two: Double?): VoiceLengthEq {
            if (one == null && two == null) return NONE
            val top = maxOf(0.0, one ?: 0.0, two ?: 0.0)
            fun adjustment(gap: Double?): Double {
                if (gap == null || top - gap < 0.45) return 0.0
                return (round((top - gap) * 10.0 / 0.85) / 10.0).coerceIn(0.0, 3.6)
            }
            return VoiceLengthEq(adjustment(one), adjustment(two), adjustment(0.0))
        }

        private fun join(parts: List<FloatArray>): FloatArray? {
            val result = FloatArray(parts.sumOf { it.size })
            var cursor = 0
            for (part in parts) {
                val power = DoubleArray(part.size / 320) { frame ->
                    var sum = 0.0
                    for (i in frame * 320 until (frame + 1) * 320) sum += part[i] * part[i]
                    sum / 320
                }
                val gate = (power.maxOrNull() ?: return null) * 0.005
                val active = power.filter { it > gate }
                if (active.isEmpty()) return null
                val scale = 0.1 / sqrt(active.average())
                val start = power.indexOfFirst { it > gate } * 320
                val end = (power.indexOfLast { it > gate } + 1) * 320
                for (i in start until end) result[cursor++] = (part[i] * scale).toFloat()
            }
            return result.copyOf(cursor)
        }

        private data class Gaps(val one: Double?, val two: Double?, val meanAbs: Double) {
            val error get() = abs(one ?: 0.0) + abs(two ?: 0.0)
        }

        fun calibrate(render: (String, VoiceLengthEq) -> FloatArray?): VoiceLengthEq {
            val usable = mutableMapOf<String, Set<Int>>()
            fun compare(eq: VoiceLengthEq): Gaps? {
                val diff = listOf(mutableListOf<Double>(), mutableListOf<Double>())
                for (line in probes) {
                    if (eq != NONE && line !in usable) continue
                    val sentence = render("$line.", eq)?.let(VoiceBrightness::measure16k)
                    if (sentence == null) {
                        if (eq != NONE) return null
                        continue
                    }
                    val included = mutableSetOf<Int>()
                    for (size in 1..2) {
                        if (eq != NONE && size !in usable.getValue(line)) continue
                        val phrases = line.split(' ').chunked(size)
                        val pieces = phrases.mapNotNull { render(it.joinToString(" ") + ".", eq) }
                        val level = if (pieces.size == phrases.size) join(pieces)?.let(VoiceBrightness::measure16k) else null
                        if (level == null) {
                            if (eq != NONE) return null
                            continue
                        }
                        included.add(size)
                        diff[size - 1].add(level - sentence)
                    }
                    if (eq == NONE && included.isNotEmpty()) usable[line] = included
                }
                fun median(values: List<Double>) = if (values.size >= 2) VoiceBrightness.median(values) else null
                val samples = diff.flatten()
                if (samples.isEmpty()) return null
                return Gaps(median(diff[0]), median(diff[1]), samples.map { abs(it) }.average())
            }
            val before = compare(NONE) ?: return NONE
            val gain = fromGaps(before.one, before.two)
            if (gain == NONE) return NONE
            val after = compare(gain) ?: return NONE
            fun safe(a: Double?, b: Double?) = a == null || (b != null && abs(b) <= abs(a) + 0.2)
            return if (after.error < before.error && after.meanAbs < before.meanAbs &&
                safe(before.one, after.one) && safe(before.two, after.two))
                gain else NONE
        }
    }
}
