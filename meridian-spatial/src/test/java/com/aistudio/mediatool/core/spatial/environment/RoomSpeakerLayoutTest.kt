package com.aistudio.mediatool.core.spatial.environment

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.hypot

class RoomSpeakerLayoutTest {
    @Test fun emptyEditorAcceptsChangesWithoutCallingNativeRenderer() {
        assertTrue(EnvironmentMixPolicy.applyToRenderer(true) { error("No renderer") })
        assertFalse(EnvironmentMixPolicy.applyToRenderer(false) { false })
        assertFalse(EnvironmentMixPolicy.applyToRenderer(false) { throw IllegalArgumentException() })
        assertTrue(EnvironmentMixPolicy.applyToRenderer(false) { true })
    }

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

    @Test fun editorPlacesOptimalStereoGeometryWithToeInAndPerRoomProfiles() {
        val listener = ListenerPose(x = 0f, y = 0f, z = 1.5f)
        val stereo = RoomSpeakerLayout.atListener(listener, RoomDimensions(), emptyList(), stereo = true)
        assertEquals(2, stereo.size)
        assertTrue(stereo.first().stereoLeft)
        assertTrue(stereo.last().stereoRight)
        assertEquals(-0.9f, stereo.first().x, 1e-4f)
        assertEquals(0.9f, stereo.last().x, 1e-4f)
        assertEquals(1.5f, stereo.first().y, 1e-4f)
        assertEquals(1.5f, stereo.last().y, 1e-4f)
        assertEquals(listener.z, stereo.first().z, 1e-4f)
        assertEquals(listener.z, stereo.last().z, 1e-4f)
        // Left speaker toes in toward South-East (> 0), right speaker toward South-West (< 0).
        assertTrue("Left speaker should toe in toward listener", stereo.first().yaw in 120f..170f)
        assertTrue("Right speaker should toe in toward listener", stereo.last().yaw in -170f..-120f)
        assertEquals(0.50f, stereo.first().direction, 1e-4f)
        assertEquals(0.25f, stereo.first().radius, 1e-4f)

        val studio = RoomSpeakerAcousticProfile.forRoom("env_mastering_studio")
        assertEquals(0.60f, studio.directivityWeight, 1e-4f)
        assertEquals(0.15f, studio.radiusM, 1e-4f)

        val concert = RoomSpeakerAcousticProfile.forRoom("env_concert_hall")
        assertEquals(0.45f, concert.directivityWeight, 1e-4f)
        assertEquals(0.45f, concert.radiusM, 1e-4f)

        val json = org.json.JSONArray().put(stereo.first().json()).put(stereo.last().json()).toString()
        assertEquals(stereo, RoomSpeakerLayouts.decode(json))
    }

    @Test fun multiSpeakerPlacementSeparatesOverlapWhilePreservingElevation() {
        val listener = ListenerPose(x = 0f, y = 0f, z = 2.1f, yawDeg = 0f)
        val room = RoomDimensions()
        val first = RoomSpeakerLayout.atListener(listener, room, emptyList(), stereo = false, roomId = "env_living_room").single()
        val second = RoomSpeakerLayout.atListener(
            listener = listener,
            room = room,
            walls = emptyList(),
            stereo = false,
            roomId = "env_living_room",
            existing = listOf(Triple(first.x, first.y, first.z)),
        ).single()
        assertEquals(listener.z, first.z, 1e-4f)
        assertEquals(listener.z, second.z, 1e-4f)
        val separation = hypot((second.x - first.x).toDouble(), (second.y - first.y).toDouble())
        assertTrue("Second speaker should separate from first to preserve direction", separation >= 0.42)
    }

    @Test fun sixSpeakersSpreadAroundListenerTightenAcousticsAndScaleHeadroom() {
        val listener = ListenerPose(x = 0f, y = 0f, z = 1.6f, yawDeg = 0f)
        val room = RoomDimensions(widthX = 8f, lengthY = 10f, heightZ = 4f)
        val placed = mutableListOf<RoomSpeakerLayout>()
        repeat(6) {
            val existing = placed.map { Triple(it.x, it.y, it.z) }
            val next = RoomSpeakerLayout.atListener(
                listener = listener,
                room = room,
                walls = emptyList(),
                stereo = false,
                roomId = "env_living_room",
                existing = existing,
            ).single()
            placed += next
        }
        assertEquals(6, placed.size)
        // Every speaker preserves exact listener elevation and stays separated from all others.
        for (i in placed.indices) {
            assertEquals(listener.z, placed[i].z, 1e-4f)
            for (j in i + 1 until placed.size) {
                val dist = hypot((placed[i].x - placed[j].x).toDouble(), (placed[i].y - placed[j].y).toDouble())
                assertTrue("Speakers $i and $j should remain clearly separated", dist >= 0.42)
            }
        }
        // 5th & 6th speakers tighten cardioid directivity and compact source radius for crisp 6-speaker clarity.
        assertTrue(placed[5].direction > placed[0].direction)
        assertTrue(placed[5].direction <= 0.65f)
        assertTrue(placed[5].radius < placed[0].radius)
        // Multi-speaker headroom scales gently (~0.71 at 6 speakers) and pairs with output makeup gain (~1.30x)
        // so loudness stays full without clipping.
        assertEquals(1.0f, EnvironmentMixPolicy.multiSpeakerGainScale(1), 1e-4f)
        assertTrue(EnvironmentMixPolicy.multiSpeakerGainScale(6) in 0.68f..0.74f)
        assertTrue(EnvironmentMixPolicy.multiSpeakerOutputMakeup(6) in 1.25f..1.35f)
        val probe = floatArrayOf(0.5f, -0.5f, 1.0f, -1.0f)
        EnvironmentMixPolicy.applyOutputGainWithSoftCeiling(probe, 1.3f)
        assertEquals(0.65f, probe[0], 1e-4f)
        assertTrue(probe[2] in 0.92f..0.995f)
        assertTrue(probe[3] in -0.995f..-0.92f)
    }

