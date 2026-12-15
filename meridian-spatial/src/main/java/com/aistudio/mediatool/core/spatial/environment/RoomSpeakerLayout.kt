package com.aistudio.mediatool.core.spatial.environment

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

internal data class RoomSpeakerAcousticProfile(
    val directivityWeight: Float,
    val radiusM: Float,
    val stereoForwardM: Float,
    val stereoHalfSpanM: Float,
) {
    companion object {
        val DEFAULT_CUSTOM = RoomSpeakerAcousticProfile(
            directivityWeight = 0.50f,
            radiusM = 0.25f,
            stereoForwardM = 1.50f,
            stereoHalfSpanM = 0.90f,
        )

        fun forRoom(roomId: String?, totalSpeakerCount: Int = 1): RoomSpeakerAcousticProfile {
            val base = when (roomId) {
                "env_mastering_studio" -> RoomSpeakerAcousticProfile(
                    directivityWeight = 0.60f,
                    radiusM = 0.15f,
                    stereoForwardM = 1.25f,
                    stereoHalfSpanM = 0.75f,
                )
                "env_living_room" -> RoomSpeakerAcousticProfile(
                    directivityWeight = 0.50f,
                    radiusM = 0.25f,
                    stereoForwardM = 1.50f,
                    stereoHalfSpanM = 0.90f,
                )
                "env_recital_hall" -> RoomSpeakerAcousticProfile(
                    directivityWeight = 0.40f,
                    radiusM = 0.35f,
                    stereoForwardM = 1.80f,
                    stereoHalfSpanM = 1.05f,
                )
                "env_concert_hall" -> RoomSpeakerAcousticProfile(
                    directivityWeight = 0.45f,
                    radiusM = 0.45f,
                    stereoForwardM = 2.00f,
                    stereoHalfSpanM = 1.20f,
                )
                "env_open_stage" -> RoomSpeakerAcousticProfile(
                    directivityWeight = 0.55f,
                    radiusM = 0.40f,
                    stereoForwardM = 1.90f,
                    stereoHalfSpanM = 1.15f,
                )
                else -> DEFAULT_CUSTOM
            }
            if (totalSpeakerCount <= 2) return base
            // With 3..6 speakers in one room, slightly tighter cardioid focus and compact source radius
            // keep individual azimuth and elevation cues crisp instead of smearing into overlapping reflections.
            val dirBoost = if (totalSpeakerCount >= 5) 0.10f else 0.05f
            val radiusScale = if (totalSpeakerCount >= 5) 0.72f else 0.85f
            return base.copy(
                directivityWeight = (base.directivityWeight + dirBoost).coerceAtMost(0.65f),
                radiusM = (base.radiusM * radiusScale).coerceAtLeast(0.12f),
            )
        }
    }
}

