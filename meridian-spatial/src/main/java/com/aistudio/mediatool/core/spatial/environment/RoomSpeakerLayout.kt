package com.aistudio.mediatool.core.spatial.environment

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.cos
import kotlin.math.sin

internal data class RoomSpeakerLayout(
    val x: Float, val y: Float, val z: Float,
    val yaw: Float = 180f, val gain: Float = 1f, val radius: Float = 0.25f,
    val direction: Float = 0f, val muted: Boolean = false, val solo: Boolean = false,
    val stereoLeft: Boolean = false, val stereoRight: Boolean = false,
) {
    fun json() = JSONObject()
        .put("x", x.toDouble()).put("y", y.toDouble()).put("z", z.toDouble())
        .put("yaw", yaw.toDouble()).put("gain", gain.toDouble()).put("radius", radius.toDouble())
        .put("direction", direction.toDouble()).put("muted", muted).put("solo", solo)
        .put("left", stereoLeft).put("right", stereoRight)

    fun apply(dev: EnvironmentAudioPlayer.PlacedAudioDevice) = dev.copy(
        x = x, y = y, z = z, yawDeg = yaw, gain = gain, radiusM = radius,
        directivityWeight = direction, muted = muted, solo = solo,
    )

    companion object {
        fun atListener(
            listener: ListenerPose,
            room: RoomDimensions,
            walls: List<WallObstacle>,
            stereo: Boolean,
        ): List<RoomSpeakerLayout> {
            val yaw = ((listener.yawDeg + 180f) + 540f) % 360f - 180f
            if (!stereo) {
                val (x, y, z) = roomPositionInFrontOf(room, walls, listener, monoSpeakerOffsetM(room))
                return listOf(RoomSpeakerLayout(x, y, z, yaw = yaw))
            }
            val angle = Math.toRadians(listener.yawDeg.toDouble())
            val frontX = sin(angle).toFloat()
            val frontY = cos(angle).toFloat()
            val rightX = cos(angle).toFloat()
            val rightY = -sin(angle).toFloat()
            val smallSide = minOf(room.widthX, room.lengthY)
            val forward = minOf(1.5f, smallSide * 0.28f).coerceAtLeast(0.6f)
            fun speaker(side: Float, left: Boolean = false, right: Boolean = false) = RoomSpeakerLayout(
                listener.x + frontX * forward + rightX * side, listener.y + frontY * forward + rightY * side,
                listener.z, yaw = yaw, stereoLeft = left, stereoRight = right,
            )
            val span = minOf(1.0f, smallSide * 0.20f).coerceAtLeast(0.45f)
            return listOf(speaker(-span, left = true), speaker(span, right = true))
        }

        fun from(json: JSONObject): RoomSpeakerLayout {
            fun number(field: String, default: Double, min: Double, max: Double) =
                json.optDouble(field, default).takeIf { it.isFinite() }
                    ?.coerceIn(min, max)?.toFloat() ?: default.toFloat()
            return RoomSpeakerLayout(
                number("x", 0.0, -100.0, 100.0), number("y", 0.0, -100.0, 100.0),
                number("z", 1.4, 0.0, 30.0), number("yaw", 180.0, -180.0, 180.0),
                number("gain", 1.0, 0.0, 1.5), number("radius", 0.25, 0.05, 1.5),
                number("direction", 0.0, 0.0, 1.0), json.optBoolean("muted"), json.optBoolean("solo"),
                json.optBoolean("left"), json.optBoolean("right"),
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
                pair?.first()?.id == dev.id, pair?.last()?.id == dev.id).json())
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
