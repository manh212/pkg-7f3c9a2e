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
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.speech.tts.TextToSpeech;
import android.speech.tts.Voice;
import androidx.appcompat.app.AlertDialog;
import androidx.preference.ListPreference;
import androidx.preference.Preference;
import androidx.preference.PreferenceScreen;
import androidx.preference.SeekBarPreference;
import com.google.android.accessibility.material.preference.AccessibilitySeekBarPreference;
import com.google.android.accessibility.material.preference.AccessibilitySuiteListPreference;
import com.google.android.accessibility.material.preference.AccessibilitySuitePreference;
import com.google.android.accessibility.talkback.R;
import com.google.android.accessibility.talkback.aitts.AiVoiceCloneActivity;
import com.google.android.accessibility.talkback.actor.SpeechRateAndPitchActor;
import com.google.android.accessibility.talkback.speech.VoiceProfileNames;
import com.google.android.accessibility.utils.FormFactorUtils;
import com.google.android.accessibility.utils.SharedPreferencesUtils;
import com.google.android.accessibility.utils.output.FailoverTextToSpeech;
import com.google.android.accessibility.utils.output.InternalAiTts;
import com.google.android.accessibility.utils.output.InternalDongLaoTts;
import com.google.android.accessibility.talkback.aitts.DongLaoAudioSrPack;
import com.google.android.accessibility.talkback.aitts.DongLaoTeacherPack;
import com.google.android.accessibility.utils.output.SpeechCompressor;
import com.google.android.accessibility.utils.output.SpeechEqualizer;
import com.google.android.accessibility.utils.output.VoiceProfiles;
import com.google.android.accessibility.utils.output.VoiceProfiles.VoiceProfile;
import com.google.android.accessibility.utils.output.VoiceSwitching;
import com.google.android.libraries.accessibility.utils.log.LogUtils;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.IntFunction;
import org.checkerframework.checker.nullness.qual.Nullable;

/**
 * One voice profile's settings: its name, engine, language, voice, volume, rate, pitch, and whether
 * it sends long text a sentence at a time. The languages and voices are the ones its engine has,
 * listed by starting the engine while the screen is open.
 */
public class VoiceProfileFragment extends TalkbackBaseFragment {

  private static final String TAG = "VoiceProfileFragment";

  /** The ID of the profile to show. */
  public static final String ARG_PROFILE_ID = "profile_id";

  private SharedPreferences prefs;
  private String id = "";

  private @Nullable TextToSpeech tts;
  private int ttsGeneration;
  private final Handler mainHandler = new Handler(Looper.getMainLooper());

  /** How long the engine's voices are listed again for, after it starts. */
  private static final long VOICE_LISTING_MS = 15_000;

  private static final long VOICE_LISTING_INTERVAL_MS = 500;

  /** When the engine whose voices are listed started. */
  private long listingSince;

  /** The engine's voices, by language and then name, or null while they load. */
  private @Nullable List<Voice> voices;

  private @Nullable ListPreference languagePref;
  private @Nullable Preference cloneVoicePref;
  private @Nullable ListPreference enginePrefRef;
  private @Nullable ListPreference aiQualityPref;
  private @Nullable ListPreference dongLaoQualityPref;
  private final DongLaoAudioSrPack.DownloadListener dongLaoSrListener =
      (downloading, percent, installed) -> {
        if (!isAdded()) return;
        updateDongLaoQualitySummary();
      };
  private String activeEngineForVoices = "";
  private final InternalAiTts.DownloadListener aiDownloadListener =
      (statusText, percent, ready, failed) -> {
        if (!isAdded()) return;
        updateAiEngineProgressSummary(statusText, ready);
        android.view.View root = getView();
        if (root == null || statusText == null || !InternalAiTts.isAiEngine(activeEngineForVoices)) {
          return;
        }
        if (failed) root.announceForAccessibility(statusText);
      };
  private @Nullable ListPreference voicePref;
  private String defaultEngine = "";
  private boolean dongLaoAutoChecked;
  private boolean dongLaoCheckInProgress;
  private int dongLaoCheckGeneration;
  private @Nullable Preference moveUp;
  private @Nullable Preference moveDown;
  private @Nullable Preference adjustment;

  private final OnSharedPreferenceChangeListener prefsListener =
      (sharedPrefs, key) -> {
        if (key != null && key.startsWith("meridian_verified_developer")) {
          mainHandler.post(() -> { if (isResumed()) refreshDongLaoChoices(); });
        }
        if (key != null && isRelevantKey(key)) {
          updateSeekBars();
          updateEqualizerSummary();
        }
      };

  /** Whether a changed preference affects this profile's sliders or adjustment summary. */
  private boolean isRelevantKey(String key) {
    if (isDefault()) {
      return key.equals(getString(R.string.pref_speech_volume_key))
          || key.equals(getString(R.string.pref_speech_rate_key))
          || key.equals(getString(R.string.pref_speech_pitch_key))
          || SpeechEqualizer.isKey(key)
          || SpeechCompressor.isKey(key);
    }
    return key.startsWith(VoiceProfiles.key(id, ""));
  }

  @Override
  public CharSequence getTitle() {
    Bundle args = getArguments();
    String profileId = (args == null) ? "" : args.getString(ARG_PROFILE_ID, "");
    Context context = requireContext();
    return VoiceProfileNames.nameOf(
        context, SharedPreferencesUtils.getSharedPreferences(context), profileId);
  }

