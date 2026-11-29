/*
 * Copyright 2018 Google Inc.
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

import android.content.ContentResolver;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.DialogInterface;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager.NameNotFoundException;
import android.content.res.Resources;
import android.database.ContentObserver;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.provider.Settings;
import android.widget.Toast;
import androidx.fragment.app.FragmentManager;
import androidx.preference.ListPreference;
import androidx.preference.Preference;
import androidx.preference.Preference.OnPreferenceChangeListener;
import androidx.preference.TwoStatePreference;
import com.google.android.accessibility.talkback.R;
import com.google.android.accessibility.talkback.TalkBackService;
import com.google.android.accessibility.talkback.flags.FeatureFlagReader;
import com.google.android.accessibility.talkback.report.LatencyMeasurementSession;
import com.google.android.accessibility.utils.AccessibilityEventUtils;
import com.google.android.accessibility.utils.AccessibilityMessageFormat;
import com.google.android.accessibility.utils.BuildVersionUtils;
import com.google.android.accessibility.utils.FeatureSupport;
import com.google.android.accessibility.utils.output.LowLatencyAudio;
import com.google.android.accessibility.utils.FormFactorUtils;
import com.google.android.accessibility.utils.LatencyExperiments;
import com.google.android.accessibility.utils.SharedPreferencesUtils;
import com.google.android.accessibility.utils.material.A11yAlertDialogWrapper;
import com.google.android.libraries.accessibility.utils.log.LogUtils;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import java.util.List;
import org.checkerframework.checker.nullness.qual.Nullable;

/** Fragment holding a set of developer preferences. */
public class DeveloperPrefFragment extends TalkbackBaseFragment {

  private static final String TAG = "DeveloperPrefFragment";
  private String versionInfo;

  /** Preferences managed by this activity. */
  private SharedPreferences prefs;

  private Context context;
  private FragmentManager fragmentManager;

  /** AlertDialog to ask if user really wants to disable explore by touch. */
  private A11yAlertDialogWrapper exploreByTouchDialog;

  /** Flag whether content-observer is watching system touch-explore setting. */
  private boolean contentObserverRegistered = false;

  public DeveloperPrefFragment() {
    super(R.xml.developer_preferences);
  }

  @Override
  public CharSequence getTitle() {
    return getText(R.string.title_pref_category_developer_settings);
  }

  @Override
  public @Nullable CharSequence getSubTitle() {
    return shouldShowVersionInSubtitle() ? versionInfo : null;
  }

