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
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.SharedPreferences.OnSharedPreferenceChangeListener;
import android.os.Bundle;
import android.text.TextUtils;
import androidx.preference.ListPreference;
import androidx.preference.Preference;
import com.google.android.accessibility.talkback.R;
import com.google.android.accessibility.talkback.TalkBackService;
import com.google.android.accessibility.utils.FormFactorUtils;
import com.google.android.accessibility.utils.PreferenceSettingsUtils;
import com.google.android.accessibility.utils.SettingsUtils;
import com.google.android.accessibility.utils.SharedPreferencesUtils;
import com.google.android.accessibility.utils.output.FailoverTextToSpeech;
import com.google.android.accessibility.utils.output.InternalAiTts;
import java.util.List;

/** The voice sub-screen holding the reader, the speech stream and the system TTS settings. */
public class VoiceEngineFragment extends TalkBackPreferenceFragment {

  private SharedPreferences prefs;
  private ListPreference enginePrefRef;
  private ListPreference aiQualityPrefRef;
  private final InternalAiTts.DownloadListener aiDownloadListener =
      (statusText, percent, ready, failed) -> {
        if (!isAdded()) return;
        updateAiEngineSummary(statusText, ready, failed);
        android.view.View root = getView();
        if (root == null || statusText == null) return;
        if (failed) root.announceForAccessibility(statusText);
      };

  private final OnSharedPreferenceChangeListener sharedPreferenceChangeListener =
      (sharedPrefs, key) -> {
        if (TextUtils.equals(key, FailoverTextToSpeech.PREF_SPEECH_STREAM_KEY)) {
          // Switched by the reading control.
          updateSpeechStreamValue();
        }
      };

  public VoiceEngineFragment() {
    super(R.xml.voice_engine_preferences);
  }

  @Override
  public CharSequence getTitle() {
    return getText(R.string.title_pref_voice_engine_stream);
  }

  @Override
  public void onCreatePreferences(Bundle savedInstanceState, String rootKey) {
    super.onCreatePreferences(savedInstanceState, rootKey);
    prefs = SharedPreferencesUtils.getSharedPreferences(requireContext());

    setUpEnginePreference();
    setUpSystemTtsSettingsPreference();
    updateSpeechStreamValue();
  }

  @Override
  public void onResume() {
    super.onResume();
    prefs.registerOnSharedPreferenceChangeListener(sharedPreferenceChangeListener);
    InternalAiTts.addDownloadListener(requireContext(), aiDownloadListener);
    updateSpeechStreamValue();
    updateAiEngineSummary(
        InternalAiTts.getDownloadStatusText(requireContext()),
        InternalAiTts.isTtsModelReady(requireContext()),
        false);
  }

  @Override
  public void onPause() {
    super.onPause();
    prefs.unregisterOnSharedPreferenceChangeListener(sharedPreferenceChangeListener);
    InternalAiTts.removeDownloadListener(aiDownloadListener);
  }

  private static String escapeListSummary(CharSequence text) {
    return text == null ? "" : text.toString().replace("%", "%%");
  }

  private void updateAiEngineSummary(String statusText, boolean ready, boolean failed) {
    if (enginePrefRef == null) return;
    if (!InternalAiTts.isAiEngine(enginePrefRef.getValue())) return;
    if (!ready && statusText != null && !statusText.isEmpty()) {
      enginePrefRef.setSummary(
          escapeListSummary(InternalAiTts.getDisplayName(requireContext()) + " · " + statusText));
    } else {
      enginePrefRef.setSummary(escapeListSummary(InternalAiTts.getDisplayName(requireContext())));
    }
  }

  /**
   * Shows the volume speech uses. Before the list, a switch chose between the accessibility and
   * media volumes, and its choice is shown until another is made.
   */
  private void updateSpeechStreamValue() {
    if (findPreferenceByResId(R.string.pref_speech_stream_key) instanceof ListPreference list) {
      list.setValue(FailoverTextToSpeech.chosenSpeechStream(prefs));
    }
  }