  @Override
  public void onCreatePreferences(Bundle savedInstanceState, String rootKey) {
    Context context = requireContext();
    prefs = SharedPreferencesUtils.getSharedPreferences(context);
    Bundle args = getArguments();
    id = (args == null) ? "" : args.getString(ARG_PROFILE_ID, "");
    // Meridian's settings are in device protected storage. Without this, the profile would be
    // saved to a second settings file, which the service moves over the real one when it starts,
    // losing every other setting.
    getPreferenceManager().setStorageDeviceProtected();
    PreferenceScreen screen = getPreferenceManager().createPreferenceScreen(context);
    setPreferenceScreen(screen);
    if (!isDefault() && !VoiceProfiles.ids(prefs).contains(id)) {
      return;
    }

    addName(context, screen);
    addEngine(context, screen);
    if (!isDefault()) {
      // Meridian's default follows the language of what is read, so it has no fixed language
      // or voice of its own.
      languagePref =
          addList(
              context,
              screen,
              VoiceProfiles.key(id, VoiceProfiles.LANGUAGE),
              R.string.title_pref_voice_profile_language);
      languagePref.setOnPreferenceChangeListener(
          (preference, newValue) -> {
            String language = (String) newValue;
            String voice = profile().voice();
            if (!voice.isEmpty() && !hasVoice(language, voice)) {
              voicePref.setValue("");
            }
            updateVoiceLists(language);
            return true;
          });
      voicePref =
          addList(
              context,
              screen,
              VoiceProfiles.key(id, VoiceProfiles.VOICE),
              R.string.title_pref_voice_profile_voice);
    } else {
      voicePref =
          addList(
              context,
              screen,
              "default_profile_voice_picker",
              R.string.title_pref_voice_profile_voice);
      voicePref.setPersistent(false);
      voicePref.setOnPreferenceChangeListener(
          (preference, newValue) -> {
            String chosen = (String) newValue;
            if (!defaultEngine.isEmpty()) {
              prefs.edit().putString(VoiceSwitching.selectedKey(defaultEngine), chosen).apply();
            }
            voicePref.setValue(chosen);
            return false;
          });
    }
    aiQualityPref = addList(
        context,
        screen,
        isDefault()
            ? InternalAiTts.PREF_AI_QUALITY
            : VoiceProfiles.key(id, InternalAiTts.PROFILE_FIELD_AI_QUALITY),
        R.string.ai_tts_quality_title);
    aiQualityPref.setPersistent(false);
    aiQualityPref.setEntries(new CharSequence[] {
        getString(R.string.ai_tts_quality_low),
        getString(R.string.ai_tts_quality_medium),
        getString(R.string.ai_tts_quality_high)
    });
    aiQualityPref.setEntryValues(new CharSequence[] {
        String.valueOf(InternalAiTts.QUALITY_LOW),
        String.valueOf(InternalAiTts.QUALITY_MEDIUM),
        String.valueOf(InternalAiTts.QUALITY_HIGH)
    });
    aiQualityPref.setValue(
        String.valueOf(InternalAiTts.getProfileQuality(prefs, isDefault() ? null : id)));
    aiQualityPref.setSummary("%s");
    aiQualityPref.setVisible(false);
    aiQualityPref.setOnPreferenceChangeListener(
        (preference, newValue) -> {
          try {
            int q = Integer.parseInt(String.valueOf(newValue));
            if (!com.google.android.accessibility.talkback.aitts.AiVoiceModels.INSTANCE.isQualityInstalled(requireContext(), q)) {
              com.google.android.accessibility.talkback.licensing.OnDemandAssetPrompt.confirmAction(
                  requireActivity(),
                  "Giọng đọc AI",
                  com.google.android.accessibility.talkback.licensing.OnDemandAssetPrompt.approxAiTtsSizeMb(q),
                  () -> {
                    InternalAiTts.setProfileQuality(prefs, isDefault() ? null : id, q);
                    InternalAiTts.ensureTtsModelDownloading(requireContext(), q);
                    aiQualityPref.setValue(String.valueOf(InternalAiTts.clampQuality(q)));
                  });
            } else {
              InternalAiTts.setProfileQuality(prefs, isDefault() ? null : id, q);
              InternalAiTts.ensureTtsModelDownloading(requireContext(), q);
              aiQualityPref.setValue(String.valueOf(InternalAiTts.clampQuality(q)));
            }
          } catch (NumberFormatException ignored) {}
          return false;
        });

    dongLaoQualityPref = addList(
        context,
        screen,
        isDefault()
            ? InternalDongLaoTts.PREF_QUALITY
            : VoiceProfiles.key(id, InternalDongLaoTts.PROFILE_FIELD_QUALITY),
        R.string.ai_tts_quality_title);
    dongLaoQualityPref.setPersistent(false);
    dongLaoQualityPref.setEntries(new CharSequence[] {
        getString(R.string.ai_tts_quality_low),
        getString(R.string.ai_tts_quality_high)
    });
    dongLaoQualityPref.setEntryValues(new CharSequence[] {
        String.valueOf(InternalDongLaoTts.QUALITY_LOW),
        String.valueOf(InternalDongLaoTts.QUALITY_HIGH)
    });
    dongLaoQualityPref.setValue(
        String.valueOf(InternalDongLaoTts.getProfileQuality(prefs, isDefault() ? null : id)));
    dongLaoQualityPref.setSummary("%s");
    dongLaoQualityPref.setVisible(false);
    dongLaoQualityPref.setOnPreferenceChangeListener(
        (preference, newValue) -> {
          try {
            int q = Integer.parseInt(String.valueOf(newValue));
            String profileKey = isDefault() ? null : id;
            if (q == InternalDongLaoTts.QUALITY_HIGH
                && !DongLaoAudioSrPack.isInstalled(requireContext())) {
              if (DongLaoAudioSrPack.isDownloading()) {
                android.widget.Toast.makeText(
                    requireContext(),
                    "Đang tải mô hình nâng chất lượng 48 kHz...",
                    android.widget.Toast.LENGTH_SHORT).show();
                updateDongLaoQualitySummary();
                return false;
              }
              com.google.android.accessibility.talkback.licensing.OnDemandAssetPrompt.confirmAction(
                  requireActivity(),
                  "nâng chất lượng giọng DongLao-TTS lên 48 kHz",
                  DongLaoAudioSrPack.APPROX_SIZE_MB,
                  () -> {
                    Context app = requireContext().getApplicationContext();
                    android.widget.Toast.makeText(
                        requireContext(),
                        "Đang tải mô hình 48 kHz...",
                        android.widget.Toast.LENGTH_SHORT).show();
                    DongLaoAudioSrPack.downloadAsync(app, ok -> {
                      if (Boolean.TRUE.equals(ok)) {
                        InternalDongLaoTts.setProfileQuality(
                            prefs, profileKey, InternalDongLaoTts.QUALITY_HIGH);
                        if (isAdded()) {
                          if (dongLaoQualityPref != null) {
                            dongLaoQualityPref.setValue(
                                String.valueOf(InternalDongLaoTts.QUALITY_HIGH));
                          }
                          updateDongLaoQualitySummary();
                          android.widget.Toast.makeText(
                              requireContext(),
                              "Đã tải xong mô hình 48 kHz.",
                              android.widget.Toast.LENGTH_LONG).show();
                        }
                      } else if (isAdded()) {
                        updateDongLaoQualitySummary();
                        android.widget.Toast.makeText(
                            requireContext(),
                            "Không tải được mô hình 48 kHz. Hãy kiểm tra kết nối và thử lại.",
                            android.widget.Toast.LENGTH_LONG).show();
                      }
                    });
                    updateDongLaoQualitySummary();
                  });
              return false;
            }
            InternalDongLaoTts.setProfileQuality(prefs, profileKey, q);
            dongLaoQualityPref.setValue(String.valueOf(InternalDongLaoTts.clampQuality(q)));
            updateDongLaoQualitySummary();
          } catch (NumberFormatException ignored) {}
          return false;
        });

    cloneVoicePref = new AccessibilitySuitePreference(context);
    cloneVoicePref.setKey("ai_voice_clone_action");
    cloneVoicePref.setTitle(R.string.ai_tts_clone_title);
    cloneVoicePref.setPersistent(false);
    cloneVoicePref.setIconSpaceReserved(false);
    cloneVoicePref.setVisible(false);
    cloneVoicePref.setOnPreferenceClickListener(
        preference -> {
          boolean dongLao = InternalDongLaoTts.isEngine(activeEngineForVoices);
          if (dongLao && !InternalDongLaoTts.allowed(requireContext())) return false;
          int quality = InternalAiTts.getProfileQuality(prefs, isDefault() ? null : id);
          startActivity(
              new Intent(requireContext(), AiVoiceCloneActivity.class)
                  .putExtra(AiVoiceCloneActivity.EXTRA_DONGLAO, dongLao)
                  .putExtra(AiVoiceCloneActivity.EXTRA_QUALITY, quality));
          return true;
        });
    screen.addPreference(cloneVoicePref);

    if (!isDefault()) {
      ListPreference stream = addList(
          context,
          screen,
          VoiceProfiles.key(id, VoiceProfiles.STREAM),
          R.string.title_pref_speech_stream);
      stream.setEntries(R.array.feature_speech_stream_entries);
      stream.setEntryValues(R.array.feature_speech_stream_values);
      stream.setValue(VoiceProfiles.stream(prefs, id));
    }

    addSeekBar(
        new AccessibilitySeekBarPreference(context),
        screen,
        VoiceProfiles.VOLUME,
        R.string.title_pref_speech_volume,
        getResources().getInteger(R.integer.pref_speech_volume_min),
        VoiceProfiles.MAX_VOLUME,
        Integer::toString);
    addSeekBar(
        new SpeechRatePreference(context),
        screen,
        VoiceProfiles.RATE,
        R.string.title_pref_talkback_speech_rate,
        TextToSpeechSettingsFragment.toPercent(SpeechRateAndPitchActor.RATE_MINIMUM),
        TextToSpeechSettingsFragment.toPercent(SpeechRateAndPitchActor.RATE_MAXIMUM),
        TextToSpeechSettingsFragment::fromPercent);
    addSeekBar(
        new AccessibilitySeekBarPreference(context),
        screen,
        VoiceProfiles.PITCH,
        R.string.title_pref_speech_pitch,
        TextToSpeechSettingsFragment.toPercent(SpeechRateAndPitchActor.PITCH_MINIMUM),
        TextToSpeechSettingsFragment.toPercent(SpeechRateAndPitchActor.PITCH_MAXIMUM),
        TextToSpeechSettingsFragment::fromPercent);

    if (!FormFactorUtils.isAndroidWear()) {
      adjustment = new AccessibilitySuitePreference(context);
      adjustment.setTitle(R.string.title_pref_speech_adjustment);
      adjustment.setPersistent(false);
      adjustment.setIconSpaceReserved(false);
      SpeechAdjustmentFragment.setUp(adjustment, id);
      screen.addPreference(adjustment);
    }

    if (!isDefault()) {
      if (FormFactorUtils.isAndroidWear()) {
        // Phones move profiles in the list, by dragging or with actions; watches move them here.
        moveUp = addMove(context, screen, R.string.voice_profile_move_up, -1);
        moveDown = addMove(context, screen, R.string.voice_profile_move_down, 1);
        updateMoves();
      }

      Preference delete = new AccessibilitySuitePreference(context);
      delete.setTitle(R.string.title_pref_delete_voice_profile);
      delete.setPersistent(false);
      delete.setIconSpaceReserved(false);
      delete.setOnPreferenceClickListener(
          preference -> {
            confirmDelete();
            return true;
          });
      screen.addPreference(delete);

      loadVoices(profile().engine());
    } else {
      loadVoices(defaultEngine);
    }
  }

