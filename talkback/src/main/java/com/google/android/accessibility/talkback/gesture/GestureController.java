/*
 * Copyright (C) 2015 Google Inc.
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

package com.google.android.accessibility.talkback.gesture;

import static android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_ACCESSIBILITY_ALL_APPS;
import static com.google.android.accessibility.talkback.Feedback.AdjustVolume.Action.DECREASE_VOLUME;
import static com.google.android.accessibility.talkback.Feedback.AdjustVolume.Action.INCREASE_VOLUME;
import static com.google.android.accessibility.talkback.Feedback.AdjustVolume.StreamType.STREAM_TYPE_ACCESSIBILITY;
import static com.google.android.accessibility.talkback.Feedback.ContinuousRead.Action.START_AT_CURSOR;
import static com.google.android.accessibility.talkback.Feedback.ContinuousRead.Action.START_AT_TOP;
import static com.google.android.accessibility.talkback.Feedback.DimScreen.Action.BRIGHTEN;
import static com.google.android.accessibility.talkback.Feedback.DimScreen.Action.DIM;
import static com.google.android.accessibility.talkback.Feedback.EditText.Action.CLEAR_ALL;
import static com.google.android.accessibility.talkback.Feedback.EditText.Action.CLEAR_SELECTION;
import static com.google.android.accessibility.talkback.Feedback.EditText.Action.APPEND_COPY;
import static com.google.android.accessibility.talkback.Feedback.EditText.Action.COPY;
import static com.google.android.accessibility.talkback.Feedback.EditText.Action.CURSOR_TO_BEGINNING;
import static com.google.android.accessibility.talkback.Feedback.EditText.Action.CURSOR_TO_END;
import static com.google.android.accessibility.talkback.Feedback.EditText.Action.CUT;
import static com.google.android.accessibility.talkback.Feedback.EditText.Action.END_SELECT;
import static com.google.android.accessibility.talkback.Feedback.EditText.Action.PASTE;
import static com.google.android.accessibility.talkback.Feedback.EditText.Action.SELECT_ALL;
import static com.google.android.accessibility.talkback.Feedback.EditText.Action.START_SELECT;
import static com.google.android.accessibility.talkback.Feedback.EditText.Action.TOGGLE_VOICE_DICTATION;
import static com.google.android.accessibility.talkback.Feedback.Focus.Action.CLICK_CURRENT;
import static com.google.android.accessibility.talkback.Feedback.Focus.Action.DOUBLE_CLICK_CURRENT;
import static com.google.android.accessibility.talkback.Feedback.Focus.Action.LONG_CLICK_CURRENT;
import static com.google.android.accessibility.talkback.Feedback.FocusDirection.Action.NEXT_GRANULARITY;
import static com.google.android.accessibility.talkback.Feedback.FocusDirection.Action.NEXT_PAGE;
import static com.google.android.accessibility.talkback.Feedback.FocusDirection.Action.PREVIOUS_GRANULARITY;
import static com.google.android.accessibility.talkback.Feedback.FocusDirection.Action.PREVIOUS_PAGE;
import static com.google.android.accessibility.talkback.Feedback.FocusDirection.Action.SCROLL_DOWN;
import static com.google.android.accessibility.talkback.Feedback.FocusDirection.Action.SCROLL_LEFT;
import static com.google.android.accessibility.talkback.Feedback.FocusDirection.Action.SCROLL_RIGHT;
import static com.google.android.accessibility.talkback.Feedback.FocusDirection.Action.SCROLL_UP;
import static com.google.android.accessibility.talkback.Feedback.PassThroughMode.Action.PASSTHROUGH_CONFIRM_DIALOG;
import static com.google.android.accessibility.talkback.Feedback.Speech.Action.COPY_LAST;
import static com.google.android.accessibility.talkback.Feedback.Speech.Action.COPY_SAVED;
import static com.google.android.accessibility.talkback.Feedback.Speech.Action.REPEAT_LAST;
import static com.google.android.accessibility.talkback.Feedback.Speech.Action.SHOW_CLIPBOARD_HISTORY;
import static com.google.android.accessibility.talkback.Feedback.Speech.Action.SHOW_HISTORY;
import static com.google.android.accessibility.talkback.Feedback.Speech.Action.SPELL_LAST;
import static com.google.android.accessibility.talkback.Feedback.Speech.Action.TRANSLATE_LAST;
import static com.google.android.accessibility.talkback.Feedback.Speech.Action.TOGGLE_VOICE_FEEDBACK;
import static com.google.android.accessibility.talkback.Feedback.UniversalSearch.Action.CANCEL_SEARCH;
import static com.google.android.accessibility.talkback.Feedback.UniversalSearch.Action.TOGGLE_SEARCH;
import static com.google.android.accessibility.talkback.Feedback.VoiceRecognition.Action.START_LISTENING_IF_SCREEN_NOT_LOCKED;
import static com.google.android.accessibility.talkback.actor.SystemActionPerformer.GLOBAL_ACTION_ACCESSIBILITY_BUTTON;
import static com.google.android.accessibility.talkback.actor.SystemActionPerformer.GLOBAL_ACTION_ACCESSIBILITY_BUTTON_CHOOSER;
import static com.google.android.accessibility.talkback.actor.SystemActionPerformer.GLOBAL_ACTION_KEYCODE_HEADSETHOOK;
import static com.google.android.accessibility.talkback.actor.TalkBackUIActor.Type.GESTURE_OR_KEYBOARD_ACTION_OVERLAY;
import static com.google.android.accessibility.talkback.contextmenu.ListMenuManager.MenuId.CONTEXT;
import static com.google.android.accessibility.talkback.contextmenu.ListMenuManager.MenuId.CUSTOM_ACTION;
import static com.google.android.accessibility.talkback.contextmenu.ListMenuManager.MenuId.LANGUAGE;
import static com.google.android.accessibility.talkback.contextmenu.ListMenuManager.MenuId.VOICE_PROFILE;
import static com.google.android.accessibility.talkback.contextmenu.ListMenuManager.MenuId.GESTURE_PROFILE;
import static com.google.android.accessibility.talkback.contextmenu.ListMenuManager.MenuId.SETTINGS_PROFILE;
import static com.google.android.accessibility.talkback.trainingcommon.PageConfig.ANNOUNCE_REAL_ACTION;
import static com.google.android.accessibility.talkback.trainingcommon.PageConfig.UNKNOWN_ANNOUNCEMENT;
import static com.google.android.accessibility.utils.Performance.EVENT_ID_UNTRACKED;
import static com.google.android.accessibility.utils.input.CursorGranularity.DEFAULT;
import static com.google.android.accessibility.utils.monitor.InputModeTracker.INPUT_MODE_TOUCH;
import static com.google.android.accessibility.utils.output.SpeechController.QUEUE_MODE_UNINTERRUPTIBLE_BY_NEW_SPEECH;
import static com.google.android.accessibility.utils.traversal.TraversalStrategy.SEARCH_FOCUS_BACKWARD;
import static com.google.android.accessibility.utils.traversal.TraversalStrategy.SEARCH_FOCUS_FORWARD;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.FingerprintGestureController;
import android.accessibilityservice.GestureDescription;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.SharedPreferences;
import android.graphics.Path;
import android.graphics.Rect;
import android.media.AudioManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.text.SpannableStringBuilder;
import android.text.TextUtils;
import android.view.KeyEvent;
import android.view.inputmethod.InputMethodManager;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import android.view.ViewConfiguration;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;
import com.google.android.accessibility.talkback.sandflyai.SandflyAi;
import com.google.android.accessibility.talkback.ActorState;
import com.google.android.accessibility.talkback.Feedback;
import com.google.android.accessibility.talkback.Feedback.GeminiRequest;
import com.google.android.accessibility.talkback.Feedback.TalkBackUI;
import com.google.android.accessibility.talkback.Feedback.TalkBackUI.Item;
import com.google.android.accessibility.talkback.Feedback.TriggerIntent.Action;
import com.google.android.accessibility.talkback.Pipeline;
import com.google.android.accessibility.talkback.R;
import com.google.android.accessibility.talkback.commands.ExtendedCommandActions;
import com.google.android.accessibility.talkback.commands.PluginCommands;
import com.google.android.accessibility.talkback.preference.base.SmartContextGestureSettingsFragment;
import com.google.android.accessibility.talkback.TalkBackService;
import com.google.android.accessibility.talkback.backup.SettingsProfiles;
import com.google.android.accessibility.talkback.actor.SpeechRateAndPitchActor;
import com.google.android.accessibility.talkback.actor.SystemActionPerformer;
import com.google.android.accessibility.talkback.analytics.TalkBackAnalytics;
import com.google.android.accessibility.talkback.calls.AnswerCall;
import com.google.android.accessibility.talkback.collapse.CollapseEngine;
import com.google.android.accessibility.talkback.contextmenu.ListMenuManager;
import com.google.android.accessibility.talkback.eventprocessor.ProcessorPhoneticLetters;
import com.google.android.accessibility.talkback.flags.FeatureFlagReader;
import com.google.android.accessibility.talkback.focusmanagement.AccessibilityFocusMonitor;
import com.google.android.accessibility.talkback.focusmanagement.FocusMonitor;
import com.google.android.accessibility.talkback.focusmanagement.FocusTextInsideItems;
import com.google.android.accessibility.talkback.screenrecognition.ScreenRecognitionController;
import com.google.android.accessibility.talkback.subtitles.SubtitleController;
import com.google.android.accessibility.talkback.focusmanagement.NavigationTarget;
import com.google.android.accessibility.talkback.focusmanagement.interpreter.ScreenStateMonitor;
import com.google.android.accessibility.talkback.gesture.GestureShortcutMapping.TalkbackAction;
import com.google.android.accessibility.talkback.interpreters.AccessibilityFocusInterpreter;
import com.google.android.accessibility.talkback.menurules.RuleTextFormatting;
import com.google.android.accessibility.talkback.monitor.BatteryMonitor;
import com.google.android.accessibility.talkback.monitor.VolumeMonitor;
import com.google.android.accessibility.talkback.monitor.VolumeMonitor.VolumeChangedListener;
import com.google.android.accessibility.talkback.volume.VolumeFeedback;
import com.google.android.accessibility.talkback.notifications.NotificationReader;
import com.google.android.accessibility.talkback.recognition.LiveRecognition;
import com.google.android.accessibility.talkback.scripting.ItemInspector;
import com.google.android.accessibility.talkback.scripting.ScriptCommands;
import com.google.android.accessibility.talkback.scripting.Scripts;
import com.google.android.accessibility.talkback.dictation.AiDictation;
import com.google.android.accessibility.talkback.clipboard.ClipboardHistoryDialog;
import com.google.android.accessibility.talkback.commands.Commands;
import com.google.android.accessibility.talkback.timer.CountdownAlarmDialogs;
import com.google.android.accessibility.talkback.granularediting.GranularEditing;
import com.google.android.accessibility.talkback.texteditor.TextEditor;
import com.google.android.accessibility.talkback.selector.NavigationMode;
import com.google.android.accessibility.talkback.selector.SelectorController;
import com.google.android.accessibility.talkback.appstore.KeyboardIntegration;
import com.google.android.accessibility.talkback.selector.SoundModeControl;
import android.content.Intent;
import com.google.android.accessibility.talkback.monitor.FullScreenMonitor;
import com.google.android.accessibility.talkback.monitor.MonitorConfig;
import com.google.android.accessibility.talkback.monitor.MonitorHistoryFragment;
import com.google.android.accessibility.talkback.preference.TalkBackPreferencesActivity;
import com.google.android.accessibility.talkback.selector.SelectorController.AnnounceType;
import com.google.android.accessibility.talkback.selector.SelectorController.Setting;
import com.google.android.accessibility.talkback.speech.VoiceProfileNames;
import com.google.android.accessibility.talkback.status.StatusReader;
import com.google.android.accessibility.talkback.trainingcommon.TrainingActivity;
import com.google.android.accessibility.talkback.trainingcommon.content.TutorialGestureUses;
import com.google.android.accessibility.talkback.translation.TranslationSettings;
import com.google.android.accessibility.talkback.translation.AutomaticTranslation;
import com.google.android.accessibility.talkback.tutorial.TutorialHooks;
import com.google.android.accessibility.talkback.utils.ClipboardUtils;
import com.google.android.accessibility.talkback.utils.DateTimeUtils;
import com.google.android.accessibility.talkback.utils.DebugProperties;
import com.google.android.accessibility.talkback.utils.GeminiCommandUtils;
import com.google.android.accessibility.talkback.keyboard.KeyComboManager;
import com.google.android.accessibility.utils.AccessibilityNodeInfoUtils;
import com.google.android.accessibility.utils.monitor.RecentUserInput;
import com.google.android.accessibility.utils.Performance;
import com.google.android.accessibility.utils.Performance.EventId;
import com.google.android.accessibility.utils.Role;
import com.google.android.accessibility.utils.SharedPreferencesUtils;
import com.google.android.accessibility.utils.StringBuilderUtils;
import com.google.android.accessibility.utils.TreeDebug;
import com.google.android.accessibility.utils.TreeDebugRenderer;
import com.google.android.accessibility.utils.WindowUtils;
import com.google.android.accessibility.utils.input.CursorGranularity;
import com.google.android.accessibility.utils.output.FeedbackItem;
import com.google.android.accessibility.utils.output.SpeechController;
import com.google.android.accessibility.utils.output.SpeechController.SpeakOptions;
import com.google.android.accessibility.utils.output.SpeechControllerImpl;
import com.google.android.libraries.accessibility.utils.log.LogUtils;
import com.google.common.collect.ImmutableMap;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import org.checkerframework.checker.nullness.qual.NonNull;
import org.checkerframework.checker.nullness.qual.Nullable;

/**
 * Class to handle incoming gestures to TalkBack. Make sure tutorial still works TODO: Map
 * actions to ints, and store in a map that changes with prefs
 */
