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

import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.widget.Toast;
import androidx.preference.Preference;
import com.google.android.accessibility.talkback.BuildConfig;
import com.google.android.accessibility.talkback.R;

/** Fragment to display the Meridian introduction and the developer contact. */
public class AboutFragment extends TalkbackBaseFragment {

  public AboutFragment() {
    super(R.xml.about_preferences);
  }

  @Override
  public void onCreatePreferences(Bundle savedInstanceState, String rootKey) {
    super.onCreatePreferences(savedInstanceState, rootKey);
    Preference info = findPreference("pref_about_info");
    if (info != null) {
      String version = BuildConfig.MERIDIAN_VERSION.replaceFirst("-dev$", "");
      info.setSummary(getString(R.string.meridian_about_info, version));
    }
    Preference telegram = findPreference("pref_about_telegram");
    if (telegram != null) {
      telegram.setOnPreferenceClickListener(
          preference -> {
            Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse("https://t.me/Meridian123vn"));
            try {
              requireActivity().startActivity(intent);
              rememberReturnFocus(preference.getKey());
            } catch (ActivityNotFoundException | SecurityException exception) {
              Toast.makeText(requireContext(), R.string.meridian_about_telegram_error, Toast.LENGTH_SHORT)
                  .show();
            }
            return true;
          });
    }
  }

  @Override
  public CharSequence getTitle() {
    return getText(R.string.title_pref_about);
  }
}
