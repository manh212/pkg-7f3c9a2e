package vn.nghetruyen.app.audio.localtts

import kotlin.math.*

internal object VoiceCloneDsp {
    fun resample(input: FloatArray, source: Int, target: Int, check: () -> Unit): FloatArray {
        if (source == target) return input
        val cutoff = min(1.0, target.toDouble() / source) * 0.96
        val radius = ceil(64.0 / cutoff).toInt()
        fun gcd(a: Int, b: Int): Int = if (b == 0) a else gcd(b, a % b)
        val phases = min(2048, target / gcd(source, target))
        val denominator = bessel(12.0)
        val bank = Array(phases + 1) { phase ->
            val fraction = phase.toDouble() / phases
            val weights = DoubleArray(radius * 2 + 1) { tap ->
                val distance = tap - radius - fraction
                val ratio = distance / radius
                if (abs(ratio) >= 1.0) 0.0 else {
                    val angle = Math.PI * cutoff * distance
                    val sinc = if (abs(angle) < 1e-12) cutoff else cutoff * sin(angle) / angle
                    sinc * bessel(12.0 * sqrt(1.0 - ratio * ratio)) / denominator
                }
            }
            val sum = weights.sum()
            weights.forEachIndexed { i, value -> weights[i] = value / sum }
            weights
        }
        return FloatArray((input.size.toDouble() * target / source).roundToInt()) { index ->
            if (index % 2048 == 0) check()
            val position = index.toDouble() * source / target
            val left = floor(position).toInt()
            val phase = (position - left) * phases
            val first = floor(phase).toInt().coerceIn(0, phases - 1)
            val blend = phase - first
            var sum = 0.0
            for (tap in bank[first].indices) {
                val sample = left + tap - radius
                if (sample in input.indices) {
                    val weight = bank[first][tap] + blend * (bank[first + 1][tap] - bank[first][tap])
                    sum += input[sample] * weight
                }
            }
            sum.toFloat()
        }
    }

    private fun bessel(x: Double): Double {
        var sum = 1.0
        var term = 1.0
        for (i in 1..64) {
            term *= x * x / (4.0 * i * i)
            sum += term
            if (term < sum * 1e-15) break
        }
        return sum
    }

    fun fbank(wave: FloatArray, check: () -> Unit): FloatArray {
        val frames = 1 + (wave.size - 400) / 160
        require(wave.size >= 400) { "Đoạn mẫu quá ngắn." }
        val fft = Fourier(512)
        val real = DoubleArray(512)
        val imaginary = DoubleArray(512)
        val window = DoubleArray(400) { (0.5 - 0.5 * cos(2 * Math.PI * it / 399)).pow(0.85) }
        fun mel(hz: Double) = 1127.0 * ln(1 + hz / 700.0)
        val low = mel(20.0)
        val step = (mel(8000.0) - low) / 81
        val bank = Array(80) { bin -> DoubleArray(256) { frequency ->
            val m = mel(frequency * 16000.0 / 512)
            max(0.0, min((m - low - bin * step) / step, (low + (bin + 2) * step - m) / step))
        } }
        val features = FloatArray(frames * 80)
        for (frame in 0 until frames) {
            check()
            real.fill(0.0); imaginary.fill(0.0)
            val start = frame * 160
            var mean = 0.0
            for (i in 0 until 400) mean += wave[start + i]
            mean /= 400
            for (i in 0 until 400) {
                val current = wave[start + i] - mean
                val previous = wave[start + max(0, i - 1)] - mean
                real[i] = (current - 0.97 * previous) * window[i]
            }
            fft.transform(real, imaginary)
            for (bin in 0 until 80) {
                var power = 0.0
                for (frequency in 0 until 256) power += bank[bin][frequency] *
                    (real[frequency] * real[frequency] + imaginary[frequency] * imaginary[frequency])
                features[frame * 80 + bin] = ln(max(1.1920928955078125e-7, power)).toFloat()
            }
        }
        for (bin in 0 until 80) {
            var mean = 0.0
            for (frame in 0 until frames) mean += features[frame * 80 + bin]
            mean /= frames
            for (frame in 0 until frames) features[frame * 80 + bin] = (features[frame * 80 + bin] - mean).toFloat()
        }
        return features
    }

