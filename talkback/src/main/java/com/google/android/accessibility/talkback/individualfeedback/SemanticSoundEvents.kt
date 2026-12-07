package com.google.android.accessibility.talkback.individualfeedback

import android.content.SharedPreferences

object SemanticSoundEvents {
  val parents: Map<String, String> = linkedMapOf(
    "dictation_start" to "chime_up",
    "dictation_end" to "chime_down",
    "notification_before" to "chime_down",
    "countdown_finished" to "clock_announcement",
    "stopwatch_started" to "chime_up",
    "stopwatch_stopped" to "chime_down",
    "stopwatch_milestone" to "chime_up",
    "reader_paused" to "chime_down",
    "reader_resumed" to "chime_up",
    "touch_passthrough_on" to "chime_up",
    "touch_passthrough_off" to "chime_down",
    "keyboard_passthrough_on" to "chime_up",
    "keyboard_passthrough_off" to "chime_down",
    "navigation_boundary" to "complete",
    "photo_ready" to "window_state",
    "photo_found" to "chime_up",
    "photo_alignment_outer" to "tick",
    "photo_alignment_near" to "tick",
    "photo_alignment_locked" to "chime_up",
    "photo_countdown" to "tick",
    "photo_shutter" to "tick",
    "photo_saved" to "complete",
    "photo_deleted" to "chime_down",
    "photo_cancelled" to "chime_down",
    "photo_error" to "tick",
    "call_limit_warning" to "tick",
    "launcher_macro_wait" to "loading",
    "recorder_started" to "tick",
    "recorder_paused" to "tick",
    "recorder_resumed" to "tick",
    "recorder_stopped" to "tick",
    "recorder_countdown" to "tick",
    "vietnamese_key" to "tick",
    "vietnamese_space" to "tick",
    "vietnamese_delete" to "tick",
    "vietnamese_enter" to "tick",
    "braille_key" to "tick",
    "braille_capital" to "tick",
    "braille_space" to "tick",
    "device_unlocked" to "volume_beep",
    "action_failed" to "complete",
  )

  fun migrateMuted(prefs: SharedPreferences) {
    if (prefs.getBoolean("pref_semantic_sound_mutes_migrated", false)) return
    if (!prefs.contains(IndividualFeedbackSettings.PREF_MUTED_SOUNDS)) {
      prefs.edit().putBoolean("pref_semantic_sound_mutes_migrated", true).apply()
      return
    }
    val muted = prefs.getStringSet(IndividualFeedbackSettings.PREF_MUTED_SOUNDS, emptySet()).orEmpty().toMutableSet()
    parents.forEach { (event, parent) -> if (parent in muted) muted.add(event) }
    prefs.edit().putStringSet(IndividualFeedbackSettings.PREF_MUTED_SOUNDS, muted)
      .putBoolean("pref_semantic_sound_mutes_migrated", true).apply()
  }
}