public class GestureController {

  private static final String LOG_TAG = "GestureController";

  ////////////////////////////////////////////////////////////////////////////////////////////////
  // Member variables

  private final TalkBackService service;
  private final EdgeGestureActions edgeGestureActions;
  private final CaptchaReader captchaReader = new CaptchaReader();
  private final Pipeline.FeedbackReturner pipeline;
  private final ActorState actorState;
  private final ListMenuManager menuManager;
  private final SelectorController selectorController;
  private final AccessibilityFocusMonitor accessibilityFocusMonitor;
  private final AccessibilityFocusInterpreter accessibilityFocusInterpreter;
  private final GestureShortcutMapping gestureShortcutMapping;
  private final TalkBackAnalytics analytics;
  private final VolumeMonitor volumeMonitor;
  private final BatteryMonitor batteryMonitor;
  private final StatusReader statusReader;
  private final SpeechRateAndPitchActor speechRateAndPitchActor;
  private final SpeechControllerImpl speaker;
  private final ScreenStateMonitor.State screenState;
  private final ProcessorPhoneticLetters processorPhoneticLetters;
  private final ListEdgeScroller listEdgeScroller;
  private final PullToRefresh pullToRefresh;
  private final AiDictation dictation;
  private final FocusMonitor focusMonitor;
  private final ScreenRecognitionController screenRecognitionController;
  private final SubtitleController subtitleController;
  private final EditBoxDoubleTap editBoxDoubleTap = new EditBoxDoubleTap();

  private final @NonNull Map<Integer, Integer> captureGestureIdToAnnouncements = new HashMap<>();
  private final @NonNull Map<Integer, Integer> captureFingerprintGestureIdToAnnouncements =
      new HashMap<>();
  // Whether an open training page takes any gesture, so that multi-finger taps wait for a further
  // tap as if the gestures that go on after them had commands.
  private static volatile boolean trainingTakesGestures;

  ////////////////////////////////////////////////////////////////////////////////////////////////
  // Constructor methods

  public GestureController(
      TalkBackService service,
      Pipeline.FeedbackReturner pipeline,
      ActorState actorState,
      ListMenuManager menuManager,
      SelectorController selectorController,
      AccessibilityFocusMonitor accessibilityFocusMonitor,
      AccessibilityFocusInterpreter accessibilityFocusInterpreter,
      GestureShortcutMapping gestureShortcutMapping,
      TalkBackAnalytics analytics,
      VolumeMonitor volumeMonitor,
      BatteryMonitor batteryMonitor,
      StatusReader statusReader,
      SpeechRateAndPitchActor speechRateAndPitchActor,
      SpeechControllerImpl speaker,
      ScreenStateMonitor.State screenState,
      ProcessorPhoneticLetters processorPhoneticLetters) {
    if (pipeline == null) {
      throw new IllegalStateException();
    }
    if (menuManager == null) {
      throw new IllegalStateException();
    }
    if (selectorController == null) {
      throw new IllegalStateException();
    }

    this.pipeline = pipeline;
    this.actorState = actorState;
    this.menuManager = menuManager;
    this.service = service;
    edgeGestureActions = new EdgeGestureActions(service);
    this.selectorController = selectorController;
    this.accessibilityFocusMonitor = accessibilityFocusMonitor;
    this.accessibilityFocusInterpreter = accessibilityFocusInterpreter;
    this.gestureShortcutMapping = gestureShortcutMapping;
    this.analytics = analytics;
    this.volumeMonitor = volumeMonitor;
    this.batteryMonitor = batteryMonitor;
    this.statusReader = statusReader;
    this.speechRateAndPitchActor = speechRateAndPitchActor;
    this.speaker = speaker;
    this.screenState = screenState;
    this.processorPhoneticLetters = processorPhoneticLetters;
    listEdgeScroller = new ListEdgeScroller(service, pipeline, accessibilityFocusMonitor);
    pullToRefresh = new PullToRefresh(service, pipeline, accessibilityFocusMonitor);
    dictation = new AiDictation(service, pipeline);
    focusMonitor = new FocusMonitor(service, this::speak);
    screenRecognitionController = new ScreenRecognitionController(service, this::speak);
    subtitleController = new SubtitleController(
        service, text -> {
          speak(text);
          return kotlin.Unit.INSTANCE;
        });
  }

  /** Stops what gestures started that is still going on. */
  public void shutdown() {
    PdfViewSwipe.cancel();
    listEdgeScroller.closeDirectionDialog();
    listEdgeScroller.cancel();
    pullToRefresh.cancel();
    dictation.shutdown();
    focusMonitor.stop();
    screenRecognitionController.stop();
    subtitleController.shutdown();
    com.google.android.accessibility.talkback.recognition.ScreenAssistant.stop();
    editBoxDoubleTap.onAccessibilityFocusChanged(null);
  }

  public boolean stopScreenRecognition() {
    return screenRecognitionController.stop();
  }

  public boolean stopScreenRecognitionForPause() {
    listEdgeScroller.closeDirectionDialog();
    listEdgeScroller.cancel();
    focusMonitor.stop();
    subtitleController.stop(false);
    com.google.android.accessibility.talkback.recognition.ScreenAssistant.stop();
    return screenRecognitionController.stopSilently();
  }

  /**
   * Stops scrolling to the top or bottom, and swipes still waiting, when the user touches the
   * screen or presses a key.
   */
  public void onUserInputStarted() {
    subtitleController.onUserInput();
    listEdgeScroller.cancel();
    pullToRefresh.cancel();
    selectorController.cancelPageScroll();
  }

  public void onRawAccessibilityEvent(android.view.accessibility.AccessibilityEvent event) {
    subtitleController.onAccessibilityEvent(event);
    listEdgeScroller.onAccessibilityEvent(event);
  }

  public void onEditBoxAccessibilityFocusChanged(@Nullable AccessibilityNodeInfoCompat node) {
    editBoxDoubleTap.onAccessibilityFocusChanged(node);
  }

  public void onAccessibilityEvent(android.view.accessibility.AccessibilityEvent event) {
    if (event.getEventType() == android.view.accessibility.AccessibilityEvent.TYPE_TOUCH_INTERACTION_START) {
      SmartContextGestures.cancel();
    }
    focusMonitor.onAccessibilityEvent(event);
  }

  ////////////////////////////////////////////////////////////////////////////////////////////////
  // Screen-swipe-shortcut methods

  /**
   * Maps fingerprint gesture Id to TalkBack action.
   *
   * @param gesture Fingerprint gesture Id
   * @return Mapped action shortcut
   */
  private String actionFromFingerprintGesture(int gesture) {
    SharedPreferences prefs = SharedPreferencesUtils.getSharedPreferences(service);
    return switch (gesture) {
      case FingerprintGestureController.FINGERPRINT_GESTURE_SWIPE_UP ->
          prefs.getString(
              service.getString(R.string.pref_shortcut_fingerprint_up_key),
              service.getString(R.string.pref_shortcut_fingerprint_up_default));
      case FingerprintGestureController.FINGERPRINT_GESTURE_SWIPE_DOWN ->
          prefs.getString(
              service.getString(R.string.pref_shortcut_fingerprint_down_key),
              service.getString(R.string.pref_shortcut_fingerprint_down_default));
      case FingerprintGestureController.FINGERPRINT_GESTURE_SWIPE_LEFT ->
          prefs.getString(
              service.getString(R.string.pref_shortcut_fingerprint_left_key),
              service.getString(R.string.pref_shortcut_fingerprint_left_default));
      case FingerprintGestureController.FINGERPRINT_GESTURE_SWIPE_RIGHT ->
          prefs.getString(
              service.getString(R.string.pref_shortcut_fingerprint_right_key),
              service.getString(R.string.pref_shortcut_fingerprint_right_default));
      default -> service.getString(R.string.shortcut_value_unassigned);
    };
  }

  public void performAction(String action, EventId eventId) {
    performAction(action, eventId, null, false, false);
  }

  public boolean tryPerformAction(String action, EventId eventId) {
    return performAction(action, eventId, null, false, false);
  }

  public boolean replayTwoFingerScroll(android.graphics.Path path, long duration) {
    RecentUserInput.mark();
    return pullToRefresh.replayScroll(path, duration);
  }

  public boolean replayTwoFingerScroll(
      android.graphics.Path firstPath, android.graphics.Path secondPath, long duration) {
    RecentUserInput.mark();
    return pullToRefresh.replayTwoFingerScroll(firstPath, secondPath, duration);
  }

  static Feedback.Speech.Action lastUtteranceCopyAction(boolean fromCustomMenu) {
    return fromCustomMenu ? COPY_SAVED : COPY_LAST;
  }

  static @Nullable AccessibilityNodeInfoCompat copyTarget(
      boolean fromCustomMenu,
      @Nullable AccessibilityNodeInfoCompat menuTarget,
      Supplier<AccessibilityNodeInfoCompat> currentFocus) {
    return fromCustomMenu ? menuTarget : currentFocus.get();
  }

  public void performMenuAction(
      String action, EventId eventId, @Nullable AccessibilityNodeInfoCompat menuTarget) {
    performAction(action, eventId, menuTarget, true, false);
  }

  private boolean performAction(
      String action,
      EventId eventId,
      @Nullable AccessibilityNodeInfoCompat menuTarget,
      boolean fromCustomMenu,
      boolean doubleTap) {
    boolean move = action.equals(service.getString(R.string.shortcut_value_previous))
        || action.equals(service.getString(R.string.shortcut_value_next));
    service.cancelNavigationProbe();
    if (move) service.playNavigationCue(eventId);
    if (eventId != null && eventId.getEventType() == Performance.EVENT_TYPE_GESTURE
        && accessibilityFocusInterpreter != null) {
      if (move && accessibilityFocusInterpreter.deferWebNavigation(eventId, () -> {
        if (TalkBackService.isServiceActive()
            && !com.google.android.accessibility.talkback.pause.PauseController.isPaused()) {
          performActionNow(action, eventId, menuTarget, fromCustomMenu, doubleTap);
        }
      })) {
        return true;
      }
      accessibilityFocusInterpreter.finishWebScrollFocus();
      if (move) Performance.getInstance().onNavigationDetail(eventId, "web_recovery_wait_ms", 0);
    }
    return performActionNow(action, eventId, menuTarget, fromCustomMenu, doubleTap);
  }

