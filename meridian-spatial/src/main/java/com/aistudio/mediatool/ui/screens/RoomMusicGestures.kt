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
            if (gesture == EnvironmentGestureId.TAP_1_2) return if (onCanvas) SWITCH else IGNORE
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

internal fun roomRebindChoices(isMusicRoom: Boolean): List<EnvironmentGestureId> =
    EnvironmentGestureId.assignableEntries.filterNot { isMusicRoom && it == EnvironmentGestureId.TAP_1_2 }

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
