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
    "photo_ready" to "",
    "photo_found" to "chime_up",
    "photo_alignment_outer" to "",
    "photo_alignment_near" to "",
    "photo_alignment_locked" to "chime_up",
    "photo_countdown" to "",
    "photo_shutter" to "",
    "photo_saved" to "complete",
    "photo_deleted" to "chime_down",
    "photo_cancelled" to "chime_down",
    "photo_error" to "",
    "call_limit_warning" to "",
    "launcher_macro_wait" to "",
    "recorder_started" to "",
    "recorder_paused" to "",
    "recorder_resumed" to "",
    "recorder_stopped" to "",
    "recorder_countdown" to "",
    "vietnamese_key" to "",
    "vietnamese_space" to "",
    "vietnamese_delete" to "",
    "vietnamese_enter" to "",
    "braille_key" to "",
    "braille_capital" to "",
    "braille_space" to "",
    "device_unlocked" to "",
    "action_failed" to "complete",
  )

  fun migrateMuted(prefs: SharedPreferences) {
    if (prefs.getBoolean("pref_semantic_sound_mutes_migrated", false)) return
    if (!prefs.contains(IndividualFeedbackSettings.PREF_MUTED_SOUNDS)) {
      prefs.edit().putBoolean("pref_semantic_sound_mutes_migrated", true).apply()
      return
    }
    val muted = prefs.getStringSet(IndividualFeedbackSettings.PREF_MUTED_SOUNDS, emptySet()).orEmpty().toMutableSet()
    parents.forEach { (event, parent) -> if (parent.isNotEmpty() && parent in muted) muted.add(event) }
    prefs.edit().putStringSet(IndividualFeedbackSettings.PREF_MUTED_SOUNDS, muted)
      .putBoolean("pref_semantic_sound_mutes_migrated", true).apply()
  }
}