  /** Whether this page is Meridian's default, which has no profile of its own. */
  private boolean isDefault() {
    return id.isEmpty();
  }

  /**
   * The preference holding {@code field} of this profile. Meridian's default has no profile of
   * its own, so its volume, rate, pitch, phrases and engine are the text-to-speech settings.
   */
  private String settingKey(String field) {
    if (!isDefault()) {
      return VoiceProfiles.key(id, field);
    }
    switch (field) {
      case VoiceProfiles.VOLUME:
        return getString(R.string.pref_speech_volume_key);
      case VoiceProfiles.RATE:
        return getString(R.string.pref_speech_rate_key);
      case VoiceProfiles.PITCH:
        return getString(R.string.pref_speech_pitch_key);
      case VoiceProfiles.ENGINE:
        return getString(R.string.pref_tts_engine_key);
      default:
        return VoiceProfiles.key(id, field);
    }
  }

  @Override
  public void onResume() {
    super.onResume();
    prefs.registerOnSharedPreferenceChangeListener(prefsListener);
    updateSeekBars();
    updateEqualizerSummary();
    InternalAiTts.addDownloadListener(requireContext(), aiDownloadListener);
    DongLaoAudioSrPack.addListener(dongLaoSrListener);
    Context appContext = requireContext().getApplicationContext();
    if (!com.google.android.accessibility.talkback.licensing.AccountSession.currentUsername(appContext).isEmpty()) {
      com.google.android.accessibility.talkback.actor.gemini.VpsAiProxy.runAsync(() -> {
        com.google.android.accessibility.talkback.update.Updater.refreshVerifiedDeveloper(appContext, false);
        mainHandler.post(() -> { if (isResumed()) refreshDongLaoChoices(); });
      });
    }
    dongLaoAutoChecked = false;
    maybeCheckDongLaoPack();
    if (InternalDongLaoTts.isEngine(activeEngineForVoices)) loadVoices(activeEngineForVoices);
    if (InternalAiTts.isAiEngine(activeEngineForVoices)) {
      voices = new ArrayList<>(InternalAiTts.getVoices(requireContext()));
      updateVoiceLists(profile().language());
      updateAiEngineProgressSummary(
          InternalAiTts.getDownloadStatusText(requireContext()),
          InternalAiTts.isTtsModelReady(requireContext()));
    }
  }