  private boolean performActionNow(
      String action,
      EventId eventId,
      @Nullable AccessibilityNodeInfoCompat menuTarget,
      boolean fromCustomMenu,
      boolean doubleTap) {
    RecentUserInput.mark();
    NotificationReader.onUserAction();
    selectorController.applyPendingSwitch();
    Performance.getInstance().onPerformAction(eventId, action);
    TalkbackAction actionEvent = gestureShortcutMapping.getActionEvent(action);
    if (actionEvent != null) {
      analytics.onShortcutActionEvent(actionEvent);
    }

    maybeInterruptAllFeedback(action);
    boolean result = true;
    int menuAction = MenuGestureActions.menuId(service, action);
    EdgeGestureActions.Action edgeAction = EdgeGestureActions.find(service, action);
    if (edgeAction != null) {
      result = switch (edgeAction) {
        case PREVIOUS_SENTENCE, NEXT_SENTENCE -> {
          String sentence = edgeGestureActions.stepSentence(
              edgeAction == EdgeGestureActions.Action.NEXT_SENTENCE);
          if (sentence != null) {
            pipeline.returnFeedback(
                eventId,
                Feedback.speech(
                    sentence,
                    SpeakOptions.create().setQueueMode(SpeechController.QUEUE_MODE_INTERRUPT)));
          }
          yield sentence != null;
        }
        case PREVIOUS_RECENT, NEXT_RECENT ->
            edgeGestureActions.stepRecent();
      };
    } else if (menuAction != 0) {
      result = menuManager.showMenuAction(menuAction, eventId);
    } else if (CustomMenus.isMenuAction(action)) {
      CustomMenus.Menu menu = CustomMenus.find(
          service, action.substring(CustomMenus.actionFor("").length()));
      result = menuManager.showCustomMenu(menu, eventId);
    } else if (action.equals(service.getString(R.string.switch_gesture_set))) {
      speak(
          service.getString(
              R.string.switch_gesture_set_to,
              gestureShortcutMapping.switchGestureSet(/* isNext= */ true)));
    } else if (action.equals(service.getString(R.string.shortcut_value_split_typing))) {
      accessibilityFocusInterpreter.performSplitTap(EVENT_ID_UNTRACKED);
    } else if (action.equals(service.getString(R.string.shortcut_value_unassigned))) {
      // Do Nothing
    } else if (action.equals(service.getString(R.string.shortcut_value_previous))) {
      result = menuManager.ensureCustomMenuFocus()
          || pipeline.returnFeedback(
              eventId,
              Feedback.focusDirection(SEARCH_FOCUS_BACKWARD)
                  // Sets granularity to default because "Previous item" action always moves at
                  // default granularity.
                  .setGranularity(DEFAULT)
                  .setInputMode(INPUT_MODE_TOUCH)
                  .setDefaultToInputFocus(true)
                  .setScroll(true)
                  .setWrap(true));
    } else if (action.equals(service.getString(R.string.shortcut_value_next))) {
      result = menuManager.ensureCustomMenuFocus()
          || pipeline.returnFeedback(
              eventId,
              Feedback.focusDirection(SEARCH_FOCUS_FORWARD)
                  // Sets granularity to default because "Next item" action always moves at default
                  // granularity.
                  .setGranularity(DEFAULT)
                  .setInputMode(INPUT_MODE_TOUCH)
                  .setDefaultToInputFocus(true)
                  .setScroll(true)
                  .setWrap(true));
    } else if (action.equals(service.getString(R.string.shortcut_value_move_to_item_below))) {
      selectorController.moveVertically(eventId, /* isNext= */ true);
    } else if (action.equals(service.getString(R.string.shortcut_value_move_to_item_above))) {
      selectorController.moveVertically(eventId, /* isNext= */ false);
    } else if (OpenAppActions.isAction(action)) {
      result = OpenAppActions.open(service, action);
    } else if (TapTextActions.isAction(action)) {
      result = TapTextActions.perform(service, action);
    } else if (com.google.android.accessibility.talkback.appstore.LauncherMacroCommands.isAction(action)) {
      result = com.google.android.accessibility.talkback.appstore.LauncherMacroCommands.perform(service, action);
    } else if (ScriptCommands.isCommand(action)) {
      // A script command saved as an action: a taught voice phrase or a gesture runs it.
      // Without a running script for it, the failure is spoken and nothing else runs.
      if (!Scripts.runCommand(action)) {
        pipeline.returnFeedback(
            eventId, Feedback.speech(service.getString(R.string.script_command_not_running)));
      }
    } else if (NavigationGestureActions.isAction(action)) {
      result =
          NavigationGestureActions.perform(
              action,
              pipeline,
              actorState.getDirectionNavigation().hasNavigableWebContent(),
              eventId);
    } else if (action.equals(service.getString(R.string.shortcut_value_scroll_back))) {
      // At the top of a list, scrolling back pulls it down to refresh, as two fingers do.
      result =
          pullToRefresh.pullIfAtTop(eventId)
              || pipeline.returnFeedback(eventId, Feedback.focusDirection(PREVIOUS_PAGE));
    } else if (action.equals(service.getString(R.string.shortcut_value_scroll_forward))) {
      result = pipeline.returnFeedback(eventId, Feedback.focusDirection(NEXT_PAGE));
    } else if (action.equals(service.getString(R.string.shortcut_value_scroll_up))) {
      result = pipeline.returnFeedback(eventId, Feedback.focusDirection(SCROLL_UP));
    } else if (action.equals(service.getString(R.string.shortcut_value_scroll_down))) {
      result =
          pullToRefresh.pullIfAtTop(eventId)
              || pipeline.returnFeedback(eventId, Feedback.focusDirection(SCROLL_DOWN));
    } else if (action.equals(service.getString(R.string.shortcut_value_scroll_left))) {
      result = pipeline.returnFeedback(eventId, Feedback.focusDirection(SCROLL_LEFT));
    } else if (action.equals(service.getString(R.string.shortcut_value_scroll_right))) {
      result = pipeline.returnFeedback(eventId, Feedback.focusDirection(SCROLL_RIGHT));
    } else if (action.equals(service.getString(R.string.shortcut_value_first_in_screen))) {
      result = pipeline.returnFeedback(eventId, Feedback.focusTop(INPUT_MODE_TOUCH));
    } else if (action.equals(service.getString(R.string.shortcut_value_last_in_screen))) {
      result = pipeline.returnFeedback(eventId, Feedback.focusBottom(INPUT_MODE_TOUCH));
    } else if (action.equals(service.getString(R.string.shortcut_value_auto_scroll))) {
      result = listEdgeScroller.chooseAutomaticDirection(eventId);
    } else if (action.equals(service.getString(R.string.shortcut_value_scroll_to_top))) {
      result = listEdgeScroller.scroll(/* toStart= */ true, eventId);
    } else if (action.equals(service.getString(R.string.shortcut_value_scroll_to_bottom))) {
      result = listEdgeScroller.scroll(/* toStart= */ false, eventId);
    } else if (action.equals(service.getString(R.string.shortcut_value_toggle_browse_mode))) {
      KeyComboManager keyComboManager = service.getKeyComboManager();
      result = keyComboManager != null && keyComboManager.toggleBrowseModeByUser();
    } else if (action.equals(service.getString(R.string.shortcut_value_refresh))) {
      result = pullToRefresh.refresh(eventId);
    } else if (action.equals(service.getString(R.string.shortcut_value_toggle_arrow_key_nav))) {
      KeyComboManager manager = service.getKeyComboManager();
      result = manager != null;
      if (manager != null) manager.toggleArrowKeyNav();
    } else if (action.equals(service.getString(R.string.shortcut_value_media_control))) {
      if (service.isSliderFocused()) {
        // On a slider, the play/pause gesture opens the set-value dialog instead of
        // toggling playback: the user types the exact percent the slider should go to.
        SliderValueDialog.show(service);
        result = true;
      } else if (service.isPhoneCallActive()
          && AnswerCall.answerOrEnd(
              service, service.getVoiceActionMonitor().getCurrentCallState())) {
        result = true;
      } else {
        result =
            pipeline.returnFeedback(
                eventId, Feedback.systemAction(GLOBAL_ACTION_KEYCODE_HEADSETHOOK));
      }
    } else if (action.equals(service.getString(R.string.shortcut_value_media_previous))) {
      result = MediaSeek.skip(service, /* next= */ false);
    } else if (action.equals(service.getString(R.string.shortcut_value_media_next))) {
      result = MediaSeek.skip(service, /* next= */ true);
    } else if (action.equals(service.getString(R.string.shortcut_value_edit_spoken_text))) {
      AccessibilityNodeInfoCompat node =
          fromCustomMenu
              ? menuTarget
              : accessibilityFocusMonitor.getAccessibilityFocus(/* useInputFocusIfEmpty= */ true);
      result =
          com.google.android.accessibility.talkback.speechdictionary.EditSpokenTextDialog.show(
              service, node, pipeline, this::speak);
    } else if (action.equals(service.getString(R.string.shortcut_value_copy_focused))) {
      AccessibilityNodeInfoCompat node =
          fromCustomMenu
              ? menuTarget
              : accessibilityFocusMonitor.getAccessibilityFocus(/* useInputFocusIfEmpty= */ true);
      List<String> textItems = CopyTextUtils.getFocusedTextItems(node);
      CharSequence text = TextUtils.join("\n", textItems);
      result = !TextUtils.isEmpty(text) && ClipboardUtils.copyToClipboard(service, text);
      if (result) {
        speak(service.getString(R.string.template_text_copied, text));
      } else {
        speak(service.getString(R.string.copy_focused_nothing_to_copy));
      }
    } else if (action.equals(service.getString(R.string.shortcut_value_text_statistics))) {
      AccessibilityNodeInfoCompat node = getEditTextFocus();
      if (node == null) {
        speak(service.getString(R.string.not_editable));
        result = false;
      } else if (CopyTextUtils.isHiddenPassword(node)) {
        speak(service.getString(R.string.text_statistics_password));
        result = false;
      } else {
        TextStatistics.Result statistics =
            TextStatistics.count(node.isShowingHintText() ? "" : node.getText());
        speak(
            service.getString(
                R.string.text_statistics_result,
                statistics.lines(), statistics.words(), statistics.characters()));
        result = true;
      }
    } else if (action.equals(service.getString(R.string.shortcut_value_clear_all_text))) {
      AccessibilityNodeInfoCompat node = findEditorTarget();
      if (node == null || !node.isEditable()) {
        speak(service.getString(R.string.not_editable));
        result = false;
      } else {
        result = pipeline.returnFeedback(eventId, Feedback.edit(node, CLEAR_ALL));
        if (!result) {
          speak("Ô nhập liệu đang trống.");
        }
      }
    } else if (action.equals(service.getString(R.string.shortcut_value_submit_text))) {
      AccessibilityNodeInfoCompat node = findEditorTarget();
      result = SubmitText.submit(service, node);
      if (!result) {
        if (node == null || !node.isEditable()) {
          speak(service.getString(R.string.not_editable));
        } else if (node.isShowingHintText() || TextUtils.isEmpty(node.getText())) {
          speak("Ô nhập liệu đang trống.");
        } else {
          speak("Không tìm thấy nút gửi.");
        }
      }
    } else if (action.equals(service.getString(R.string.shortcut_value_direct_tap))) {
      result = pipeline.returnFeedback(eventId, Feedback.focus(Feedback.Focus.Action.TOUCH_CLICK_CURRENT));
    } else if (action.equals(service.getString(R.string.shortcut_value_direct_long_press))) {
      result =
          pipeline.returnFeedback(
              eventId, Feedback.focus(Feedback.Focus.Action.DIRECT_LONG_PRESS_CURRENT));
    } else if (action.equals(service.getString(R.string.shortcut_value_open_link))) {
      AccessibilityNodeInfoCompat node =
          fromCustomMenu
              ? menuTarget
              : accessibilityFocusMonitor.getAccessibilityFocus(/* useInputFocusIfEmpty= */ true);
      result = ExtendedGestureActions.openLink(service, node, this::speak);
    } else if (action.equals(service.getString(R.string.shortcut_value_direct_swipe_up))) {
      result = ExtendedGestureActions.directSwipe(service, PdfViewSwipe.UP);
    } else if (action.equals(service.getString(R.string.shortcut_value_direct_swipe_down))) {
      result = ExtendedGestureActions.directSwipe(service, PdfViewSwipe.DOWN);
    } else if (action.equals(service.getString(R.string.shortcut_value_direct_swipe_left))) {
      result = ExtendedGestureActions.directSwipe(service, PdfViewSwipe.LEFT);
    } else if (action.equals(service.getString(R.string.shortcut_value_direct_swipe_right))) {
      result = ExtendedGestureActions.directSwipe(service, PdfViewSwipe.RIGHT);
    } else if (action.equals(service.getString(R.string.shortcut_value_increase_slider))) {
      AccessibilityNodeInfoCompat node =
          accessibilityFocusMonitor.getAccessibilityFocus(/* useInputFocusIfEmpty= */ true);
      result =
          ExtendedGestureActions.adjustSlider(service, node, true, pipeline, eventId, this::speak);
    } else if (action.equals(service.getString(R.string.shortcut_value_decrease_slider))) {
      AccessibilityNodeInfoCompat node =
          accessibilityFocusMonitor.getAccessibilityFocus(/* useInputFocusIfEmpty= */ true);
      result =
          ExtendedGestureActions.adjustSlider(service, node, false, pipeline, eventId, this::speak);
    } else if (action.equals(service.getString(R.string.shortcut_value_adjust_slider_value))) {
      if (service.isSliderFocused()) {
        SliderValueDialog.show(service);
        result = true;
      } else {
        speak(service.getString(R.string.extended_slider_none));
        result = false;
      }
    } else if (action.equals(service.getString(R.string.shortcut_value_split_screen))) {
      result = ExtendedGestureActions.splitScreen(pipeline, eventId);
    } else if (action.equals(service.getString(R.string.shortcut_value_end_call))) {
      result =
          ExtendedGestureActions.endCall(
              service, service.getVoiceActionMonitor().getCurrentCallState(), this::speak);
    } else if (action.equals(service.getString(R.string.shortcut_value_speak_network_info))) {
      result = ExtendedGestureActions.speakNetworkInfo(service, this::speak);
    } else if (action.equals(service.getString(R.string.shortcut_value_speak_lighting))) {
      result = ExtendedGestureActions.speakLighting(service, this::speak);
    } else if (action.equals(service.getString(R.string.shortcut_value_list_browsing))) {
      result = JieshuoToolDialogs.showListBrowsing(service, pipeline, eventId, this::speak);
    } else if (action.equals(service.getString(R.string.shortcut_value_full_text_selection))) {
      AccessibilityNodeInfoCompat node =
          fromCustomMenu
              ? menuTarget
              : accessibilityFocusMonitor.getAccessibilityFocus(/* useInputFocusIfEmpty= */ true);
      result = JieshuoToolDialogs.showFullTextSelection(service, node, this::speak);
    } else if (action.equals(service.getString(R.string.shortcut_value_reading_mode))) {
      result = JieshuoToolDialogs.showReadingMode(service, this::speak);
    } else if (action.equals(service.getString(R.string.shortcut_value_edit_node_alias))) {
      AccessibilityNodeInfoCompat node =
          fromCustomMenu
              ? menuTarget
              : accessibilityFocusMonitor.getAccessibilityFocus(/* useInputFocusIfEmpty= */ false);
      result = JieshuoToolDialogs.editNodeAlias(service, node, pipeline, this::speak);
    } else if (action.equals(service.getString(R.string.shortcut_value_add_content_blacklist))) {
      AccessibilityNodeInfoCompat node =
          fromCustomMenu
              ? menuTarget
              : accessibilityFocusMonitor.getAccessibilityFocus(/* useInputFocusIfEmpty= */ true);
      result = JieshuoToolDialogs.addContentBlacklist(service, node, this::speak);
    } else if (action.equals(service.getString(R.string.shortcut_value_edit_dictionary))) {
      AccessibilityNodeInfoCompat node =
          fromCustomMenu
              ? menuTarget
              : accessibilityFocusMonitor.getAccessibilityFocus(/* useInputFocusIfEmpty= */ true);
      result = JieshuoToolDialogs.editDictionary(service, node, this::speak);
    } else if (action.equals(service.getString(R.string.shortcut_value_take_screenshot))) {
      result = true;
      ScreenshotActions.takeFullScreenshot(
          service,
          service.getString(R.string.share_screenshot),
          new ScreenshotActions.Callback() {
            @Override
            public void onSavedAndShared() {
              speak(service.getString(R.string.screenshot_saved));
            }

            @Override
            public void onFailed() {
              speak(service.getString(R.string.screenshot_failed));
            }

            @Override
            public void onSystemFallback() {
              boolean ok =
                  Build.VERSION.SDK_INT >= Build.VERSION_CODES.P
                      && pipeline.returnFeedback(
                          eventId,
                          Feedback.systemAction(AccessibilityService.GLOBAL_ACTION_TAKE_SCREENSHOT));
              if (!ok) {
                speak(service.getString(R.string.screenshot_failed));
              }
            }
          });
    } else if (action.equals(service.getString(R.string.shortcut_value_answer_call))) {
      switch (AnswerCall.answer(service, service.getVoiceActionMonitor().getCurrentCallState())) {
        case NO_CALL -> speak(service.getString(R.string.answer_call_no_call));
        case PERMISSION_REQUESTED -> speak(service.getString(R.string.answer_call_permission));
        case FAILED -> result = false;
        case ANSWERED -> {}
      }
    } else if (action.equals(service.getString(R.string.shortcut_value_toggle_touch_exploration))) {
      Boolean enabled = service.toggleTouchExploration();
      result = enabled != null;
      if (enabled != null) {
        speak(
            service.getString(
                enabled
                    ? R.string.touch_exploration_on
                    : R.string.touch_exploration_off));
      }
    } else if (action.equals(service.getString(R.string.shortcut_value_monitor_focus))) {
      if (focusMonitor.isActive()) {
        focusMonitor.stop();
        speak(service.getString(R.string.monitor_stopped));
        result = true;
      } else {
        AccessibilityNodeInfoCompat node =
            accessibilityFocusMonitor.getAccessibilityFocus(/* useInputFocusIfEmpty= */ true);
        if (node == null) {
          speak(service.getString(R.string.monitor_no_focus));
          result = false;
        } else if (CopyTextUtils.isHiddenPassword(node)) {
          speak("Không hỗ trợ giám sát ô mật khẩu.");
          result = false;
        } else {
          boolean monitoring = focusMonitor.toggle(node);
          speak(
              service.getString(
                  monitoring ? R.string.monitor_started : R.string.monitor_stopped));
          result = true;
        }
      }
    } else if (action.equals(service.getString(R.string.shortcut_value_smart_context_add))) {
      SmartContextGestureSettingsFragment.quickAdd(service);
      result = true;
    } else if (action.equals(service.getString(R.string.shortcut_value_tap_text_add))) {
      TapTextEditor.quickAdd(service);
      result = true;
    } else if (action.equals(service.getString(R.string.shortcut_value_smart_context_read))) {
      SmartContextGestures.readCurrentApplication(service);
      result = true;
    } else if (action.equals(service.getString(R.string.shortcut_value_task_assistant))) {
      com.google.android.accessibility.talkback.taskassistant.TaskAssistant.show(service);
      result = true;
    } else if (action.equals(service.getString(R.string.shortcut_value_subtitles))) {
      subtitleController.toggle();
      result = true;
    } else if (action.equals(service.getString(R.string.shortcut_value_subtitle_find_again))) {
      subtitleController.findAgain();
      result = true;
    } else if (action.equals(service.getString(R.string.shortcut_value_read_captcha))) {
      AccessibilityNodeInfoCompat node = fromCustomMenu ? menuTarget
          : accessibilityFocusMonitor.getAccessibilityFocus(/* useInputFocusIfEmpty= */ false);
      captchaReader.read(service, node, this::speak);
      result = true;
    } else if (action.equals(service.getString(R.string.shortcut_value_screen_recognition))) {
      screenRecognitionController.toggle();
      result = true;
    } else if (action.equals(service.getString(R.string.shortcut_value_auto_translate))) {
      result = true;
      SharedPreferences preferences = SharedPreferencesUtils.getSharedPreferences(service);
      boolean enabled = !TranslationSettings.INSTANCE.auto(preferences);
      if (enabled
          && !com.google.android.accessibility.talkback.licensing.DeviceLicenseManager.allows(
              service, "translation")) {
        speak("Giấy phép hiện tại không có tính năng dịch văn bản.");
      } else {
        TranslationSettings.INSTANCE.setAuto(preferences, enabled);
        AutomaticTranslation.update(service);
        speak(service.getString(enabled ? R.string.auto_translate_on : R.string.auto_translate_off));
      }
    } else if (action.equals(service.getString(R.string.shortcut_value_copy_more))) {
      AccessibilityNodeInfoCompat node =
          fromCustomMenu
              ? menuTarget
              : accessibilityFocusMonitor.getAccessibilityFocus(/* useInputFocusIfEmpty= */ true);
      List<String> textItems = CopyTextUtils.getFocusedTextItems(node);
      if (textItems.isEmpty()) {
        speak(service.getString(R.string.copy_more_nothing));
        result = false;
      } else {
        result =
            ClipboardUtils.appendToClipboard(service, TextUtils.join("\n", textItems));
        if (result) {
          speak(service.getString(R.string.copy_more_added, textItems.size()));
        } else {
          speak(service.getString(R.string.copy_more_nothing));
        }
      }
    } else if (action.equals(service.getString(R.string.shortcut_value_copy_full_screen))) {
      AccessibilityNodeInfoCompat node =
          accessibilityFocusMonitor.getAccessibilityFocus(/* useInputFocusIfEmpty= */ true);
      if (node == null) {
        speak(service.getString(R.string.copy_full_screen_nothing));
        result = false;
      } else {
        result = true;
        new CopyMoreCollector(
                service,
                new CopyMoreCollector.Callback() {
                  @Override
                  public void onCopied(int count) {
                    speak(service.getString(R.string.copy_full_screen_done, count));
                  }

                  @Override
                  public void onNothing() {
                    speak(service.getString(R.string.copy_full_screen_nothing));
                  }
                })
            .start(node);
      }
    } else if (action.equals(service.getString(R.string.shortcut_value_take_focus_screenshot))) {
      AccessibilityNodeInfoCompat node =
          accessibilityFocusMonitor.getAccessibilityFocus(/* useInputFocusIfEmpty= */ false);
      if (node == null) {
        speak(service.getString(R.string.screenshot_failed));
        result = false;
      } else {
        result = true;
        ScreenshotActions.takeFocusScreenshot(
            service,
            node,
            service.getString(R.string.share_screenshot),
            new ScreenshotActions.Callback() {
              @Override
              public void onSavedAndShared() {
                speak(service.getString(R.string.screenshot_saved));
              }

              @Override
              public void onFailed() {
                speak(service.getString(R.string.screenshot_failed));
              }

              @Override
              public void onSystemFallback() {
                boolean ok =
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.P
                        && pipeline.returnFeedback(
                            eventId,
                            Feedback.systemAction(
                                AccessibilityService.GLOBAL_ACTION_TAKE_SCREENSHOT));
                if (!ok) {
                  speak(service.getString(R.string.screenshot_failed));
                }
              }
            });
      }
    } else if (action.equals(service.getString(R.string.shortcut_value_translate_dictation))) {
      result = dictation.stopTextRecording() || dictation.startTranslation(findEditorTarget());
    } else if (action.equals(service.getString(R.string.shortcut_value_voice_input))) {
      result = dictation.stopTextRecording();
      if (!result) {
        AccessibilityNodeInfoCompat editor = findEditorTarget();
        result = (FeatureFlagReader.enableVoiceDictationShortcut(service)
                && editor != null
                && pipeline.returnFeedback(eventId, Feedback.edit(editor, TOGGLE_VOICE_DICTATION)))
            || dictation.start(editor);
      }
    } else if (action.equals(
        service.getString(R.string.shortcut_value_media_control_or_voice_input))) {
      result = false;
      if (!service.isPhoneCallActive()) {
        result = dictation.stopTextRecording();
        AccessibilityNodeInfoCompat editor = result ? null : findEditorTarget();
        if (editor != null) {
          result = FeatureFlagReader.enableVoiceDictationShortcut(service)
              && pipeline.returnFeedback(eventId, Feedback.edit(editor, TOGGLE_VOICE_DICTATION));
          if (!result) result = dictation.start(editor);
        }
      }
      if (!result) {
        if (service.isPhoneCallActive()
            && AnswerCall.answerOrEnd(
                service, service.getVoiceActionMonitor().getCurrentCallState())) {
          result = true;
        } else {
          LogUtils.d(LOG_TAG, "Voice input failed, try media control instead.");
          result =
              pipeline.returnFeedback(
                  eventId, Feedback.systemAction(GLOBAL_ACTION_KEYCODE_HEADSETHOOK));
        }
      }
    } else if (action.equals(service.getString(R.string.shortcut_value_smart_context_gesture_1))) {
      SmartContextGestures.perform(service, /* down= */ false);
    } else if (action.equals(service.getString(R.string.shortcut_value_smart_context_gesture_2))) {
      SmartContextGestures.perform(service, /* down= */ true);
    } else if (action.equals(service.getString(R.string.shortcut_value_full_screen_monitor))) {
      boolean monitorEnabled = FullScreenMonitor.toggle(service);
      if (!monitorEnabled) {
        service.stopFullScreenMonitor();
      }
      speak(service.getString(
          monitorEnabled
              ? R.string.full_screen_monitor_enabled
              : R.string.full_screen_monitor_disabled));
    } else if (action.equals(service.getString(R.string.shortcut_value_full_screen_monitor_history))) {
      Intent intent =
          new Intent(service, TalkBackPreferencesActivity.TalkBackSubSettings.class)
              .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
              .putExtra(
                  TalkBackPreferencesActivity.FRAGMENT_NAME,
                  MonitorHistoryFragment.class.getName());
      service.startActivity(intent);
    } else if (action.equals(service.getString(R.string.shortcut_value_full_screen_monitor_mode))) {
      speak(service.getString(
          R.string.full_screen_monitor_mode_announced,
          MonitorConfig.cycleDefaultMode(service)));
    } else if (action.equals(service.getString(R.string.shortcut_value_full_screen_monitor_region))) {
      speak(service.getString(
          R.string.full_screen_monitor_region_announced,
          MonitorConfig.cycleDefaultRegion(service)));
    } else if (action.equals(service.getString(R.string.shortcut_value_toggle_silent_mode))) {
      speak(SoundModeControl.toggleSilent(service));
    } else if (action.equals(service.getString(R.string.shortcut_value_increase_volume))) {
      changeAccessibilityVolume(eventId, /* decrease= */ false);
    } else if (action.equals(service.getString(R.string.shortcut_value_decrease_volume))) {
      changeAccessibilityVolume(eventId, /* decrease= */ true);
    } else if (action.equals(service.getString(R.string.shortcut_value_read_notifications))) {
      result = NotificationReader.readSummary();
    } else if (action.equals(service.getString(R.string.shortcut_value_toggle_notification_speech))) {
      NotificationReader.setSpeechOn(service, null, /* announce= */ true);
    } else if (action.equals(service.getString(R.string.shortcut_value_read_last_notification))) {
      result = NotificationReader.readLastAgain();
      if (!result) {
        pipeline.returnFeedback(
            eventId,
            Feedback.requestedSpeech(service.getString(R.string.notification_no_last_notification)));
      }
    } else if (action.equals(service.getString(R.string.shortcut_value_stop_notification))) {
      NotificationReader.stop();
    } else if (action.equals(service.getString(R.string.shortcut_value_increase_media_volume))) {
      changeMediaVolume(eventId, /* decrease= */ false);
    } else if (action.equals(service.getString(R.string.shortcut_value_decrease_media_volume))) {
      changeMediaVolume(eventId, /* decrease= */ true);
    } else if (action.equals(
        service.getString(R.string.shortcut_value_increase_contextual_volume))) {
      service.adjustContextualVolume(/* increase= */ true);
    } else if (action.equals(
        service.getString(R.string.shortcut_value_decrease_contextual_volume))) {
      service.adjustContextualVolume(/* increase= */ false);
    } else if (action.equals(service.getString(R.string.shortcut_value_toggle_stopwatch))) {
      NotificationReader.toggleStopwatch();
    } else if (action.equals(service.getString(R.string.shortcut_value_pause_resume_stopwatch))) {
      NotificationReader.pauseResumeStopwatch();
    } else if (action.equals(service.getString(R.string.shortcut_value_speak_stopwatch_elapsed))) {
      NotificationReader.speakStopwatchElapsed();
    } else if (action.equals(service.getString(R.string.shortcut_value_add_countdown_alarm))) {
      CountdownAlarmDialogs.showAdd(service, speaker, eventId);
    } else if (action.equals(service.getString(R.string.shortcut_value_show_countdown_alarms))) {
      CountdownAlarmDialogs.showRunning(service, speaker, eventId);
    } else if (action.equals(service.getString(R.string.shortcut_value_rewind))) {
      result = MediaSeek.seek(service, /* forward= */ false);
    } else if (action.equals(service.getString(R.string.shortcut_value_fast_forward))) {
      result = MediaSeek.seek(service, /* forward= */ true);
    } else if (action.equals(service.getString(R.string.shortcut_value_back))) {
      screenRecognitionController.stop();
      long requested = android.os.SystemClock.uptimeMillis();
      result =
          pipeline.returnFeedback(
              eventId, Feedback.systemAction(AccessibilityService.GLOBAL_ACTION_BACK));
      if (result) service.onWindowNavigation(requested, eventId);
    } else if (action.equals(service.getString(R.string.shortcut_value_home))) {
      // Dismiss overlays such as TalkBack menu, Gemini bottom sheet dialog and screen search.
      menuManager.dismissAll();
      pipeline.returnFeedback(
          eventId, Feedback.geminiAction(GeminiRequest.Action.DISMISS_BOTTOM_SHEET));
      pipeline.returnFeedback(eventId, Feedback.universalSearch(CANCEL_SEARCH));

      long requested = android.os.SystemClock.uptimeMillis();
      result =
          pipeline.returnFeedback(
              eventId, Feedback.systemAction(AccessibilityService.GLOBAL_ACTION_HOME));
      if (result) {
        service.onWindowNavigation(requested, eventId);
        com.google.android.accessibility.talkback.feedbackpolicy.ScreenFeedbackManager.onHomeCommand();
      }
    } else if (action.equals(service.getString(R.string.shortcut_value_voice_commands))
        && !com.google.android.accessibility.talkback.appstore.MeridianAssistantIntegration.isInstalled(service)) {
      result = ExtendedCommandActions.perform(
          service, ExtendedCommandActions.ACTION_OFFLINE_SETTINGS,
          text -> pipeline.returnFeedback(eventId, Feedback.speech(text)));
    } else if (action.equals(service.getString(R.string.shortcut_value_voice_commands))) {
      result =
          pipeline.returnFeedback(
              eventId,
              Feedback.voiceRecognition(
                  START_LISTENING_IF_SCREEN_NOT_LOCKED,
                  /* checkDialog= */ true,
                  gestureShortcutMapping.nodeMenuShortcut() != null
                      ? gestureShortcutMapping.nodeMenuShortcut().toString()
                      : ""));
    } else if (action.equals(service.getString(R.string.shortcut_value_overview))) {
      result =
          pipeline.returnFeedback(
              eventId, Feedback.systemAction(AccessibilityService.GLOBAL_ACTION_RECENTS));
    } else if (action.equals(service.getString(R.string.shortcut_value_notifications))) {
      result =
          pipeline.returnFeedback(
              eventId, Feedback.systemAction(AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS));
    } else if (action.equals(service.getString(R.string.shortcut_value_system_notifications))) {
      result =
          pipeline.returnFeedback(
              eventId,
              Feedback.systemAction(SystemActionPerformer.GLOBAL_ACTION_SYSTEM_NOTIFICATIONS));
    } else if (action.equals(service.getString(R.string.shortcut_value_quick_settings))) {
      result =
          pipeline.returnFeedback(
              eventId, Feedback.systemAction(AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS));
    } else if (action.equals(service.getString(R.string.shortcut_value_system_quick_settings))) {
      result =
          pipeline.returnFeedback(
              eventId,
              Feedback.systemAction(SystemActionPerformer.GLOBAL_ACTION_SYSTEM_QUICK_SETTINGS));
    } else if (action.equals(service.getString(R.string.shortcut_value_lock_screen))) {
      result =
          pipeline.returnFeedback(
              eventId, Feedback.systemAction(AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN));
    } else if (action.equals(service.getString(R.string.shortcut_value_power_menu))) {
      result =
          pipeline.returnFeedback(
              eventId, Feedback.systemAction(AccessibilityService.GLOBAL_ACTION_POWER_DIALOG));
    } else if (action.equals(service.getString(R.string.shortcut_value_all_apps))) {
      result =
          pipeline.returnFeedback(
              eventId, Feedback.systemAction(GLOBAL_ACTION_ACCESSIBILITY_ALL_APPS));
    } else if (action.equals(service.getString(R.string.shortcut_value_talkback_breakout))) {
      result = menuManager.showMenu(CONTEXT, eventId);
    } else if (action.equals(service.getString(R.string.shortcut_value_local_breakout))) {
      result = menuManager.showMenu(CONTEXT, eventId);
    } else if (action.equals(service.getString(R.string.shortcut_value_show_custom_actions))) {
      result = menuManager.showMenu(CUSTOM_ACTION, eventId);
    } else if (action.equals(service.getString(R.string.shortcut_value_editing))) {
      // Combines editing menu and custom action menu. If user set the gesture to editing menu, it
      // will launch custom action menu.
      result = menuManager.showMenu(CUSTOM_ACTION, eventId);
    } else if (action.equals(service.getString(R.string.shortcut_value_show_language_options))) {
      result = menuManager.showMenu(LANGUAGE, eventId);
    } else if (action.equals(service.getString(R.string.shortcut_value_voice_profiles))) {
      result = menuManager.showMenu(VOICE_PROFILE, eventId, R.string.no_voice_profiles);
    } else if (action.equals(service.getString(R.string.shortcut_value_previous_voice_profile))) {
      selectorController.changeVoiceProfile(eventId, /* isNext= */ false);
    } else if (action.equals(service.getString(R.string.shortcut_value_next_voice_profile))) {
      selectorController.changeVoiceProfile(eventId, /* isNext= */ true);
    } else if (action.equals(service.getString(R.string.shortcut_value_turn_off_sandfly))) {
      service.showDisableTalkBackDialog();
      result = true;
    } else if (action.equals(service.getString(R.string.shortcut_value_gesture_profiles))) {
      result = menuManager.showMenu(GESTURE_PROFILE, eventId, R.string.no_gesture_profiles);
    } else if (action.equals(service.getString(R.string.shortcut_value_previous_gesture_profile))) {
      selectorController.changeGestureProfile(eventId, false);
    } else if (action.equals(service.getString(R.string.shortcut_value_next_gesture_profile))) {
      selectorController.changeGestureProfile(eventId, true);
    } else if (action.equals(service.getString(R.string.shortcut_value_settings_profiles))) {
      result = menuManager.showMenu(SETTINGS_PROFILE, eventId);
    } else if (action.equals(service.getString(R.string.shortcut_value_previous_settings_profile))) {
      SettingsProfiles.switchToPrevious(
          service, said -> pipeline.returnFeedback(EVENT_ID_UNTRACKED, Feedback.speech(said)));
    } else if (action.equals(service.getString(R.string.shortcut_value_next_settings_profile))) {
      SettingsProfiles.switchToNext(
          service, said -> pipeline.returnFeedback(EVENT_ID_UNTRACKED, Feedback.speech(said)));
    } else if (GestureProfiles.isAction(action)) {
      result = selectorController.selectGestureProfile(eventId, GestureProfiles.idOf(action));
    } else if (VoiceProfileNames.isCommand(action)) {
      result = selectorController.selectVoiceProfile(eventId, VoiceProfileNames.idOfCommand(action));
    } else if (action.equals(service.getString(R.string.shortcut_value_previous_granularity))) {
      result = pipeline.returnFeedback(eventId, Feedback.focusDirection(PREVIOUS_GRANULARITY));
    } else if (action.equals(service.getString(R.string.shortcut_value_next_granularity))) {
      result = pipeline.returnFeedback(eventId, Feedback.focusDirection(NEXT_GRANULARITY));
    } else if (action.equals(service.getString(R.string.shortcut_value_previous_window))) {
      result =
          pipeline.returnFeedback(
              eventId, Feedback.previousWindow(INPUT_MODE_TOUCH).setDefaultToInputFocus(true));
    } else if (action.equals(service.getString(R.string.shortcut_value_next_window))) {
      result =
          pipeline.returnFeedback(
              eventId, Feedback.nextWindow(INPUT_MODE_TOUCH).setDefaultToInputFocus(true));
    } else if (action.equals(service.getString(R.string.shortcut_value_prev_container))) {
      result = pipeline.returnFeedback(eventId, Feedback.prevContainer(INPUT_MODE_TOUCH));
    } else if (action.equals(service.getString(R.string.shortcut_value_next_container))) {
      result = pipeline.returnFeedback(eventId, Feedback.nextContainer(INPUT_MODE_TOUCH));
    } else if (action.equals(service.getString(R.string.shortcut_value_read_from_top))) {
      result = pipeline.returnFeedback(eventId, Feedback.continuousRead(START_AT_TOP));
    } else if (action.equals(service.getString(R.string.shortcut_value_read_from_current))) {
      result = pipeline.returnFeedback(eventId, Feedback.continuousRead(START_AT_CURSOR));
    } else if (action.equals(service.getString(R.string.shortcut_value_print_node_tree))) {
      TreeDebugRenderer.FocusIndicatorSpec focusIndicatorSpec = null;
      if (DebugProperties.includeScreenshotWithTreeDebug(service)) {
        int color =
            service.getResources().getColor(R.color.accessibility_focus_highlight_color, null);
        float strokeWidth =
            service
                .getResources()
                .getDimensionPixelSize(R.dimen.accessibility_focus_highlight_stroke_width);
        focusIndicatorSpec = new TreeDebugRenderer.FocusIndicatorSpec(color, strokeWidth);
      }
      TreeDebug.logNodeTreesOnAllDisplaysAndWriteScreenshot(service, focusIndicatorSpec);
      pipeline.returnFeedback(
          eventId, Feedback.speech(service.getString(R.string.dump_node_tree_description)));
    } else if (action.equals(
        service.getString(R.string.shortcut_value_perform_long_click_action))) {
      result = pipeline.returnFeedback(eventId, Feedback.focus(LONG_CLICK_CURRENT));
    } else if (action.equals(service.getString(R.string.shortcut_value_select_previous_setting))) {
      selectorController.selectPreviousOrNextSetting(
          eventId, AnnounceType.DESCRIPTION_AND_HINT, false);
    } else if (action.equals(service.getString(R.string.shortcut_value_select_next_setting))) {
      selectorController.selectPreviousOrNextSetting(
          eventId, AnnounceType.DESCRIPTION_AND_HINT, true);
    } else if (action.equals(service.getString(R.string.shortcut_value_select_previous_group))) {
      selectorController.selectPreviousOrNextGroup(eventId, false);
    } else if (action.equals(service.getString(R.string.shortcut_value_select_next_group))) {
      selectorController.selectPreviousOrNextGroup(eventId, true);
    } else if (action.equals(
        service.getString(R.string.shortcut_value_selected_setting_previous_action))) {
      selectorController.adjustSelectedSetting(eventId, false);
    } else if (action.equals(
        service.getString(R.string.shortcut_value_selected_setting_next_action))) {
      selectorController.adjustSelectedSetting(eventId, true);
    } else if (Commands.readingControlSettingOf(action) != null) {
      selectorController.adjustSettingByCommand(
          eventId, Commands.readingControlSettingOf(action), Commands.isReadingControlNext(action));
    } else if (action.equals(
            service.getString(R.string.shortcut_value_action_setting_activate_current_action))
        || action.equals(service.getString(R.string.shortcut_value_perform_click_action))) {
      // For customized gesture(s) which perform the "Activate"/click action, they are regarded
      // the same behavior as the native "Double-Tap" gesture.
      if (selectorController.activateLiveRecognition()) {
        return true;
      } else if (selectorController.activateClipboardHistory()) {
        return true;
      } else if (doubleTap
          && (SelectorController.getCurrentSetting(service) != Setting.ACTIONS
              || !selectorController.hasSelectedCustomAction())
          && editBoxDoubleTap.activate(
              accessibilityFocusMonitor.getAccessibilityFocus(false),
              eventId,
              pipeline,
              actorState.getDirectionNavigation().getCurrentGranularity())) {
        return true;
      } else if (SelectorController.getCurrentSetting(service).equals(Setting.ACTIONS)) {
        selectorController.activateCurrentAction(eventId);
      } else {
        result = pipeline.returnFeedback(eventId, Feedback.focus(CLICK_CURRENT));
      }
    } else if (FeatureFlagReader.enableDoubleClickKeyboard(service)
        && action.equals(service.getString(R.string.shortcut_value_perform_double_click_action))) {
      result = pipeline.returnFeedback(eventId, Feedback.focus(DOUBLE_CLICK_CURRENT));
    } else if (action.equals(service.getString(R.string.shortcut_value_screen_search))) {
      result = pipeline.returnFeedback(eventId, Feedback.universalSearch(TOGGLE_SEARCH));
    } else if (action.equals(service.getString(R.string.shortcut_value_show_hide_screen))) {
      if (actorState.getDimScreen().isDimmingEnabled()) {
        result = pipeline.returnFeedback(eventId, Feedback.dimScreen(BRIGHTEN));
      } else {
        result = pipeline.returnFeedback(eventId, Feedback.dimScreen(DIM));
      }
    } else if (action.equals(service.getString(R.string.shortcut_value_pause_backtalk))) {
      if (service.getPauseController() != null) {
        service.getPauseController().requestPause();
      }
    } else if (action.equals(
        service.getString(R.string.shortcut_value_pass_through_next_gesture))) {
      result =
          pipeline.returnFeedback(eventId, Feedback.passThroughMode(PASSTHROUGH_CONFIRM_DIALOG));
    } else if (action.equals(service.getString(R.string.shortcut_value_a11y_button))) {
      result =
          pipeline.returnFeedback(
              eventId, Feedback.systemAction(GLOBAL_ACTION_ACCESSIBILITY_BUTTON));
    } else if (action.equals(service.getString(R.string.shortcut_value_a11y_button_long_press))) {
      result =
          pipeline.returnFeedback(
              eventId, Feedback.systemAction(GLOBAL_ACTION_ACCESSIBILITY_BUTTON_CHOOSER));
    } else if (action.equals(service.getString(R.string.shortcut_value_pause_or_resume_feedback))) {
      pipeline.returnFeedback(eventId, Feedback.speech(Feedback.Speech.Action.PAUSE_OR_RESUME));
    } else if (action.equals(service.getString(R.string.shortcut_value_start_selection_mode))) {
      if (actorState.getDirectionNavigation().isSelectionModeActive()) {
        // Copying mode can be ended with nothing focused, as it goes from window to window.
        result =
            pipeline.returnFeedback(
                eventId, Feedback.edit(getSelectTextFocus(/* speakIfNone= */ false), END_SELECT));
      } else {
        AccessibilityNodeInfoCompat node = getSelectTextFocus(/* speakIfNone= */ true);
        // Editable or non-editable selectable text found.
        result = node != null && pipeline.returnFeedback(eventId, Feedback.edit(node, START_SELECT));
      }
    } else if (action.equals(service.getString(R.string.shortcut_value_move_cursor_to_beginning))) {
      AccessibilityNodeInfoCompat node = getEditTextFocus();
      if (node == null) {
        result = false;
      } else {
        pipeline.returnFeedback(eventId, Feedback.edit(node, CURSOR_TO_BEGINNING));
      }
    } else if (action.equals(service.getString(R.string.shortcut_value_move_cursor_to_end))) {
      AccessibilityNodeInfoCompat node = getEditTextFocus();
      if (node == null) {
        result = false;
      } else {
        pipeline.returnFeedback(eventId, Feedback.edit(node, CURSOR_TO_END));
      }
    } else if (action.equals(service.getString(R.string.shortcut_value_select_all))) {
      AccessibilityNodeInfoCompat node = getSelectTextFocus(/* speakIfNone= */ true);
      if (node == null) {
        result = false;
      } else {
        result = pipeline.returnFeedback(eventId, Feedback.edit(node, SELECT_ALL));
      }
    } else if (action.equals(service.getString(R.string.shortcut_value_correct_text))) {
      result = com.google.android.accessibility.talkback.textcorrection.TextCorrection.open(
          service, fromCustomMenu && menuTarget != null ? menuTarget : findEditorTarget());
    } else if (action.equals(service.getString(R.string.shortcut_value_check_spelling_all))) {
      AccessibilityNodeInfoCompat target =
          fromCustomMenu && menuTarget != null ? menuTarget : findEditorTarget();
      result = KeyboardIntegration.checkSpellingFullField(service, target, pipeline);
    } else if (action.equals(service.getString(R.string.shortcut_value_granular_editing))) {
      AccessibilityNodeInfoCompat focus =
          accessibilityFocusMonitor.getAccessibilityFocus(/* useInputFocusIfEmpty= */ true);
      AccessibilityNodeInfoCompat editing =
          accessibilityFocusMonitor.getEditingNodeFromFocusedKeyboard(focus);
      AccessibilityNodeInfoCompat target = editing != null ? editing : focus;
      if (target == null && service.getRootInActiveWindow() != null) {
        target = AccessibilityNodeInfoCompat.wrap(service.getRootInActiveWindow());
      }
      result = GranularEditing.open(service, target);
    } else if (action.equals(service.getString(R.string.shortcut_value_text_editor))) {
      result = TextEditor.open(service);
    } else if (action.equals(service.getString(R.string.shortcut_value_choose_keyboard))) {
      InputMethodManager manager = service.getSystemService(InputMethodManager.class);
      if (manager != null) {
        manager.showInputMethodPicker();
      } else {
        result = false;
      }
    } else if (action.equals(service.getString(R.string.shortcut_value_switch_speech_stream))) {
      selectorController.cycleSpeechStream(eventId, true);
    } else if (action.equals(service.getString(R.string.shortcut_value_dictate))) {
      result = dictation.stopTextRecording();
      if (!result) {
        AccessibilityNodeInfoCompat target =
            fromCustomMenu && menuTarget != null
                    && Role.getRole(menuTarget) == Role.ROLE_EDIT_TEXT
                    && menuTarget.isEditable()
                ? menuTarget
                : findEditorTarget();
        result = dictation.start(target);
      }
    } else if (action.equals(service.getString(R.string.shortcut_value_clear_selection))) {
      AccessibilityNodeInfoCompat node =
          accessibilityFocusMonitor.getAccessibilityFocus(/* useInputFocusIfEmpty= */ true);
      result = pipeline.returnFeedback(eventId, Feedback.edit(node, CLEAR_SELECTION));
    } else if (action.equals(service.getString(R.string.shortcut_value_copy))) {
      AccessibilityNodeInfoCompat node =
          copyTarget(
              fromCustomMenu,
              menuTarget,
              () -> accessibilityFocusMonitor.getAccessibilityFocus(/* useInputFocusIfEmpty= */ true));
      result = pipeline.returnFeedback(eventId, Feedback.edit(node, COPY));
    } else if (action.equals(service.getString(R.string.shortcut_value_add_to_clipboard))) {
      AccessibilityNodeInfoCompat node =
          copyTarget(
              fromCustomMenu,
              menuTarget,
              () -> accessibilityFocusMonitor.getAccessibilityFocus(/* useInputFocusIfEmpty= */ true));
      result = pipeline.returnFeedback(eventId, Feedback.edit(node, APPEND_COPY));
    } else if (action.equals(service.getString(R.string.shortcut_value_clipboard_history))) {
      ClipboardHistoryDialog clipboardDialog = new ClipboardHistoryDialog(service, speaker);
      clipboardDialog.show(
          eventId,
          findEditorTarget(),
          (pasteEventId, originalTarget) ->
              pasteFromClipboardHistory(pasteEventId, originalTarget));
      result = true;
    } else if (action.equals(service.getString(R.string.shortcut_value_cut))) {
      AccessibilityNodeInfoCompat node = getEditTextFocus();
      if (node == null) {
        result = false;
      } else {
        // Edit text found.
        result = pipeline.returnFeedback(eventId, Feedback.edit(node, CUT));
      }
    } else if (action.equals(service.getString(R.string.shortcut_value_paste))) {
      AccessibilityNodeInfoCompat node = findEditorTarget();
      if (node == null) {
        speak(service.getString(R.string.not_editable));
        result = false;
      } else {
        result = pipeline.returnFeedback(eventId, Feedback.edit(node, PASTE));
      }
    } else if (action.equals(service.getString(R.string.shortcut_value_toggle_voice_feedback))) {
      pipeline.returnFeedback(eventId, Feedback.speech(TOGGLE_VOICE_FEEDBACK));
    } else if (action.equals(service.getString(R.string.shortcut_value_copy_last_spoken_phrase))) {
      result =
          pipeline.returnFeedback(
              eventId,
              Feedback.part()
                  .setSpeech(Feedback.Speech.create(lastUtteranceCopyAction(fromCustomMenu))));
    } else if (action.equals(service.getString(R.string.shortcut_value_tutorial))) {
      pipeline.returnFeedback(eventId, Feedback.triggerIntent(Action.TRIGGER_TUTORIAL));
    } else if (action.equals(service.getString(R.string.shortcut_value_report_gesture))) {
      result = pipeline.returnFeedback(eventId, Feedback.reportGesture());
    } else if (action.equals(service.getString(R.string.shortcut_value_screen_overview))) {
      AccessibilityNodeInfoCompat targetNode =
          (fromCustomMenu && menuTarget != null)
              ? menuTarget
              : accessibilityFocusMonitor.getAccessibilityFocus(/* useInputFocusIfEmpty= */ false);
      result =
          pipeline.returnFeedback(
              EVENT_ID_UNTRACKED,
              GeminiCommandUtils.feedbackForScreenOverview(service, targetNode));
    } else if (action.equals(service.getString(R.string.shortcut_value_describe_image))) {
      AccessibilityNodeInfoCompat targetNode =
          (fromCustomMenu && menuTarget != null)
              ? menuTarget
              : accessibilityFocusMonitor.getAccessibilityFocus(/* useInputFocusIfEmpty= */ false);
      result =
          pipeline.returnFeedback(
              EVENT_ID_UNTRACKED,
              GeminiCommandUtils.feedbackForDescribeImage(service, targetNode, actorState));
    } else if (action.equals(service.getString(R.string.shortcut_value_row_up))) {
      result =
          pipeline.returnFeedback(
              eventId,
              Feedback.navigateTable(SEARCH_FOCUS_BACKWARD, NavigationTarget.TARGET_ROW)
                  .setInputMode(INPUT_MODE_TOUCH));
    } else if (action.equals(service.getString(R.string.shortcut_value_row_down))) {
      result =
          pipeline.returnFeedback(
              eventId,
              Feedback.navigateTable(SEARCH_FOCUS_FORWARD, NavigationTarget.TARGET_ROW)
                  .setInputMode(INPUT_MODE_TOUCH));
    } else if (action.equals(service.getString(R.string.shortcut_value_column_left))) {
      result =
          pipeline.returnFeedback(
              eventId,
              Feedback.navigateTable(SEARCH_FOCUS_BACKWARD, NavigationTarget.TARGET_COLUMN)
                  .setInputMode(INPUT_MODE_TOUCH));
    } else if (action.equals(service.getString(R.string.shortcut_value_column_right))) {
      result =
          pipeline.returnFeedback(
              eventId,
              Feedback.navigateTable(SEARCH_FOCUS_FORWARD, NavigationTarget.TARGET_COLUMN)
                  .setInputMode(INPUT_MODE_TOUCH));
    } else if (action.equals(service.getString(R.string.shortcut_value_control_telling_time))) {
      SharedPreferences prefs = SharedPreferencesUtils.getSharedPreferences(service);
      boolean enabledTellTime =
          SharedPreferencesUtils.getBooleanPref(
              prefs,
              service.getResources(),
              R.string.pref_speak_time_key,
              R.bool.pref_tell_time_default);
      analytics.onManuallyChangeSetting(
          service.getString(R.string.pref_speak_time_key), TalkBackAnalytics.TYPE_GESTURE);
      boolean nextTellTime = !enabledTellTime;
      SharedPreferencesUtils.putBooleanPref(
          prefs, service.getResources(), R.string.pref_speak_time_key, nextTellTime);
      pipeline.returnFeedback(EVENT_ID_UNTRACKED, Feedback.sound(R.raw.complete));
      speak(service.getString(nextTellTime ? R.string.speak_time_on : R.string.speak_time_off));
    } else if (FeatureFlagReader.enableAnnounceCurrentTimeAndDate(service)
        && action.equals(
            service.getString(R.string.shortcut_value_announce_current_time_and_date))) {
      result =
          pipeline.returnFeedback(
              eventId, Feedback.requestedSpeech(DateTimeUtils.getCurrentTimeAndDate(service)));
    } else if (FeatureFlagReader.enableAnnounceBatteryState(service)
        && action.equals(service.getString(R.string.shortcut_value_announce_battery_state))) {
      result =
          pipeline.returnFeedback(
              eventId, Feedback.requestedSpeech(batteryMonitor.getBatteryStateDescription()));
    } else if (action.equals(service.getString(R.string.shortcut_value_read_current_time))) {
      result = pipeline.returnFeedback(eventId, Feedback.requestedSpeech(DateTimeUtils.getCurrentTime(service)));
    } else if (action.equals(service.getString(R.string.shortcut_value_read_current_location))) {
      result = com.google.android.accessibility.talkback.status.CurrentLocationActivity.open(service);
    } else if (action.equals(service.getString(R.string.shortcut_value_announce_status))) {
      result =
          pipeline.returnFeedback(eventId, Feedback.requestedSpeech(statusReader.describe()));
    } else if (action.equals(service.getString(R.string.shortcut_value_inspect_item))) {
      AccessibilityNodeInfoCompat focused =
          accessibilityFocusMonitor.getAccessibilityFocus(false);
      @Nullable String message = ItemInspector.show(service, focused);
      result =
          message == null
              || pipeline.returnFeedback(eventId, Feedback.requestedSpeech(message));
    } else if (action.equals(service.getString(R.string.shortcut_value_copy_item_details))) {
      AccessibilityNodeInfoCompat focused =
          accessibilityFocusMonitor.getAccessibilityFocus(false);
      result =
          pipeline.returnFeedback(
              eventId, Feedback.requestedSpeech(ItemInspector.copy(service, focused)));
    } else if (action.equals(service.getString(R.string.shortcut_value_copy_screen_tree))) {
      AccessibilityNodeInfoCompat focused =
          accessibilityFocusMonitor.getAccessibilityFocus(false);
      ItemInspector.copyScreenTree(
          service,
          focused,
          message ->
              pipeline.returnFeedback(EVENT_ID_UNTRACKED, Feedback.requestedSpeech(message)));
    } else if (action.equals(service.getString(R.string.shortcut_value_toggle_scripts))) {
      @Nullable Boolean scriptsOn = Scripts.toggleAll();
      int message =
          scriptsOn == null
              ? R.string.scripts_unavailable
              : scriptsOn ? R.string.scripts_now_on : R.string.scripts_now_off;
      result =
          pipeline.returnFeedback(eventId, Feedback.requestedSpeech(service.getString(message)));
    } else if (action.equals(
        service.getString(R.string.shortcut_value_toggle_focus_text_inside_items))) {
      boolean focusTextInsideItemsOn = FocusTextInsideItems.toggle(service);
      result =
          pipeline.returnFeedback(
              eventId,
              Feedback.requestedSpeech(
                  service.getString(
                      focusTextInsideItemsOn
                          ? R.string.focus_text_inside_items_now_on
                          : R.string.focus_text_inside_items_now_off)));
    } else if (FeatureFlagReader.enableAnnounceCurrentTitle(service)
        && action.equals(service.getString(R.string.shortcut_value_announce_current_title))) {
      result =
          pipeline.returnFeedback(
              eventId, Feedback.requestedSpeech(screenState.getActiveWindowTitle()));
    } else if (action.equals(
        service.getString(R.string.shortcut_value_repeat_last_spoken_phrase))) {
      result =
          pipeline.returnFeedback(
              eventId, Feedback.part().setSpeech(Feedback.Speech.create(REPEAT_LAST)));
    } else if (action.equals(service.getString(R.string.shortcut_value_spell_last_spoken_phrase))) {
      result =
          pipeline.returnFeedback(
              eventId, Feedback.part().setSpeech(Feedback.Speech.create(SPELL_LAST)));
    } else if (action.equals(
        service.getString(R.string.shortcut_value_translate_last_spoken_phrase))) {
      result =
          pipeline.returnFeedback(
              eventId, Feedback.part().setSpeech(Feedback.Speech.create(TRANSLATE_LAST)));
    } else if (SandflyAi.getFeatures() != null
        && action.equals(service.getString(R.string.shortcut_value_ai_agent))) {
      SandflyAi.getFeatures().startAgent(service);
      result = true;
    } else if (SandflyAi.getFeatures() != null
        && SandflyAi.getFeatures().runCommand(service, action)) {
      result = true;
    } else if (action.equals(service.getString(R.string.shortcut_value_speech_history))) {
      result =
          pipeline.returnFeedback(
              eventId, Feedback.part().setSpeech(Feedback.Speech.create(SHOW_HISTORY)));
    } else if (action.equals(service.getString(R.string.shortcut_value_favorites))) {
      result =
          pipeline.returnFeedback(
              eventId,
              Feedback.part()
                  .setSpeech(Feedback.Speech.create(Feedback.Speech.Action.SHOW_FAVORITES)));
    } else if (FeatureFlagReader.enableSpeechPitchKeyboard(service)
        && action.equals(service.getString(R.string.shortcut_value_speech_pitch_decrease))) {
      selectorController.changeSpeechPitch(eventId, false, speechRateAndPitchActor);
      result = true;
    } else if (FeatureFlagReader.enableSpeechPitchKeyboard(service)
        && action.equals(service.getString(R.string.shortcut_value_speech_pitch_increase))) {
      selectorController.changeSpeechPitch(eventId, true, speechRateAndPitchActor);
      result = true;
    } else if (FeatureFlagReader.enableSpeechRateKeyboard(service)
        && action.equals(service.getString(R.string.shortcut_value_speech_rate_decrease))) {
      selectorController.changeSpeechRate(eventId, false);
    } else if (FeatureFlagReader.enableSpeechRateKeyboard(service)
        && action.equals(service.getString(R.string.shortcut_value_speech_rate_increase))) {
      selectorController.changeSpeechRate(eventId, true);
    } else if (action.equals(service.getString(R.string.shortcut_long_press_talkback_exit))) {
      service.requestDisableTalkBackByTalkBackExitBanner();
    } else if (PluginCommands.isCommand(action)) {
      AccessibilityNodeInfoCompat focused =
          accessibilityFocusMonitor.getAccessibilityFocus(true);
      result =
          PluginCommands.perform(
              service,
              action,
              PluginCommands.extractNodeText(focused),
              text -> pipeline.returnFeedback(eventId, Feedback.speech(text)));
    } else if (com.google.android.accessibility.talkback.commands.LauncherCommandActions.perform(
        service, action, text -> pipeline.returnFeedback(eventId, Feedback.speech(text)))) {
      result = true;
    } else if (ExtendedCommandActions.perform(
        service, action, text -> pipeline.returnFeedback(eventId, Feedback.speech(text)))) {
      result = true;
    }

    if (!result) {
      // Show failure hint if perform action fail.
      pipeline.returnFeedback(eventId, Feedback.sound(R.raw.action_failed));
    }
    return result;
  }

