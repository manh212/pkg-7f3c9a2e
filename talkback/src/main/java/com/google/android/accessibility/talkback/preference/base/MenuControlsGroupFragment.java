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

package com.google.android.accessibility.talkback.preference.base;

import android.os.Bundle;
import androidx.preference.Preference;
import com.google.android.accessibility.talkback.R;
import com.google.android.accessibility.talkback.selector.SelectorGroupManager;

/** Main settings group holding the choices for the Meridian menu and the reading controls. */
public class MenuControlsGroupFragment extends TalkBackPreferenceFragment {

  public MenuControlsGroupFragment() {
    super(R.xml.settings_group_menu_controls);
  }

  @Override
  public void onCreatePreferences(Bundle savedInstanceState, String rootKey) {
    super.onCreatePreferences(savedInstanceState, rootKey);
    Preference selector =
        findPreference(getString(R.string.pref_category_manage_selector_menu_key));
    if (selector != null && SelectorGroupManager.isSupported()) {
      SelectorGroupManager.ensureInitialized(requireContext());
      selector.setFragment(SelectorGroupsFragment.class.getName());
    }

  }

  @Override
  public CharSequence getTitle() {
    return getText(R.string.title_pref_menu_panels);
  }
}
