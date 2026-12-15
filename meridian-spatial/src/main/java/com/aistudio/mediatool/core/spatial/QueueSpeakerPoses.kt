package com.aistudio.mediatool.core.spatial

internal object QueueSpeakerPoses {
    val defaults = listOf(SpeakerPositionPreset.LEFT.toPose(), SpeakerPositionPreset.RIGHT.toPose())
    fun encode(poses: List<LayerSpatialPose>): String = poses.take(6).joinToString(";") {
        val p = it.normalized()
        listOf(p.widthPercent, p.elevationDeg, p.azimuthDeg, p.distanceM, p.gainDb, p.reverbSend,
            if (p.muted) 1f else 0f, if (p.solo) 1f else 0f, if (p.loop) 1f else 0f).joinToString(",")
    }
    fun decode(value: String?): List<LayerSpatialPose> {
        val parsed = value?.takeIf { it.length <= 1024 }?.split(';')?.take(6)?.mapNotNull { item ->
            val p = item.split(',').map { it.toFloatOrNull()?.takeIf(Float::isFinite) }
            if (p.size != 9 || p.any { it == null }) null else {
                val f = p.filterNotNull()
                LayerSpatialPose(f[0], f[1], f[2], f[3], f[4], f[6] == 1f,
                    f[7] == 1f, f[5], f[8] == 1f).normalized()
            }
        }
        return parsed?.takeIf { it.isNotEmpty() } ?: defaults
    }
}

/** A structural change that requires reopening the decoder, not pausing every EQ slider tick. */
internal fun SoundstageConfig.queueSessionKey(): List<Any?> =
    if (!enabled) listOf(false) else listOf(
        true, mode,
        selectedBrirRoomId.takeIf { mode == SoundstageMode.BRIR_ROOM },
        brirPreset.takeIf { mode == SoundstageMode.BRIR_ROOM },
        customBrirPath.takeIf { mode == SoundstageMode.BRIR_ROOM },
        selectedEnvironmentPresetId.takeIf { mode == SoundstageMode.ENVIRONMENT_3D },
        customSofaPath.takeIf { mode != SoundstageMode.BRIR_ROOM },
    )