  public boolean isFingerprintGestureAssigned(int fingerprintGestureId) {
    return !TextUtils.equals(
        service.getString(R.string.shortcut_value_unassigned),
        actionFromFingerprintGesture(fingerprintGestureId));
  }

  @SuppressWarnings("NewApi")
  public void onGesture(int gestureId, EventId eventId) {
    PdfViewSwipe.cancel();
    PowerManager powerManager = service.getSystemService(PowerManager.class);
    if (powerManager != null && !powerManager.isInteractive()) {
      LogUtils.v(LOG_TAG, "Ignoring touch gesture %d while screen is non-interactive", gestureId);
      return;
    }
    SmartContextGestures.cancel();
    RecentUserInput.mark();
    if (gestureHandledByTraining(gestureId, /* isFingerprintGesture= */ false)) {
      return;
    }
    if (disabledGestures.contains(gestureId)) {
      return;
    }

    int actionGestureId = gestureShortcutMapping.getActionGestureId(gestureId);
    if (LiveRecognition.onGesture(actionGestureId)) {
      return;
    }
    if (KeyboardIntegration.handleVietnameseTwoFingerGesture(actionGestureId)) {
      return;
    }
    String action = gestureShortcutMapping.getActionKeyFromGestureId(gestureId);
    if (KeyboardIntegration.takesVietnameseTwoFingerGestures()
        && isKeyboardOpenSuppressedScrollAction(action)) {
      return;
    }
    // Override the action if the current granularity is row/column.
    if (!gestureShortcutMapping.hasGestureOverride(gestureId)
        && actorState.getDirectionNavigation().getCurrentGranularity() == CursorGranularity.ROW_COLUMN) {
      if (actionGestureId == AccessibilityService.GESTURE_SWIPE_LEFT) {
        action = service.getString(R.string.shortcut_value_column_left);
      } else if (actionGestureId == AccessibilityService.GESTURE_SWIPE_RIGHT) {
        action = service.getString(R.string.shortcut_value_column_right);
      }
    }
    LogUtils.v(
        LOG_TAG,
        "Recognized gesture id: %d [%s] , action: [%s]",
        gestureId,
        GestureShortcutMapping.getGestureString(service, gestureId),
        action);
    if (TutorialHooks.onGesture(gestureId, action)) {
      return;
    }
    if (NavigationMode.isModeTwo(service)) {
      switch (NavigationMode.swipeAction(gestureId)) {
        case SELECT_PREVIOUS -> {
          performAction(service.getString(R.string.shortcut_value_select_previous_setting), eventId);
          return;
        }
        case SELECT_NEXT -> {
          performAction(service.getString(R.string.shortcut_value_select_next_setting), eventId);
          return;
        }
        case ADJUST_PREVIOUS -> {
          performAction(service.getString(R.string.shortcut_value_selected_setting_previous_action), eventId);
          return;
        }
        case ADJUST_NEXT -> {
          performAction(service.getString(R.string.shortcut_value_selected_setting_next_action), eventId);
          return;
        }
        case NONE -> {}
      }
    }
    String fallbackAction = action;
    boolean doubleTap = gestureId == AccessibilityService.GESTURE_DOUBLE_TAP;
    if (!turnsScriptsOff(action)
        && Scripts.onGesture(actionGestureId,
            () -> performAction(fallbackAction, eventId, null, false, doubleTap))) {
      return;
    }
    performAction(action, eventId, null, false, doubleTap);
  }

