package vn.nghetruyen.app.audio.localtts

import kotlin.math.*

internal object VoiceReferencePreparation {
    const val MAX_SELECTION_SECONDS = 30
    private const val MAX_PCM_BYTES = 64L * 1024 * 1024
    data class Prepared(val reference: VoiceReference, val offsetSamples: Int, val notes: String)

    fun requireCapacity(samples: Long, channels: Int) {
        require(samples in 0..Int.MAX_VALUE.toLong() && samples <= MAX_PCM_BYTES / (4L * (channels + 1))) {
            "Đoạn mẫu cần quá nhiều bộ nhớ. Hãy chọn đoạn ngắn hơn hoặc tệp mono/stereo."
        }
    }

    private fun channelScore(wave: FloatArray, rate: Int, check: () -> Unit): Double {
        val fft = VoiceCloneDsp.Fourier(512)
        val real = DoubleArray(512); val imaginary = DoubleArray(512); val spectrum = DoubleArray(257)
        val window = DoubleArray(512) { .5 - .5 * cos(2 * Math.PI * it / 511) }
        val hop = maxOf(1, rate / 50)
        var frames = 0; var clipped = 0
        for (value in wave) if (abs(value) >= .999f) clipped++
        for (start in 0..(wave.size - 512) step hop) {
            check(); imaginary.fill(0.0)
            for (i in real.indices) real[i] = wave[start + i] * window[i]
            fft.transform(real, imaginary)
            for (i in spectrum.indices) spectrum[i] += real[i] * real[i] + imaginary[i] * imaginary[i]
            frames++
        }
        if (frames == 0) return 0.0
        var total = 0.0; var band = 0.0; var logBand = 0.0; var bins = 0
        for (i in spectrum.indices) {
            val power = spectrum[i] / frames; total += power
            val frequency = i * rate / 512.0
            if (frequency in 200.0..4500.0) { band += power; logBand += ln(power + 1e-16); bins++ }
        }
        total /= spectrum.size
        if (total <= 1e-14 || bins == 0) return 0.0
        band /= bins
        val flatness = exp(logBand / bins) / (band + 1e-16)
        return band / (total + 1e-16) * (1 - minOf(flatness, 1.0)) / (1 + 16.0 * clipped / wave.size)
    }

    fun prepare(input: VoiceReference, check: () -> Unit): Prepared {
        require(input.sampleRate in 8000..384000 && input.samples.size >= input.sampleRate * 3) { "Đoạn mẫu cần ít nhất 3 giây âm thanh." }
        require(input.channels.isNotEmpty() && input.channels.all { it.size == input.samples.size }) { "Các kênh âm thanh mẫu không khớp." }
        var wave = input; val notes = mutableListOf<String>()
        if (input.channels.size > 1) {
            val powers = DoubleArray(input.channels.size)
            var monoPower = 0.0
            for (i in input.samples.indices) {
                if (i % 4096 == 0) check()
                monoPower += input.samples[i].toDouble() * input.samples[i]
                for (c in powers.indices) powers[c] += input.channels[c][i].toDouble() * input.channels[c][i]
            }
            val scores = input.channels.map { channelScore(it, input.sampleRate, check) }
            val best = scores.indices.maxBy { scores[it] }
            val cancellation = monoPower < .05 * (powers.maxOrNull() ?: 0.0)
            val dominance = scores[best] > 2.5 * maxOf(scores.minOrNull() ?: 0.0, 1e-10)
            if (cancellation || dominance) {
                val channel = input.channels[best]
                wave = VoiceReference(channel, input.sampleRate)
                notes += "Đã chọn kênh thu rõ hơn"
            }
        }
        var peak = 0.0; var channelPeak = 0.0
        for (i in wave.samples.indices) {
            if (i % 4096 == 0) check()
            require(wave.samples[i].isFinite()) { "Mẫu chứa giá trị âm thanh không hợp lệ." }
            peak = maxOf(peak, abs(wave.samples[i].toDouble()))
        }
        require(peak >= 1e-9) { "Mẫu không có âm thanh đủ rõ. Hãy chọn đoạn có tiếng nói." }
        if (peak < .05) {
            for (channel in wave.channels) for (value in channel) channelPeak = maxOf(channelPeak, abs(value.toDouble()))
            val gain = minOf(.2 / peak, 10000.0, .95 / maxOf(channelPeak, 1e-12))
            if (gain > 1.0) {
                val mono = FloatArray(wave.samples.size) { (wave.samples[it] * gain).toFloat() }
                val planes = if (wave.channels.size == 1) listOf(mono) else wave.channels.map { channel -> FloatArray(channel.size) { (channel[it] * gain).toFloat() } }
                wave = VoiceReference(mono, wave.sampleRate, planes)
                notes += "Đã nâng mức mẫu thu quá nhỏ"
            }
        }
        return Prepared(wave, 0, notes.joinToString(" · "))
    }

}