  private void setUpEnginePreference() {
    if (!(findPreferenceByResId(R.string.pref_tts_engine_key) instanceof ListPreference enginePref)) {
      return;
    }

    Context context = requireContext();
    List<String> engines = FailoverTextToSpeech.getInstalledTtsEngines(context.getPackageManager());
    CharSequence[] entries = new CharSequence[engines.size() + 1];
    CharSequence[] values = new CharSequence[engines.size() + 1];
    entries[0] = getString(R.string.summary_pref_tts_engine_default);
    values[0] = "";
    for (int i = 0; i < engines.size(); i++) {
      entries[i + 1] = FailoverTextToSpeech.getEngineDisplayName(context, engines.get(i));
      values[i + 1] = engines.get(i);
    }
    enginePref.setEntries(entries);
    enginePref.setEntryValues(values);

    enginePrefRef = enginePref;
    enginePref.setOnPreferenceChangeListener(
        (preference, newValue) -> {
          String chosen = String.valueOf(newValue);
          boolean isAi = InternalAiTts.isAiEngine(chosen);
          if (aiQualityPrefRef != null) {
            aiQualityPrefRef.setVisible(isAi);
          }
          if (isAi) {
            if (!com.google.android.accessibility.talkback.aitts.AiVoiceModels.INSTANCE.isAnyTierReady(context)) {
              int q = InternalAiTts.getGlobalQuality(context);
              com.google.android.accessibility.talkback.licensing.OnDemandAssetPrompt.confirmAction(
                  requireActivity(),
                  "Giọng đọc AI",
                  com.google.android.accessibility.talkback.licensing.OnDemandAssetPrompt.approxAiTtsSizeMb(q),
                  () -> InternalAiTts.ensureTtsModelDownloading(context));
            } else {
              InternalAiTts.ensureTtsModelDownloading(context);
            }
            String status = InternalAiTts.getDownloadStatusText(context);
            if (status != null) {
              enginePref.setSummary(
                  escapeListSummary(InternalAiTts.getDisplayName(context) + " · " + status));
            } else {
              enginePref.setSummary(escapeListSummary(InternalAiTts.getDisplayName(context)));
            }
          } else {
            CharSequence label = entries[0];
            for (int i = 0; i < values.length; i++) {
              if (String.valueOf(values[i]).equals(chosen)) {
                label = entries[i];
                break;
              }
            }
            enginePref.setSummary(escapeListSummary(label));
          }
          return true;
        });
    CharSequence initialEntry = enginePref.getEntry();
    enginePref.setSummary(escapeListSummary(initialEntry == null ? entries[0] : initialEntry));

    ListPreference qualityPref = new ListPreference(context);
    qualityPref.setKey(InternalAiTts.PREF_AI_QUALITY);
    qualityPref.setTitle(R.string.ai_tts_quality_title);
    qualityPref.setDialogTitle(R.string.ai_tts_quality_title);
    qualityPref.setEntries(new CharSequence[] {
        getString(R.string.ai_tts_quality_low),
        getString(R.string.ai_tts_quality_medium),
        getString(R.string.ai_tts_quality_high)
    });
    qualityPref.setEntryValues(new CharSequence[] {
        String.valueOf(InternalAiTts.QUALITY_LOW),
        String.valueOf(InternalAiTts.QUALITY_MEDIUM),
        String.valueOf(InternalAiTts.QUALITY_HIGH)
    });
    qualityPref.setValue(String.valueOf(InternalAiTts.getGlobalQuality(context)));
    qualityPref.setSummary("%s");
    qualityPref.setIconSpaceReserved(false);
    qualityPref.setOrder(enginePref.getOrder() + 1);
    qualityPref.setVisible(InternalAiTts.isAiEngine(enginePref.getValue()));
    qualityPref.setOnPreferenceChangeListener(
        (pref, newVal) -> {
          try {
            int q = Integer.parseInt(String.valueOf(newVal));
            if (!com.google.android.accessibility.talkback.aitts.AiVoiceModels.INSTANCE.isQualityInstalled(context, q)) {
              com.google.android.accessibility.talkback.licensing.OnDemandAssetPrompt.confirmAction(
                  requireActivity(),
                  "Giọng đọc AI",
                  com.google.android.accessibility.talkback.licensing.OnDemandAssetPrompt.approxAiTtsSizeMb(q),
                  () -> {
                    InternalAiTts.setGlobalQuality(context, q);
                    qualityPref.setValue(String.valueOf(InternalAiTts.clampQuality(q)));
                  });
              return false;
            }
            InternalAiTts.setGlobalQuality(context, q);
          } catch (NumberFormatException ignored) {}
          return true;
        });
    aiQualityPrefRef = qualityPref;
    getPreferenceScreen().addPreference(qualityPref);
  }

  private void setUpSystemTtsSettingsPreference() {
    Preference preference = findPreferenceByResId(R.string.pref_system_tts_settings_key);
    if (preference == null) {
      return;
    }

    Intent intent = new Intent(TalkBackService.INTENT_TTS_SETTINGS);
    if (FormFactorUtils.isAndroidTv()
        || !SettingsUtils.allowLinksOutOfSettings(requireContext())
        || !PreferenceSettingsUtils.canHandleIntent(requireContext(), intent)) {
      getPreferenceScreen().removePreference(preference);
      return;
    }
    preference.setIntent(intent);
  }
}
