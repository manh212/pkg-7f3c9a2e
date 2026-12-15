package com.aistudio.mediatool.ui.screens

import com.aistudio.mediatool.core.spatial.environment.EnvironmentGestureId
import com.aistudio.mediatool.core.spatial.environment.EnvironmentRoomAction
import com.aistudio.mediatool.core.spatial.environment.ListenerPose

internal enum class RoomMusicMode(val title: String) {
    EDIT("Chế độ chỉnh sửa"),
    PLAYBACK("Chế độ phát nhạc");

    fun toggle(): RoomMusicMode = if (this == EDIT) PLAYBACK else EDIT
}

internal enum class RoomMusicGesture(val command: String? = null) {
    EDIT,
    IGNORE,
    SWITCH,
    TOGGLE_PLAY_PAUSE("toggle_play_pause"),
    SEEK_FORWARD("seek_forward"),
    SEEK_BACK("seek_back"),
    PREVIOUS("previous"),
    NEXT("next");

    companion object {
        fun resolve(
            mode: RoomMusicMode,
            gesture: EnvironmentGestureId,
            onCanvas: Boolean,
            editAction: EnvironmentRoomAction?,
        ): RoomMusicGesture {
            if (gesture == EnvironmentGestureId.TAP_1_3) return SWITCH
            if (onCanvas) {
                when (gesture) {
                    EnvironmentGestureId.TAP_3_1 -> return SWITCH
                    EnvironmentGestureId.TAP_2_1 -> return TOGGLE_PLAY_PAUSE
                    else -> Unit
                }
            }
            if (mode == RoomMusicMode.EDIT) return EDIT
            if (onCanvas) {
                when (gesture) {
                    EnvironmentGestureId.SWIPE_UP -> return SEEK_FORWARD
                    EnvironmentGestureId.SWIPE_DOWN -> return SEEK_BACK
                    EnvironmentGestureId.SWIPE_LEFT -> return PREVIOUS
                    EnvironmentGestureId.SWIPE_RIGHT -> return NEXT
                    else -> Unit
                }
            }
            return if (editAction == EnvironmentRoomAction.EXIT_ENVIRONMENT) EDIT else IGNORE
        }
    }
}

internal fun isRoomMusicTap(gesture: EnvironmentGestureId): Boolean =
    gesture == EnvironmentGestureId.TAP_2_1 || gesture == EnvironmentGestureId.TAP_3_1

internal const val ROOM_MULTI_TAP_WINDOW_MS = 380L

internal fun isRoomMusicTapChord(
    fingers: Int,
    peakConcurrentFingers: Int,
    allStartedOnCanvas: Boolean,
    downSpreadMs: Long,
    durationMs: Long,
    maxTravelSquared: Float,
    travelLimitPx: Float,
): Boolean =
    fingers in 2..3 && peakConcurrentFingers == fingers && allStartedOnCanvas &&
        downSpreadMs in 0L..140L && durationMs in downSpreadMs..340L &&
        maxTravelSquared in 0f..(travelLimitPx * travelLimitPx)

internal fun canJoinRoomTapSeries(
    fingers: Int,
    onCanvas: Boolean,
    nextDownMs: Long,
    pendingFingers: Int,
    pendingOnCanvas: Boolean,
    priorUpMs: Long,
): Boolean =
    fingers == pendingFingers && onCanvas == pendingOnCanvas &&
        nextDownMs - priorUpMs in 0L..ROOM_MULTI_TAP_WINDOW_MS

internal class RoomMusicSession(acceptedGuide: Boolean, private val persistGuideAcceptance: () -> Unit) {
    var needsGuide = !acceptedGuide
        private set
    var mode = RoomMusicMode.EDIT
    var listenerPose: ListenerPose? = null
    var announcedWelcome = false

    fun closeGuide(accept: Boolean) {
        if (!needsGuide) return
        if (accept) persistGuideAcceptance()
        needsGuide = false
    }
}

/** Local feedback is used only for an explicit room transport action. With a
 * current track the compatible MPK owns the pause/intent and its announcement. */
internal fun roomMusicFeedback(
    toggle: Boolean,
    empty: Boolean,
    enabled: Boolean,
    idle: Boolean,
    receiver: Boolean,
    supportsToggle: Boolean,
    receiverAnnouncesEmpty: Boolean,
): String? = when {
    toggle && empty && (!enabled || idle || !receiver || !receiverAnnouncesEmpty) -> "Hãy đặt một loa trước"
    toggle && !enabled -> "Bật 3D để phát trong phòng."
    toggle && idle -> "Chưa chọn bài."
    !receiver || toggle && !supportsToggle -> "Hãy cập nhật Nghe nhạc để dùng cử chỉ phát nhạc."
    else -> null
}
