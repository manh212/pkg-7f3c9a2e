package com.aistudio.mediatool.ui.screens

import com.aistudio.mediatool.core.spatial.environment.EnvironmentGestureBindingsStore
import com.aistudio.mediatool.core.spatial.environment.EnvironmentGestureClassifier
import com.aistudio.mediatool.core.spatial.environment.EnvironmentGestureId
import com.aistudio.mediatool.core.spatial.environment.EnvironmentGestureMap
import com.aistudio.mediatool.core.spatial.environment.EnvironmentRoomAction
import com.aistudio.mediatool.core.spatial.environment.GesturePoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RoomMusicGesturesTest {
    private val bindings = EnvironmentGestureMap.defaultMap()

    @Test
    fun straightSwipesControlPlaybackOnlyOnTheCanvas() {
        val directions = listOf(
            GesturePoint(0f, -100f) to "seek_forward",
            GesturePoint(0f, 100f) to "seek_back",
            GesturePoint(-100f, 0f) to "previous",
            GesturePoint(100f, 0f) to "next",
        )
        for ((end, transportCommand) in directions) {
            val gesture = checkNotNull(EnvironmentGestureClassifier.classifySingleFingerId(
                points = listOf(GesturePoint(0f, 0f), end),
                minFirstLegPx = 48f,
                minSecondLegPx = 44f,
            ))
            val editing = bindings.actionFor(gesture)
            assertEquals(transportCommand, RoomMusicGesture.resolve(RoomMusicMode.PLAYBACK, gesture, true, editing).command)
            assertEquals(RoomMusicGesture.EDIT, RoomMusicGesture.resolve(RoomMusicMode.EDIT, gesture, true, editing))
            assertEquals(RoomMusicGesture.IGNORE, RoomMusicGesture.resolve(RoomMusicMode.PLAYBACK, gesture, false, editing))
        }
    }

    @Test
    fun onlyCanvasDoubleTapSwitchesAndLegacyBindingsAreNotChanged() {
        val doubleTap = EnvironmentGestureId.TAP_1_2
        assertEquals(EnvironmentRoomAction.TOGGLE_PLAY_ALL, bindings.actionFor(doubleTap))
        for (mode in RoomMusicMode.entries) {
            assertEquals(RoomMusicGesture.SWITCH, RoomMusicGesture.resolve(mode, doubleTap, true, bindings.actionFor(doubleTap)))
            assertEquals(RoomMusicGesture.IGNORE, RoomMusicGesture.resolve(mode, doubleTap, false, bindings.actionFor(doubleTap)))
            assertEquals(mode, mode.toggle().toggle())
        }
        assertFalse(doubleTap in roomRebindChoices(true))
        assertTrue(doubleTap in roomRebindChoices(false))
        val serialized = EnvironmentGestureBindingsStore.toJson(bindings)
        assertEquals(bindings, EnvironmentGestureBindingsStore.fromJson(serialized))
    }

    @Test
    fun editingGesturesAndOriginalExitDoNotStartMusicCommands() {
        val addSpeaker = EnvironmentGestureId.SWIPE_2_UP
        val exit = EnvironmentGestureId.SWIPE_UP_LEFT
        assertEquals(RoomMusicGesture.EDIT, RoomMusicGesture.resolve(RoomMusicMode.EDIT, addSpeaker, true, bindings.actionFor(addSpeaker)))
        assertEquals(RoomMusicGesture.IGNORE, RoomMusicGesture.resolve(RoomMusicMode.PLAYBACK, addSpeaker, true, bindings.actionFor(addSpeaker)))
        assertEquals(RoomMusicGesture.EDIT, RoomMusicGesture.resolve(RoomMusicMode.PLAYBACK, exit, true, bindings.actionFor(exit)))
        assertEquals(RoomMusicGesture.NEXT, RoomMusicGesture.resolve(
            RoomMusicMode.PLAYBACK, EnvironmentGestureId.SWIPE_RIGHT, true, EnvironmentRoomAction.EXIT_ENVIRONMENT,
        ))
    }

    @Test
    fun dismissalOnlyAffectsThisVisitAndAcceptanceIsPersistedOnce() {
        var accepted = false
        var writes = 0
        fun enterRoom() = RoomMusicSession(accepted) { accepted = true; writes++ }
        val first = enterRoom()
        assertTrue(first.needsGuide)
        first.closeGuide(false)
        assertFalse(first.needsGuide)
        first.mode = RoomMusicMode.PLAYBACK
        assertEquals(0, writes)
        val second = enterRoom()
        assertEquals(RoomMusicMode.EDIT, second.mode)
        assertTrue(second.needsGuide)
        second.closeGuide(true)
        second.closeGuide(true)
        assertEquals(1, writes)
        assertFalse(enterRoom().needsGuide)
    }

    @Test
    fun multiFingerAndCornerGesturesDoNotNavigateTheMusicQueue() {
        for (gesture in listOf(EnvironmentGestureId.SWIPE_2_LEFT, EnvironmentGestureId.SWIPE_2_RIGHT,
            EnvironmentGestureId.SWIPE_UP_RIGHT, EnvironmentGestureId.TAP_1_1)) {
            val resolved = RoomMusicGesture.resolve(RoomMusicMode.PLAYBACK, gesture, true, bindings.actionFor(gesture))
            assertTrue(resolved.command == null)
        }
    }
}
