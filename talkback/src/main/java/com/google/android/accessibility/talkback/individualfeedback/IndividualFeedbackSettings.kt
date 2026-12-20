/*
 * Copyright 2026 Meridian contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License"); you may not
 * use this file except in compliance with the License. You may obtain a copy of
 * the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS, WITHOUT
 * WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied. See the
 * License for the specific language governing permissions and limitations under
 * the License.
 */

package com.google.android.accessibility.talkback.individualfeedback

import android.content.SharedPreferences
import com.google.android.accessibility.talkback.R

/**
 * One sound or vibration the user can turn off on its own. [resourceNames] are resource entry names
 * rather than IDs, because IDs change between builds. An item can cover more than one
 * resource, like the eight radial menu notes.
 */
data class FeedbackItem(val key: String, val title: Int, val resourceNames: List<String>) {
  constructor(key: String, title: Int) : this(key, title, listOf(key))
}

/**
 * Settings for turning single sounds and vibrations off while sound feedback and vibration feedback
 * stay on. Everything is on by default, and only the items the user turned off are stored.
 */
object IndividualFeedbackSettings {
  const val PREF_MUTED_SOUNDS = "pref_individual_muted_sounds"
  const val PREF_MUTED_VIBRATIONS = "pref_individual_muted_vibrations"

