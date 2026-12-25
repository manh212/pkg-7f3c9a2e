/*
 * Copyright (C) 2015 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.google.android.accessibility.talkback.contextmenu;

import static com.google.android.accessibility.talkback.Feedback.ContinuousRead.Action.START_AT_CURSOR;
import static com.google.android.accessibility.talkback.Feedback.ContinuousRead.Action.START_AT_TOP;
import static com.google.android.accessibility.talkback.Feedback.DimScreen.Action.BRIGHTEN;
import static com.google.android.accessibility.talkback.Feedback.DimScreen.Action.DIM;
import static com.google.android.accessibility.talkback.Feedback.Keyboard.Action.SHOW_KEYBOARD_SHORTCUTS_DIALOG;
import static com.google.android.accessibility.talkback.Feedback.Speech.Action.COPY_SAVED;
import static com.google.android.accessibility.talkback.Feedback.Speech.Action.REPEAT_SAVED;
import static com.google.android.accessibility.talkback.Feedback.Speech.Action.SHOW_CLIPBOARD_HISTORY;
import static com.google.android.accessibility.talkback.Feedback.Speech.Action.SHOW_HISTORY;
import static com.google.android.accessibility.talkback.Feedback.Speech.Action.SPELL_SAVED;
import static com.google.android.accessibility.talkback.Feedback.Speech.Action.TRANSLATE_SAVED;
import static com.google.android.accessibility.talkback.Feedback.UniversalSearch.Action.TOGGLE_SEARCH;
import static com.google.android.accessibility.talkback.Feedback.VoiceRecognition.Action.START_LISTENING;
import static com.google.android.accessibility.talkback.analytics.TalkBackAnalytics.TYPE_CONTEXT_MENU;
import static com.google.android.accessibility.utils.Performance.EVENT_ID_UNTRACKED;
import static com.google.android.accessibility.utils.preference.PreferencesActivity.FRAGMENT_NAME;

import android.content.Intent;
import android.content.SharedPreferences;
import android.text.TextUtils;
import android.view.MenuItem;
import androidx.annotation.StringRes;
import androidx.annotation.VisibleForTesting;
import com.google.android.accessibility.talkback.preference.TalkBackPreferencesActivity;
import com.google.android.accessibility.talkback.Feedback;
import com.google.android.accessibility.talkback.Feedback.TriggerIntent.Action;
import com.google.android.accessibility.talkback.Pipeline;
import com.google.android.accessibility.talkback.R;
import com.google.android.accessibility.talkback.appstore.PluginManager;
import com.google.android.accessibility.talkback.appstore.RecorderHostBridge;
import com.google.android.accessibility.talkback.TalkBackService;
import com.google.android.accessibility.talkback.analytics.TalkBackAnalytics;
import com.google.android.accessibility.talkback.menurules.CustomActionMenu;
import com.google.android.accessibility.talkback.preference.base.SpeechGroupFragment;
import com.google.android.accessibility.talkback.preference.base.TextToSpeechSettingsFragment;
import com.google.android.accessibility.utils.Performance.EventId;
import com.google.android.accessibility.utils.SharedPreferencesUtils;
import com.google.android.accessibility.utils.output.FeedbackItem;
import com.google.android.accessibility.utils.output.SpeechController.SpeakOptions;
import com.google.android.libraries.accessibility.utils.log.LogUtils;

/** Class for processing the clicks on menu items */
public class ContextMenuItemClickProcessor {

  private static final String TAG = "ContextMenuItemClickProcessor";

  private final TalkBackService service;
  private final Pipeline.FeedbackReturner pipeline;
  private final SharedPreferences prefs;
  private final TalkBackAnalytics analytics;

  public ContextMenuItemClickProcessor(
      TalkBackService service, Pipeline.FeedbackReturner pipeline, TalkBackAnalytics analytics) {
    this.service = service;
    this.pipeline = pipeline;
    prefs = SharedPreferencesUtils.getSharedPreferences(service);
    this.analytics = analytics;
  }

