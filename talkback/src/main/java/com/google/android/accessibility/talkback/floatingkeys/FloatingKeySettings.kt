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

package com.google.android.accessibility.talkback.floatingkeys

import android.content.Context
import android.content.SharedPreferences
import androidx.annotation.StringRes
import com.google.android.accessibility.talkback.R

/**
 * Shared preference keys, defaults, and assignable command slots for Meridian's built-in
 * floating keys (side volume/power keys and bottom navigation bar keys).
 */
object FloatingKeySettings {
  const val KEY_SCREEN = "pref_floating_keys_screen"
  const val KEY_ENABLED = "pref_floating_keys_enabled"
  const val KEY_HAPTIC_FEEDBACK = "pref_floating_keys_haptic_feedback"
  const val KEY_SPEAK_NAME = "pref_floating_keys_speak_name"
  const val KEY_HIDE_IN_CALL = "pref_floating_keys_hide_in_call"
  const val KEY_HIDE_LANDSCAPE = "pref_floating_keys_hide_landscape"

  // Side volume & power keys
  const val KEY_SIDE_ENABLED = "pref_floating_keys_side_enabled"
  const val KEY_SIDE_LEFT = "pref_floating_keys_side_left"
  const val KEY_SIDE_MODE = "pref_floating_keys_side_mode"
  const val KEY_VOLUME_STREAM = "pref_floating_keys_volume_stream"
  const val KEY_SIDE_OFFSET_MM = "pref_floating_keys_side_offset_mm"

  // Bottom navigation keys
  const val KEY_NAV_ENABLED = "pref_floating_keys_nav_enabled"
  const val KEY_NAV_HIDE_KEYBOARD = "pref_floating_keys_nav_hide_keyboard"
  const val KEY_NAV_A11Y_KEY = "pref_floating_keys_nav_a11y_key"
  const val KEY_NAV_A11Y_LEFT = "pref_floating_keys_nav_a11y_left"
  const val KEY_NAV_REVERSED = "pref_floating_keys_nav_reversed"
  const val KEY_NAV_MODE = "pref_floating_keys_nav_mode"
  const val KEY_NAV_HEIGHT_MM = "pref_floating_keys_nav_height_mm"
  const val KEY_NAV_OFFSET_MM = "pref_floating_keys_nav_offset_mm"

  const val SIDE_MODE_CLASSIC = "classic"
  const val SIDE_MODE_INSTANT = "instant"

  const val NAV_MODE_LIFT = "lift"
  const val NAV_MODE_TOUCH = "touch"

  const val STREAM_AUTO = "auto"
  const val STREAM_MEDIA = "media"
  const val STREAM_RING = "ring"
  const val STREAM_ACCESSIBILITY = "accessibility"

  const val DEFAULT_SIDE_OFFSET_MM = 0
  const val DEFAULT_NAV_HEIGHT_MM = 9
  const val DEFAULT_NAV_OFFSET_MM = 0

  enum class KeyGroup {
    SIDE,
    NAV,
  }