  val SOUNDS =
    listOf(
      FeedbackItem("focus", R.string.individual_sound_focus),
      FeedbackItem(
        "focus_actionable",
        R.string.individual_sound_focus_actionable,
        listOf("lib_new_focus1", "focus_actionable")),
      FeedbackItem("view_entered", R.string.individual_sound_view_entered),
      FeedbackItem("tick", R.string.individual_sound_tick),
      FeedbackItem("long_clicked", R.string.individual_sound_long_clicked),
      FeedbackItem("scroll_tone", R.string.individual_sound_scroll_tone),
      FeedbackItem("chime_up", R.string.individual_sound_chime_up, listOf("lib_new_focus4", "chime_up")),
      FeedbackItem("chime_down", R.string.individual_sound_chime_down, listOf("lib_new_focus0", "chime_down")),
      FeedbackItem("asst_wake_warm", R.string.individual_sound_assistant_wake_warm),
      FeedbackItem("asst_wake_quick", R.string.individual_sound_assistant_wake_quick),
      FeedbackItem("asst_listen_start", R.string.individual_sound_assistant_listen_start),
      FeedbackItem("asst_listen_end", R.string.individual_sound_assistant_listen_end),
      FeedbackItem("asst_action_exec", R.string.individual_sound_assistant_processing),
      FeedbackItem("asst_success", R.string.individual_sound_assistant_success),
      FeedbackItem("asst_error", R.string.individual_sound_assistant_error),
      FeedbackItem("asst_cancel", R.string.individual_sound_assistant_cancel),
      FeedbackItem("asst_ai_wake", R.string.individual_sound_assistant_ai_wake),
      FeedbackItem("asst_ai_thinking", R.string.individual_sound_assistant_ai_thinking),
      FeedbackItem("asst_ai_step", R.string.individual_sound_assistant_ai_step),
      FeedbackItem("asst_ai_done", R.string.individual_sound_assistant_ai_done),
      FeedbackItem("asst_ai_error", R.string.individual_sound_assistant_ai_error),
      FeedbackItem("complete", R.string.individual_sound_complete),
      FeedbackItem("window_state", R.string.individual_sound_window_state),
      FeedbackItem("clock_announcement", R.string.individual_sound_clock_announcement, listOf("clock_announcement", "lib_new_clock")),
      FeedbackItem("next_reading_control", R.string.individual_sound_next_reading_control),
      FeedbackItem(
        "previous_reading_control",
        R.string.individual_sound_previous_reading_control,
      ),
      FeedbackItem("edge_gesture_bottom", R.string.individual_sound_edge_gesture_bottom),
      FeedbackItem("edge_gesture_middle", R.string.individual_sound_edge_gesture_middle),
      FeedbackItem("edge_gesture_top", R.string.individual_sound_edge_gesture_top),
      FeedbackItem("insertion_point_moved", R.string.individual_sound_insertion_point_moved),
      FeedbackItem("column_wrap", R.string.individual_sound_column_wrap),
      FeedbackItem("column_wrap_back", R.string.individual_sound_column_wrap_back),
      FeedbackItem("typo", R.string.individual_sound_typo),
      FeedbackItem("hyperlink", R.string.individual_sound_hyperlink),
      FeedbackItem("formatting", R.string.individual_sound_formatting),
      FeedbackItem("screen_off", R.string.individual_sound_screen_off),
      FeedbackItem("screen_on", R.string.individual_sound_screen_on),
      FeedbackItem("loading", R.string.individual_sound_loading),
      FeedbackItem("browse_mode_on_v4_2", R.string.individual_sound_browse_mode_on),
      FeedbackItem("browse_mode_off_v4_2", R.string.individual_sound_browse_mode_off),
      FeedbackItem(
        "radial_menu",
        R.string.individual_sound_radial_menu,
        (1..8).map { "radial_menu_$it" },
      ),
      FeedbackItem("control_button", R.string.individual_sound_control_button),
      FeedbackItem("control_checkbox", R.string.individual_sound_control_checkbox),
      FeedbackItem("control_radio_button", R.string.individual_sound_control_radio_button),
      FeedbackItem("control_edit_text", R.string.individual_sound_control_edit_text),
      FeedbackItem("control_combo_box", R.string.individual_sound_control_combo_box),
      FeedbackItem("control_slider", R.string.individual_sound_control_slider),
      FeedbackItem("control_link", R.string.individual_sound_control_link),
      FeedbackItem("control_image", R.string.individual_sound_control_image),
      FeedbackItem("control_clock", R.string.individual_sound_control_clock),
      FeedbackItem("control_tab", R.string.individual_sound_control_tab),
      FeedbackItem("control_menu_item", R.string.individual_sound_control_menu_item),
      FeedbackItem("control_list_item", R.string.individual_sound_control_list_item),
      FeedbackItem("control_tree_item", R.string.individual_sound_control_tree_item),
      FeedbackItem("dictation_start", R.string.individual_sound_dictation_start),
      FeedbackItem("dictation_end", R.string.individual_sound_dictation_end),
      FeedbackItem("notification_before", R.string.individual_sound_notification_before),
      FeedbackItem("countdown_finished", R.string.individual_sound_countdown_finished),
      FeedbackItem("stopwatch_started", R.string.individual_sound_stopwatch_started),
      FeedbackItem("stopwatch_stopped", R.string.individual_sound_stopwatch_stopped),
      FeedbackItem("stopwatch_milestone", R.string.individual_sound_stopwatch_milestone),
      FeedbackItem("reader_paused", R.string.individual_sound_reader_paused),
      FeedbackItem("reader_resumed", R.string.individual_sound_reader_resumed),
      FeedbackItem("touch_passthrough_on", R.string.individual_sound_touch_passthrough_on),
      FeedbackItem("touch_passthrough_off", R.string.individual_sound_touch_passthrough_off),
      FeedbackItem("keyboard_passthrough_on", R.string.individual_sound_keyboard_passthrough_on),
      FeedbackItem("keyboard_passthrough_off", R.string.individual_sound_keyboard_passthrough_off),
      FeedbackItem("navigation_boundary", R.string.individual_sound_navigation_boundary),
      FeedbackItem("photo_ready", R.string.individual_sound_photo_ready),
      FeedbackItem("photo_found", R.string.individual_sound_photo_found),
      FeedbackItem("photo_alignment_outer", R.string.individual_sound_photo_alignment_outer),
      FeedbackItem("photo_alignment_near", R.string.individual_sound_photo_alignment_near),
      FeedbackItem("photo_alignment_locked", R.string.individual_sound_photo_alignment_locked),
      FeedbackItem("photo_countdown", R.string.individual_sound_photo_countdown),
      FeedbackItem("photo_shutter", R.string.individual_sound_photo_shutter),
      FeedbackItem("photo_saved", R.string.individual_sound_photo_saved),
      FeedbackItem("photo_deleted", R.string.individual_sound_photo_deleted),
      FeedbackItem("photo_cancelled", R.string.individual_sound_photo_cancelled),
      FeedbackItem("photo_error", R.string.individual_sound_photo_error),
      FeedbackItem("call_limit_warning", R.string.individual_sound_call_limit_warning),
      FeedbackItem("launcher_macro_wait", R.string.individual_sound_launcher_macro_wait),
      FeedbackItem("recorder_started", R.string.individual_sound_recorder_started),
      FeedbackItem("recorder_paused", R.string.individual_sound_recorder_paused),
      FeedbackItem("recorder_resumed", R.string.individual_sound_recorder_resumed),
      FeedbackItem("recorder_stopped", R.string.individual_sound_recorder_stopped),
      FeedbackItem("recorder_countdown", R.string.individual_sound_recorder_countdown),
      FeedbackItem("vietnamese_key", R.string.individual_sound_vietnamese_key),
      FeedbackItem("vietnamese_space", R.string.individual_sound_vietnamese_space),
      FeedbackItem("vietnamese_delete", R.string.individual_sound_vietnamese_delete),
      FeedbackItem("vietnamese_enter", R.string.individual_sound_vietnamese_enter),
      FeedbackItem("braille_key", R.string.individual_sound_braille_key),
      FeedbackItem("braille_capital", R.string.individual_sound_braille_capital),
      FeedbackItem("braille_space", R.string.individual_sound_braille_space),
      FeedbackItem("device_unlocked", R.string.individual_sound_device_unlocked),
      FeedbackItem("action_failed", R.string.individual_sound_action_failed),
    )