internal data class RoomSpeakerLayout(
    val x: Float, val y: Float, val z: Float,
    val yaw: Float = 180f, val gain: Float = 1f, val radius: Float = RoomSpeakerAcousticProfile.DEFAULT_CUSTOM.radiusM,
    val direction: Float = RoomSpeakerAcousticProfile.DEFAULT_CUSTOM.directivityWeight,
    val muted: Boolean = false, val solo: Boolean = false,
    val stereoLeft: Boolean = false, val stereoRight: Boolean = false,
    val pitch: Float = 0f, val directivityPower: Float = 1.5f,
    val speakerType: SpeakerType = SpeakerType.FULL_RANGE,
) {
    fun json() = JSONObject()
        .put("x", x.toDouble()).put("y", y.toDouble()).put("z", z.toDouble())
        .put("yaw", yaw.toDouble()).put("gain", gain.toDouble()).put("radius", radius.toDouble())
        .put("direction", direction.toDouble()).put("muted", muted).put("solo", solo)
        .put("left", stereoLeft).put("right", stereoRight)
        .put("pitch", pitch.toDouble()).put("dir_power", directivityPower.toDouble())
        .put("type", speakerType.name)

    fun apply(dev: EnvironmentAudioPlayer.PlacedAudioDevice) = dev.copy(
        x = x, y = y, z = z, yawDeg = yaw, pitchDeg = pitch, gain = gain, radiusM = radius,
        directivityWeight = direction, directivityPower = directivityPower, muted = muted, solo = solo,
        speakerType = speakerType,
    )

    companion object {
        private const val MIN_SPEAKER_SEPARATION_M = 0.42f

        internal fun normalizeYaw(deg: Float): Float = ((deg % 360f) + 540f) % 360f - 180f

        internal fun aimYawToward(
            fromX: Float,
            fromY: Float,
            toX: Float,
            toY: Float,
            fallbackYaw: Float,
        ): Float {
            val dx = toX - fromX
            val dy = toY - fromY
            if (hypot(dx.toDouble(), dy.toDouble()) < 1e-3) return normalizeYaw(fallbackYaw)
            val deg = Math.toDegrees(atan2(dx.toDouble(), dy.toDouble())).toFloat()
            return normalizeYaw(deg)
        }

        private fun isFarEnough(
            x: Float,
            y: Float,
            z: Float,
            existing: List<Triple<Float, Float, Float>>,
            minDistM: Float = MIN_SPEAKER_SEPARATION_M,
        ): Boolean {
            val minSq = minDistM * minDistM
            return existing.none { (ex, ey, ez) ->
                val dx = x - ex
                val dy = y - ey
                val dz = z - ez
                dx * dx + dy * dy + dz * dz < minSq
            }
        }

        /**
         * Keeps exact elevation [z] while nudging laterally around the listener if another speaker
         * already occupies nearly the same 3D coordinate, preserving distinct direction and height.
         */
        internal fun avoidOverlap(
            x: Float,
            y: Float,
            z: Float,
            room: RoomDimensions,
            walls: List<WallObstacle>,
            listener: ListenerPose,
            existing: List<Triple<Float, Float, Float>>,
        ): Triple<Float, Float, Float> {
            val halfX = room.widthX * 0.48f
            val halfY = room.lengthY * 0.48f
            val safeZ = z.coerceIn(0.15f, room.heightZ - 0.15f)
            val baseX = x.coerceIn(-halfX, halfX)
            val baseY = y.coerceIn(-halfY, halfY)
            if (existing.isEmpty() || isFarEnough(baseX, baseY, safeZ, existing)) {
                return Triple(baseX, baseY, safeZ)
            }
            val angle = Math.toRadians(listener.yawDeg.toDouble())
            val frontX = sin(angle).toFloat()
            val frontY = cos(angle).toFloat()
            val rightX = cos(angle).toFloat()
            val rightY = -sin(angle).toFloat()
            // Spread up to 6 speakers cleanly around the listener (front-L/R, side-L/R, rear-L/R, rear-center)
            // while keeping exact elevation [safeZ] intact.
            val smallSide = minOf(room.widthX, room.lengthY)
            val ringDist = minOf(1.45f, smallSide * 0.28f).coerceAtLeast(0.75f)
            val surroundRing = listOf(
                // Relative to listener (side, forward)
                ringDist * 0.85f to ringDist * 0.65f,
                -ringDist * 0.85f to ringDist * 0.65f,
                ringDist to 0f,
                -ringDist to 0f,
                ringDist * 0.85f to -ringDist * 0.70f,
                -ringDist * 0.85f to -ringDist * 0.70f,
                0f to -ringDist,
                0f to ringDist * 1.25f,
            )
            for ((sideStep, fwdStep) in surroundRing) {
                val cx = (listener.x + rightX * sideStep + frontX * fwdStep).coerceIn(-halfX, halfX)
                val cy = (listener.y + rightY * sideStep + frontY * fwdStep).coerceIn(-halfY, halfY)
                if (!isFarEnough(cx, cy, safeZ, existing)) continue
                val blocked = findCollidingWallObstacleSegment(
                    walls = walls,
                    fromX = listener.x, fromY = listener.y, fromZ = listener.z,
                    toX = cx, toY = cy, toZ = safeZ,
                    listenerRadiusM = 0.12f,
                )
                if (blocked == null) return Triple(cx, cy, safeZ)
            }
            // Fallback: pick whichever clear candidate maximizes minimum distance from existing speakers.
            var best = Triple(baseX, baseY, safeZ)
            var bestMinDist = existing.minOf { (ex, ey, ez) ->
                sqrt(((baseX - ex) * (baseX - ex) + (baseY - ey) * (baseY - ey) + (safeZ - ez) * (safeZ - ez)).toDouble())
            }
            for ((sideStep, fwdStep) in surroundRing) {
                val cx = (listener.x + rightX * sideStep + frontX * fwdStep).coerceIn(-halfX, halfX)
                val cy = (listener.y + rightY * sideStep + frontY * fwdStep).coerceIn(-halfY, halfY)
                val blocked = findCollidingWallObstacleSegment(
                    walls = walls,
                    fromX = listener.x, fromY = listener.y, fromZ = listener.z,
                    toX = cx, toY = cy, toZ = safeZ,
                    listenerRadiusM = 0.12f,
                )
                if (blocked != null) continue
                val minD = existing.minOf { (ex, ey, ez) ->
                    sqrt(((cx - ex) * (cx - ex) + (cy - ey) * (cy - ey) + (safeZ - ez) * (safeZ - ez)).toDouble())
                }
                if (minD > bestMinDist) {
                    bestMinDist = minD
                    best = Triple(cx, cy, safeZ)
                }
            }
            return best
        }

        fun atListener(
            listener: ListenerPose,
            room: RoomDimensions,
            walls: List<WallObstacle>,
            stereo: Boolean,
            roomId: String? = null,
            existing: List<Triple<Float, Float, Float>> = emptyList(),
        ): List<RoomSpeakerLayout> {
            val projectedCount = existing.size + (if (stereo) 2 else 1)
            val profile = RoomSpeakerAcousticProfile.forRoom(roomId, totalSpeakerCount = projectedCount)
            val fallbackYaw = normalizeYaw(listener.yawDeg + 180f)
            if (!stereo) {
                val (rawX, rawY, rawZ) = roomPositionInFrontOf(room, walls, listener, monoSpeakerOffsetM(room))
                val (x, y, z) = avoidOverlap(rawX, rawY, rawZ, room, walls, listener, existing)
                val yaw = aimYawToward(x, y, listener.x, listener.y, fallbackYaw)
                return listOf(
                    RoomSpeakerLayout(
                        x = x, y = y, z = z,
                        yaw = yaw,
                        radius = profile.radiusM,
                        direction = profile.directivityWeight,
                    )
                )
            }
            val angle = Math.toRadians(listener.yawDeg.toDouble())
            val frontX = sin(angle).toFloat()
            val frontY = cos(angle).toFloat()
            val rightX = cos(angle).toFloat()
            val rightY = -sin(angle).toFloat()
            val halfX = room.widthX * 0.48f
            val halfY = room.lengthY * 0.48f
            val safeZ = listener.z.coerceIn(0.15f, room.heightZ - 0.15f)
            val smallSide = minOf(room.widthX, room.lengthY)
            val forward = minOf(profile.stereoForwardM, smallSide * 0.28f).coerceAtLeast(0.6f)
            val span = minOf(profile.stereoHalfSpanM, smallSide * 0.20f).coerceAtLeast(0.45f)
            val occupied = existing.toMutableList()
            fun speaker(side: Float, left: Boolean = false, right: Boolean = false): RoomSpeakerLayout {
                val rawX = (listener.x + frontX * forward + rightX * side).coerceIn(-halfX, halfX)
                val rawY = (listener.y + frontY * forward + rightY * side).coerceIn(-halfY, halfY)
                val blocked = findCollidingWallObstacleSegment(
                    walls = walls,
                    fromX = listener.x, fromY = listener.y, fromZ = listener.z,
                    toX = rawX, toY = rawY, toZ = safeZ,
                    listenerRadiusM = 0.12f,
                )
                val (candX, candY) = if (blocked == null) {
                    rawX to rawY
                } else {
                    val sideX = (listener.x + rightX * (side * 0.5f)).coerceIn(-halfX, halfX)
                    val sideY = (listener.y + rightY * (side * 0.5f)).coerceIn(-halfY, halfY)
                    val sideBlocked = findCollidingWallObstacleSegment(
                        walls = walls,
                        fromX = listener.x, fromY = listener.y, fromZ = listener.z,
                        toX = sideX, toY = sideY, toZ = safeZ,
                        listenerRadiusM = 0.12f,
                    )
                    if (sideBlocked == null) sideX to sideY
                    else listener.x.coerceIn(-halfX, halfX) to listener.y.coerceIn(-halfY, halfY)
                }
                val (finalX, finalY, finalZ) = avoidOverlap(candX, candY, safeZ, room, walls, listener, occupied)
                occupied += Triple(finalX, finalY, finalZ)
                val aimedYaw = aimYawToward(finalX, finalY, listener.x, listener.y, fallbackYaw)
                return RoomSpeakerLayout(
                    x = finalX, y = finalY, z = finalZ,
                    yaw = aimedYaw,
                    radius = profile.radiusM,
                    direction = profile.directivityWeight,
                    stereoLeft = left,
                    stereoRight = right,
                )
            }
            return listOf(speaker(-span, left = true), speaker(span, right = true))
        }

        fun from(json: JSONObject): RoomSpeakerLayout {
            fun number(field: String, default: Double, min: Double, max: Double) =
                json.optDouble(field, default).takeIf { it.isFinite() }
                    ?.coerceIn(min, max)?.toFloat() ?: default.toFloat()
            return RoomSpeakerLayout(
                number("x", 0.0, -100.0, 100.0), number("y", 0.0, -100.0, 100.0),
                number("z", 1.4, 0.0, 30.0), number("yaw", 180.0, -180.0, 180.0),
                number("gain", 1.0, 0.0, 1.5), number("radius", RoomSpeakerAcousticProfile.DEFAULT_CUSTOM.radiusM.toDouble(), 0.05, 1.5),
                number("direction", RoomSpeakerAcousticProfile.DEFAULT_CUSTOM.directivityWeight.toDouble(), 0.0, 1.0),
                json.optBoolean("muted"), json.optBoolean("solo"),
                json.optBoolean("left"), json.optBoolean("right"),
                number("pitch", 0.0, -90.0, 90.0),
                number("dir_power", 1.5, 0.5, 8.0),
                SpeakerType.fromName(json.optString("type", null)),
            )
        }
    }
}