  @Override
  public void onCreatePreferences(Bundle savedInstanceState, String rootKey) {
    super.onCreatePreferences(savedInstanceState, rootKey);
    context = getContext();
    fragmentManager = getActivity().getSupportFragmentManager();
    prefs = SharedPreferencesUtils.getSharedPreferences(context);

    initVersionInfo();

    // Remove preferences for features that are not supported by device.
    initTouchExplorationPreference();
    initLatencyPreparationPreferences();
    Preference recalibrateAudioPref = findPreference("pref_recalibrate_audio_path");
    Preference audioProfilePref = findPreference("pref_audio_path_manual_profile");
    if (recalibrateAudioPref != null) {
      recalibrateAudioPref.setOnPreferenceClickListener(preference -> {
        LowLatencyAudio.recalibrateAudioPathNow(requireContext());
        updateAudioProfileSummary(audioProfilePref);
        return true;
      });
    }
    if (audioProfilePref != null) {
      updateAudioProfileSummary(audioProfilePref);
      audioProfilePref.setOnPreferenceClickListener(preference -> {
        showAudioProfileDialog(preference);
        return true;
      });
    }
    TwoStatePreference smallBufferPref = findPreference(LowLatencyAudio.PREF_SMALL_AUDIO_BUFFER);
    if (smallBufferPref != null) {
      smallBufferPref.setChecked(LowLatencyAudio.isSmallAudioBufferEnabled(requireContext()));
      smallBufferPref.setOnPreferenceChangeListener(
          (preference, newValue) -> {
            LowLatencyAudio.setSmallAudioBufferEnabled(
                requireContext(), Boolean.TRUE.equals(newValue));
            return true;
          });
    }
    DiagnosticsPreferenceActions.bindBatteryPreferences(this);
    if (!BuildVersionUtils.isAtLeastT()) {
      getPreferenceScreen().removePreferenceRecursively(LatencyExperiments.STATIONARY_TOUCH_DELAY_KEY);
      getPreferenceScreen()
          .removePreferenceRecursively(LatencyExperiments.Feature.FAST_DOUBLE_TAP.key);
    }
    Preference session = findPreference("pref_latency_start_session");
    if (session != null) {
      session.setEnabled(!LatencyMeasurementSession.isRunning());
      if (LatencyMeasurementSession.isRunning()) {
        session.setSummary(R.string.message_latency_session_running);
      }
      session.setOnPreferenceClickListener(preference -> {
        if (LatencyMeasurementSession.isRunning()) {
          return true;
        }
        preference.setEnabled(false);
        preference.setSummary(R.string.message_latency_session_running);
        LatencyMeasurementSession.startTimedMeasurement(context);
        return true;
      });
    }

    final @Nullable Preference prefVersion =
        findPreference(getString(R.string.pref_developer_version_code_key));
    if (!shouldShowVersionInSubtitle() && (prefVersion != null) && (versionInfo != null)) {
      prefVersion.setSummary(versionInfo);
    } else {
      getPreferenceScreen().removePreference(prefVersion);
    }

    final @Nullable TwoStatePreference multipleGestureSetPref =
        findPreference(getString(R.string.pref_multiple_gesture_set_key));
    if (multipleGestureSetPref != null) {
      if (FeatureSupport.supportMultipleGestureSet()
          && FeatureFlagReader.useMultipleGestureSet(context)) {
        multipleGestureSetPref.setOnPreferenceChangeListener(
            (preference, newValue) -> {
              final SharedPreferences.Editor prefEditor = prefs.edit();
              // Reset gesture set to set 0
              prefEditor
                  .remove(context.getResources().getString(R.string.pref_gesture_set_key))
                  .apply();
              return true;
            });
      } else {
        getPreferenceScreen().removePreference(multipleGestureSetPref);
      }
    }
  }

  /** Keeps the speech-preparation switches available only while latency extras are enabled. */
  private void initLatencyPreparationPreferences() {
    final @Nullable TwoStatePreference disableLatencyExtras =
        findPreference(getString(R.string.pref_disable_latency_extras_key));
    final @Nullable Preference prepareAdjacent = findPreference("pref_prepare_adjacent_speech");
    final @Nullable Preference prepareSecondAhead =
        findPreference("pref_prepare_second_ahead_speech");
    if (disableLatencyExtras == null) {
      return;
    }
    final Runnable updatePreparationEnabled =
        () -> {
          boolean enabled = !disableLatencyExtras.isChecked();
          for (String key : new String[] {"pref_latency_pcm_adjacent", "pref_latency_pcm_second"}) {
            Preference option = findPreference(key);
            if (option != null) option.setEnabled(enabled);
          }
          if (prepareAdjacent != null) {
            prepareAdjacent.setEnabled(enabled);
          }
          if (prepareSecondAhead != null) {
            prepareSecondAhead.setEnabled(enabled);
          }
        };
    updatePreparationEnabled.run();
    disableLatencyExtras.setOnPreferenceChangeListener(
        (preference, newValue) -> {
          boolean enabled = !((Boolean) newValue);
          for (String key : new String[] {"pref_latency_pcm_adjacent", "pref_latency_pcm_second"}) {
            Preference option = findPreference(key);
            if (option != null) option.setEnabled(enabled);
          }
          if (prepareAdjacent != null) {
            prepareAdjacent.setEnabled(enabled);
          }
          if (prepareSecondAhead != null) {
            prepareSecondAhead.setEnabled(enabled);
          }
          return true;
        });
  }

