package vn.nghetruyen.app.audio.localtts

internal object VoiceReferenceSelection {
    data class Bounds(val start: Double, val end: Double)
    fun initial(duration: Double, maximum: Int = 30): Bounds {
        require(duration.isFinite() && duration > 0 && maximum in 3..30)
        return Bounds(0.0, minOf(duration, maximum.toDouble()))
    }
    fun move(start: Float, end: Float, duration: Double): Bounds {
        require(start.isFinite() && end.isFinite() && duration.isFinite() && duration > 0)
        fun seconds(value: Float) = (kotlin.math.round(value.toDouble() * 10) / 10).coerceIn(0.0, duration)
        val first = seconds(start)
        return Bounds(first, seconds(end).coerceAtLeast(first))
    }
}
