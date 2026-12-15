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

    @Test fun musicSwitchPausesOnlyEqAndRestoresManualBands() {
        val gains = GraphicEqualizer.flat.mapIndexed { i, db -> if (i == 5) 4f else db }
        val listening = SoundstageConfig(
            mode = SoundstageMode.BRIR_ROOM, enabled = true,
            playbackSpeed = 1.25f, pitchSemitones = -4f, bassBoostDb = 3f, trebleBoostDb = -2f,
            graphicEqGainsDb = gains, customEqPath = "/test/eq.txt",
        ).withMusicEqProfile(MUSIC_EQ_GRAPHIC)
        val previous = listening.musicEqProfile()
        val off = listening.withMusicEqProfile(null)
        assertNull(off.musicEqProfile())
        assertEquals(HeadphoneEqPreset.OFF, off.headphoneEqPreset)
        assertEquals(2, off.resolveHeadphoneEq().bands.size)
        assertEquals(3, listening.resolveHeadphoneEq().bands.size)
        assertEquals(listening, off.withMusicEqProfile(previous))
        assertEquals(gains, off.graphicEqGainsDb)
        assertEquals(1.25f, off.playbackSpeed, 0f)
        assertEquals(-4f, off.pitchSemitones, 0f)
        assertEquals(3f, off.bassBoostDb, 0f)
        assertEquals(-2f, off.trebleBoostDb, 0f)
        assertTrue(off.enabled)
        assertEquals(SoundstageMode.BRIR_ROOM, off.mode)
    }

    @Test fun musicSwitchRestoresFactoryAndAutoEqChoicesWithoutErasingManualBands() {
        val base = SoundstageConfig(graphicEqGainsDb = List(10) { -2f }, customEqPath = "/test/profile.txt")
        for (preset in listOf(HeadphoneEqPreset.HARMAN_BALANCED, HeadphoneEqPreset.CUSTOM_AUTOEQ)) {
            val listening = base.withMusicEqProfile(preset.name)
            assertEquals(preset, listening.headphoneEqPreset)
            assertFalse(listening.graphicEqEnabled)
            assertEquals(listening, listening.withMusicEqProfile(null).withMusicEqProfile(listening.musicEqProfile()))
        }
        assertTrue(base.copy(customEqPath = null).withMusicEqProfile(HeadphoneEqPreset.CUSTOM_AUTOEQ.name).graphicEqEnabled)
    }

    @Test fun reenableEqUsesCurrentToneAndPlaybackValuesNotOldValues() {
        val before = SoundstageConfig(headphoneEqPreset = HeadphoneEqPreset.STUDIO_NEUTRAL,
            playbackSpeed = 1.2f, pitchSemitones = -1f, bassBoostDb = 1f)
        val originalProfile = before.musicEqProfile()
        val off = before.withMusicEqProfile(null)
        val now = off.copy(playbackSpeed = 1.6f, pitchSemitones = 4f, bassBoostDb = 6f)
        val backOn = now.withMusicEqProfile(originalProfile)
        assertEquals(HeadphoneEqPreset.STUDIO_NEUTRAL, backOn.headphoneEqPreset)
        assertEquals(1.6f, backOn.playbackSpeed, 0f)
        assertEquals(4f, backOn.pitchSemitones, 0f)
        assertEquals(6f, backOn.bassBoostDb, 0f)
    }
}