    @Test fun speakerPitchDirectivityPowerAndRoomMaterialOverridesRoundTrip() {
        val spk = RoomSpeakerLayout(
            x = -1f, y = 1.5f, z = 2.4f, yaw = 160f, gain = 1.1f,
            radius = 0.2f, direction = 0.55f, pitch = -30f, directivityPower = 3.5f,
        )
        assertEquals(spk, RoomSpeakerLayout.from(spk.json()))

        val preset = SavedEnvironmentPreset(
            id = "env_test_mat",
            name = "Phòng thử",
            defaultMaterial = AcousticMaterialPreset.WOOD,
            absorptionLowOverride = 0.45f,
            absorptionMidOverride = 0.60f,
            absorptionHighOverride = 0.75f,
            scatteringOverride = 0.30f,
            transmissionLowOverride = 0.20f,
            transmissionMidOverride = 0.10f,
            transmissionHighOverride = 0.05f,
        )
        val restored = SavedEnvironmentPreset.fromJsonObject(preset.toJsonObject())
        assertEquals(0.45f, restored.absorptionLowOverride!!, 1e-4f)
        assertEquals(0.60f, restored.absorptionMidOverride!!, 1e-4f)
        assertEquals(0.75f, restored.absorptionHighOverride!!, 1e-4f)
        assertEquals(0.30f, restored.scatteringOverride!!, 1e-4f)
        val cfg = restored.toEnvironmentConfig()
        assertEquals(0.45f, cfg.surfaces.floor.absorptionLow, 1e-4f)
        assertEquals(0.30f, cfg.surfaces.frontWall.scattering, 1e-4f)
    }

    @Test fun speakerTypesPersistAndShapeFrequencyBandsDistinctly() {
        val horn = RoomSpeakerLayout(
            x = 0f, y = 2f, z = 1.5f, speakerType = SpeakerType.HORN,
        )
        assertEquals(SpeakerType.HORN, RoomSpeakerLayout.from(horn.json()).speakerType)
        assertEquals(13, SpeakerType.entries.size)

        fun sineRmsAfter(type: SpeakerType, freqHz: Double): Double {
            val proc = SpeakerToneProcessor(48000f).apply { configure(type) }
            val n = 4800
            val buf = FloatArray(n) { i -> kotlin.math.sin(2.0 * Math.PI * freqHz * i / 48000.0).toFloat() }
            proc.process(buf, 0, n)
            var sumSq = 0.0
            for (i in 1200 until n) sumSq += buf[i] * buf[i]
            return kotlin.math.sqrt(sumSq / (n - 1200))
        }

        // Subwoofer strongly passes 60 Hz bass and rejects 5000 Hz treble.
        val subBass = sineRmsAfter(SpeakerType.SUBWOOFER, 60.0)
        val subTreble = sineRmsAfter(SpeakerType.SUBWOOFER, 5000.0)
        assertTrue("Subwoofer should pass bass ($subBass) and reject treble ($subTreble)", subBass > 0.5 && subTreble < 0.02)

        // Super-Tweeter strongly passes 6000 Hz treble and rejects 80 Hz bass.
        val twBass = sineRmsAfter(SpeakerType.SUPER_TWEETER, 80.0)
        val twTreble = sineRmsAfter(SpeakerType.SUPER_TWEETER, 6000.0)
        assertTrue("Super-Tweeter should pass treble ($twTreble) and reject bass ($twBass)", twTreble > 0.5 && twBass < 0.02)
    }

    @Test fun stereoPlacementAvoidsCrossingWallObstacleAndRoundTripsListenerPose() {
        val listener = ListenerPose(x = 0f, y = 0f, z = 1.5f)
        val wall = WallObstacle(id = "divider", centerY = 0.5f, thickness = 0.1f)
        val blocked = RoomSpeakerLayout.atListener(listener, RoomDimensions(), listOf(wall), stereo = true)
        assertEquals(2, blocked.size)
        blocked.forEach { speaker ->
            assertTrue("Stereo speaker must stay on listener side of wall", speaker.y < wall.centerY)
        }

        val pose = ListenerPose(x = 1.25f, y = -0.8f, z = 1.6f, yawDeg = 45f, pitchDeg = -10f)
        val decoded = RoomListenerPoses.decode(RoomListenerPoses.encode(pose))
        assertEquals(pose, decoded)
        assertEquals(null, RoomListenerPoses.decode(null))
        assertEquals(null, RoomListenerPoses.decode("not-json"))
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
