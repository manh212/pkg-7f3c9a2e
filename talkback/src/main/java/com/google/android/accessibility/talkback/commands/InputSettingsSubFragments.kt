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

import android.os.Bundle
import androidx.preference.Preference
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.preference.base.TalkBackPreferenceFragment
import com.google.android.accessibility.talkback.training.TutorialInitiator

/** Dedicated sub-screen for touch gesture behavior & practice. */
class InputGesturesSettingsFragment :
  TalkBackPreferenceFragment(R.xml.input_gestures_preferences) {

  override fun getTitle(): CharSequence = getString(R.string.input_settings_category_gestures)

  override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
    super.onCreatePreferences(savedInstanceState, rootKey)
    val context = requireContext()
    findPreference<Preference>(getString(R.string.pref_practice_gestures_entry_point_key))
      ?.setOnPreferenceClickListener {
        startActivity(TutorialInitiator.createPracticeGesturesIntent(context))
        true
      }
  }
}

/** Dedicated sub-screen for edge gestures settings. */
class InputEdgeGesturesSettingsFragment :
  TalkBackPreferenceFragment(R.xml.input_edge_gestures_preferences) {

  override fun getTitle(): CharSequence = getString(R.string.edge_gestures_title)
}

/** Dedicated sub-screen for back-tap settings. */
class InputBackTapSettingsFragment :
  TalkBackPreferenceFragment(R.xml.input_back_tap_preferences) {

  override fun getTitle(): CharSequence = getString(R.string.title_pref_category_back_tap)
}

/** Dedicated sub-screen for volume key behavior settings. */
class InputVolumeKeysSettingsFragment :
  TalkBackPreferenceFragment(R.xml.input_volume_keys_preferences) {

  override fun getTitle(): CharSequence = getString(R.string.title_pref_volume_keys)
}
