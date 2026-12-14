/*
 * Copyright (C) 2020 The Android Open Source Project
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
package com.google.android.accessibility.talkback.actor.voicecommands;

import static com.google.android.accessibility.talkback.Feedback.UniversalSearch.Action.TOGGLE_SEARCH;
import static com.google.android.accessibility.talkback.Interpretation.VoiceCommand.Action.VOICE_COMMAND_ALL_APPS;
import static com.google.android.accessibility.talkback.Interpretation.VoiceCommand.Action.VOICE_COMMAND_BACK;
import static com.google.android.accessibility.talkback.Interpretation.VoiceCommand.Action.VOICE_COMMAND_BRIGHTEN_SCREEN;
import static com.google.android.accessibility.talkback.Interpretation.VoiceCommand.Action.VOICE_COMMAND_COPY;
import static com.google.android.accessibility.talkback.Interpretation.VoiceCommand.Action.VOICE_COMMAND_COPY_LAST_SPOKEN_UTTERANCE;
import static com.google.android.accessibility.talkback.Interpretation.VoiceCommand.Action.VOICE_COMMAND_CUT;
import static com.google.android.accessibility.talkback.Interpretation.VoiceCommand.Action.VOICE_COMMAND_DELETE;
import static com.google.android.accessibility.talkback.Interpretation.VoiceCommand.Action.VOICE_COMMAND_DIM_SCREEN;
import static com.google.android.accessibility.talkback.Interpretation.VoiceCommand.Action.VOICE_COMMAND_END_SELECT;
import static com.google.android.accessibility.talkback.Interpretation.VoiceCommand.Action.VOICE_COMMAND_FIND;
import static com.google.android.accessibility.talkback.Interpretation.VoiceCommand.Action.VOICE_COMMAND_FIRST;
import static com.google.android.accessibility.talkback.Interpretation.VoiceCommand.Action.VOICE_COMMAND_HOME;
import static com.google.android.accessibility.talkback.Interpretation.VoiceCommand.Action.VOICE_COMMAND_INSERT;
import static com.google.android.accessibility.talkback.Interpretation.VoiceCommand.Action.VOICE_COMMAND_LABEL;
import static com.google.android.accessibility.talkback.Interpretation.VoiceCommand.Action.VOICE_COMMAND_LAST;
import static com.google.android.accessibility.talkback.Interpretation.VoiceCommand.Action.VOICE_COMMAND_NEXT_GRANULARITY;
import static com.google.android.accessibility.talkback.Interpretation.VoiceCommand.Action.VOICE_COMMAND_NOTIFICATIONS;
import static com.google.android.accessibility.talkback.Interpretation.VoiceCommand.Action.VOICE_COMMAND_PASTE;
import static com.google.android.accessibility.talkback.Interpretation.VoiceCommand.Action.VOICE_COMMAND_QUICK_SETTINGS;
import static com.google.android.accessibility.talkback.Interpretation.VoiceCommand.Action.VOICE_COMMAND_RECENT;
import static com.google.android.accessibility.talkback.Interpretation.VoiceCommand.Action.VOICE_COMMAND_REPEAT_SEARCH;
import static com.google.android.accessibility.talkback.Interpretation.VoiceCommand.Action.VOICE_COMMAND_SELECT_ALL;
import static com.google.android.accessibility.talkback.Interpretation.VoiceCommand.Action.VOICE_COMMAND_START_AT_CURSOR;
import static com.google.android.accessibility.talkback.Interpretation.VoiceCommand.Action.VOICE_COMMAND_START_AT_TOP;
import static com.google.android.accessibility.talkback.Interpretation.VoiceCommand.Action.VOICE_COMMAND_START_SELECT;
import static com.google.android.accessibility.talkback.actor.voicecommands.VoiceCommandActor.RECOGNITION_SPEECH_DELAY_MS;
import static com.google.android.accessibility.talkback.analytics.TalkBackAnalytics.VOICE_COMMAND_RECOGNIZED;
import static com.google.android.accessibility.talkback.analytics.TalkBackAnalytics.VOICE_COMMAND_TYPE_ACTION;
import static com.google.android.accessibility.talkback.analytics.TalkBackAnalytics.VOICE_COMMAND_TYPE_ALL_APPS;
import static com.google.android.accessibility.talkback.analytics.TalkBackAnalytics.VOICE_COMMAND_TYPE_ASSISTANT;
import static com.google.android.accessibility.talkback.analytics.TalkBackAnalytics.VOICE_COMMAND_TYPE_BACK;
import static com.google.android.accessibility.talkback.analytics.TalkBackAnalytics.VOICE_COMMAND_TYPE_COPY;
import static com.google.android.accessibility.talkback.analytics.TalkBackAnalytics.VOICE_COMMAND_TYPE_COPY_LAST_UTTERANCE;
import static com.google.android.accessibility.talkback.analytics.TalkBackAnalytics.VOICE_COMMAND_TYPE_CUSTOM_ACTION;
import static com.google.android.accessibility.talkback.analytics.TalkBackAnalytics.VOICE_COMMAND_TYPE_CUT;
import static com.google.android.accessibility.talkback.analytics.TalkBackAnalytics.VOICE_COMMAND_TYPE_DELETE;
import static com.google.android.accessibility.talkback.analytics.TalkBackAnalytics.VOICE_COMMAND_TYPE_DIAL;
import static com.google.android.accessibility.talkback.analytics.TalkBackAnalytics.VOICE_COMMAND_TYPE_END_SELECT;
import static com.google.android.accessibility.talkback.analytics.TalkBackAnalytics.VOICE_COMMAND_TYPE_FIND;
import static com.google.android.accessibility.talkback.analytics.TalkBackAnalytics.VOICE_COMMAND_TYPE_FIRST;
import static com.google.android.accessibility.talkback.analytics.TalkBackAnalytics.VOICE_COMMAND_TYPE_GEMINI;
import static com.google.android.accessibility.talkback.analytics.TalkBackAnalytics.VOICE_COMMAND_TYPE_GRANULARITY;
import static com.google.android.accessibility.talkback.analytics.TalkBackAnalytics.VOICE_COMMAND_TYPE_HELP;
import static com.google.android.accessibility.talkback.analytics.TalkBackAnalytics.VOICE_COMMAND_TYPE_ITEM_NUMBER;
import static com.google.android.accessibility.talkback.analytics.TalkBackAnalytics.VOICE_COMMAND_TYPE_HIDE_SCREEN;
import static com.google.android.accessibility.talkback.analytics.TalkBackAnalytics.VOICE_COMMAND_TYPE_HOME;
import static com.google.android.accessibility.talkback.analytics.TalkBackAnalytics.VOICE_COMMAND_TYPE_INSERT;
import static com.google.android.accessibility.talkback.analytics.TalkBackAnalytics.VOICE_COMMAND_TYPE_LABEL;
import static com.google.android.accessibility.talkback.analytics.TalkBackAnalytics.VOICE_COMMAND_TYPE_LANGUAGE;
import static com.google.android.accessibility.talkback.analytics.TalkBackAnalytics.VOICE_COMMAND_TYPE_LAST;
import static com.google.android.accessibility.talkback.analytics.TalkBackAnalytics.VOICE_COMMAND_TYPE_NEXT_CONTROL;
import static com.google.android.accessibility.talkback.analytics.TalkBackAnalytics.VOICE_COMMAND_TYPE_NEXT_HEADING;
import static com.google.android.accessibility.talkback.analytics.TalkBackAnalytics.VOICE_COMMAND_TYPE_NEXT_LANDMARK;
import static com.google.android.accessibility.talkback.analytics.TalkBackAnalytics.VOICE_COMMAND_TYPE_NEXT_LINK;
import static com.google.android.accessibility.talkback.analytics.TalkBackAnalytics.VOICE_COMMAND_TYPE_NOTIFICATION;
import static com.google.android.accessibility.talkback.analytics.TalkBackAnalytics.VOICE_COMMAND_TYPE_PASTE;
import static com.google.android.accessibility.talkback.analytics.TalkBackAnalytics.VOICE_COMMAND_TYPE_QUICK_SETTING;
import static com.google.android.accessibility.talkback.analytics.TalkBackAnalytics.VOICE_COMMAND_TYPE_QUIT;
import static com.google.android.accessibility.talkback.analytics.TalkBackAnalytics.VOICE_COMMAND_TYPE_READ_FROM_CURSOR;
import static com.google.android.accessibility.talkback.analytics.TalkBackAnalytics.VOICE_COMMAND_TYPE_READ_FROM_TOP;
import static com.google.android.accessibility.talkback.analytics.TalkBackAnalytics.VOICE_COMMAND_TYPE_RECENT_APPS;
import static com.google.android.accessibility.talkback.analytics.TalkBackAnalytics.VOICE_COMMAND_TYPE_SCREEN_SEARCH;
import static com.google.android.accessibility.talkback.analytics.TalkBackAnalytics.VOICE_COMMAND_TYPE_SELECT_ALL;
import static com.google.android.accessibility.talkback.analytics.TalkBackAnalytics.VOICE_COMMAND_TYPE_SHOW_SCREEN;
import static com.google.android.accessibility.talkback.analytics.TalkBackAnalytics.VOICE_COMMAND_TYPE_SPEECH_RATE_DECREASE;
import static com.google.android.accessibility.talkback.analytics.TalkBackAnalytics.VOICE_COMMAND_TYPE_SPEECH_RATE_INCREASE;
import static com.google.android.accessibility.talkback.analytics.TalkBackAnalytics.VOICE_COMMAND_TYPE_START_SELECT;
import static com.google.android.accessibility.talkback.analytics.TalkBackAnalytics.VOICE_COMMAND_TYPE_TALKBACK_SETTING;
import static com.google.android.accessibility.talkback.analytics.TalkBackAnalytics.VOICE_COMMAND_TYPE_VERBOSITY;
import static com.google.android.accessibility.talkback.analytics.TalkBackAnalytics.VOICE_COMMAND_UNRECOGNIZED;
import static com.google.android.accessibility.talkback.contextmenu.ListMenuManager.MenuId.CUSTOM_ACTION;
import static com.google.android.accessibility.talkback.contextmenu.ListMenuManager.MenuId.LANGUAGE;
import static com.google.android.accessibility.utils.Performance.EVENT_ID_UNTRACKED;

import android.Manifest;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.media.AudioManager;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.TextUtils;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;
import com.google.android.accessibility.talkback.preference.TalkBackPreferencesActivity;
import com.google.android.accessibility.talkback.ActorState;
import com.google.android.accessibility.talkback.Feedback;
import com.google.android.accessibility.talkback.Interpretation;
import com.google.android.accessibility.talkback.Pipeline;
import com.google.android.accessibility.talkback.R;
import com.google.android.accessibility.talkback.appstore.PluginManager;
import com.google.android.accessibility.talkback.appstore.RecorderHostBridge;
import com.google.android.accessibility.talkback.TalkBackService;
import com.google.android.accessibility.talkback.assistantvoice.AssistantVoiceSpeaker;
import com.google.android.accessibility.talkback.assistantvoice.AssistantVoicePrefs;
import com.google.android.accessibility.talkback.taskassistant.AssistantActionSettings;
import com.google.android.accessibility.talkback.assistantvoice.AssistantSoundEffects;
import com.google.android.accessibility.talkback.actor.DimScreenActor;
import com.google.android.accessibility.talkback.actor.SpeechRateAndPitchActor;
import com.google.android.accessibility.talkback.actor.gemini.GeminiActor;
import com.google.android.accessibility.talkback.actor.gemini.GeminiConfiguration;
import com.google.android.accessibility.talkback.analytics.TalkBackAnalytics;
import com.google.android.accessibility.talkback.analytics.TalkBackAnalytics.VoiceCommandTypeId;
import com.google.android.accessibility.talkback.collapse.CollapsedItemActions;
import com.google.android.accessibility.talkback.contextmenu.ContextMenuItem;
import com.google.android.accessibility.talkback.contextmenu.ListMenuManager;
import com.google.android.accessibility.talkback.focusmanagement.AccessibilityFocusMonitor;
import com.google.android.accessibility.talkback.gesture.TapTextActions;
import com.google.android.accessibility.talkback.granularediting.GranularEditing;
import com.google.android.accessibility.talkback.menurules.RuleAction;
import com.google.android.accessibility.talkback.permission.PermissionUtils;
import com.google.android.accessibility.talkback.selector.SelectorController;
import com.google.android.accessibility.talkback.selector.SelectorController.Setting;
import com.google.android.accessibility.talkback.selector.SpeechVolumeControl;
import com.google.android.accessibility.talkback.volume.VolumeFeedback;
import com.google.android.accessibility.talkback.timer.Stopwatch;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;
import com.google.android.accessibility.utils.AccessibilityNodeInfoUtils;
import com.google.android.accessibility.utils.AccessibilityServiceCompatUtils;
import com.google.android.accessibility.utils.FeatureSupport;
import com.google.android.accessibility.utils.FormFactorUtils;
import com.google.android.accessibility.utils.LocaleUtils;
import com.google.android.accessibility.utils.Performance.EventId;
import com.google.android.accessibility.utils.Role;
import com.google.android.accessibility.utils.SettingsUtils;
import com.google.android.accessibility.utils.SharedPreferencesUtils;
import com.google.android.accessibility.utils.SpannableUtils;
import com.google.android.accessibility.utils.WebInterfaceUtils;
import com.google.android.accessibility.utils.input.CursorGranularity;
import com.google.android.accessibility.utils.output.FeedbackItem;
import com.google.android.accessibility.utils.traversal.OrderedTraversalStrategy;
import com.google.android.accessibility.utils.traversal.TraversalStrategy;
import com.google.android.accessibility.utils.traversal.TraversalStrategyUtils;
import com.google.android.accessibility.utils.output.SpeechController.SpeakOptions;
import com.google.android.accessibility.utils.screencapture.ScreenshotCapture;
import com.google.android.libraries.accessibility.utils.log.LogUtils;
import com.google.errorprone.annotations.CanIgnoreReturnValue;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.checkerframework.checker.nullness.qual.Nullable;

// TODO: Refactoring this class as a feedback-mapper class
/** Class to handle voice commands and calls from {@link VoiceCommandActor}. */
public class VoiceCommandProcessor {

  private static final String LOG_TAG = "VoiceCommandProcessor";

  private final TalkBackService service;
  private Pipeline.FeedbackReturner pipeline;
  private Pipeline.InterpretationReceiver interpretationReceiver;
  private final AccessibilityFocusMonitor accessibilityFocusMonitor;
  private ListMenuManager menuManager;
  private SelectorController selectorController;
  private ActorState actorState;
  private final TalkBackAnalytics analytics;
  private final SpeechRateAndPitchActor speechRateAndPitchActor;

  private boolean echoNotRecognizedTextEnabled;
  private long soundGeneration;
  private boolean soundTerminal;
  private boolean soundFailed;
  private boolean chainBusy;
  private boolean externalConfirmation;
  private String pendingDialogueQuestion = "";
  private VoiceCommandCompletion deviceCompletion;

  ////////////////////////////////////////////////////////////////////////////////////////////////
  private List<String> verbosityCommandList;
  private List<String> granularityCommandList;
  private List<VoiceCommandMatcher.Entry> catalogEntries;
  private VoiceCommandPhrases.Keywords phraseKeywords;
  private VoiceCommandChain.Keywords chainKeywords;

  /* Set while the fixed legacy commands run their second, scored-matching pass. */
  private boolean fuzzyLegacyPass;
  private int chainGeneration;
  private ConfirmationSession confirmationSession;
  private Runnable pendingConfirmationAction;
  private Runnable pendingConfirmationRejected;
  private java.util.function.Consumer<String> pendingFreeAnswer;
  private final Object catalogCallbacks = new Object();
  private int catalogGeneration;
  private boolean contactPending;
  private boolean messagePending;
  private String speechConfiguration;
  private final Handler mainHandler = new Handler(Looper.getMainLooper());
  private final Runnable confirmationTimeout = this::onConfirmationTimeout;
  private final Runnable phraseDialogueTimeout = this::onPhraseDialogueTimeout;
  private final Runnable dialStageTimeout = this::onDialStageTimeout;
  private final Runnable messageStageTimeout = this::onMessageStageTimeout;
  private final Runnable describeTimeout = this::onDescribeTimeout;
  private int phraseStage;
  private int dialStage;
  private VoiceCommandPhoneNumbers.CallRoute dialRoute;
  private int callGeneration;
  private int messageStage;
  private String messageName;
  private String messageNumber;
  private VoiceCommandMessages.App messageApp;
  private Boolean messageDescribeScreen;
  private int describeRequestId;
  private GeminiActor.DescriptionReceiver describeReceiver;
  private boolean describeForScreen;
  private String lastDescription;
  private long lastDescriptionAtMs;
  private volatile int messageGeneration;
  private String phraseDraft;
  private final List<String> phraseDraftValues = new ArrayList<>();
  private final List<String> phraseDraftLabels = new ArrayList<>();
  private int aiRequestId;
  private String aiCommand;
  private VoiceCommandParameters.PercentKind lastControlKind;
  private long lastControlAt;
  private final Runnable aiFallbackTimeout = this::onAiFallbackTimeout;
  private VoiceCommandCompletion directCompletion;

  private static final int PHRASE_STAGE_NONE = 0;
  private static final int PHRASE_STAGE_PHRASE = 1;
  private static final int PHRASE_STAGE_ACTION = 2;

  private static final int DIAL_STAGE_NONE = 0;
  private static final int DIAL_STAGE_NUMBER = 1;

  private static final int MESSAGE_STAGE_NONE = 0;
  private static final int MESSAGE_STAGE_TEXT = 1;
  private static final int MESSAGE_STAGE_RECIPIENT = 2;

  /* How long the messaging app has to open before the confirmation is asked. */
  private static final long MESSAGE_COMPOSE_GAP_MS = 1500;
  /* How long a description for sending may take to arrive. */
  private static final long DESCRIBE_TIMEOUT_MS = 45000;
  /* How long a description just made stays fresh enough to send without describing again. */
  private static final long DESCRIBE_FRESH_MS = 5 * 60 * 1000;
  /* How often to check whether the reading of a description has finished. */
  private static final long SPEECH_POLL_MS = 100;
  /* How long to wait for the reading of a description to start before giving up on it. */
  private static final long SPEECH_START_MS = 1000;
  /* How long the reading of a description may take before the question is asked anyway. */
  private static final long SPEECH_MAX_MS = 60000;