  /**
   * The taps of an edge gesture sliding back. The switch once also turned off the clicks of the
   * stages, which now have switches of their own.
   */
  val EDGE_GESTURE_VIBRATIONS =
    FeedbackItem(
      "edge_gesture_pattern",
      R.string.individual_vibration_edge_gesture_back,
      listOf("edge_swipe_back_pattern", "edge_swipe_cancel_pattern"),
    )

  /** The vibrations of the edge gesture sounds, which watches leave out. */
  val EDGE_GESTURE_SOUND_VIBRATIONS =
    listOf(
      FeedbackItem("edge_gesture_bottom_pattern", R.string.individual_sound_edge_gesture_bottom),
      FeedbackItem("edge_gesture_middle_pattern", R.string.individual_sound_edge_gesture_middle),
      FeedbackItem("edge_gesture_top_pattern", R.string.individual_sound_edge_gesture_top),
    )

  /**
   * One switch for each sound's vibration, in the same order and with the same titles as the
   * sounds, and one for announcements.
   */
  val VIBRATIONS =
    listOf(
      FeedbackItem("view_hovered_pattern", R.string.individual_vibration_focus),
      FeedbackItem("view_actionable_pattern", R.string.individual_vibration_focus_actionable),
      FeedbackItem("view_entered_pattern", R.string.individual_sound_view_entered),
      FeedbackItem("view_clicked_pattern", R.string.individual_vibration_clicked),
      FeedbackItem("view_long_clicked_pattern", R.string.individual_vibration_long_clicked),
      FeedbackItem(
        "scroll_pattern",
        R.string.individual_sound_scroll_tone,
        listOf("scroll_pattern", "scroll_item_pattern"),
      ),
      FeedbackItem("list_entered_pattern", R.string.individual_sound_chime_up),
      FeedbackItem("list_exited_pattern", R.string.individual_sound_chime_down),
      FeedbackItem("asst_wake_warm_pattern", R.string.individual_sound_assistant_wake_warm),
      FeedbackItem("asst_wake_quick_pattern", R.string.individual_sound_assistant_wake_quick),
      FeedbackItem("asst_listen_start_pattern", R.string.individual_sound_assistant_listen_start),
      FeedbackItem("asst_listen_end_pattern", R.string.individual_sound_assistant_listen_end),
      FeedbackItem("asst_action_exec_pattern", R.string.individual_sound_assistant_processing),
      FeedbackItem("asst_success_pattern", R.string.individual_sound_assistant_success),
      FeedbackItem("asst_error_pattern", R.string.individual_sound_assistant_error),
      FeedbackItem("asst_cancel_pattern", R.string.individual_sound_assistant_cancel),
      FeedbackItem("asst_ai_wake_pattern", R.string.individual_sound_assistant_ai_wake),
      FeedbackItem("asst_ai_thinking_pattern", R.string.individual_sound_assistant_ai_thinking),
      FeedbackItem("asst_ai_step_pattern", R.string.individual_sound_assistant_ai_step),
      FeedbackItem("asst_ai_done_pattern", R.string.individual_sound_assistant_ai_done),
      FeedbackItem("asst_ai_error_pattern", R.string.individual_sound_assistant_ai_error),
      FeedbackItem("complete_pattern", R.string.individual_sound_complete),
      FeedbackItem("window_state_pattern", R.string.individual_vibration_window_state),
      // Of the navigation sounds, only the edge gesture middle and top have Meridian
      // vibrations. The others vibrate only with a sound theme's vibration.
      FeedbackItem(
        "next_reading_control_pattern",
        R.string.individual_sound_next_reading_control,
      ),
      FeedbackItem(
        "previous_reading_control_pattern",
        R.string.individual_sound_previous_reading_control,
      ),
      *EDGE_GESTURE_SOUND_VIBRATIONS.toTypedArray(),
      FeedbackItem(
        "insertion_point_moved_pattern",
        R.string.individual_sound_insertion_point_moved,
      ),
      FeedbackItem("column_wrap_pattern", R.string.individual_sound_column_wrap),
      FeedbackItem("column_wrap_back_pattern", R.string.individual_sound_column_wrap_back),
      FeedbackItem("typo_pattern", R.string.individual_vibration_typo),
      FeedbackItem("hyperlink_pattern", R.string.individual_sound_hyperlink),
      FeedbackItem("formatting_pattern", R.string.individual_sound_formatting),
      FeedbackItem("screen_on_pattern", R.string.individual_vibration_screen_on),
      FeedbackItem("screen_off_pattern", R.string.individual_sound_screen_off),
      FeedbackItem("loading_pattern", R.string.individual_sound_loading),
      FeedbackItem("browse_mode_on_pattern", R.string.individual_sound_browse_mode_on),
      FeedbackItem("browse_mode_off_pattern", R.string.individual_sound_browse_mode_off),
      FeedbackItem(
        "radial_menu_pattern",
        R.string.individual_sound_radial_menu,
        (1..8).map { "radial_menu_${it}_pattern" },
      ),
      FeedbackItem("notification_pattern", R.string.individual_vibration_notification),
      EDGE_GESTURE_VIBRATIONS,
      // Control vibrations come only from sound themes.
      FeedbackItem("control_button_pattern", R.string.individual_sound_control_button),
      FeedbackItem("control_checkbox_pattern", R.string.individual_sound_control_checkbox),
      FeedbackItem("control_radio_button_pattern", R.string.individual_sound_control_radio_button),
      FeedbackItem("control_edit_text_pattern", R.string.individual_sound_control_edit_text),
      FeedbackItem("control_combo_box_pattern", R.string.individual_sound_control_combo_box),
      FeedbackItem("control_slider_pattern", R.string.individual_sound_control_slider),
      FeedbackItem("control_image_pattern", R.string.individual_sound_control_image),
      FeedbackItem("control_clock_pattern", R.string.individual_sound_control_clock),
      FeedbackItem("control_tab_pattern", R.string.individual_sound_control_tab),
      FeedbackItem("control_menu_item_pattern", R.string.individual_sound_control_menu_item),
      FeedbackItem("control_list_item_pattern", R.string.individual_sound_control_list_item),
      FeedbackItem("control_tree_item_pattern", R.string.individual_sound_control_tree_item),
    ) + SOUNDS.filter { it.key in SoundVibrations.WITHOUT_VIBRATION }.map {
      FeedbackItem("${it.key}_pattern", it.title)
    }

