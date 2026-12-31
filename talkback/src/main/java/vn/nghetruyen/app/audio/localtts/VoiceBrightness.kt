package vn.nghetruyen.app.audio.localtts

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.log10

internal object VoiceBrightness {
    private const val WINDOW = 640
    private val hann = DoubleArray(WINDOW) { 0.5 - 0.5 * cos(2 * Math.PI * it / (WINDOW - 1)) }

    fun measure16k(pcm: FloatArray): Double? {
        if (pcm.size < WINDOW) return null
        val fft = VoiceCloneDsp.Fourier(WINDOW)
        val re = DoubleArray(WINDOW)
        val im = DoubleArray(WINDOW)
        val power = DoubleArray(1 + (pcm.size - WINDOW) / (WINDOW / 2)) { frame ->
            val start = frame * (WINDOW / 2)
            var sum = 0.0
            for (i in 0 until WINDOW) {
                val value = pcm[start + i].toDouble()
                sum += value * value
            }
            sum / WINDOW
        }
        val gate = maxOf(1e-9, power.sorted()[(power.lastIndex * 9) / 10] * 0.016)
        val low = mutableListOf<Double>()
        val high = mutableListOf<Double>()
        fun energy(range: IntRange) = range.sumOf { re[it] * re[it] + im[it] * im[it] }
        for (frame in power.indices) {
            if (power[frame] <= gate) continue
            val start = frame * (WINDOW / 2)
            for (i in re.indices) re[i] = pcm[start + i] * hann[i]
            im.fill(0.0)
            fft.transform(re, im)
            low.add(energy(12 until 96))
            high.add(energy(104 until 300))
        }
        if (low.size < 3) return null
        fun total(band: List<Double>): Double {
            val cap = band.sorted()[band.lastIndex * 95 / 100]
            return band.sumOf { minOf(it, cap) }
        }
        val body = total(low)
        val air = total(high)
        if (body <= 1e-10 || air <= 1e-10) return null
        return (10.0 * log10(air / body)).takeIf { it.isFinite() }
    }

    fun median(values: List<Double>): Double {
        require(values.isNotEmpty())
        val ordered = values.sorted()
        return (ordered[ordered.size / 2] + ordered[ordered.lastIndex / 2]) / 2.0
    }

    fun match(target: Double, observed: Double) =
        (1.0 - abs(target - observed) / 12.0).coerceIn(0.0, 1.0)

    fun gains(target: Double, observed: Double): List<Double> {
        if (target - observed < 0.2) return emptyList()
        return (1..8).map { it / 5.0 }
            .filter { match(target, observed + it * 0.85) > match(target, observed) }
            .sortedByDescending { match(target, observed + it * 0.85) }
    }
}