  /**
   * Assignable floating key slots exposed in Meridian's unified Commands screen.
   * Each slot stores a standard Meridian command value (`shortcut_value_*`).
   */
  enum class Slot(
    val id: String,
    val prefKey: String,
    @StringRes val labelRes: Int,
    @StringRes val defaultCommandRes: Int,
    val group: KeyGroup,
    val isHold: Boolean = false,
  ) {
    VOL_UP(
      "vol_up",
      "pref_floating_key_cmd_vol_up",
      R.string.floating_key_slot_vol_up,
      R.string.shortcut_value_increase_volume,
      KeyGroup.SIDE,
    ),
    VOL_UP_HOLD(
      "vol_up_hold",
      "pref_floating_key_cmd_vol_up_hold",
      R.string.floating_key_slot_vol_up_hold,
      R.string.shortcut_value_unassigned,
      KeyGroup.SIDE,
      isHold = true,
    ),
    VOL_DOWN(
      "vol_down",
      "pref_floating_key_cmd_vol_down",
      R.string.floating_key_slot_vol_down,
      R.string.shortcut_value_decrease_volume,
      KeyGroup.SIDE,
    ),
    VOL_DOWN_HOLD(
      "vol_down_hold",
      "pref_floating_key_cmd_vol_down_hold",
      R.string.floating_key_slot_vol_down_hold,
      R.string.shortcut_value_unassigned,
      KeyGroup.SIDE,
      isHold = true,
    ),
    POWER(
      "power",
      "pref_floating_key_cmd_power",
      R.string.floating_key_slot_power,
      R.string.shortcut_value_lock_screen,
      KeyGroup.SIDE,
    ),
    POWER_HOLD(
      "power_hold",
      "pref_floating_key_cmd_power_hold",
      R.string.floating_key_slot_power_hold,
      R.string.shortcut_value_unassigned,
      KeyGroup.SIDE,
      isHold = true,
    ),
    BACK(
      "back",
      "pref_floating_key_cmd_back",
      R.string.floating_key_slot_back,
      R.string.shortcut_value_back,
      KeyGroup.NAV,
    ),
    BACK_HOLD(
      "back_hold",
      "pref_floating_key_cmd_back_hold",
      R.string.floating_key_slot_back_hold,
      R.string.shortcut_value_unassigned,
      KeyGroup.NAV,
      isHold = true,
    ),
    HOME(
      "home",
      "pref_floating_key_cmd_home",
      R.string.floating_key_slot_home,
      R.string.shortcut_value_home,
      KeyGroup.NAV,
    ),
    HOME_HOLD(
      "home_hold",
      "pref_floating_key_cmd_home_hold",
      R.string.floating_key_slot_home_hold,
      R.string.shortcut_value_unassigned,
      KeyGroup.NAV,
      isHold = true,
    ),
    RECENTS(
      "recents",
      "pref_floating_key_cmd_recents",
      R.string.floating_key_slot_recents,
      R.string.shortcut_value_overview,
      KeyGroup.NAV,
    ),
    RECENTS_HOLD(
      "recents_hold",
      "pref_floating_key_cmd_recents_hold",
      R.string.floating_key_slot_recents_hold,
      R.string.shortcut_value_unassigned,
      KeyGroup.NAV,
      isHold = true,
    ),
    A11Y(
      "a11y",
      "pref_floating_key_cmd_a11y",
      R.string.floating_key_slot_a11y,
      R.string.command_value_device_system_a11y_shortcut,
      KeyGroup.NAV,
    ),
    A11Y_HOLD(
      "a11y_hold",
      "pref_floating_key_cmd_a11y_hold",
      R.string.floating_key_slot_a11y_hold,
      R.string.shortcut_value_unassigned,
      KeyGroup.NAV,
      isHold = true,
    );

    fun holdSlot(): Slot? = when (this) {
      VOL_UP -> VOL_UP_HOLD
      VOL_DOWN -> VOL_DOWN_HOLD
      POWER -> POWER_HOLD
      BACK -> BACK_HOLD
      HOME -> HOME_HOLD
      RECENTS -> RECENTS_HOLD
      A11Y -> A11Y_HOLD
      else -> null
    }
  }

  @JvmStatic
  fun isPreferenceKey(key: String?): Boolean =
    key != null && (key.startsWith("pref_floating_keys_") || key.startsWith("pref_floating_key_cmd_"))

  @JvmStatic
  fun isEnabled(prefs: SharedPreferences): Boolean = prefs.getBoolean(KEY_ENABLED, false)

  @JvmStatic
  fun isHapticFeedbackEnabled(prefs: SharedPreferences): Boolean =
    prefs.getBoolean(KEY_HAPTIC_FEEDBACK, true)

  @JvmStatic
  fun isSpeakNameEnabled(prefs: SharedPreferences): Boolean =
    prefs.getBoolean(KEY_SPEAK_NAME, true)

  @JvmStatic
  fun isHideInCall(prefs: SharedPreferences): Boolean =
    prefs.getBoolean(KEY_HIDE_IN_CALL, true)

  @JvmStatic
  fun isHideLandscape(prefs: SharedPreferences): Boolean =
    prefs.getBoolean(KEY_HIDE_LANDSCAPE, false)

  @JvmStatic
  fun isSideEnabled(prefs: SharedPreferences): Boolean = prefs.getBoolean(KEY_SIDE_ENABLED, true)

  @JvmStatic
  fun isSideLeft(prefs: SharedPreferences): Boolean = prefs.getBoolean(KEY_SIDE_LEFT, false)

  @JvmStatic
  fun sideMode(prefs: SharedPreferences): String =
    prefs.getString(KEY_SIDE_MODE, SIDE_MODE_CLASSIC) ?: SIDE_MODE_CLASSIC

