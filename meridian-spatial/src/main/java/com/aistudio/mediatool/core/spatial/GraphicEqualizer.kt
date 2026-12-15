package com.aistudio.mediatool.core.spatial

import kotlin.math.roundToInt

/**
 * A Meridian UI adapter, not a new DSP. The existing MediaTool filter bank receives a
 * ten-band parametric profile, or the unmodified factory / AutoEQ profile, never both.
 */
object GraphicEqualizer {
    val centerHz: List<Float> = java.util.Collections.unmodifiableList(
        listOf(31.5f, 63f, 125f, 250f, 500f, 1_000f, 2_000f, 4_000f, 8_000f, 16_000f),
    )
    val gainRange: ClosedFloatingPointRange<Float> = -12f..12f
    const val stepDb: Float = 1f
    val flat: List<Float> = java.util.Collections.nCopies(centerHz.size, 0f)

    fun sanitize(gains: List<Float>): List<Float> = java.util.Collections.unmodifiableList(centerHz.indices.map { index ->
        val gain = gains.getOrNull(index)?.takeIf(Float::isFinite) ?: 0f
        gain.coerceIn(gainRange).roundToInt().toFloat()
    })

    internal fun decode(saved: String?): List<Float> = if (saved == null || saved.length > 128) flat else
        sanitize(saved.split(',').map { it.toFloatOrNull() ?: 0f })

    internal fun encode(gains: List<Float>): String = sanitize(gains).joinToString(",") { it.toInt().toString() }

    internal fun profile(gains: List<Float>, bass: Float, treble: Float): HeadphoneEqProfile {
        val values = sanitize(gains)
        val bands = centerHz.zip(values).mapNotNull { (hz, gain) ->
            if (gain == 0f) null else EqBand(EqFilterType.PEAKING, hz, gain, 1.41421356f)
        }
        val tone = HeadphoneEqParser.resolveWithTone(HeadphoneEqPreset.OFF, null, bass, treble)
        // The unchanged native limiter catches residual peaks. Leave headroom up front
        // when boosting multiple adjacent octave bands; do not attenuate cut-only EQ.
        val boost = values.maxOrNull()?.coerceAtLeast(0f) ?: 0f
        return HeadphoneEqProfile(
            preampDb = (tone.preampDb - boost).coerceIn(-18f, 12f),
            bands = bands + tone.bands,
        )
    }
}

/** All paths, including export, resolve the same profile before calling the original native EQ. */
fun SoundstageConfig.resolveHeadphoneEq(): HeadphoneEqProfile =
    if (graphicEqEnabled) GraphicEqualizer.profile(graphicEqGainsDb, bassBoostDb, trebleBoostDb)
    else HeadphoneEqParser.resolveWithTone(headphoneEqPreset, customEqPath, bassBoostDb, trebleBoostDb)

internal fun SoundstageConfig.makeHeadphoneEqCacheKey(): String =
    if (graphicEqEnabled) "graphic|${GraphicEqualizer.encode(graphicEqGainsDb)}|$bassBoostDb|$trebleBoostDb"
    else "preset|$headphoneEqPreset|$customEqPath|$bassBoostDb|$trebleBoostDb"

internal fun SoundstageConfig.musicOutputConfig(): SoundstageConfig =
    if (enabled && (mode == SoundstageMode.FULL_MIX || mode == SoundstageMode.BRIR_ROOM)) this
    else copy(enabled = false, mode = SoundstageMode.FULL_MIX, customSofaPath = null)
