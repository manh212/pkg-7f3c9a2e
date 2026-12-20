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

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager.NameNotFoundException;
import android.os.Bundle;
import android.os.SystemClock;
import android.widget.Toast;
import androidx.preference.Preference;
import com.google.android.accessibility.talkback.R;
import com.google.android.accessibility.utils.FeatureSupport;
import com.google.android.accessibility.utils.SharedPreferencesUtils;
import com.google.android.libraries.accessibility.utils.log.LogUtils;
import org.checkerframework.checker.nullness.qual.Nullable;

/**
 * Main settings group holding version info (7 taps within 1 minute unlocks developer settings), the
 * Meridian wallpaper, resume setting, backup &amp; reset, and custom labels.
 */
public class AdvancedGroupFragment extends AdvancedSettingFragment {
  private static final String TAG = "AdvancedGroupFragment";
  static final String PREF_DEVELOPER_SETTINGS_UNLOCKED = "pref_developer_settings_unlocked";
  private static final int DEVELOPER_UNLOCK_TAPS = 7;
  private static final long DEVELOPER_UNLOCK_WINDOW_MS = 60_000L;

  private int versionTapCount = 0;
  private long firstTapElapsedMs = 0L;

  public AdvancedGroupFragment() {
    super(R.xml.settings_group_advanced);
  }

  @Override
  public CharSequence getTitle() {
    return getText(R.string.title_pref_advanced_settings);
  }

  @Override
  public void onCreatePreferences(Bundle savedInstanceState, String rootKey) {
    super.onCreatePreferences(savedInstanceState, rootKey);
    final Context context = requireContext();
    final SharedPreferences prefs = SharedPreferencesUtils.getSharedPreferences(context);
    final @Nullable Preference developerPref =
        findPreference(getString(R.string.pref_category_developer_key));
    if (developerPref != null) {
      developerPref.setVisible(prefs.getBoolean(PREF_DEVELOPER_SETTINGS_UNLOCKED, false));
    }

    final @Nullable Preference versionPref =
        findPreference(getString(R.string.pref_developer_version_code_key));
    if (versionPref != null) {
      String versionSummary = buildVersionSummary(context);
      if (versionSummary != null) {
        versionPref.setSummary(versionSummary);
      }
      versionPref.setOnPreferenceClickListener(
          preference -> {
            handleVersionTap(context, prefs, developerPref);
            return true;
          });
    }
  }

  private void handleVersionTap(
      Context context, SharedPreferences prefs, @Nullable Preference developerPref) {
    if (prefs.getBoolean(PREF_DEVELOPER_SETTINGS_UNLOCKED, false)) {
      Toast.makeText(context, R.string.developer_settings_already_unlocked, Toast.LENGTH_SHORT)
          .show();
      return;
    }

    long now = SystemClock.elapsedRealtime();
    if (versionTapCount == 0 || (now - firstTapElapsedMs) > DEVELOPER_UNLOCK_WINDOW_MS) {
      versionTapCount = 1;
      firstTapElapsedMs = now;
    } else {
      versionTapCount++;
    }

    if (versionTapCount >= DEVELOPER_UNLOCK_TAPS) {
      prefs.edit().putBoolean(PREF_DEVELOPER_SETTINGS_UNLOCKED, true).apply();
      if (developerPref != null) {
        developerPref.setVisible(true);
      }
      versionTapCount = 0;
      firstTapElapsedMs = 0L;
      Toast.makeText(context, R.string.developer_settings_unlocked, Toast.LENGTH_SHORT).show();
    } else if (versionTapCount >= 3) {
      int remaining = DEVELOPER_UNLOCK_TAPS - versionTapCount;
      Toast.makeText(
              context,
              getString(R.string.developer_settings_unlock_steps_remaining, remaining),
              Toast.LENGTH_SHORT)
          .show();
    }
  }

  private @Nullable String buildVersionSummary(Context context) {
    try {
      PackageInfo packageInfo =
          context.getPackageManager().getPackageInfo(context.getPackageName(), 0);
      if (packageInfo != null) {
        long versionCode =
            FeatureSupport.supportLongVersionCode()
                ? packageInfo.getLongVersionCode()
                : packageInfo.versionCode;
        return getString(
            R.string.talkback_preferences_subtitle,
            packageInfo.versionName + " (" + versionCode + ")");
      }
    } catch (NameNotFoundException e) {
      LogUtils.e(TAG, "Can't find PackageInfo by the package name.");
    }
    return null;
  }
}
