package com.aistudio.mediatool.core.spatial.environment

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RoomQueueTransportTest {
    @Test fun recoverOneAAudioFailureWithoutChangingPlayIntent() {
        val state = RoomQueueTransport()
        state.play()
        assertTrue(state.recoverAudioTrack(true))
        assertTrue(state.requested)
        assertFalse(state.recoverAudioTrack(true))
        state.pause()
        state.play()
        assertFalse(state.recoverAudioTrack(true))
    }

    @Test fun explicitPauseWinsOverPendingQualityOrRecovery() {
        val state = RoomQueueTransport()
        state.play()
        assertTrue(state.requested)
        state.pause()
        assertFalse(state.recoverAudioTrack(true))
        assertFalse(state.requested)
        state.play()
        assertFalse(state.recoverAudioTrack(false))
        assertTrue(state.recoverAudioTrack(true))
    }

    @Test fun replacingTrackCannotRestartReleasedTransport() {
        val stale = RoomQueueTransport()
        stale.play()
        stale.close()
        stale.play()
        assertFalse(stale.requested)
        assertFalse(stale.recoverAudioTrack(true))
        val next = RoomQueueTransport()
        next.play()
        assertTrue(next.recoverAudioTrack(true))
    }
}
