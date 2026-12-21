/*
 * Copyright 2026 Meridian contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License"); you may not
 * use this file except in compliance with the License. You may obtain a copy of
 * the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS, WITHOUT
 * WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied. See the
 * License for the specific language governing permissions and limitations under
 * the License.
 */

package com.google.android.accessibility.talkback.update

import android.os.Bundle
import android.content.Intent
import com.google.android.accessibility.material.preference.AccessibilitySuitePreference
import com.google.android.accessibility.talkback.licensing.ActivationActivity
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.preference.base.TalkbackBaseFragment

/** Updates: checking for new builds of Meridian, by hand and automatically. */
class UpdatesFragment : TalkbackBaseFragment(R.xml.updates_preferences) {

  override fun getTitle(): CharSequence = getText(R.string.title_pref_updates)

  override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
    super.onCreatePreferences(savedInstanceState, rootKey)
    // Put activation next to update controls, not in every settings screen.
    preferenceScreen.addPreference(
      AccessibilitySuitePreference(requireContext()).apply {
        key = "sandfly_license_activation"
        setTitle(R.string.title_sandfly_license_activation)
        setOnPreferenceClickListener {
          startActivity(Intent(requireContext(), ActivationActivity::class.java))
          true
        }
      },
    )
    Updater.setUpPreferences(this)
    if (savedInstanceState == null) {
      activity?.let { Updater.checkManually(it) }
    }
  }
}