  private static boolean shouldShowVersionInSubtitle() {
    // Watch does not have action bar.
    // TV does have an action bar but it doesn't support a subtitle.
    return !FeatureSupport.supportSettingsTheme()
        && !FormFactorUtils.isAndroidWear()
        && !FormFactorUtils.isAndroidTv();
  }

  private void initVersionInfo() {
    versionInfo = null;

    // Shows TalkBack's abbreviated version number in the action bar.
    try {
      PackageInfo packageInfo =
          context.getPackageManager().getPackageInfo(context.getPackageName(), 0);
      if (packageInfo != null) {
        long versionCode =
            FeatureSupport.supportLongVersionCode()
                ? packageInfo.getLongVersionCode()
                : packageInfo.versionCode;
        versionInfo =
            getString(
                R.string.talkback_preferences_subtitle,
                packageInfo.versionName + " (" + versionCode + ")");
      }
    } catch (NameNotFoundException e) {
      LogUtils.e(TAG, "Can't find PackageInfo by the package name.");
    }
  }

  @Override
  public void onResume() {
    super.onResume();
    LatencyMeasurementSession.setCompletionListener(this::onLatencyMeasurementCompleted);
    updateAudioProfileSummary(findPreference("pref_audio_path_manual_profile"));

    // Monitor the touch-explore system-setting.
    @Nullable TalkBackService talkBackService = TalkBackService.getInstance();
    if (talkBackService == null || !talkBackService.supportsTouchScreen()) {
      return;
    }

    Uri uri = Settings.Secure.getUriFor(Settings.Secure.TOUCH_EXPLORATION_ENABLED);
    context.getContentResolver().registerContentObserver(uri, false, touchExploreObserver);
    contentObserverRegistered = true;
  }

  @Override
  public void onPause() {
    LatencyMeasurementSession.setCompletionListener(null);
    // Stop monitoring the touch-explore system-setting.
    if (contentObserverRegistered) {
      context.getContentResolver().unregisterContentObserver(touchExploreObserver);
    }

    super.onPause();
  }

  private void onLatencyMeasurementCompleted(String report) {
    Preference session = findPreference("pref_latency_start_session");
    if (session != null) {
      session.setEnabled(true);
      session.setSummary(null);
    }
    if (!isAdded() || !isResumed() || context == null) {
      return;
    }
    A11yAlertDialogWrapper.materialDialogBuilder(context)
        .setTitle(R.string.title_latency_session_results)
        .setMessage(report)
        .setNeutralButton(
            android.R.string.copy,
            (dialog, which) -> {
              ClipboardManager clipboard = context.getSystemService(ClipboardManager.class);
              if (clipboard != null) {
                clipboard.setPrimaryClip(
                    ClipData.newPlainText(
                        getString(R.string.title_latency_session_results), report));
                Toast.makeText(context, R.string.message_diagnostics_copied, Toast.LENGTH_SHORT)
                    .show();
              }
            })
        .setPositiveButton(android.R.string.ok, null)
        .create()
        .show();
  }

  //////////////////////////////////////////////////////////////////////////////////////////////
  // Touch-explore preference methods.

  private final ContentObserver touchExploreObserver =
      new ContentObserver(new Handler()) {
        @Override
        public void onChange(boolean selfChange) {
          if (selfChange) {
            return;
          }

          // The actual state of touch exploration has changed.
          updateTouchExplorationDisplay();
        }
      };

  /** Assigns the appropriate intent to the touch exploration preference. */
  private void initTouchExplorationPreference() {
    final TwoStatePreference prefTouchExploration =
        (TwoStatePreference) findPreference(getString(R.string.pref_explore_by_touch_reflect_key));
    if (prefTouchExploration == null) {
      return;
    }

    // Ensure that changes to the reflected preference's checked state never
    // trigger content observers.
    prefTouchExploration.setPersistent(false);

    // Synchronize the reflected state.
    updateTouchExplorationDisplay();

    // Set up listeners that will keep the state synchronized.
    prefTouchExploration.setOnPreferenceChangeListener(touchExplorationChangeListener);

    // Initialize preference dialog
    exploreByTouchDialog =
        A11yAlertDialogWrapper.materialDialogBuilder(context, fragmentManager)
            .setTitle(R.string.dialog_title_disable_exploration)
            .setMessage(R.string.dialog_message_disable_exploration)
            .setNegativeButton(android.R.string.cancel, null)
            .setOnCancelListener(null)
            .setPositiveButton(
                android.R.string.ok,
                (DialogInterface dialog, int which) -> {
                  if (setTouchExplorationRequested(false)) {
                    prefTouchExploration.setChecked(false);
                  }
                })
            .create();
  }

