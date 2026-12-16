package com.ngocnhi.meridianmusic

import com.aistudio.mediatool.core.spatial.*
import org.junit.Assert.*
import org.junit.Test
import com.aistudio.mediatool.musicPlaybackAtNormalRate
import com.aistudio.mediatool.musicPlaybackWithoutSeparateTone
import com.aistudio.mediatool.ui.screens.MusicSettingsPanel
import java.nio.file.Files

class MmOriginalSpatialTest {
    @Test fun retiredMusicRateDoesNotResetSpatialEqOrTone() {
        val saved = SoundstageConfig(
            enabled = true,
            mode = SoundstageMode.ENVIRONMENT_3D,
            selectedEnvironmentPresetId = "saved-room",
            playbackSpeed = .75f,
            pitchSemitones = 4f,
            bassBoostDb = 3f,
            trebleBoostDb = -2f,
            graphicEqEnabled = true,
            graphicEqGainsDb = List(10) { (it - 5).toFloat() },
        )
        assertEquals(saved.copy(playbackSpeed = 1f, pitchSemitones = 0f), saved.musicPlaybackAtNormalRate())
        assertEquals(1f, MmOriginalSpatial.initialConfig(mapOf("speed" to .8f, "pitch" to 1.5f)).playbackSpeed, 0f)
        assertEquals(0f, MmOriginalSpatial.initialConfig(mapOf("speed" to .8f, "pitch" to 1.5f)).pitchSemitones, 0f)
    }

    @Test fun musicIgnoresOldToneWithoutChangingGraphicEqHeadroomOrRoomSelection() {
        val bands = listOf(4f, -2f) + List(8) { 0f }
        val saved = SoundstageConfig(
            enabled = true,
            mode = SoundstageMode.ENVIRONMENT_3D,
            selectedEnvironmentPresetId = "saved-room",
            preserveBass = true,
            bassBoostDb = 7f,
            trebleBoostDb = -4f,
            graphicEqEnabled = true,
            graphicEqGainsDb = bands,
        )
        val music = saved.musicPlaybackWithoutSeparateTone()
        assertEquals(saved.copy(bassBoostDb = 0f, trebleBoostDb = 0f), music)
        assertEquals(listOf(31.5f, 63f), music.resolveHeadphoneEq().bands.map { it.freqHz })
        assertEquals(-4f, music.resolveHeadphoneEq().preampDb, 0f)
        assertNotEquals(music.resolveHeadphoneEq(), saved.resolveHeadphoneEq())
        assertEquals(7f, saved.bassBoostDb, 0f)
        assertSame(music, music.musicPlaybackWithoutSeparateTone())
    }

    @Test fun musicHeadphonePresetsStayIdenticalAndRetiredPagesOpenEqualizer() {
        val p = SoundstageConfig(headphoneEqPreset = HeadphoneEqPreset.HARMAN_BALANCED, bassBoostDb = 3f)
        val presetOnly = SoundstageConfig(headphoneEqPreset = HeadphoneEqPreset.HARMAN_BALANCED)
        assertEquals(presetOnly.resolveHeadphoneEq(), p.musicPlaybackWithoutSeparateTone().resolveHeadphoneEq())
        for (route in listOf("eq", "audio", "speed_pitch", "bass_treble")) {
            assertEquals(MusicSettingsPanel.EQUALIZER, MusicSettingsPanel.from(route))
        }
        assertEquals(MusicSettingsPanel.SPATIAL, MusicSettingsPanel.from(null))
    }

    @Test fun freshOffButPreserveLayeredState() {
        assertFalse(MmOriginalSpatial.initialConfig(emptyMap<String, Any>()).enabled)
        val old = mapOf("sp_mode" to 1, "sp_enabled" to true, "sp_brir" to 3, "sp_l3_g" to -2.5f, "sp_l2_s" to true)
        val c = MmOriginalSpatial.initialConfig(old)
        assertTrue(c.enabled)
        assertEquals(SoundstageMode.BRIR_ROOM, c.mode)
        assertEquals(BundledBrirPreset.KU100_STUDIO, c.brirPreset)
        assertEquals(-2.5f, c.poseFor(SoundstageLayer.OTHER).gainDb, 0f)
        assertTrue(c.poseFor(SoundstageLayer.BASS).solo)
        assertEquals(0.25f, c.poseFor(SoundstageLayer.BASS).reverbSend, 0f)
    }
    @Test fun originalIdMappingIsNotOrdinal() {
        val presets = listOf("WDR_CONTROL_ROOM", "BINAURAL_LISTENING_ROOM", "KU100_STUDIO", "FABIAN_STUDIO", "CUSTOM")
        presets.forEachIndexed { i, value ->
            val c = MmOriginalSpatial.initialConfig(mapOf("sp_brir" to i+1, "sp_heq" to 8, "sp_heq_path" to "/music/demo.txt"))
            assertEquals(SoundstageMode.BRIR_ROOM, c.mode)
            assertEquals(value, c.brirPreset.name)
            assertEquals(HeadphoneEqPreset.CUSTOM_AUTOEQ, c.headphoneEqPreset)
            assertEquals("/music/demo.txt", c.customEqPath)
        }
        assertEquals(HeadphoneEqPreset.OFF, MmOriginalSpatial.initialConfig(mapOf("sp_heq" to 3)).headphoneEqPreset)
    }
    @Test fun importAcceptsOnlyOriginalBytesAndDoesNotOverwriteOrLeakTemps() {
        val dir = Files.createTempDirectory("spatial-checkpoint").toFile()
        try {
            val target = dir.resolve("model")
            val hash = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
            for (data in listOf("ab", "abcd", "xyz", "")) {
                assertFalse(MmOriginalSpatial.importVerified(target, 3, hash) { data.byteInputStream() })
                assertEquals(0, dir.listFiles()!!.size)
            }
            assertTrue(MmOriginalSpatial.importVerified(target, 3, hash) { "abc".byteInputStream() })
            assertFalse(MmOriginalSpatial.importVerified(target, 3, hash) { error("must not reopen") })
            assertEquals("abc", target.readText())
            assertEquals(1, dir.listFiles()!!.size)
        } finally { dir.deleteRecursively() }
    }

    @Test fun noOverwriteOrPartialModel() {
        val dir = Files.createTempDirectory("spatial-import").toFile()
        try {
            val src = dir.resolve("source").apply { writeText("abc") }
            val dst = dir.resolve("copy")
            val hash = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
            assertFalse(MmOriginalSpatial.copyVerified(src, dst, 3, "bad"))
            assertFalse(dst.exists())
            assertTrue(MmOriginalSpatial.copyVerified(src, dst, 3, hash))
            assertEquals("abc", dst.readText())
            dst.writeText("kept")
            assertFalse(MmOriginalSpatial.copyVerified(src, dst, 3, hash))
            assertEquals("abc", src.readText())
            assertEquals("kept", dst.readText())
            assertEquals(2, dir.listFiles()!!.size)
        } finally { dir.deleteRecursively() }
    }
}