  private boolean isKeyboardOpenSuppressedScrollAction(String action) {
    if (action == null) return false;
    return action.equals(service.getString(R.string.shortcut_value_scroll_up))
        || action.equals(service.getString(R.string.shortcut_value_scroll_down))
        || action.equals(service.getString(R.string.shortcut_value_scroll_left))
        || action.equals(service.getString(R.string.shortcut_value_scroll_right))
        || action.equals(service.getString(R.string.shortcut_value_scroll_back))
        || action.equals(service.getString(R.string.shortcut_value_scroll_forward))
        || action.equals(service.getString(R.string.shortcut_value_auto_scroll))
        || action.equals(service.getString(R.string.shortcut_value_scroll_to_top))
        || action.equals(service.getString(R.string.shortcut_value_scroll_to_bottom));
  }

  public void setCaptureGestureIdToAnnouncements(
      @NonNull ImmutableMap<Integer, Integer> captureGestureIdToAnnouncements,
      @NonNull ImmutableMap<Integer, Integer> captureFingerprintGestureIdToAnnouncements) {
    this.captureGestureIdToAnnouncements.clear();
    if (!captureGestureIdToAnnouncements.isEmpty()) {
      this.captureGestureIdToAnnouncements.putAll(captureGestureIdToAnnouncements);
    }

    this.captureFingerprintGestureIdToAnnouncements.clear();
    if (!captureFingerprintGestureIdToAnnouncements.isEmpty()) {
      this.captureFingerprintGestureIdToAnnouncements.putAll(
          captureFingerprintGestureIdToAnnouncements);
    }
    // An open training page takes gestures exactly while its capture map is not empty.
    trainingTakesGestures = !captureGestureIdToAnnouncements.isEmpty();
  }