internal object RoomSpeakerLayouts {
    const val PREFS_NAME = "music_room_speaker_layout_v1"
    const val WAITING = "waiting_speaker"

    fun prefs(context: Context) = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private data class Library(val context: Context, val revision: Long, val presets: List<SavedEnvironmentPreset>)
    @Volatile private var library: Library? = null

    fun listeningRoom(context: Context, selectedId: String?): SavedEnvironmentPreset? {
        val app = context.applicationContext
        val revision = runCatching { EnvironmentPresetStore.roomRevision(app) }.getOrDefault(Long.MIN_VALUE)
        val presets = library?.takeIf { it.context === app && it.revision == revision }?.presets
            ?: EnvironmentPresetStore.loadPresets(app).also { resolved ->
                if (revision != Long.MIN_VALUE) library = Library(app, revision, resolved)
            }
        return presets.firstOrNull { it.id == selectedId } ?: presets.firstOrNull()
    }

    fun load(context: Context, id: String): List<RoomSpeakerLayout> =
        decode(runCatching { prefs(context).getString(id, null) }.getOrNull())

    internal fun decode(saved: String?): List<RoomSpeakerLayout> = runCatching {
        val value = saved?.takeIf { it.length <= 4096 } ?: return emptyList()
        val array = JSONArray(value)
        List(array.length().coerceAtMost(EnvironmentAudioPlayer.MAX_DEVICES)) { i ->
            RoomSpeakerLayout.from(array.getJSONObject(i))
        }
    }.getOrDefault(emptyList())

