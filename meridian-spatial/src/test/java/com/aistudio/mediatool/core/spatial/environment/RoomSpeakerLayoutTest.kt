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
        val wall = WallObstacle(id = "divider", centerY = 0.5f)
        val stereo = RoomSpeakerLayout.atListener(listener, RoomDimensions(), listOf(wall), stereo = true)
        assertEquals(2, stereo.size)
        assertTrue(stereo.first().stereoLeft)
        assertTrue(stereo.last().stereoRight)
        assertEquals(-1f, stereo.first().x, 1e-4f)
        assertEquals(1f, stereo.last().x, 1e-4f)
        stereo.forEach {
            assertEquals(1.5f, it.y, 1e-4f)
            assertEquals(listener.z, it.z, 1e-4f)
            assertEquals(-180f, it.yaw, 1e-4f)
        }
        val json = org.json.JSONArray().put(stereo.first().json()).put(stereo.last().json()).toString()
        assertEquals(stereo, RoomSpeakerLayouts.decode(json))
    }

    @Test fun newMonoUsesOriginalOrientationAndClampsAllRoomBoundaries() {
        val room = RoomDimensions()
        val east = ListenerPose(x = 0f, y = 0f, z = 1.65f, yawDeg = 90f)
        val clear = RoomSpeakerLayout.atListener(east, room, emptyList(), stereo = false).single()
        assertEquals(0.9f, clear.x, 1e-4f)
        assertEquals(0f, clear.y, 1e-4f)
        assertEquals(east.z, clear.z, 1e-4f)
        assertEquals(-90f, clear.yaw, 1e-4f)
        assertFalse(clear.stereoLeft || clear.stereoRight)

        val nearEdge = east.copy(x = 2.7f, y = 3.7f, z = 3.15f, yawDeg = 45f)
        val edge = RoomSpeakerLayout.atListener(nearEdge, room, emptyList(), stereo = false).single()
        assertEquals(2.88f, edge.x, 1e-4f)
        assertEquals(3.84f, edge.y, 1e-4f)
        assertEquals(3.05f, edge.z, 1e-4f)

        val low = east.copy(z = 0f)
        assertEquals(0.15f, RoomSpeakerLayout.atListener(low, room, emptyList(), stereo = false).single().z, 1e-4f)
    }

    @Test fun newMonoStopsAtListenerWhenThinWallBlocksThePlacementPath() {
        val room = RoomDimensions()
        val listener = ListenerPose(x = 0.2f, y = 0f, z = 1.65f, yawDeg = 0f)
        val wall = WallObstacle(id = "thin", centerY = 0.5f, thickness = 0.1f)
        val blocked = RoomSpeakerLayout.atListener(listener, room, listOf(wall), stereo = false).single()
        assertEquals(listener.x, blocked.x, 1e-4f)
        assertEquals(listener.y, blocked.y, 1e-4f)
        assertEquals(listener.z, blocked.z, 1e-4f)

        val lowWall = wall.copy(centerZ = 0.5f, height = 1f)
        val clear = RoomSpeakerLayout.atListener(listener, room, listOf(lowWall), stereo = false).single()
        assertEquals(0.9f, clear.y, 1e-4f)

        val saved = clear.copy(x = -0.4f, z = 1.25f, gain = 1.2f, radius = 0.45f, direction = 0.6f, solo = true)
        val json = org.json.JSONArray().put(saved.json()).toString()
        assertEquals(listOf(saved), RoomSpeakerLayouts.decode(json))
    }
}
