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

    @Test fun localRoomFeedbackOnlyOnAnExplicitPlayWithoutAReceiver() {
        fun play(empty: Boolean, enabled: Boolean, idle: Boolean, receiver: Boolean, current: Boolean) =
            roomMusicFeedback(true, empty, enabled, idle, receiver, current, current)
        val place = "Hãy đặt một loa trước"
        assertEquals(place, play(true, false, true, false, false))
        assertEquals(place, play(true, true, true, true, true))
        assertEquals(place, play(true, true, false, true, false))
        assertEquals(null, play(true, true, false, true, true)) // receiver decides Play vs Pause
        assertEquals(null, play(false, true, false, true, true))
        assertEquals("Chưa chọn bài.", play(false, true, true, false, false))
        assertEquals("Bật 3D để phát trong phòng.", play(false, false, false, true, true))
        assertEquals(null, roomMusicFeedback(false, true, true, false, true, true, true))
    }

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
    fun threeFingerSingleTapSwitchesAndTwoFingerSingleTapTogglesInEitherModeOnlyOnCanvas() {
        val three = EnvironmentGestureId.TAP_3_1
        val two = EnvironmentGestureId.TAP_2_1
        for (mode in RoomMusicMode.entries) {
            assertEquals(RoomMusicGesture.SWITCH, RoomMusicGesture.resolve(mode, three, true, bindings.actionFor(three)))
            assertEquals(RoomMusicGesture.SWITCH, RoomMusicGesture.resolve(mode, EnvironmentGestureId.TAP_1_3, true, bindings.actionFor(EnvironmentGestureId.TAP_1_3)))
            assertEquals(RoomMusicGesture.SWITCH, RoomMusicGesture.resolve(mode, EnvironmentGestureId.TAP_1_3, false, bindings.actionFor(EnvironmentGestureId.TAP_1_3)))
            assertEquals("toggle_play_pause", RoomMusicGesture.resolve(mode, two, true, bindings.actionFor(two)).command)
            for (tap in listOf(two, three)) {
                val outside = RoomMusicGesture.resolve(mode, tap, false, bindings.actionFor(tap))
                assertTrue(outside.command == null)
                assertFalse(outside == RoomMusicGesture.SWITCH)
            }
            assertEquals(mode, mode.toggle().toggle())
        }
    }

    @Test
    fun legacyOneFingerDoubleTapAndSavedBindingsArePreservedInEditing() {
        val doubleTap = EnvironmentGestureId.TAP_1_2
        assertEquals(EnvironmentRoomAction.TOGGLE_PLAY_ALL, bindings.actionFor(doubleTap))
        assertEquals(RoomMusicGesture.EDIT, RoomMusicGesture.resolve(RoomMusicMode.EDIT, doubleTap, true, bindings.actionFor(doubleTap)))
        assertEquals(RoomMusicGesture.EDIT, RoomMusicGesture.resolve(RoomMusicMode.EDIT, doubleTap, false, bindings.actionFor(doubleTap)))
        assertEquals(RoomMusicGesture.IGNORE, RoomMusicGesture.resolve(RoomMusicMode.PLAYBACK, doubleTap, true, bindings.actionFor(doubleTap)))
        val customized = bindings.assign(EnvironmentRoomAction.TURN_AROUND, doubleTap).map
        assertTrue(doubleTap in EnvironmentGestureId.assignableEntries)
        val serialized = EnvironmentGestureBindingsStore.toJson(customized)
        assertEquals(EnvironmentRoomAction.TURN_AROUND, EnvironmentGestureBindingsStore.fromJson(serialized).actionFor(doubleTap))
    }

    @Test
    fun newTapRequiresShortStationaryConcurrentTouchesStartingOnCanvas() {
        fun chord(fingers: Int, peak: Int = fingers, onCanvas: Boolean = true,
                  spread: Long = 70, length: Long = 150, travel: Float = 0f) =
            isRoomMusicTapChord(fingers, peak, onCanvas, spread, length, travel, 24f)

        assertTrue(chord(2))
        assertTrue(chord(3))
        assertFalse(chord(3, peak = 2))
        assertFalse(chord(4, peak = 3))
        assertFalse(chord(3, onCanvas = false))
        assertFalse(chord(2, spread = 141))
        assertFalse(chord(2, length = 341))
        assertFalse(chord(2, travel = 625f))
    }

    @Test
    fun laterChordJoinsByDownTimeAndNeverSendsBothSingleAndRepeatedTapCommands() {
        val up = 1000L
        assertTrue(canJoinRoomTapSeries(2, true, up + 379, 2, true, up))
        assertFalse(canJoinRoomTapSeries(2, true, up + 381, 2, true, up))
        assertFalse(canJoinRoomTapSeries(2, false, up + 60, 2, true, up))
        assertFalse(canJoinRoomTapSeries(3, true, up + 60, 2, true, up))
        for (fingers in 2..3) {
            for (count in 2..3) {
                val resolved = checkNotNull(EnvironmentGestureId.tapFor(fingers, count))
                for (mode in RoomMusicMode.entries) {
                    val route = RoomMusicGesture.resolve(mode, resolved, true, bindings.actionFor(resolved))
                    assertTrue(route.command == null)
                    assertFalse(route == RoomMusicGesture.SWITCH)
                }
            }
        }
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