  /**
   * The Selection vibration switch from before every sound had its own vibration. Selection now
   * plays the vibration of its sound, the actionable focus vibration.
   */
  private const val OLD_SELECTION_VIBRATION = "view_focused_or_selected_pattern"
  private const val SELECTION_VIBRATION = "view_actionable_pattern"

  /**
   * Screen off used to play the volume beep and its vibration, under switches named Volume change,
   * though no volume change plays them. Set once screen off has been given those switches' state.
   */
  private const val OLD_VOLUME_SOUND = "volume_beep"
  private const val OLD_VOLUME_VIBRATION = "volume_pattern"
  private const val PREF_SCREEN_OFF_SPLIT = "pref_individual_screen_off_split"

  /**
   * The Edge gestures vibration switch turned off every edge gesture vibration. Set once the
   * stages' own switches have been given its state.
   */
  private const val PREF_EDGE_GESTURE_SPLIT = "pref_individual_edge_gesture_split"

  /**
   * The edge gesture sounds were first named start, middle and end, for the first stage, the second
   * stage and lifting. Their switches, sound and vibration, by their new names: the first stage is
   * now the middle and the second the top, and lifting plays nothing. Set once they are renamed.
   */
  private val OLD_EDGE_GESTURE_SWITCHES =
    mapOf(
      "edge_gesture_start" to "edge_gesture_middle",
      "edge_gesture_middle" to "edge_gesture_top",
      "edge_gesture_end" to null,
    )
  private const val PREF_EDGE_GESTURE_POSITIONS = "pref_individual_edge_gesture_positions"