  private void maybeCheckDongLaoPack() {
    if (dongLaoAutoChecked || dongLaoCheckInProgress || !isAdded() || !isResumed()
        || !InternalDongLaoTts.isEngine(activeEngineForVoices)
        || !InternalDongLaoTts.allowed(requireContext())) return;
    checkDongLaoPack(() -> loadVoices(activeEngineForVoices));
  }

  private void checkDongLaoPack(Runnable onReady) {
    if (dongLaoCheckInProgress) return;
    dongLaoAutoChecked = true;
    dongLaoCheckInProgress = true;
    int generation = ++dongLaoCheckGeneration;
    DongLaoTeacherPack.confirmDownload(
        requireActivity(),
        () -> isAdded() && isResumed() && generation == dongLaoCheckGeneration
            && InternalDongLaoTts.allowed(requireContext()),
        onReady,
        () -> {
          if (generation != dongLaoCheckGeneration) return;
          dongLaoCheckInProgress = false;
          if (isAdded() && InternalDongLaoTts.isEngine(activeEngineForVoices)) {
            updateDongLaoPackSummary();
          }
        });
  }

  private void cancelDongLaoPackCheck() {
    dongLaoCheckGeneration++;
    dongLaoCheckInProgress = false;
  }

  private void updateDongLaoPackSummary() {
    if (enginePrefRef == null || !isAdded()) return;
    if (InternalDongLaoTts.isEngine(activeEngineForVoices)) {
      String sr = DongLaoAudioSrPack.isInstalled(requireContext()) ? ", 48 kHz" : "";
      enginePrefRef.setSummary(InternalDongLaoTts.DISPLAY_NAME + ", "
          + DongLaoTeacherPack.installedDescription(requireContext()) + sr);
    }
  }

  private void updateDongLaoQualitySummary() {
    if (dongLaoQualityPref == null || !isAdded()) return;
    if (DongLaoAudioSrPack.isDownloading()) {
      int pct = DongLaoAudioSrPack.downloadProgressPercent();
      dongLaoQualityPref.setSummary("Đang tải mô hình 48 kHz (" + pct + "%%)...");
      return;
    }
    int q = InternalDongLaoTts.getProfileQuality(prefs, isDefault() ? null : id);
    if (q == InternalDongLaoTts.QUALITY_HIGH && !DongLaoAudioSrPack.isInstalled(requireContext())) {
      q = InternalDongLaoTts.QUALITY_LOW;
      InternalDongLaoTts.setProfileQuality(prefs, isDefault() ? null : id, q);
    }
    dongLaoQualityPref.setValue(String.valueOf(q));
    dongLaoQualityPref.setSummary("%s");
  }

  private void updateAiEngineProgressSummary(@Nullable String statusText, boolean ready) {
    if (enginePrefRef == null) return;
    if (InternalDongLaoTts.isEngine(activeEngineForVoices)) {
      updateDongLaoPackSummary();
      return;
    }
    if (!InternalAiTts.isAiEngine(activeEngineForVoices)) {
      enginePrefRef.setSummary("%s");
      return;
    }
    if (!ready && statusText != null && !statusText.isEmpty()) {
      String summary = InternalAiTts.getDisplayName(requireContext()) + " · " + statusText;
      enginePrefRef.setSummary(summary.replace("%", "%%"));
    } else {
      enginePrefRef.setSummary("%s");
    }
  }

  private void updateEqualizerSummary() {
    if (adjustment != null) {
      adjustment.setSummary(SpeechAdjustmentFragment.summary(requireContext(), prefs, id));
    }
  }

  @Override
  public void onPause() {
    InternalAiTts.removeDownloadListener(aiDownloadListener);
    DongLaoAudioSrPack.removeListener(dongLaoSrListener);
    super.onPause();
    prefs.unregisterOnSharedPreferenceChangeListener(prefsListener);
  }