  @JvmStatic
  fun volumeStream(prefs: SharedPreferences): String =
    prefs.getString(KEY_VOLUME_STREAM, STREAM_AUTO) ?: STREAM_AUTO

  private fun readIntCompat(prefs: SharedPreferences, key: String, defaultValue: Int): Int {
    val raw = prefs.all[key] ?: return defaultValue
    return when (raw) {
      is Int -> raw
      is String -> raw.toIntOrNull() ?: defaultValue
      is Number -> raw.toInt()
      else -> defaultValue
    }
  }

  @JvmStatic
  fun sideOffsetMm(prefs: SharedPreferences): Int =
    readIntCompat(prefs, KEY_SIDE_OFFSET_MM, DEFAULT_SIDE_OFFSET_MM).coerceIn(-30, 40)

  @JvmStatic
  fun isNavEnabled(prefs: SharedPreferences): Boolean = prefs.getBoolean(KEY_NAV_ENABLED, false)

  @JvmStatic
  fun isNavHideKeyboard(prefs: SharedPreferences): Boolean =
    prefs.getBoolean(KEY_NAV_HIDE_KEYBOARD, true)

  @JvmStatic
  fun isNavA11yKeyEnabled(prefs: SharedPreferences): Boolean =
    prefs.getBoolean(KEY_NAV_A11Y_KEY, false)

  @JvmStatic
  fun isNavA11yLeft(prefs: SharedPreferences): Boolean =
    prefs.getBoolean(KEY_NAV_A11Y_LEFT, false)

  @JvmStatic
  fun isNavReversed(prefs: SharedPreferences): Boolean =
    prefs.getBoolean(KEY_NAV_REVERSED, false)

  @JvmStatic
  fun navMode(prefs: SharedPreferences): String =
    prefs.getString(KEY_NAV_MODE, NAV_MODE_LIFT) ?: NAV_MODE_LIFT

  @JvmStatic
  fun navHeightMm(prefs: SharedPreferences): Int =
    readIntCompat(prefs, KEY_NAV_HEIGHT_MM, DEFAULT_NAV_HEIGHT_MM).coerceIn(5, 15)

  @JvmStatic
  fun navOffsetMm(prefs: SharedPreferences): Int =
    readIntCompat(prefs, KEY_NAV_OFFSET_MM, DEFAULT_NAV_OFFSET_MM).coerceIn(0, 30)

  /** Returns only the floating key slots that are currently enabled by the user's settings. */
  @JvmStatic
  fun activeSlots(prefs: SharedPreferences): List<Slot> {
    if (!isEnabled(prefs)) return emptyList()
    val result = mutableListOf<Slot>()
    if (isSideEnabled(prefs)) {
      result.add(Slot.VOL_UP)
      result.add(Slot.VOL_UP_HOLD)
      result.add(Slot.VOL_DOWN)
      result.add(Slot.VOL_DOWN_HOLD)
      result.add(Slot.POWER)
      result.add(Slot.POWER_HOLD)
    }
    if (isNavEnabled(prefs)) {
      result.add(Slot.BACK)
      result.add(Slot.BACK_HOLD)
      result.add(Slot.HOME)
      result.add(Slot.HOME_HOLD)
      result.add(Slot.RECENTS)
      result.add(Slot.RECENTS_HOLD)
      if (isNavA11yKeyEnabled(prefs)) {
        result.add(Slot.A11Y)
        result.add(Slot.A11Y_HOLD)
      }
    }
    return result
  }

  @JvmStatic
  fun findById(id: String): Slot? = Slot.entries.firstOrNull { it.id == id }

  @JvmStatic
  fun defaultCommand(context: Context, slot: Slot): String = context.getString(slot.defaultCommandRes)

  @JvmStatic
  fun assignedCommand(context: Context, prefs: SharedPreferences, slot: Slot): String {
    return prefs.getString(slot.prefKey, null) ?: defaultCommand(context, slot)
  }

  @JvmStatic
  fun hasCustomCommand(context: Context, prefs: SharedPreferences, slot: Slot): Boolean {
    val stored = prefs.getString(slot.prefKey, null) ?: return false
    val unassigned = context.getString(R.string.shortcut_value_unassigned)
    return stored.isNotEmpty() && stored != unassigned && stored != defaultCommand(context, slot)
  }
}
