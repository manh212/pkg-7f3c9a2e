package vn.nghetruyen.app.audio.localtts

import java.math.BigDecimal
import java.math.RoundingMode

class VoiceReferenceRange private constructor(val startUs: Long, val endUs: Long) {
    val startSeconds: Double get() = startUs / 1_000_000.0
    val endSeconds: Double get() = endUs / 1_000_000.0
    val durationSeconds: Double get() = (endUs - startUs) / 1_000_000.0

    fun requireWithinLimit(maxSeconds: Int, modelName: String) {
        require(maxSeconds in 3..VoiceReferencePreparation.MAX_SELECTION_SECONDS)
        require(endUs - startUs <= maxSeconds * 1_000_000L) {
            "Đoạn mẫu vượt giới hạn. $modelName chỉ hỗ trợ tối đa $maxSeconds giây."
        }
    }

    companion object {
        fun fromBounds(start: String, end: String): VoiceReferenceRange {
            fun number(value: String): BigDecimal = try {
                BigDecimal(value.trim().replace(',', '.'))
            } catch (_: NumberFormatException) {
                throw IllegalArgumentException("Hãy nhập mốc thời gian hợp lệ.")
            }
            val first = number(start)
            val last = number(end)
            require(first.signum() >= 0) { "Mốc bắt đầu không được âm." }
            require(last > first) { "Mốc kết thúc phải lớn hơn mốc bắt đầu." }
            val duration = last.subtract(first)
            require(duration >= BigDecimal(3)) { "Đoạn mẫu cần ít nhất 3 giây." }
            require(duration <= BigDecimal(VoiceReferencePreparation.MAX_SELECTION_SECONDS)) { "Đoạn mẫu vượt giới hạn tối đa 30 giây." }
            fun micros(value: BigDecimal): Long = try {
                value.movePointRight(6).setScale(0, RoundingMode.HALF_UP).longValueExact()
            } catch (_: ArithmeticException) {
                throw IllegalArgumentException("Mốc thời gian quá lớn.")
            }
            val startUs = micros(first)
            val endUs = micros(last)
            require(endUs <= Long.MAX_VALUE - 500_000) { "Mốc thời gian quá lớn." }
            return VoiceReferenceRange(startUs, endUs)
        }
    }
}
