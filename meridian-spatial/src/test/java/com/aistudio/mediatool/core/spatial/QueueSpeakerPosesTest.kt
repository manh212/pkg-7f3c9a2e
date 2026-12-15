package com.aistudio.mediatool.core.spatial

import org.junit.Assert.*
import org.junit.Test

class QueueSpeakerPosesTest {
    @Test fun oldSettingsUseLeftAndRightAndNewPositionsRoundTrip() {
        assertEquals(QueueSpeakerPoses.defaults, QueueSpeakerPoses.decode(null))
        assertEquals(QueueSpeakerPoses.defaults, QueueSpeakerPoses.decode("broken"))
        val desired = List(8) { i -> LayerSpatialPose(azimuthDeg = i * 22.5f, gainDb = i * -0.5f, muted = i > 0) }
        assertEquals(desired.take(6), QueueSpeakerPoses.decode(QueueSpeakerPoses.encode(desired)))
    }

    @Test fun livePitchAndPoseDontAbandonTheCurrentQueueSource() {
        val base = SoundstageConfig(mode = SoundstageMode.MULTI_SPEAKER)
        assertEquals(base.queueSessionKey(), base.copy(playbackSpeed = .8f, pitchSemitones = 1f,
            queueSpeakerPoses = base.queueSpeakerPoses.map { it.copy(muted = true) }).queueSessionKey())
        assertNotEquals(base.queueSessionKey(), base.copy(queueSpeakerPoses = base.queueSpeakerPoses.take(1)).queueSessionKey())
        assertNotEquals(base.queueSessionKey(), base.copy(enabled = false).queueSessionKey())
        val room = base.copy(mode = SoundstageMode.ENVIRONMENT_3D, selectedEnvironmentPresetId = "a")
        assertNotEquals(room.queueSessionKey(), room.copy(selectedEnvironmentPresetId = "b").queueSessionKey())
        val multilayer = base.copy(mode = SoundstageMode.MULTI_LAYER)
        assertNotEquals(multilayer.queueSessionKey(), multilayer.copy(preferredStemModelId = "a").queueSessionKey())
    }
}
