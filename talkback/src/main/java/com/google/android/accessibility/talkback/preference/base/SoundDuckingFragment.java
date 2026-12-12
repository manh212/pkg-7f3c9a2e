/*
 * Copyright 2026 Backtalk contributors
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
import android.content.SharedPreferences.OnSharedPreferenceChangeListener;
import android.media.AudioManager;
import android.os.Bundle;
import android.text.TextUtils;
import androidx.preference.PreferenceFragmentCompat;
import androidx.preference.SeekBarPreference;
import androidx.preference.TwoStatePreference;
import com.google.android.accessibility.talkback.R;
import com.google.android.accessibility.utils.SharedPreferencesUtils;
import com.google.android.accessibility.utils.output.FailoverTextToSpeech;
import com.google.android.accessibility.utils.output.MediaStreamDucker;

/** The sound sub-screen holding audio ducking and muting by covering the proximity sensor. */
public class SoundDuckingFragment extends TalkBackPreferenceFragment {

  private SharedPreferences prefs;

  private final OnSharedPreferenceChangeListener sharedPreferenceChangeListener =
      (sharedPrefs, key) -> {
        if (!isAdded()) {
          return;
        }
        if (isDuckingKey(this, key)) {
          updateDuckingControls(this, prefs);
        }
      };

  public SoundDuckingFragment() {
    super(R.xml.sound_ducking_preferences);
  }

  @Override
  public CharSequence getTitle() {
    return getText(R.string.title_pref_sound_ducking);
  }

  @Override
  public void onCreatePreferences(Bundle savedInstanceState, String rootKey) {
    super.onCreatePreferences(savedInstanceState, rootKey);
    prefs = SharedPreferencesUtils.getSharedPreferences(getContext());
    bindDuckingControls(this, prefs);
  }

  @Override
  public void onResume() {
    super.onResume();
    prefs.registerOnSharedPreferenceChangeListener(sharedPreferenceChangeListener);
    updateDuckingControls(this, prefs);
  }

  @Override
  public void onPause() {
    super.onPause();
    prefs.unregisterOnSharedPreferenceChangeListener(sharedPreferenceChangeListener);
  }

  static boolean isDuckingKey(PreferenceFragmentCompat fragment, String key) {
    return TextUtils.equals(key, fragment.getString(R.string.pref_use_audio_focus_key))
        || TextUtils.equals(key, fragment.getString(R.string.pref_speech_stream_key))
        || TextUtils.equals(key, MediaStreamDucker.PREF_AUDIO_DUCKING_PERCENT_KEY);
  }

  static void bindDuckingControls(
      PreferenceFragmentCompat fragment, SharedPreferences prefs) {
    SeekBarPreference slider = fragment.findPreference(MediaStreamDucker.PREF_AUDIO_DUCKING_PERCENT_KEY);
    if (slider != null) {
      slider.setOnPreferenceChangeListener(
          (preference, newValue) -> {
            if (newValue instanceof Integer percent) {
              preference.setSummary(percent + "%");
            }
            return true;
          });
    }
    updateDuckingControls(fragment, prefs);
  }

  static void updateDuckingControls(
      PreferenceFragmentCompat fragment, SharedPreferences prefs) {
    Context context = fragment.getContext();
    if (context == null || prefs == null) {
      return;
    }
    boolean isAccessibilityStream =
        FailoverTextToSpeech.getSpeechAudioStream(context) == AudioManager.STREAM_ACCESSIBILITY;
    boolean duckEnabled =
        SharedPreferencesUtils.getBooleanPref(
            prefs,
            context.getResources(),
            R.string.pref_use_audio_focus_key,
            R.bool.pref_use_audio_focus_default);

    TwoStatePreference duckSwitch =
        fragment.findPreference(fragment.getString(R.string.pref_use_audio_focus_key));
    if (duckSwitch != null) {
      duckSwitch.setEnabled(isAccessibilityStream);
      duckSwitch.setChecked(isAccessibilityStream && duckEnabled);
      duckSwitch.setSummary(
          isAccessibilityStream
              ? null
              : fragment.getString(R.string.summary_audio_ducking_accessibility_stream_only));
    }

    SeekBarPreference slider = fragment.findPreference(MediaStreamDucker.PREF_AUDIO_DUCKING_PERCENT_KEY);
    if (slider != null) {
      int percent =
          prefs.getInt(
              MediaStreamDucker.PREF_AUDIO_DUCKING_PERCENT_KEY,
              MediaStreamDucker.DEFAULT_DUCKING_PERCENT);
      slider.setVisible(duckSwitch != null);
      slider.setEnabled(duckSwitch != null && isAccessibilityStream && duckEnabled);
      slider.setSummary(percent + "%");
    }
  }
}