  /**
   * Returns whether an open training page takes gestures, which then need multi-finger taps to wait
   * for a further tap.
   */
  public static boolean trainingTakesGestures() {
    return trainingTakesGestures;
  }

  /**
   * Whether the action is the one that turns all scripts off. Scripts are never offered the gesture
   * it is assigned to, so a script that takes over gestures can't take that one.
   */
  private boolean turnsScriptsOff(@Nullable String action) {
    return service.getString(R.string.shortcut_value_toggle_scripts).equals(action);
  }

  private boolean gestureHandledByTraining(int gestureId, boolean isFingerprintGesture) {
    // TalkBack can ignore the gesture, which is handled by OnGestureListener.onCaptureGesture(), if
    // captured gesture list exists and the current window is training.
    @Nullable Integer feedbackResId =
        isFingerprintGesture
            ? captureFingerprintGestureIdToAnnouncements.get(gestureId)
            : captureGestureIdToAnnouncements.get(gestureId);
    if (feedbackResId == null || feedbackResId == UNKNOWN_ANNOUNCEMENT) {
      return false;
    }
    // Checked last: it asks the app for the window's nodes, which holds up every gesture.
    if (!isOnTrainingPage()) {
      return false;
    }

    // An announcement says what the gesture does by default. If the user gave the gesture another
    // action, say the gesture and that action instead.
    if (!isFingerprintGesture
        && feedbackResId != ANNOUNCE_REAL_ACTION
        && !TutorialGestureUses.announcementStillTrue(
            service, feedbackResId, gestureShortcutMapping.getActionKeyFromGestureId(gestureId))) {
      feedbackResId = ANNOUNCE_REAL_ACTION;
    }

    String feedbackString;
    if (feedbackResId == ANNOUNCE_REAL_ACTION) {
      SpannableStringBuilder gestureAndAction = new SpannableStringBuilder();
      if (isFingerprintGesture) {
        StringBuilderUtils.appendWithSeparator(
            gestureAndAction,
            GestureShortcutMapping.getFingerprintGestureString(service, gestureId),
            GestureShortcutMapping.getActionString(
                service, gestureShortcutMapping.getActionKeyFromFingerprintGestureId(gestureId)));
      } else {
        StringBuilderUtils.appendWithSeparator(
            gestureAndAction,
            GestureShortcutMapping.getGestureString(service, gestureId),
            GestureShortcutMapping.getActionString(
                service, gestureShortcutMapping.getActionKeyFromGestureId(gestureId)));
      }
      feedbackString = gestureAndAction.toString();
    } else {
      feedbackString = service.getString(feedbackResId);
    }
    pipeline.returnFeedback(
        /* eventId= */ null,
        Feedback.speech(
            feedbackString,
            SpeakOptions.create().setQueueMode(QUEUE_MODE_UNINTERRUPTIBLE_BY_NEW_SPEECH)));
    return true;
  }

