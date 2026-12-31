package vn.nghetruyen.app.audio.localtts

import kotlin.math.abs
import kotlin.math.sqrt

internal object CleanSpeech {
    const val RATE = 44100
    private const val TICK = 100
    private const val HOP = RATE / 10
    private const val CAPACITY = 72 * RATE
    internal const val SPLICE_GAP = RATE * 45 / 1000
    data class Part(
        val at: Long,
        val raw: FloatArray,
        val clean: FloatArray,
        val confidence: Double,
        val filteredOnly: Boolean,
    )
    data class Sample(
        val pieces: List<Part>,
        val offset: Int,
        val length: Int,
        val mix: Float,
    ) {
        val seconds get() = length.toDouble() / RATE
        fun audio(): FloatArray {
            val result = FloatArray(length)
            var skip = offset
            var written = 0
            var previousEndMs: Long? = null
            for (piece in pieces) {
                if (skip >= piece.raw.size) {
                    skip -= piece.raw.size
                    continue
                }
                val pieceStartMs = piece.at + skip * 1000L / RATE
                if (written > 0 && previousEndMs != null &&
                    abs(pieceStartMs - previousEndMs) > TICK &&
                    length - written > SPLICE_GAP + 440
                ) {
                    written += SPLICE_GAP
                }
                val count = minOf(piece.raw.size - skip, length - written)
                val fade = minOf(220, count / 2)
                var sumSq = 0.0
                var piecePeak = 0f
                for (j in 0 until count) {
                    val i = j + skip
                    val value = piece.raw[i] * (1f - mix) + piece.clean[i] * mix
                    sumSq += value.toDouble() * value.toDouble()
                    val mag = abs(value)
                    if (mag > piecePeak) piecePeak = mag
                }
                val pieceRms = if (count > 0) sqrt(sumSq / count).toFloat() else 0f
                val pieceGain = if (pieceRms > 1e-4f && piecePeak > 1e-4f) {
                    minOf((0.141f / pieceRms).coerceIn(0.25f, 12f), 0.85f / piecePeak)
                } else {
                    1f
                }
                for (j in 0 until count) {
                    val i = j + skip
                    val value = (piece.raw[i] * (1f - mix) + piece.clean[i] * mix) * pieceGain
                    val edge = minOf(j, count - j - 1)
                    result[written + j] = if (edge < fade) value * edge / fade else value
                }
                written += count
                previousEndMs = piece.at + (skip + count) * 1000L / RATE
                if (written == length) break
                skip = 0
            }
            require(written == length)
            val peak = result.maxOf { abs(it) }
            require(peak.isFinite() && peak > 1e-4f)
            if (peak > 0.85f) {
                val gain = 0.85f / peak
                for (i in result.indices) result[i] *= gain
            }
            return result
        }

        fun intervals(): List<Pair<Long, Long>> {
            val result = mutableListOf<Pair<Long, Long>>()
            var skip = offset
            var left = length
            for (p in pieces) {
                if (skip >= p.raw.size) {
                    skip -= p.raw.size
                    continue
                }
                val take = minOf(left, p.raw.size - skip)
                result.add((p.at + skip * 1000L / RATE) to (p.at + (skip + take) * 1000L / RATE))
                left -= take
                if (left == 0) break
                skip = 0
            }
            return result
        }
    }

    private data class Frame(val speech: Boolean, val restored: Boolean, val quiet: Boolean, val confidence: Double)

