package com.aistudio.mediatool.ui.screens

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class RoomSongTest {
    private val local = requireNotNull(RoomSong.from("file:///music/song.mp3", "Bài A", 38240L, true))
    private val other = requireNotNull(RoomSong.from("content://media/audio/music/4", "Bài B", 0L, false))

    @Test fun opensOnTheCurrentSongAndReusesItForSpeakers() {
        val room = RoomSongSession(local)
        assertNull(room.takeSeed(false, true))
        assertSame(local, room.takeSeed(true, true))
        assertEquals(38240L, room.song?.positionMs)
        assertTrue(room.resumeOnce())
        assertFalse(room.resumeOnce())
        assertFalse(room.accept(other))
        assertSame(local, room.song)
        assertNull(room.takeSeed(true, false))
        assertNull(room.takeSeed(true, true))
    }

    @Test fun cachedSongIsEligibleButNeverPassAnOnlineIdentifier() {
        val cached = RoomSong.from("file:///data/user/0/app/cache/online_cache/ab.m4a", "Bài C", -30L, true)
        assertEquals(0L, cached?.positionMs)
        for (path in listOf(null, "", "https://example.invalid", "yt://123", "sc://track", "content://", "file://host/a", "file:///")) {
            assertNull(RoomSong.from(path, null, 1L, true))
        }
    }

    @Test fun lockDuringPreparationCancelsResumeWithoutDroppingSource() {
        val room = RoomSongSession(local)
        room.pause()
        assertSame(local, room.takeSeed(true, true))
        assertFalse(room.resumeOnce())
        room.joinOnResume("L")
        room.joinOnResume("L")
        assertEquals(listOf("L"), room.pending())
        assertTrue(room.pending().isEmpty())
    }

    @Test fun respectsExistingSceneAndManualChoiceWhenThereIsNoSong() {
        val existing = RoomSongSession(local)
        assertNull(existing.takeSeed(true, false))
        assertNull(existing.song)
        val manual = RoomSongSession(null)
        assertNull(manual.takeSeed(true, true))
        assertTrue(manual.accept(other))
        assertSame(other, manual.song)
        assertFalse(manual.resumeOnce())
        assertFalse(manual.accept(local))
    }

    @Test fun failedAdditionNeverReplacesAnExistingSong() {
        val room = RoomSongSession(local)
        room.takeSeed(true, true)
        room.failed(false)
        assertSame(local, room.song)
        room.failed(true)
        assertNull(room.song)
        assertFalse(room.resumeOnce())
        assertTrue(room.accept(other))
    }
}