  /**
   * Updates the preferences state to match the actual state of touch exploration. This is called
   * once when the preferences activity launches and again whenever the actual state of touch
   * exploration changes.
   */
  private void updateTouchExplorationDisplay() {
    TwoStatePreference prefTouchExploration =
        (TwoStatePreference) findPreference(getString(R.string.pref_explore_by_touch_reflect_key));
    if (prefTouchExploration == null) {
      return;
    }

    ContentResolver resolver = context.getContentResolver();
    Resources res = getResources();
    SharedPreferences prefs = SharedPreferencesUtils.getSharedPreferences(context);

    boolean requestedState =
        SharedPreferencesUtils.getBooleanPref(
            prefs, res, R.string.pref_explore_by_touch_key, R.bool.pref_explore_by_touch_default);
    boolean reflectedState = prefTouchExploration.isChecked();
    boolean actualState =
        TalkBackService.isServiceActive() ? isTouchExplorationEnabled(resolver) : requestedState;

    // If touch exploration is actually off and we requested it on, the user
    // must have declined the "Enable touch exploration" dialog. Update the
    // requested value to reflect this.
    if (requestedState != actualState) {
      LogUtils.d(TAG, "Set touch exploration preference to reflect actual state %b", actualState);
      SharedPreferencesUtils.putBooleanPref(
          prefs, res, R.string.pref_explore_by_touch_key, actualState);
    }

    // Ensure that the check box preference reflects the requested state,
    // which was just synchronized to match the actual state.
    if (reflectedState != actualState) {
      prefTouchExploration.setChecked(actualState);
    }
  }

  private final OnPreferenceChangeListener touchExplorationChangeListener =
      new OnPreferenceChangeListener() {
        @Override
        public boolean onPreferenceChange(Preference preference, Object newValue) {
          final boolean requestedState = Boolean.TRUE.equals(newValue);

          // If the user is trying to turn touch exploration off, show
          // a confirmation dialog and don't change anything.
          if (!requestedState) {
            exploreByTouchDialog.show();
            return false;
          }

          return setTouchExplorationRequested(true); // requestedState
        }
      };

  /**
   * Updates the preference that controls whether TalkBack will attempt to request Explore by Touch.
   *
   * @param requestedState The state requested by the user.
   * @return Whether to update the reflected state.
   */
  private boolean setTouchExplorationRequested(boolean requestedState) {

    final SharedPreferences prefs = SharedPreferencesUtils.getSharedPreferences(context);

    // Update the "requested" state. This will trigger a listener in
    // TalkBack that changes the "actual" state.
    SharedPreferencesUtils.putBooleanPref(
        prefs, getResources(), R.string.pref_explore_by_touch_key, requestedState);

    // If TalkBack is inactive, we should immediately reflect the change in
    // "requested" state.
    if (!TalkBackService.isServiceActive()) {
      return true;
    }

    TalkBackService talkBackService = TalkBackService.getInstance();
    if (requestedState && talkBackService != null && talkBackService.shouldShowTutorial()) {
      talkBackService.showTutorial();
    }

    // If accessibility is on, we should wait for the "actual" state to
    // change, then reflect that change. If the user declines the system's
    // touch exploration dialog, the "actual" state will not change and
    // nothing needs to happen.
    LogUtils.d(TAG, "TalkBack active, waiting for EBT request to take effect");
    return false;
  }

  private static boolean isTouchExplorationEnabled(ContentResolver resolver) {
    return Settings.Secure.getInt(resolver, Settings.Secure.TOUCH_EXPLORATION_ENABLED, 0) == 1;
  }

