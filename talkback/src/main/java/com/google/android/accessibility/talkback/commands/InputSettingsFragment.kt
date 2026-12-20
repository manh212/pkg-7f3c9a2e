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

package com.google.android.accessibility.talkback.commands

import android.content.Context
import android.os.Bundle
import androidx.preference.Preference
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.keyboard.CustomKeymaps
import com.google.android.accessibility.talkback.keyboard.Keymap
import com.google.android.accessibility.talkback.preference.base.TalkBackPreferenceFragment
import com.google.android.accessibility.talkback.volume.VolumeKeyManager
import com.google.android.accessibility.utils.SharedPreferencesUtils

/**
 * Input Settings hub: organizes touch gestures, edge gestures, back tap, volume keys, floating
 * keys, physical keyboard & keymap management, gesture profiles, and per-app gestures into
 * dedicated sub-screens with concise live status summaries.
 */
class InputSettingsFragment : TalkBackPreferenceFragment(R.xml.input_settings_preferences) {

  override fun getTitle(): CharSequence = getString(R.string.title_pref_input_settings)

  override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
    VolumeKeyManager.migrateHoldDurationPreferences(
      SharedPreferencesUtils.getSharedPreferences(requireContext()),
    )
    super.onCreatePreferences(savedInstanceState, rootKey)
  }

  override fun onResume() {
    super.onResume()
    refreshSummaries()
  }

  private fun refreshSummaries() {
    val context = context ?: return
    val prefs = SharedPreferencesUtils.getSharedPreferences(context)
    val onLabel = getString(R.string.value_on)
    val offLabel = getString(R.string.value_off)

    val multipleGestureSets =
      prefs.getBoolean(
        getString(R.string.pref_multiple_gesture_set_key),
        resources.getBoolean(R.bool.pref_multiple_gesture_set_default),
      )
    findPreference<Preference>("pref_input_gestures_screen")?.summary =
      if (multipleGestureSets) {
        gestureSetLabel(context, prefs.getString(getString(R.string.pref_gesture_set_key), null))
      } else {
        null
      }

    val edgeEnabled = prefs.getBoolean("pref_edge_gestures_enabled", false)
    findPreference<Preference>("pref_input_edge_screen")?.summary =
      if (edgeEnabled) onLabel else offLabel

    val backTapEnabled = prefs.getBoolean("pref_back_tap_enabled", false)
    findPreference<Preference>("pref_input_back_tap_screen")?.summary =
      if (backTapEnabled) onLabel else offLabel

    val volManaged = prefs.getBoolean("pref_volume_keys_managed", true)
    findPreference<Preference>("pref_input_volume_screen")?.summary =
      if (volManaged) onLabel else offLabel

    val keymapKey =
      prefs.getString(
        getString(R.string.pref_select_keymap_key),
        getString(R.string.new_keymap_entry_value),
      ) ?: getString(R.string.new_keymap_entry_value)
    val customKeymap = CustomKeymaps.of(context, keymapKey)
    findPreference<Preference>("pref_input_keyboard_screen")?.summary =
      customKeymap?.name ?: getString(Keymap.of(context, keymapKey).nameRes)
  }

  private fun gestureSetLabel(context: Context, value: String?): CharSequence {
    val values = context.resources.getStringArray(R.array.pref_gesture_set_values)
    val entries = context.resources.getStringArray(R.array.pref_gesture_set_entries)
    val target = value ?: context.getString(R.string.pref_gesture_set_value_default)
    val index = values.indexOf(target)
    return if (index in entries.indices) entries[index] else entries.firstOrNull().orEmpty()
  }
}
