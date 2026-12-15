package com.aistudio.mediatool.core.spatial

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SpatialTrackStartupTest {
    @Test fun nonzeroGlobalPlayheadWinsBeforeAnyAudioInsteadOfFlushing() {
        val output = SpatialTrackStartup()
        assertEquals(48_000L * 32, SpatialTrackStartup.initialFrame(48_000L * 32, 0L, 48_000, 48_000L * 180))
        assertFalse(output.takeFlush())
        assertFalse(output.takeFlush())
    }

    @Test fun flushesALiveSeekOnlyAfterAnAcceptedWrite() {
        val output = SpatialTrackStartup()
        output.submitted(0)
        assertFalse(output.takeFlush())
        output.submitted(1_024)
        assertTrue(output.takeFlush())
        assertFalse(output.takeFlush())
        output.submitted(1_024)
        assertTrue(output.takeFlush())
    }

    @Test fun manualSelectStartsAtZeroAndRememberedPlayheadConvertsOnce() {
        assertEquals(0L, SpatialTrackStartup.initialFrame(-1L, 0L, 44_100, 1_000_000L))
        assertEquals(66_150L, SpatialTrackStartup.initialFrame(-1L, 1_500L, 44_100, 1_000_000L))
        assertEquals(999_999L, SpatialTrackStartup.initialFrame(1_000_000L, 0L, 44_100, 1_000_000L))
        assertEquals(0L, SpatialTrackStartup.initialFrame(0L, 1_500L, 44_100, 1_000_000L))
    }

    @Test fun neutralOnFreshOutputNeedsNoPlaybackParamsAndResetIsExplicit() {
        assertFalse(SpatialTrackStartup.requiresPlaybackParams(1f, 0f, false))
        assertTrue(SpatialTrackStartup.requiresPlaybackParams(1f, 0f, true))
        assertTrue(SpatialTrackStartup.requiresPlaybackParams(1.2f, 0f, false))
        assertTrue(SpatialTrackStartup.requiresPlaybackParams(1f, -3f, false))
    }
}