  /**
   * Carries over switches that no longer exist, once: if Selection was turned off, the vibration
   * selection now plays is turned off instead. If Volume change was turned off, which only
   * silenced screen off, Screen off is turned off instead. If Edge gestures was turned off, the
   * vibrations of the edge gesture sounds are turned off too. And the edge gesture switches of their
   * first names are renamed.
   */
  fun migrate(prefs: SharedPreferences) {
    val muted = stringSet(prefs, PREF_MUTED_VIBRATIONS)
    if (OLD_SELECTION_VIBRATION in muted) {
      prefs
        .edit()
        .putStringSet(PREF_MUTED_VIBRATIONS, muted - OLD_SELECTION_VIBRATION + SELECTION_VIBRATION)
        .apply()
    }
    if (!prefs.getBoolean(PREF_SCREEN_OFF_SPLIT, false)) {
      val mutedSounds = stringSet(prefs, PREF_MUTED_SOUNDS)
      val mutedVibrations = stringSet(prefs, PREF_MUTED_VIBRATIONS)
      prefs
        .edit()
        .putStringSet(
          PREF_MUTED_SOUNDS,
          if (OLD_VOLUME_SOUND in mutedSounds) mutedSounds - OLD_VOLUME_SOUND + "screen_off"
          else mutedSounds,
        )
        .putStringSet(
          PREF_MUTED_VIBRATIONS,
          if (OLD_VOLUME_VIBRATION in mutedVibrations) {
            mutedVibrations - OLD_VOLUME_VIBRATION + "screen_off_pattern"
          } else {
            mutedVibrations
          },
        )
        .putBoolean(PREF_SCREEN_OFF_SPLIT, true)
        .apply()
    }
    if (!prefs.getBoolean(PREF_EDGE_GESTURE_POSITIONS, false)) {
      // Only switches set while they had the old names are renamed. Before that, the split below
      // gives the new names.
      val renamed = prefs.getBoolean(PREF_EDGE_GESTURE_SPLIT, false)
      prefs
        .edit()
        .putStringSet(
          PREF_MUTED_SOUNDS,
          renameEdgeGestureSwitches(stringSet(prefs, PREF_MUTED_SOUNDS), renamed, ""),
        )
        .putStringSet(
          PREF_MUTED_VIBRATIONS,
          renameEdgeGestureSwitches(stringSet(prefs, PREF_MUTED_VIBRATIONS), renamed, "_pattern"),
        )
        .putBoolean(PREF_EDGE_GESTURE_POSITIONS, true)
        .apply()
    }
    if (!prefs.getBoolean(PREF_EDGE_GESTURE_SPLIT, false)) {
      val mutedVibrations = stringSet(prefs, PREF_MUTED_VIBRATIONS)
      prefs
        .edit()
        .putStringSet(
          PREF_MUTED_VIBRATIONS,
          if (EDGE_GESTURE_VIBRATIONS.key in mutedVibrations) {
            mutedVibrations + EDGE_GESTURE_SOUND_VIBRATIONS.map { it.key }
          } else {
            mutedVibrations
          },
        )
        .putBoolean(PREF_EDGE_GESTURE_SPLIT, true)
        .apply()
    }
    SemanticSoundEvents.migrateMuted(prefs)
  }