  @Override
  public void onDestroy() {
    super.onDestroy();
    mainHandler.removeCallbacksAndMessages(null);
    shutDownTts();
  }

  private Preference addMove(Context context, PreferenceScreen screen, int titleResId, int step) {
    Preference move = new AccessibilitySuitePreference(context);
    move.setTitle(titleResId);
    move.setPersistent(false);
    move.setIconSpaceReserved(false);
    move.setOnPreferenceClickListener(
        preference -> {
          move(step);
          return true;
        });
    screen.addPreference(move);
    return move;
  }

  /** Moves this profile {@code step} places down the list, and says where it went. */
  private void move(int step) {
    List<String> ids = VoiceProfiles.ids(prefs);
    int from = ids.indexOf(id);
    int to = from + step;
    if (from < 0 || to < 0 || to >= ids.size()) {
      return;
    }
    String neighbour = ids.get(to);
    ids.remove(from);
    ids.add(to, id);
    VoiceProfiles.setOrder(prefs, ids);
    updateMoves();
    int movedResId =
        (step < 0) ? R.string.voice_profile_moved_above : R.string.voice_profile_moved_below;
    getListView()
        .announceForAccessibility(
            getString(movedResId, VoiceProfileNames.nameOf(requireContext(), prefs, neighbour)));
  }

  /** Nothing moves above Meridian default or below the last profile. */
  private void updateMoves() {
    if (moveUp == null || moveDown == null) {
      return;
    }
    List<String> ids = VoiceProfiles.ids(prefs);
    int position = ids.indexOf(id);
    moveUp.setEnabled(position > 0);
    moveDown.setEnabled(position >= 0 && position < ids.size() - 1);
  }

  private VoiceProfile profile() {
    return VoiceProfiles.read(prefs, id);
  }

  private void addName(Context context, PreferenceScreen screen) {
    Preference name = new AccessibilitySuitePreference(context);
    name.setTitle(R.string.title_pref_voice_profile_name);
    name.setSummary(VoiceProfileNames.nameOf(context, prefs, id));
    name.setPersistent(false);
    name.setIconSpaceReserved(false);
    if (!isDefault()) {
      // Meridian's default has a fixed name.
      name.setOnPreferenceClickListener(
          preference -> {
            askForName(preference);
            return true;
          });
    }
    screen.addPreference(name);
  }

  private void askForName(Preference namePref) {
    Context context = requireContext();
    VoiceProfilesFragment.askForName(
        context,
        prefs,
        R.string.title_pref_voice_profile_name,
        id,
        VoiceProfileNames.nameOf(context, prefs, id),
        name -> {
          if (VoiceProfiles.rename(prefs, id, name, getString(R.string.voice_profile_default))) {
            String saved = profile().name();
            namePref.setSummary(saved);
            requireActivity().setTitle(saved);
          }
        });
  }

  private void addEngine(Context context, PreferenceScreen screen) {
    restoreDongLaoWithoutRole(context);
    List<String> engines = enginesForProfile(context);
    String current = profile().engine();
    if (isDefault()) {
      current = FailoverTextToSpeech.getSelectedEngine(context);
      if (current == null) {
        current = "";
      }
      defaultEngine = current;
    }
    List<CharSequence> entries = new ArrayList<>();
    List<CharSequence> values = new ArrayList<>();
    for (String engine : engines) {
      entries.add(FailoverTextToSpeech.getEngineDisplayName(context, engine));
      values.add(engine);
    }
    if (!current.isEmpty() && !engines.contains(current)) {
      entries.add(getString(R.string.voice_profile_not_installed, current));
      values.add(current);
    }
    ListPreference enginePref =
        addList(context, screen, settingKey(VoiceProfiles.ENGINE), R.string.title_pref_tts_engine);
    enginePrefRef = enginePref;
    enginePref.setEntries(entries.toArray(new CharSequence[0]));
    enginePref.setEntryValues(values.toArray(new CharSequence[0]));
    enginePref.setSummary("%s");
    if (isDefault()) {
      enginePref.setPersistent(false);
      enginePref.setValue(current);
      enginePref.setOnPreferenceChangeListener(
          (preference, newValue) -> {
            String engine = (String) newValue;
            if (InternalDongLaoTts.isEngine(engine)) {
              if (!InternalDongLaoTts.allowed(requireContext())) return false;
              InternalDongLaoTts.saveFallback(prefs, id, defaultEngine,
                  prefs.getString(VoiceSwitching.selectedKey(defaultEngine), ""), "");
              String previous = defaultEngine;
              checkDongLaoPack(() -> {
                if (!previous.equals(defaultEngine)) return;
                defaultEngine = engine;
                prefs.edit().putString(settingKey(VoiceProfiles.ENGINE), engine).apply();
                enginePref.setValue(engine);
                loadVoices(engine);
              });
              return false;
            }
            cancelDongLaoPackCheck();
            if (InternalAiTts.isAiEngine(engine)) {
              int q = InternalAiTts.getProfileQuality(prefs, null);
              if (!com.google.android.accessibility.talkback.aitts.AiVoiceModels.INSTANCE.isQualityInstalled(requireContext(), q)) {
                com.google.android.accessibility.talkback.licensing.OnDemandAssetPrompt.confirmAction(
                    requireActivity(),
                    "Giọng đọc AI",
                    com.google.android.accessibility.talkback.licensing.OnDemandAssetPrompt.approxAiTtsSizeMb(q),
                    () -> {
                      defaultEngine = engine;
                      prefs.edit().putString(settingKey(VoiceProfiles.ENGINE), engine).apply();
                      enginePref.setValue(engine);
                      InternalAiTts.ensureTtsModelDownloading(requireContext(), q);
                      loadVoices(engine);
                    });
                return false;
              }
            }
            defaultEngine = engine;
            prefs.edit().putString(settingKey(VoiceProfiles.ENGINE), engine).apply();
            enginePref.setValue(engine);
            loadVoices(engine);
            return false;
          });
      return;
    }
    enginePref.setOnPreferenceChangeListener(
        (preference, newValue) -> {
          String engine = (String) newValue;
          if (InternalDongLaoTts.isEngine(engine)) {
            if (!InternalDongLaoTts.allowed(requireContext())) return false;
            VoiceProfile old = profile();
            InternalDongLaoTts.saveFallback(prefs, id, old.engine(), old.voice(), old.language());
          }
          Runnable applyEngine = () -> {
            // Another engine has other languages and voices. All three are saved together, so that a
            // profile in use changes engine once, rather than first setting the old engine's voice.
            prefs
                .edit()
                .putString(VoiceProfiles.key(id, VoiceProfiles.ENGINE), engine)
                .putString(VoiceProfiles.key(id, VoiceProfiles.LANGUAGE), "")
                .putString(VoiceProfiles.key(id, VoiceProfiles.VOICE), "")
                .apply();
            // Saved already, so these only show the new values.
            enginePref.setValue(engine);
            languagePref.setValue("");
            voicePref.setValue("");
            loadVoices(engine);
          };
          if (InternalDongLaoTts.isEngine(engine)) {
            String previous = profile().engine();
            checkDongLaoPack(() -> {
              if (!previous.equals(profile().engine())) return;
              if (InternalDongLaoTts.isEngine(previous)) loadVoices(engine);
              else applyEngine.run();
            });
            return false;
          }
          cancelDongLaoPackCheck();
          if (InternalAiTts.isAiEngine(engine)) {
            int q = InternalAiTts.getProfileQuality(prefs, id);
            if (!com.google.android.accessibility.talkback.aitts.AiVoiceModels.INSTANCE.isQualityInstalled(requireContext(), q)) {
              com.google.android.accessibility.talkback.licensing.OnDemandAssetPrompt.confirmAction(
                  requireActivity(),
                  "Giọng đọc AI",
                  com.google.android.accessibility.talkback.licensing.OnDemandAssetPrompt.approxAiTtsSizeMb(q),
                  () -> {
                    InternalAiTts.ensureTtsModelDownloading(requireContext(), q);
                    applyEngine.run();
                  });
              return false;
            }
          }
          applyEngine.run();
          return false;
        });
  }

