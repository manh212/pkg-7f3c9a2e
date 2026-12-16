package com.aistudio.mediatool.core.spatial

import org.junit.Assert.*
import org.junit.Test

class QueueSpeakerPosesTest {
    @Test fun legacyCustomBrirSurvivesModeSwitchUnlessRoomIsSelected() {
        val none = BundledBrirPreset.NONE
        assertEquals(BundledBrirPreset.CUSTOM, SoundstagePreferences.restoredBrir(none, null, "/custom.wav"))
        assertEquals(none, SoundstagePreferences.restoredBrir(none, "user_01", "/custom.wav"))
        assertEquals(none, SoundstagePreferences.restoredBrir(none, null, ""))
    }

    @Test fun oldSettingsUseLeftAndRightAndNewPositionsRoundTrip() {
        assertEquals(QueueSpeakerPoses.defaults, QueueSpeakerPoses.decode(null))
        assertEquals(QueueSpeakerPoses.defaults, QueueSpeakerPoses.decode("broken"))
        val desired = List(8) { i -> LayerSpatialPose(azimuthDeg = i * 22.5f, gainDb = i * -0.5f, muted = i > 0) }
        assertEquals(desired.take(6), QueueSpeakerPoses.decode(QueueSpeakerPoses.encode(desired)))
    }

    @Test fun livePitchAndPoseDontAbandonTheCurrentQueueSource() {
        val base = SoundstageConfig(mode = SoundstageMode.FULL_MIX)
        assertEquals(base.queueSessionKey(), base.copy(playbackSpeed = .8f, pitchSemitones = 1f, widthPercent = 120f).queueSessionKey())
        assertNotEquals(base.queueSessionKey(), base.copy(enabled = false).queueSessionKey())
        // FULL_MIX <-> BRIR_ROOM, BRIR room changes, and custom SOFA crossfade seamlessly inside SpatialAudioProcessor.
        assertEquals(base.queueSessionKey(), base.copy(customSofaPath = "/tmp/a.sofa").queueSessionKey())
        val brir = base.copy(mode = SoundstageMode.BRIR_ROOM, selectedBrirRoomId = "room_a")
        assertEquals(base.queueSessionKey(), brir.queueSessionKey())
        assertEquals(brir.queueSessionKey(), brir.copy(selectedBrirRoomId = "room_b").queueSessionKey())
        assertEquals(brir.queueSessionKey(), brir.copy(brirWet = 0.5f).queueSessionKey())
        val room = base.copy(mode = SoundstageMode.ENVIRONMENT_3D, selectedEnvironmentPresetId = "a")
        assertNotEquals(base.queueSessionKey(), room.queueSessionKey())
        assertNotEquals(room.queueSessionKey(), room.copy(selectedEnvironmentPresetId = "b").queueSessionKey())
    }
}
