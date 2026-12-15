package com.aistudio.mediatool.core.spatial.environment

internal class RoomQueueTransport {
    var requested = false
        private set
    private var open = true
    private var audioTrackRetried = false

    fun play() { if (open) requested = true }
    fun pause() { requested = false }
    fun close() { pause(); open = false }

    fun recoverAudioTrack(active: Boolean): Boolean {
        if (!open || !active || !requested || audioTrackRetried) return false
        audioTrackRetried = true
        return true
    }
}