  private List<String> enginesForProfile(Context context) {
    List<String> engines = FailoverTextToSpeech.getInstalledTtsEngines(context.getPackageManager());
    if (InternalDongLaoTts.allowed(context)) engines.add(InternalDongLaoTts.ENGINE_ID);
    return engines;
  }

  private void restoreDongLaoWithoutRole(Context context) {
    if (InternalDongLaoTts.allowed(context)) return;
    if (isDefault()) {
      if (InternalDongLaoTts.isEngine(prefs.getString(settingKey(VoiceProfiles.ENGINE), ""))) {
        prefs.edit().putString(settingKey(VoiceProfiles.ENGINE),
            InternalDongLaoTts.fallbackEngine(prefs, id)).apply();
      }
    } else {
      VoiceProfile old = profile();
      if (InternalDongLaoTts.isEngine(old.engine())) {
        VoiceProfile local = InternalDongLaoTts.localProfile(context, old);
        prefs.edit().putString(settingKey(VoiceProfiles.ENGINE), local.engine())
            .putString(settingKey(VoiceProfiles.LANGUAGE), local.language())
            .putString(settingKey(VoiceProfiles.VOICE), local.voice()).apply();
      }
    }
  }

  private void refreshDongLaoChoices() {
    if (!isAdded() || enginePrefRef == null) return;
    Context context = requireContext();
    restoreDongLaoWithoutRole(context);
    List<String> engines = enginesForProfile(context);
    String current = isDefault() ? FailoverTextToSpeech.getSelectedEngine(context) : profile().engine();
    if (current == null) current = "";
    List<CharSequence> names = new ArrayList<>();
    List<CharSequence> values = new ArrayList<>();
    for (String engine : engines) {
      names.add(FailoverTextToSpeech.getEngineDisplayName(context, engine));
      values.add(engine);
    }
    if (!current.isEmpty() && !engines.contains(current)) {
      names.add(getString(R.string.voice_profile_not_installed, current));
      values.add(current);
    }
    enginePrefRef.setEntries(names.toArray(new CharSequence[0]));
    enginePrefRef.setEntryValues(values.toArray(new CharSequence[0]));
    enginePrefRef.setValue(current);
    if (isDefault()) defaultEngine = current;
    if (!current.equals(activeEngineForVoices)) {
      if (languagePref != null) languagePref.setValue(profile().language());
      if (!isDefault() && voicePref != null) voicePref.setValue(profile().voice());
      loadVoices(current);
    }
    if (InternalDongLaoTts.isEngine(current)) {
      updateDongLaoPackSummary();
      maybeCheckDongLaoPack();
    } else if (dongLaoCheckInProgress && !InternalDongLaoTts.allowed(context)) {
      cancelDongLaoPackCheck();
    }
  }

  private ListPreference addList(
      Context context, PreferenceScreen screen, String key, int titleResId) {
    ListPreference list = new AccessibilitySuiteListPreference(context);
    list.setKey(key);
    list.setDefaultValue("");
    list.setTitle(titleResId);
    list.setDialogTitle(titleResId);
    list.setIconSpaceReserved(false);
    screen.addPreference(list);
    return list;
  }

  /** The preference key of a profile's seek bar row, without the "_seekbar" suffix. */
  public static String seekBarKey(String profileId, String field) {
    return VoiceProfiles.key(profileId, field);
  }