  private static final long CONFIRMATION_TIMEOUT_MS = 15000;
  private static final long AI_FALLBACK_TIMEOUT_MS = 40000;
  private static final long REPEAT_INTERVAL_MS = 350;
  private static final long MACRO_STEP_INTERVAL_MS = 500;
  private static final int MAX_PHRASE_ACTIONS = 10;

  /** Asks the owner of the listening session to listen once more for a spoken answer. */
  public interface ConfirmationSession {
    void requestListenAgain();

    default void cancelAnswerListening() {}
    default boolean isListening() { return false; }

    /** Switches this session to continuous listening, at the user's spoken request. */
    void enableContinuousListening();

    /** Notes that a command just ran, for the session's continuous-listening idle clock. */
    void noteCommandRan();
  }

  public void setConfirmationSession(ConfirmationSession confirmationSession) {
    this.confirmationSession = confirmationSession;
  }

  private static final int[] typeCommandResArray = {
    R.string.voice_commands_type,
    R.string.voice_commands_input,
    R.string.voice_commands_dictate,
    R.string.voice_commands_write,
    R.string.voice_commands_Spell
  };

  private static final int[] talkbackSettingCommandResArray = {
    R.string.voice_commands_talkback_settings, R.string.voice_commands_talkback_setting
  };

  private static final int[] finishSelectCommandResArray = {
    R.string.voice_commands_finish_select,
    R.string.voice_commands_finish_selection_mode,
    R.string.voice_commands_finish_selection,
    R.string.voice_commands_end_select
  };

  private static final int[] selectCommandResArray = {
    R.string.voice_commands_select,
    R.string.voice_commands_start_select,
    R.string.voice_commands_start_selection,
    R.string.voice_commands_start_selection_mode
  };

  private static final int[] languageCommandResArray = {
    R.string.voice_commands_language, R.string.voice_commands_languages
  };

  private static final int[] actionsCommandResArray = {
    R.string.title_custom_action,
    R.string.voice_commands_custom_actions,
    R.string.voice_commands_action
  };

  private static final int[] quickSettingCommandResArray = {
    R.string.voice_commands_quick_settings, R.string.voice_commands_quick_setting
  };

  private static final int[] showScreenCommandResArray = {
    R.string.shortcut_disable_dimming,
    R.string.voice_commands_brighten_screen,
    R.string.voice_commands_restore_screen,
    R.string.voice_commands_cancel_hide_screen
  };

  private static final int[] notificationsCommandResArray = {
    R.string.voice_commands_notification, R.string.voice_commands_notifications
  };

  private static final int[] hideScreenCommandResArray = {
    R.string.voice_commands_dim, R.string.voice_commands_darken
  };

  private static final int[] readFromNextCommandResArray = {
    R.string.shortcut_read_from_current, R.string.voice_commands_read_from_next
  };

  private static final int[] overviewCommandResArray = {
    R.string.voice_commands_overview, R.string.voice_commands_recent_apps,
    R.string.voice_commands_recent, R.string.voice_commands_recents
  };

  private static final int[] verbosityCommandArray = {
    R.string.voice_commands_verbosity_parameter,
    R.string.voice_commands_parameter_verbosity,
    R.string.voice_commands_change_verbosity_to_parameter
  };

  private static final int[] verbosityParameters = {
    R.string.pref_verbosity_preset_entry_high,
    R.string.pref_verbosity_preset_entry_custom,
    R.string.pref_verbosity_preset_entry_low,
    R.string.voice_commands_homophone_high_and_hi
  };

  private static final int[] granularityCommandArray = {
    R.string.voice_commands_navigation_by_parameter,
    R.string.voice_commands_parameter_navigation,
    R.string.voice_commands_parameter_granularity,
    R.string.voice_commands_read_by_parameter
  };

  // This sequence of granularity mode should always aligns with
  // SelectorController.SELECTOR_SETTINGS
  private static final int[] granularityModeArray = {
    R.string.granularity_character,
    R.string.granularity_word,
    R.string.granularity_line,
    R.string.granularity_paragraph,
    R.string.granularity_native_heading, // headings
    R.string.granularity_native_control, // controls
    R.string.granularity_web_landmark, // landmarks
    R.string.granularity_window,
    R.string.granularity_default
  };

  private static final int[] findCommandResArray = {
    R.string.voice_commands_find, R.string.voice_commands_search_for, R.string.voice_commands_search
  };

  public VoiceCommandProcessor(
      TalkBackService service,
      AccessibilityFocusMonitor accessibilityFocusMonitor,
      SelectorController selectorController,
      TalkBackAnalytics analytics,
      SpeechRateAndPitchActor speechRateAndPitchActor) {
    this.service = service;
    this.accessibilityFocusMonitor = accessibilityFocusMonitor;
    this.selectorController = selectorController;
    this.analytics = analytics;
    this.speechRateAndPitchActor = speechRateAndPitchActor;
  }

  public void setPipeline(Pipeline.FeedbackReturner pipeline) {
    this.pipeline = pipeline;
  }

  public void setActorState(ActorState actorState) {
    this.actorState = actorState;
  }

  public void setPipelineInterpretationReceiver(
      Pipeline.InterpretationReceiver interpretationReceiver) {
    this.interpretationReceiver = interpretationReceiver;
  }

  public void setListMenuManager(ListMenuManager menuManager) {
    this.menuManager = menuManager;
  }

  public void setEchoRecognizedTextEnabled(boolean enable) {
    echoNotRecognizedTextEnabled = enable;
  }

  public void setSelectorController(SelectorController selectorController) {
    this.selectorController = selectorController;
  }

  private void dimScreenVoiceCommand(EventId eventId) {
    if (DimScreenActor.isSupported(service)) {
      sendInterpretation(VOICE_COMMAND_DIM_SCREEN, eventId);
    } else reportVoiceResult(false);
  }

  private void performGeminiCommand(EventId eventId, String prompt) {
    // TODO: Verify takeScreenshot by faking ScreenshotCapture.
    ScreenshotCapture.takeScreenshot(
        service,
        (screenCapture, isFormatSupported) -> {
          pipeline.returnFeedback(
              eventId, Feedback.geminiRequest(/* requestId= */ -1, prompt, screenCapture));
        });
  }

  /* Returns true if the recognized string is one of the voice commands. */
  @CanIgnoreReturnValue
  public boolean handleSpeechCommand(String command, boolean isPartialResult) {
    return handleSpeechCommand(
        command,
        isPartialResult,
        /* chainedPart= */ false,
        /* allowTaskFallback= */ true,
        /* silentOnUnrecognized= */ false);
  }

  /** Runs a built-in quick voice command from Meridian Assistant without looping back into TaskAssistant. */
  public boolean handleDirectFromAssistant(String command) {
    return handleSpeechCommand(
        command,
        /* isPartialResult= */ false,
        /* chainedPart= */ false,
        /* allowTaskFallback= */ false,
        /* silentOnUnrecognized= */ true);
  }

  public boolean handleDirectFromAssistant(
      String command, java.util.function.Consumer<Boolean> completion) {
    if (directCompletion != null) directCompletion.finish(false);
    VoiceCommandCompletion result = new VoiceCommandCompletion(
        completion,
        () -> TalkBackService.isServiceActive()
            && !com.google.android.accessibility.talkback.pause.PauseController.isPaused()
            && !com.google.android.accessibility.utils.monitor.ScreenMonitor.isDeviceLocked(service),
        mainHandler,
        true);
    directCompletion = result;
    if (TextUtils.isEmpty(command) || !result.isPending()) {
      result.finish(false);
      return false;
    }
    String text = VoiceCommandPoliteness.clean(command);
    try {
      VoiceControlIntent.Adjustment control = VoiceControlIntent.parse(text, lastControlKind);
      if (control != null) {
        if (control.getProblem() != null) {
          speakDelayed(control.getProblem());
          result.finish(false);
        } else {
          if (control.getAbsolute() != null) {
            applyPercent(new VoiceCommandParameters.Percent(control.getKind(), control.getAbsolute()));
          } else {
            applyRelativePercent(new VoiceCommandParameters.RelativePercent(control.getKind(), control.getDelta()));
          }
          result.finish(true);
        }
        return true;
      }
      VoiceCommandParameters.Keywords keywords = parameterKeywords();
      VoiceCommandParameters.Percent percent = VoiceCommandParameters.parsePercent(text, keywords);
      VoiceCommandParameters.RelativePercent relative = VoiceCommandParameters.parseRelativePercent(text, keywords);
      if (percent != null || relative != null) {
        if (percent != null) applyPercent(percent); else applyRelativePercent(relative);
        result.finish(true);
        return true;
      }
      Long duration = VoiceCommandParameters.parseDurationMillis(text, keywords);
      Long clock = VoiceCommandParameters.parseClockAlarmMillis(text, keywords, System.currentTimeMillis());
      if (duration != null || clock != null || VoiceCommandParameters.isAlarmRequest(text, keywords)) {
        if ((duration == null) == (clock == null)) {
          speakDelayed("Thời gian chưa rõ. Hãy nêu lúc mấy giờ hoặc sau bao lâu");
          result.finish(false);
        } else {
          long millis = duration != null ? duration : clock;
          VoiceCommandActions.startCountdownAlarm(service, millis);
          speakDelayed(service.getString(R.string.countdown_alarm_added, Stopwatch.formatElapsed(service, millis)));
          result.finish(true);
        }
        return true;
      }
      if (VoiceCommandDeviceActions.tryHandleWithCompletion(
          service, text, spoken -> { speakDelayed(spoken); return kotlin.Unit.INSTANCE; }, result)) {
        return true;
      }
    } catch (RuntimeException exception) {
      LogUtils.e(LOG_TAG, exception, "Direct command failed");
      result.finish(false);
      return true;
    }
    result.finish(false);
    return false;
  }

  public void cancelDirectFromAssistant() {
    VoiceCommandCompletion previous = directCompletion;
    directCompletion = null;
    if (previous != null) previous.finish(false);
  }

  private boolean handleSpeechCommand(
      String command, boolean isPartialResult, boolean chainedPart) {
    return handleSpeechCommand(
        command,
        isPartialResult,
        chainedPart,
        /* allowTaskFallback= */ !chainedPart,
        /* silentOnUnrecognized= */ false);
  }

  private boolean handleSpeechCommand(
      String rawCommand,
      boolean isPartialResult,
      boolean chainedPart,
      boolean allowTaskFallback,
      boolean silentOnUnrecognized) {
    if (TextUtils.isEmpty(rawCommand)) return false;
    if (isPartialResult) return false;
    if (!TalkBackService.isServiceActive()
        || com.google.android.accessibility.talkback.pause.PauseController.isPaused()
        || com.google.android.accessibility.utils.monitor.ScreenMonitor.isDeviceLocked(service)) return false;
    if (!com.google.android.accessibility.talkback.taskassistant.AssistantLanguage.usable(rawCommand)) {
      speakDelayed("Chưa nghe rõ, bạn nói lại nhé");
      if (confirmationSession != null) confirmationSession.requestListenAgain();
      return true;
    }
    if (!chainedPart) {
      soundGeneration++;
      soundTerminal = false;
      soundFailed = false;
    }
    if (VoiceCommandScope.cancel(rawCommand)) {
      cancelAllWork();
      reportVoiceEvent("cancel");
      speakDelayed("Đã hủy yêu cầu");
      return true;
    }
    refreshSpeechConfiguration();
    String command = pendingConfirmationAction != null || phraseStage != PHRASE_STAGE_NONE
        || dialStage != DIAL_STAGE_NONE || messageStage != MESSAGE_STAGE_NONE
        ? rawCommand : VoiceCommandPoliteness.clean(rawCommand);
    if (TextUtils.isEmpty(command)) {
      return false;
    }
    LogUtils.i(LOG_TAG, "handleSpeechCommand() command=\"%s\"", command);
    EventId eventId = EVENT_ID_UNTRACKED;

    // A new final result supersedes an AI answer still on its way for an earlier sentence.
    if (!isPartialResult) {
      invalidateAiFallback();
    }
    if (pendingFreeAnswer != null) {
      java.util.function.Consumer<String> answer = pendingFreeAnswer;
      pendingFreeAnswer = null;
      mainHandler.removeCallbacks(confirmationTimeout);
      if (confirmationSession != null) confirmationSession.cancelAnswerListening();
      answer.accept(VoiceCommandScope.cancel(command) ? null : rawCommand);
      return true;
    }

    // A dangerous command is waiting for its spoken confirmation: this result is the answer,
    // never a new command. Partial results do not answer it.
    if (pendingConfirmationAction != null) {
      if (isPartialResult) {
        return false;
      }
      boolean yes = com.google.android.accessibility.talkback.taskassistant.AssistantLanguage.affirmative(command)
          || VoiceCommandParameters.isYesAnswer(command, parameterKeywords());
      boolean no = com.google.android.accessibility.talkback.taskassistant.AssistantLanguage.negative(command);
      if (!yes && !no) {
        String explanation = com.google.android.accessibility.talkback.taskassistant.AssistantLanguage.key(command);
        speakDelayed((explanation.contains("làm gì") || explanation.contains("tại sao")
            ? "Thao tác này là bước tiếp theo để thực hiện yêu cầu của bạn. " : "Chưa rõ câu trả lời. ")
            + pendingDialogueQuestion);
        mainHandler.removeCallbacks(confirmationTimeout);
        mainHandler.postDelayed(confirmationTimeout, SPEECH_MAX_MS + CONFIRMATION_TIMEOUT_MS);
        if (confirmationSession != null) confirmationSession.requestListenAgain();
        return true;
      }
      Runnable action = pendingConfirmationAction;
      Runnable rejected = pendingConfirmationRejected;
      boolean external = externalConfirmation;
      externalConfirmation = false;
      pendingConfirmationAction = null;
      pendingConfirmationRejected = null;
      mainHandler.removeCallbacks(confirmationTimeout);
      if (yes) action.run();
      else {
        if (rejected != null) rejected.run();
        if (!external) {
          reportVoiceEvent("cancel");
          speakDelayed(service.getString(R.string.voice_commands_confirm_cancelled));
        }
      }
      return true;
    }

    // A phrase is being taught: this result is the dialogue's next answer, never a command.
    if (phraseStage != PHRASE_STAGE_NONE) {
      if (isPartialResult) {
        return false;
      }
      mainHandler.removeCallbacks(phraseDialogueTimeout);
      handlePhraseDialogueAnswer(command);
      return true;
    }

    // A call command asked for its number: this result is the number, never a command.
    if (dialStage != DIAL_STAGE_NONE) {
      if (isPartialResult) {
        return false;
      }
      mainHandler.removeCallbacks(dialStageTimeout);
      handleDialAnswer(command);
      return true;
    }

    // A message command asked for its recipient or text: this result is the answer, never a command.
    if (messageStage != MESSAGE_STAGE_NONE) {
      if (isPartialResult) {
        return false;
      }
      mainHandler.removeCallbacks(messageStageTimeout);
      if (messageStage == MESSAGE_STAGE_RECIPIENT) {
        handleMessageRecipientAnswer(command, eventId);
      } else {
        handleMessageTextAnswer(command, eventId);
      }
      return true;
    }

    if (!isPartialResult) {
      if (!chainedPart && allowTaskFallback) {
        cancelRunningWork();
        com.google.android.accessibility.talkback.taskassistant.AssistantRequestTrace.begin("voice");
      }
      callGeneration++;
      messageGeneration++;
      describeRequestId++;
      if (describeReceiver != null) {
        GeminiActor.forgetDescription(describeReceiver);
        describeReceiver = null;
      }
      mainHandler.removeCallbacks(describeTimeout);
      com.google.android.accessibility.talkback.appstore.MeridianAssistantIntegration.cancelPending(service);
    }

    // Taught phrases are managed, and a taught phrase said in full is used, before any
    // built-in command, so a taught phrase wins over a built-in name. Partial results are
    // not matched: the phrase may still be growing into another command.
    if (!isPartialResult && handlePhraseCommand(rawCommand, eventId)) {
      return true;
    }

    if (VoiceCommandScope.cancel(command) || VoiceCommandPhrases.isCancel(command, phraseKeywords())) {
      cancelAllWork();
      reportVoiceEvent("cancel");
      speakDelayed("Đã hủy yêu cầu");
      return true;
    }
    if (VoiceCommandScope.negatedAction(command)) {
      reportVoiceEvent("cancel");
      speakDelayed("Đã giữ nguyên, không thực hiện thao tác");
      return true;
    }
    com.google.android.accessibility.talkback.taskassistant.AssistantBasicQueries.Reply basicReply =
        com.google.android.accessibility.talkback.taskassistant.AssistantBasicQueries.INSTANCE.answer(
            service, command, false, java.time.ZonedDateTime.now());
    if (basicReply != null) {
      reportVoiceResult(true);
      speakDelayed(basicReply.getMessage());
      noteCommandRan();
      return true;
    }
    if (com.google.android.accessibility.talkback.taskassistant.TaskAssistant.runScreenFromVoice(service, command)) {
      noteCommandRan();
      return true;
    }
    if (VoiceControlIntent.parse(command, lastControlKind) == null) lastControlKind = null;
    if (VoiceCommandMessages.parseCommand(command, messageKeywords()) != null) {
      return handleMessageCommand(command, eventId);
    }
    String protectedPrefix = VoiceCommandMatcher.INSTANCE.stripDiacritics(VoiceCommandMatcher.INSTANCE.normalize(command));
    if (equals(command, R.string.voice_commands_screen_search) || equals(command, R.string.voice_commands_search_on_screen)) {
      return handleLegacyCommands(command, eventId);
    }
    if (protectedPrefix.matches("^(nhap|dien|viet|soan|go|tim|tim kiem)\\b.*")) {
      if (handleDeviceCommand(command)) return true;
      if (com.google.android.accessibility.talkback.taskassistant.TaskAssistant.runToolFromVoice(service, command)) {
        noteCommandRan();
        return true;
      }
      if (allowTaskFallback && !com.google.android.accessibility.talkback.taskassistant.TaskAssistant.isToolCommand(service, command)
          && com.google.android.accessibility.talkback.taskassistant.TaskAssistant.runOfflineFromVoice(service, command)) return true;
      if (allowTaskFallback && com.google.android.accessibility.talkback.taskassistant.TaskAssistant.runAiFromVoice(service, command)) return true;
      if (!silentOnUnrecognized) speakUnrecognized(command);
      return false;
    }

    // Asking for continuous listening switches this session to listen again after every
    // command, until a stop word or an idle stretch ends it.
    if (!isPartialResult && handleGestureAssignment(command)) return true;
    if (!isPartialResult && handleNaturalControl(command)) return true;
    if (!isPartialResult && com.google.android.accessibility.talkback.appstore.LauncherVoiceLayout.handle(service, command)) {
      noteCommandRan();
      return true;
    }

    if (!isPartialResult && isContinuousStartCommand(command)) {
      if (confirmationSession != null) {
        confirmationSession.enableContinuousListening();
      }
      speakDelayed(service.getString(R.string.voice_continuous_on));
      reportVoiceResult(true);
      return true;
    }

    // While the text editor is on screen, its own spoken commands drive the editing.
    // They are heard before the fixed commands, whose Find and Delete would otherwise
    // take the same words for the screen as a whole. With no editor on screen, or a
    // sentence that is none of its commands, the sentence falls through unchanged.
    if (!isPartialResult && GranularEditing.handleVoiceCommand(service, command)) {
      return true;
    }

    // Gemini voice command
    // command format: Gemini
    // TODO: When the code structure allows to test taking screenshot, add unit tests
    // of Gemini voice command.
    if (GeminiConfiguration.isGeminiVoiceCommandEnabled(service)
        && startsWith(command, R.string.voice_commands_gemini)) {
      performGeminiCommand(
          eventId, command.substring(service.getString(R.string.voice_commands_gemini).length()));
      reportVoiceEvent("waiting");
      handleVoiceCommandRecognized(VOICE_COMMAND_TYPE_GEMINI);
      return true;
    }

    // Give the dynamically loaded meridian_assistant.mpk plugin first priority on voice commands
    // so assistant logic can be upgraded via meridian-data without a main APK release.
    if (!isPartialResult
        && !chainedPart
        && com.google.android.accessibility.talkback.appstore.MeridianAssistantIntegration
            .handleVoiceCommand(service, command)) {
      noteCommandRan();
      return true;
    }

    if (!isPartialResult && !chainedPart
        && com.google.android.accessibility.talkback.taskassistant.TaskAssistant.runStructuredFromVoice(service, command)) {
      noteCommandRan();
      return true;
    }

    if (!isPartialResult && handleDeviceCommand(command)) {
      noteCommandRan();
      return true;
    }

    if (handleLegacyCommands(command, eventId)) {
      return true;
    }
    if (!isPartialResult) {
      // A fixed command said slightly differently — a word off, a diacritic missing —
      // gets one more pass with scored matching before the parameterized commands
      // see the sentence.
      fuzzyLegacyPass = true;
      try {
        if (handleLegacyCommands(command, eventId)) {
          return true;
        }
      } finally {
        fuzzyLegacyPass = false;
      }
    }

    // Commands carrying a spoken number come next: a percentage or a countdown duration.
    // Any other action that a gesture or a shortcut can run can be spoken by its name, with
    // an optional repeat count. Partial results are not matched: the phrase may still be
    // growing into another command.
    if (!isPartialResult && handleParameterCommand(command, eventId)) {
      return true;
    }
    if (!isPartialResult && handleCatalogCommand(command, eventId)) {
      return true;
    }

    if (!isPartialResult && !chainBusy
        && (handleRecorderVoiceCommand(command) || PluginManager.findAndExecuteVoiceCommand(service, command))) {
      return true;
    }
    if (!isPartialResult && !chainedPart) {
      // Tier 2 (Dedicated Tool Calling Tier / Tầng gọi công cụ):
      // Directly execute commands targeting installed Meridian tools (File Manager, Calculator,
      // Launcher, Keyboards, Documents) BEFORE offline UI automation can hijack them.
      if (com.google.android.accessibility.talkback.taskassistant.TaskAssistant
              .runToolFromVoice(service, command)) {
        noteCommandRan();
        return true;
      }
      boolean isToolDomain =
          com.google.android.accessibility.talkback.taskassistant.TaskAssistant
              .isToolCommand(service, command);
      // Tier 3 (Offline UI Automation): Only run when NOT a dedicated tool-domain command.
      if (!isToolDomain
          && allowTaskFallback
          && com.google.android.accessibility.talkback.taskassistant.TaskAssistant
              .runOfflineFromVoice(service, command)) {
        return true;
      }
      // A sentence that matched nothing may still be a chain of built-in commands joined by a
      // connector: each part runs in order, and a part nothing recognizes is skipped.
      if (!isToolDomain && tryChainedCommands(command, eventId)) {
        return true;
      }
      // Tier 4: Fall back to AI (VoiceCommandAi or configured TaskAssistant AI with tool calling).
      if (!isToolDomain && allowTaskFallback && startAiFallback(command, eventId)) {
        return true;
      }
      if (allowTaskFallback
          && com.google.android.accessibility.talkback.taskassistant.TaskAssistant.runAiFromVoice(
              service, command)) {
        return true;
      }
    }

    if (chainedPart || silentOnUnrecognized) {
      // One part of a chain or a direct check from Meridian Assistant returns false quietly.
      return false;
    }
    if (!isPartialResult && allowTaskFallback && confirmationSession != null) {
      String[] suggestion =
          com.google.android.accessibility.talkback.taskassistant.TaskAssistant
              .suggestOfflineFromVoice(command);
      if (suggestion != null && suggestion.length == 2) {
        final String resolved = suggestion[1];
        requestConfirmationText(
            "Có phải bạn muốn " + suggestion[0] + " không?",
            () ->
                com.google.android.accessibility.talkback.taskassistant.TaskAssistant
                    .runOfflineFromVoice(service, resolved));
        return true;
      }
    }
    speakUnrecognized(command);
    if (!isPartialResult) {
      // To expect further partial/final result from speech recognizer could match the supported
      // commands, we don't log the unrecognized metrics for partial result. On the other hand, for
      // final result, we should return true even the command match failed so that the entire
      // session will be terminated.
      if (analytics != null) analytics.onVoiceCommandEvent(VOICE_COMMAND_UNRECOGNIZED);
      return true;
    }

    return false;
  }