  /**
   * Checks these menu items that need ContextMenuItemClickProcessor to handle onMenuItemClicked
   * feedback.
   *
   * @param menuItem The menuItem to check if ContextMenuItemClickProcessor can handle
   *     onMenuItemClicked feedback.
   * @return {@code true} if supports item click feedback, {@code false} otherwise.
   */
  public boolean isItemSupported(MenuItem menuItem) {
    // Custom action ids may be the same as predefined menu ids in TalkBack menu, so filter
    // them by group id.
    if (menuItem == null || menuItem.getGroupId() == CustomActionMenu.CUSTOM_ACTION_GROUP_ID) {
      return false;
    }
    final int itemId = menuItem.getItemId();

    return (itemId == R.id.read_from_top)
        || (itemId == R.id.read_from_current)
        || (itemId == R.id.repeat_last_utterance)
        || (itemId == R.id.spell_last_utterance)
        || (itemId == R.id.translate_last_utterance)
        || (itemId == R.id.copy_last_utterance_to_clipboard)
        || (itemId == R.id.speech_history)
        || (itemId == R.id.favorites)
        || (itemId == R.id.clipboard_history)
        || (itemId == R.id.verbosity)
        || (itemId == R.id.audio_ducking)
        || (itemId == R.id.sound_feedback)
        || (itemId == R.id.vibration_feedback)
        || (itemId == R.id.talkback_settings)
        || (itemId == R.id.tts_settings)
        || (itemId == R.id.enable_dimming)
        || (itemId == R.id.disable_dimming)
        || (itemId == R.id.pause_backtalk)
        || (itemId == R.id.turn_off_sandfly)
        || (itemId == R.id.enable_telling_time)
        || (itemId == R.id.disable_telling_time)
        || (itemId == R.id.screen_search)
        || (itemId == R.id.voice_commands)
        || (itemId == R.id.show_keyboard_shortcuts);
  }

  public boolean onMenuItemClicked(MenuItem menuItem) {
    if (!isItemSupported(menuItem)) {
      // Let the manager handle cancellations.
      return false;
    }

    EventId eventId = EVENT_ID_UNTRACKED; // Currently not tracking performance for menu events.

    final int itemId = menuItem.getItemId();
    if (itemId == R.id.read_from_top) {
      pipeline.returnFeedback(eventId, Feedback.continuousRead(START_AT_TOP));
    } else if (itemId == R.id.read_from_current) {
      pipeline.returnFeedback(eventId, Feedback.continuousRead(START_AT_CURSOR));
    } else if (itemId == R.id.repeat_last_utterance) {
      pipeline.returnFeedback(
          eventId, Feedback.part().setSpeech(Feedback.Speech.create(REPEAT_SAVED)));
    } else if (itemId == R.id.spell_last_utterance) {
      pipeline.returnFeedback(
          eventId, Feedback.part().setSpeech(Feedback.Speech.create(SPELL_SAVED)));
    } else if (itemId == R.id.copy_last_utterance_to_clipboard) {
      pipeline.returnFeedback(
          eventId, Feedback.part().setSpeech(Feedback.Speech.create(COPY_SAVED)));
    } else if (itemId == R.id.translate_last_utterance) {
      pipeline.returnFeedback(
          eventId, Feedback.part().setSpeech(Feedback.Speech.create(TRANSLATE_SAVED)));
    } else if (itemId == R.id.speech_history) {
      boolean delivered = pipeline.returnFeedback(
          eventId, Feedback.part().setSpeech(Feedback.Speech.create(SHOW_HISTORY)));
      LogUtils.d("SpeechHistory", "SHOW_HISTORY dispatched=%s", delivered);
    } else if (itemId == R.id.favorites) {
      pipeline.returnFeedback(eventId, Feedback.part().setSpeech(
          Feedback.Speech.create(Feedback.Speech.Action.SHOW_FAVORITES)));
    } else if (itemId == R.id.clipboard_history) {
      pipeline.returnFeedback(
          eventId, Feedback.part().setSpeech(Feedback.Speech.create(SHOW_CLIPBOARD_HISTORY)));
    } else if (itemId == R.id.verbosity) {
      Intent intent = createSettingsIntent();
      intent.putExtra(FRAGMENT_NAME, SpeechGroupFragment.class.getName());
      service.startActivity(intent);
    } else if (itemId == R.id.audio_ducking) {
      if (com.google.android.accessibility.utils.output.FailoverTextToSpeech.getSpeechAudioStream(service)
          != android.media.AudioManager.STREAM_ACCESSIBILITY) {
        pipeline.returnFeedback(
            EVENT_ID_UNTRACKED,
            Feedback.speech(
                service.getString(R.string.summary_audio_ducking_accessibility_stream_only)));
      } else {
        switchValueAndEcho(
            R.string.audio_focus_state,
            R.string.pref_use_audio_focus_key,
            R.bool.pref_use_audio_focus_default);
      }
    } else if (itemId == R.id.sound_feedback) {
      switchValueAndEcho(
          R.string.sound_feedback_state,
          R.string.pref_soundback_key,
          R.bool.pref_soundback_default);
    } else if (itemId == R.id.vibration_feedback) {
      switchValueAndEcho(
          R.string.vibration_feedback_state,
          R.string.pref_vibration_key,
          R.bool.pref_vibration_default);
    } else if (itemId == R.id.talkback_settings) {
      final Intent settingsIntent = createSettingsIntent();
      service.startActivity(settingsIntent);
    } else if (itemId == R.id.tts_settings) {
      Intent intent = createSettingsIntent();
      intent.putExtra(FRAGMENT_NAME, TextToSpeechSettingsFragment.class.getName());
      service.startActivity(intent);
    } else if (itemId == R.id.enable_dimming) {
      pipeline.returnFeedback(eventId, Feedback.dimScreen(DIM));
    } else if (itemId == R.id.disable_dimming) {
      pipeline.returnFeedback(eventId, Feedback.dimScreen(BRIGHTEN));
    } else if (itemId == R.id.recorder_pause_resume) {
      RecorderHostBridge.dispatchCommand(service, "pause_resume");
    } else if (itemId == R.id.recorder_stop) {
      RecorderHostBridge.dispatchCommand(service, "stop_recording");
    } else if (PluginManager.handleDynamicMenuClick(service, itemId)) {
        } else if (itemId == R.id.pause_backtalk) {
      if (service.getPauseController() != null) {
        service.getPauseController().requestPause();
      }
    } else if (itemId == R.id.turn_off_sandfly) {
      service.showDisableTalkBackDialog();
    } else if (itemId == R.id.screen_search) {
      pipeline.returnFeedback(eventId, Feedback.universalSearch(TOGGLE_SEARCH));
    } else if (itemId == R.id.voice_commands) {
      if (!com.google.android.accessibility.talkback.appstore.MeridianAssistantIntegration.isInstalled(service)) {
        com.google.android.accessibility.talkback.appstore.OnDemandPluginPrompt.autoInstall(
            service,
            com.google.android.accessibility.talkback.appstore.FeaturePlugins.ASSISTANT,
            "Trợ lý Meridian",
            false,
            () ->
                pipeline.returnFeedback(
                    EVENT_ID_UNTRACKED,
                    Feedback.voiceRecognition(START_LISTENING, /* checkDialog= */ true)));
      } else {
        pipeline.returnFeedback(
            eventId, Feedback.voiceRecognition(START_LISTENING, /* checkDialog= */ true));
      }
    } else if (itemId == R.id.enable_telling_time) {
      onManuallyChangeSetting(R.string.pref_speak_time_key);
      SharedPreferencesUtils.putBooleanPref(
          prefs, service.getResources(), R.string.pref_speak_time_key, true);
    } else if (itemId == R.id.disable_telling_time) {
      onManuallyChangeSetting(R.string.pref_speak_time_key);
      SharedPreferencesUtils.putBooleanPref(
          prefs, service.getResources(), R.string.pref_speak_time_key, false);
    } else if (itemId == R.id.show_keyboard_shortcuts) {
      pipeline.returnFeedback(eventId, Feedback.keyboard(SHOW_KEYBOARD_SHORTCUTS_DIALOG));
    }

    return true;
  }