  /** Returns true if the active window is training activity. */
  private boolean isOnTrainingPage() {
    // Compares resource ID with all child nodes on the active window if navigate-up arrow is
    // shown because the first child node is the navigate-up arrow which is no resource ID.
    return WindowUtils.rootChildMatchesResId(service, TrainingActivity.ROOT_RES_ID);
  }

  public void onBackTap(String key, EventId eventId) {
    String unassigned = service.getString(R.string.shortcut_value_unassigned);
    String action = gestureShortcutMapping.getActionKeyFromPrefKey(key, unassigned);
    LogUtils.v(LOG_TAG, "Back tap [%s], action: [%s]", key, action);
    if (TextUtils.isEmpty(action) || action.equals(unassigned)) {
      return;
    }
    pipeline.returnFeedback(eventId, Feedback.part().setInterruptGentle(true));
    performAction(action, eventId);
  }

  /**
   * The interruptAllFeedback inside performAction is effective only when CRM is active.. Here to
   * perform an equivalent logic(by interruptGentle) to interrupt feedback when CRM is inactive.
   */
  public void onFingerprintGesture(int fingerprintGestureId, EventId eventId) {
    if (gestureHandledByTraining(fingerprintGestureId, /* isFingerprintGesture= */ true)) {
      return;
    }
    pipeline.returnFeedback(eventId, Feedback.part().setInterruptGentle(true));
    String action = actionFromFingerprintGesture(fingerprintGestureId);

    LogUtils.v(
        LOG_TAG,
        "Recognized fingerprint gesture id: %d [%s] , action: [%s]",
        fingerprintGestureId,
        GestureShortcutMapping.getFingerprintGestureString(service, fingerprintGestureId),
        action);
    if (!turnsScriptsOff(action)
        && Scripts.onFingerprintGesture(
            fingerprintGestureId, () -> performAction(action, eventId))) {
      return;
    }
    performAction(action, eventId);
  }