  private fun renameEdgeGestureSwitches(
    muted: Set<String>,
    rename: Boolean,
    suffix: String,
  ): Set<String> {
    if (!rename) {
      return muted
    }
    val old = OLD_EDGE_GESTURE_SWITCHES.mapKeys { it.key + suffix }
    return muted.filter { it !in old }.toSet() +
      muted.mapNotNull { name -> old[name]?.let { it + suffix } }
  }

  fun isSoundOn(prefs: SharedPreferences, item: FeedbackItem): Boolean =
    item.key !in stringSet(prefs, PREF_MUTED_SOUNDS)

  fun setSoundOn(prefs: SharedPreferences, item: FeedbackItem, on: Boolean) =
    setOn(prefs, PREF_MUTED_SOUNDS, item, on)

  fun isVibrationOn(prefs: SharedPreferences, item: FeedbackItem): Boolean =
    item.key !in stringSet(prefs, PREF_MUTED_VIBRATIONS)

  fun setVibrationOn(prefs: SharedPreferences, item: FeedbackItem, on: Boolean) =
    setOn(prefs, PREF_MUTED_VIBRATIONS, item, on)

  /** Resource names of the sounds that are turned off, for the feedback controller. */
  fun mutedSoundResources(prefs: SharedPreferences): Set<String> =
    mutedResources(prefs, PREF_MUTED_SOUNDS, SOUNDS)

  /** Resource names of the vibration patterns that are turned off, for the feedback controller. */
  fun mutedVibrationResources(prefs: SharedPreferences): Set<String> =
    mutedResources(prefs, PREF_MUTED_VIBRATIONS, VIBRATIONS)

  private fun setOn(prefs: SharedPreferences, pref: String, item: FeedbackItem, on: Boolean) {
    val muted = stringSet(prefs, pref)
    prefs.edit().putStringSet(pref, if (on) muted - item.key else muted + item.key).apply()
  }

  private fun mutedResources(
    prefs: SharedPreferences,
    pref: String,
    items: List<FeedbackItem>,
  ): Set<String> {
    val muted = stringSet(prefs, pref)
    return items.filter { it.key in muted }.flatMap { it.resourceNames }.toSet()
  }

  // Copied, because the set the preferences return must not be changed.
  private fun stringSet(prefs: SharedPreferences, pref: String): Set<String> =
    prefs.getStringSet(pref, null)?.toSet()
      ?: if (pref == PREF_MUTED_SOUNDS) setOf("screen_on", "screen_off") else emptySet()
}