  private void addSeekBar(
      SeekBarPreference seekBar,
      PreferenceScreen screen,
      String field,
      int titleResId,
      int min,
      int max,
      IntFunction<String> toPrefValue) {
    seekBar.setKey(seekBarKey(id, field) + "_seekbar");
    seekBar.setPersistent(false);
    seekBar.setTitle(titleResId);
    seekBar.setMin(min);
    seekBar.setMax(max);
    seekBar.setIconSpaceReserved(false);
    seekBar.setOnPreferenceChangeListener(
        (preference, newValue) -> {
          prefs
              .edit()
              .putString(settingKey(field), toPrefValue.apply((Integer) newValue))
              .apply();
          return true;
        });
    screen.addPreference(seekBar);
  }

  private void updateSeekBars() {
    if (!isDefault() && !VoiceProfiles.ids(prefs).contains(id)) {
      return;
    }
    if (isDefault()) {
      setSeekBarValue(
          VoiceProfiles.VOLUME,
          SharedPreferencesUtils.getIntFromStringPref(
              prefs,
              getResources(),
              R.string.pref_speech_volume_key,
              R.string.pref_speech_volume_default));
      setSeekBarValue(
          VoiceProfiles.RATE,
          TextToSpeechSettingsFragment.toPercent(
              SharedPreferencesUtils.getFloatFromStringPref(
                  prefs,
                  getResources(),
                  R.string.pref_speech_rate_key,
                  R.string.pref_speech_rate_default)));
      setSeekBarValue(
          VoiceProfiles.PITCH,
          TextToSpeechSettingsFragment.toPercent(
              SharedPreferencesUtils.getFloatFromStringPref(
                  prefs,
                  getResources(),
                  R.string.pref_speech_pitch_key,
                  R.string.pref_speech_pitch_default)));
      return;
    }
    VoiceProfile profile = profile();
    setSeekBarValue(VoiceProfiles.VOLUME, profile.volume());
    setSeekBarValue(VoiceProfiles.RATE, TextToSpeechSettingsFragment.toPercent(profile.rate()));
    setSeekBarValue(VoiceProfiles.PITCH, TextToSpeechSettingsFragment.toPercent(profile.pitch()));
  }

  private void setSeekBarValue(String field, int value) {
    Preference preference = findPreference(VoiceProfiles.key(id, field) + "_seekbar");
    if (preference instanceof SeekBarPreference bar) {
      bar.setValue(value);
    }
  }

  /** Starts {@code engine} to list its voices, which fill the language and voice lists. */
  private void loadVoices(String engine) {
    shutDownTts();
    activeEngineForVoices = (engine == null) ? "" : engine;
    boolean isAi = InternalAiTts.isAiEngine(activeEngineForVoices);
    boolean isDongLao = InternalDongLaoTts.isEngine(activeEngineForVoices)
        && InternalDongLaoTts.allowed(requireContext());
    if (aiQualityPref != null) {
      aiQualityPref.setVisible(isAi);
      if (isAi) {
        aiQualityPref.setValue(
            String.valueOf(InternalAiTts.getProfileQuality(prefs, isDefault() ? null : id)));
      }
    }
    if (dongLaoQualityPref != null) {
      dongLaoQualityPref.setVisible(isDongLao);
      if (isDongLao) {
        updateDongLaoQualitySummary();
      }
    }
    if (cloneVoicePref != null) {
      cloneVoicePref.setVisible(isAi || (InternalDongLaoTts.isEngine(activeEngineForVoices)
          && InternalDongLaoTts.allowed(requireContext()) && DongLaoTeacherPack.isInstalled(requireContext())));
    }
    if (isAi) {
      updateAiEngineProgressSummary(
          InternalAiTts.getDownloadStatusText(requireContext()),
          InternalAiTts.isTtsModelReady(requireContext()));
      voices = new ArrayList<>(InternalAiTts.getVoices(requireContext()));
      updateVoiceLists(profile().language());
      return;
    }
    updateAiEngineProgressSummary(null, true);
    if (InternalDongLaoTts.isEngine(activeEngineForVoices)) {
      voices = new ArrayList<>(InternalDongLaoTts.voices(requireContext()));
      updateVoiceLists(profile().language());
      return;
    }
    voices = null;
    updateVoiceLists(profile().language());
    if (activeEngineForVoices.isEmpty()) {
      return;
    }
    int generation = ++ttsGeneration;
    // An engine that can't be started reports so from inside the constructor, before tts is set,
    // so the result is handled once the constructor has returned.
    tts =
        new TextToSpeech(
            requireContext().getApplicationContext(),
            status -> mainHandler.post(() -> onTtsReady(generation, status)),
            engine);
  }

  private void onTtsReady(int generation, int status) {
    if (generation != ttsGeneration || tts == null || !isAdded()) {
      return;
    }
    if (status != TextToSpeech.SUCCESS) {
      shutDownTts();
      voices = new ArrayList<>();
      updateVoiceLists(profile().language());
      return;
    }
    listingSince = SystemClock.uptimeMillis();
    listVoices(generation);
  }