    fun save(context: Context, id: String, devices: List<EnvironmentAudioPlayer.PlacedAudioDevice>) {
        val groupEnds = devices.groupBy { it.stereoGroupId }.mapValues { (_, group) ->
            group.sortedBy { it.slotIndex }
        }
        val ordered = devices.sortedBy { it.slotIndex }.flatMap { dev ->
            val group = dev.stereoGroupId?.let { groupEnds[it] }
            when {
                group?.size != 2 -> listOf(dev)
                group.first().id == dev.id -> group
                else -> emptyList()
            }
        }.take(EnvironmentAudioPlayer.MAX_DEVICES)
        val arr = JSONArray()
        for (dev in ordered) {
            val pair = dev.stereoGroupId?.let { groupEnds[it] }?.takeIf { it.size == 2 }
            arr.put(RoomSpeakerLayout(dev.x, dev.y, dev.z, dev.yawDeg, dev.gain, dev.radiusM,
                dev.directivityWeight, dev.muted, dev.solo,
                pair?.first()?.id == dev.id, pair?.last()?.id == dev.id,
                dev.pitchDeg, dev.directivityPower, dev.speakerType).json())
        }
        prefs(context).edit().putString(id, arr.toString()).apply()
    }
}


internal suspend fun EnvironmentAudioPlayer.restoreRoomSpeakers(
    uri: Uri,
    layout: List<RoomSpeakerLayout>,
    listener: ListenerPose,
) {
    var index = 0
    while (index < layout.size) {
        currentCoroutineContext().ensureActive()
        val entry = layout[index]
        val rightLayout = layout.getOrNull(index + 1)
        if (entry.stereoLeft && rightLayout?.stereoRight == true) {
            val (left, right) = addStereoPairAt(uri, "Loa", listener, autoPlay = false).getOrThrow()
            applyQueueSpeaker(left.id, entry)
            applyQueueSpeaker(right.id, rightLayout)
            index += 2
        } else {
            val dev = addDeviceAt(uri, "Loa", entry.x, entry.y, entry.z, yawDeg = entry.yaw).getOrThrow()
            applyQueueSpeaker(dev.id, entry)
            index++
        }
    }
}