  // TODO: Separate function for duplicate OnPreferenceChangeListener code.

  // TODO: Separate function for duplicate OnPreferenceChangeListener code.



  private String getSpeedTierLabel(int speedTier) {
    switch (speedTier) {
      case LowLatencyAudio.SPEED_TIER_VERY_FAST:
        return getString(R.string.audio_profile_speed_very_fast);
      case LowLatencyAudio.SPEED_TIER_FAST:
        return getString(R.string.audio_profile_speed_fast);
      case LowLatencyAudio.SPEED_TIER_MODERATE:
        return getString(R.string.audio_profile_speed_moderate);
      case LowLatencyAudio.SPEED_TIER_SLIGHTLY_SLOW:
        return getString(R.string.audio_profile_speed_slightly_slow);
      default:
        return getString(R.string.audio_profile_speed_slow);
    }
  }

  private String formatAudioProfileOption(LowLatencyAudio.AudioProfileOption option) {
    return getString(
        R.string.audio_profile_option_numbered,
        option.getDisplayNumber(),
        getSpeedTierLabel(option.getSpeedTier()));
  }

  private void updateAudioProfileSummary(@Nullable Preference pref) {
    if (pref == null || !isAdded()) {
      return;
    }
    Context ctx = requireContext();
    boolean manual = LowLatencyAudio.isManualAudioProfileMode(ctx);
    int savedProfile = LowLatencyAudio.getSavedAudioProfile(ctx);
    List<LowLatencyAudio.AudioProfileOption> options =
        LowLatencyAudio.getAvailableAudioProfiles(ctx);
    LowLatencyAudio.AudioProfileOption active = null;
    for (LowLatencyAudio.AudioProfileOption option : options) {
      if (option.getProfileId() == savedProfile) {
        active = option;
        break;
      }
    }
    if (active == null) {
      pref.setSummary(
          manual
              ? getString(R.string.summary_pref_audio_path_manual_profile)
              : getString(R.string.audio_profile_option_auto));
      return;
    }
    String label = formatAudioProfileOption(active);
    pref.setSummary(
        getString(
            manual ? R.string.audio_profile_summary_manual : R.string.audio_profile_summary_auto,
            label));
  }

  private void showAudioProfileDialog(Preference pref) {
    Context ctx = requireContext();
    if (!LowLatencyAudio.hasAudioProbeResults(ctx)) {
      LowLatencyAudio.recalibrateAudioPathNow(ctx);
      Toast.makeText(ctx, R.string.audio_profile_probe_first_notice, Toast.LENGTH_LONG).show();
      return;
    }
    List<LowLatencyAudio.AudioProfileOption> options =
        LowLatencyAudio.getAvailableAudioProfiles(ctx);
    CharSequence[] labels = new CharSequence[options.size() + 1];
    labels[0] = getString(R.string.audio_profile_option_auto);
    boolean manual = LowLatencyAudio.isManualAudioProfileMode(ctx);
    int savedProfile = LowLatencyAudio.getSavedAudioProfile(ctx);
    int checkedItem = 0;
    for (int i = 0; i < options.size(); i++) {
      LowLatencyAudio.AudioProfileOption option = options.get(i);
      labels[i + 1] = formatAudioProfileOption(option);
      if (manual && option.getProfileId() == savedProfile) {
        checkedItem = i + 1;
      }
    }
    new MaterialAlertDialogBuilder(ctx)
        .setTitle(R.string.title_pref_audio_path_manual_profile)
        .setSingleChoiceItems(
            labels,
            checkedItem,
            (dialog, which) -> {
              if (which == 0) {
                LowLatencyAudio.enableAutoAudioProfileMode(ctx);
              } else {
                LowLatencyAudio.AudioProfileOption chosen = options.get(which - 1);
                LowLatencyAudio.selectManualAudioProfile(ctx, chosen.getProfileId());
              }
              updateAudioProfileSummary(pref);
              dialog.dismiss();
            })
        .setNegativeButton(android.R.string.cancel, null)
        .create()
        .show();
  }
}