  /**
   * Lists the engine's voices into the language and voice lists, and lists them again for {@link
   * #VOICE_LISTING_MS}, as an engine that has just started can list some or all of its voices
   * seconds later. The lists show as loading until the engine lists a voice.
   */
  private void listVoices(int generation) {
    TextToSpeech tts = this.tts;
    if (generation != ttsGeneration || tts == null || !isAdded()) {
      return;
    }
    List<Voice> loaded = new ArrayList<>();
    try {
      Set<Voice> engineVoices = tts.getVoices();
      if (engineVoices != null) {
        for (Voice voice : engineVoices) {
          // An engine may leave out a voice's language, which every list here needs.
          if (voice == null || voice.getName() == null || voice.getLocale() == null) {
            continue;
          }
          Set<String> features = voice.getFeatures();
          if (features == null
              || !features.contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED)) {
            loaded.add(voice);
          }
        }
      }
    } catch (RuntimeException e) {
      // The engine may have stopped.
      LogUtils.e(TAG, "Failed to list voices: %s", e.toString());
    }
    loaded.sort(
        Comparator.comparing((Voice voice) -> voice.getLocale().getDisplayName())
            .thenComparing(Voice::getName));
    boolean done = SystemClock.uptimeMillis() - listingSince >= VOICE_LISTING_MS;
    if ((!loaded.isEmpty() || done) && !sameVoices(loaded, voices)) {
      voices = loaded;
      updateVoiceLists(profile().language());
    }
    if (done) {
      shutDownTts();
    } else {
      mainHandler.postDelayed(() -> listVoices(generation), VOICE_LISTING_INTERVAL_MS);
    }
  }

  private static boolean sameVoices(List<Voice> listed, @Nullable List<Voice> shown) {
    if (shown == null || listed.size() != shown.size()) {
      return false;
    }
    for (int i = 0; i < listed.size(); i++) {
      if (!listed.get(i).getName().equals(shown.get(i).getName())) {
        return false;
      }
    }
    return true;
  }

  private void shutDownTts() {
    if (tts != null) {
      try {
        tts.shutdown();
      } catch (RuntimeException e) {
        // Already stopped.
      }
      tts = null;
    }
  }

  /** Fills the language list, and the voice list with the voices in {@code language}. */
  private void updateVoiceLists(String language) {
    if (voicePref == null) {
      return;
    }
    List<Voice> voices = this.voices;
    if (languagePref != null) {
      languagePref.setEnabled(voices != null);
    }
    voicePref.setEnabled(voices != null);
    if (voices == null) {
      if (languagePref != null) {
        languagePref.setSummary(R.string.voice_profile_loading);
      }
      voicePref.setSummary(R.string.voice_profile_loading);
      return;
    }

    if (languagePref != null) {
      Map<String, String> languages = new LinkedHashMap<>();
      languages.put("", getString(R.string.voice_profile_engine_default));
      for (Voice voice : voices) {
        languages.put(voice.getLocale().toLanguageTag(), voice.getLocale().getDisplayName());
      }
      String currentLanguage = profile().language();
      if (!languages.containsKey(currentLanguage)) {
        languages.put(
            currentLanguage,
            getString(
                R.string.voice_profile_not_installed,
                Locale.forLanguageTag(currentLanguage).getDisplayName()));
      }
      setEntries(languagePref, languages);
    }

    String effectiveLanguage = (languagePref == null) ? "" : language;
    Map<String, String> names = new LinkedHashMap<>();
    names.put("", getString(R.string.voice_profile_engine_default));
    boolean isAi = InternalAiTts.isAiEngine(activeEngineForVoices);
    for (Voice voice : voices) {
      String tag = voice.getLocale().toLanguageTag();
      boolean dongLao = InternalDongLaoTts.isEngine(activeEngineForVoices);
      String displayName = isAi
          ? InternalAiTts.getVoiceDisplayLabel(requireContext(), voice.getName())
          : dongLao ? InternalDongLaoTts.label(requireContext(), voice.getName()) : voice.getName();
      if (effectiveLanguage.isEmpty()) {
        names.put(
            voice.getName(),
            isAi || dongLao
                ? displayName
                : getString(
                    R.string.voice_profile_voice_in_language,
                    displayName,
                    voice.getLocale().getDisplayName()));
      } else if (tag.equals(effectiveLanguage)) {
        names.put(voice.getName(), displayName);
      }
    }
    String currentVoice =
        isDefault()
            ? (defaultEngine.isEmpty()
                ? ""
                : prefs.getString(VoiceSwitching.selectedKey(defaultEngine), ""))
            : profile().voice();
    if (!currentVoice.isEmpty()
        && !names.containsKey(currentVoice)
        && !hasVoice(effectiveLanguage, currentVoice)) {
      names.put(currentVoice, getString(R.string.voice_profile_not_installed, currentVoice));
    }
    if (InternalDongLaoTts.isEngine(activeEngineForVoices)) {
      Map<String, String> ordered = new LinkedHashMap<>();
      for (Map.Entry<String, String> entry : names.entrySet()) {
        if (com.google.android.accessibility.talkback.aitts.DongLaoVoices.custom(entry.getKey())) {
          ordered.put(entry.getKey(), entry.getValue());
        }
      }
      ordered.putAll(names);
      setEntries(voicePref, ordered);
      voicePref.setValue(currentVoice);
    } else {
      setEntries(voicePref, names);
    }
    if (isDefault()) {
      voicePref.setValue(currentVoice);
    }
  }

  /** Whether the engine has {@code voice}, in {@code language} unless that is empty. */
  private boolean hasVoice(String language, String voice) {
    List<Voice> voices = this.voices;
    if (voices == null) {
      return true;
    }
    for (Voice candidate : voices) {
      if (candidate.getName().equals(voice)
          && (language.isEmpty() || candidate.getLocale().toLanguageTag().equals(language))) {
        return true;
      }
    }
    return false;
  }

  private static void setEntries(ListPreference list, Map<String, String> entries) {
    list.setEntries(entries.values().toArray(new CharSequence[0]));
    list.setEntryValues(entries.keySet().toArray(new CharSequence[0]));
    list.setSummary("%s");
  }

  private void confirmDelete() {
    String name = VoiceProfileNames.nameOf(requireContext(), prefs, id);
    new AlertDialog.Builder(requireContext())
        .setMessage(getString(R.string.voice_profile_delete_confirm, name))
        .setPositiveButton(
            R.string.voice_profile_delete,
            (dialog, which) -> {
              VoiceProfiles.delete(prefs, id);
              requireActivity().getOnBackPressedDispatcher().onBackPressed();
            })
        .setNegativeButton(android.R.string.cancel, null)
        .show();
  }
}

