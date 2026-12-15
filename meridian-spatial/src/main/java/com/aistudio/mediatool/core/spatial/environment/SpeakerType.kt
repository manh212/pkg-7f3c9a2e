package com.aistudio.mediatool.core.spatial.environment

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 13 physically distinct speaker archetypes combining Steam Audio spatial radiation
 * (radius, directivity weight/power, default tilt) with per-slot real-time biquad
 * frequency shaping. Never forces or restricts speaker X/Y/Z placement.
 */
enum class SpeakerType(
    val displayNameVi: String,
    val defaultRadiusM: Float?,
    val defaultDirectivityWeight: Float?,
    val defaultDirectivityPower: Float?,
    val defaultPitchDeg: Float?,
    val makeupGain: Float = 1.0f,
) {
    FULL_RANGE(
        displayNameVi = "Loa toàn dải (Mặc định)",
        defaultRadiusM = null, // Uses room-optimal profile
        defaultDirectivityWeight = null,
        defaultDirectivityPower = 1.5f,
        defaultPitchDeg = 0f,
    ),
    STUDIO_MONITOR(
        displayNameVi = "Loa kiểm âm (Studio Monitor)",
        defaultRadiusM = 0.15f,
        defaultDirectivityWeight = 0.60f,
        defaultDirectivityPower = 2.0f,
        defaultPitchDeg = 0f,
    ),
    BOOKSHELF(
        displayNameVi = "Loa Bookshelf (Kệ sách)",
        defaultRadiusM = 0.20f,
        defaultDirectivityWeight = 0.55f,
        defaultDirectivityPower = 1.6f,
        defaultPitchDeg = 0f,
    ),
    FLOORSTANDING(
        displayNameVi = "Loa cột Hi-Fi (Floorstanding)",
        defaultRadiusM = 0.38f,
        defaultDirectivityWeight = 0.50f,
        defaultDirectivityPower = 1.4f,
        defaultPitchDeg = 0f,
    ),
    DIPOLE_ELECTROSTATIC(
        displayNameVi = "Loa mành tĩnh điện (Dipole)",
        defaultRadiusM = 0.32f,
        defaultDirectivityWeight = 1.00f,
        defaultDirectivityPower = 1.5f,
        defaultPitchDeg = 0f,
    ),
    OMNIDIRECTIONAL_360(
        displayNameVi = "Loa đa hướng 360 độ (Omni)",
        defaultRadiusM = 0.25f,
        defaultDirectivityWeight = 0.00f,
        defaultDirectivityPower = 1.0f,
        defaultPitchDeg = 0f,
    ),
    HORN(
        displayNameVi = "Loa kèn (Horn)",
        defaultRadiusM = 0.20f,
        defaultDirectivityWeight = 0.65f,
        defaultDirectivityPower = 3.5f,
        defaultPitchDeg = 0f,
    ),
    LINE_ARRAY(
        displayNameVi = "Loa mảng sân khấu (Line Array)",
        defaultRadiusM = 0.55f,
        defaultDirectivityWeight = 0.65f,
        defaultDirectivityPower = 2.8f,
        defaultPitchDeg = 0f,
    ),
    CENTER_VOCAL(
        displayNameVi = "Loa trung tâm (Center / Vocal)",
        defaultRadiusM = 0.16f,
        defaultDirectivityWeight = 0.60f,
        defaultDirectivityPower = 2.2f,
        defaultPitchDeg = 0f,
    ),
    CEILING_ATMOS(
        displayNameVi = "Loa treo trần (Atmos / Height)",
        defaultRadiusM = 0.18f,
        defaultDirectivityWeight = 0.55f,
        defaultDirectivityPower = 2.0f,
        defaultPitchDeg = -35f,
    ),
    SUBWOOFER(
        displayNameVi = "Loa siêu trầm (Subwoofer)",
        defaultRadiusM = 0.45f,
        defaultDirectivityWeight = 0.00f,
        defaultDirectivityPower = 1.0f,
        defaultPitchDeg = 0f,
        makeupGain = 1.45f,
    ),
    SUPER_TWEETER(
        displayNameVi = "Loa siêu Treble (Super-Tweeter)",
        defaultRadiusM = 0.08f,
        defaultDirectivityWeight = 0.60f,
        defaultDirectivityPower = 3.0f,
        defaultPitchDeg = 0f,
        makeupGain = 1.30f,
    ),
    VINTAGE_RADIO(
        displayNameVi = "Loa cổ / Radio (Vintage)",
        defaultRadiusM = 0.12f,
        defaultDirectivityWeight = 0.45f,
        defaultDirectivityPower = 1.5f,
        defaultPitchDeg = 0f,
        makeupGain = 1.15f,
    );

    companion object {
        fun fromName(raw: String?): SpeakerType =
            if (raw.isNullOrBlank()) FULL_RANGE
            else entries.firstOrNull { it.name == raw } ?: FULL_RANGE
    }
}