  /*
   * The fixed legacy commands, in their long-standing order: returns true when one of
   * them took the sentence. Matching goes through the equals and containsWord
   * helpers, so a second pass with fuzzyLegacyPass set runs the very same commands
   * with scored, diacritic-tolerant matching.
   */

  private boolean handleRecorderVoiceCommand(String command) {
    if (command == null || command.trim().isEmpty()
        || !PluginManager.isInstalled(service, "meridian_recorder")) {
      return false;
    }
    String q = command.trim().toLowerCase(java.util.Locale.ROOT);
    String cmdId = null;
    if (q.equals("bắt đầu ghi âm") || q.equals("ghi âm") || q.equals("mở ghi âm") || q.equals("start recording")) {
      cmdId = "toggle_audio";
    } else if (q.equals("bắt đầu ghi nhanh") || q.equals("ghi nhanh")) {
      cmdId = "quick_start";
    } else if (q.equals("dừng ghi âm") || q.equals("dừng ghi") || q.equals("ngưng ghi") || q.equals("ngưng ghi âm") || q.equals("lưu ghi âm") || q.equals("stop recording")) {
      cmdId = "stop_recording";
    } else if (q.equals("tạm dừng ghi âm") || q.equals("tạm dừng ghi") || q.equals("tiếp tục ghi âm") || q.equals("tiếp tục ghi") || q.equals("pause recording")) {
      cmdId = "pause_resume";
    } else if (q.equals("ghi âm nhanh") || q.equals("chọn loại ghi") || q.equals("chọn chế độ ghi")) {
      cmdId = "quick_record";
    } else if (q.equals("quay màn hình") || q.equals("ghi màn hình") || q.equals("record screen")) {
      cmdId = "record_screen";
    } else if (q.equals("quay camera") || q.equals("quay video") || q.equals("record video")) {
      cmdId = "record_camera";
    } else if (q.equals("quay kết hợp") || q.equals("quay màn hình và camera")) {
      cmdId = "record_combined";
    } else if (q.equals("đổi trình ghi") || q.equals("đổi chế độ ghi")) {
      cmdId = "cycle_recorder";
    } else if (q.equals("ghi âm cuộc gọi") || q.equals("tự động ghi âm cuộc gọi")) {
      cmdId = "toggle_auto_call";
    } else if (q.equals("trạng thái ghi âm") || q.equals("đang ghi gì") || q.equals("đọc thời lượng ghi")) {
      cmdId = "read_status";
    } else if (q.equals("phát bản ghi gần nhất") || q.equals("nghe lại bản ghi") || q.equals("nghe bản ghi mới nhất")) {
      cmdId = "play_latest";
    } else if (q.equals("tạm dừng phát bản ghi") || q.equals("phát tiếp bản ghi")) {
      cmdId = "playback_toggle";
    } else if (q.equals("lùi 10 giây") || q.equals("tua lùi bản ghi")) {
      cmdId = "playback_rewind";
    } else if (q.equals("tới 10 giây") || q.equals("tua tới bản ghi")) {
      cmdId = "playback_forward";
    } else if (q.equals("bản ghi tiếp theo")) {
      cmdId = "playback_next";
    } else if (q.equals("bản ghi trước")) {
      cmdId = "playback_previous";
    } else if (q.equals("đổi loa phát bản ghi") || q.equals("chuyển đầu ra âm thanh")) {
      cmdId = "switch_audio_output";
    } else if (q.equals("lưu bản ghi sang trình soạn thảo")) {
      cmdId = "save_latest_to_editor";
    } else if (q.equals("bỏ qua khoảng lặng") || q.equals("nhảy tới đoạn có tiếng")) {
      cmdId = "playback_skip_silence";
    } else if (q.equals("đặt điểm đầu") || q.equals("đánh dấu điểm đầu")) {
      cmdId = "mark_start_a";
    } else if (q.equals("đặt điểm cuối") || q.equals("đánh dấu điểm cuối")) {
      cmdId = "mark_end_b";
    } else if (q.equals("cắt giữ đoạn đã chọn") || q.equals("cắt giữ đoạn")) {
      cmdId = "trim_keep_ab";
    } else if (q.equals("xóa đoạn đã chọn") || q.equals("xóa đoạn")) {
      cmdId = "trim_remove_ab";
    }
    return cmdId != null && RecorderHostBridge.dispatchCommand(service, cmdId);
  }
  private boolean handleLegacyCommands(String command, EventId eventId) {
    @Nullable AccessibilityNodeInfoCompat node = null;
    // select all voice command
    // command format: Select all
    if (equals(command, android.R.string.selectAll)) {
      node = getEditTextFocus();
      if (node == null) { reportVoiceResult(false); speakDelayed("Chưa có ô nhập phù hợp để thực hiện thao tác"); return true; }
      if (node != null) {
        sendInterpretation(VOICE_COMMAND_SELECT_ALL, node, eventId);
      }
      handleVoiceCommandRecognized(VOICE_COMMAND_TYPE_SELECT_ALL);
      return true;
    }

    // hide screen command
    // command format: Hide screen,
    if (equals(command, R.string.shortcut_enable_dimming)) {
      dimScreenVoiceCommand(eventId);
      handleVoiceCommandRecognized(VOICE_COMMAND_TYPE_HIDE_SCREEN);
      return true;
    }

    // finish selection mode voice command
    // command format: Finish select, Finish selection, Finish selection mode, End select
    int finishSelectCommand = equals(command, finishSelectCommandResArray);
    if (finishSelectCommand >= 0) {
      node = getEditTextFocus();
      if (node == null) { reportVoiceResult(false); speakDelayed("Chưa có ô nhập phù hợp để thực hiện thao tác"); return true; }
      if (node != null) {
        // TODO Separate VoiceCommandProcessor as feedback mapper and
        // command-pattern-matching.
        sendInterpretation(VOICE_COMMAND_END_SELECT, node, eventId);
      }
      handleVoiceCommandRecognized(VOICE_COMMAND_TYPE_END_SELECT);
      return true;
    }

    // screen search voice command
    // command format: screen search, search on screen
    if (!FormFactorUtils.isAndroidWear()
        && (equals(command, R.string.voice_commands_screen_search)
            || equals(command, R.string.voice_commands_search_on_screen))) {
      reportVoiceResult(pipeline.returnFeedback(eventId, Feedback.universalSearch(TOGGLE_SEARCH)));
      handleVoiceCommandRecognized(VOICE_COMMAND_TYPE_SCREEN_SEARCH);
      return true;
    }

    // select voice command
    // command format: select, start select, start selection mode, start selection
    int selectCommand = equals(command, selectCommandResArray);
    if (selectCommand >= 0) {
      node = getEditTextFocus();
      if (node == null) { reportVoiceResult(false); speakDelayed("Chưa có ô nhập phù hợp để thực hiện thao tác"); return true; }
      if (node != null) {
        sendInterpretation(VOICE_COMMAND_START_SELECT, node, eventId);
      }
      handleVoiceCommandRecognized(VOICE_COMMAND_TYPE_START_SELECT);
      return true;
    }

    // actions voice command
    // command format: actions, custom actions
    int actionCommand = equals(command, actionsCommandResArray);
    if (actionCommand >= 0) {
      node = accessibilityFocusMonitor.getAccessibilityFocus(/* useInputFocusIfEmpty= */ true);
      RuleAction ruleAction =
          new RuleAction(service, pipeline, actorState, accessibilityFocusMonitor, analytics);
      List<ContextMenuItem> menuItems =
          ruleAction.getMenuItemsForNode(service, node, /* includeAncestors= */ true);
      menuItems.removeIf(CollapsedItemActions::isCollapsedActionItem);
      if (node == null || menuItems.isEmpty()) {
        menuManager.showMenu(CUSTOM_ACTION, eventId, R.string.voice_commands_no_actions_feedback);
      } else {
        menuManager.showMenu(CUSTOM_ACTION, eventId);
      }

      handleVoiceCommandRecognized(VOICE_COMMAND_TYPE_CUSTOM_ACTION);
      return true;
    }

    // next heading voice command
    // command format: next heading
    if (equals(command, R.string.voice_commands_next_heading)) {
      boolean result;
      node = accessibilityFocusMonitor.getAccessibilityFocus(false);
      result =
          sendInterpretation(VOICE_COMMAND_NEXT_GRANULARITY, CursorGranularity.HEADING, eventId);

      if (!result) {
        reportVoiceResult(false);
        speakDelayed(service.getString(R.string.voice_commands_no_next_heading_feedback));
      }

      handleVoiceCommandRecognized(VOICE_COMMAND_TYPE_NEXT_HEADING);
      return true;
    }

    // next control voice command
    // command format: next control
    if (equals(command, R.string.voice_commands_next_control)) {
      node = accessibilityFocusMonitor.getAccessibilityFocus(false);

      if (!sendInterpretation(VOICE_COMMAND_NEXT_GRANULARITY, CursorGranularity.CONTROL, eventId)) {
        reportVoiceResult(false);
        speakDelayed(service.getString(R.string.voice_commands_no_next_control_feedback));
      }
      handleVoiceCommandRecognized(VOICE_COMMAND_TYPE_NEXT_CONTROL);
      return true;
    }

    // next link voice command
    // command format: next link
    if (equals(command, R.string.voice_commands_next_link)) {
      node = accessibilityFocusMonitor.getAccessibilityFocus(false);

      if (!sendInterpretation(VOICE_COMMAND_NEXT_GRANULARITY, CursorGranularity.LINK, eventId)) {
        reportVoiceResult(false);
        speakDelayed(service.getString(R.string.voice_commands_no_next_link_feedback));
      }
      handleVoiceCommandRecognized(VOICE_COMMAND_TYPE_NEXT_LINK);
      return true;
    }

    // verbosity command
    // support command format:
    //             low/high/custom verbosity
    //             verbosity low/high/custom
    //             change verbosity to low/high/custom
    if (verbosityCommandList == null) {
      verbosityCommandList = getCommandList(verbosityCommandArray, verbosityParameters);
    }
    String verbosityCommand = equals(command, verbosityCommandList);
    if (verbosityCommand != null) {
      int verbosityCommandIndex = contains(verbosityCommand, verbosityParameters);
      // TODO workaround for the homophones high and hi.
      if (LocaleUtils.isDefaultLocale(LocaleUtils.LANGUAGE_EN)
          && containsWord(verbosityCommand, R.string.voice_commands_homophone_high_and_hi)) {
        verbosityCommandIndex = 0;
      }
      if (verbosityCommandIndex >= 0) {
        selectorController.changeVerbosity(eventId, verbosityCommandIndex);
      }

      handleVoiceCommandRecognized(VOICE_COMMAND_TYPE_VERBOSITY);
      return true;
    }

    // word/characters/line/etc navigation set granularity command
    // command format: navigation by %s, %s granularity, read by %s
    if (granularityCommandList == null) {
      granularityCommandList = getCommandList(granularityCommandArray, granularityModeArray);
    }
    String granularityCommand = equals(command, granularityCommandList);
    if (granularityCommand != null) {
      int index = contains(granularityCommand, granularityModeArray);
      if (index >= 0) {
        Setting setting = SelectorController.getSettingByGranularityId(granularityModeArray[index]);
        // TODO Apply selector-changes to pipeline on VoiceCommandProcessor.
        selectorController.selectSetting(setting, /* showOverlay= */ false);
      }
      handleVoiceCommandRecognized(VOICE_COMMAND_TYPE_GRANULARITY);
      return true;
    }

    // next landmark voice command
    // command format: next landmark
    if (equals(command, R.string.voice_commands_next_landmark)) {
      node = accessibilityFocusMonitor.getAccessibilityFocus(false);

      if (!WebInterfaceUtils.supportsWebActions(node)
          || !sendInterpretation(
              VOICE_COMMAND_NEXT_GRANULARITY, CursorGranularity.WEB_LANDMARK, eventId)) {
        reportVoiceResult(false);
        speakDelayed(service.getString(R.string.voice_commands_no_next_landmark_feedback));
      }

      handleVoiceCommandRecognized(VOICE_COMMAND_TYPE_NEXT_LANDMARK);
      return true;
    }

    // show screen command
    // command format:show screen, brighten screen, restore screen, cancel hide screen
    int showScreenCommand = equals(command, showScreenCommandResArray);
    if (showScreenCommand >= 0) {
      if (DimScreenActor.isSupported(service)) {
        sendInterpretation(VOICE_COMMAND_BRIGHTEN_SCREEN, eventId);
      }
      handleVoiceCommandRecognized(VOICE_COMMAND_TYPE_SHOW_SCREEN);
      return true;
    }

    // back voice command
    // command format: back, go back
    if (equals(command, R.string.voice_commands_back)
        || equals(command, R.string.voice_commands_go_back)) {
      sendInterpretation(VOICE_COMMAND_BACK, eventId);
      handleVoiceCommandRecognized(VOICE_COMMAND_TYPE_BACK);
      return true;
    }

    // talk faster voice command
    // command format: increase speech rate
    if (equals(command, R.string.voice_commands_increase_speech_rate)) {
      selectorController.changeSpeechRate(eventId, /* isIncrease= */ true);
      reportVoiceResult(true);
      handleVoiceCommandRecognized(VOICE_COMMAND_TYPE_SPEECH_RATE_INCREASE);
      return true;
    }
    // talk slower voice command
    // command format: decrease speech rate
    if (equals(command, R.string.voice_commands_decrease_speech_rate)) {
      selectorController.changeSpeechRate(eventId, /* isIncrease= */ false);
      reportVoiceResult(true);
      handleVoiceCommandRecognized(VOICE_COMMAND_TYPE_SPEECH_RATE_DECREASE);
      return true;
    }

    // find voice command
    // command format: find *, search for *, search *, find
    int findCommand = startsWith(command, findCommandResArray);
    if (findCommand >= 0) {
      // "Find X": Find argument, starting from root (not focused node), so user need not navigate
      // to root before searching.
      boolean found = false;
      final CharSequence text = remainder(command, findCommand);
      if (TextUtils.isEmpty(text)) {
        found = sendInterpretation(VOICE_COMMAND_REPEAT_SEARCH, eventId);
      } else {
        found = sendInterpretation(VOICE_COMMAND_FIND, text, eventId);
      }
      if (!found) {
        speakDelayed(service.getString(R.string.msg_no_matches));
      }
      handleVoiceCommandRecognized(VOICE_COMMAND_TYPE_FIND);
      return true;
    }

    // type voice command
    // command format: Type *, Input *, Dictate *, Write *, Spell *
    int inputCommand = startsWith(command, typeCommandResArray);
    if (inputCommand >= 0) {
      node = getEditTextFocus();
      if (node == null) { reportVoiceResult(false); speakDelayed("Chưa có ô nhập phù hợp để thực hiện thao tác"); return true; }
      if (node != null) {
        CharSequence rawInput = remainder(command, inputCommand);
        String cleanedInput = rawInput == null ? "" : rawInput.toString().trim();
        cleanedInput =
            cleanedInput
                .replaceFirst("(?i)^(?:tin nhắn|nội dung|chữ)(?:\s+là)?\s*[:;,]?\s*", "")
                .trim();
        if (!TextUtils.isEmpty(cleanedInput)) {
          sendInterpretation(VOICE_COMMAND_INSERT, node, cleanedInput, eventId);
          handleVoiceCommandRecognized(VOICE_COMMAND_TYPE_INSERT);
          return true;
        }
      }
      // If no EditText is currently focused, fall through to OfflineTaskRunner so it can locate
      // the visible EditText on screen and enter the text automatically.
    }

    // label voice command
    // command format: Label *
    if (startsWith(command, R.string.voice_commands_label)) {
      CharSequence label = remainder(command, R.string.voice_commands_label);
      label = SpannableUtils.trimText(label);
      node = accessibilityFocusMonitor.getAccessibilityFocus(/* useInputFocusIfEmpty= */ false);
      if (node != null && !TextUtils.isEmpty(label)) {
        boolean success = sendInterpretation(VOICE_COMMAND_LABEL, node, label, eventId);
        if (success) {
          String successFeedback = service.getString(R.string.voice_commands_label_saved);
          AssistantVoiceSpeaker.get(service)
              .speak(
                  AssistantVoiceSpeaker.OWNER_ASSISTANT,
                  successFeedback,
                  false,
                  () ->
                      pipeline.returnFeedback(
                          eventId,
                          Feedback.speech(successFeedback, AssistantVoicePrefs.speechOptions(service, SpeakOptions.create())).setDelayMs(500)));
        } else {
          speakDelayed(service.getString(R.string.voice_commands_cannot_label_feedback));
        }
      }
      handleVoiceCommandRecognized(VOICE_COMMAND_TYPE_LABEL);
      return true;
    }

    // read from cursor voice command
    // command format: Read from cursor position, Read from cursor
    int readFromNextCommand = startsWith(command, readFromNextCommandResArray);
    if (readFromNextCommand >= 0) {
      sendInterpretation(VOICE_COMMAND_START_AT_CURSOR, eventId);
      handleVoiceCommandRecognized(VOICE_COMMAND_TYPE_READ_FROM_CURSOR);
      return true;
    }

    // read from top voice command
    // command format: Read from top
    if (startsWith(command, R.string.shortcut_read_from_top)) {
      sendInterpretation(VOICE_COMMAND_START_AT_TOP, eventId);
      handleVoiceCommandRecognized(VOICE_COMMAND_TYPE_READ_FROM_TOP);
      return true;
    }

    // Copy last spoken phrase
    // command format: Copy last spoken phrase
    if (startsWith(command, R.string.title_copy_last_spoken_phrase)) {
      sendInterpretation(VOICE_COMMAND_COPY_LAST_SPOKEN_UTTERANCE, eventId);
      handleVoiceCommandRecognized(VOICE_COMMAND_TYPE_COPY_LAST_UTTERANCE);
      return true;
    }

    // quick setting voice command
    // command format: * quick setting *, * quick settings *
    int quickSettingCommand = contains(command, quickSettingCommandResArray);
    if (quickSettingCommand >= 0) {
      sendInterpretation(VOICE_COMMAND_QUICK_SETTINGS, eventId);
      handleVoiceCommandRecognized(VOICE_COMMAND_TYPE_QUICK_SETTING);
      return true;
    }

    // start talkback setting voice command
    // command format: * talkback setting *, * talkback settings *
    int talkbackSettingCommand = contains(command, talkbackSettingCommandResArray);
    if (talkbackSettingCommand >= 0 && SettingsUtils.allowLinksOutOfSettings(service)) {
      Intent intent = new Intent(service, TalkBackPreferencesActivity.class);
      intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
      service.startActivity(intent);
      handleVoiceCommandRecognized(VOICE_COMMAND_TYPE_TALKBACK_SETTING);
      return true;
    }

    // hide screen command
    // command format: * dim *, * darken *
    if (contains(command, hideScreenCommandResArray) >= 0) {
      dimScreenVoiceCommand(eventId);
      handleVoiceCommandRecognized(VOICE_COMMAND_TYPE_HIDE_SCREEN);
      return true;
    }

    // copy voice command
    // command format: * copy *
    if (containsWord(command, R.string.voice_commands_copy)) {
      node = getEditTextFocus();
      if (node == null) { reportVoiceResult(false); speakDelayed("Chưa có ô nhập phù hợp để thực hiện thao tác"); return true; }
      if (node != null) {
        sendInterpretation(VOICE_COMMAND_COPY, node, eventId);
      }
      handleVoiceCommandRecognized(VOICE_COMMAND_TYPE_COPY);
      return true;
    }

    // paste voice command
    // command format: * paste *
    if (containsWord(command, R.string.voice_commands_paste)) {
      node = getEditTextFocus();
      if (node == null) { reportVoiceResult(false); speakDelayed("Chưa có ô nhập phù hợp để thực hiện thao tác"); return true; }
      if (node != null) {
        sendInterpretation(VOICE_COMMAND_PASTE, node, eventId);
      }

      handleVoiceCommandRecognized(VOICE_COMMAND_TYPE_PASTE);
      return true;
    }

    // delete voice command
    // command format: * delete *
    if (containsWord(command, R.string.voice_commands_delete)) {
      node = getEditTextFocus();
      if (node == null) { reportVoiceResult(false); speakDelayed("Chưa có ô nhập phù hợp để thực hiện thao tác"); return true; }
      if (node != null) {
        // Deleted text is gone for good, so the command runs only after a spoken confirmation.
        requestConfirmation(
            service.getString(R.string.voice_commands_delete),
            () -> {
              AccessibilityNodeInfoCompat freshNode = getEditTextFocus();
              if (freshNode != null) {
                sendInterpretation(VOICE_COMMAND_DELETE, freshNode, EVENT_ID_UNTRACKED);
                handleVoiceCommandRecognized(VOICE_COMMAND_TYPE_DELETE);
              }
            });
        return true;
      }

      handleVoiceCommandRecognized(VOICE_COMMAND_TYPE_DELETE);
      return true;
    }

    // first voice command
    // command format: * first *, * top *
    if (containsWord(command, R.string.voice_commands_first)
        || (containsWord(command, R.string.voice_commands_top))) {
      boolean result = sendInterpretation(VOICE_COMMAND_FIRST, eventId);
      if (!result) {
        reportVoiceResult(false);
      }
      handleVoiceCommandRecognized(VOICE_COMMAND_TYPE_FIRST);
      return true;
    }

    // last voice command
    // command format: * last *, * bottom *
    if (containsWord(command, R.string.voice_commands_last)
        || containsWord(command, R.string.voice_commands_bottom)) {
      boolean result = sendInterpretation(VOICE_COMMAND_LAST, eventId);
      if (!result) {
        reportVoiceResult(false);
      }
      handleVoiceCommandRecognized(VOICE_COMMAND_TYPE_LAST);
      return true;
    }

    // language voice command
    // command format: * language *, * languages *
    int languageCommand = contains(command, languageCommandResArray);
    if (languageCommand >= 0) {
      menuManager.showMenu(LANGUAGE, eventId);
      reportVoiceResult(true);
      handleVoiceCommandRecognized(VOICE_COMMAND_TYPE_LANGUAGE);
      return true;
    }

    // notifications command
    // command format: * notification *, * notifications *
    int notificationCommand = contains(command, notificationsCommandResArray);
    if (notificationCommand >= 0) {
      boolean result = sendInterpretation(VOICE_COMMAND_NOTIFICATIONS, eventId);
      if (!result) {
        reportVoiceResult(false);
      }

      handleVoiceCommandRecognized(VOICE_COMMAND_TYPE_NOTIFICATION);
      return true;
    }

    // all apps command
    // command format: * apps *
    if (containsWord(command, R.string.voice_commands_apps)
        && FeatureSupport.supportGetSystemActions(service)
        && !containsWord(command, R.string.voice_commands_recent)
        && !containsWord(command, R.string.voice_commands_recents)) {
      boolean result = sendInterpretation(VOICE_COMMAND_ALL_APPS, eventId);
      if (!result) {
        reportVoiceResult(false);
      }
      handleVoiceCommandRecognized(VOICE_COMMAND_TYPE_ALL_APPS);
      return true;
    }

    // Overview command
    // command format: " recent apps *, * recents *, * recent *, * overview *
    int overviewCommand = contains(command, overviewCommandResArray);
    if (overviewCommand >= 0) {
      boolean result = sendInterpretation(VOICE_COMMAND_RECENT, eventId);
      if (!result) {
        reportVoiceResult(false);
      }
      handleVoiceCommandRecognized(VOICE_COMMAND_TYPE_RECENT_APPS);
      return true;
    }

    // assistant voice command
    // command format: * assistant *
    if (containsWord(command, R.string.voice_commands_assistant)) {
      service.startActivity(
          new Intent(Intent.ACTION_VOICE_COMMAND).setFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
      reportVoiceResult(true);
      handleVoiceCommandRecognized(VOICE_COMMAND_TYPE_ASSISTANT);
      return true;
    }

    // home voice command
    // command format: * home *, * desktop *
    if (containsWord(command, R.string.voice_commands_home)
        || containsWord(command, R.string.voice_commands_desktop)) {
      sendInterpretation(VOICE_COMMAND_HOME, eventId);
      handleVoiceCommandRecognized(VOICE_COMMAND_TYPE_HOME);
      return true;
    }

    // stop voice command
    // command format: * stop *, * quit *, * quite *, " pause *, nevermind, shut up
    if (containsWord(command, R.string.voice_commands_stop)
        || containsWord(command, R.string.voice_commands_quit)
        || containsWord(command, R.string.voice_commands_quiet)
        || containsWord(command, R.string.voice_commands_pause)
        || equals(command, R.string.voice_commands_nevermind)
        || equals(command, R.string.voice_commands_shut_up)) {
      handleVoiceCommandRecognized(VOICE_COMMAND_TYPE_QUIT);
      return true;
    }

    // talk faster voice command
    // command format: * faster *, increase speech rate
    if (containsWord(command, R.string.voice_commands_faster)) {
      selectorController.changeSpeechRate(eventId, /* isIncrease= */ true);
      reportVoiceResult(true);
      handleVoiceCommandRecognized(VOICE_COMMAND_TYPE_SPEECH_RATE_INCREASE);
      return true;
    }

    // talk slower voice command
    // command format: * slower *, decrease speech rate
    if (containsWord(command, R.string.voice_commands_slower)) {
      selectorController.changeSpeechRate(eventId, /* isIncrease= */ false);
      reportVoiceResult(true);
      handleVoiceCommandRecognized(VOICE_COMMAND_TYPE_SPEECH_RATE_DECREASE);
      return true;
    }

    // cut voice command
    // command format: * cut *
    if (containsWord(command, R.string.voice_commands_cut)) {
      node = getEditTextFocus();
      if (node == null) { reportVoiceResult(false); speakDelayed("Chưa có ô nhập phù hợp để thực hiện thao tác"); return true; }
      if (node != null) {
        sendInterpretation(VOICE_COMMAND_CUT, node, eventId);
      }

      handleVoiceCommandRecognized(VOICE_COMMAND_TYPE_CUT);
      return true;
    }

    return false;
  }

  private VoiceCommandParameters.Keywords parameterKeywords() {
    // Read fresh every time, so phrasings the user replaced in Settings apply at once.
    return VoiceCommandParameters.Keywords.from(service);
  }

  /* Asks about a dangerous command by name and holds it until the spoken answer arrives. */
  private void requestConfirmation(String label, Runnable action) {
    requestConfirmationText(
        service.getString(R.string.voice_commands_confirm_question, label), action);
  }

  /** Allows Meridian Assistant to ask a spoken yes/no confirmation and execute [action] on "Yes". */
  public boolean requestConfirmationFromAssistant(String question, Runnable action) {
    return requestConfirmationFromAssistant(question, action, () -> {});
  }

  public boolean requestConfirmationFromAssistant(String question, Runnable action, Runnable rejected) {
    if (!AssistantActionSettings.confirmationsEnabled(service)) {
      rejectConfirmation();
      action.run();
      return true;
    }
    if (confirmationSession == null) {
      return false;
    }
    requestConfirmationText(question, action, rejected);
    externalConfirmation = true;
    return true;
  }

  public boolean requestAnswerFromAssistant(String question, java.util.function.Consumer<String> answer) {
    if (confirmationSession == null) return false;
    rejectConfirmation();
    pendingFreeAnswer = answer;
    pendingDialogueQuestion = question;
    reportVoiceEvent("waiting");
    mainHandler.postDelayed(confirmationTimeout, SPEECH_MAX_MS + CONFIRMATION_TIMEOUT_MS);
    speakDelayed(question);
    confirmationSession.requestListenAgain();
    return true;
  }

  /* Asks a yes-or-no question by voice and holds [action] until the spoken answer arrives. */
  private void requestConfirmationText(String question, Runnable action) {
    requestConfirmationText(question, action, () -> {});
  }

  private void requestConfirmationText(String question, Runnable action, Runnable rejected) {
    rejectConfirmation();
    if (!AssistantActionSettings.confirmationsEnabled(service)) {
      action.run();
      return;
    }
    externalConfirmation = false;
    pendingConfirmationAction = action;
    pendingDialogueQuestion = question;
    pendingConfirmationRejected = rejected;
    reportVoiceEvent("waiting");
    mainHandler.removeCallbacks(confirmationTimeout);
    mainHandler.postDelayed(confirmationTimeout, SPEECH_MAX_MS + CONFIRMATION_TIMEOUT_MS);
    speakDelayed(question);
    if (confirmationSession != null) {
      confirmationSession.requestListenAgain();
    }
  }

  private VoiceCommandPhrases.Keywords phraseKeywords() {
    if (phraseKeywords == null) {
      phraseKeywords = VoiceCommandPhrases.Keywords.from(service);
    }
    return phraseKeywords;
  }

  /* Asks one step of the phrase dialogue by voice and listens for its answer. */
  private void askPhraseQuestion(int questionRes) {
    mainHandler.removeCallbacks(phraseDialogueTimeout);
    mainHandler.postDelayed(phraseDialogueTimeout, SPEECH_MAX_MS + CONFIRMATION_TIMEOUT_MS);
    speakDelayed(service.getString(questionRes));
    if (confirmationSession != null) {
      confirmationSession.requestListenAgain();
    }
  }

  /* Drops the phrase dialogue in progress, with every action it had gathered. */
  private void clearPhraseDialogue() {
    phraseStage = PHRASE_STAGE_NONE;
    phraseDraft = null;
    phraseDraftValues.clear();
    phraseDraftLabels.clear();
    mainHandler.removeCallbacks(phraseDialogueTimeout);
  }

  /* Runs when a phrase dialogue answer never arrives: the teaching is abandoned. */
  private void onPhraseDialogueTimeout() {
    if (confirmationSession != null && confirmationSession.isListening()) {
      mainHandler.postDelayed(phraseDialogueTimeout, 250L);
      return;
    }
    if (phraseStage != PHRASE_STAGE_NONE) {
      clearPhraseDialogue();
      speakDelayed(service.getString(R.string.voice_commands_confirm_cancelled));
    }
  }

  /* Takes one spoken answer of the guided phrase dialogue. */
  private void handlePhraseDialogueAnswer(String command) {
    if (VoiceCommandPhrases.isCancel(command, phraseKeywords())) {
      clearPhraseDialogue();
      speakDelayed(service.getString(R.string.voice_commands_confirm_cancelled));
      return;
    }
    if (phraseStage == PHRASE_STAGE_PHRASE) {
      phraseDraft = command.trim();
      phraseDraftValues.clear();
      phraseDraftLabels.clear();
      phraseStage = PHRASE_STAGE_ACTION;
      askPhraseQuestion(R.string.voice_phrase_ask_action);
      return;
    }
    // The action step gathers one action per answer until the finish word ends the
    // list: the phrase is then read back with every action before it is saved.
    if (VoiceCommandPhrases.isFinish(command, phraseKeywords())
        && !phraseDraftValues.isEmpty()) {
      finishPhraseTeaching();
      return;
    }
    if (catalogEntries == null) {
      catalogEntries = VoiceCommandCatalog.entries(service);
    }
    VoiceCommandMatcher.Match match =
        VoiceCommandMatcher.INSTANCE.match(command, catalogEntries);
    if (match == null) {
      askPhraseQuestion(R.string.voice_phrase_action_not_found);
      return;
    }
    phraseDraftValues.add(match.getValue());
    phraseDraftLabels.add(match.getPhrase());
    if (phraseDraftValues.size() >= MAX_PHRASE_ACTIONS) {
      finishPhraseTeaching();
      return;
    }
    askPhraseQuestion(R.string.voice_phrase_more_question);
  }

  /* Ends the action gathering of the phrase dialogue and reads the phrase back. */
  private void finishPhraseTeaching() {
    String phraseText = phraseDraft;
    List<String> values = new ArrayList<>(phraseDraftValues);
    List<String> labels = new ArrayList<>(phraseDraftLabels);
    clearPhraseDialogue();
    confirmPhraseSave(phraseText, values, labels);
  }

  /*
   * Reads a taught phrase and its actions back, warning when the phrase collides with a
   * built-in name or an earlier phrase, and saves only on a spoken yes. More than one
   * action makes the phrase a macro.
   */
  private void confirmPhraseSave(
      String phraseText, List<String> values, List<String> labels) {
    if (catalogEntries == null) {
      catalogEntries = VoiceCommandCatalog.entries(service);
    }
    String key = VoiceCommandPhrases.identity(phraseText);
    boolean collision = false;
    for (VoiceCommandMatcher.Entry entry : catalogEntries) {
      if (VoiceCommandPhrases.identity(entry.getPhrase()).equals(key)) {
        collision = true;
        break;
      }
    }
    if (!collision) {
      for (VoiceCommandPhrases.Phrase phrase : VoiceCommandPhrases.load(service)) {
        if (VoiceCommandPhrases.identity(phrase.getPhrase()).equals(key)) {
          collision = true;
          break;
        }
      }
    }
    String question;
    if (values.size() == 1) {
      question =
          service.getString(
              collision
                  ? R.string.voice_phrase_confirm_assign_collision
                  : R.string.voice_phrase_confirm_assign,
              phraseText,
              labels.get(0));
    } else {
      question =
          service.getString(
              collision
                  ? R.string.voice_phrase_confirm_macro_collision
                  : R.string.voice_phrase_confirm_macro_question,
              phraseText,
              String.join(", ", labels));
    }
    requestConfirmationText(
        question,
        () -> {
          VoiceCommandPhrases.add(service, phraseText, values);
          speakDelayed(service.getString(R.string.voice_phrase_saved));
        });
  }

  /*
   * Runs the commands that manage taught phrases, and a taught phrase said in full.
   * Returns true when the command was one of them.
   */
  private boolean handlePhraseCommand(String command, EventId eventId) {
    VoiceCommandPhrases.Keywords keywords = phraseKeywords();
    if (VoiceCommandPhrases.isCreateOpener(command, keywords)) {
      phraseStage = PHRASE_STAGE_PHRASE;
      phraseDraft = null;
      askPhraseQuestion(R.string.voice_phrase_ask_phrase);
      return true;
    }
    List<kotlin.Pair<String, String>> assignment =
        VoiceCommandPhrases.splitAssignment(command, keywords);
    if (assignment != null) {
      if (catalogEntries == null) {
        catalogEntries = VoiceCommandCatalog.entries(service);
      }
      for (kotlin.Pair<String, String> split : assignment) {
        VoiceCommandMatcher.Match match =
            VoiceCommandMatcher.INSTANCE.match(split.getSecond(), catalogEntries);
        if (match != null) {
          confirmPhraseSave(
              split.getFirst(), List.of(match.getValue()), List.of(match.getPhrase()));
          return true;
        }
      }
      speakDelayed(service.getString(R.string.voice_phrase_action_not_found));
      return true;
    }
    if (VoiceCommandPhrases.isListCommand(command, keywords)) {
      speakPhraseList();
      return true;
    }
    String deleteTarget = VoiceCommandPhrases.deleteTarget(command, keywords);
    if (deleteTarget != null) {
      startPhraseDelete(deleteTarget);
      return true;
    }
    // A taught phrase said in full wins over the built-in command of the same words.
    VoiceCommandParameters.Repeat repeat =
        VoiceCommandParameters.parseRepeat(command, parameterKeywords());
    String text = repeat != null ? repeat.getText() : command;
    String key = VoiceCommandPhrases.identity(text);
    for (VoiceCommandPhrases.Phrase phrase : VoiceCommandPhrases.load(service)) {
      if (VoiceCommandPhrases.identity(phrase.getPhrase()).equals(key)) {
        runPhraseValues(phrase.getValues(), repeat, eventId);
        return true;
      }
    }
    return false;
  }

  /* Asks whether the taught phrase [target] names should be deleted, and deletes on a yes. */
  private void startPhraseDelete(String target) {
    List<VoiceCommandPhrases.Phrase> phrases = VoiceCommandPhrases.load(service);
    VoiceCommandMatcher.Match match =
        VoiceCommandMatcher.INSTANCE.match(target, VoiceCommandPhrases.entries(phrases));
    if (match == null) {
      speakDelayed(service.getString(R.string.voice_phrase_not_found));
      return;
    }
    String phraseText = match.getPhrase();
    requestConfirmationText(
        service.getString(R.string.voice_phrase_confirm_delete, phraseText),
        () -> {
          VoiceCommandPhrases.remove(service, phraseText);
          speakDelayed(service.getString(R.string.voice_phrase_deleted));
        });
  }

  /* Speaks every taught phrase with the name of its action. */
  private void speakPhraseList() {
    List<VoiceCommandPhrases.Phrase> phrases = VoiceCommandPhrases.load(service);
    if (phrases.isEmpty()) {
      speakDelayed(service.getString(R.string.voice_phrase_list_empty));
      return;
    }
    StringBuilder spoken = new StringBuilder();
    for (VoiceCommandPhrases.Phrase phrase : phrases) {
      if (spoken.length() > 0) {
        spoken.append("; ");
      }
      List<String> labels = new ArrayList<>();
      for (String value : phrase.getValues()) {
        labels.add(catalogLabel(value));
      }
      spoken.append(phrase.getPhrase()).append(": ").append(String.join(", ", labels));
    }
    speakDelayed(spoken.toString());
  }

  /* The spoken name of the catalog action [value], or the value itself when unknown. */
  private String catalogLabel(String value) {
    if (catalogEntries == null) {
      catalogEntries = VoiceCommandCatalog.entries(service);
    }
    for (VoiceCommandMatcher.Entry entry : catalogEntries) {
      if (entry.getValue().equals(value)) {
        return entry.getPhrase();
      }
    }
    return value;
  }

  /* Runs when no answer arrives in time: the waiting command is cancelled, and says so. */
  private void onConfirmationTimeout() {
    if (confirmationSession != null && confirmationSession.isListening()) {
      mainHandler.postDelayed(confirmationTimeout, 250L);
      return;
    }
    if (pendingConfirmationAction != null || pendingFreeAnswer != null) {
      if (externalConfirmation || pendingFreeAnswer != null) {
        speakDelayed("Chưa nghe rõ. " + pendingDialogueQuestion);
        mainHandler.postDelayed(confirmationTimeout, SPEECH_MAX_MS + CONFIRMATION_TIMEOUT_MS);
        if (confirmationSession != null) confirmationSession.requestListenAgain();
        return;
      }
      boolean reportCancel = pendingConfirmationAction != null && !externalConfirmation;
      rejectConfirmation();
      if (reportCancel) reportVoiceEvent("cancel");
      speakDelayed(service.getString(R.string.voice_commands_confirm_cancelled));
    }
  }

  private void rejectConfirmation() {
    Runnable rejected = pendingConfirmationRejected;
    pendingConfirmationAction = null;
    pendingConfirmationRejected = null;
    externalConfirmation = false;
    java.util.function.Consumer<String> freeAnswer = pendingFreeAnswer;
    pendingFreeAnswer = null;
    mainHandler.removeCallbacks(confirmationTimeout);
    if (confirmationSession != null) confirmationSession.cancelAnswerListening();
    if (rejected != null) rejected.run();
    if (freeAnswer != null) freeAnswer.accept(null);
  }

  public boolean retryAssistantDialogue() {
    if (!externalConfirmation && pendingFreeAnswer == null) return false;
    mainHandler.removeCallbacks(confirmationTimeout);
    mainHandler.postDelayed(confirmationTimeout, SPEECH_MAX_MS + CONFIRMATION_TIMEOUT_MS);
    speakDelayed("Chưa nghe rõ. " + pendingDialogueQuestion);
    if (confirmationSession != null) confirmationSession.requestListenAgain();
    return true;
  }

  public void onAnswerListening() {
    if (pendingConfirmationAction != null || pendingFreeAnswer != null) {
      mainHandler.removeCallbacks(confirmationTimeout);
      mainHandler.postDelayed(confirmationTimeout, CONFIRMATION_TIMEOUT_MS);
    }
    if (phraseStage != PHRASE_STAGE_NONE) {
      mainHandler.removeCallbacks(phraseDialogueTimeout);
      mainHandler.postDelayed(phraseDialogueTimeout, CONFIRMATION_TIMEOUT_MS);
    }
    if (dialStage != DIAL_STAGE_NONE) {
      mainHandler.removeCallbacks(dialStageTimeout);
      mainHandler.postDelayed(dialStageTimeout, CONFIRMATION_TIMEOUT_MS);
    }
    if (messageStage != MESSAGE_STAGE_NONE) {
      mainHandler.removeCallbacks(messageStageTimeout);
      mainHandler.postDelayed(messageStageTimeout, CONFIRMATION_TIMEOUT_MS);
    }
  }

  private void refreshSpeechConfiguration() {
    String configuration = SharedPreferencesUtils.getSharedPreferences(service)
        .getString(VoiceCommandSpeechOverrides.PREF_KEY, "") + ":" + java.util.Locale.getDefault();
    if (configuration.equals(speechConfiguration)) return;
    speechConfiguration = configuration;
    phraseKeywords = null;
    chainKeywords = null;
    catalogEntries = null;
    verbosityCommandList = null;
    granularityCommandList = null;
  }

  private void cancelRunningWork() {
    VoiceCommandCompletion pendingDevice = deviceCompletion;
    deviceCompletion = null;
    if (pendingDevice != null) pendingDevice.finish(false);
    chainBusy = false;
    cancelDirectFromAssistant();
    catalogGeneration++;
    chainGeneration++;
    mainHandler.removeCallbacksAndMessages(catalogCallbacks);
    contactPending = false;
    messagePending = false;
    catalogBusy = false;
    catalogEntries = null;
    com.google.android.accessibility.talkback.taskassistant.TaskAssistant.cancelForNewRequest();
    com.google.android.accessibility.talkback.appstore.LauncherVoiceLayout.cancel();
    VoiceCommandCallDialog.dismissAll();
  }

  public void cancelAllWork() {
    boolean delegated = com.google.android.accessibility.talkback.taskassistant.TaskAssistant.hasPendingWork()
        || com.google.android.accessibility.talkback.appstore.MeridianAssistantIntegration.hasPendingWork();
    boolean ownPending = aiCommand != null || describeReceiver != null || contactPending
        || messagePending || catalogBusy || chainBusy
        || deviceCompletion != null && deviceCompletion.isPending()
        || pendingFreeAnswer != null
        || com.google.android.accessibility.talkback.appstore.LauncherVoiceLayout.hasPendingWork()
        || pendingConfirmationAction != null && !externalConfirmation
        || phraseStage != PHRASE_STAGE_NONE || dialStage != DIAL_STAGE_NONE
        || messageStage != MESSAGE_STAGE_NONE;
    if (delegated) {
      soundTerminal = true;
      soundFailed = true;
      AssistantSoundEffects.stopAiThinkingPulse();
    } else if (ownPending) reportVoiceEvent("cancel");
    com.google.android.accessibility.talkback.taskassistant.TaskAssistant.cancelFromUser();
    com.google.android.accessibility.talkback.appstore.MeridianAssistantIntegration.cancelPending(service);
    cancelPendingConfirmation();
    cancelRunningWork();
    com.google.android.accessibility.talkback.appstore.MeridianAssistantIntegration.clearConversation(service);
    com.google.android.accessibility.talkback.taskassistant.AssistantRequestTrace.note("cancelled");
  }

  /** Drops a command waiting for confirmation without a word, e.g. after a recognition error. */
  public void cancelVoiceDialogue() {
    boolean ownDialogue = pendingConfirmationAction != null && !externalConfirmation
        || phraseStage != PHRASE_STAGE_NONE || dialStage != DIAL_STAGE_NONE
        || messageStage != MESSAGE_STAGE_NONE;
    cancelPendingConfirmation();
    java.util.function.Consumer<String> answer = pendingFreeAnswer;
    pendingFreeAnswer = null;
    if (answer != null) answer.accept(null);
    if (ownDialogue) reportVoiceEvent("cancel");
  }

  public void cancelPendingConfirmation() {
    rejectConfirmation();
    mainHandler.removeCallbacks(confirmationTimeout);
    clearPhraseDialogue();
    dialStage = DIAL_STAGE_NONE;
    dialRoute = null;
    callGeneration++;
    messageGeneration++;
    describeRequestId++;
    mainHandler.removeCallbacks(dialStageTimeout);
    messageStage = MESSAGE_STAGE_NONE;
    messageName = null;
    messageNumber = null;
    messageApp = null;
    messageDescribeScreen = null;
    mainHandler.removeCallbacks(messageStageTimeout);
    if (describeReceiver != null) {
      GeminiActor.forgetDescription(describeReceiver);
      describeReceiver = null;
    }
    mainHandler.removeCallbacks(describeTimeout);
    invalidateAiFallback();
  }

  private boolean handleGestureAssignment(String command) {
    VoiceGestureIntent.Assignment assignment = VoiceGestureIntent.parse(command);
    if (assignment == null) return false;
    List<VoiceCommandMatcher.Entry> gestures = new ArrayList<>();
    com.google.android.accessibility.talkback.gesture.GestureShortcutMapping.voiceAssignmentKeys(service)
        .forEach((label, key) -> gestures.add(new VoiceCommandMatcher.Entry(label, key)));
    VoiceCommandMatcher.Match gesture = VoiceCommandMatcher.INSTANCE.match(assignment.getGesture(), gestures);
    if (catalogEntries == null) catalogEntries = VoiceCommandCatalog.entries(service);
    VoiceCommandMatcher.Match action = VoiceCommandMatcher.INSTANCE.match(assignment.getAction(), catalogEntries);
    if (gesture == null || action == null) {
      reportVoiceResult(false);
      speakDelayed("Chưa xác định rõ cử chỉ và thao tác cần gán");
      return true;
    }
    requestConfirmationText("Gán " + gesture.getPhrase() + " thành " + action.getPhrase() + "?",
        () -> {
          SharedPreferencesUtils.getSharedPreferences(service).edit().putString(gesture.getValue(), action.getValue()).apply();
          reportVoiceResult(true);
          speakDelayed("Đã cập nhật cử chỉ");
        });
    return true;
  }

  private boolean handleNaturalControl(String command) {
    VoiceCommandParameters.PercentKind recent =
        android.os.SystemClock.uptimeMillis() - lastControlAt < 60000 ? lastControlKind : null;
    VoiceControlIntent.Adjustment adjustment = VoiceControlIntent.parse(command, recent);
    if (adjustment == null) return false;
    com.google.android.accessibility.talkback.taskassistant.AssistantRequestTrace.note(
        "route=control kind=" + adjustment.getKind() + " absolute=" + adjustment.getAbsolute() + " delta=" + adjustment.getDelta());
    if (adjustment.getProblem() != null) {
      reportVoiceResult(false);
      speakDelayed(adjustment.getProblem());
    } else if (adjustment.getAbsolute() != null) {
      applyPercent(new VoiceCommandParameters.Percent(adjustment.getKind(), adjustment.getAbsolute()));
      reportVoiceResult(true);
    } else {
      applyRelativePercent(new VoiceCommandParameters.RelativePercent(adjustment.getKind(), adjustment.getDelta()));
      reportVoiceResult(true);
    }
    noteCommandRan();
    return true;
  }

  public boolean hasPendingWork() {
    return chainBusy || pendingConfirmationAction != null || pendingFreeAnswer != null
        || phraseStage != PHRASE_STAGE_NONE || dialStage != DIAL_STAGE_NONE
        || messageStage != MESSAGE_STAGE_NONE || hasPendingOperations();
  }

  private boolean hasPendingOperations() {
    return aiCommand != null || describeReceiver != null || contactPending || messagePending || catalogBusy
        || deviceCompletion != null && deviceCompletion.isPending()
        || com.google.android.accessibility.talkback.appstore.LauncherVoiceLayout.hasPendingWork()
        || com.google.android.accessibility.talkback.taskassistant.TaskAssistant.hasPendingWork()
        || com.google.android.accessibility.talkback.appstore.MeridianAssistantIntegration.hasPendingWork();
  }

  private void watchContactLookup(int generation, boolean call) {
    scheduleCatalog(() -> {
      if (contactPending && generation == (call ? callGeneration : messageGeneration)) {
        contactPending = false;
        if (call) callGeneration++; else messageGeneration++;
        reportVoiceResult(false);
        speakDelayed("Tra danh bạ quá lâu. Yêu cầu đã dừng, hãy thử lại");
      }
    }, 15000);
  }

  private void applyPercent(VoiceCommandParameters.Percent percent) {
    lastControlKind = percent.getKind();
    lastControlAt = android.os.SystemClock.uptimeMillis();
    switch (percent.getKind()) {
      case SPEECH_VOLUME -> {
        boolean announce = service.canAnnounceVolumeChange();
        int applied =
            SpeechVolumeControl.set(
                service, SharedPreferencesUtils.getSharedPreferences(service), percent.getValue());
        if (announce) {
          speakVolumeDelayed(service.getString(R.string.selector_speech_volume_value, applied));
        }
      }
      case MEDIA_VOLUME -> {
        boolean announce = service.canAnnounceVolumeChange();
        service.ignoreSelfVolumeChange(AudioManager.STREAM_MUSIC);
        VoiceCommandActions.setMediaVolumePercent(service, percent.getValue());
        if (announce) {
          speakVolumeDelayed(
              service.getString(
                  R.string.voice_param_media_volume_value,
                  VoiceCommandActions.getMediaVolumePercent(service)));
        }
      }
      case SPEECH_RATE -> {
        int applied = speechRateAndPitchActor.setSpeechRatePercent(percent.getValue());
        speakDelayed(service.getString(R.string.template_speech_rate_change, applied));
      }
    }
  }

  /* Applies a spoken rise or fall to the current value of the volume or rate it names. */
  private void applyRelativePercent(VoiceCommandParameters.RelativePercent relative) {
    int current;
    switch (relative.getKind()) {
      case SPEECH_VOLUME ->
          current =
              SpeechVolumeControl.get(
                  service, SharedPreferencesUtils.getSharedPreferences(service));
      case MEDIA_VOLUME -> current = VoiceCommandActions.getMediaVolumePercent(service);
      case SPEECH_RATE -> current = speechRateAndPitchActor.getSpeechRatePercentage();
      default -> current = 0;
    }
    int target = current + relative.getDelta();
    if (relative.getKind() != VoiceCommandParameters.PercentKind.SPEECH_RATE) {
      target = Math.max(0, Math.min(100, target));
    }
    applyPercent(new VoiceCommandParameters.Percent(relative.getKind(), target));
  }

  /*
   * Moves accessibility focus to the [index]-th item that can take it on the current
   * screen, counting in reading order from 1. Returns false when there is no window to
   * count in; a screen with fewer items is answered with spoken feedback instead.
   */
  private boolean goToItemNumber(int index, EventId eventId) {
    AccessibilityNodeInfoCompat root =
        AccessibilityServiceCompatUtils.getRootInActiveWindow(service);
    if (root == null) {
      return false;
    }
    OrderedTraversalStrategy strategy = new OrderedTraversalStrategy(root);
    AccessibilityNodeInfoCompat node =
        TraversalStrategyUtils.findFirstFocusInNodeTree(
            strategy,
            root,
            TraversalStrategy.SEARCH_FOCUS_FORWARD,
            AccessibilityNodeInfoUtils.FILTER_SHOULD_FOCUS);
    for (int i = 1; i < index && node != null; i++) {
      node =
          TraversalStrategyUtils.searchFocus(
              strategy,
              node,
              TraversalStrategy.SEARCH_FOCUS_FORWARD,
              AccessibilityNodeInfoUtils.FILTER_SHOULD_FOCUS);
    }
    if (node == null) {
      reportVoiceResult(false);
      speakDelayed(service.getString(R.string.voice_item_not_found, index));
      return true;
    }
    boolean moved = pipeline.returnFeedback(
        eventId,
        Feedback.nodeAction(node, AccessibilityNodeInfoCompat.ACTION_ACCESSIBILITY_FOCUS));
    reportVoiceResult(moved);
    handleVoiceCommandRecognized(VOICE_COMMAND_TYPE_ITEM_NUMBER);
    return true;
  }

  private VoiceCommandPhoneNumbers.Keywords phoneKeywords() {
    // Read fresh every time, so phrasings the user replaced in Settings apply at once.
    return VoiceCommandPhoneNumbers.Keywords.from(service);
  }

  /* Asks who to call (name or phone number) when the user only said "gọi điện", and listens. */
  private void askDialNumber(VoiceCommandPhoneNumbers.CallRoute route, String missing) {
    dialStage = DIAL_STAGE_NUMBER;
    dialRoute = route;
    mainHandler.removeCallbacks(dialStageTimeout);
    mainHandler.postDelayed(dialStageTimeout, SPEECH_MAX_MS + CONFIRMATION_TIMEOUT_MS);
    String question = service.getString(R.string.voice_call_ask_number);
    speakDelayed(missing == null ? question
        : service.getString(R.string.voice_message_no_contact, missing) + ". " + question);
    if (confirmationSession != null) {
      confirmationSession.requestListenAgain();
    }
  }

  /* Runs when the asked-for recipient/number never arrives: the call is abandoned. */
  private void onDialStageTimeout() {
    if (confirmationSession != null && confirmationSession.isListening()) {
      mainHandler.postDelayed(dialStageTimeout, 250L);
      return;
    }
    if (dialStage != DIAL_STAGE_NONE) {
      dialStage = DIAL_STAGE_NONE;
      dialRoute = null;
      speakDelayed(service.getString(R.string.voice_commands_confirm_cancelled));
    }
  }

  /* Takes the spoken answer to "Bạn muốn gọi cho ai hoặc số nào?" — accepts either a number or a contact name. */
  private void handleDialAnswer(String command) {
    VoiceCommandPhoneNumbers.CallRoute route = dialRoute;
    dialStage = DIAL_STAGE_NONE;
    dialRoute = null;
    if (VoiceCommandPhrases.isCancel(command, phraseKeywords())) {
      speakDelayed(service.getString(R.string.voice_commands_confirm_cancelled));
      return;
    }
    String trimmed = command == null ? "" : command.trim();
    if (trimmed.isEmpty()) {
      speakDelayed(service.getString(R.string.voice_call_number_not_understood));
      noteCommandRan();
      return;
    }
    handleCallRequest(VoiceCommandPhoneNumbers.parseTarget(trimmed, messageKeywords(), route, false));
  }

  private void handleCallRequest(VoiceCommandPhoneNumbers.Request call) {
    if (call instanceof VoiceCommandPhoneNumbers.Request.Number) {
      String number = ((VoiceCommandPhoneNumbers.Request.Number) call).getNumber();
      openCallForTarget(VoiceCommandPhoneNumbers.grouped(number), number, call.getRoute());
    } else if (call instanceof VoiceCommandPhoneNumbers.Request.Contact) {
      resolveCallContact(
          ((VoiceCommandPhoneNumbers.Request.Contact) call).getName(), call.getRoute());
    } else if (call instanceof VoiceCommandPhoneNumbers.Request.AskNumber
        || call instanceof VoiceCommandPhoneNumbers.Request.AskVia) {
      askDialNumber(call.getRoute(), null);
    } else {
      speakDelayed(service.getString(R.string.voice_call_number_not_understood));
      noteCommandRan();
    }
  }

  /* Resolves a spoken contact name without losing a previously chosen platform. */
  private void resolveCallContact(String who, VoiceCommandPhoneNumbers.CallRoute route) {
    VoiceCommandMessages.App app = route.getApp();
    if (!route.getPhone() && app == null) {
      String platform = defaultCallPlatformPref();
      if ("zalo".equals(platform) || "messenger".equals(platform) || "telegram".equals(platform) || "whatsapp".equals(platform)) {
        VoiceCommandMessages.App selected = VoiceCommandMessages.App.valueOf(platform.toUpperCase(java.util.Locale.ROOT));
        openCallForTarget(who, "", new VoiceCommandPhoneNumbers.CallRoute(selected, false));
        return;
      }
    }
    if (app != null && app != VoiceCommandMessages.App.SMS) {
      openCallForTarget(who, "", route);
      return;
    }
    if (!VoiceCommandContacts.canRead(service)) {
      PermissionUtils.requestPermissions(service, Manifest.permission.READ_CONTACTS);
      speakDelayed(service.getString(R.string.voice_call_contacts_permission));
      noteCommandRan();
      return;
    }
    final int generation = ++callGeneration;
    contactPending = true;
    watchContactLookup(generation, true);
    new Thread(
            () -> {
              List<VoiceCommandContacts.Number> numbers = VoiceCommandContacts.numbers(service);
              VoiceCommandContacts.Found found = VoiceCommandContacts.find(numbers, who);
              mainHandler.post(
                  () -> {
                    if (generation != callGeneration) {
                      return;
                    }
                    contactPending = false;
                    if (found.getNumber() != null) {
                      VoiceCommandContacts.Number contact = found.getNumber();
                      openCallForTarget(contact.getName(), contact.getNumber(), route);
                      return;
                    }
                    if (!found.getNames().isEmpty()) {
                      List<String> choices =
                          found.getNames().subList(0, Math.min(8, found.getNames().size()));
                      VoiceCommandCallDialog.showContactChooser(
                          service,
                          service.getString(R.string.voice_call_choose_contact_title),
                          choices,
                          pickedName -> {
                            resolveCallContact(pickedName, route);
                            return kotlin.Unit.INSTANCE;
                          });
                      handleVoiceCommandRecognized(VOICE_COMMAND_TYPE_DIAL);
                      return;
                    }
                    String pref = defaultCallPlatformPref();
                    if (route.getPhone() || "phone".equals(pref) || "sim".equals(pref)) {
                      // No usable number: never substitute a social call for a phone call.
                      askDialNumber(route, who);
                      return;
                    }
                    if ("ask".equals(pref)) {
                      VoiceCommandCallDialog.showCallPlatforms(service, who, "", () -> kotlin.Unit.INSTANCE);
                    } else {
                      speakDelayed(service.getString(R.string.voice_message_no_contact, who));
                    }
                    noteCommandRan();
                  });
            })
        .start();
  }

  /*
   * Launches the chosen calling app directly when one was spoken (e.g. "qua Zalo"), or opens the
   * calling platform chooser (Phone, Zalo, Messenger, WhatsApp) when none was named.
   */
  private boolean isConfirmBeforeSendEnabled() {
    return AssistantActionSettings.confirmationsEnabled(service);
  }

  private String defaultCallPlatformPref() {
    return SharedPreferencesUtils.getSharedPreferences(service)
        .getString(
            com.google.android.accessibility.talkback.taskassistant.TaskAssistantFragment
                .PREF_DEFAULT_CALL_PLATFORM,
            "ask");
  }

  private VoiceCommandMessages.App defaultMessagePlatformPref() {
    String pref =
        SharedPreferencesUtils.getSharedPreferences(service)
            .getString(
                com.google.android.accessibility.talkback.taskassistant.TaskAssistantFragment
                    .PREF_DEFAULT_MESSAGE_PLATFORM,
                "ask");
    if ("sms".equals(pref)) return VoiceCommandMessages.App.SMS;
    if ("zalo".equals(pref)) return VoiceCommandMessages.App.ZALO;
    if ("messenger".equals(pref)) return VoiceCommandMessages.App.MESSENGER;
    if ("whatsapp".equals(pref)) return VoiceCommandMessages.App.WHATSAPP;
    if ("telegram".equals(pref)) return VoiceCommandMessages.App.TELEGRAM;
    return null;
  }

  private void openCallForTarget(
      String displayName, String number, VoiceCommandPhoneNumbers.CallRoute route) {
    VoiceCommandMessages.App app = route.getApp();
    if (app == null) {
      String pref = route.getPhone() ? "phone" : defaultCallPlatformPref();
      if ("phone".equals(pref) || "sim".equals(pref)) {
        VoiceCommandCallDialog.placeCall(
            service,
            number,
            () -> {
              speakDelayed(service.getString(R.string.voice_call_no_permission));
              return kotlin.Unit.INSTANCE;
            });
        handleVoiceCommandRecognized(VOICE_COMMAND_TYPE_DIAL);
        return;
      } else if ("zalo".equals(pref)) {
        app = VoiceCommandMessages.App.ZALO;
      } else if ("messenger".equals(pref)) {
        app = VoiceCommandMessages.App.MESSENGER;
      } else if ("whatsapp".equals(pref)) {
        app = VoiceCommandMessages.App.WHATSAPP;
      } else if ("telegram".equals(pref)) {
        app = VoiceCommandMessages.App.TELEGRAM;
      }
    }
    if (app != null && app != VoiceCommandMessages.App.SMS) {
      boolean launched = VoiceCommandCallDialog.launchCallApp(service, app, displayName, number);
      if (!launched) {
        speakDelayed(
            service.getString(
                R.string.voice_message_no_app, VoiceCommandMessages.displayName(service, app)));
        noteCommandRan();
        return;
      }
      handleVoiceCommandRecognized(VOICE_COMMAND_TYPE_DIAL);
      return;
    }
    VoiceCommandCallDialog.showCallPlatforms(
        service,
        displayName,
        number,
        () -> {
          speakDelayed(service.getString(R.string.voice_call_no_permission));
          return kotlin.Unit.INSTANCE;
        });
    handleVoiceCommandRecognized(VOICE_COMMAND_TYPE_DIAL);
  }

  /* The keywords a message command is read by: read fresh every time, so phrasings the user
   * replaced in Settings apply at once. */
  private VoiceCommandMessages.Keywords messageKeywords() {
    return VoiceCommandMessages.Keywords.from(service);
  }

  /*
   * Runs a command that sends a message or a description, if this is one. Returns true when
   * the sentence was a message command, even when the message still waits for its text or
   * its description.
   */
  private boolean handleMessageCommand(String command, EventId eventId) {
    VoiceCommandMessages.Request request =
        VoiceCommandMessages.parseCommand(command, messageKeywords());
    if (request == null) {
      return false;
    }
    VoiceCommandMessages.App chosen = request.getApp() == null ? defaultMessagePlatformPref() : request.getApp();
    if (chosen != null && chosen != VoiceCommandMessages.App.SMS && request.getDescribeScreen() == null) {
      return startSocialMessage(command, chosen);
    }
    resolveMessageRecipient(
        request.getWhoAndText(),
        request.getApp(),
        request.getDescribeScreen(),
        eventId);
    return true;
  }

  private boolean startSocialMessage(String command, VoiceCommandMessages.App app) {
    if (!VoiceCommandMessages.isAppInstalled(service, app)) {
      speakDelayed(service.getString(R.string.voice_message_no_app, VoiceCommandMessages.displayName(service, app)));
      return true;
    }
    String goal = "Nhắn tin bằng " + VoiceCommandMessages.displayName(service, app)
        + " theo yêu cầu nguyên văn " + org.json.JSONObject.quote(command)
        + ". Tìm đúng người nhận trong ứng dụng. Hỏi lại nếu có nhiều người phù hợp hoặc thiếu nội dung. "
        + "Kiểm tra tên cuộc trò chuyện và nội dung trước khi gửi. Chỉ báo đã gửi khi có bằng chứng trên màn hình.";
    if (goal.length() > 4000) {
      speakDelayed(service.getString(R.string.task_goal_too_long));
      return true;
    }
    boolean handled = com.google.android.accessibility.talkback.taskassistant.TaskAssistant.runAiFromVoice(service, goal);
    if (!handled) speakDelayed("Chưa thể tìm cuộc trò chuyện. Hãy chọn mô hình AI trong cài đặt trợ lý");
    noteCommandRan();
    return true;
  }

  /*
   * Finds the number of a message's recipient: a number said first, or the contact whose name
   * starts the message. Reading the contacts runs off the main thread; a newer command
   * cancels the lookup.
   */
  private void resolveMessageRecipient(
      String whoAndText,
      VoiceCommandMessages.App app,
      Boolean describeScreen,
      EventId eventId) {
    if (whoAndText == null || whoAndText.trim().isEmpty()) {
      askMessageRecipient(app, describeScreen);
      return;
    }
    kotlin.Pair<String, String> numberAtStart = VoiceCommandContacts.numberAtStart(whoAndText);
    if (numberAtStart != null) {
      continueMessage(
          numberAtStart.getFirst(),
          numberAtStart.getFirst(),
          app,
          numberAtStart.getSecond(),
          describeScreen,
          eventId);
      return;
    }
    if (!VoiceCommandContacts.canRead(service)) {
      PermissionUtils.requestPermissions(service, Manifest.permission.READ_CONTACTS);
      speakDelayed(service.getString(R.string.voice_message_contacts_permission));
      noteCommandRan();
      return;
    }
    final int generation = ++messageGeneration;
    contactPending = true;
    watchContactLookup(generation, false);
    new Thread(
            () -> {
              List<VoiceCommandContacts.Number> numbers = VoiceCommandContacts.numbers(service);
              kotlin.Pair<VoiceCommandContacts.Found, String> found =
                  VoiceCommandContacts.findAtStart(numbers, whoAndText);
              mainHandler.post(
                  () -> {
                    if (generation != messageGeneration) {
                      return;
                    }
                    contactPending = false;
                    if (found == null || found.getFirst().getNumber() == null) {
                      if (found != null && !found.getFirst().getNames().isEmpty()) {
                        List<String> names = found.getFirst().getNames();
                        List<String> choices = names.subList(0, Math.min(8, names.size()));
                        String remainingText = found.getSecond();
                        VoiceCommandCallDialog.showContactChooser(
                            service,
                            service.getString(R.string.voice_message_choose_contact_title),
                            choices,
                            pickedName -> {
                              VoiceCommandContacts.Number selectedContact = VoiceCommandContacts.find(numbers, pickedName).getNumber();
                              if (selectedContact != null) {
                                continueMessage(selectedContact.getName(), selectedContact.getNumber(), app,
                                    remainingText.equals(whoAndText)
                                        ? VoiceCommandContacts.textAfterName(whoAndText, selectedContact.getName()) : remainingText,
                                    describeScreen, eventId);
                              }
                              return kotlin.Unit.INSTANCE;
                            });
                        noteCommandRan();
                        return;
                      }
                      if (app == null && "ask".equals(SharedPreferencesUtils.getSharedPreferences(service)
                          .getString(com.google.android.accessibility.talkback.taskassistant.TaskAssistantFragment.PREF_DEFAULT_MESSAGE_PLATFORM, "ask"))) {
                        VoiceCommandCallDialog.showMessagePlatforms(service, whoAndText, selected -> {
                          if (selected == VoiceCommandMessages.App.SMS) {
                            speakDelayed(service.getString(R.string.voice_message_no_contact, whoAndText));
                          } else {
                            startSocialMessage("Nhắn tin cho " + whoAndText, selected);
                          }
                          return kotlin.Unit.INSTANCE;
                        });
                      } else {
                        speakDelayed(service.getString(R.string.voice_message_no_contact, whoAndText));
                      }
                      noteCommandRan();
                      return;
                    }
                    VoiceCommandContacts.Number number = found.getFirst().getNumber();
                    continueMessage(
                        number.getName(),
                        number.getNumber(),
                        app,
                        found.getSecond(),
                        describeScreen,
                        eventId);
                  });
            })
        .start();
  }

  /*
   * Carries a message on once its recipient is known: describes first when the command asked
   * for a description, asks for the text when there is none, else opens the app for it. The
   * app may also be named after the recipient, and the word joining the text dropped.
   */
  private void continueMessage(
      String name,
      String number,
      VoiceCommandMessages.App app,
      String rest,
      Boolean describeScreen,
      EventId eventId) {
    String text = rest == null ? null : rest.trim();
    if (text != null && !text.isEmpty()) {
      kotlin.Pair<VoiceCommandMessages.App, String> leading =
          VoiceCommandMessages.leadingApp(text, messageKeywords());
      if (leading.getFirst() != null) {
        app = leading.getFirst();
        text = leading.getSecond().trim();
      }
      text = VoiceCommandMessages.dropTextSeparator(text, messageKeywords()).trim();
      if (text.isEmpty()) {
        text = null;
      }
    } else {
      text = null;
    }
    if (describeScreen != null) {
      startDescribeSend(name, number, app, describeScreen, eventId);
      return;
    }
    if (text == null) {
      // "gửi cho An" with no text sends the description just made, when it is still fresh.
      if (lastDescription != null
          && SystemClock.uptimeMillis() - lastDescriptionAtMs < DESCRIBE_FRESH_MS) {
        composeMessage(name, number, app, lastDescription, /* fromDescription= */ true, eventId);
      } else {
        askMessageText(name, number, app);
      }
      return;
    }
    composeMessage(name, number, app, text, /* fromDescription= */ false, eventId);
  }

  /* Asks who to message when the user only said "nhắn tin", and listens for the recipient. */
  private void askMessageRecipient(VoiceCommandMessages.App app, Boolean describeScreen) {
    messageStage = MESSAGE_STAGE_RECIPIENT;
    messageName = null;
    messageNumber = null;
    messageApp = app;
    messageDescribeScreen = describeScreen;
    mainHandler.removeCallbacks(messageStageTimeout);
    mainHandler.postDelayed(messageStageTimeout, SPEECH_MAX_MS + CONFIRMATION_TIMEOUT_MS);
    speakDelayed(service.getString(R.string.voice_message_ask_recipient));
    if (confirmationSession != null) {
      confirmationSession.requestListenAgain();
    }
  }

  /* Takes the spoken recipient answer after "Bạn muốn nhắn tin cho ai?". */
  private void handleMessageRecipientAnswer(String command, EventId eventId) {
    VoiceCommandMessages.App app = messageApp;
    Boolean describeScreen = messageDescribeScreen;
    messageStage = MESSAGE_STAGE_NONE;
    messageApp = null;
    messageDescribeScreen = null;
    if (VoiceCommandPhrases.isCancel(command, phraseKeywords())) {
      speakDelayed(service.getString(R.string.voice_commands_confirm_cancelled));
      return;
    }
    String trimmed = command == null ? "" : command.trim();
    if (trimmed.isEmpty()) {
      speakDelayed(service.getString(R.string.voice_message_no_recipient));
      noteCommandRan();
      return;
    }
    kotlin.Pair<VoiceCommandMessages.App, String> trailing =
        VoiceCommandMessages.extractTrailingApp(trimmed, messageKeywords());
    if (trailing.getFirst() != null) {
      if (app == null) {
        app = trailing.getFirst();
      }
      trimmed = trailing.getSecond().trim();
    }
    resolveMessageRecipient(trimmed, app, describeScreen, eventId);
  }

  /* Asks for the text of a message whose recipient is known, and listens for it. */
  private void askMessageText(String name, String number, VoiceCommandMessages.App app) {
    messageStage = MESSAGE_STAGE_TEXT;
    messageName = name;
    messageNumber = number;
    messageApp = app;
    mainHandler.removeCallbacks(messageStageTimeout);
    mainHandler.postDelayed(messageStageTimeout, SPEECH_MAX_MS + CONFIRMATION_TIMEOUT_MS);
    speakDelayed(service.getString(R.string.voice_message_ask_text, name));
    if (confirmationSession != null) {
      confirmationSession.requestListenAgain();
    }
  }

  /* Runs when the asked-for text never arrives: the message is abandoned. */
  private void onMessageStageTimeout() {
    if (confirmationSession != null && confirmationSession.isListening()) {
      mainHandler.postDelayed(messageStageTimeout, 250L);
      return;
    }
    if (messageStage != MESSAGE_STAGE_NONE) {
      messageStage = MESSAGE_STAGE_NONE;
      messageName = null;
      messageNumber = null;
      messageApp = null;
      speakDelayed(service.getString(R.string.voice_commands_confirm_cancelled));
    }
  }

  /* Takes the spoken answer to the message command's question for a text. */
  private void handleMessageTextAnswer(String command, EventId eventId) {
    String name = messageName;
    String number = messageNumber;
    VoiceCommandMessages.App app = messageApp;
    messageStage = MESSAGE_STAGE_NONE;
    messageName = null;
    messageNumber = null;
    messageApp = null;
    if (VoiceCommandPhrases.isCancel(command, phraseKeywords())) {
      speakDelayed(service.getString(R.string.voice_commands_confirm_cancelled));
      return;
    }
    String text = command == null ? null : command.trim();
    if (text == null || text.isEmpty()) {
      speakDelayed(service.getString(R.string.voice_message_not_sent));
      noteCommandRan();
      return;
    }
    composeMessage(name, number, app, text, /* fromDescription= */ false, eventId);
  }

  private void composeMessage(
      String name,
      String number,
      VoiceCommandMessages.App app,
      String text,
      boolean fromDescription,
      EventId eventId) {
    if (app == null) {
      app = defaultMessagePlatformPref();
    }
    if (app != null && app != VoiceCommandMessages.App.SMS) {
      startSocialMessage("Gửi cho " + org.json.JSONObject.quote(name + ", số " + number)
          + " nội dung " + org.json.JSONObject.quote(text), app);
      return;
    }
    if (app == null) {
      List<VoiceCommandMessages.App> available = VoiceCommandMessages.availableMessageApps(service);
      if (available.size() > 1) {
        copyToClipboard(text);
        VoiceCommandCallDialog.showMessagePlatforms(
            service,
            name,
            pickedApp -> {
              composeMessage(name, number, pickedApp, text, fromDescription, eventId);
              return kotlin.Unit.INSTANCE;
            });
        noteCommandRan();
        return;
      }
    }
    VoiceCommandMessages.App chosen = app == null ? VoiceCommandMessages.App.SMS : app;
    copyToClipboard(text);
    List<Intent> intents = VoiceCommandMessages.intentsFor(service, chosen, number, text);
    if (intents.isEmpty()) {
      String appName = VoiceCommandMessages.displayName(service, chosen);
      speakDelayed(service.getString(R.string.voice_message_no_app, appName));
      noteCommandRan();
      return;
    }
    boolean started = false;
    for (Intent intent : intents) {
      try {
        service.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        started = true;
        break;
      } catch (ActivityNotFoundException | SecurityException e) {
        LogUtils.w(LOG_TAG, "No app for message intent %s: %s", intent, e);
      }
    }
    if (!started) {
      speakDelayed(service.getString(R.string.voice_message_no_app_for_action));
      noteCommandRan();
      return;
    }
    final int generation = messageGeneration;
    messagePending = true;
    mainHandler.postDelayed(
        () -> {
          if (generation != messageGeneration) return;
          if (isConfirmBeforeSendEnabled()) {
            askSendConfirmation(name, text, fromDescription, generation, () -> pressSend(name, number, text, generation));
          } else {
            pressSend(name, number, text, generation);
          }
        },
        MESSAGE_COMPOSE_GAP_MS);
  }

  /*
   * Asks whether to send [text] to [name]. A description is spoken first, so the user hears
   * what is about to be sent, and the question only comes once the reading has finished.
   */
  private void askSendConfirmation(
      String name, String text, boolean fromDescription, int generation, Runnable sendAction) {
    if (generation != messageGeneration) return;
    if (fromDescription) {
      speakDelayed(text);
      afterSpeech(
          () -> {
            if (generation == messageGeneration) requestConfirmationText(
                  service.getString(R.string.voice_message_confirm_description, name),
                  sendAction, () -> messagePending = false);
          });
      return;
    }
    requestConfirmationText(
        service.getString(R.string.voice_message_confirm, name, text), sendAction, () -> messagePending = false);
  }

  private void pressSend(String name, String number, String text, int generation) {
    String packageName = android.provider.Telephony.Sms.getDefaultSmsPackage(service);
    VoiceCommandMessageSender.send(service, name, number, text, packageName == null ? "" : packageName,
        () -> generation == messageGeneration,
        result -> {
          messagePending = false;
          speakDelayed(result);
          handleVoiceCommandRecognized(VOICE_COMMAND_TYPE_ACTION);
        });
  }

  /*
   * Asks for a description of the screen, or of the focused image, and sends it to [name]
   * when it arrives. The description is not shown in a dialog: its text goes to the message
   * instead, and is read back in the confirmation question.
   */
  private void startDescribeSend(
      String name,
      String number,
      VoiceCommandMessages.App app,
      boolean screen,
      EventId eventId) {
    if (accessibilityFocusMonitor.getAccessibilityFocus(/* useInputFocusIfEmpty= */ false)
        == null) {
      speakDelayed(
          service.getString(
              screen
                  ? R.string.voice_message_no_description
                  : R.string.voice_message_no_description_image));
      noteCommandRan();
      return;
    }
    final int requestId = ++describeRequestId;
    describeForScreen = screen;
    mainHandler.removeCallbacks(describeTimeout);
    describeReceiver =
        text -> mainHandler.post(() -> onDescriptionArrived(requestId, name, number, app, text));
    GeminiActor.expectDescription(describeReceiver);
    service.performCatalogAction(
        service.getString(
            screen
                ? R.string.shortcut_value_screen_overview
                : R.string.shortcut_value_describe_image));
    mainHandler.postDelayed(describeTimeout, DESCRIBE_TIMEOUT_MS);
  }

  /* Takes the text of a description asked for by a send command, and sends it. */
  private void onDescriptionArrived(
      int requestId,
      String name,
      String number,
      VoiceCommandMessages.App app,
      String text) {
    if (requestId != describeRequestId) {
      return;
    }
    mainHandler.removeCallbacks(describeTimeout);
    describeReceiver = null;
    if (text == null || text.trim().isEmpty()) {
      speakDelayed(service.getString(R.string.voice_message_no_description));
      noteCommandRan();
      return;
    }
    lastDescription = text;
    lastDescriptionAtMs = SystemClock.uptimeMillis();
    composeMessage(name, number, app, text, /* fromDescription= */ true, EVENT_ID_UNTRACKED);
  }

  /* Runs when a description for sending never arrives: the send is abandoned. */
  private void onDescribeTimeout() {
    if (describeReceiver != null) {
      GeminiActor.forgetDescription(describeReceiver);
      describeReceiver = null;
      speakDelayed(
          service.getString(
              describeForScreen
                  ? R.string.voice_message_no_description
                  : R.string.voice_message_no_description_image));
      noteCommandRan();
    }
  }

  /* Runs [then] once Meridian has stopped speaking, or after a time limit. */
  private void afterSpeech(Runnable then) {
    final long start = SystemClock.uptimeMillis();
    final boolean[] started = {false};
    Runnable check =
        new Runnable() {
          @Override
          public void run() {
            boolean speaking = service.getSpeechController().isSpeaking()
                || AssistantVoiceSpeaker.get(service).isSpeaking();
            started[0] = started[0] || speaking;
            long elapsed = SystemClock.uptimeMillis() - start;
            if (speaking && elapsed < SPEECH_MAX_MS) {
              mainHandler.postDelayed(this, SPEECH_POLL_MS);
            } else if (!started[0] && elapsed < SPEECH_START_MS) {
              mainHandler.postDelayed(this, SPEECH_POLL_MS);
            } else {
              then.run();
            }
          }
        };
    mainHandler.postDelayed(check, SPEECH_POLL_MS);
  }

  /* Puts [text] on the clipboard, so a message is not lost when its app cannot take it. */
  private void copyToClipboard(String text) {
    ClipboardManager clipboard = service.getSystemService(ClipboardManager.class);
    if (clipboard != null) {
      clipboard.setPrimaryClip(ClipData.newPlainText(null, text));
    }
  }

  /* Runs a command carrying a spoken percentage or a countdown duration, if this is one. */
  private boolean handleParameterCommand(String command, EventId eventId) {
    VoiceCommandPhoneNumbers.Request call =
        VoiceCommandPhoneNumbers.parseCommand(command, phoneKeywords(), messageKeywords());
    if (call != null) {
      handleCallRequest(call);
      return true;
    }
    VoiceCommandParameters.Keywords keywords = parameterKeywords();
    VoiceCommandParameters.Percent percent =
        VoiceCommandParameters.parsePercent(command, keywords);
    if (percent != null) {
      applyPercent(percent);
      reportVoiceResult(true);
      noteCommandRan();
      return true;
    }
    VoiceCommandParameters.RelativePercent relative =
        VoiceCommandParameters.parseRelativePercent(command, keywords);
    if (relative != null) {
      applyRelativePercent(relative);
      reportVoiceResult(true);
      noteCommandRan();
      return true;
    }
    Long alarmMillis = VoiceCommandParameters.parseDurationMillis(command, keywords);
    Long clockMillis = VoiceCommandParameters.parseClockAlarmMillis(command, keywords, System.currentTimeMillis());
    if (alarmMillis != null && clockMillis != null) {
      requestAnswerFromAssistant("Bạn muốn báo thức theo giờ hay đếm ngược? Hãy nói lại với lúc hoặc sau", answer -> {
        if (answer != null) handleSpeechCommand(answer, false);
      });
      return true;
    }
    if (alarmMillis != null) {
      VoiceCommandActions.startCountdownAlarm(service, alarmMillis);
      reportVoiceResult(true);
      speakDelayed(
          service.getString(
              R.string.countdown_alarm_added, Stopwatch.formatElapsed(service, alarmMillis)));
      noteCommandRan();
      return true;
    }
    if (clockMillis != null) {
      VoiceCommandActions.startCountdownAlarm(service, clockMillis);
      reportVoiceResult(true);
      speakDelayed(
          service.getString(
              R.string.countdown_alarm_added, Stopwatch.formatElapsed(service, clockMillis)));
      noteCommandRan();
      return true;
    }
    if (VoiceCommandParameters.isAlarmRequest(command, keywords)) {
      reportVoiceResult(false);
      speakDelayed("Thời gian chưa hợp lệ. Hãy nêu lúc mấy giờ hoặc sau bao lâu");
      return true;
    }
    Integer itemNumber = VoiceCommandParameters.parseItemNumber(command, keywords);
    if (itemNumber != null) {
      return goToItemNumber(itemNumber, eventId);
    }
    return false;
  }

  /* Runs the catalog action whose name the recognized text matches, if any. */
  private boolean handleCatalogCommand(String command, EventId eventId) {
    if (catalogEntries == null) {
      catalogEntries = VoiceCommandCatalog.entries(service);
    }
    // An action name can carry a repeat count: "<name> <count> <times word>".
    VoiceCommandParameters.Repeat repeat =
        VoiceCommandParameters.parseRepeat(command, parameterKeywords());
    String text = repeat != null ? repeat.getText() : command;
    // Taught phrases are matched before the catalog, so they win over action names.
    VoiceCommandMatcher.Match match = null;
    boolean fromPhrase = false;
    List<VoiceCommandPhrases.Phrase> phrases = VoiceCommandPhrases.load(service);
    if (!phrases.isEmpty()) {
      match = VoiceCommandMatcher.INSTANCE.match(text, VoiceCommandPhrases.entries(phrases));
      fromPhrase = match != null;
    }
    if (match == null) {
      match = VoiceCommandMatcher.INSTANCE.match(text, catalogEntries);
    }
    if (match == null) {
      return false;
    }
    if (fromPhrase) {
      runPhraseValues(VoiceCommandPhrases.splitValues(match.getValue()), repeat, eventId);
    } else {
      runCatalogValue(match.getValue(), match.getPhrase(), repeat, eventId);
    }
    return true;
  }

  private boolean catalogBusy;

  private void runPhraseValues(
      List<String> values, VoiceCommandParameters.Repeat repeat, EventId eventId) {
    if (values.size() == 1) {
      runCatalogValue(values.get(0), catalogLabel(values.get(0)), repeat, eventId);
    } else {
      catalogBusy = true;
      runCatalogSequence(values, 0, catalogGeneration, eventId);
    }
  }

  private void runCatalogValue(
      String value, String label, VoiceCommandParameters.Repeat repeat, EventId eventId) {
    performCatalogValue(value, repeat, eventId);
  }

  private void performCatalogValue(
      String value, VoiceCommandParameters.Repeat repeat, EventId eventId) {
    int count = value.equals(service.getString(R.string.shortcut_value_submit_text))
        ? 1 : repeat == null ? 1 : repeat.getCount();
    catalogBusy = true;
    runCatalogSequence(java.util.Collections.nCopies(count, value), 0, catalogGeneration, eventId);
  }

  private void scheduleCatalog(Runnable action, long delay) {
    mainHandler.postAtTime(action, catalogCallbacks, android.os.SystemClock.uptimeMillis() + delay);
  }

  private boolean canRunCatalog(int generation) {
    return generation == catalogGeneration && TalkBackService.isServiceActive()
        && !com.google.android.accessibility.talkback.pause.PauseController.isPaused()
        && !com.google.android.accessibility.utils.monitor.ScreenMonitor.isDeviceLocked(service);
  }

  private void runCatalogSequence(List<String> values, int index, int generation, EventId eventId) {
    waitForCatalog(values, index, generation, eventId, android.os.SystemClock.uptimeMillis() + 15000);
  }

  private void waitForCatalog(List<String> values, int index, int generation, EventId eventId, long deadline) {
    if (!canRunCatalog(generation)) {
      if (generation == catalogGeneration) {
        catalogBusy = false;
        reportVoiceEvent("cancel");
      }
      return;
    }
    if (pendingFreeAnswer != null || pendingConfirmationAction != null) { catalogBusy = false; return; }
    if (contactPending || messagePending || AssistantVoiceSpeaker.get(service).isSpeaking()
        || com.google.android.accessibility.talkback.taskassistant.TaskAssistant.hasPendingWork()
        || com.google.android.accessibility.talkback.appstore.MeridianAssistantIntegration.hasPendingWork()) {
      if (android.os.SystemClock.uptimeMillis() >= deadline) {
        catalogBusy = false;
        reportVoiceResult(false);
        speakDelayed("Chuỗi đã dừng vì thao tác trước chưa hoàn tất");
      } else scheduleCatalog(() -> waitForCatalog(values, index, generation, eventId, deadline), 200);
      return;
    }
    if (index >= values.size()) {
      catalogBusy = false;
      reportVoiceResult(true);
      return;
    }
    String value = values.get(index);
    Runnable execute = () -> {
      if (!canRunCatalog(generation)) { catalogBusy = false; return; }
      if (!service.tryPerformCatalogAction(value, eventId)) {
        catalogBusy = false;
        reportVoiceResult(false);
        speakDelayed("Chưa thực hiện được thao tác. Chuỗi đã dừng");
        return;
      }
      handleVoiceCommandRecognized(VOICE_COMMAND_TYPE_ACTION);
      com.google.android.accessibility.talkback.taskassistant.AssistantRequestTrace.note("catalog_step=" + index);
      scheduleCatalog(() -> runCatalogSequence(values, index + 1, generation, eventId), MACRO_STEP_INTERVAL_MS);
    };
    if (value.equals(service.getString(R.string.shortcut_value_submit_text))) {
      requestConfirmationText("Gửi văn bản đang soạn?", execute, () -> catalogBusy = false);
    } else {
      execute.run();
    }
  }

  private List<String> getCommandList(int[] formattedCommandArray, int[] parameterArrays) {
    List<String> commandList = new ArrayList<>();
    for (int i = 0; i < formattedCommandArray.length; i++) {
      for (String format : phrasesFor(formattedCommandArray[i])) {
        for (int j = 0; j < parameterArrays.length; j++) {
          commandList.add(String.format(format, service.getString(parameterArrays[j])));
        }
      }
    }

    return commandList;
  }

  private void handleVoiceCommandRecognized(@VoiceCommandTypeId int type) {
    if (analytics != null) {
      analytics.onVoiceCommandEvent(VOICE_COMMAND_RECOGNIZED);
      analytics.onVoiceCommandType(type);
    }
    noteCommandRan();
  }

  private boolean containsAll(String command, int stringResId1, int stringResId2) {
    return containsWord(command, stringResId1) && containsWord(command, stringResId2);
  }

  private int contains(String command, int[] stringResIdArray) {
    if (command == null || stringResIdArray == null) {
      return -1;
    }
    for (int i = 0; i < stringResIdArray.length; i++) {
      if (containsWord(command, stringResIdArray[i])) {
        return i;
      }
    }
    return -1;
  }

  private boolean containsWord(String command, int stringResId) {
    String[] commandSplit = command.split("\\s|\\p{Punct}");
    if (equals((command), stringResId)) {
      return true;
    }
    for (int i = 0; i < commandSplit.length; i++) {
      if (equals(commandSplit[i], stringResId)) {
        return true;
      }
    }
    if (!fuzzyLegacyPass) {
      return false;
    }
    // A command word said without its diacritics still names the command.
    for (String phrase : phrasesFor(stringResId)) {
      String word = VoiceCommandPhrases.identity(phrase);
      if (word.isEmpty()) {
        continue;
      }
      for (int i = 0; i < commandSplit.length; i++) {
        if (VoiceCommandPhrases.identity(commandSplit[i]).equals(word)) {
          return true;
        }
      }
    }
    return false;
  }

  private @Nullable String equals(String command, List<String> stringList) {
    for (int i = 0; i < stringList.size(); i++) {
      if (command.equals(stringList.get(i).toLowerCase())) {
        return command;
      }
    }
    if (!fuzzyLegacyPass) {
      return null;
    }
    List<VoiceCommandMatcher.Entry> entries = new ArrayList<>();
    for (int i = 0; i < stringList.size(); i++) {
      entries.add(new VoiceCommandMatcher.Entry(stringList.get(i), Integer.toString(i)));
    }
    VoiceCommandMatcher.Match match = VoiceCommandMatcher.INSTANCE.match(command, entries);
    return match == null
        ? null
        : stringList.get(Integer.parseInt(match.getValue())).toLowerCase();
  }

  private boolean equals(String command, int stringResId) {
    List<String> phrases = phrasesFor(stringResId);
    for (String phrase : phrases) {
      if (command.equals(phrase.toLowerCase())) {
        return true;
      }
    }
    if (!fuzzyLegacyPass) {
      return false;
    }
    List<VoiceCommandMatcher.Entry> entries = new ArrayList<>();
    for (String phrase : phrases) {
      entries.add(new VoiceCommandMatcher.Entry(phrase, ""));
    }
    return VoiceCommandMatcher.INSTANCE.match(command, entries) != null;
  }

  private boolean startsWith(String command, int stringResId) {
    for (String phrase : phrasesFor(stringResId)) {
      if (command.startsWith(phrase.toLowerCase())) {
        return true;
      }
    }
    return false;
  }

  private int startsWith(String command, int[] stringResIdArray) {
    if (command == null || stringResIdArray == null) {
      return -1;
    }
    for (int i = 0; i < stringResIdArray.length; i++) {
      for (String phrase : phrasesFor(stringResIdArray[i])) {
        if (command.startsWith(phrase.toLowerCase())) {
          return stringResIdArray[i];
        }
      }
    }
    return -1;
  }

  private int equals(String command, int[] stringResIdArray) {
    if (command == null || stringResIdArray == null) {
      return -1;
    }
    for (int i = 0; i < stringResIdArray.length; i++) {
      for (String phrase : phrasesFor(stringResIdArray[i])) {
        if (command.equals(phrase.toLowerCase())) {
          return stringResIdArray[i];
        }
      }
    }
    if (!fuzzyLegacyPass) {
      return -1;
    }
    List<VoiceCommandMatcher.Entry> entries = new ArrayList<>();
    for (int i = 0; i < stringResIdArray.length; i++) {
      for (String phrase : phrasesFor(stringResIdArray[i])) {
        entries.add(
            new VoiceCommandMatcher.Entry(phrase, Integer.toString(stringResIdArray[i])));
      }
    }
    VoiceCommandMatcher.Match match = VoiceCommandMatcher.INSTANCE.match(command, entries);
    return match == null ? -1 : Integer.parseInt(match.getValue());
  }

  /* Returns the tail of command-string after the stringResId prefix. */
  private CharSequence remainder(String command, int stringResId) {
    String best = null;
    for (String phrase : phrasesFor(stringResId)) {
      String prefix = phrase.toLowerCase();
      if (command.startsWith(prefix) && (best == null || prefix.length() > best.length())) {
        best = prefix;
      }
    }
    if (best != null) {
      return command.substring(best.length());
    }
    CharSequence prefix = service.getString(stringResId).toLowerCase();
    return command.substring(prefix.length());
  }

  /**
   * The phrasings a string resource is matched by: the ones the user set for it in
   * Settings when they replaced them, or the resource's own text otherwise.
   */
  private List<String> phrasesFor(int resId) {
    List<String> override = VoiceCommandSpeechOverrides.forResource(service, resId);
    if (override != null) {
      return override;
    }
    return Collections.singletonList(service.getString(resId));
  }

  private @Nullable AccessibilityNodeInfoCompat getEditTextFocus() {
    // TODO: Apply the input focus node if the accessibility focus is on IME window.
    @Nullable AccessibilityNodeInfoCompat node =
        accessibilityFocusMonitor.getAccessibilityFocus(/* useInputFocusIfEmpty= */ true);
    if (Role.getRole(node) == Role.ROLE_EDIT_TEXT) {
      return node;
    } else {
      return null;
    }
  }

  /* Whether [command] asks for continuous listening in this session. */
  private boolean isContinuousStartCommand(String command) {
    List<String> phrases =
        VoiceCommandSpeechOverrides.forResource(service, R.string.voice_continuous_start_commands);
    if (phrases == null) {
      phrases = VoiceCommandBilingual.list(service, R.string.voice_continuous_start_commands);
    }
    Set<String> words = new HashSet<>();
    for (String word : phrases) {
      words.add(VoiceCommandPhrases.identity(word));
    }
    return words.contains(VoiceCommandPhrases.identity(command));
  }

  private VoiceCommandChain.Keywords chainKeywords() {
    if (chainKeywords == null) {
      chainKeywords = VoiceCommandChain.Keywords.from(service);
    }
    return chainKeywords;
  }

  /*
   * Runs a sentence as a chain of commands joined by a connector word, in order. A part
   * nothing recognizes is skipped and the rest still run. Returns false when the sentence
   * is not a chain.
   */
  private boolean tryChainedCommands(String command, EventId eventId) {
    List<String> parts = VoiceCommandChain.split(command, chainKeywords());
    if (parts.size() < 2) {
      return false;
    }
    final int chainId = ++chainGeneration;
    chainBusy = true;
    runChainedSequence(parts, 0, chainId, eventId, android.os.SystemClock.uptimeMillis() + 15000);
    return true;
  }

  private void runChainedSequence(List<String> parts, int index, int generation, EventId eventId, long deadline) {
    if (generation != chainGeneration) return;
    if (soundFailed) {
      chainBusy = false;
      return;
    }
    if (pendingConfirmationAction != null || pendingFreeAnswer != null || phraseStage != PHRASE_STAGE_NONE
        || dialStage != DIAL_STAGE_NONE || messageStage != MESSAGE_STAGE_NONE) {
      chainBusy = false;
      reportVoiceEvent("waiting");
      return;
    }
    if (hasPendingOperations()) {
      if (android.os.SystemClock.uptimeMillis() >= deadline) {
        chainGeneration++;
        chainBusy = false;
        reportVoiceResult(false);
        speakDelayed("Chuỗi đã dừng vì thao tác trước chưa hoàn tất");
      } else scheduleCatalog(() -> runChainedSequence(parts, index, generation, eventId, deadline), 200);
      return;
    }
    if (index >= parts.size()) {
      chainBusy = false;
      reportVoiceResult(true);
      return;
    }
    if (!handleChainedPart(generation, parts.get(index), eventId)) {
      chainGeneration++;
      chainBusy = false;
      reportVoiceResult(false);
      speakDelayed("Chuỗi đã dừng vì chưa xác nhận được kết quả của lệnh");
      return;
    }
    scheduleCatalog(() -> runChainedSequence(parts, index + 1, generation, eventId,
        android.os.SystemClock.uptimeMillis() + 15000), MACRO_STEP_INTERVAL_MS);
  }

  /* Runs one part of a chain, unless an earlier part took the session over. */
  private boolean handleChainedPart(int chainId, String part, EventId eventId) {
    if (chainId != chainGeneration) {
      return false;
    }
    if (pendingConfirmationAction != null || phraseStage != PHRASE_STAGE_NONE
        || dialStage != DIAL_STAGE_NONE || messageStage != MESSAGE_STAGE_NONE
        || describeReceiver != null) {
      // A part asked a question: the chain stops there and the rest is dropped.
      chainGeneration++;
      return false;
    }
    return handleSpeechCommand(part, /* isPartialResult= */ false, /* chainedPart= */ true);
  }

  /* Tells the listening session that a command just ran. */
  private void noteCommandRan() {
    if (confirmationSession != null) {
      confirmationSession.noteCommandRan();
    }
  }

  /* Speaks the feedback for a command nothing recognized. */
  private void speakUnrecognized(String command) {
    reportVoiceResult(false);
    if (echoNotRecognizedTextEnabled) {
      speakDelayed(
          service.getString(R.string.voice_commands_echo_feedback_not_recognized, command));
    } else {
      speakDelayed("Chưa nghe rõ, hãy nói lại.");
    }
  }

  /* Drops an AI answer still on its way, without a word. */
  private void invalidateAiFallback() {
    aiRequestId++;
    aiCommand = null;
    mainHandler.removeCallbacks(aiFallbackTimeout);
    VoiceCommandAi.cancel();
  }

  /*
   * Hands an unmatched sentence to the AI fallback, when the user turned it on. Returns
   * true when the fallback took the sentence over; its outcome is spoken when it lands.
   */
  private boolean startAiFallback(String command, EventId eventId) {
    if (!VoiceCommandAi.isEnabled(service)) {
      return false;
    }
    if (catalogEntries == null) {
      catalogEntries = VoiceCommandCatalog.entries(service);
    }
    List<VoiceCommandMatcher.Entry> entries = new ArrayList<>();
    entries.addAll(VoiceCommandPhrases.entries(VoiceCommandPhrases.load(service)));
    entries.addAll(catalogEntries);
    final int requestId = ++aiRequestId;
    aiCommand = command;
    reportVoiceEvent("processing");
    mainHandler.postDelayed(aiFallbackTimeout, AI_FALLBACK_TIMEOUT_MS);
    VoiceCommandAi.interpret(
        service,
        command,
        entries,
        interpretation -> {
          mainHandler.post(() -> onAiInterpretation(requestId, interpretation, eventId));
          return kotlin.Unit.INSTANCE;
        });
    return true;
  }

  /* Runs what the AI made of one sentence, or calls it unrecognized after all. */
  private void onAiInterpretation(
      int requestId, VoiceCommandAi.Interpretation interpretation, EventId eventId) {
    if (requestId != aiRequestId) {
      // A newer command, or the timeout, already settled this sentence.
      return;
    }
    mainHandler.removeCallbacks(aiFallbackTimeout);
    String command = aiCommand;
    aiCommand = null;
    aiRequestId++;
    if (interpretation instanceof VoiceCommandAi.Interpretation.Failure) {
      reportVoiceResult(false);
      speakDelayed(((VoiceCommandAi.Interpretation.Failure) interpretation).getFailure().userMessage(service));
    } else if (interpretation instanceof VoiceCommandAi.Interpretation.Action) {
      VoiceCommandAi.Interpretation.Action action =
          (VoiceCommandAi.Interpretation.Action) interpretation;
      VoiceCommandMatcher.Entry entry = action.getEntry();
      // The pick runs at once, with no confirmation, and its name is spoken first, so the
      // user hears what their sentence was understood as.
      speakDelayed(entry.getPhrase());
      VoiceCommandParameters.Repeat repeat =
          action.getRepeat() > 1
              ? new VoiceCommandParameters.Repeat(entry.getPhrase(), action.getRepeat())
              : null;
      runCatalogValue(entry.getValue(), entry.getPhrase(), repeat, eventId);
    } else if (interpretation instanceof VoiceCommandAi.Interpretation.Percent) {
      applyPercent(((VoiceCommandAi.Interpretation.Percent) interpretation).getPercent());
      reportVoiceResult(true);
    } else if (interpretation instanceof VoiceCommandAi.Interpretation.Alarm) {
      long durationMillis =
          ((VoiceCommandAi.Interpretation.Alarm) interpretation).getDurationMillis();
      VoiceCommandActions.startCountdownAlarm(service, durationMillis);
      reportVoiceResult(true);
      speakDelayed(
          service.getString(
              R.string.countdown_alarm_added, Stopwatch.formatElapsed(service, durationMillis)));
    } else {
      if (command != null
          && com.google.android.accessibility.talkback.taskassistant.TaskAssistant.runAiFromVoice(
              service, command)) {
        return;
      }
      if (analytics != null) analytics.onVoiceCommandEvent(VOICE_COMMAND_UNRECOGNIZED);
      speakUnrecognized(command);
    }
  }

  /* Runs when the AI answer never arrives: the sentence is called unrecognized after all. */
  private void onAiFallbackTimeout() {
    if (aiCommand == null) {
      return;
    }
    aiCommand = null;
    aiRequestId++;
    VoiceCommandAi.cancel();
    reportVoiceResult(false);
    speakDelayed("Dịch vụ AI chưa trả lời kịp. Yêu cầu đã dừng, hãy thử lại");
  }

  /** Delay to announce message to inform user. */
  private void speakDelayed(String text) {
    AssistantVoiceSpeaker.get(service)
        .speak(
            AssistantVoiceSpeaker.OWNER_ASSISTANT,
            text,
            false,
            () -> {
              SpeakOptions speakOptions =
                  AssistantVoicePrefs.speechOptions(service, SpeakOptions.create())
                      .setFlags(
                          FeedbackItem.FLAG_NO_HISTORY
                              | FeedbackItem.FLAG_FORCE_FEEDBACK_ALL);
              pipeline.returnFeedback(
                  EVENT_ID_UNTRACKED,
                  Feedback.speech(text, speakOptions).setDelayMs(RECOGNITION_SPEECH_DELAY_MS));
            });
  }

  private void speakVolumeDelayed(String text) {
    AssistantVoiceSpeaker.get(service)
        .speak(
            AssistantVoiceSpeaker.OWNER_ASSISTANT,
            text,
            false,
            () ->
                pipeline.returnFeedback(
                    EVENT_ID_UNTRACKED,
                    Feedback.speech(text, AssistantVoicePrefs.speechOptions(service, VolumeFeedback.speakOptions()))
                        .setDelayMs(RECOGNITION_SPEECH_DELAY_MS)));
  }

  private boolean sendInterpretation(Interpretation.VoiceCommand.Action action, EventId eventId) {
    return sendInterpretation(action, /* node= */ null, /* text= */ null, eventId);
  }

  private boolean sendInterpretation(
      Interpretation.VoiceCommand.Action action,
      AccessibilityNodeInfoCompat node,
      EventId eventId) {
    return sendInterpretation(action, node, /* text= */ null, eventId);
  }

  private boolean sendInterpretation(
      Interpretation.VoiceCommand.Action action, CharSequence text, EventId eventId) {
    return sendInterpretation(action, /* node= */ null, text, eventId);
  }

  private boolean sendInterpretation(
      Interpretation.VoiceCommand.Action action,
      AccessibilityNodeInfoCompat node,
      CharSequence text,
      EventId eventId) {
    boolean result = interpretationReceiver.input(
        eventId,
        /* event= */ null,
        Interpretation.VoiceCommand.create(action, node, /* granularity= */ null, text));
    reportVoiceResult(result);
    return result;
  }

  private boolean sendInterpretation(
      Interpretation.VoiceCommand.Action action, CursorGranularity granularity, EventId eventId) {
    boolean result = interpretationReceiver.input(
        eventId,
        /* event= */ null,
        Interpretation.VoiceCommand.create(
            action, /* targetNode= */ null, granularity, /* text= */ null));
    reportVoiceResult(result);
    return result;
  }

  private boolean handleDeviceCommand(String command) {
    long generation = soundGeneration;
    VoiceCommandCompletion result = new VoiceCommandCompletion(
        success -> {
          if (deviceCompletion != null && !deviceCompletion.isPending()) deviceCompletion = null;
          if (generation == soundGeneration) reportVoiceResult(success);
        },
        () -> generation == soundGeneration && TalkBackService.isServiceActive()
            && !com.google.android.accessibility.talkback.pause.PauseController.isPaused()
            && !com.google.android.accessibility.utils.monitor.ScreenMonitor.isDeviceLocked(service));
    if (VoiceCommandDeviceActions.tryHandleWithCompletion(
        service, command, spoken -> { speakDelayed(spoken); return kotlin.Unit.INSTANCE; }, result)) {
      if (result.isPending()) {
        deviceCompletion = result;
        reportVoiceEvent("processing");
      }
      return true;
    }
    if (chainBusy) return false;
    return VoiceCommandDeviceActions.tryHandle(
        service, command, spoken -> { speakDelayed(spoken); return kotlin.Unit.INSTANCE; });
  }

  private void reportVoiceResult(boolean success) {
    reportVoiceEvent(success ? "success" : "error");
  }

  private void reportVoiceEvent(String event) {
    if (event.equals("success") && (catalogBusy || chainBusy)) return;
    if (event.equals("success") || event.equals("error") || event.equals("cancel")) {
      if (soundTerminal) return;
      soundTerminal = true;
      soundFailed = !event.equals("success");
    }
    AssistantSoundEffects.reportEvent(service, event);
  }
}