  /**
   * Change the action if it's not allowed in continuous reading mode.
   *
   * @param action the action mapping from preference
   */
  private void maybeInterruptAllFeedback(String action) {
    if (action.equals(service.getString(R.string.shortcut_value_previous))
        || action.equals(service.getString(R.string.shortcut_value_next))
        || action.equals(service.getString(R.string.shortcut_value_unassigned))) {
      return;
    }
    if (!actorState.getContinuousRead().isActive()) {
      if (action.equals(service.getString(R.string.shortcut_value_pause_or_resume_feedback))
          && speaker.readyToPause()) {
        // When the pause gesture is triggered in non CRM, the FullScreenReadActor must be informed
        // to reset the pause record for pending CRM.
        service.interruptFullScreenReadActor();
      }
      return;
    }

    service.interruptAllFeedback(false);
  }

  /** Checks if users have changed gestures manually. */
  public static boolean isAnyGestureChanged(Context context) {
    SharedPreferences prefs = SharedPreferencesUtils.getSharedPreferences(context);
    String[] gestureKeys = context.getResources().getStringArray(R.array.pref_shortcut_keys);
    for (String key : gestureKeys) {
      if (prefs.contains(key)) {
        return true;
      }
    }
    return false;
  }

  private @Nullable AccessibilityNodeInfoCompat getSelectTextFocus(boolean speakIfNone) {
    @Nullable AccessibilityNodeInfoCompat node =
        accessibilityFocusMonitor.getAccessibilityFocus(/* useInputFocusIfEmpty= */ true);
    if (AccessibilityNodeInfoUtils.isTextSelectable(node)) {
      return node;
    }
    @Nullable AccessibilityNodeInfoCompat editingNode =
        accessibilityFocusMonitor.getEditingNodeFromFocusedKeyboard(node);
    if (editingNode != null) {
      return editingNode;
    }
    // A collapsed item's representative carries no text itself; select on its content node.
    @Nullable AccessibilityNodeInfoCompat contentNode =
        CollapseEngine.selectionTarget(service, node);
    if (contentNode != null) {
      return contentNode;
    }
    // Other text is selected for copying by Meridian; it speaks if there is none.
    if (node != null) {
      return node;
    }
    if (speakIfNone) {
      speak(service.getString(R.string.not_selectable));
    }
    return null;
  }

  private @Nullable AccessibilityNodeInfoCompat getEditTextFocus() {
    @Nullable AccessibilityNodeInfoCompat node =
        accessibilityFocusMonitor.getAccessibilityFocus(/* useInputFocusIfEmpty= */ true);
    if (Role.getRole(node) == Role.ROLE_EDIT_TEXT) {
      return node;
    } else {
      speak(service.getString(R.string.not_editable));
      return null;
    }
  }

  private boolean pasteFromClipboardHistory(
      EventId eventId, @Nullable AccessibilityNodeInfoCompat originalTarget) {
    AccessibilityNodeInfoCompat target = originalTarget;
    if (target == null || !target.refresh() || !target.isEditable()) {
      target = findEditorTarget();
    }
    if (target == null || !target.refresh() || !target.isEditable()) {
      return false;
    }
    if (!target.isFocused()) {
      target.performAction(AccessibilityNodeInfoCompat.ACTION_FOCUS);
    }
    return target.performAction(AccessibilityNodeInfoCompat.ACTION_PASTE);
  }

  /** Finds a visible editor even when accessibility focus is on a different control. */
  private @Nullable AccessibilityNodeInfoCompat findEditorTarget() {
    AccessibilityNodeInfoCompat focused = accessibilityFocusMonitor.getAccessibilityFocus(true);
    AccessibilityNodeInfoCompat keyboardEditor =
        accessibilityFocusMonitor.getEditingNodeFromFocusedKeyboard(focused);
    AccessibilityNodeInfoCompat input = accessibilityFocusMonitor.getInputFocus();

    List<AccessibilityNodeInfoCompat> roots = new ArrayList<>();
    AccessibilityNodeInfo active = service.getRootInActiveWindow();
    if (active != null) {
      roots.add(AccessibilityNodeInfoCompat.wrap(active));
    }
    AccessibilityNodeInfoCompat focusedRoot =
        focused == null ? null : AccessibilityNodeInfoUtils.getRoot(focused);
    if (focusedRoot != null && (roots.isEmpty()
        || focusedRoot.getWindowId() < 0
        || roots.get(0).getWindowId() < 0
        || focusedRoot.getWindowId() != roots.get(0).getWindowId())) {
      roots.add(focusedRoot);
    }

    // The active window may be a keyboard or an overlay. Search the other visible app windows
    // only after checking it, so off-screen and background fields do not steal the action.
    List<AccessibilityWindowInfo> windows = service.getWindows();
    if (windows != null) {
      for (AccessibilityWindowInfo window : windows) {
        if (window == null || window.getType() != AccessibilityWindowInfo.TYPE_APPLICATION) {
          continue;
        }
        AccessibilityNodeInfo root = window.getRoot();
        if (root != null) {
          AccessibilityNodeInfoCompat candidate = AccessibilityNodeInfoCompat.wrap(root);
          boolean alreadyAdded = false;
          for (AccessibilityNodeInfoCompat existing : roots) {
            if (existing.getWindowId() >= 0
                && existing.getWindowId() == candidate.getWindowId()) {
              alreadyAdded = true;
              break;
            }
          }
          if (!alreadyAdded) {
            roots.add(candidate);
          }
        }
      }
    }

    AccessibilityNodeInfoCompat target =
        EditorTargetResolver.findInRoots(focused, keyboardEditor, input, roots);
    if (target != null && !target.isFocused()) {
      target.performAction(AccessibilityNodeInfoCompat.ACTION_FOCUS);
    }
    return target;
  }

  private @Nullable AccessibilityNodeInfoCompat getEditTextInputFocus() {
    @Nullable AccessibilityNodeInfoCompat node = accessibilityFocusMonitor.getInputFocus();
    if (Role.getRole(node) == Role.ROLE_EDIT_TEXT) {
      return node;
    } else {
      return null;
    }
  }

  private boolean dispatchMediaKey(int keyCode) {
    AudioManager audioManager = (AudioManager) service.getSystemService(Context.AUDIO_SERVICE);
    if (audioManager == null) {
      return false;
    }
    audioManager.dispatchMediaKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, keyCode));
    audioManager.dispatchMediaKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, keyCode));
    return true;
  }

  /** voice feedback function */
  private void speak(String text) {
    SpeakOptions speakOptions =
        SpeakOptions.create()
            .setFlags(
                FeedbackItem.FLAG_NO_HISTORY
                    | FeedbackItem.FLAG_FORCE_FEEDBACK_ALL);
    pipeline.returnFeedback(EVENT_ID_UNTRACKED, Feedback.speech(text, speakOptions));
  }

  private EventId lastChangeAccessibilityEventId;
  private boolean announceAccessibilityChange;
  private final Handler handler = new Handler(Looper.getMainLooper());
  private final VolumeChangedListener a11yVolumeChangedListener =
      new VolumeChangedListener() {

        @Override
        public void onVolumeChanged(int type, int value, int prevValue, int percent) {
          if (type != AudioManager.STREAM_ACCESSIBILITY) {
            return;
          }

          String volumeText =
              service.getString(
                  value < prevValue
                      ? R.string.template_accessibility_volume_change_decrease
                      : R.string.template_accessibility_volume_change_increase,
                  percent);
          TalkBackUI.Item item =
              value < prevValue
                  ? Item.ITEM_ACCESSIBILITY_VOLUME_DECREASE
                  : Item.ITEM_ACCESSIBILITY_VOLUME_INCREASE;
          announceChangedVolume(
              lastChangeAccessibilityEventId, volumeText, item, announceAccessibilityChange);

          handler.post(() -> volumeMonitor.removeVolumeChangedListener(a11yVolumeChangedListener));
        }
      };

  private void changeAccessibilityVolume(EventId eventId, boolean decrease) {
    boolean announce = volumeMonitor.canAnnounceVolumeChange();
    boolean result =
        pipeline.returnFeedback(
            eventId,
            Feedback.adjustVolume(
                decrease ? DECREASE_VOLUME : INCREASE_VOLUME, STREAM_TYPE_ACCESSIBILITY));
    if (result) {
      refreshVolumeChangedListener(eventId, announce);
    } else {
      String volumeText =
          service.getString(
              decrease
                  ? R.string.template_volume_change_minimum
                  : R.string.template_volume_change_maximum);
      TalkBackUI.Item item =
          decrease
              ? Item.ITEM_ACCESSIBILITY_VOLUME_MINIMUM
              : Item.ITEM_ACCESSIBILITY_VOLUME_MAXIMUM;
      announceChangedVolume(eventId, volumeText, item, announce);
    }
  }

  /** Changes the media volume a step and says the new volume. */
  private void changeMediaVolume(EventId eventId, boolean decrease) {
    boolean announce = volumeMonitor.canAnnounceVolumeChange();
    AudioManager audioManager = (AudioManager) service.getSystemService(Context.AUDIO_SERVICE);
    if (audioManager == null) {
      return;
    }
    int stream = AudioManager.STREAM_MUSIC;
    int min =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.P ? audioManager.getStreamMinVolume(stream) : 0;
    int max = audioManager.getStreamMaxVolume(stream);
    int volume = audioManager.getStreamVolume(stream);
    String volumeText;
    Item uiItem;
    if (max <= min || (decrease && volume <= min) || (!decrease && volume >= max)) {
      volumeText =
          service.getString(
              decrease
                  ? R.string.template_volume_change_minimum
                  : R.string.template_volume_change_maximum);
      uiItem =
          decrease
              ? Item.ITEM_ACCESSIBILITY_VOLUME_MINIMUM
              : Item.ITEM_ACCESSIBILITY_VOLUME_MAXIMUM;
    } else {
      service.prepareVolumeAdjustment(stream);
      service.ignoreSelfVolumeChange(stream);
      audioManager.adjustStreamVolume(
          stream, decrease ? AudioManager.ADJUST_LOWER : AudioManager.ADJUST_RAISE, 0);
      volume = audioManager.getStreamVolume(stream);
      volumeText =
          service.getString(
              R.string.template_stream_volume_set,
              service.getString(R.string.value_stream_music),
              Math.round(100f * (volume - min) / (max - min)));
      uiItem =
          decrease
              ? Item.ITEM_ACCESSIBILITY_VOLUME_DECREASE
              : Item.ITEM_ACCESSIBILITY_VOLUME_INCREASE;
    }
    announceChangedVolume(eventId, volumeText, uiItem, announce);
  }

  private void refreshVolumeChangedListener(EventId eventId, boolean announce) {
    lastChangeAccessibilityEventId = eventId;
    announceAccessibilityChange = announce;
    // Just in case that we get interrupted in VolumeChangedListener#onVolumeChanged so we failed to
    // remove this listener when the callback is finished.
    volumeMonitor.removeVolumeChangedListener(a11yVolumeChangedListener);
    volumeMonitor.addVolumeChangedListener(a11yVolumeChangedListener);
  }

  private void announceChangedVolume(
      EventId eventId, String volumeText, TalkBackUI.Item item, boolean announce) {
    if (announce && volumeMonitor.canAnnounceVolumeChange()) {
      pipeline.returnFeedback(eventId, Feedback.speech(volumeText, VolumeFeedback.speakOptions()));
    }

    pipeline.returnFeedback(
        eventId,
        Feedback.talkBackUI(
            TalkBackUI.Action.SHOW_GESTURE_OR_KEYBOARD_ACTION_UI,
            GESTURE_OR_KEYBOARD_ACTION_OVERLAY,
            volumeText,
            /* showIcon= */ false,
            item));
  }

  private final HashSet<Integer> disabledGestures = new HashSet<>();

  public void disableGestures(int... gestures) {
    for (int gesture : gestures) {
      disabledGestures.add(gesture);
    }
  }

  public void enabledGestures(int... gestures) {
    for (int gesture : gestures) {
      disabledGestures.remove(gesture);
    }
  }
}

