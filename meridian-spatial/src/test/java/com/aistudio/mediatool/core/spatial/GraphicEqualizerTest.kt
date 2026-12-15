package com.aistudio.mediatool.core.spatial

import org.junit.Assert.*
import org.junit.Test

class GraphicEqualizerTest {
    @Test fun orderedBandsWithSafeRoundTripAndBounds() {
        assertEquals(listOf(31.5f, 63f, 125f, 250f, 500f, 1000f, 2000f, 4000f, 8000f, 16000f),
            GraphicEqualizer.centerHz)
        val gains = listOf(Float.NaN, Float.POSITIVE_INFINITY, -42f, 44f, 2.8f)
        val expected = listOf(0f, 0f, -12f, 12f, 3f, 0f, 0f, 0f, 0f, 0f)
        assertEquals(expected, GraphicEqualizer.sanitize(gains))
        assertEquals(expected, GraphicEqualizer.decode(GraphicEqualizer.encode(gains)))
        assertEquals(GraphicEqualizer.flat, GraphicEqualizer.decode("1,".repeat(70)))
    }

    @Test fun baseProfileNotStackedWithTenManualBands() {
        val baseline = SoundstageConfig(headphoneEqPreset = HeadphoneEqPreset.HARMAN_BALANCED)
        assertEquals(HeadphoneEqParser.resolve(HeadphoneEqPreset.HARMAN_BALANCED, null), baseline.resolveHeadphoneEq())
        val manual = baseline.copy(graphicEqEnabled = true, graphicEqGainsDb = List(10) { -3f })
        assertEquals(10, manual.resolveHeadphoneEq().bands.size)
        assertEquals(0f, manual.resolveHeadphoneEq().preampDb, 0f)
        assertEquals(GraphicEqualizer.centerHz, manual.resolveHeadphoneEq().bands.map { it.freqHz })
        val withTone = manual.copy(bassBoostDb = 6f, trebleBoostDb = -3f).resolveHeadphoneEq()
        assertEquals(12, withTone.bands.size)
        assertEquals(-2.7f, withTone.preampDb, 0.001f)
        assertEquals(EqFilterType.HIGH_SHELF, withTone.bands.last().type)
        assertEquals(baseline.resolveHeadphoneEq(), manual.copy(graphicEqEnabled = false).resolveHeadphoneEq())
    }

    @Test fun exactNeutralAndDifferentLiveKeys() {
        val manual = SoundstageConfig(graphicEqEnabled = true, headphoneEqPreset = HeadphoneEqPreset.STUDIO_NEUTRAL)
        assertFalse(manual.resolveHeadphoneEq().isActive)
        val moved = manual.copy(graphicEqGainsDb = GraphicEqualizer.flat.mapIndexed { i, v -> if (i == 5) 6f else v })
        assertNotEquals(manual.originalEqCacheKey, moved.originalEqCacheKey)
        assertEquals(moved.originalEqCacheKey, moved.copy(playbackSpeed = .8f, pitchSemitones = 1f).originalEqCacheKey)
        assertEquals(-6f, moved.resolveHeadphoneEq().preampDb, 0f)
        assertEquals(1000f, moved.resolveHeadphoneEq().bands.single().freqHz, 0f)
    }

    @Test fun dryModePreservesEqAndIndependentPitchSpeed() {
        val config = SoundstageConfig(mode = SoundstageMode.BRIR_ROOM, enabled = false,
            customSofaPath = "/unused", graphicEqEnabled = true, graphicEqGainsDb = List(10) { -1f },
            playbackSpeed = .8f, pitchSemitones = 1f)
        val dry = config.musicOutputConfig()
        assertFalse(dry.enabled)
        assertEquals(SoundstageMode.FULL_MIX, dry.mode)
        assertNull(dry.customSofaPath)
        assertEquals(config.resolveHeadphoneEq(), dry.resolveHeadphoneEq())
        val speed = dry.copy(playbackSpeed = 1.25f)
        assertEquals(dry.pitchFactor(), speed.pitchFactor(), 0f)
        assertEquals(1.0594631f, speed.pitchFactor(), 0.0000001f)
        val pitch = speed.copy(pitchSemitones = -7f)
        assertEquals(1.25f, pitch.playbackSpeed, 0f)
        assertEquals(.6674199f, pitch.pitchFactor(), .0000001f)
        val enabled = config.copy(enabled = true)
        assertEquals(enabled, enabled.musicOutputConfig())
        assertEquals(dry, config.copy(enabled = true, mode = SoundstageMode.ENVIRONMENT_3D).musicOutputConfig())
    }
}
