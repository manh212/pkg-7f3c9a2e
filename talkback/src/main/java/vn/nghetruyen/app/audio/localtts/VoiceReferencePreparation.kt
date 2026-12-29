package vn.nghetruyen.app.audio.localtts

import kotlin.math.abs

internal object VoiceReferencePreparation {
    const val MAX_SELECTION_SECONDS = 30
    private const val MAX_PCM_BYTES = 64L * 1024 * 1024
    data class Prepared(val reference: VoiceReference, val offsetSamples: Int, val notes: String)

    fun requireCapacity(samples: Long, channels: Int) {
        require(samples in 0..Int.MAX_VALUE.toLong() && samples <= MAX_PCM_BYTES / (4L * (channels + 1))) {
            "Đoạn mẫu cần quá nhiều bộ nhớ. Hãy chọn đoạn ngắn hơn hoặc tệp mono/stereo."
        }
    }

    fun prepare(input: VoiceReference, check: () -> Unit): Prepared {
        require(input.sampleRate in 8000..384000 && input.samples.size >= input.sampleRate * 3) { "Đoạn mẫu cần ít nhất 3 giây âm thanh." }
        require(input.channels.isNotEmpty() && input.channels.all { it.size == input.samples.size }) { "Các kênh âm thanh mẫu không khớp." }
        var peak = 0.0
        for (i in input.samples.indices) {
            if (i % 4096 == 0) check()
            require(input.samples[i].isFinite()) { "Mẫu chứa giá trị âm thanh không hợp lệ." }
            peak = maxOf(peak, abs(input.samples[i].toDouble()))
        }
        require(peak >= 1e-9) { "Mẫu không có âm thanh đủ rõ. Hãy chọn đoạn có tiếng nói." }
        return Prepared(input, 0, "")
    }
}