  private void onManuallyChangeSetting(@StringRes int key) {
    LogUtils.d(TAG, "onManuallyChangeSetting: " + service.getString(key));
    analytics.onManuallyChangeSetting(service.getString(key), TYPE_CONTEXT_MENU);
  }

  @VisibleForTesting
  protected Intent createSettingsIntent() {
    final Intent settingsIntent = new Intent(service, TalkBackPreferencesActivity.class);
    settingsIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
    settingsIntent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK);
    return settingsIntent;
  }

  /**
   * Switches key value and announces change
   *
   * @param textResId The resId of text to announce when switch value.
   * @param keyResId The resId of key to switch.
   * @param defaultResId The resId of default key value
   */
  private void switchValueAndEcho(int textResId, int keyResId, int defaultResId) {
    boolean newValue =
        !SharedPreferencesUtils.getBooleanPref(
            SharedPreferencesUtils.getSharedPreferences(service),
            service.getResources(),
            keyResId,
            defaultResId);
    SharedPreferencesUtils.putBooleanPref(
        SharedPreferencesUtils.getSharedPreferences(service),
        service.getResources(),
        keyResId,
        newValue);

    String announcement =
        service.getString(
            textResId,
            newValue
                ? service.getString(R.string.value_on)
                : service.getString(R.string.value_off));

    if (!TextUtils.isEmpty(announcement)) {
      pipeline.returnFeedback(
          EVENT_ID_UNTRACKED,
          Feedback.speech(
              announcement,
              SpeakOptions.create()
                  .setFlags(
                      FeedbackItem.FLAG_NO_HISTORY
                          | FeedbackItem.FLAG_FORCE_FEEDBACK_ALL
                          | FeedbackItem.FLAG_SKIP_DUPLICATE)));
    }
  }
}