    fun find(
        startMs: Long,
        raw: FloatArray,
        clean: FloatArray,
        activity: FloatArray?,
        poll: () -> Unit,
    ): List<Part> {
        require(raw.size == clean.size)
        val frames = ArrayList<Frame>()
        for (start in raw.indices step HOP) {
            poll()
            val end = minOf(start + HOP, raw.size)
            val n = end - start
            var xx = 0.0
            var yy = 0.0
            var xy = 0.0
            var clipped = 0
            var crossings = 0
            var diff = 0.0
            for (i in start until end) {
                val a = raw[i].toDouble()
                val b = clean[i].toDouble()
                xx += a * a
                yy += b * b
                xy += a * b
                if (abs(a) >= 0.998) clipped++
                if (i > start) {
                    if (b * clean[i - 1] < 0.0) crossings++
                    val delta = b - clean[i - 1]
                    diff += delta * delta
                }
            }
            val volume = sqrt(yy / n)
            val similarity = (xy / sqrt(xx * yy + 1e-18)).coerceIn(0.0, 1.0)
            val retained = sqrt(yy / (xx + 1e-12)).coerceAtMost(1.0)
            val rough = diff / (yy + 1e-12)
            val damaged = clipped > n / 100 || crossings > n * 0.33 || rough > 1.15
            val voice = if (activity == null) {
                if (rough in 0.0007..0.55 && crossings in 2..(n / 5)) 0.72 else 0.0
            } else {
                val first = (start * 1000L / RATE / 32).toInt()
                val last = ((end - 1) * 1000L / RATE / 32).toInt()
                (first..last).map { activity.getOrNull(it)?.toDouble() ?: 0.0 }.average()
            }
            val plausible = !damaged && volume >= 0.00065 && voice >= 0.38
            val good = plausible && similarity >= 0.85 && retained >= 0.42
            val recovered = plausible && similarity >= 0.36 && retained >= 0.09 && voice >= 0.57
            val quiet = !damaged && xx / n < 0.000004 && volume < 0.0015
            val score = 0.48 * voice + 0.34 * similarity + 0.18 * retained
            frames.add(Frame(good, recovered, quiet, score))
        }
        val result = mutableListOf<Part>()
        fun collect(recovery: Boolean) {
            fun valid(i: Int) = frames[i].speech || (recovery && frames[i].restored)
            var first = 0
            while (first < frames.size) {
                if (!valid(first)) {
                    first++
                    continue
                }
                var end = first
                var last = first
                var count = 0
                var sum = 0.0
                var restored = false
                while (end < frames.size) {
                    if (valid(end)) {
                        last = end
                        sum += frames[end].confidence
                        count++
                        if (!frames[end].speech) restored = true
                    } else if (!frames[end].quiet || end - last > 1) break
                    end++
                }
                if (count >= 4 && (!recovery || restored)) {
                    val a = first * HOP
                    val b = minOf(raw.size, (last + 1) * HOP)
                    if (b - a >= 4 * HOP) {
                        result += Part(startMs + first * TICK, raw.copyOfRange(a,b), clean.copyOfRange(a,b),
                            sum / count, recovery)
                    }
                }
                first = end.coerceAtLeast(first + 1)
            }
        }
        collect(false)
        collect(true)
        return result
    }

    class Bank {
        private val clear = mutableListOf<Part>()
        private val recovered = mutableListOf<Part>()

        fun add(parts: List<Part>) {
            for (part in parts) {
                val bucket = if (part.filteredOnly) recovered else clear
                bucket.add(part)
                bucket.sortByDescending { it.confidence + 0.025 * minOf(it.raw.size.toDouble() / RATE, 4.0) }
                var size = bucket.sumOf { it.raw.size }
                while (size > CAPACITY) size -= bucket.removeAt(bucket.lastIndex).raw.size
            }
        }

        fun best(): List<Part> {
            if (clear.sumOf { it.raw.size } >= 3 * RATE) return clear.toList()
            val parts = (clear + recovered).sortedWith(compareBy<Part> { it.at }.thenByDescending { it.raw.size })
            val retained = mutableListOf<Part>()
            for (p in parts) {
                val previous = retained.lastOrNull()
                if (previous != null && p.at < previous.at + previous.raw.size * 1000L / RATE) {
                    if (p.raw.size > previous.raw.size) retained[retained.lastIndex] = p
                } else retained.add(p)
            }
            return retained.sortedByDescending { it.confidence }
        }
    }

    fun candidates(parts: List<Part>, maxSeconds: Int): List<Sample> {
        val total = parts.sumOf { it.raw.size }
        if (total < 3 * RATE) return emptyList()
        val filtered = parts.any { it.filteredOnly }
        val selected = linkedMapOf<List<Pair<Long, Long>>, Sample>()
        fun add(pieces: List<Part>, offset: Int, size: Int) {
            if (size < 3 * RATE || size > maxSeconds * RATE && !(size == 32 * RATE && maxSeconds >= 16)) return
            val sample = Sample(pieces, offset, size, 1f)
            selected.putIfAbsent(sample.intervals(), sample)
        }
        for (seconds in listOf(8, 10, 32, 5, 16, 24, 6, 12, 4, 20, 30)) {
            if (seconds * RATE <= total) add(parts, 0, seconds * RATE)
        }
        add(parts, 0, minOf(total, maxSeconds * RATE))
        for (piece in parts.filter { it.raw.size >= 3 * RATE }.take(5)) {
            add(listOf(piece), 0, minOf(piece.raw.size, maxSeconds * RATE))
        }
        val ordered = parts.sortedBy { it.at }
        for (seconds in listOf(8, 10, 5)) {
            val length = seconds * RATE
            if (total > length) {
                add(ordered, (total - length) / 2, length)
                add(ordered, total - length, length)
            }
        }
        val mixes = if (filtered) listOf(1f) else listOf(1f, 0f, 0.65f)
        val samples = selected.values.take(8)
        return mixes.flatMap { mix -> samples.map { it.copy(mix = mix) } }
    }
}
