package com.aistudio.mediatool.core.spatial.environment

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RoomSpeakerLayoutTest {
    @Test fun roundTripPreservesGeometryAndSpeakerSettings() {
        val left = RoomSpeakerLayout(-1.5f, 2.25f, 1.35f, -90f, 1.2f, 0.45f, 0.6f, true, false, true)
        assertEquals(left, RoomSpeakerLayout.from(left.json()))
        val right = left.copy(x = 1.5f, yaw = 90f, stereoLeft = false, stereoRight = true)
        assertEquals(right, RoomSpeakerLayout.from(right.json()))
        assertFalse(left.json().has("uri"))
        assertFalse(right.json().has("path"))
    }

    @Test fun invalidAndExtremeValuesFallBackOrClamp() {
        val malformed = JSONObject().put("x", "NaN").put("gain", 190).put("direction", -2)
            .put("radius", -1).put("yaw", 360).put("z", -12)
        val safe = RoomSpeakerLayout.from(malformed)
        assertEquals(0f, safe.x, 0f)
        assertEquals(1.5f, safe.gain, 0f)
        assertEquals(0.05f, safe.radius, 0f)
        assertEquals(180f, safe.yaw, 0f)
        assertEquals(0f, safe.direction, 0f)
        assertEquals(0f, safe.z, 0f)
    }

    @Test fun stereoFlagsAndSilentStateAreIndependent() {
        val layout = RoomSpeakerLayout(0f, 1f, 1.65f, muted = true, solo = true, stereoRight = true)
        val saved = RoomSpeakerLayout.from(layout.json())
        assertTrue(saved.muted)
        assertTrue(saved.solo)
        assertTrue(saved.stereoRight)
        assertFalse(saved.stereoLeft)
    }

    @Test fun absentAndExplicitlyEmptyLayoutsNeverInventASpeaker() {
        assertTrue(RoomSpeakerLayouts.decode(null).isEmpty())
        assertTrue(RoomSpeakerLayouts.decode("[]").isEmpty())
        assertTrue(RoomSpeakerLayouts.decode("not a room").isEmpty())
        val existing = RoomSpeakerLayout(-1.5f, 1.8f, 1.1f, yaw = 90f, gain = 0.8f, solo = true)
        val json = org.json.JSONArray().put(existing.json()).toString()
        assertEquals(listOf(existing), RoomSpeakerLayouts.decode(json))
    }

    @Test fun editorPlacesOnlyExplicitMonoOrStereoGeometryAndKeepsSavedGroups() {
        val listener = ListenerPose(x = 0f, y = 0f, z = 1.5f)
        val mono = RoomSpeakerLayout.atListener(listener, RoomDimensions(), stereo = false)
        assertEquals(1, mono.size)
        assertFalse(mono.single().stereoLeft)
        assertTrue(mono.single().y > listener.y)
        val stereo = RoomSpeakerLayout.atListener(listener, RoomDimensions(), stereo = true)
        assertEquals(2, stereo.size)
        assertTrue(stereo.first().stereoLeft)
        assertTrue(stereo.last().stereoRight)
        assertTrue(stereo.first().x < stereo.last().x)
        val json = org.json.JSONArray().put(stereo.first().json()).put(stereo.last().json()).toString()
        assertEquals(stereo, RoomSpeakerLayouts.decode(json))
    }
}
