package vn.nghetruyen.app.audio.localtts

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.log10
import org.json.JSONObject

internal data class VoiceTone(
    val warmthHz: Double = 200.0,
    val warmthDb: Double = 0.85,
    val presenceHz: Double = 3300.0,
    val presenceDb: Double = 0.70,
    val sibilanceHz: Double = 6700.0,
    val reductionDb: Double = 0.45,
    val thresholdDb: Double = -16.0,
    val ratio: Double = 2.2,
    val makeupDb: Double = 1.8,
) {
    init {
        require(warmthHz in 120.0..275.0 && warmthDb in 0.0..2.8)
        require(presenceHz in 2600.0..4100.0 && presenceDb in 0.0..3.2)
        require(sibilanceHz in 5200.0..8500.0 && reductionDb in 0.0..3.0)
        require(thresholdDb in -26.0..-10.0 && ratio in 1.0..4.5 && makeupDb in 0.0..6.0)
    }

    val isTransparent: Boolean
        get() = warmthDb == 0.0 && presenceDb == 0.0 && reductionDb == 0.0 && ratio == 1.0 && makeupDb == 0.0

    fun json(): JSONObject = JSONObject().put("version", 1)
        .put("warm_hz", warmthHz).put("warm_db", warmthDb)
        .put("presence_hz", presenceHz).put("presence_db", presenceDb)
        .put("s_hz", sibilanceHz).put("s_max_db", reductionDb)
        .put("threshold_db", thresholdDb).put("ratio", ratio).put("makeup_db", makeupDb)

    companion object {
        fun read(obj: JSONObject): VoiceTone {
            require(obj.get("version") == 1)
            fun n(key: String) = (obj.get(key) as Number).toDouble()
            return VoiceTone(n("warm_hz"), n("warm_db"), n("presence_hz"), n("presence_db"),
                n("s_hz"), n("s_max_db"), n("threshold_db"), n("ratio"), n("makeup_db"))
        }
    }
}

internal data class VoiceBalance(val tone: VoiceTone, val brightness: Double) {
    init { require(brightness in 0.0..1.6) }

    companion object {
        private const val size = 2048
        private val window = DoubleArray(size) { 0.5 - 0.5 * cos(2 * PI * it / (size - 1)) }

        fun measure(clips: List<FloatArray>, poll: () -> Unit): VoiceBalance? {
            val fft = VoiceCloneDsp.Fourier(size)
            val real = DoubleArray(size)
            val imag = DoubleArray(size)
            val frames = mutableListOf<Pair<Double, DoubleArray>>()
            for (audio in clips) {
                for (start in 0..(audio.size - size) step (size / 2)) {
                    poll()
                    var power = 0.0
                    for (i in real.indices) {
                        val value = audio[start + i].toDouble()
                        if (!value.isFinite()) return null
                        real[i] = value * window[i]
                        power += value * value
                    }
                    if (power / size <= 1e-7) continue
                    imag.fill(0.0)
                    fft.transform(real, imag)
                    frames.add(power / size to DoubleArray(390) { real[it] * real[it] + imag[it] * imag[it] })
                }
            }
            if (frames.size < 32) return null
            frames.sortBy { it.first }
            val gate = frames[frames.lastIndex * 9 / 10].first * 0.008
            val voiced = frames.filter { it.first > gate }
            if (voiced.size < 32) return null
            val total = DoubleArray(390)
            for ((_, spectrum) in voiced) for (i in total.indices) total[i] += spectrum[i]
            fun energy(band: IntRange) = band.sumOf { total[it] }
            val mid = energy(14..101)
            val body = energy(4..13)
            val presence = energy(102..204)
            if (minOf(body, mid, presence) < 1e-8) return null
            val top = voiced.map { (_, s) -> (210..389).sumOf { s[it] } to (210..389).sumOf { it * s[it] } }
                .sortedByDescending { it.first }.take(maxOf(1, voiced.size / 12))
            val band = top.sumOf { it.first }
            if (band < 1e-8) return null
            fun db(x: Double) = 10.0 * log10(x + 1e-12)
            val warm = db(body / mid)
            val high = db(presence / mid)
            val hiss = db(band / top.size * voiced.size / (body + mid))
            val loud = db(voiced[voiced.lastIndex * 9 / 10].first)
            val range = loud - db(voiced[voiced.lastIndex / 4].first)
            val tone = VoiceTone(
                ((4..13).sumOf { it * total[it] } * 48000 / size / body).coerceIn(135.0, 250.0),
                (1.25 - 0.08 * warm).coerceIn(0.45, 1.4),
                (3250 + 50 * (high + 18)).coerceIn(2900.0, 3650.0),
                (1.10 - 0.06 * (high + 18)).coerceIn(0.3, 1.5),
                (top.sumOf { it.second } * 48000 / size / band).coerceIn(5500.0, 8200.0),
                (0.48 + 0.024 * (hiss + 10)).coerceIn(0.24, 0.72),
                (loud - 2.0).coerceIn(-21.0, -14.0),
                (2.1 + 0.06 * (range - 8)).coerceIn(1.9, 2.6),
                (2.1 - 0.14 * (loud + 15)).coerceIn(1.2, 2.8),
            )
            return VoiceBalance(tone, (0.55 - 0.04 * (high + 18)).coerceIn(0.15, 0.9))
        }
    }
}