/**
 * Lightweight zero-allocation biquad cascade shaping each speaker slot's mono PCM
 * according to its [SpeakerType] before Steam Audio spatialization.
 */
internal class SpeakerToneProcessor(private val sampleRate: Float = 48000f) {
    private class Biquad(
        val b0: Float, val b1: Float, val b2: Float,
        val a1: Float, val a2: Float,
    ) {
        var z1: Float = 0f
        var z2: Float = 0f

        fun reset() {
            z1 = 0f
            z2 = 0f
        }

        fun processInPlace(buf: FloatArray, offset: Int, count: Int) {
            var s1 = z1
            var s2 = z2
            val end = offset + count
            for (i in offset until end) {
                val x = buf[i]
                val y = b0 * x + s1
                s1 = b1 * x - a1 * y + s2
                s2 = b2 * x - a2 * y
                buf[i] = y
            }
            z1 = if (s1.isFinite() && kotlin.math.abs(s1) > 1e-20f) s1 else 0f
            z2 = if (s2.isFinite() && kotlin.math.abs(s2) > 1e-20f) s2 else 0f
        }
    }

    private var activeType: SpeakerType = SpeakerType.FULL_RANGE
    private var stages: Array<Biquad> = emptyArray()

    fun configure(type: SpeakerType) {
        if (type == activeType) return
        activeType = type
        stages = buildStages(type, sampleRate)
    }

    fun reset() {
        for (s in stages) s.reset()
    }

    fun process(buf: FloatArray, offset: Int, count: Int) {
        if (stages.isEmpty() && activeType.makeupGain == 1.0f) return
        for (stage in stages) {
            stage.processInPlace(buf, offset, count)
        }
        val gain = activeType.makeupGain
        if (gain != 1.0f) {
            val end = offset + count
            for (i in offset until end) {
                buf[i] = (buf[i] * gain).coerceIn(-1.5f, 1.5f)
            }
        }
    }

