package com.aistudio.mediatool.core.spatial

internal class SpatialTrackStartup {
    private var queuedAudio = false

    fun submitted(samples: Int) { if (samples > 0) queuedAudio = true }

    fun takeFlush(): Boolean = queuedAudio.also { queuedAudio = false }

    companion object {
        fun initialFrame(requestedFrame: Long, elapsedMs: Long, sampleRate: Int, frames: Long): Long =
            (if (requestedFrame >= 0L) requestedFrame else elapsedMs * sampleRate / 1_000L)
                .coerceIn(0L, (frames - 1L).coerceAtLeast(0L))

        fun requiresPlaybackParams(speed: Float, pitchSemitones: Float, alreadyCustomized: Boolean): Boolean =
            alreadyCustomized || speed != 1f || pitchSemitones != 0f
    }
}