internal object RoomListenerPoses {
    const val PREFS_NAME = "music_room_listener_pose_v1"

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    internal fun encode(pose: ListenerPose): String = JSONObject()
        .put("x", pose.x.takeIf(Float::isFinite)?.toDouble() ?: 0.0)
        .put("y", pose.y.takeIf(Float::isFinite)?.toDouble() ?: 0.0)
        .put("z", pose.z.takeIf(Float::isFinite)?.toDouble() ?: 1.65)
        .put("yaw", pose.yawDeg.takeIf(Float::isFinite)?.toDouble() ?: 0.0)
        .put("pitch", pose.pitchDeg.takeIf(Float::isFinite)?.toDouble() ?: 0.0)
        .toString()

    internal fun decode(saved: String?): ListenerPose? = runCatching {
        val raw = saved?.takeIf { it.length <= 512 } ?: return null
        val json = JSONObject(raw)
        val x = json.optDouble("x", Double.NaN).takeIf(Double::isFinite)?.toFloat() ?: return null
        val y = json.optDouble("y", Double.NaN).takeIf(Double::isFinite)?.toFloat() ?: return null
        val z = json.optDouble("z", Double.NaN).takeIf(Double::isFinite)?.toFloat() ?: return null
        val yaw = json.optDouble("yaw", 0.0).takeIf(Double::isFinite)?.toFloat() ?: 0f
        val pitch = json.optDouble("pitch", 0.0).takeIf(Double::isFinite)?.toFloat() ?: 0f
        ListenerPose(x = x, y = y, z = z, yawDeg = yaw, pitchDeg = pitch)
    }.getOrNull()

    fun load(
        context: Context,
        roomId: String,
        room: RoomDimensions,
        walls: List<WallObstacle>,
    ): ListenerPose {
        val saved = decode(runCatching { prefs(context).getString(roomId, null) }.getOrNull())
            ?: return findSafeListenerSpawnPose(room, walls)
        val clamped = saved.clampedTo(room)
        val blocked = findCollidingWallObstacleSegment(
            walls = walls,
            fromX = clamped.x, fromY = clamped.y, fromZ = clamped.z,
            toX = clamped.x, toY = clamped.y, toZ = clamped.z,
            listenerRadiusM = 0.22f,
        )
        return if (blocked != null) findSafeListenerSpawnPose(room, walls) else clamped
    }

    fun save(context: Context, roomId: String, pose: ListenerPose) {
        if (roomId.isBlank()) return
        runCatching { prefs(context).edit().putString(roomId, encode(pose)).apply() }
    }
}
