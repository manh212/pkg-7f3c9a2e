package com.aistudio.mediatool

import android.content.Context
import com.aistudio.mediatool.core.spatial.SoundstageConfig
import com.aistudio.mediatool.core.spatial.SoundstageMode
import com.aistudio.mediatool.core.spatial.SoundstagePreferences

internal val MUSIC_SPATIAL_MODES: List<SoundstageMode> = listOf(
    SoundstageMode.FULL_MIX,
    SoundstageMode.BRIR_ROOM,
    SoundstageMode.ENVIRONMENT_3D,
)

// MediaTool supports an old format that stored BRIR without a mode, as well as legacy
// multi-layer / multi-speaker modes. Meridian Music exposes only the 3 active modes.
internal fun loadSpatialSelection(context: Context): SoundstageConfig {
    val config = SoundstagePreferences.load(context)
    val saved = context.getSharedPreferences("soundstage_3d_prefs", Context.MODE_PRIVATE)
        .getString("mode", null)
    val resolved = when {
        saved == SoundstageMode.FULL_MIX.name && config.mode == SoundstageMode.BRIR_ROOM ->
            config.copy(mode = SoundstageMode.FULL_MIX)
        config.mode !in MUSIC_SPATIAL_MODES ->
            config.copy(mode = SoundstageMode.FULL_MIX)
        else -> config
    }
    return resolved.musicPlaybackAtNormalRate().musicPlaybackWithoutSeparateTone()
}

/** Meridian has one transport at native rate; saved template files remain readable. */
internal fun SoundstageConfig.musicPlaybackAtNormalRate(): SoundstageConfig =
    if (playbackSpeed == 1f && pitchSemitones == 0f) this
    else copy(playbackSpeed = 1f, pitchSemitones = 0f)

internal fun SoundstageConfig.musicPlaybackWithoutSeparateTone(): SoundstageConfig =
    if (bassBoostDb == 0f && trebleBoostDb == 0f) this
    else copy(bassBoostDb = 0f, trebleBoostDb = 0f)