    class Fourier(private val size: Int) {
        private val powerOfTwo = size and (size - 1) == 0
        private val padded = if (powerOfTwo) size else Integer.highestOneBit(size * 2 - 1) shl 1
        private val cosines = DoubleArray(padded / 2) { cos(2 * Math.PI * it / padded) }
        private val sines = DoubleArray(padded / 2) { sin(2 * Math.PI * it / padded) }
        private val chirpCos = if (powerOfTwo) DoubleArray(0) else DoubleArray(size) { cos(Math.PI * it.toLong() * it / size) }
        private val chirpSin = if (powerOfTwo) DoubleArray(0) else DoubleArray(size) { sin(Math.PI * it.toLong() * it / size) }
        private val kernelReal = DoubleArray(padded)
        private val kernelImaginary = DoubleArray(padded)
        private val workReal = DoubleArray(padded)
        private val workImaginary = DoubleArray(padded)
        init {
            if (!powerOfTwo) {
                kernelReal[0] = 1.0
                for (i in 1 until size) {
                    kernelReal[i] = chirpCos[i]; kernelReal[padded - i] = chirpCos[i]
                    kernelImaginary[i] = chirpSin[i]; kernelImaginary[padded - i] = chirpSin[i]
                }
                radix(kernelReal, kernelImaginary, false)
            }
        }
        fun transform(real: DoubleArray, imaginary: DoubleArray, inverse: Boolean = false) {
            if (powerOfTwo) { radix(real, imaginary, inverse); return }
            workReal.fill(0.0); workImaginary.fill(0.0)
            for (i in 0 until size) {
                val im = if (inverse) -imaginary[i] else imaginary[i]
                workReal[i] = real[i] * chirpCos[i] + im * chirpSin[i]
                workImaginary[i] = im * chirpCos[i] - real[i] * chirpSin[i]
            }
            radix(workReal, workImaginary, false)
            for (i in 0 until padded) {
                val r = workReal[i] * kernelReal[i] - workImaginary[i] * kernelImaginary[i]
                workImaginary[i] = workReal[i] * kernelImaginary[i] + workImaginary[i] * kernelReal[i]
                workReal[i] = r
            }
            radix(workReal, workImaginary, true)
            for (i in 0 until size) {
                real[i] = workReal[i] * chirpCos[i] + workImaginary[i] * chirpSin[i]
                imaginary[i] = workImaginary[i] * chirpCos[i] - workReal[i] * chirpSin[i]
                if (inverse) { real[i] /= size; imaginary[i] /= -size }
            }
        }
        private fun radix(real: DoubleArray, imaginary: DoubleArray, inverse: Boolean) {
            var reverse = 0
            for (i in 1 until padded) {
                var bit = padded shr 1
                while (reverse and bit != 0) { reverse = reverse xor bit; bit = bit shr 1 }
                reverse = reverse xor bit
                if (i < reverse) {
                    val r = real[i]; real[i] = real[reverse]; real[reverse] = r
                    val im = imaginary[i]; imaginary[i] = imaginary[reverse]; imaginary[reverse] = im
                }
            }
            var length = 2
            while (length <= padded) {
                val half = length / 2
                val stride = padded / length
                for (start in 0 until padded step length) for (j in 0 until half) {
                    val c = cosines[j * stride]
                    val s = if (inverse) sines[j * stride] else -sines[j * stride]
                    val other = start + j + half
                    val r = real[other] * c - imaginary[other] * s
                    val im = real[other] * s + imaginary[other] * c
                    real[other] = real[start + j] - r; imaginary[other] = imaginary[start + j] - im
                    real[start + j] += r; imaginary[start + j] += im
                }
                length = length shl 1
            }
            if (inverse) for (i in 0 until padded) { real[i] /= padded; imaginary[i] /= padded }
        }
    }
}
