package com.google.android.accessibility.talkback.soundthemes

import com.google.android.accessibility.talkback.R

object OriginalFeatureSounds {
  fun preserveDefault(key: String): Boolean = key.startsWith("photo_") || key.startsWith("asst_")

  enum class PhotoCue(val key: String, val eventResId: Int, val originalResId: Int, val rate: Float = 1f) {
    READY("photo_ready", R.raw.photo_ready, R.raw.lib_new_window_state),
    FOUND("photo_found", R.raw.photo_found, R.raw.chime_up),
    OUTER("photo_alignment_outer", R.raw.photo_alignment_outer, R.raw.lib_new_tick, 0.85f),
    NEAR("photo_alignment_near", R.raw.photo_alignment_near, R.raw.lib_new_tick, 1.12f),
    LOCKED("photo_alignment_locked", R.raw.photo_alignment_locked, R.raw.chime_up, 1.18f),
    COUNT_THREE("photo_countdown", R.raw.photo_countdown, R.raw.lib_new_tick, 0.95f),
    COUNT_TWO("photo_countdown", R.raw.photo_countdown, R.raw.lib_new_tick, 1.08f),
    COUNT_ONE("photo_countdown", R.raw.photo_countdown, R.raw.lib_new_tick, 1.22f),
    SHUTTER("photo_shutter", R.raw.photo_shutter, R.raw.lib_new_camera_click),
    SAVED("photo_saved", R.raw.photo_saved, R.raw.complete),
    DELETED("photo_deleted", R.raw.photo_deleted, R.raw.chime_down),
    CANCELLED("photo_cancelled", R.raw.photo_cancelled, R.raw.chime_down, 0.95f),
    ERROR("photo_error", R.raw.photo_error, R.raw.lib_new_cancel),
  }

  fun originalResource(key: String): Int? =
    PhotoCue.entries.firstOrNull { it.key == key }?.originalResId
}