    companion object {
        private fun lowPass(fs: Float, freq: Float, q: Float = 0.70710678f): Biquad {
            val w0 = 2.0 * PI * freq / fs
            val cosW0 = cos(w0)
            val alpha = sin(w0) / (2.0 * q)
            val a0 = 1.0 + alpha
            return Biquad(
                b0 = ((1.0 - cosW0) * 0.5 / a0).toFloat(),
                b1 = ((1.0 - cosW0) / a0).toFloat(),
                b2 = ((1.0 - cosW0) * 0.5 / a0).toFloat(),
                a1 = (-2.0 * cosW0 / a0).toFloat(),
                a2 = ((1.0 - alpha) / a0).toFloat(),
            )
        }

        private fun highPass(fs: Float, freq: Float, q: Float = 0.70710678f): Biquad {
            val w0 = 2.0 * PI * freq / fs
            val cosW0 = cos(w0)
            val alpha = sin(w0) / (2.0 * q)
            val a0 = 1.0 + alpha
            return Biquad(
                b0 = ((1.0 + cosW0) * 0.5 / a0).toFloat(),
                b1 = (-(1.0 + cosW0) / a0).toFloat(),
                b2 = ((1.0 + cosW0) * 0.5 / a0).toFloat(),
                a1 = (-2.0 * cosW0 / a0).toFloat(),
                a2 = ((1.0 - alpha) / a0).toFloat(),
            )
        }

        private fun peaking(fs: Float, freq: Float, q: Float, gainDb: Float): Biquad {
            val a = 10.0.pow(gainDb / 40.0)
            val w0 = 2.0 * PI * freq / fs
            val cosW0 = cos(w0)
            val alpha = sin(w0) / (2.0 * q)
            val a0 = 1.0 + alpha / a
            return Biquad(
                b0 = ((1.0 + alpha * a) / a0).toFloat(),
                b1 = (-2.0 * cosW0 / a0).toFloat(),
                b2 = ((1.0 - alpha * a) / a0).toFloat(),
                a1 = (-2.0 * cosW0 / a0).toFloat(),
                a2 = ((1.0 - alpha / a) / a0).toFloat(),
            )
        }

        private fun lowShelf(fs: Float, freq: Float, gainDb: Float): Biquad {
            val a = 10.0.pow(gainDb / 40.0)
            val w0 = 2.0 * PI * freq / fs
            val cosW0 = cos(w0)
            val sinW0 = sin(w0)
            val alpha = sinW0 / 2.0 * sqrt(2.0)
            val twoSqrtAAlpha = 2.0 * sqrt(a) * alpha
            val a0 = (a + 1.0) + (a - 1.0) * cosW0 + twoSqrtAAlpha
            return Biquad(
                b0 = (a * ((a + 1.0) - (a - 1.0) * cosW0 + twoSqrtAAlpha) / a0).toFloat(),
                b1 = (2.0 * a * ((a - 1.0) - (a + 1.0) * cosW0) / a0).toFloat(),
                b2 = (a * ((a + 1.0) - (a - 1.0) * cosW0 - twoSqrtAAlpha) / a0).toFloat(),
                a1 = (-2.0 * ((a - 1.0) + (a + 1.0) * cosW0) / a0).toFloat(),
                a2 = (((a + 1.0) + (a - 1.0) * cosW0 - twoSqrtAAlpha) / a0).toFloat(),
            )
        }

        private fun highShelf(fs: Float, freq: Float, gainDb: Float): Biquad {
            val a = 10.0.pow(gainDb / 40.0)
            val w0 = 2.0 * PI * freq / fs
            val cosW0 = cos(w0)
            val sinW0 = sin(w0)
            val alpha = sinW0 / 2.0 * sqrt(2.0)
            val twoSqrtAAlpha = 2.0 * sqrt(a) * alpha
            val a0 = (a + 1.0) - (a - 1.0) * cosW0 + twoSqrtAAlpha
            return Biquad(
                b0 = (a * ((a + 1.0) + (a - 1.0) * cosW0 + twoSqrtAAlpha) / a0).toFloat(),
                b1 = (-2.0 * a * ((a - 1.0) + (a + 1.0) * cosW0) / a0).toFloat(),
                b2 = (a * ((a + 1.0) + (a - 1.0) * cosW0 - twoSqrtAAlpha) / a0).toFloat(),
                a1 = (2.0 * ((a - 1.0) - (a + 1.0) * cosW0) / a0).toFloat(),
                a2 = (((a + 1.0) - (a - 1.0) * cosW0 - twoSqrtAAlpha) / a0).toFloat(),
            )
        }

        private fun buildStages(type: SpeakerType, fs: Float): Array<Biquad> = when (type) {
            SpeakerType.FULL_RANGE -> emptyArray()
            SpeakerType.STUDIO_MONITOR -> arrayOf(
                highPass(fs, 45f),
            )
            SpeakerType.BOOKSHELF -> arrayOf(
                highPass(fs, 55f),
                peaking(fs, 180f, 0.9f, 2.0f),
                highShelf(fs, 9000f, -1.0f),
            )
            SpeakerType.FLOORSTANDING -> arrayOf(
                lowShelf(fs, 110f, 3.2f),
                peaking(fs, 70f, 1.0f, 1.0f),
                highShelf(fs, 8000f, 1.0f),
            )
            SpeakerType.DIPOLE_ELECTROSTATIC -> arrayOf(
                highPass(fs, 70f),
                highShelf(fs, 5000f, 2.8f),
            )
            SpeakerType.OMNIDIRECTIONAL_360 -> arrayOf(
                peaking(fs, 250f, 0.8f, 1.5f),
                highShelf(fs, 6000f, 1.2f),
            )
            SpeakerType.HORN -> arrayOf(
                highPass(fs, 85f),
                peaking(fs, 2200f, 1.1f, 3.5f),
                peaking(fs, 4800f, 1.4f, 2.0f),
            )
            SpeakerType.LINE_ARRAY -> arrayOf(
                lowShelf(fs, 100f, 2.0f),
                peaking(fs, 3000f, 1.0f, 2.2f),
                highShelf(fs, 8000f, 1.5f),
            )
            SpeakerType.CENTER_VOCAL -> arrayOf(
                highPass(fs, 110f),
                peaking(fs, 1800f, 0.9f, 3.2f),
                highShelf(fs, 8000f, -1.5f),
            )
            SpeakerType.CEILING_ATMOS -> arrayOf(
                highPass(fs, 100f),
                highShelf(fs, 4500f, 2.0f),
            )
            // True 4th-order (24 dB/oct) Linkwitz-Riley low-pass at 125 Hz for dedicated Subwoofer
            SpeakerType.SUBWOOFER -> arrayOf(
                lowPass(fs, 125f, 0.70710678f),
                lowPass(fs, 125f, 0.70710678f),
            )
            // True 4th-order (24 dB/oct) Linkwitz-Riley high-pass at 3400 Hz for dedicated Super-Tweeter
            SpeakerType.SUPER_TWEETER -> arrayOf(
                highPass(fs, 3400f, 0.70710678f),
                highPass(fs, 3400f, 0.70710678f),
            )
            // Authentic narrow-band Vintage Radio (320 Hz - 3.8 kHz + warm mid resonance)
            SpeakerType.VINTAGE_RADIO -> arrayOf(
                highPass(fs, 320f, 0.70710678f),
                lowPass(fs, 3800f, 0.70710678f),
                peaking(fs, 1100f, 1.2f, 3.5f),
            )
        }
    }
}
