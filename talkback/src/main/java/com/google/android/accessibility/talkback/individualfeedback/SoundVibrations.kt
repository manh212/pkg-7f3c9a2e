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

import android.content.Context
import com.google.android.accessibility.talkback.controlsounds.ControlSounds

/**
 * The vibration that goes with each sound. Every sound has its own vibration, and it plays even
 * when sound feedback is off, so each action can be told apart by touch alone. The patterns are in
 * vibration_meridian.xml.
 */
object SoundVibrations {
  /** Sounds that play without a vibration: screen on. */
  val WITHOUT_VIBRATION: Set<String> =
    setOf("lib_new_clock", "clock_announcement", "countdown_finished") +
      SemanticSoundEvents.parents.filterValues { it.isEmpty() }.keys

  /**
   * The switches of vibrations that only sound themes give, by sound resource name: each kind of
   * control can have its own vibration in a theme. Without one, a control plays the focus
   * vibration. A link shares the switch of the link vibration. Navigation sounds without a Meridian
   * vibration have them too.
   */
  val THEME_ONLY_SWITCHES: Map<String, String> =
    WITHOUT_VIBRATION.associateWith { if (it == "lib_new_clock") "clock_announcement_pattern" else "${it}_pattern" }

  /** The name of the switch that turns off the vibration of a sound, by its resource name. */
  @JvmStatic
  fun switchOf(soundName: String): String? = PATTERNS[soundName] ?: THEME_ONLY_SWITCHES[soundName]

  /**
   * Vibrations without a sound that a sound theme can replace, by their names in theme.json, with
   * the names they play under. Announcements play a vibration of their own, and
   * direct touch vibrates outside the feedback controller.
   */
  val VIBRATION_ONLY: Map<String, String> =
    mapOf(
      "announcement" to "notification_pattern",
      "direct_touch_on" to "direct_touch_on",
      "direct_touch_off" to "direct_touch_off",
    )

  /** Patterns that play a sound's vibration without its sound: selection, by the sound's name. */
  private val ALSO_PLAYED_AS: Map<String, List<String>> =
    mapOf("focus_actionable" to listOf("view_focused_or_selected_pattern"))

  /** The names of every vibration a sound theme can replace, as theme.json names them. */
  @JvmStatic
  fun themeNames(soundKeys: Collection<String>): Set<String> =
    soundKeys.toSet() + VIBRATION_ONLY.keys

  /**
   * Turns a theme's vibrations, by their theme.json names, into the names they play under: the
   * sounds they play with, the patterns played without the sounds, and the vibrations without a
   * sound. [soundResources] gives the resource names of each sound, such as the eight circle menu
   * notes.
   */
  @JvmStatic
  fun playedAs(
    themeVibrations: Map<String, IntArray>,
    soundResources: Map<String, List<String>>,
  ): Map<String, IntArray> {
    val played = HashMap<String, IntArray>()
    for ((name, pattern) in themeVibrations) {
      VIBRATION_ONLY[name]?.let { played[it] = pattern }
      soundResources[name]?.forEach { sound ->
        played[sound] = pattern
        if (sound != "control_link" && name !in SemanticSoundEvents.parents) {
          PATTERNS[sound]?.let { played[it] = pattern }
        }
      }
      ALSO_PLAYED_AS[name]?.forEach { played[it] = pattern }
    }
    return played
  }

  /**
   * The switch in Individual sounds and vibrations that turns off what plays under [name], or null
   * if it has none, like direct touch, which has a setting of its own.
   */
  @JvmStatic
  fun switchOfPlayed(name: String): String? =
    switchOf(name)
      ?: when (name) {
        in PATTERNS.values,
        "notification_pattern" -> name
        in THEME_ONLY_SWITCHES.values -> name
        "view_focused_or_selected_pattern" -> "view_actionable_pattern"
        else -> null
      }

  /** Vibration pattern resource names, by sound resource names. */
  private val BASE_PATTERNS: Map<String, String> =
    mapOf(
      "focus" to "view_hovered_pattern",
      "focus_actionable" to "view_actionable_pattern",
      "lib_new_focus1" to "view_actionable_pattern",
      "view_entered" to "view_entered_pattern",
      "tick" to "view_clicked_pattern",
      "long_clicked" to "view_long_clicked_pattern",
      "scroll_tone" to "scroll_pattern",
      "chime_up" to "list_entered_pattern",
      "lib_new_focus4" to "list_entered_pattern",
      "chime_down" to "list_exited_pattern",
      "lib_new_focus0" to "list_exited_pattern",
      "asst_wake_warm" to "asst_wake_warm_pattern",
      "asst_wake_quick" to "asst_wake_quick_pattern",
      "asst_listen_start" to "asst_listen_start_pattern",
      "asst_listen_end" to "asst_listen_end_pattern",
      "asst_action_exec" to "asst_action_exec_pattern",
      "asst_success" to "asst_success_pattern",
      "asst_error" to "asst_error_pattern",
      "asst_cancel" to "asst_cancel_pattern",
      "asst_ai_wake" to "asst_ai_wake_pattern",
      "asst_ai_thinking" to "asst_ai_thinking_pattern",
      "asst_ai_step" to "asst_ai_step_pattern",
      "asst_ai_done" to "asst_ai_done_pattern",
      "asst_ai_error" to "asst_ai_error_pattern",
      "complete" to "complete_pattern",
      "window_state" to "window_state_pattern",
      "typo" to "typo_pattern",
      "hyperlink" to "hyperlink_pattern",
      "formatting" to "formatting_pattern",
      "screen_off" to "screen_off_pattern",
      "screen_on" to "screen_on_pattern",
      // The loading tone repeats while waiting, such as for an image description, so its
      // vibration is a heartbeat that shows the work goes on even with sounds off.
      "loading" to "loading_pattern",
      "browse_mode_on_v4_2" to "browse_mode_on_pattern",
      "browse_mode_off_v4_2" to "browse_mode_off_pattern",
    ) +
      (1..8).associate { "radial_menu_$it" to "radial_menu_${it}_pattern" } +
      NavigationSounds.PATTERNS + ControlSounds.SOUNDS.keys.associateWith {
        if (it == "control_link") "hyperlink_pattern" else "${it}_pattern"
      }

  val PATTERNS: Map<String, String> = BASE_PATTERNS + SemanticSoundEvents.parents.mapNotNull { (event, parent) ->
    BASE_PATTERNS[parent]?.let { event to it }
  }.toMap()

  /**
   * Vibration pattern resource IDs, by sound resource names, for the feedback controller. By name,
   * because some sounds are looked up by name rather than by ID.
   */
  @JvmStatic
  fun patternIds(context: Context): Map<String, Int> =
    PATTERNS.mapValues { (_, pattern) ->
        context.resources.getIdentifier(pattern, "array", context.packageName)
      }
      .filterValues { it != 0 }
}

