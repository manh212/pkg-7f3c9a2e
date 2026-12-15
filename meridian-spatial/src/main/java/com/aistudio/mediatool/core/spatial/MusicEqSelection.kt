package com.aistudio.mediatool.core.spatial

/** The switch controls the two EQ paths only; tone and playback settings stay independent. */
internal const val MUSIC_EQ_UI_PREFS = "music_eq_ui"
internal const val MUSIC_EQ_LAST_PROFILE = "last_profile"
internal const val MUSIC_EQ_GRAPHIC = "GRAPHIC"

internal fun SoundstageConfig.musicEqProfile(): String? =
    if (graphicEqEnabled) MUSIC_EQ_GRAPHIC
    else headphoneEqPreset.takeUnless { it == HeadphoneEqPreset.OFF }?.name

internal fun SoundstageConfig.withMusicEqProfile(profile: String?): SoundstageConfig {
    val preset = HeadphoneEqPreset.entries.firstOrNull { it.name == profile }
        ?.takeUnless { it == HeadphoneEqPreset.CUSTOM_AUTOEQ && customEqPath.isNullOrBlank() }
    return when {
        profile == null -> copy(graphicEqEnabled = false, headphoneEqPreset = HeadphoneEqPreset.OFF)
        preset != null && preset != HeadphoneEqPreset.OFF ->
            copy(graphicEqEnabled = false, headphoneEqPreset = preset)
        else -> copy(graphicEqEnabled = true, headphoneEqPreset = HeadphoneEqPreset.OFF)
    }
}
