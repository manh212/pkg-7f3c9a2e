/*
 * Copyright (C) 2017 Google Inc.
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

package com.google.android.accessibility.talkback.selector;

import static android.accessibilityservice.AccessibilityServiceInfo.FLAG_SERVICE_HANDLES_DOUBLE_TAP;
import static com.google.android.accessibility.talkback.Feedback.AdjustValue.Action.DECREASE_VALUE;
import static com.google.android.accessibility.talkback.Feedback.AdjustValue.Action.INCREASE_VALUE;
import static com.google.android.accessibility.talkback.Feedback.AdjustVolume.Action.DECREASE_VOLUME;
import static com.google.android.accessibility.talkback.Feedback.AdjustVolume.Action.INCREASE_VOLUME;
import static com.google.android.accessibility.talkback.Feedback.AdjustVolume.StreamType.STREAM_TYPE_ACCESSIBILITY;
import static com.google.android.accessibility.talkback.Feedback.DimScreen.Action.BRIGHTEN;
import static com.google.android.accessibility.talkback.Feedback.DimScreen.Action.DIM;
import static com.google.android.accessibility.talkback.Feedback.Focus.Action.CLICK_NODE;
import static com.google.android.accessibility.talkback.Feedback.FocusDirection.Action.NEXT_PAGE;
import static com.google.android.accessibility.talkback.Feedback.FocusDirection.Action.PREVIOUS_PAGE;
import static com.google.android.accessibility.talkback.Feedback.Language.Action.NEXT_LANGUAGE;
import static com.google.android.accessibility.talkback.Feedback.Language.Action.PREVIOUS_LANGUAGE;
import static com.google.android.accessibility.talkback.Feedback.ServiceFlag.Action.DISABLE_FLAG;
import static com.google.android.accessibility.talkback.Feedback.ServiceFlag.Action.ENABLE_FLAG;
import static com.google.android.accessibility.talkback.actor.TalkBackUIActor.Type.SELECTOR_ITEM_ACTION_OVERLAY;
import static com.google.android.accessibility.talkback.actor.TalkBackUIActor.Type.SELECTOR_MENU_ITEM_OVERLAY_MULTI_FINGER;
import static com.google.android.accessibility.talkback.actor.TalkBackUIActor.Type.SELECTOR_MENU_ITEM_OVERLAY_SINGLE_FINGER;
import static com.google.android.accessibility.talkback.focusmanagement.record.FocusActionInfo.RESTORED_LAST_FOCUS;
import static com.google.android.accessibility.talkback.focusmanagement.record.FocusActionInfo.SCREEN_STATE_CHANGE;
import static com.google.android.accessibility.talkback.focusmanagement.record.FocusActionInfo.TOUCH_EXPLORATION;
import static com.google.android.accessibility.talkback.menurules.NodeMenuRuleCreator.MenuRules.RULE_CUSTOM_ACTION;
import static com.google.android.accessibility.talkback.selector.SelectorController.AnnounceType.DESCRIPTION_AND_HINT;
import static com.google.android.accessibility.talkback.selector.SelectorController.Setting.ACTIONS;
import static com.google.android.accessibility.talkback.selector.SelectorController.Setting.ADJUSTABLE_WIDGET;
import static com.google.android.accessibility.talkback.selector.SelectorController.Setting.FORMATTING;
import static com.google.android.accessibility.talkback.selector.SelectorController.Setting.GRANULARITY_CHARACTERS;
import static com.google.android.accessibility.talkback.selector.SelectorController.Setting.GRANULARITY_CONTAINERS;
import static com.google.android.accessibility.talkback.selector.SelectorController.Setting.GRANULARITY_LINES;
import static com.google.android.accessibility.talkback.selector.SelectorController.Setting.GRANULARITY_PARAGRAPHS;
import static com.google.android.accessibility.talkback.selector.SelectorController.Setting.GRANULARITY_SEARCH;
import static com.google.android.accessibility.talkback.selector.SelectorController.Setting.GRANULARITY_TYPO;
import static com.google.android.accessibility.talkback.selector.SelectorController.Setting.GRANULARITY_WINDOWS;
import static com.google.android.accessibility.talkback.selector.SelectorController.Setting.GRANULARITY_WORDS;
import static com.google.android.accessibility.utils.Performance.EVENT_ID_UNTRACKED;
import static com.google.android.accessibility.utils.monitor.InputModeTracker.INPUT_MODE_TOUCH;
import static com.google.android.accessibility.utils.traversal.TraversalStrategy.SEARCH_FOCUS_BACKWARD;
import static com.google.android.accessibility.utils.traversal.TraversalStrategy.SEARCH_FOCUS_FORWARD;

import android.accessibilityservice.AccessibilityService;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.SharedPreferences.Editor;
import android.content.SharedPreferences.OnSharedPreferenceChangeListener;
import android.content.res.Resources;
import android.media.AudioManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.TextUtils;
import android.view.Menu;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import androidx.annotation.IdRes;
import androidx.annotation.IntDef;
import androidx.annotation.NonNull;
import androidx.annotation.StringRes;
import androidx.annotation.VisibleForTesting;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;
import com.google.android.accessibility.talkback.ActorState;
import com.google.android.accessibility.talkback.actor.SpeechRateAndPitchActor;
import com.google.android.accessibility.talkback.Feedback;
import com.google.android.accessibility.talkback.Feedback.Speech;
import com.google.android.accessibility.talkback.Feedback.SpeechRate.Action;
import com.google.android.accessibility.talkback.Feedback.TalkBackUI;
import com.google.android.accessibility.talkback.Feedback.TalkBackUI.Item;
import com.google.android.accessibility.talkback.Interpretation;
import com.google.android.accessibility.talkback.Pipeline;
import com.google.android.accessibility.talkback.R;
import com.google.android.accessibility.talkback.TalkBackService;
import com.google.android.accessibility.talkback.clipboard.ClipboardHistory;
import com.google.android.accessibility.talkback.clipboard.ClipboardHistoryDialog;
import com.google.android.accessibility.talkback.gesture.SmartContextGestures;
import com.google.android.accessibility.talkback.preference.ItemOrder;
import com.google.android.accessibility.talkback.UserInterface.UserInputEventListener;
import com.google.android.accessibility.talkback.analytics.TalkBackAnalytics;
import com.google.android.accessibility.talkback.compositor.Compositor;
import com.google.android.accessibility.talkback.compositor.CompositorUtils;
import com.google.android.accessibility.talkback.contextmenu.ContextMenu;
import com.google.android.accessibility.talkback.contextmenu.ContextMenuItem;
import com.google.android.accessibility.talkback.contextmenu.ContextMenuItem.ContextMenuItemId;
import com.google.android.accessibility.talkback.dictation.SandflyDictation;
import com.google.android.accessibility.talkback.eventprocessor.ProcessorAccessibilityHints;
import com.google.android.accessibility.talkback.flags.FeatureFlagReader;
import com.google.android.accessibility.talkback.focusmanagement.AccessibilityFocusMonitor;
import com.google.android.accessibility.talkback.focusmanagement.LiftToActivateMode;
import com.google.android.accessibility.talkback.focusmanagement.action.NavigationAction;
import com.google.android.accessibility.talkback.focusmanagement.record.FocusActionInfo;
import com.google.android.accessibility.talkback.gesture.CopyTextUtils;
import com.google.android.accessibility.talkback.gesture.GestureHints;
import com.google.android.accessibility.talkback.gesture.GestureShortcutMapping;
import com.google.android.accessibility.talkback.gesture.ReverseSwipeSettings;
import com.google.android.accessibility.talkback.gesture.GestureProfiles;
import com.google.android.accessibility.talkback.keyboardecho.KeyboardEchoSettings;
import com.google.android.accessibility.talkback.menurules.NodeMenuRuleCreator;
import com.google.android.accessibility.talkback.menurules.TextEntityMenu;
import com.google.android.accessibility.talkback.monitor.VolumeMonitor;
import com.google.android.accessibility.talkback.monitor.VolumeMonitor.VolumeChangedListener;
import com.google.android.accessibility.talkback.volume.VolumeFeedback;
import com.google.android.accessibility.talkback.recognition.LiveRecognition;
import com.google.android.accessibility.talkback.scripting.ScriptReadingControl;
import com.google.android.accessibility.talkback.scripting.Scripts;
import com.google.android.accessibility.talkback.keyboard.BrowseModeApps;
import com.google.android.accessibility.talkback.selector.SelectorController.Setting.DescriptionAndHint;
import com.google.android.accessibility.talkback.speech.VoiceProfileNames;
import com.google.android.accessibility.talkback.translation.TranslationSettings;
import com.google.android.accessibility.talkback.utils.ClipboardUtils;
import com.google.android.accessibility.talkback.utils.VerbosityPreferences;
import com.google.android.accessibility.utils.AccessibilityNodeInfoUtils;
import com.google.android.accessibility.utils.FeatureSupport;
import com.google.android.accessibility.utils.FormFactorUtils;
import com.google.android.accessibility.utils.MessengerAccessibilityHelper;
import com.google.android.accessibility.utils.Performance.EventId;
import com.google.android.accessibility.utils.Role;
import com.google.android.accessibility.utils.SharedPreferencesUtils;
import com.google.android.accessibility.utils.ValueSteps;
import com.google.android.accessibility.utils.WebInterfaceUtils;
import com.google.android.accessibility.utils.input.CursorGranularity;
import com.google.android.accessibility.utils.input.TextEventFilter.TypingInput;
import com.google.android.accessibility.utils.monitor.CollectionState;
import com.google.android.accessibility.utils.monitor.ScreenMonitor;
import com.google.android.accessibility.utils.output.FailoverTextToSpeech;
import com.google.android.accessibility.utils.output.FeedbackItem;
import com.google.android.accessibility.utils.output.SpeechController;
import com.google.android.accessibility.utils.output.SpeechController.SpeakOptions;
import com.google.android.accessibility.utils.output.VoiceProfiles;
import com.google.android.libraries.accessibility.utils.log.LogUtils;
import com.google.common.base.Ascii;
import com.google.common.collect.ImmutableList;
import com.google.common.collect.ImmutableMap;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.checkerframework.checker.nullness.qual.Nullable;

/** Class to handle changes to selector and calls from {@link GestureController}. */
public class SelectorController implements UserInputEventListener {

  /** The type of granularity. */
  @IntDef({GRANULARITY_FOR_ALL_NODE, GRANULARITY_FOR_NATIVE_NODE})
  public @interface GranularityType {}

  private static final String TAG = "SelectorController";
  private static final int GRANULARITY_FOR_ALL_NODE = 0;
  @VisibleForTesting static final int GRANULARITY_FOR_NATIVE_NODE = 1;

  /** The current action id selected for the actions setting. */
  private ContextMenuItemId currentActionId;

  private boolean hasRequestServiceHandlesDoubleTap = false;
  // To reduce the frequency of currentSetting update, we don't update the setting while the touch
  // interaction's ongoing. This flag records the touch interaction start/end, respectively. So that
  // the currentSetting will only happen when touch event's ended.
  private boolean touchActive = false;

  /**
   * Whether a reading control is being changed by a next or previous value command, which runs
   * without selecting the control, so its gestures don't apply to the hint.
   */
  private boolean adjustingByCommand;
  // Accompanying the 'touchActive' flag, this variable avoids the reassign of the same node.
  private AccessibilityNodeInfo lastFocusedNode = null;

  private static final long SWITCH_AFTER_TOUCH_MS = 200;
  private static final long MESSENGER_REPLY_RECOVERY_WINDOW_MS = 1400L;
  private static final long MESSENGER_REPLY_RECOVERY_DELAY_MS = 100L;
  private final Runnable switchAfterTouch = this::applyPendingSwitch;
  private final Runnable restoreMessengerReplyFocus = this::restoreMessengerReplyFocus;
  private long messengerReplyEditorFocusedAt = -1L;
  private int messengerReplyEditorWindowId = -1;
  private @Nullable AccessibilityNodeInfo pendingMessengerReplyPlaceholder;
  private AccessibilityNodeInfo classifyingNode = null;
  private final Runnable switchAfterClassifying = this::switchAfterClassifying;

  /** Audial feedback announce types. */
  public enum AnnounceType {
    SILENCE,
    DESCRIPTION,
    DESCRIPTION_AND_HINT,
  }

  /** Selector settings. */
  public enum Setting {
    SPEECH_RATE(
        R.string.pref_selector_speech_rate_key,
        R.string.selector_speech_rate,
        R.bool.pref_selector_speech_rate_default),
    LANGUAGE(
        R.string.pref_selector_language_key,
        R.string.selector_language,
        R.bool.pref_selector_language_default),
    VERBOSITY(
        R.string.pref_selector_verbosity_key,
        R.string.selector_verbosity,
        R.bool.pref_selector_verbosity_default),
    PUNCTUATION(
        R.string.pref_selector_punctuation_key,
        R.string.selector_punctuation,
        R.bool.pref_selector_punctuation_default),
    EMOJI(
        R.string.pref_selector_emoji_key,
        R.string.selector_emoji,
        R.bool.pref_selector_emoji_default),
    KEYBOARD_ECHO_ON_SCREEN(
        R.string.pref_selector_keyboard_echo_on_screen_key,
        R.string.selector_keyboard_echo_on_screen,
        R.bool.pref_selector_keyboard_echo_default),
    KEYBOARD_ECHO_PHYSICAL(
        R.string.pref_selector_keyboard_echo_physical_key,
        R.string.selector_keyboard_echo_physical,
        R.bool.pref_selector_keyboard_echo_default),
    GRANULARITY(
        R.string.pref_selector_granularity_key,
        R.string.selector_granularity,
        R.bool.pref_selector_granularity_default),
    HIDE_SCREEN(
        R.string.pref_selector_hide_screen_key,
        R.string.selector_hide_screen,
        R.bool.pref_selector_hide_screen_default),
    AUDIO_FOCUS(
        R.string.pref_selector_audio_focus_key,
        R.string.selector_audio_focus,
        R.bool.pref_selector_audio_focus_default),
    SCROLLING_SEQUENTIAL(
        R.string.pref_selector_scroll_seq_key,
        R.string.selector_scroll_seq,
        R.bool.pref_selector_scroll_seq_default),
    CHANGE_ACCESSIBILITY_VOLUME(
        R.string.pref_selector_change_a11y_volume_key,
        R.string.selector_a11y_volume_change,
        R.bool.pref_selector_a11y_volume_default),
    MEDIA_VOLUME(
        R.string.pref_selector_media_volume_key,
        R.string.selector_media_volume,
        R.bool.pref_selector_stream_volume_default),
    CALL_VOLUME(
        R.string.pref_selector_call_volume_key,
        R.string.selector_call_volume,
        R.bool.pref_selector_stream_volume_default),
    RING_VOLUME(
        R.string.pref_selector_ring_volume_key,
        R.string.selector_ring_volume,
        R.bool.pref_selector_stream_volume_default),
    NOTIFICATION_VOLUME(
        R.string.pref_selector_notification_volume_key,
        R.string.selector_notification_volume,
        R.bool.pref_selector_stream_volume_default),
    ALARM_VOLUME(
        R.string.pref_selector_alarm_volume_key,
        R.string.selector_alarm_volume,
        R.bool.pref_selector_stream_volume_default),
    SOUND_MODE(
        R.string.pref_selector_sound_mode_key,
        R.string.selector_sound_mode,
        R.bool.pref_selector_sound_mode_default),
    AUTO_TRANSLATION(
        R.string.pref_selector_auto_translation_key,
        R.string.selector_auto_translation,
        R.bool.pref_selector_auto_translation_default),
    CHANGE_BRIGHTNESS(
        R.string.pref_selector_change_brightness_key,
        R.string.selector_brightness_change,
        R.bool.pref_selector_brightness_default),
    CHANGE_LIFT_TO_ACTIVATE(
        R.string.pref_selector_change_lift_to_activate_key,
        R.string.selector_lift_to_activate_change,
        R.bool.pref_selector_lift_to_activate_default),
    WRAP_AROUND(
        R.string.pref_selector_wrap_around_key,
        R.string.selector_wrap_around,
        R.bool.pref_selector_wrap_around_default),
    LIVE_RECOGNITION(
        R.string.pref_selector_live_recognition_key,
        R.string.selector_live_recognition,
        R.bool.pref_selector_live_recognition_default),
    ACTIONS(
        R.string.pref_selector_actions_key,
        R.string.selector_actions,
        R.bool.pref_selector_actions_default),
    COPY_MODE(
        R.string.pref_selector_copy_mode_key,
        R.string.selector_copy_mode_value,
        R.bool.pref_selector_copy_mode_default),
    REPEAT_AND_TRANSLATE(
        R.string.pref_selector_repeat_translate_key,
        R.string.selector_repeat_translate,
        R.bool.pref_selector_repeat_translate_default),
    GRANULARITY_HEADINGS(
        R.string.pref_selector_granularity_headings_key,
        R.string.selector_granularity_headings,
        R.bool.pref_selector_granularity_headings_default),
    GRANULARITY_WORDS(
        R.string.pref_selector_granularity_words_key,
        R.string.selector_granularity_words,
        R.bool.pref_selector_granularity_words_default),
    GRANULARITY_PARAGRAPHS(
        R.string.pref_selector_granularity_paragraphs_key,
        R.string.selector_granularity_paragraphs,
        R.bool.pref_selector_granularity_paragraphs_default),
    GRANULARITY_CHARACTERS(
        R.string.pref_selector_granularity_characters_key,
        R.string.selector_granularity_characters,
        R.bool.pref_selector_granularity_characters_default),
    GRANULARITY_LINES(
        R.string.pref_selector_granularity_lines_key,
        R.string.selector_granularity_lines,
        R.bool.pref_selector_granularity_lines_default),
    GRANULARITY_LINKS(
        R.string.pref_selector_granularity_links_key,
        R.string.selector_granularity_links,
        R.bool.pref_selector_granularity_links_default),
    GRANULARITY_CONTROLS(
        R.string.pref_selector_granularity_controls_key,
        R.string.selector_granularity_controls,
        R.bool.pref_selector_granularity_controls_default),
    GRANULARITY_ROW_COLUMN(
        R.string.pref_selector_granularity_row_column_key,
        R.string.selector_granularity_row_column,
        R.bool.pref_selector_granularity_row_column_default),
    GRANULARITY_ROW(
        R.string.pref_selector_granularity_row_key,
        R.string.selector_granularity_row,
        R.bool.pref_selector_granularity_row_default),
    GRANULARITY_COLUMN(
        R.string.pref_selector_granularity_column_key,
        R.string.selector_granularity_column,
        R.bool.pref_selector_granularity_column_default),
    GRANULARITY_WEB_LANDMARKS(
        R.string.pref_selector_granularity_landmarks_key,
        R.string.selector_granularity_landmarks,
        R.bool.pref_selector_granularity_landmarks_default),
    GRANULARITY_WEB_BUTTONS(
        R.string.pref_selector_granularity_buttons_key,
        R.string.selector_granularity_buttons,
        R.bool.pref_selector_granularity_buttons_default),
    GRANULARITY_WEB_CHECKBOXES(
        R.string.pref_selector_granularity_checkboxes_key,
        R.string.selector_granularity_checkboxes,
        R.bool.pref_selector_granularity_checkboxes_default),
    GRANULARITY_WEB_EDITFIELDS(
        R.string.pref_selector_granularity_editfields_key,
        R.string.selector_granularity_editfields,
        R.bool.pref_selector_granularity_editfields_default),
    GRANULARITY_WEB_FOCUSABLES(
        R.string.pref_selector_granularity_focusables_key,
        R.string.selector_granularity_focusables,
        R.bool.pref_selector_granularity_focusables_default),
    GRANULARITY_WEB_H1(
        R.string.pref_selector_granularity_h1_key,
        R.string.selector_granularity_h1,
        R.bool.pref_selector_granularity_h1_default),
    GRANULARITY_WEB_H2(
        R.string.pref_selector_granularity_h2_key,
        R.string.selector_granularity_h2,
        R.bool.pref_selector_granularity_h2_default),
    GRANULARITY_WEB_H3(
        R.string.pref_selector_granularity_h3_key,
        R.string.selector_granularity_h3,
        R.bool.pref_selector_granularity_h3_default),
    GRANULARITY_WEB_H4(
        R.string.pref_selector_granularity_h4_key,
        R.string.selector_granularity_h4,
        R.bool.pref_selector_granularity_h4_default),
    GRANULARITY_WEB_H5(
        R.string.pref_selector_granularity_h5_key,
        R.string.selector_granularity_h5,
        R.bool.pref_selector_granularity_h5_default),
    GRANULARITY_WEB_H6(
        R.string.pref_selector_granularity_h6_key,
        R.string.selector_granularity_h6,
        R.bool.pref_selector_granularity_h6_default),
    GRANULARITY_WEB_GRAPHICS(
        R.string.pref_selector_granularity_graphics_key,
        R.string.selector_granularity_graphics,
        R.bool.pref_selector_granularity_graphics_default),
    GRANULARITY_WEB_LISTS(
        R.string.pref_selector_granularity_lists_key,
        R.string.selector_granularity_lists,
        R.bool.pref_selector_granularity_lists_default),
    GRANULARITY_WEB_LISTITEMS(
        R.string.pref_selector_granularity_listitems_key,
        R.string.selector_granularity_listitems,
        R.bool.pref_selector_granularity_listitems_default),
    GRANULARITY_WEB_TABLES(
        R.string.pref_selector_granularity_tables_key,
        R.string.selector_granularity_tables,
        R.bool.pref_selector_granularity_tables_default),
    GRANULARITY_WEB_COMBOBOXES(
        R.string.pref_selector_granularity_comboboxes_key,
        R.string.selector_granularity_comboboxes,
        R.bool.pref_selector_granularity_comboboxes_default),
    GRANULARITY_WEB_VISITED_LINKS(
        R.string.pref_selector_granularity_visited_links_key,
        R.string.selector_granularity_visited_links,
        R.bool.pref_selector_granularity_visited_links_default),
    GRANULARITY_WEB_UNVISITED_LINKS(
        R.string.pref_selector_granularity_unvisited_links_key,
        R.string.selector_granularity_unvisited_links,
        R.bool.pref_selector_granularity_unvisited_links_default),
    GRANULARITY_WEB_RADIOS(
        R.string.pref_selector_granularity_radios_key,
        R.string.selector_granularity_radios,
        R.bool.pref_selector_granularity_radios_default),
    GRANULARITY_WINDOWS(
        R.string.pref_selector_granularity_windows_key,
        R.string.selector_granularity_windows,
        R.bool.pref_selector_granularity_windows_default),
    GRANULARITY_CONTAINERS(
        R.string.pref_selector_granularity_containers_key,
        R.string.selector_granularity_containers,
        R.bool.pref_selector_granularity_containers_default),
    GRANULARITY_SEARCH(
        R.string.pref_selector_granularity_search_key,
        R.string.selector_granularity_search,
        R.bool.pref_selector_granularity_search_default),
    GRANULARITY_DEFAULT(
        R.string.pref_selector_granularity_key,
        R.string.granularity_default,
        R.bool.pref_show_navigation_menu_granularity_default),
    ADJUSTABLE_WIDGET(
        R.string.pref_selector_special_widget_key,
        R.string.selector_special_widget,
        R.bool.pref_selector_special_widget_default),
    GRANULARITY_TYPO(
        R.string.pref_selector_granularity_typo_key,
        R.string.selector_granularity_typo,
        R.bool.pref_selector_granularity_typo_default),
    CLIPBOARD_HISTORY(
        R.string.pref_selector_clipboard_history_key,
        R.string.selector_clipboard_history,
        R.bool.pref_selector_clipboard_history_default),
    CONTROL_TELLING_TIME(
        R.string.pref_selector_control_telling_time,
        R.string.selector_control_telling_time,
        R.bool.pref_selector_control_telling_time_default),
    FORMATTING(
        R.string.pref_selector_text_formatting_inline_key,
        R.string.title_switch_text_formatting,
        R.bool.pref_selector_text_formatting_inline_default),
    SWITCH_TTS_ENGINE(
        R.string.pref_selector_switch_tts_engine_key,
        R.string.selector_switch_tts_engine,
        R.bool.pref_selector_switch_tts_engine_default),
    VERTICAL_NAVIGATION(
        R.string.pref_selector_vertical_navigation_key,
        R.string.selector_vertical_navigation,
        R.bool.pref_selector_vertical_navigation_default),
    SPEECH_VOLUME(
        R.string.pref_selector_speech_volume_key,
        R.string.selector_speech_volume,
        R.bool.pref_selector_speech_volume_default),
    SPEECH_STREAM(
        R.string.pref_selector_speech_stream_key,
        R.string.selector_speech_stream,
        R.bool.pref_selector_speech_stream_default),
    SWITCH_VOICE_PROFILE(
        R.string.pref_selector_voice_profile_key,
        R.string.selector_voice_profile,
        R.bool.pref_selector_voice_profile_default),
    GESTURE_PROFILE(
        R.string.pref_selector_gesture_profile_key,
        R.string.selector_gesture_profile,
        R.bool.pref_selector_gesture_profile_default),
    SMART_CONTEXT_GESTURES(
        R.string.pref_selector_smart_context_key,
        R.string.smart_context_selector_value,
        R.bool.pref_selector_smart_context_default);

    /** The preference key of the filter in the selector settings page. */
    final int prefKeyResId;

    /**
     * When the user select the setting, the value will be saved in the current setting preference.
     */
    final int prefValueResId;

    /** The setting is on or off in default. */
    final int defaultValueResId;

    /** Constructor of a new Setting with the specific preference key and value. */
    Setting(int prefKeyResId, int prefValueResId, int defaultValueResId) {
      this.prefKeyResId = prefKeyResId;
      this.prefValueResId = prefValueResId;
      this.defaultValueResId = defaultValueResId;
    }

    /** Returns a Setting associated with the given preference value. */
    private record PrefValueMatch(String value, android.os.LocaleList locales, @Nullable Setting setting) {}

    private static volatile @Nullable PrefValueMatch lastPrefValueMatch;

    public static @Nullable Setting getSettingFromPrefValue(Context context, String prefValue) {
      android.os.LocaleList locales = context.getResources().getConfiguration().getLocales();
      PrefValueMatch cached = lastPrefValueMatch;
      if (cached != null && TextUtils.equals(cached.value(), prefValue)
          && cached.locales().equals(locales)) return cached.setting();
      for (Setting setting : values()) {
        if (TextUtils.equals(context.getString(setting.prefValueResId), prefValue)) {
          lastPrefValueMatch = new PrefValueMatch(prefValue, locales, setting);
          return setting;
        }
      }
      lastPrefValueMatch = new PrefValueMatch(prefValue, locales, null);
      return null;
    }

    /** Class wraps the {@link Setting} description and hint. */
    public static class DescriptionAndHint {
      public final String description;
      public final String hint;

      public DescriptionAndHint(String description, String hint) {
        this.description = description;
        this.hint = hint;
      }
    }
  }

  /** Granularities are provided by the selector. */
  public enum Granularity {
    HEADINGS(Setting.GRANULARITY_HEADINGS, CursorGranularity.HEADING, GRANULARITY_FOR_ALL_NODE),
    WORDS(Setting.GRANULARITY_WORDS, CursorGranularity.WORD, GRANULARITY_FOR_ALL_NODE),
    PARAGRAPHS(
        Setting.GRANULARITY_PARAGRAPHS, CursorGranularity.PARAGRAPH, GRANULARITY_FOR_ALL_NODE),
    CHARACTERS(
        Setting.GRANULARITY_CHARACTERS, CursorGranularity.CHARACTER, GRANULARITY_FOR_ALL_NODE),
    LINES(Setting.GRANULARITY_LINES, CursorGranularity.LINE, GRANULARITY_FOR_ALL_NODE),
    LINKS(Setting.GRANULARITY_LINKS, CursorGranularity.LINK, GRANULARITY_FOR_ALL_NODE),
    CONTROLS(Setting.GRANULARITY_CONTROLS, CursorGranularity.CONTROL, GRANULARITY_FOR_ALL_NODE),
    ROW_COLUMN(
        Setting.GRANULARITY_ROW_COLUMN, CursorGranularity.ROW_COLUMN, GRANULARITY_FOR_ALL_NODE),
    ROW(Setting.GRANULARITY_ROW, CursorGranularity.ROW, GRANULARITY_FOR_ALL_NODE),
    COLUMN(Setting.GRANULARITY_COLUMN, CursorGranularity.COLUMN, GRANULARITY_FOR_ALL_NODE),
    WINDOWS(GRANULARITY_WINDOWS, CursorGranularity.WINDOWS, GRANULARITY_FOR_ALL_NODE),
    CONTAINERS(
        Setting.GRANULARITY_CONTAINERS, CursorGranularity.CONTAINER, GRANULARITY_FOR_ALL_NODE),
    SEARCH(Setting.GRANULARITY_SEARCH, CursorGranularity.SEARCH, GRANULARITY_FOR_ALL_NODE),
    DEFAULT(Setting.GRANULARITY_DEFAULT, CursorGranularity.DEFAULT, GRANULARITY_FOR_ALL_NODE),

    // For WebView.
    WEB_LANDMARKS(
        Setting.GRANULARITY_WEB_LANDMARKS,
        CursorGranularity.WEB_LANDMARK,
        GRANULARITY_FOR_ALL_NODE),
    WEB_BUTTONS(
        Setting.GRANULARITY_WEB_BUTTONS, CursorGranularity.WEB_BUTTON, GRANULARITY_FOR_ALL_NODE),
    WEB_CHECKBOXES(
        Setting.GRANULARITY_WEB_CHECKBOXES,
        CursorGranularity.WEB_CHECKBOX,
        GRANULARITY_FOR_ALL_NODE),
    WEB_EDITFIELDS(
        Setting.GRANULARITY_WEB_EDITFIELDS,
        CursorGranularity.WEB_EDITFIELD,
        GRANULARITY_FOR_ALL_NODE),
    WEB_FOCUSABLES(
        Setting.GRANULARITY_WEB_FOCUSABLES,
        CursorGranularity.WEB_FOCUSABLE,
        GRANULARITY_FOR_ALL_NODE),
    WEB_H1(Setting.GRANULARITY_WEB_H1, CursorGranularity.WEB_H1, GRANULARITY_FOR_ALL_NODE),
    WEB_H2(Setting.GRANULARITY_WEB_H2, CursorGranularity.WEB_H2, GRANULARITY_FOR_ALL_NODE),
    WEB_H3(Setting.GRANULARITY_WEB_H3, CursorGranularity.WEB_H3, GRANULARITY_FOR_ALL_NODE),
    WEB_H4(Setting.GRANULARITY_WEB_H4, CursorGranularity.WEB_H4, GRANULARITY_FOR_ALL_NODE),
    WEB_H5(Setting.GRANULARITY_WEB_H5, CursorGranularity.WEB_H5, GRANULARITY_FOR_ALL_NODE),
    WEB_H6(Setting.GRANULARITY_WEB_H6, CursorGranularity.WEB_H6, GRANULARITY_FOR_ALL_NODE),
    WEB_GRAPHICS(
        Setting.GRANULARITY_WEB_GRAPHICS, CursorGranularity.WEB_GRAPHIC, GRANULARITY_FOR_ALL_NODE),
    WEB_LISTS(Setting.GRANULARITY_WEB_LISTS, CursorGranularity.WEB_LIST, GRANULARITY_FOR_ALL_NODE),
    WEB_LISTITEMS(
        Setting.GRANULARITY_WEB_LISTITEMS,
        CursorGranularity.WEB_LISTITEM,
        GRANULARITY_FOR_ALL_NODE),
    WEB_TABLES(
        Setting.GRANULARITY_WEB_TABLES, CursorGranularity.WEB_TABLE, GRANULARITY_FOR_ALL_NODE),
    WEB_COMBOBOXES(
        Setting.GRANULARITY_WEB_COMBOBOXES,
        CursorGranularity.WEB_COMBOBOX,
        GRANULARITY_FOR_ALL_NODE),
    WEB_VISITED_LINKS(
        Setting.GRANULARITY_WEB_VISITED_LINKS,
        CursorGranularity.WEB_VISITED_LINK,
        GRANULARITY_FOR_ALL_NODE),
    WEB_UNVISITED_LINKS(
        Setting.GRANULARITY_WEB_UNVISITED_LINKS,
        CursorGranularity.WEB_UNVISITED_LINK,
        GRANULARITY_FOR_ALL_NODE),
    WEB_RADIOS(
        Setting.GRANULARITY_WEB_RADIOS, CursorGranularity.WEB_RADIO, GRANULARITY_FOR_ALL_NODE);

    final Setting setting;
    final CursorGranularity cursorGranularity;
    @GranularityType final int granularityType;

    Granularity(
        Setting setting,
        CursorGranularity cursorGranularity,
        @GranularityType int granularityType) {
      this.setting = setting;
      this.cursorGranularity = cursorGranularity;
      this.granularityType = granularityType;
    }

    /**
     * Returns a list of Granularity associated with the given Setting.
     *
     * <p>Related Granularity can have more than one because different Granularity can connect to
     * the same Setting. For example, the Setting of Granularity.HEADINGS and
     * Granularity.WEB_HEADINGS are the same (Setting.GRANULARITY_HEADINGS).
     */
    public static List<Granularity> getFromSetting(Setting setting) {
      List<Granularity> granularities = new ArrayList<>();
      for (Granularity granularity : values()) {
        if (granularity.setting.prefKeyResId == setting.prefKeyResId) {
          granularities.add(granularity);
        }
      }
      return granularities;
    }

    /** Returns a Granularity, which is the supported granularity of the focused node. */
    public static @Nullable Granularity getSupportedGranularity(
        ActorState actorState, Setting setting) {
      List<Granularity> granularities = Granularity.getFromSetting(setting);
      if (granularities.size() == 1) {
        return granularities.get(0);
      }

      for (Granularity granularity : granularities) {
        if (isValid(granularity, actorState)) {
          return granularity;
        }
      }

      return null;
    }

    /** Returns a Setting, which is for setting the given CursorGranularity. */
    public static @Nullable Setting getSettingFromCursorGranularity(
        CursorGranularity cursorGranularity) {
      for (Granularity granularity : values()) {
        if (granularity.cursorGranularity == cursorGranularity) {
          return granularity.setting;
        }
      }
      return null;
    }

    static boolean isValid(Granularity granularity, ActorState actorState) {
      if (granularity.granularityType == GRANULARITY_FOR_ALL_NODE) {
        return true;
      }

      boolean isWebContent = actorState.getDirectionNavigation().hasNavigableWebContent();
      return granularity.granularityType == GRANULARITY_FOR_NATIVE_NODE && !isWebContent;
    }
  }

  private final Context context;
  private final AccessibilityFocusMonitor accessibilityFocusMonitor;
  private final Pipeline.FeedbackReturner pipeline;
  private final VerticalNavigator verticalNavigator;
  private final @Nullable PageScroller pageScroller;
  private final ActorState actorState;
  private final NodeMenuRuleCreator nodeMenuCreator;
  private final TalkBackAnalytics analytics;
  private final SharedPreferences prefs;
  private final GestureShortcutMapping gestureMapping;
  @NonNull private final Compositor.TextComposer compositor;

  /**
   * Keeps gestures to announce the usage hint for how to adjust selected setting (change quick menu
   * item action).
   */
  private @Nullable String cachedAdjustSelectedSettingGestureNames;

  // Flattening granularities into the quick menu for all devices from TalkBack 9.1.
  // This index of GRANULARITY_XXX is used in granularity voice command array.
  public static final ImmutableList<Setting> SELECTOR_SETTINGS =
      ImmutableList.of(
          Setting.CLIPBOARD_HISTORY,
          Setting.SMART_CONTEXT_GESTURES,
          Setting.ACTIONS,
          Setting.COPY_MODE,
          Setting.REPEAT_AND_TRANSLATE,
          // Puts table navigation granularities on top of the selector.
          Setting.GRANULARITY_ROW_COLUMN,
          Setting.GRANULARITY_ROW,
          Setting.GRANULARITY_COLUMN,
          Setting.GRANULARITY_CHARACTERS,
          Setting.GRANULARITY_WORDS,
          Setting.GRANULARITY_LINES,
          Setting.GRANULARITY_PARAGRAPHS,
          Setting.GRANULARITY_HEADINGS,
          Setting.GRANULARITY_CONTROLS,
          Setting.GRANULARITY_LINKS,
          Setting.GRANULARITY_WEB_LANDMARKS,
          Setting.GRANULARITY_WEB_BUTTONS,
          Setting.GRANULARITY_WEB_EDITFIELDS,
          Setting.GRANULARITY_WEB_LISTITEMS,
          Setting.GRANULARITY_WEB_TABLES,
          Setting.GRANULARITY_WINDOWS,
          Setting.GRANULARITY_CONTAINERS,
          Setting.GRANULARITY_SEARCH,
          Setting.GRANULARITY_DEFAULT,
          Setting.VERTICAL_NAVIGATION,
          // TODO Supports special content.
          Setting.SPEECH_RATE,
          Setting.VERBOSITY,
          Setting.PUNCTUATION,
          Setting.EMOJI,
          Setting.KEYBOARD_ECHO_ON_SCREEN,
          Setting.KEYBOARD_ECHO_PHYSICAL,
          Setting.LANGUAGE,
          // TODO Supports sound feedback and vibration feedback.
          Setting.LIVE_RECOGNITION,
          Setting.HIDE_SCREEN,
          Setting.AUDIO_FOCUS,
          Setting.SCROLLING_SEQUENTIAL,
          Setting.CHANGE_ACCESSIBILITY_VOLUME,
          Setting.MEDIA_VOLUME,
          Setting.CALL_VOLUME,
          Setting.RING_VOLUME,
          Setting.NOTIFICATION_VOLUME,
          Setting.ALARM_VOLUME,
          Setting.SOUND_MODE,
          Setting.AUTO_TRANSLATION,
          Setting.CHANGE_LIFT_TO_ACTIVATE,
          Setting.WRAP_AROUND,
          Setting.ADJUSTABLE_WIDGET,
          Setting.CONTROL_TELLING_TIME,
          Setting.SWITCH_TTS_ENGINE,
          Setting.SPEECH_STREAM,
          Setting.SPEECH_VOLUME,
          Setting.SWITCH_VOICE_PROFILE,
          Setting.GESTURE_PROFILE);

  /** Lists all {@link Setting} that should be hidden for users. */
  private final ImmutableList<Setting> hiddenSettings;

  /** Lists all {@link ContextualSetting} that should be supported. */
  private final ImmutableList<ContextualSetting> contextualSettings;

  private final RowColumnGranularity rowColumnGranularity;

  // The Clipboard history reading control, in edit boxes.
  private final ClipboardHistorySetting clipboardHistorySetting;

  /** Selector event notifier. */
  private final SelectorEventNotifier selectorEventNotifier;

  private final OnSharedPreferenceChangeListener sharedPreferenceChangeListener;

  private Setting settingToRestore;
  private boolean actionsSettingActivatedForEditText;
  private boolean smartContextAutomaticallySelected;
  private boolean smartContextSuspendedByElementSetting;
  private @Nullable Setting lastUserReadingControl;
  private String suppressedSmartContextPackage = "";
  private int suppressedSmartContextWindowId = -1;

  public interface CommandPerformer {
    void perform(String action, EventId eventId);
  }

  private @Nullable String scriptControlKey;
  private @Nullable String customControlId;
  private @Nullable CommandPerformer commandPerformer;

  public void setCommandPerformer(@Nullable CommandPerformer performer) {
    this.commandPerformer = performer;
  }
  // Whether double-tap toggles the chosen live recognition mode.
  private boolean liveRecognitionArmed;

  // Whether double-tap pastes the clipboard history text said last.
  private boolean clipboardHistoryArmed;

  private final VolumeMonitor volumeMonitor;

  /**
   * Interface for contextual settings, the selector will automatically select the setting if {@link
   * #shouldActivateSetting(Context, AccessibilityNodeInfoCompat)} return true.
   */
  interface ContextualSetting {
    /** Returns the dependent item in {@link Setting}. */
    Setting getSetting();

    /** Returns whether the {@link AccessibilityNodeInfoCompat} support the setting. */
    boolean isNodeSupportSetting(Context context, AccessibilityNodeInfoCompat node);

    /** Returns whether the setting should be activated automatically. */
    default boolean shouldActivateSetting(Context context, AccessibilityNodeInfoCompat node) {
      return isNodeSupportSetting(context, node);
    }
  }

  /** Notifier notifies {@link SelectorController} events. */
  public interface SelectorEventNotifier {
    /**
     * Callbacks when the reading control such as speech rate, word, line, character change is
     * announced.
     */
    void onSelectorSettingAnnounced(CharSequence message);

    /** Callbacks when the granularity such as word, line, paragraph is adjusted. */
    void onSelectorGranularityAdjusted();
  }

  public SelectorController(
      @NonNull Context context,
      @NonNull Pipeline.FeedbackReturner pipeline,
      @NonNull ActorState actorState,
      @NonNull AccessibilityFocusMonitor accessibilityFocusMonitor,
      @NonNull NodeMenuRuleCreator nodeMenuCreator,
      @NonNull TalkBackAnalytics analytics,
      @NonNull GestureShortcutMapping gestureMapping,
      @NonNull Compositor.TextComposer compositor,
      @NonNull SelectorEventNotifier selectorEventNotifier,
      VolumeMonitor volumeMonitor,
      CollectionState collectionState) {
    this.context = context;
    prefs = SharedPreferencesUtils.getSharedPreferences(context);
    readingMemory = new ReadingControlMemory(prefs);
    readingWindows.register(context);
    sharedPreferenceChangeListener =
        (prefs, key) -> {
          cachedAdjustSelectedSettingGestureNames = null;
          if (!updatingSelector
              && TextUtils.equals(key, context.getString(R.string.pref_current_selector_setting_key))) {
            rememberMenuSelection();
          }
          if (TextUtils.equals(key, NavigationMode.PREF_KEY)
              || TextUtils.equals(key, BrowseModeApps.PREF_MODE)) {
            handler.removeCallbacks(switchAfterTouch);
            lastFocusedNode = null;
            modeTwoActions.clear();
            readingMemory.invalidate();
            if (TextUtils.equals(key, NavigationMode.PREF_KEY)
                && NavigationMode.isModeTwo(context)) {
              String defaultItemId =
                  SelectorGroupManager.itemId(context, Setting.GRANULARITY_DEFAULT);
              String defaultGroupId =
                  SelectorGroupManager.isSupported()
                      ? SelectorGroupManager.enabledGroupContaining(context, defaultItemId)
                      : "";
              saveReadingMemory(defaultGroupId == null ? "" : defaultGroupId, defaultItemId);
            }
            syncReadingControlForAppTransition(accessibilityFocusMonitor.getAccessibilityFocus(false));
          }
          if (TextUtils.equals(key, context.getString(R.string.pref_selector_smart_context_key))
              && !prefs.getBoolean(key, false)) {
            smartContextAutomaticallySelected = false;
            smartContextSuspendedByElementSetting = false;
            settingToRestore = null;
            leaveDisabledSmartContext();
          }
          if (TextUtils.equals(key, GestureProfiles.KEY)) {
            GestureProfiles.load(prefs);
            SelectorGroupManager.appendGestureProfileControl(context, prefs);
          }
          if (SelectorGroupManager.isSupported()
              && (TextUtils.equals(key, context.getString(SelectorGroupManager.GROUPS_KEY_RES))
                  || TextUtils.equals(
                      key, context.getString(SelectorGroupManager.CURRENT_GROUP_KEY_RES)))) {
            ensureCurrentGroupSelection();
          }
        };
    this.pipeline = pipeline;
    this.actorState = actorState;
    this.accessibilityFocusMonitor = accessibilityFocusMonitor;
    verticalNavigator = new VerticalNavigator(pipeline, accessibilityFocusMonitor, context.getPackageName());
    pageScroller =
        context instanceof AccessibilityService accessibilityService
            ? new PageScroller(accessibilityService, pipeline, accessibilityFocusMonitor)
            : null;
    this.nodeMenuCreator = nodeMenuCreator;
    this.analytics = analytics;
    this.gestureMapping = gestureMapping;
    this.compositor = compositor;
    this.selectorEventNotifier = selectorEventNotifier;
    this.volumeMonitor = volumeMonitor;

    // Initialize hidden Setting List. (no Setting should be hidden by v13.1).
    ImmutableList.Builder<Setting> hiddenSettingsBuilder = ImmutableList.builder();
    // Legacy TalkBack typo granularity removed; spell checking is handled by Vietnamese IME.
    hiddenSettingsBuilder.add(GRANULARITY_TYPO);
    if (FormFactorUtils.isAndroidWear()) {
      hiddenSettingsBuilder.add(Setting.KEYBOARD_ECHO_PHYSICAL);
    } else if (!FeatureSupport.doesServiceHandleDoubleTap()) {
      hiddenSettingsBuilder.add(ACTIONS);
      hiddenSettingsBuilder.add(Setting.LIVE_RECOGNITION);
      hiddenSettingsBuilder.add(Setting.CLIPBOARD_HISTORY);
    }
    // Hide SEARCH in selector.
    if (!FeatureFlagReader.enableScreenSearchNavigation(context)
        || FormFactorUtils.isAndroidWear()) {
      hiddenSettingsBuilder.add(GRANULARITY_SEARCH);
    }
    hiddenSettingsBuilder.add(FORMATTING);
    hiddenSettings = hiddenSettingsBuilder.build();

    // Initialize contextual Setting List by priority. The earlier the setting is added, the higher
    // the priority is.
    ImmutableList.Builder<ContextualSetting> contextualSettingsBuilder = ImmutableList.builder();
    rowColumnGranularity = new RowColumnGranularity(collectionState, actorState);
    contextualSettingsBuilder.add(rowColumnGranularity);
    contextualSettingsBuilder.add(new AdjustableWidgetSetting());
    contextualSettingsBuilder.add(new ActionsSetting(nodeMenuCreator, accessibilityFocusMonitor));
    contextualSettingsBuilder.add(new SmartContextSetting());
    clipboardHistorySetting = new ClipboardHistorySetting(accessibilityFocusMonitor);
    contextualSettingsBuilder.add(clipboardHistorySetting);
    contextualSettings = contextualSettingsBuilder.build();

    resetActionMenuToDefault();

    SelectorGroupManager.ensureInitialized(context);
    prefs.registerOnSharedPreferenceChangeListener(sharedPreferenceChangeListener);
    if (SelectorGroupManager.isSupported()) {
      ensureCurrentGroupSelection();
    }
    TextEntityMenu.setClassifiedListener(() -> handler.post(switchAfterClassifying));
  }

  /** Gets the Setting for by granularity resources ID. */
  public static @Nullable Setting getSettingByGranularityId(@IdRes int granularity) {
    if (granularity == R.string.granularity_character) {
      return Setting.GRANULARITY_CHARACTERS;
    } else if (granularity == R.string.granularity_word) {
      return Setting.GRANULARITY_WORDS;
    } else if (granularity == R.string.granularity_line) {
      return Setting.GRANULARITY_LINES;
    } else if (granularity == R.string.granularity_paragraph) {
      return Setting.GRANULARITY_PARAGRAPHS;
    } else if (granularity == R.string.granularity_native_heading) {
      return Setting.GRANULARITY_HEADINGS;
    } else if (granularity == R.string.granularity_native_control) {
      return Setting.GRANULARITY_CONTROLS;
    } else if (granularity == R.string.granularity_web_landmark) {
      return Setting.GRANULARITY_WEB_LANDMARKS;
    } else if (granularity == R.string.granularity_web_button) {
      return Setting.GRANULARITY_WEB_BUTTONS;
    } else if (granularity == R.string.granularity_web_checkbox) {
      return Setting.GRANULARITY_WEB_CHECKBOXES;
    } else if (granularity == R.string.granularity_web_editfield) {
      return Setting.GRANULARITY_WEB_EDITFIELDS;
    } else if (granularity == R.string.granularity_web_focusable) {
      return Setting.GRANULARITY_WEB_FOCUSABLES;
    } else if (granularity == R.string.granularity_web_h1) {
      return Setting.GRANULARITY_WEB_H1;
    } else if (granularity == R.string.granularity_web_h2) {
      return Setting.GRANULARITY_WEB_H2;
    } else if (granularity == R.string.granularity_web_h3) {
      return Setting.GRANULARITY_WEB_H3;
    } else if (granularity == R.string.granularity_web_h4) {
      return Setting.GRANULARITY_WEB_H4;
    } else if (granularity == R.string.granularity_web_h5) {
      return Setting.GRANULARITY_WEB_H5;
    } else if (granularity == R.string.granularity_web_h6) {
      return Setting.GRANULARITY_WEB_H6;
    } else if (granularity == R.string.granularity_web_graphic) {
      return Setting.GRANULARITY_WEB_GRAPHICS;
    } else if (granularity == R.string.granularity_web_list) {
      return Setting.GRANULARITY_WEB_LISTS;
    } else if (granularity == R.string.granularity_web_listitem) {
      return Setting.GRANULARITY_WEB_LISTITEMS;
    } else if (granularity == R.string.granularity_web_table) {
      return Setting.GRANULARITY_WEB_TABLES;
    } else if (granularity == R.string.granularity_web_combobox) {
      return Setting.GRANULARITY_WEB_COMBOBOXES;
    } else if (granularity == R.string.granularity_web_visited_link) {
      return Setting.GRANULARITY_WEB_VISITED_LINKS;
    } else if (granularity == R.string.granularity_web_unvisited_link) {
      return Setting.GRANULARITY_WEB_UNVISITED_LINKS;
    } else if (granularity == R.string.granularity_web_radio) {
      return Setting.GRANULARITY_WEB_RADIOS;
    } else if (granularity == R.string.granularity_window) {
      return Setting.GRANULARITY_WINDOWS;
    } else if (granularity == R.string.granularity_container) {
      return Setting.GRANULARITY_CONTAINERS;
    } else if (granularity == R.string.granularity_search) {
      return Setting.GRANULARITY_SEARCH;
    } else if (granularity == R.string.granularity_row_column) {
      return Setting.GRANULARITY_ROW_COLUMN;
    } else if (granularity == R.string.granularity_row) {
      return Setting.GRANULARITY_ROW;
    } else if (granularity == R.string.granularity_column) {
      return Setting.GRANULARITY_COLUMN;
    } else if (granularity == R.string.granularity_default) {
      return Setting.GRANULARITY_DEFAULT;
    }
    return null;
  }

  /** Gets the default Setting. */
  private static Setting getDefaultSetting(Context context) {
    if (SelectorGroupManager.isSupported()) {
      for (String item : SelectorGroupManager.currentGroupItems(context)) {
        Setting candidate = SelectorGroupManager.settingForItem(context, item);
        if (candidate != null && !(candidate == ACTIONS && NavigationMode.isModeTwo(context))) {
          return candidate;
        }
      }
    }
    return Setting.GRANULARITY_CHARACTERS;
  }

  /** Updates the current setting in preference. */
  private static void updateSettingPref(Context context, Setting newSetting) {
    SharedPreferencesUtils.getSharedPreferences(context)
        .edit()
        .putString(
            context.getString(R.string.pref_current_selector_setting_key),
            context.getString(newSetting.prefValueResId))
        .apply();
  }

  /**
   * Sets current setting preference according to the given CursorGranularity.
   *
   * <p>The granularity, which is selected from the talkback context menu, should sync to the
   * selector. It's happened only if the selected setting is a granularity.
   */
  public static void updateSettingPrefForGranularity(
      Context context, CursorGranularity cursorGranularity) {
    Setting setting = Granularity.getSettingFromCursorGranularity(cursorGranularity);
    if (setting != null) {
      switch (setting) {
        case GRANULARITY_HEADINGS,
            GRANULARITY_WORDS,
            GRANULARITY_PARAGRAPHS,
            GRANULARITY_CHARACTERS,
            GRANULARITY_LINES,
            GRANULARITY_LINKS,
            GRANULARITY_CONTROLS,
            GRANULARITY_WEB_LANDMARKS,
            GRANULARITY_WEB_BUTTONS,
            GRANULARITY_WEB_CHECKBOXES,
            GRANULARITY_WEB_EDITFIELDS,
            GRANULARITY_WEB_FOCUSABLES,
            GRANULARITY_WEB_H1,
            GRANULARITY_WEB_H2,
            GRANULARITY_WEB_H3,
            GRANULARITY_WEB_H4,
            GRANULARITY_WEB_H5,
            GRANULARITY_WEB_H6,
            GRANULARITY_WEB_GRAPHICS,
            GRANULARITY_WEB_LISTS,
            GRANULARITY_WEB_LISTITEMS,
            GRANULARITY_WEB_TABLES,
            GRANULARITY_WEB_COMBOBOXES,
            GRANULARITY_WEB_VISITED_LINKS,
            GRANULARITY_WEB_UNVISITED_LINKS,
            GRANULARITY_WEB_RADIOS,
            GRANULARITY_WINDOWS,
            GRANULARITY_CONTAINERS,
            GRANULARITY_SEARCH,
            GRANULARITY_ROW_COLUMN,
            GRANULARITY_ROW,
            GRANULARITY_COLUMN,
            GRANULARITY_DEFAULT -> {
          updateSettingPref(context, setting);
          return;
        }
        default -> {}
      }
    }
  }

  /** Returns the action description of the ACTIONS setting. */
  public String getSelectorActionSettingsDescription() {
    return context.getString(R.string.title_pref_selector_actions);
  }

  /** Retrieves the {@link Setting} action description and hint in a {@link DescriptionAndHint}. */
  private DescriptionAndHint getSettingActionDescriptionAndHint(Setting setting, EventId eventId) {
    String actionDescription = null;
    String hint = null;
    switch (setting) {
      case SPEECH_RATE -> {
        actionDescription = context.getString(R.string.title_pref_selector_speech_rate);
        hint = getAdjustSelectedSettingGestures();
      }
      case LANGUAGE -> {
        actionDescription = context.getString(R.string.spoken_language);
        hint = getAdjustSelectedSettingGestures();
      }
      case VERBOSITY -> {
        actionDescription = context.getString(R.string.title_pref_selector_verbosity);
        hint = getAdjustSelectedSettingGestures();
      }
      case PUNCTUATION -> {
        actionDescription = context.getString(R.string.title_pref_selector_punctuation);
        hint = getAdjustSelectedSettingGestures();
      }
      case EMOJI -> {
        actionDescription = context.getString(R.string.title_pref_emoji_speech);
        hint = getAdjustSelectedSettingGestures();
      }
      case KEYBOARD_ECHO_ON_SCREEN,
          KEYBOARD_ECHO_PHYSICAL -> {
        actionDescription =
            KeyboardEchoSettings.title(context.getResources(), keyboardEchoInput(setting));
        hint = getAdjustSelectedSettingGestures();
      }
      case FORMATTING -> {
        actionDescription = context.getString(R.string.title_switch_text_formatting);
        hint = getAdjustSelectedSettingGestures();
      }
      case HIDE_SCREEN -> {
        actionDescription = context.getString(R.string.shortcut_enable_dimming);
        hint = getAdjustSelectedSettingGestures();
      }
      case AUDIO_FOCUS -> {
        actionDescription = context.getString(R.string.title_pref_selector_audio_focus);
        hint = getAdjustSelectedSettingGestures();
      }
      case SCROLLING_SEQUENTIAL -> {
        actionDescription = context.getString(R.string.title_pref_support_scroll_seq);
        hint = getAdjustSelectedSettingGestures();
      }
      case CHANGE_ACCESSIBILITY_VOLUME -> {
        actionDescription = context.getString(R.string.title_pref_a11y_volume);
        hint = getAdjustSelectedSettingGestures();
      }
      case MEDIA_VOLUME, CALL_VOLUME, RING_VOLUME, NOTIFICATION_VOLUME, ALARM_VOLUME -> {
        StreamVolume volume = STREAM_VOLUMES.get(setting);
        actionDescription =
            context.getString(volume.titleResId)
                + ", "
                + StreamVolumeControl.percentText(context, volume.stream);
        hint = getAdjustSelectedSettingGestures();
      }
      case SOUND_MODE -> {
        actionDescription = context.getString(R.string.quick_settings_sound_mode);
        hint = getAdjustSelectedSettingGestures();
      }
      case AUTO_TRANSLATION -> {
        actionDescription = context.getString(R.string.title_pref_translation_auto);
        hint = getAdjustSelectedSettingGestures();
      }
      case CHANGE_BRIGHTNESS -> {
        actionDescription = context.getString(R.string.title_pref_brightness);
        hint = getAdjustSelectedSettingGestures();
      }
      case CHANGE_LIFT_TO_ACTIVATE -> {
        actionDescription = context.getString(R.string.title_pref_lift_to_activate);
        hint = getAdjustSelectedSettingGestures();
      }
      case WRAP_AROUND -> {
        actionDescription = context.getString(R.string.title_pref_wrap_around);
        hint = getAdjustSelectedSettingGestures();
      }
      case CONTROL_TELLING_TIME -> {
        actionDescription = context.getString(R.string.title_control_speak_time);
        hint = getAdjustSelectedSettingGestures();
      }
      case SWITCH_TTS_ENGINE -> {
        actionDescription = context.getString(R.string.title_selector_switch_tts_engine);
        hint = getAdjustSelectedSettingGestures();
      }
      case SPEECH_VOLUME -> {
        actionDescription = context.getString(R.string.title_pref_speech_volume);
        hint = getAdjustSelectedSettingGestures();
      }
      case SPEECH_STREAM -> {
        actionDescription = context.getString(R.string.title_pref_speech_stream);
        hint = getAdjustSelectedSettingGestures();
      }
      case VERTICAL_NAVIGATION -> {
        actionDescription = context.getString(R.string.title_selector_vertical_navigation);
        hint = getAdjustSelectedSettingGestures();
      }
      case SWITCH_VOICE_PROFILE -> {
        actionDescription = context.getString(R.string.title_selector_voice_profile);
        hint = getAdjustSelectedSettingGestures();
      }
      case GESTURE_PROFILE -> {
        actionDescription = context.getString(R.string.title_gesture_profile);
        hint = getAdjustSelectedSettingGestures();
      }
      case LIVE_RECOGNITION -> {
        actionDescription = context.getString(R.string.live_recognition_title) + ", "
            + LiveRecognition.selection(context);
        hint = context.getString(R.string.live_recognition_hint);
      }
      case SMART_CONTEXT_GESTURES -> {
        actionDescription = context.getString(R.string.smart_context_title);
        hint = getAdjustSelectedSettingGestures();
      }
      case COPY_MODE -> {
        actionDescription = context.getString(R.string.selector_copy_mode_title);
        hint =
            getAdjustSelectedSettingGestures()
                + "\n"
                + context.getString(R.string.selector_copy_mode_hint);
      }
      case REPEAT_AND_TRANSLATE -> {
        actionDescription = context.getString(R.string.title_selector_repeat_translate);
        hint = getAdjustSelectedSettingGestures();
      }
      case ACTIONS -> {
        // Reset currentActionId to the default action.
        resetActionMenuToDefault();
        actionDescription = getSelectorActionSettingsDescription();
        hint = getAdjustSelectedSettingGestures();
      }
      case GRANULARITY_HEADINGS,
          GRANULARITY_WORDS,
          GRANULARITY_PARAGRAPHS,
          GRANULARITY_CHARACTERS,
          GRANULARITY_LINES,
          GRANULARITY_LINKS,
          GRANULARITY_CONTROLS,
          GRANULARITY_WEB_LANDMARKS,
          GRANULARITY_WEB_BUTTONS,
          GRANULARITY_WEB_CHECKBOXES,
          GRANULARITY_WEB_EDITFIELDS,
          GRANULARITY_WEB_FOCUSABLES,
          GRANULARITY_WEB_H1,
          GRANULARITY_WEB_H2,
          GRANULARITY_WEB_H3,
          GRANULARITY_WEB_H4,
          GRANULARITY_WEB_H5,
          GRANULARITY_WEB_H6,
          GRANULARITY_WEB_GRAPHICS,
          GRANULARITY_WEB_LISTS,
          GRANULARITY_WEB_LISTITEMS,
          GRANULARITY_WEB_TABLES,
          GRANULARITY_WEB_COMBOBOXES,
          GRANULARITY_WEB_VISITED_LINKS,
          GRANULARITY_WEB_UNVISITED_LINKS,
          GRANULARITY_WEB_RADIOS,
          GRANULARITY_WINDOWS,
          GRANULARITY_CONTAINERS,
          GRANULARITY_SEARCH,
          GRANULARITY_ROW_COLUMN,
          GRANULARITY_ROW,
          GRANULARITY_COLUMN,
          GRANULARITY_DEFAULT -> {
        {
          @Nullable Granularity granularity =
              Granularity.getSupportedGranularity(actorState, setting);
          if (granularity != null) {
            actionDescription = context.getString(granularity.cursorGranularity.resourceId);
            hint = getAdjustSelectedGranularityGestures(granularity);
          }
        }
      }
      case ADJUSTABLE_WIDGET -> {
        @Nullable AccessibilityNodeInfoCompat node =
            accessibilityFocusMonitor.getSupportedAdjustableNode();
        if (node != null) {
          if (Role.getRole(node) == Role.ROLE_SEEK_CONTROL) {
            actionDescription =
                context.getString(R.string.title_pref_selector_adjustable_widget_slider);
          } else {
            actionDescription =
                context.getString(R.string.title_pref_selector_adjustable_widget_number_picker);
          }
        }
        hint = getAdjustSelectedSettingGestures();
      }
      case GRANULARITY_TYPO -> {
        actionDescription = context.getString(R.string.title_pref_selector_typo_granularity);
        hint = getNavigateTypoGestures();
      }
      case CLIPBOARD_HISTORY -> {
        clipboardHistorySetting.reset();
        actionDescription = context.getString(R.string.title_clipboard_history);
        hint = context.getString(R.string.clipboard_history_hint);
      }
      default -> {}
    }
    return new DescriptionAndHint(actionDescription, hint);
  }

  /**
   * Called after screen search action performed. It set search granularity in selector settings
   * automatically that make user easier to use screen search navigation.
   */
  public void searchActionPerformed() {
    applyPendingSwitch();
    settingToRestore = GRANULARITY_SEARCH;
    setCurrentSetting(
        EVENT_ID_UNTRACKED,
        GRANULARITY_SEARCH,
        /* announceType= */ DESCRIPTION_AND_HINT,
        /* showOverlay= */ false);
  }

  /** Sets the current Setting and announces depends on {@code announceType}. */
  private void setCurrentSetting(
      EventId eventId, Setting newSetting, AnnounceType announceType, boolean showOverlay) {
    scriptControlKey = null;
    customControlId = null;
    if (newSetting != Setting.SMART_CONTEXT_GESTURES) {
      smartContextAutomaticallySelected = false;
    }
    Setting previousSetting = getCurrentSetting(context, prefs);
    if (!isContextualSetting(newSetting)) {
      lastUserReadingControl = newSetting;
    } else if (!isContextualSetting(previousSetting) && lastUserReadingControl == null) {
      lastUserReadingControl = previousSetting;
    }
    updatingSelector = true;
    try {
      updateSettingPref(context, newSetting);
    } finally {
      updatingSelector = false;
    }

    DescriptionAndHint descriptionAndHint = getSettingActionDescriptionAndHint(newSetting, eventId);

    // There's no setting needed to handle double-tap by default, reset it once setting changed.
    // Live recognition takes double-tap to turn the mode it says on or off, when the user chose
    // it. Not when it comes back silently after focus moved, or double-tap on the focused item,
    // such as the Live recognition checkbox in settings, would turn a mode on instead.
    liveRecognitionArmed =
        newSetting == Setting.LIVE_RECOGNITION && announceType != AnnounceType.SILENCE;
    clipboardHistoryArmed = false;
    requestServiceHandlesDoubleTap(EVENT_ID_UNTRACKED, liveRecognitionArmed);

    if (TextUtils.isEmpty(descriptionAndHint.description)) {
      return;
    }

    if (announceType == AnnounceType.DESCRIPTION) {
      announceSetting(eventId, descriptionAndHint.description, null);
    } else if (announceType == AnnounceType.DESCRIPTION_AND_HINT) {
      announceSetting(eventId, descriptionAndHint.description, descriptionAndHint.hint);
    }
    if (showOverlay) {
      if (actorState.getDimScreen().isDimmingEnabled()
          && !actorState.getDimScreen().isInstructionDisplayed()) {
        LogUtils.d(TAG, "Hide the UI if the screen is dimming.");
      } else {
        showQuickMenuOverlay(eventId, descriptionAndHint.description);
      }
    }
    // Update cursor granularity if the setting related to granularity.
    updateCursorGranularity(previousSetting, newSetting, eventId);
  }

  private void updateCursorGranularity(
      Setting previousSetting, Setting newSetting, EventId eventId) {
    @Nullable Granularity previousGranularity =
        Granularity.getSupportedGranularity(actorState, previousSetting);
    @Nullable Granularity currentGranularity =
        Granularity.getSupportedGranularity(actorState, newSetting);
    if (currentGranularity != null) {
      // Changes the current granularity.
      pipeline.returnFeedback(eventId, Feedback.granularity(currentGranularity.cursorGranularity));
    } else if (previousGranularity != null && previousGranularity != Granularity.CHARACTERS) {
      // Resets to default CHARACTERS granularity because the previous granularity is not available
      // now.
      LogUtils.d(TAG, "setCurrentSetting and reset granularity to default CHARACTERS");
      pipeline.returnFeedback(eventId, Feedback.granularity(CursorGranularity.CHARACTER));
    }
  }

  /** Gets the current setting from the preference. */
  public static Setting getCurrentSetting(Context context) {
    return getCurrentSetting(context, SharedPreferencesUtils.getSharedPreferences(context));
  }

  /** Gets the current setting from the preference. */
  private static Setting getCurrentSetting(Context context, SharedPreferences prefs) {
    @Nullable Setting currentSetting =
        Setting.getSettingFromPrefValue(
            context,
            prefs.getString(
                context.getString(R.string.pref_current_selector_setting_key),
                context.getString(R.string.pref_selector_setting_default)));
    // Verbosity is no longer a reading control, and one saved from before would do nothing.
    return currentSetting == null || currentSetting == Setting.VERBOSITY
        ? getDefaultSetting(context)
        : currentSetting;
  }

  /**
   * The text granularity of a reading control that selection mode can keep: characters, words,
   * paragraphs, and lines where text selection by lines works. Null for any other reading control.
   */
  public static @Nullable CursorGranularity selectionGranularityOf(Setting setting) {
    return switch (setting) {
      case GRANULARITY_CHARACTERS -> CursorGranularity.CHARACTER;
      case GRANULARITY_WORDS -> CursorGranularity.WORD;
      case GRANULARITY_PARAGRAPHS -> CursorGranularity.PARAGRAPH;
      case GRANULARITY_LINES ->
          FeatureSupport.supportInputConnectionByA11yService() ? CursorGranularity.LINE : null;
      default -> null;
    };
  }

  @Override
  public void editTextOrSelectableTextSelected(boolean isSelected) {
    if (NavigationMode.isModeTwo(context)) {
      return;
    }
    applyPendingSwitch();
    if (isSelected) {
      return;
    }

    // When ending the selection mode, restore to the original setting if it is allowed by the
    // current focused node.
    if (settingToRestore != null) {
      restoreSetting();
    }
  }

  /**
   * Processes the accessibility focus changed event.
   *
   * <p>Note: We need to consider to adjust the reading menu setting. The argument {@code nodeInfo}
   * is wrapped into AccessibilityNodeInfoCompat node.
   */
  @Override
  public void newItemFocused(
      AccessibilityNodeInfo nodeInfo, @NonNull Interpretation.AccessibilityFocused axFocused) {
    // Double-tap activates the newly focused item again, such as a permission dialog button.
    if (liveRecognitionArmed) {
      liveRecognitionArmed = false;
      requestServiceHandlesDoubleTap(EVENT_ID_UNTRACKED, false);
    }
    if (clipboardHistoryArmed) {
      clipboardHistoryArmed = false;
      requestServiceHandlesDoubleTap(EVENT_ID_UNTRACKED, false);
    }
    clipboardHistorySetting.reset();
    // Reset currentActionId to the default action.
    resetActionMenuToDefault();
    handleModeTwoFocusChange(nodeInfo);

    handler.removeCallbacks(restoreMessengerReplyFocus);
    if (nodeInfo != null) {
      AccessibilityNodeInfoCompat node = AccessibilityNodeInfoCompat.wrap(nodeInfo);
      syncReadingControlForAppTransition(node);
      if ((smartContextAutomaticallySelected || smartContextSuspendedByElementSetting)
          && keepsReadingControlInWebContent(nodeInfo)
          && !isEditingContext(node)
          && shouldRestoreOnWebEntry(
              getCurrentSetting(context, prefs), smartContextAutomaticallySelected,
              smartContextSuspendedByElementSetting)) {
        handler.removeCallbacks(switchAfterTouch);
        lastFocusedNode = null;
        classifyingNode = null;
        smartContextSuspendedByElementSetting = false;
        smartContextAutomaticallySelected = false;
        restoreSetting();
        return;
      }
    }
    FocusActionInfo focusActionInfo = axFocused.focusActionInfo();
    if (focusActionInfo == null) {
      handleUntrackedMessengerFocus(nodeInfo);
      return;
    }
    messengerReplyEditorFocusedAt = -1L;
    pendingMessengerReplyPlaceholder = null;

    if (!allowSwitchSettingByFocusChange(focusActionInfo)) {
      return;
    }

    if (nodeInfo == null || nodeInfo.equals(lastFocusedNode)) {
      return;
    }
    if (touchActive) {
      handler.removeCallbacks(switchAfterTouch);
      lastFocusedNode = nodeInfo;
    } else {
      handler.removeCallbacks(switchAfterTouch);
      switchCurrentSetting(nodeInfo);
    }
  }

  private void handleUntrackedMessengerFocus(@Nullable AccessibilityNodeInfo nodeInfo) {
    if (nodeInfo == null
        || !TextUtils.equals(
            MessengerAccessibilityHelper.MESSENGER_PACKAGE, nodeInfo.getPackageName())) {
      messengerReplyEditorFocusedAt = -1L;
      pendingMessengerReplyPlaceholder = null;
      return;
    }
    AccessibilityNodeInfoCompat node = AccessibilityNodeInfoCompat.wrap(nodeInfo);
    if (node.isVisibleToUser() && node.isEditable()) {
      messengerReplyEditorFocusedAt = SystemClock.uptimeMillis();
      messengerReplyEditorWindowId = node.getWindowId();
      pendingMessengerReplyPlaceholder = null;
      if (touchActive) {
        lastFocusedNode = nodeInfo;
      } else {
        switchCurrentSetting(nodeInfo);
      }
      return;
    }
    long elapsed = SystemClock.uptimeMillis() - messengerReplyEditorFocusedAt;
    if (isMessengerReplyPlaceholder(node, elapsed, messengerReplyEditorWindowId)) {
      pendingMessengerReplyPlaceholder = nodeInfo;
      handler.postDelayed(restoreMessengerReplyFocus, MESSENGER_REPLY_RECOVERY_DELAY_MS);
    } else {
      messengerReplyEditorFocusedAt = -1L;
      pendingMessengerReplyPlaceholder = null;
    }
  }

  private static boolean isMessengerReplyPlaceholder(
      @Nullable AccessibilityNodeInfoCompat node, long elapsed, int editorWindowId) {
    if (node == null
        || elapsed < 0L
        || elapsed > MESSENGER_REPLY_RECOVERY_WINDOW_MS
        || !TextUtils.equals(
            MessengerAccessibilityHelper.MESSENGER_PACKAGE, node.getPackageName())
        || !node.isVisibleToUser()
        || node.isEditable()
        || node.isScrollable()
        || node.isLongClickable()
        || node.getWindowId() != editorWindowId
        || !TextUtils.isEmpty(node.getText())
        || !TextUtils.isEmpty(node.getContentDescription())) {
      return false;
    }
    CharSequence className = node.getClassName();
    return TextUtils.equals(className, "android.view.ViewGroup")
        || TextUtils.equals(className, "android.widget.FrameLayout");
  }

  @VisibleForTesting
  static boolean shouldRecoverMessengerReplyFocus(
      @Nullable AccessibilityNodeInfoCompat placeholder,
      @Nullable AccessibilityNodeInfoCompat currentFocus,
      @Nullable AccessibilityNodeInfoCompat inputFocus,
      long elapsed,
      int editorWindowId) {
    return isMessengerReplyPlaceholder(placeholder, elapsed, editorWindowId)
        && placeholder.equals(currentFocus)
        && inputFocus != null
        && TextUtils.equals(
            MessengerAccessibilityHelper.MESSENGER_PACKAGE, inputFocus.getPackageName())
        && inputFocus.getWindowId() == editorWindowId
        && inputFocus.isVisibleToUser()
        && inputFocus.isEnabled()
        && inputFocus.isEditable()
        && inputFocus.isFocused();
  }

  private void restoreMessengerReplyFocus() {
    AccessibilityNodeInfo placeholderInfo = pendingMessengerReplyPlaceholder;
    pendingMessengerReplyPlaceholder = null;
    if (placeholderInfo == null) {
      return;
    }
    AccessibilityNodeInfoCompat editor = accessibilityFocusMonitor.getInputFocus();
    if (!shouldRecoverMessengerReplyFocus(
        AccessibilityNodeInfoCompat.wrap(placeholderInfo),
        accessibilityFocusMonitor.getAccessibilityFocus(false),
        editor,
        SystemClock.uptimeMillis() - messengerReplyEditorFocusedAt,
        messengerReplyEditorWindowId)) {
      return;
    }
    messengerReplyEditorFocusedAt = -1L;
    if (pipeline.returnFeedback(
        EVENT_ID_UNTRACKED,
        Feedback.focus(
            editor,
            FocusActionInfo.builder()
                .setSourceAction(FocusActionInfo.FOCUS_SYNCHRONIZATION)
                .build()))) {
      switchCurrentSetting(editor.unwrap());
    }
  }

  /**
   * Returns true if the selector should switch to the {@link ContextualSetting} automatically when
   * the accessibility focus changed.
   *
   * <p>Allow switching the setting when:
   *
   * <ul>
   *   <li>Focus change triggered by touch exploration.
   *   <li>Focus change triggered by window changes.
   *   <li>Focus change triggered by default granularity.
   * </ul>
   */
  private boolean allowSwitchSettingByFocusChange(FocusActionInfo focusActionInfo) {
    if (focusActionInfo.sourceAction == TOUCH_EXPLORATION
        || focusActionInfo.sourceAction == SCREEN_STATE_CHANGE) {
      // Keep current Search settings if it is screen restore focus. Assumption that search settings
      // is just set after screen search overlay is hidden.
      return focusActionInfo.initialFocusType != RESTORED_LAST_FOCUS
          || !actorState.getFocusHistory().focusOnTalkBackUiBeforeWindowTransition()
          || getCurrentSetting(context, prefs) != GRANULARITY_SEARCH;
    }

    NavigationAction navigationAction = focusActionInfo.navigationAction;
    if (navigationAction != null) {
      CursorGranularity cursorGranularity = navigationAction.originalNavigationGranularity;
      if (cursorGranularity == null || cursorGranularity == CursorGranularity.DEFAULT) {
        return true;
      }
    }

    return false;
  }

  static boolean isWebContentNode(@Nullable AccessibilityNodeInfoCompat node) {
    if (node == null) {
      return false;
    }
    return AccessibilityNodeInfoUtils.getSelfOrMatchingAncestor(
            node,
            com.google.android.accessibility.utils.Filter.node(
                ancestor ->
                    !TextUtils.isEmpty(AccessibilityNodeInfoUtils.getChromeRole(ancestor))
                        || WebInterfaceUtils.isWebContainer(ancestor)
                        || Role.getRole(ancestor) == Role.ROLE_WEB_VIEW))
        != null;
  }

  static boolean shouldRestoreOnWebEntry(
      Setting current, boolean automaticSmartContext, boolean suspendedSmartContext) {
    return suspendedSmartContext
        || (automaticSmartContext && current == Setting.SMART_CONTEXT_GESTURES);
  }

  static boolean keepsReadingControlInWebContent(@Nullable AccessibilityNodeInfo nodeInfo) {
    if (nodeInfo == null) {
      return false;
    }
    AccessibilityNodeInfoCompat compat = AccessibilityNodeInfoCompat.wrap(nodeInfo);
    return isWebContentNode(compat)
        && !compat.isEditable()
        && Role.getRole(compat) != Role.ROLE_EDIT_TEXT;
  }

  private final ReadingControlWindows readingWindows = new ReadingControlWindows();
  private final ReadingControlMemory readingMemory;
  private final ModeTwoActionsNavigator modeTwoActions = new ModeTwoActionsNavigator();
  private @Nullable AccessibilityNodeInfo restoredFocus;
  private @Nullable String suspendedGroupItem;
  private boolean updatingSelector;

  private void switchCurrentSetting(AccessibilityNodeInfo nodeInfo) {
    if (NavigationMode.isModeTwo(context)) {
      lastFocusedNode = null;
      return;
    }
    Setting currentSetting = getCurrentSetting(context, prefs);
    if (nodeInfo == null) {
      return;
    }
    lastFocusedNode = null;
    classifyingNode = null;
    AccessibilityNodeInfoCompat focusedNode = AccessibilityNodeInfoCompat.wrap(nodeInfo);
    if (actionsSettingActivatedForEditText
        && currentSetting == ACTIONS
        && !isEditingContext(focusedNode)) {
      restoreSetting();
      currentSetting = getCurrentSetting(context, prefs);
    }
    if (keepsReadingControlInWebContent(nodeInfo) && !isEditingContext(focusedNode)) {
      if (shouldRestoreOnWebEntry(
          currentSetting, smartContextAutomaticallySelected, smartContextSuspendedByElementSetting)) {
        smartContextSuspendedByElementSetting = false;
        smartContextAutomaticallySelected = false;
        restoreSetting();
        return;
      }
      if (isContextualSetting(currentSetting)
          && isContextualSettingNotSupported(currentSetting, focusedNode)) {
        restoreSetting();
      }
      return;
    }
    if (isTextReadingControl(currentSetting)
        && Role.getRole(focusedNode) != Role.ROLE_EDIT_TEXT
        && accessibilityFocusMonitor.getEditingNodeFromFocusedKeyboard(focusedNode) != null) {
      return;
    }
    boolean autoSwitch =
        prefs.getBoolean(
            context.getString(R.string.pref_selector_auto_switch_key),
            context.getResources().getBoolean(R.bool.pref_selector_auto_switch_default));
    boolean smartAutoSwitch =
        prefs.getBoolean(com.google.android.accessibility.talkback.gesture.SmartContextGestures.PREF_AUTO_SWITCH, false);
    boolean autoSwitchSuppressed = isAutoSwitchSuppressed(focusedNode);
    boolean allowElementControls = autoSwitch && !autoSwitchSuppressed;
    boolean initialFocus = nodeInfo.equals(restoredFocus);
    if (!initialFocus) restoredFocus = null;
    boolean allowSmartContext =
        smartAutoSwitch && !autoSwitchSuppressed && !initialFocus && !readingMemory.hasSavedChoice();
    Optional<ContextualSetting> contextualMenu =
        (allowElementControls || allowSmartContext)
            ? getMatchedContextualSettingForActivation(
                context, focusedNode, hiddenSettings, allowElementControls, allowSmartContext)
            : Optional.empty();
    if (contextualMenu.isPresent()) {
      // If a matched contextual setting is available, switch to that setting automatically.
      Setting newSetting = contextualMenu.get().getSetting();
      if (newSetting == ACTIONS
          && Role.getRole(focusedNode) == Role.ROLE_EDIT_TEXT
          && settingToRestore != null) {
        actionsSettingActivatedForEditText = true;
      }
      if (newSetting != currentSetting) {
        // Preserve the user's original control when switching away from auto-selected smart context.
        boolean suspendingSmartContext =
            smartContextAutomaticallySelected
                && currentSetting == Setting.SMART_CONTEXT_GESTURES
                && newSetting != Setting.SMART_CONTEXT_GESTURES;
        if (!(suspendingSmartContext && settingToRestore != null)) {
          if (scriptControlKey != null || customControlId != null) {
            suspendedGroupItem = currentItemId();
          }
          settingToRestore = currentSetting;
        }
        actionsSettingActivatedForEditText =
            newSetting == ACTIONS && Role.getRole(focusedNode) == Role.ROLE_EDIT_TEXT;
        setCurrentSetting(
            EVENT_ID_UNTRACKED,
            newSetting,
            /* announceType= */ AnnounceType.SILENCE,
            /* showOverlay= */ false);
        smartContextSuspendedByElementSetting = suspendingSmartContext;
        smartContextAutomaticallySelected = newSetting == Setting.SMART_CONTEXT_GESTURES;
        return;
      }
    }
    // Table navigation chosen elsewhere doesn't carry over into a table that focus enters.
    if (isTableNavigation(currentSetting)
        && rowColumnGranularity.enteredTableWithoutAutoEnter(context)) {
      restoreSetting();
      return;
    }
    if (smartContextAutomaticallySelected
        && currentSetting == Setting.SMART_CONTEXT_GESTURES
        && !findContextualSetting(Setting.SMART_CONTEXT_GESTURES)
            .map(setting -> setting.shouldActivateSetting(context, focusedNode)).orElse(false)) {
      smartContextAutomaticallySelected = false;
      restoreSetting();
      return;
    }
    if (isContextualSettingNotSupported(currentSetting, focusedNode)) {
      if (currentSetting == ACTIONS && TextEntityMenu.isClassifying()) {
        classifyingNode = nodeInfo;
        return;
      }
      // If the current setting is a contextual setting and no longer allowed by the new focused
      // node, then restore to the cached setting or move the setting to the first available
      // item if the cached setting is also unavailable.
      restoreSetting();
    }
    if (autoSwitch && TextEntityMenu.isClassifying()) {
      classifyingNode = nodeInfo;
    }
  }

  private void switchAfterClassifying() {
    AccessibilityNodeInfo node = classifyingNode;
    if (node == null || touchActive) {
      return;
    }
    AccessibilityNodeInfoCompat focus =
        accessibilityFocusMonitor.getAccessibilityFocus(/* useInputFocusIfEmpty= */ false);
    if (focus == null || !node.equals(focus.unwrap())) {
      classifyingNode = null;
      return;
    }
    switchCurrentSetting(node);
  }

  @Override
  public void touchInteractionState(boolean active) {
    touchActive = active;
    if (active) {
      verticalNavigator.cancel();
      cancelPageScroll();
    }
    handler.removeCallbacks(switchAfterTouch);
    if (!touchActive && lastFocusedNode != null) {
      handler.postDelayed(switchAfterTouch, SWITCH_AFTER_TOUCH_MS);
    }
  }

  public void applyPendingSwitch() {
    handler.removeCallbacks(switchAfterTouch);
    if (lastFocusedNode == null) {
      syncReadingControlForAppTransition(accessibilityFocusMonitor.getAccessibilityFocus(false));
    }
    if (lastFocusedNode != null) {
      switchCurrentSetting(lastFocusedNode);
    }
  }

  public void shutdown() {
    readingWindows.unregister(context);
    prefs.unregisterOnSharedPreferenceChangeListener(sharedPreferenceChangeListener);
    handler.removeCallbacks(restoreMessengerReplyFocus);
    pendingMessengerReplyPlaceholder = null;
    messengerReplyEditorFocusedAt = -1L;
    handler.removeCallbacks(switchAfterTouch);
    cancelPageScroll();
    handler.removeCallbacks(switchAfterClassifying);
    TextEntityMenu.setClassifiedListener(null);
    lastFocusedNode = null;
    classifyingNode = null;
  }

  /** Selects the previous or next setting. For selecting setting via gesture. */
  public void selectPreviousOrNextSetting(
      EventId eventId, AnnounceType announceType, boolean isNext) {
    if (selectPreviousOrNext(eventId, announceType, isNext, true)) {
      analytics.onSelectorEvent();
    }
  }

  /**
   * Selects the previous or next setting without overlay displayed. For selecting setting via
   * gesture.
   */
  public void selectPreviousOrNextSettingWithoutOverlay(
      EventId eventId, AnnounceType announceType, boolean isNext) {
    selectPreviousOrNext(eventId, announceType, isNext, false);
  }

  private boolean selectPreviousOrNext(
      EventId eventId, AnnounceType announceType, boolean isNext, boolean showOverlay) {
    applyPendingSwitch();
    clearEditTextActionsRestore();
    if (SelectorGroupManager.isSupported()) {
      return selectPreviousOrNextGroupItem(eventId, announceType, isNext, showOverlay);
    }
    List<Setting> settings = getFilteredSettings();
    List<ScriptReadingControl> controls = Scripts.readingControls();

    if (NavigationMode.isModeTwo(context)) {
      AccessibilityNodeInfoCompat focusedNode =
          accessibilityFocusMonitor.getAccessibilityFocus(false);
      ArrayList<String> cycleItems = new ArrayList<>();
      for (Setting setting : settings) {
        if (setting != ACTIONS) {
          cycleItems.add(SelectorGroupManager.itemId(context, setting));
        }
      }
      for (ScriptReadingControl control : controls) {
        cycleItems.add("script:" + control.getKey());
      }
      String actionsId = SelectorGroupManager.itemId(context, ACTIONS);
      String defaultId = SelectorGroupManager.itemId(context, Setting.GRANULARITY_DEFAULT);
      boolean actionsAvailable =
          !hiddenSettings.contains(ACTIONS) && allowedSetting(ACTIONS, focusedNode);
      ModeTwoActionsNavigator.@Nullable StepResult step =
          modeTwoActions.step(
              cycleItems,
              currentItemId(),
              actionsId,
              defaultId,
              actionsAvailable,
              isNext,
              focusedNode == null ? null : focusedNode.unwrap());
      if (step == null) {
        return false;
      }
      smartContextAutomaticallySelected = false;
      smartContextSuspendedByElementSetting = false;
      settingToRestore = null;
      suppressSmartContextForCurrentWindow();
      pipeline.returnFeedback(
          eventId,
          Feedback.sound(isNext ? R.id.next_reading_control : R.id.previous_reading_control));
      if (!applyGroupItem(eventId, step.itemId, announceType, showOverlay, !step.jumpedToActions)) {
        return false;
      }
      suspendedGroupItem = null;
      if (!step.jumpedToActions) {
        saveReadingMemory("", currentItemId());
      }
      return true;
    }

    int settingsSize = settings.size() + controls.size();
    if (settingsSize == 0) {
      return false;
    }

    // Get the index of the selected setting.
    @Nullable ScriptReadingControl currentControl = currentScriptControl(controls);
    int index =
        currentControl != null
            ? settings.size() + controls.indexOf(currentControl)
            : settings.indexOf(getCurrentSetting(context, prefs));

    // A manual selector change overrides an automatic contextual selection.
    smartContextAutomaticallySelected = false;
    smartContextSuspendedByElementSetting = false;
    settingToRestore = null;
    suppressSmartContextForCurrentWindow();
    // Change the selected setting.
    index = ReadingControlMemory.nextIndex(index, settingsSize, isNext);
    pipeline.returnFeedback(
        eventId,
        Feedback.sound(isNext ? R.id.next_reading_control : R.id.previous_reading_control));
    if (index < settings.size()) {
      setCurrentSetting(eventId, settings.get(index), announceType, showOverlay);
    } else {
      selectScriptControl(
          eventId, controls.get(index - settings.size()), announceType, showOverlay);
    }
    suspendedGroupItem = null;
    saveReadingMemory("", currentItemId());
    return true;
  }

  public void selectPreviousOrNextGroup(EventId eventId, boolean isNext) {
    if (selectPreviousOrNextGroup(eventId, AnnounceType.DESCRIPTION_AND_HINT, isNext)) {
      analytics.onSelectorEvent();
    }
  }

  private boolean selectPreviousOrNextGroup(
      EventId eventId, AnnounceType announceType, boolean isNext) {
    applyPendingSwitch();
    smartContextAutomaticallySelected = false;
    smartContextSuspendedByElementSetting = false;
    settingToRestore = null;
    suppressSmartContextForCurrentWindow();
    if (!SelectorGroupManager.isSupported()) {
      return false;
    }
    modeTwoActions.clear();
    clearEditTextActionsRestore();
    List<SelectorGroupManager.Group> groups = SelectorGroupManager.getGroups(context);
    if (groups.size() < 2) {
      return false;
    }
    String currentGroupId = SelectorGroupManager.currentGroupId(context);
    int currentIndex = -1;
    for (int index = 0; index < groups.size(); index++) {
      if (groups.get(index).id.equals(currentGroupId)) {
        currentIndex = index;
        break;
      }
    }
    int direction = isNext ? 1 : -1;
    for (int step = 1; step < groups.size(); step++) {
      int index = (currentIndex + direction * step) % groups.size();
      if (index < 0) {
        index += groups.size();
      }
      SelectorGroupManager.Group group = groups.get(index);
      if (!group.enabled || group.id.equals(currentGroupId)) {
        continue;
      }
      List<String> availableItems = availableGroupItems(group);
      if (availableItems.isEmpty()) {
        continue;
      }
      String selectedItem = readingMemory.item(group.id, availableItems);
      pipeline.returnFeedback(
          eventId,
          Feedback.sound(isNext ? R.id.next_reading_control : R.id.previous_reading_control));
      SelectorGroupManager.setCurrentGroup(context, group.id);
      selectGroupItem(eventId, group, selectedItem, AnnounceType.SILENCE, false, true);
      if (announceType != AnnounceType.SILENCE) {
        String announcement = group.name;
        announceSetting(eventId, announcement, null);
        showQuickMenuOverlay(eventId, announcement);
      }
      return true;
    }
    return false;
  }

  private boolean selectPreviousOrNextGroupItem(
      EventId eventId, AnnounceType announceType, boolean isNext, boolean showOverlay) {
    smartContextAutomaticallySelected = false;
    smartContextSuspendedByElementSetting = false;
    settingToRestore = null;
    suppressSmartContextForCurrentWindow();
    SelectorGroupManager.Group group = SelectorGroupManager.currentGroup(context);
    if (group == null || !group.enabled) {
      return false;
    }
    AccessibilityNodeInfoCompat focusedNode =
        accessibilityFocusMonitor.getAccessibilityFocus(false);
    List<String> availableItems = availableGroupItems(group, focusedNode);
    if (NavigationMode.isModeTwo(context)) {
      String actionsId = SelectorGroupManager.itemId(context, ACTIONS);
      String defaultId = SelectorGroupManager.itemId(context, Setting.GRANULARITY_DEFAULT);
      boolean actionsAvailable =
          !hiddenSettings.contains(ACTIONS) && allowedSetting(ACTIONS, focusedNode);
      ModeTwoActionsNavigator.@Nullable StepResult step =
          modeTwoActions.step(
              availableItems,
              currentItemId(),
              actionsId,
              defaultId,
              actionsAvailable,
              isNext,
              focusedNode == null ? null : focusedNode.unwrap());
      if (step == null) {
        return false;
      }
      pipeline.returnFeedback(
          eventId,
          Feedback.sound(isNext ? R.id.next_reading_control : R.id.previous_reading_control));
      return selectGroupItem(
          eventId, group, step.itemId, announceType, showOverlay, !step.jumpedToActions);
    }
    if (availableItems.isEmpty()) {
      return false;
    }
    int index = availableItems.indexOf(currentItemId());
    int nextIndex = ReadingControlMemory.nextIndex(index, availableItems.size(), isNext);
    pipeline.returnFeedback(
        eventId,
        Feedback.sound(isNext ? R.id.next_reading_control : R.id.previous_reading_control));
    return selectGroupItem(eventId, group, availableItems.get(nextIndex), announceType, showOverlay, true);
  }

  private List<String> availableGroupItems(SelectorGroupManager.Group group) {
    return availableGroupItems(group, accessibilityFocusMonitor.getAccessibilityFocus(false));
  }

  private List<String> availableGroupItems(
      SelectorGroupManager.Group group, @Nullable AccessibilityNodeInfoCompat node) {
    ArrayList<String> availableItems = new ArrayList<>();
    for (String itemId : group.items) {
      Setting setting = SelectorGroupManager.settingForItem(context, itemId);
      if (setting != null) {
        if (!hiddenSettings.contains(setting) && allowedSetting(setting, node)) {
          availableItems.add(itemId);
        }
      } else if (SelectorGroupManager.isScriptItem(itemId)) {
        String scriptKey = SelectorGroupManager.scriptKey(itemId);
        for (ScriptReadingControl control : Scripts.readingControls()) {
          if (control.getKey().equals(scriptKey)) {
            availableItems.add(itemId);
            break;
          }
        }
      } else if (SelectorGroupManager.isCustomItem(itemId)) {
        if (CustomReadingControls.find(prefs, SelectorGroupManager.customId(itemId)) != null) {
          availableItems.add(itemId);
        }
      }
    }
    if (NavigationMode.isModeTwo(context)) {
      String defaultId = SelectorGroupManager.itemId(context, Setting.GRANULARITY_DEFAULT);
      if (!hiddenSettings.contains(Setting.GRANULARITY_DEFAULT)
          && !availableItems.contains(defaultId)) {
        availableItems.add(0, defaultId);
      }
      availableItems.remove(SelectorGroupManager.itemId(context, ACTIONS));
    }
    return availableItems;
  }

  private String currentItemId() {
    CustomReadingControls.@Nullable Control custom = currentCustomControl();
    if (custom != null) {
      return custom.getItemId();
    }
    List<ScriptReadingControl> controls = Scripts.readingControls();
    @Nullable ScriptReadingControl control = currentScriptControl(controls);
    return control == null
        ? SelectorGroupManager.itemId(context, getCurrentSetting(context, prefs))
        : "script:" + control.getKey();
  }

  private boolean selectGroupItem(
      EventId eventId,
      SelectorGroupManager.Group group,
      String itemId,
      AnnounceType announceType,
      boolean showOverlay) {
    return selectGroupItem(
        eventId, group, itemId, announceType, showOverlay, false);
  }

  private boolean selectGroupItem(
      EventId eventId,
      SelectorGroupManager.Group group,
      String itemId,
      AnnounceType announceType,
      boolean showOverlay,
      boolean userInitiated) {
    boolean selected = applyGroupItem(eventId, itemId, announceType, showOverlay, userInitiated);
    if (selected && userInitiated) {
      suspendedGroupItem = null;
      saveReadingMemory(group.id, itemId);
    }
    return selected;
  }

  private boolean applyGroupItem(
      EventId eventId, String itemId, AnnounceType announceType, boolean showOverlay,
      boolean userInitiated) {
    Setting setting = SelectorGroupManager.settingForItem(context, itemId);
    if (setting != null) {
      smartContextAutomaticallySelected = false;
      smartContextSuspendedByElementSetting = false;
      settingToRestore = null;
      if (setting == Setting.SMART_CONTEXT_GESTURES || !userInitiated) {
        clearSmartContextSuppression();
      } else {
        suppressSmartContextForCurrentWindow();
      }
      setCurrentSetting(eventId, setting, announceType, showOverlay);
      return true;
    }
    if (SelectorGroupManager.isCustomItem(itemId)) {
      CustomReadingControls.@Nullable Control custom =
          CustomReadingControls.find(prefs, SelectorGroupManager.customId(itemId));
      if (custom != null) {
        selectCustomControl(eventId, custom, announceType, showOverlay);
        return true;
      }
      return false;
    }
    if (!SelectorGroupManager.isScriptItem(itemId)) {
      return false;
    }
    String scriptKey = SelectorGroupManager.scriptKey(itemId);
    for (ScriptReadingControl control : Scripts.readingControls()) {
      if (control.getKey().equals(scriptKey)) {
        selectScriptControl(eventId, control, announceType, showOverlay);
        return true;
      }
    }
    return false;
  }

  private String groupItemAnnouncement(String groupId, String itemId) {
    CharSequence itemTitle = itemId;
    for (SelectorGroupManager.ItemInfo item : SelectorGroupManager.availableItems(context)) {
      if (item.id.equals(itemId)) {
        itemTitle = item.title;
        break;
      }
    }
    return context.getString(
        R.string.selector_group_item_announcement,
        SelectorGroupManager.groupName(context, groupId),
        itemTitle);
  }

  private void announceGroupItem(EventId eventId, String groupId, String itemId) {
    announceSetting(eventId, groupItemAnnouncement(groupId, itemId), null);
  }

  private void handleModeTwoFocusChange(@Nullable AccessibilityNodeInfo nodeInfo) {
    if (!NavigationMode.isModeTwo(context)) {
      modeTwoActions.clear();
      return;
    }
    if (modeTwoActions.isSameFocusedNode(nodeInfo)) {
      return;
    }
    @Nullable String restoreItem = modeTwoActions.onFocusChanged(nodeInfo);
    if (scriptControlKey != null
        || customControlId != null
        || getCurrentSetting(context, prefs) != ACTIONS) {
      return;
    }
    String defaultId = SelectorGroupManager.itemId(context, Setting.GRANULARITY_DEFAULT);
    if (SelectorGroupManager.isSupported()) {
      SelectorGroupManager.Group group = SelectorGroupManager.currentGroup(context);
      if (group != null && group.enabled) {
        AccessibilityNodeInfoCompat compat =
            nodeInfo == null ? null : AccessibilityNodeInfoCompat.wrap(nodeInfo);
        List<String> available = availableGroupItems(group, compat);
        String target =
            (restoreItem != null && available.contains(restoreItem))
                ? restoreItem
                : (available.contains(defaultId)
                    ? defaultId
                    : (available.isEmpty() ? null : available.get(0)));
        if (target != null) {
          selectGroupItem(EVENT_ID_UNTRACKED, group, target, AnnounceType.SILENCE, false, false);
          return;
        }
      }
    }
    if (restoreItem != null
        && applyGroupItem(EVENT_ID_UNTRACKED, restoreItem, AnnounceType.SILENCE, false, false)) {
      return;
    }
    setCurrentSetting(
        EVENT_ID_UNTRACKED, Setting.GRANULARITY_DEFAULT, AnnounceType.SILENCE, false);
  }

  private void ensureCurrentGroupSelection() {
    if (NavigationMode.isModeTwo(context)
        && (getCurrentSetting(context, prefs) == Setting.GRANULARITY_DEFAULT
            || getCurrentSetting(context, prefs) == ACTIONS)) {
      return;
    }
    SelectorGroupManager.Group group = SelectorGroupManager.currentGroup(context);
    if (group == null || !group.enabled) {
      return;
    }
    List<String> availableItems = availableGroupItems(group);
    if (availableItems.isEmpty() || availableItems.contains(currentItemId())) {
      return;
    }
    selectGroupItem(
        EVENT_ID_UNTRACKED,
        group,
        availableItems.get(0),
        AnnounceType.SILENCE,
        false);
  }

  private @Nullable ScriptReadingControl currentScriptControl(
      List<ScriptReadingControl> controls) {
    if (scriptControlKey == null) {
      return null;
    }
    for (ScriptReadingControl control : controls) {
      if (control.getKey().equals(scriptControlKey)) {
        return control;
      }
    }
    scriptControlKey = null;
    return null;
  }

  private void selectScriptControl(
      EventId eventId,
      ScriptReadingControl control,
      AnnounceType announceType,
      boolean showOverlay) {
    requestServiceHandlesDoubleTap(EVENT_ID_UNTRACKED, false);
    customControlId = null;
    scriptControlKey = control.getKey();

    if (announceType == AnnounceType.DESCRIPTION) {
      announceSetting(eventId, control.getTitle(), null);
    } else if (announceType == AnnounceType.DESCRIPTION_AND_HINT) {
      announceSetting(eventId, control.getTitle(), getAdjustSelectedSettingGestures());
    }
    if (showOverlay
        && !(actorState.getDimScreen().isDimmingEnabled()
            && !actorState.getDimScreen().isInstructionDisplayed())) {
      showQuickMenuOverlay(eventId, control.getTitle());
    }
  }

  private CustomReadingControls.@Nullable Control currentCustomControl() {
    if (customControlId == null) {
      return null;
    }
    CustomReadingControls.@Nullable Control control =
        CustomReadingControls.find(prefs, customControlId);
    if (control == null) {
      customControlId = null;
    }
    return control;
  }

  private void selectCustomControl(
      EventId eventId,
      CustomReadingControls.Control control,
      AnnounceType announceType,
      boolean showOverlay) {
    requestServiceHandlesDoubleTap(EVENT_ID_UNTRACKED, false);
    scriptControlKey = null;
    customControlId = control.getId();

    if (announceType == AnnounceType.DESCRIPTION) {
      announceSetting(eventId, control.getName(), null);
    } else if (announceType == AnnounceType.DESCRIPTION_AND_HINT) {
      announceSetting(eventId, control.getName(), getAdjustSelectedSettingGestures());
    }
    if (showOverlay
        && !(actorState.getDimScreen().isDimmingEnabled()
            && !actorState.getDimScreen().isInstructionDisplayed())) {
      showQuickMenuOverlay(eventId, control.getName());
    }
  }

  /** Leaves smart context immediately when its reading-control switch is turned off. */
  private void leaveDisabledSmartContext() {
    if (getCurrentSetting(context, prefs) != Setting.SMART_CONTEXT_GESTURES) return;
    if (SelectorGroupManager.isSupported()) {
      java.util.List<SelectorGroupManager.Group> groups = SelectorGroupManager.getGroups(context);
      for (SelectorGroupManager.Group group : groups) {
        if (!group.enabled || !group.id.equals(SelectorGroupManager.currentGroupId(context))) continue;
        java.util.List<String> available = availableGroupItems(group);
        if (!available.isEmpty()) {
          selectGroupItem(EVENT_ID_UNTRACKED, group, available.get(0), AnnounceType.SILENCE, false);
          return;
        }
      }
      for (SelectorGroupManager.Group group : groups) {
        if (!group.enabled) continue;
        java.util.List<String> available = availableGroupItems(group);
        if (!available.isEmpty()) {
          SelectorGroupManager.setCurrentGroup(context, group.id);
          selectGroupItem(EVENT_ID_UNTRACKED, group, available.get(0), AnnounceType.SILENCE, false);
          return;
        }
      }
    }
    selectFirstAvailableSetting();
  }

  /**
   * Selects the first setting from {@link #getFilteredSettings()} if trying to use an unavailable
   * setting.
   */
  private void selectFirstAvailableSetting() {
    if (SelectorGroupManager.isSupported()) {
      SelectorGroupManager.Group group = SelectorGroupManager.currentGroup(context);
      if (group != null) {
        List<String> availableItems = availableGroupItems(group);
        if (!availableItems.isEmpty()) {
          selectGroupItem(
              EVENT_ID_UNTRACKED,
              group,
              availableItems.get(0),
              AnnounceType.SILENCE,
              false);
        }
      }
      return;
    }
    List<Setting> settings = getFilteredSettings();
    if (!settings.isEmpty()) {
      selectSetting(firstAutomaticSetting(settings), AnnounceType.SILENCE, false);
    } else {
      requestServiceHandlesDoubleTap(EVENT_ID_UNTRACKED, false);
      resetSelectedSetting(context);
    }
  }

  /**
   * Returns the first of {@code settings} to select automatically. Table navigation is at the top
   * of the list, and is selected automatically only with Switch to table navigation in tables on.
   */
  private Setting firstAutomaticSetting(List<Setting> settings) {
    if (!RowColumnGranularity.autoEnterEnabled(context)) {
      for (Setting setting : settings) {
        if (!isTableNavigation(setting)) {
          return setting;
        }
      }
    }
    return settings.get(0);
  }

  private static boolean isTableNavigation(Setting setting) {
    return setting == Setting.GRANULARITY_ROW_COLUMN
        || setting == Setting.GRANULARITY_ROW
        || setting == Setting.GRANULARITY_COLUMN;
  }

  /**
   * Restores the cached setting, or switches to the first allowed item if the cached setting is
   * rejected.
   */
  private void suppressSmartContextForCurrentWindow() {
    AccessibilityNodeInfoCompat focus =
        accessibilityFocusMonitor.getAccessibilityFocus(/* useInputFocusIfEmpty= */ false);
    if (focus != null && focus.getPackageName() != null) {
      suppressedSmartContextPackage = focus.getPackageName().toString();
      suppressedSmartContextWindowId = focus.getWindowId();
    }
  }

  private void clearSmartContextSuppression() {
    suppressedSmartContextPackage = "";
    suppressedSmartContextWindowId = -1;
  }

  private boolean isAutoSwitchSuppressed(@Nullable AccessibilityNodeInfoCompat node) {
    if (suppressedSmartContextPackage.isEmpty() || node == null || node.getPackageName() == null) {
      return false;
    }
    if (node.getWindowId() == suppressedSmartContextWindowId
        && suppressedSmartContextPackage.equals(node.getPackageName().toString())) {
      return true;
    }
    clearSmartContextSuppression();
    return false;
  }

  private void restoreSetting() {
    if (smartContextSuspendedByElementSetting) {
      smartContextSuspendedByElementSetting = false;
      AccessibilityNodeInfoCompat focus =
          accessibilityFocusMonitor.getAccessibilityFocus(/* useInputFocusIfEmpty= */ false);
      boolean smartStillActive =
          focus != null
              && !hiddenSettings.contains(Setting.SMART_CONTEXT_GESTURES)
              && allowedSetting(Setting.SMART_CONTEXT_GESTURES, focus)
              && findContextualSetting(Setting.SMART_CONTEXT_GESTURES)
                  .map(s -> s.shouldActivateSetting(context, focus) && s.isNodeSupportSetting(context, focus))
                  .orElse(false);
      if (smartStillActive) {
        setCurrentSetting(
            EVENT_ID_UNTRACKED,
            Setting.SMART_CONTEXT_GESTURES,
            /* announceType= */ AnnounceType.SILENCE,
            /* showOverlay= */ false);
        smartContextAutomaticallySelected = true;
        actionsSettingActivatedForEditText = false;
        return;
      }
    }
    if (suspendedGroupItem != null) {
      String item = suspendedGroupItem;
      suspendedGroupItem = null;
      if (applyGroupItem(EVENT_ID_UNTRACKED, item, AnnounceType.SILENCE, false, false)) {
        settingToRestore = null;
        actionsSettingActivatedForEditText = false;
        return;
      }
    }
    if (settingToRestore != null && allowedSetting(settingToRestore)) {
      setCurrentSetting(
          EVENT_ID_UNTRACKED,
          settingToRestore,
          /* announceType= */ AnnounceType.SILENCE,
          /* showOverlay= */ false);
    } else if (lastUserReadingControl != null && allowedSetting(lastUserReadingControl)) {
      setCurrentSetting(
          EVENT_ID_UNTRACKED,
          lastUserReadingControl,
          /* announceType= */ AnnounceType.SILENCE,
          /* showOverlay= */ false);
    } else {
      selectFirstAvailableSetting();
    }

    // Clear the cache setting.
    settingToRestore = null;
    actionsSettingActivatedForEditText = false;
  }

  private boolean isEditingContext(AccessibilityNodeInfoCompat node) {
    return Role.getRole(node) == Role.ROLE_EDIT_TEXT
        || accessibilityFocusMonitor.getEditingNodeFromFocusedKeyboard(node) != null;
  }

  private void rememberMenuSelection() {
    Setting setting = getCurrentSetting(context, prefs);
    String item = SelectorGroupManager.itemId(context, setting);
    String group = "";
    if (SelectorGroupManager.isSupported()) {
      group = SelectorGroupManager.enabledGroupContaining(context, item);
      if (group == null) return;
    }
    scriptControlKey = null;
    customControlId = null;
    suspendedGroupItem = null;
    settingToRestore = null;
    modeTwoActions.clear();
    actionsSettingActivatedForEditText = false;
    smartContextAutomaticallySelected = false;
    smartContextSuspendedByElementSetting = false;
    lastUserReadingControl = setting;
    saveReadingMemory(group, item);
    if (!group.isEmpty() && !group.equals(SelectorGroupManager.currentGroupId(context))) {
      SelectorGroupManager.setCurrentGroup(context, group);
    }
  }

  private void saveReadingMemory(String group, String item) {
    String app = "";
    AccessibilityNodeInfoCompat focused = accessibilityFocusMonitor.getAccessibilityFocus(false);
    if (focused != null && !TextUtils.isEmpty(focused.getPackageName())) {
      app = focused.getPackageName().toString();
      if (app.equals(context.getPackageName())) {
        String plugin = readingWindows.appForWindow(focused.getWindowId());
        app = plugin.isEmpty() ? "" : app + ":" + plugin;
      }
    }
    readingMemory.save(BrowseModeApps.mode(context), app, group, item);
  }

  private void syncReadingControlForAppTransition(@Nullable AccessibilityNodeInfoCompat node) {
    if (node == null || TextUtils.isEmpty(node.getPackageName())) {
      return;
    }
    String app = node.getPackageName().toString();
    if (app.equals(context.getPackageName())) {
      String plugin = readingWindows.appForWindow(node.getWindowId());
      if (plugin.isEmpty()) return;
      app += ":" + plugin;
    }
    if (readingMemory.isCurrent(app)) {
      if (!readingMemory.waitingForPage() || !WebInterfaceUtils.hasNavigableWebContent(node)) {
        return;
      }
      readingMemory.invalidate();
    }
    androidx.core.view.accessibility.AccessibilityWindowInfoCompat window = node.getWindow();
    if (window != null
        && window.getType() != android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION) {
      return;
    }
    if (Role.getRole(node) != Role.ROLE_EDIT_TEXT
        && accessibilityFocusMonitor.getEditingNodeFromFocusedKeyboard(node) != null) {
      return;
    }
    String rememberMode = BrowseModeApps.mode(context);
    if (!readingMemory.enter(app, rememberMode)) return;
    if (BrowseModeApps.ALWAYS.equals(rememberMode) && !readingMemory.hasSavedChoice()) {
      String seedGroup =
          SelectorGroupManager.isSupported() ? SelectorGroupManager.currentGroupId(context) : "";
      readingMemory.save(rememberMode, app, seedGroup, currentItemId());
    }
    restoredFocus = node.unwrap();
    handler.removeCallbacks(switchAfterTouch);
    lastFocusedNode = null;
    classifyingNode = null;
    settingToRestore = null;
    lastUserReadingControl = null;
    suspendedGroupItem = null;
    actionsSettingActivatedForEditText = false;
    smartContextAutomaticallySelected = false;
    smartContextSuspendedByElementSetting = false;
    clearSmartContextSuppression();
    String defaultItemId = SelectorGroupManager.itemId(context, Setting.GRANULARITY_DEFAULT);
    if (SelectorGroupManager.isSupported()) {
      String current = SelectorGroupManager.currentGroupId(context);
      List<SelectorGroupManager.Group> groups = SelectorGroupManager.getGroups(context);
      String defaultGroupId = current;
      String firstEnabledGroupId = "";
      for (SelectorGroupManager.Group group : groups) {
        if (!group.enabled) continue;
        if (firstEnabledGroupId.isEmpty()) {
          firstEnabledGroupId = group.id;
        }
        if (group.items.contains(defaultItemId)) {
          defaultGroupId = group.id;
          break;
        }
      }
      if (defaultGroupId.isEmpty()) {
        defaultGroupId = firstEnabledGroupId;
      }
      boolean shouldResetToDefault =
          BrowseModeApps.NONE.equals(rememberMode)
              || (BrowseModeApps.PER_APP.equals(rememberMode) && !readingMemory.hasSavedGroup());
      String preferred = shouldResetToDefault ? defaultGroupId : readingMemory.group(current);
      for (int pass = 0; pass < 3; pass++) {
        for (SelectorGroupManager.Group group : groups) {
          int priority =
              group.id.equals(preferred)
                  ? 0
                  : group.id.equals(defaultGroupId) ? 1 : 2;
          if (!group.enabled || priority != pass) continue;
          List<String> items = availableGroupItems(group, node);
          if (pass == 0 && !group.items.isEmpty()) {
            String wanted = readingMemory.preferred(group.id, group.items.get(0));
            if (group.items.contains(wanted)) deferWebSelection(wanted, items, node);
          }
          if (items.isEmpty()) continue;
          String item = readingMemory.itemOrDefault(group.id, items, defaultItemId);
          if (!group.id.equals(current)) {
            SelectorGroupManager.setCurrentGroup(context, group.id);
          }
          selectGroupItem(EVENT_ID_UNTRACKED, group, item, AnnounceType.SILENCE, false);
          return;
        }
      }
      readingMemory.invalidate();
      return;
    }
    List<String> items = new ArrayList<>();
    for (Setting setting : getFilteredSettings()) {
      items.add(SelectorGroupManager.itemId(context, setting));
    }
    for (ScriptReadingControl control : Scripts.readingControls()) {
      items.add("script:" + control.getKey());
    }
    if (!items.isEmpty()) {
      deferWebSelection(readingMemory.preferred("", ""), items, node);
      applyGroupItem(
          EVENT_ID_UNTRACKED,
          readingMemory.itemOrDefault("", items, defaultItemId),
          AnnounceType.SILENCE,
          false,
          false);
    } else {
      readingMemory.invalidate();
    }
  }

  private void deferWebSelection(
      String wanted, List<String> items, AccessibilityNodeInfoCompat node) {
    if (items.contains(wanted)) return;
    Setting setting = SelectorGroupManager.settingForItem(context, wanted);
    if (isWebReadingControlSetting(setting) && !WebInterfaceUtils.hasNavigableWebContent(node)) {
      readingMemory.deferUntilPage();
    }
  }

  private static boolean isWebReadingControlSetting(@Nullable Setting setting) {
    if (setting == null) {
      return false;
    }
    return switch (setting) {
      case GRANULARITY_LINKS,
          GRANULARITY_HEADINGS,
          GRANULARITY_CONTROLS,
          GRANULARITY_WEB_LANDMARKS,
          GRANULARITY_WEB_BUTTONS,
          GRANULARITY_WEB_CHECKBOXES,
          GRANULARITY_WEB_EDITFIELDS,
          GRANULARITY_WEB_FOCUSABLES,
          GRANULARITY_WEB_H1,
          GRANULARITY_WEB_H2,
          GRANULARITY_WEB_H3,
          GRANULARITY_WEB_H4,
          GRANULARITY_WEB_H5,
          GRANULARITY_WEB_H6,
          GRANULARITY_WEB_GRAPHICS,
          GRANULARITY_WEB_LISTS,
          GRANULARITY_WEB_LISTITEMS,
          GRANULARITY_WEB_TABLES,
          GRANULARITY_WEB_COMBOBOXES,
          GRANULARITY_WEB_VISITED_LINKS,
          GRANULARITY_WEB_UNVISITED_LINKS,
          GRANULARITY_WEB_RADIOS ->
          true;
      default -> false;
    };
  }

  private static boolean isTextReadingControl(Setting setting) {
    return setting == GRANULARITY_CHARACTERS || setting == GRANULARITY_WORDS
        || setting == GRANULARITY_LINES || setting == GRANULARITY_PARAGRAPHS;
  }

  private void clearEditTextActionsRestore() {
    if (actionsSettingActivatedForEditText) {
      actionsSettingActivatedForEditText = false;
      settingToRestore = null;
    }
  }

  /** Selects setting silently. For selecting setting automatically. */
  public boolean selectSettingSilently(@Nullable Setting setting) {
    clearEditTextActionsRestore();
    return selectSetting(
        setting, /* announceType= */ AnnounceType.SILENCE, /* showOverlay= */ false);
  }

  /** Selects setting and announces selected setting. For selecting setting via voice-shortcut. */
  public boolean selectSetting(@Nullable Setting setting) {
    clearEditTextActionsRestore();
    return selectSetting(
        setting, /* announceType= */ AnnounceType.DESCRIPTION_AND_HINT, /* showOverlay= */ true);
  }

  /** Selects setting and announces selected setting. For selecting setting via voice-shortcut. */
  public boolean selectSetting(@Nullable Setting setting, boolean showOverlay) {
    clearEditTextActionsRestore();
    return selectSetting(
        setting, /* announceType= */ AnnounceType.DESCRIPTION_AND_HINT, showOverlay);
  }

  /** Selects setting and announces selected setting. For selecting setting via voice-shortcut. */
  private boolean selectSetting(
      @Nullable Setting setting, AnnounceType announceType, boolean showOverlay) {
    smartContextAutomaticallySelected = false;
    smartContextSuspendedByElementSetting = false;
    if (setting == Setting.SMART_CONTEXT_GESTURES) {
      clearSmartContextSuppression();
    } else {
      suppressSmartContextForCurrentWindow();
    }
    applyPendingSwitch();
    if (setting == null || !allowedSetting(setting)) {
      return false;
    }

    if (SelectorGroupManager.isSupported()) {
      String itemId = SelectorGroupManager.itemId(context, setting);
      String groupId = SelectorGroupManager.enabledGroupContaining(context, itemId);
      if (groupId == null) {
        return false;
      }
      if (!TextUtils.equals(groupId, SelectorGroupManager.currentGroupId(context))) {
        SelectorGroupManager.setCurrentGroup(context, groupId);
        setCurrentSetting(EVENT_ID_UNTRACKED, setting, AnnounceType.SILENCE, false);
        if (announceType != AnnounceType.SILENCE) {
          suspendedGroupItem = null;
          saveReadingMemory(groupId, itemId);
          announceGroupItem(EVENT_ID_UNTRACKED, groupId, itemId);
          if (showOverlay) {
            showQuickMenuOverlay(EVENT_ID_UNTRACKED, groupItemAnnouncement(groupId, itemId));
          }
        }
        return true;
      }
    }

    setCurrentSetting(EVENT_ID_UNTRACKED, setting, announceType, showOverlay);
    if (announceType != AnnounceType.SILENCE) {
      suspendedGroupItem = null;
      saveReadingMemory(
          SelectorGroupManager.isSupported() ? SelectorGroupManager.currentGroupId(context) : "",
          currentItemId());
    }
    return true;
  }

  /** Returns whether the setting is in selector preferences. */
  public boolean validSetting(Setting setting) {
    return SELECTOR_SETTINGS.contains(setting);
  }

  /** Returns whether the {@link Setting} is available or not. */
  private boolean allowedSetting(Setting setting) {
    return allowedSetting(setting, /* node= */ null);
  }

  /** Returns whether the {@link Setting} is available or not. */
  private boolean allowedSetting(Setting setting, @Nullable AccessibilityNodeInfoCompat node) {
    String preferenceKey = context.getString(setting.prefKeyResId);

    // Respect the smart context visibility switch even when reading-control groups are active.
    if ((!SelectorGroupManager.isSupported() || setting == Setting.SMART_CONTEXT_GESTURES)
        && !(NavigationMode.isModeTwo(context) && setting == Setting.GRANULARITY_DEFAULT)
        && !prefs.getBoolean(
            preferenceKey, context.getResources().getBoolean(setting.defaultValueResId))) {
      return false;
    }

    switch (setting) {
      case LANGUAGE -> {
        return actorState.getLanguageState().allowSelectLanguage();
      }
      case AUDIO_FOCUS -> {
        // Audio focus is supported in all platforms.
        return true;
      }
      case GESTURE_PROFILE -> {
        return GestureProfiles.hasProfiles();
      }
      case SCROLLING_SEQUENTIAL -> {
        return true;
      }
      case EMOJI,
          KEYBOARD_ECHO_ON_SCREEN,
          KEYBOARD_ECHO_PHYSICAL -> {
        return true;
      }
      case CHANGE_ACCESSIBILITY_VOLUME -> {
        return FeatureSupport.hasAccessibilityAudioStream(context);
      }
      case CHANGE_BRIGHTNESS -> {
        return true;
      }
      case CHANGE_LIFT_TO_ACTIVATE -> {
        return true;
      }
      case WRAP_AROUND -> {
        return true;
      }
      case LIVE_RECOGNITION -> {
        return LiveRecognition.isSupported(context) && FeatureSupport.doesServiceHandleDoubleTap();
      }
      case ACTIONS -> {
        Optional<ContextualSetting> actions = findContextualSetting(ACTIONS);
        if (actions.isEmpty()) {
          return false;
        }

        if (node == null) {
          node = accessibilityFocusMonitor.getAccessibilityFocus(/* useInputFocusIfEmpty= */ false);
        }
        return actions.get().isNodeSupportSetting(context, node);
      }
      case GRANULARITY_LINES -> {
        // TODO: As the text selection for line granularity movement does not work,
        // we mask off the LINE granularity temporarily.
        return FeatureSupport.supportInputConnectionByA11yService()
            || !actorState.getDirectionNavigation().isSelectionModeActive();
      }
      case GRANULARITY_LINKS, GRANULARITY_CONTROLS -> {
        if (!prefs.getBoolean(
            context.getString(R.string.pref_selector_links_controls_web_only_key),
            context.getResources().getBoolean(R.bool.pref_selector_links_controls_web_only_default))) {
          return true;
        }
        if (node == null) {
          node = accessibilityFocusMonitor.getAccessibilityFocus(/* useInputFocusIfEmpty= */ false);
        }
        return WebInterfaceUtils.hasNavigableWebContent(node);
      }
      case GRANULARITY_ROW_COLUMN -> {
        return FeatureFlagReader.enableRowAndColumnOneGranularity(context)
            && actorState.getDirectionNavigation().hasNavigableTableContent();
      }
      case GRANULARITY_ROW, GRANULARITY_COLUMN -> {
        return FeatureFlagReader.enableRowColumnTwoGranularities(context)
            && actorState.getDirectionNavigation().hasNavigableTableContent();
      }
      case GRANULARITY_WEB_LANDMARKS,
          GRANULARITY_WEB_BUTTONS,
          GRANULARITY_WEB_CHECKBOXES,
          GRANULARITY_WEB_EDITFIELDS,
          GRANULARITY_WEB_FOCUSABLES,
          GRANULARITY_WEB_H1,
          GRANULARITY_WEB_H2,
          GRANULARITY_WEB_H3,
          GRANULARITY_WEB_H4,
          GRANULARITY_WEB_H5,
          GRANULARITY_WEB_H6,
          GRANULARITY_WEB_GRAPHICS,
          GRANULARITY_WEB_LISTS,
          GRANULARITY_WEB_LISTITEMS,
          GRANULARITY_WEB_TABLES,
          GRANULARITY_WEB_COMBOBOXES,
          GRANULARITY_WEB_VISITED_LINKS,
          GRANULARITY_WEB_UNVISITED_LINKS,
          GRANULARITY_WEB_RADIOS -> {
        return true;
      }
      case ADJUSTABLE_WIDGET -> {
        Optional<ContextualSetting> adjustableWidget = findContextualSetting(ADJUSTABLE_WIDGET);
        if (adjustableWidget.isEmpty()) {
          return false;
        }

        if (node == null) {
          node = accessibilityFocusMonitor.getAccessibilityFocus(/* useInputFocusIfEmpty= */ false);
        }
        return adjustableWidget.get().isNodeSupportSetting(context, node);
      }
      case GRANULARITY_TYPO -> {
        return false;
      }
      case CLIPBOARD_HISTORY -> {
        // The history can hold private text.
        return FeatureSupport.doesServiceHandleDoubleTap()
            && !ScreenMonitor.isDeviceLocked(context)
            && clipboardHistorySetting.isNodeSupportSetting(context, node);
      }
      default -> {
        return true;
      }
    }
  }

  /** Returns {@code true} if the reading control contains the {@code setting}. */
  public boolean isSettingAvailable(Setting setting) {
    if (NavigationMode.isModeTwo(context)
        && setting == ACTIONS
        && !hiddenSettings.contains(ACTIONS)
        && allowedSetting(ACTIONS)) {
      return true;
    }
    return getFilteredSettings().contains(setting);
  }

  /**
   * Filter settings based on device and the focused node. Filter out the settings turned off by
   * users in selector preferences.
   */
  @VisibleForTesting
  ImmutableList<Setting> getFilteredSettings() {
    ArrayList<Setting> filtered = new ArrayList<>();
    @Nullable AccessibilityNodeInfoCompat node =
        accessibilityFocusMonitor.getAccessibilityFocus(false);

    if (SelectorGroupManager.isSupported()) {
      for (String itemId : SelectorGroupManager.currentGroupItems(context)) {
        Setting setting = SelectorGroupManager.settingForItem(context, itemId);
        if (setting != null
            && !hiddenSettings.contains(setting)
            && allowedSetting(setting, node)) {
          filtered.add(setting);
        }
      }
    } else {
      for (Setting setting : orderedSettings()) {
        if (hiddenSettings.contains(setting)) {
          continue;
        }
        if (allowedSetting(setting, node)) {
          filtered.add(setting);
        }
      }
    }
    if (NavigationMode.isModeTwo(context)
        && !hiddenSettings.contains(Setting.GRANULARITY_DEFAULT)
        && !filtered.contains(Setting.GRANULARITY_DEFAULT)) {
      filtered.add(0, Setting.GRANULARITY_DEFAULT);
    }
    return ImmutableList.copyOf(filtered);
  }

  @Nullable private String orderedSettingsSource;
  private ImmutableList<Setting> orderedSettings = SELECTOR_SETTINGS;

  private ImmutableList<Setting> orderedSettings() {
    String saved = prefs.getString(ItemOrder.READING_CONTROLS_KEY, null);
    if (saved == null) {
      return SELECTOR_SETTINGS;
    }
    if (!saved.equals(orderedSettingsSource)) {
      orderedSettings = orderSettings(context, ItemOrder.stored(saved));
      orderedSettingsSource = saved;
    }
    return orderedSettings;
  }

  public static ImmutableList<Setting> orderSettings(Context context, List<String> keys) {
    Map<String, Setting> byKey = new HashMap<>();
    List<String> defaults = new ArrayList<>();
    for (Setting setting : SELECTOR_SETTINGS) {
      String key = context.getString(setting.prefKeyResId);
      byKey.put(key, setting);
      defaults.add(key);
    }
    ImmutableList.Builder<Setting> builder = ImmutableList.builder();
    for (String key : ItemOrder.ordered(keys, defaults)) {
      builder.add(byKey.get(key));
    }
    return builder.build();
  }

  public static List<String> defaultOrderKeys(Context context) {
    List<String> keys = new ArrayList<>();
    for (Setting setting : SELECTOR_SETTINGS) {
      keys.add(context.getString(setting.prefKeyResId));
    }
    return keys;
  }

  /** Announces the quick menu item or action, and the usage hint. */
  private void announceSetting(
      EventId eventId, @Nullable CharSequence announcement, @Nullable String hint) {
    if (!TextUtils.isEmpty(announcement)) {
      if (!TextUtils.isEmpty(hint)) {
        pipeline.returnFeedback(
            eventId, ProcessorAccessibilityHints.selectorEventToHint(hint, context, compositor));
      }
      pipeline.returnFeedback(
          eventId,
          Feedback.speech(
              announcement,
              SpeakOptions.create()
                  .setQueueMode(SpeechController.QUEUE_MODE_INTERRUPT)
                  .setFlags(
                      FeedbackItem.FLAG_NO_HISTORY
                          | FeedbackItem.FLAG_FORCE_FEEDBACK_ALL
                          | FeedbackItem.FLAG_SKIP_DUPLICATE)));
      selectorEventNotifier.onSelectorSettingAnnounced(announcement);
    }
  }

  /**
   * Returns the usage hint for choosing another reading control, for when the selected one can't
   * be used: a line for each action with its gesture, such as "Next reading control: Swipe down
   * then up".
   */
  @NonNull
  private String getSelectSettingGestures() {
    return actionLines(
        R.string.shortcut_value_select_previous_setting,
        R.string.shortcut_value_select_next_setting);
  }

  /**
   * Returns the usage hint when selecting or changing a setting: a line for each action with its
   * gesture, such as "Move reading control down or forward: Swipe down".
   */
  private String getAdjustSelectedSettingGestures() {
    if (adjustingByCommand) {
      // The command ran without selecting the reading control, so its gestures don't apply.
      return "";
    }
    return actionLines(
        R.string.shortcut_value_selected_setting_previous_action,
        R.string.shortcut_value_selected_setting_next_action);
  }

  /**
   * Returns a line for each of two gesture actions, named from translated action titles and
   * gesture names, or the gesture settings for an action with no gesture.
   */
  private String actionLines(@StringRes int firstAction, @StringRes int secondAction) {
    return GestureHints.actionLine(context, gestureMapping, firstAction)
        + "\n"
        + GestureHints.actionLine(context, gestureMapping, secondAction);
  }

  /**
   * Returns the usage hint when selecting a typo granularity like "swipe up or swipe down to start
   * spell check"
   */
  private String getNavigateTypoGestures() {
    String adjustSelectedSettingsGestureNames = getAdjustSelectedSettingGestureNames();
    if (adjustSelectedSettingsGestureNames.isEmpty()) {
      // There is no gesture to navigate typo.
      return context.getString(R.string.no_navigate_typo_gesture);
    }
    return context.getString(R.string.adjust_typo_hint, adjustSelectedSettingsGestureNames);
  }

  /**
   * Returns the usage hint when selected setting is a granularity, like "swipe up or swipe down to
   * read by word."
   */
  private String getAdjustSelectedGranularityGestures(Granularity granularity) {
    String cursorGranularity =
        (granularity.setting == Setting.GRANULARITY_DEFAULT)
            ? context.getString(R.string.title_granularity_default)
            : context.getString(granularity.cursorGranularity.resourceId);
    // Screen-search has additional hint tell user the search keyword.
    if (granularity.setting == GRANULARITY_SEARCH) {
      CharSequence keyword = actorState.getSearchState().getLastKeyword();
      if (TextUtils.isEmpty(keyword)) {
        return gestureMapping.screenSearchNoKeywordHint().toString();
      }
      CharSequence keywordHint =
          keyword.length() < 15
              ? context.getString(R.string.screen_search_keyword_hint, keyword)
              : context.getString(R.string.screen_search_keyword_hint, keyword.subSequence(0, 15));
      return keywordHint
          + CompositorUtils.getSeparator()
          + getAdjustSelectedGranularityGestures(cursorGranularity);
    }
    return getAdjustSelectedGranularityGestures(cursorGranularity);
  }

  private String getAdjustSelectedGranularityGestures(String cursorGranularity) {
    String adjustSelectedSettingsGestureNames = getAdjustSelectedSettingGestureNames();
    if (adjustSelectedSettingsGestureNames.isEmpty()) {
      // There is no gesture to read by selected granularity.
      return context.getString(
          R.string.no_adjust_setting_gesture,
          Ascii.toLowerCase(context.getString(R.string.shortcut_selected_setting_next_action)));
    }
    return context.getString(
        R.string.adjust_granularity_hint,
        adjustSelectedSettingsGestureNames,
        Ascii.toLowerCase(cursorGranularity));
  }

  @NonNull
  private String getAdjustSelectedSettingGestureNames() {
    if (NavigationMode.isModeTwo(context)) {
      return context.getString(
          ReverseSwipeSettings.isEnabled(prefs)
              ? R.string.navigation_mode_two_reversed_adjust_hint
              : R.string.navigation_mode_two_adjust_hint);
    }
    String adjustSelectedSettingGestureNames = cachedAdjustSelectedSettingGestureNames;
    if (adjustSelectedSettingGestureNames == null) {
      List<String> rawNames =
          gestureMapping.getGestureTextsFromActionKeys(
              context.getString(R.string.shortcut_value_selected_setting_previous_action),
              context.getString(R.string.shortcut_value_selected_setting_next_action));
      if (rawNames.isEmpty()) {
        adjustSelectedSettingGestureNames = "";
      } else if (rawNames.size() == 1) {
        adjustSelectedSettingGestureNames = Ascii.toLowerCase(rawNames.get(0));
      } else {
        adjustSelectedSettingGestureNames =
            context.getString(
                R.string.gesture_1_or_2,
                Ascii.toLowerCase(rawNames.get(0)),
                Ascii.toLowerCase(rawNames.get(1)));
      }
      cachedAdjustSelectedSettingGestureNames = adjustSelectedSettingGestureNames;
    }
    return adjustSelectedSettingGestureNames;
  }

  static Speech.Action actionForRepeatAndTranslate(boolean isNext) {
    return isNext ? Speech.Action.TRANSLATE_LAST : Speech.Action.REPEAT_LAST;
  }

  @VisibleForTesting
  static boolean performCopyModeAction(
      Context context, AccessibilityNodeInfoCompat node, boolean isNext) {
    List<String> parts = CopyTextUtils.getFocusedTextItems(node);
    String text = TextUtils.join("\n", parts);
    if (TextUtils.isEmpty(text)) {
      return false;
    }
    return isNext
        ? ClipboardUtils.copyToClipboard(context, text)
        : ClipboardUtils.appendToClipboard(context, text);
  }

  /** Change the value of the selected setting or scroll forward/backard of the seeker. */
  public void adjustSelectedSetting(EventId eventId, boolean isNext) {
    applyPendingSwitch();
    clearEditTextActionsRestore();
    CustomReadingControls.@Nullable Control customControl = currentCustomControl();
    if (customControl != null) {
      String action = isNext ? customControl.getDownAction() : customControl.getUpAction();
      if (commandPerformer != null && !action.isEmpty()) {
        commandPerformer.perform(action, eventId);
      }
      return;
    }
    @Nullable ScriptReadingControl scriptControl = currentScriptControl(Scripts.readingControls());
    if (scriptControl != null) {
      scriptControl.adjust(isNext);
      return;
    }
    Setting currentSetting = getCurrentSetting(context, prefs);
    if (isContextualSetting(currentSetting)
        && currentSetting != Setting.SMART_CONTEXT_GESTURES
        && !accessibilityFocusMonitor.hasAccessibilityFocus(/* useInputFocusIfEmpty= */ false)) {
      restoreSetting();
      currentSetting = getCurrentSetting(context, prefs);
    }
    if (!ACTIONS.equals(currentSetting)) {
      // Log for ACTION is counted when double-tapping.
      analytics.onSelectorActionEvent(currentSetting);
    }

    adjustSettingInternal(eventId, currentSetting, isNext);
  }

  private void adjustSettingInternal(EventId eventId, Setting currentSetting, boolean isNext) {
    switch (currentSetting) {
      case SMART_CONTEXT_GESTURES -> {
        TalkBackService service = TalkBackService.getInstance();
        if (service != null) SmartContextGestures.perform(service, isNext);
        return;
      }
      case REPEAT_AND_TRANSLATE -> {
        pipeline.returnFeedback(
            eventId,
            Feedback.part()
                .setSpeech(Speech.create(actionForRepeatAndTranslate(isNext))));
        return;
      }
      case COPY_MODE -> {
        AccessibilityNodeInfoCompat node =
            accessibilityFocusMonitor.getAccessibilityFocus(/* useInputFocusIfEmpty= */ true);
        boolean append = !isNext;
        boolean copied = performCopyModeAction(context, node, isNext);
        pipeline.returnFeedback(
            eventId,
            Feedback.speech(
                context.getString(
                    copied
                        ? (append ? R.string.selector_copy_mode_appended
                            : R.string.selector_copy_mode_copied)
                        : R.string.copy_focused_nothing_to_copy)));
        return;
      }
      case LIVE_RECOGNITION -> {
        liveRecognitionArmed = true;
        requestServiceHandlesDoubleTap(eventId, true);
        announceSetting(eventId, LiveRecognition.step(context, isNext),
            context.getString(R.string.live_recognition_hint));
        return;
      }
      case SPEECH_RATE -> {
        // TODO: Increase speech rate when swipe-up is assigned to the selected setting's
        // previous action, which will be the default assignment.
        changeSpeechRate(eventId, NavigationMode.isModeTwo(context) ? isNext : !isNext);
        return;
      }
      case LANGUAGE -> {
        changeLanguage(eventId, isNext);
        return;
      }
      case VERBOSITY -> {
        changeVerbosity(eventId, isNext);
        return;
      }
      case PUNCTUATION -> {
        cycleSpeakPunctuationVerbosity(eventId, TalkBackAnalytics.TYPE_SELECTOR, isNext);
        return;
      }
      case EMOJI -> {
        cycleEmojiSpeech(eventId, isNext);
        return;
      }
      case KEYBOARD_ECHO_ON_SCREEN,
          KEYBOARD_ECHO_PHYSICAL -> {
        cycleKeyboardEcho(eventId, keyboardEchoInput(currentSetting), isNext);
        return;
      }
      case FORMATTING -> {
        toggleTextFormatting(eventId);
        return;
      }
      case HIDE_SCREEN -> {
        showOrHideScreen(eventId);
        return;
      }
      case AUDIO_FOCUS -> {
        switchOnOrOffAudioDucking(eventId);
        return;
      }
      case SCROLLING_SEQUENTIAL -> {
        scrollForwardBackward(eventId, NavigationMode.isModeTwo(context) ? !isNext : isNext);
        return;
      }
      case CHANGE_ACCESSIBILITY_VOLUME -> {
        changeAccessibilityVolume(eventId, NavigationMode.isModeTwo(context) ? !isNext : isNext);
        return;
      }
      case MEDIA_VOLUME, CALL_VOLUME, RING_VOLUME, NOTIFICATION_VOLUME, ALARM_VOLUME -> {
        changeStreamVolume(eventId, currentSetting, isNext);
        return;
      }
      case SOUND_MODE -> {
        String displayText = SoundModeControl.change(context, isNext);
        announceSetting(eventId, displayText, getAdjustSelectedSettingGestures());
        showQuickMenuActionOverlay(eventId, displayText);
        return;
      }
      case AUTO_TRANSLATION -> {
        switchOnOrOffAutoTranslation(eventId);
        return;
      }
      case CHANGE_BRIGHTNESS -> {
        boolean increase =
            adjustingByCommand
                ? isNext
                : (NavigationMode.isModeTwo(context) ? isNext : !isNext);
        changeBrightness(eventId, /* increase= */ increase);
        return;
      }
      case CHANGE_LIFT_TO_ACTIVATE -> {
        changeLiftToActivate(eventId, isNext);
        return;
      }
      case WRAP_AROUND -> {
        switchWrapAroundOnOrOff(eventId);
        return;
      }
      case CONTROL_TELLING_TIME -> {
        switchTellingTimeOnOrOff(eventId);
        return;
      }
      case SWITCH_TTS_ENGINE -> {
        changeTtsEngine(eventId, isNext);
        return;
      }
      case SPEECH_VOLUME -> {
        changeSpeechVolume(eventId, NavigationMode.isModeTwo(context) ? isNext : !isNext);
        return;
      }
      case SPEECH_STREAM -> {
        cycleSpeechStream(eventId, NavigationMode.isModeTwo(context) ? isNext : !isNext);
        return;
      }
      case VERTICAL_NAVIGATION -> {
        moveVertically(eventId, isNext);
        return;
      }
      case SWITCH_VOICE_PROFILE -> {
        changeVoiceProfile(eventId, isNext, getAdjustSelectedSettingGestures());
        return;
      }
      case GESTURE_PROFILE -> {
        changeGestureProfile(eventId, isNext, getAdjustSelectedSettingGestures());
        return;
      }
      case GRANULARITY -> {
        // Granularity is phased out. Assigns to the character setting.
        updateSettingPref(context, GRANULARITY_CHARACTERS);
        adjustSelectedSetting(eventId, isNext);
        return;
      }
      case GRANULARITY_HEADINGS,
          GRANULARITY_WORDS,
          GRANULARITY_PARAGRAPHS,
          GRANULARITY_CHARACTERS,
          GRANULARITY_LINES,
          GRANULARITY_LINKS,
          GRANULARITY_CONTROLS,
          GRANULARITY_WEB_LANDMARKS,
          GRANULARITY_WEB_BUTTONS,
          GRANULARITY_WEB_CHECKBOXES,
          GRANULARITY_WEB_EDITFIELDS,
          GRANULARITY_WEB_FOCUSABLES,
          GRANULARITY_WEB_H1,
          GRANULARITY_WEB_H2,
          GRANULARITY_WEB_H3,
          GRANULARITY_WEB_H4,
          GRANULARITY_WEB_H5,
          GRANULARITY_WEB_H6,
          GRANULARITY_WEB_GRAPHICS,
          GRANULARITY_WEB_LISTS,
          GRANULARITY_WEB_LISTITEMS,
          GRANULARITY_WEB_TABLES,
          GRANULARITY_WEB_COMBOBOXES,
          GRANULARITY_WEB_VISITED_LINKS,
          GRANULARITY_WEB_UNVISITED_LINKS,
          GRANULARITY_WEB_RADIOS,
          GRANULARITY_WINDOWS,
          GRANULARITY_CONTAINERS,
          GRANULARITY_SEARCH,
          GRANULARITY_ROW_COLUMN,
          GRANULARITY_ROW,
          GRANULARITY_COLUMN,
          GRANULARITY_DEFAULT -> {
        {
          List<Granularity> granularities = Granularity.getFromSetting(currentSetting);
          if (granularities.isEmpty()) {
            return;
          }

          for (Granularity granularity : granularities) {
            if (!Granularity.isValid(granularity, actorState)) {
              continue;
            }
            moveAtGranularity(eventId, granularity, isNext);
            return;
          }
          showGranularityNotSupported(eventId, granularities.get(0));
        }
        return;
      }
      case ACTIONS -> {
        changeAction(eventId, isNext);
        return;
      }
      case ADJUSTABLE_WIDGET -> {
        handleAdjustable(eventId, NavigationMode.isModeTwo(context) ? !isNext : isNext);
        return;
      }
      case GRANULARITY_TYPO -> {
        navigateTypo(eventId, isNext);
        return;
      }
      case CLIPBOARD_HISTORY -> {
        changeClipboardEntry(eventId, isNext);
        return;
      }
    }
  }

  private void showGranularityNotSupported(EventId eventId, Granularity granularity) {
    String text = "";
    if (granularity.granularityType == GRANULARITY_FOR_NATIVE_NODE) {
      text =
          context.getString(
              R.string.native_granularity_not_supported,
              context.getString(granularity.cursorGranularity.resourceId));
    }
    if (!TextUtils.isEmpty(text)) {
      pipeline.returnFeedback(eventId, Feedback.speech(text));
    }
  }

  /**
   * Toggles the chosen live recognition mode, if the reading control was chosen or adjusted since
   * focus last moved.
   */
  public boolean activateLiveRecognition() {
    if (!liveRecognitionArmed || scriptControlKey != null
        || getCurrentSetting(context) != Setting.LIVE_RECOGNITION) {
      return false;
    }
    LiveRecognition.toggle(context);
    return true;
  }

  /**
   * Pastes the clipboard history's text said last, if the reading control was chosen or adjusted
   * since focus last moved.
   */
  public boolean activateClipboardHistory() {
    if (!clipboardHistoryArmed || scriptControlKey != null
        || getCurrentSetting(context) != Setting.CLIPBOARD_HISTORY) {
      return false;
    }
    return pasteClipboardEntry();
  }

  public boolean hasSelectedCustomAction() {
    return currentActionId != null
        && currentActionId.itemId() != AccessibilityNodeInfoCompat.ACTION_CLICK;
  }

  /** Activate the currently selected action in the actions setting. */
  public void activateCurrentAction(EventId eventId) {
    if (currentActionId != null && currentActionId.itemId() == R.id.edittext_breakout_dictate
        && SandflyDictation.stopTextRecording()) {
      return;
    }
    applyPendingSwitch();
    if (!accessibilityFocusMonitor.hasAccessibilityFocus(/* useInputFocusIfEmpty= */ false)) {
      return;
    }

    // Check if the SwitchPreference is on for ACTION setting.
    if (!prefs.getBoolean(
        context.getString(ACTIONS.prefKeyResId),
        context.getResources().getBoolean(ACTIONS.defaultValueResId))) {
      pipeline.returnFeedback(
          eventId, Feedback.speech(context.getString(R.string.actions_setting_not_enabled)));
      return;
    }

    @Nullable AccessibilityNodeInfoCompat node =
        accessibilityFocusMonitor.getAccessibilityFocus(false);
    if (node == null) {
      return;
    }
    if (!performActionOnNodeOrAncestor(eventId, node)) {
      pipeline.returnFeedback(
          eventId,
          Feedback.Part.builder()
              .setSpeech(
                  Speech.builder()
                      .setAction(Speech.Action.SPEAK)
                      .setText(context.getString(R.string.action_not_supported))
                      .setHintSpeakOptions(
                          SpeechController.SpeakOptions.create()
                              .setFlags(FeedbackItem.FLAG_NO_HISTORY))
                      .setHint(context.getString(R.string.hint_select_action))
                      .build()));
    }
  }

  /**
   * Perform the selected action on this node or its parents. Starting from this node, this function
   * will search up to find a node which has qualified actions. If the node found has the selected
   * action, the action will be performed and return true. Otherwise, this function will return
   * false.
   *
   * @param eventId An event id that can be used to track performance through later stages.
   * @param node The current node.
   * @return If the node found has the selected action, the action will be performed and return
   *     true. Otherwise, it will return false.
   */
  private boolean performActionOnNodeOrAncestor(
      EventId eventId, @Nullable AccessibilityNodeInfoCompat node) {
    if (node == null) {
      return false;
    }

    // Always perform click action on the node.
    if (currentActionId.itemId() == AccessibilityNodeInfoCompat.ACTION_CLICK) {
      pipeline.returnFeedback(eventId, Feedback.focus(CLICK_NODE).setTarget(node));
      return true;
    }

    List<ContextMenuItem> menuItems =
        nodeMenuCreator.getNodeMenuByRule(
            RULE_CUSTOM_ACTION, context, node, /* includeAncestors= */ true);
    if (menuItems.isEmpty()) {
      return false;
    }

    Optional<ContextMenuItem> item =
        menuItems.stream()
            .filter(i -> i.getContextMenuItemId().equals(currentActionId))
            .findFirst();
    if (item.isPresent()) {
      analytics.onSelectorActionEvent(getCurrentSetting(context, prefs));
      // Telegram-based apps run some actions, such as Message options, and still return false, so
      // an offered action counts as supported whatever the app returns.
      if (!item.get().onClickPerformed()) {
        LogUtils.w(TAG, "The app returned false for action %s", currentActionId);
      }
      return true;
    } else {
      return false;
    }
  }

  private void resetActionMenuToDefault() {
    currentActionId =
        ContextMenuItemId.create(
            AccessibilityNodeInfoCompat.ACTION_CLICK,
            context.getString(R.string.shortcut_perform_click_action));
  }

  private void handleAdjustable(EventId eventId, boolean isNext) {
    pipeline.returnFeedback(
        eventId, Feedback.adjustValue(isNext ? DECREASE_VALUE : INCREASE_VALUE));
  }

  private void navigateTypo(EventId eventId, boolean isNext) {
    // Sets granularity and locks navigate within the focused node.
    // When using braille keyboard, accessibility focus is null so use input focus.
    pipeline.returnFeedback(
        eventId, Feedback.navigateTypo(isNext, /* useInputFocusIfEmpty= */ true));
  }

  /**
   * Says the next or previous text of the clipboard history, newest first, which double-tap then
   * pastes into the edit box.
   */
  private void changeClipboardEntry(EventId eventId, boolean isNext) {
    List<String> entries =
        ScreenMonitor.isDeviceLocked(context) ? List.of() : ClipboardHistory.getEntries();
    boolean wrap =
        SharedPreferencesUtils.getBooleanPref(
            prefs,
            context.getResources(),
            R.string.pref_wrap_around_key,
            R.bool.pref_wrap_around_default);
    @Nullable String before = clipboardHistorySetting.getChosen();
    @Nullable String text = clipboardHistorySetting.step(entries, isNext, wrap);
    if (text == null) {
      clipboardHistoryArmed = false;
      requestServiceHandlesDoubleTap(eventId, false);
      announceSetting(eventId, context.getString(R.string.clipboard_history_empty), null);
      return;
    }
    clipboardHistoryArmed = true;
    requestServiceHandlesDoubleTap(eventId, true);
    announceSetting(
        eventId,
        ClipboardHistoryDialog.shortened(text),
        context.getString(R.string.clipboard_history_hint));
    if (!wrap && before != null && before.equals(text)) {
      // With Wrap around off, the first or last text is said again, with the end sound.
      pipeline.returnFeedback(eventId, Feedback.sound(R.raw.navigation_boundary));
    }
  }

  /** Pastes the clipboard history's text said last into the edit box with focus. */
  private boolean pasteClipboardEntry() {
    @Nullable String text = clipboardHistorySetting.getChosen();
    @Nullable AccessibilityNodeInfoCompat editBox = clipboardHistorySetting.editBox(null);
    if (text == null
        || editBox == null
        || !(context instanceof AccessibilityService service)
        || ScreenMonitor.isDeviceLocked(context)) {
      return false;
    }
    return ClipboardHistoryDialog.pasteEntry(service, editBox.unwrap(), text);
  }

  /** Moves to the next or previous at specific granularity. */
  private void moveAtGranularity(EventId eventId, Granularity granularity, boolean isNext) {
    // Sets granularity and locks navigate within the focused node.
    pipeline.returnFeedback(eventId, Feedback.granularity(granularity.cursorGranularity));

    Setting setting = Granularity.getSettingFromCursorGranularity(granularity.cursorGranularity);
    boolean result =
        pipeline.returnFeedback(
            eventId,
            Feedback.focusDirection(isNext ? SEARCH_FOCUS_FORWARD : SEARCH_FOCUS_BACKWARD)
                .setInputMode(INPUT_MODE_TOUCH)
                .setGranularity(granularity.cursorGranularity.isMicroGranularity()
                    ? granularity.cursorGranularity : null)
                .setToWindow(setting.equals(GRANULARITY_WINDOWS))
                .setToContainer(setting.equals(GRANULARITY_CONTAINERS))
                .setDefaultToInputFocus(true)
                .setScroll(true)
                .setWrap(true));
    if (!result) {
      pipeline.returnFeedback(eventId, Feedback.sound(R.raw.navigation_boundary));
    }
    selectorEventNotifier.onSelectorGranularityAdjusted();
  }

  public void changeSpeechRate(EventId eventId, boolean isIncrease) {
    pipeline.returnFeedback(
        eventId, Feedback.speechRate(isIncrease ? Action.INCREASE_RATE : Action.DECREASE_RATE));
    String displayText =
        context.getString(
            R.string.template_speech_rate_change,
            actorState.getSpeechRateState().getSpeechRatePercentage());
    announceSetting(eventId, displayText, getAdjustSelectedSettingGestures());
    showQuickMenuActionOverlay(eventId, displayText);
  }

  public boolean changeSpeechPitch(
      EventId eventId, boolean isIncrease, SpeechRateAndPitchActor speechRateAndPitchActor) {
    boolean changed = speechRateAndPitchActor.changeSpeechPitch(isIncrease);
    String feedbackString;
    if (changed) {
      feedbackString =
          context.getString(
              isIncrease ? R.string.speech_pitch_increase : R.string.speech_pitch_decrease);
    } else {
      feedbackString =
          context.getString(
              isIncrease ? R.string.speech_pitch_maximum : R.string.speech_pitch_minimum);
    }
    pipeline.returnFeedback(
        eventId,
        Feedback.speech(
            feedbackString,
            SpeakOptions.create()
                .setQueueMode(SpeechController.QUEUE_MODE_INTERRUPT)
                .setFlags(FeedbackItem.FLAG_NO_HISTORY | FeedbackItem.FLAG_FORCE_FEEDBACK_ALL)));
    if (!actorState.getDimScreen().isDimmingEnabled()) {
      pipeline.returnFeedback(
          eventId,
          Feedback.showSelectorUI(
              SELECTOR_ITEM_ACTION_OVERLAY, feedbackString, /* showIcon= */ false));
    }
    return changed;
  }

  /**
   * Moves to the item below or above the focused one, past the other items of its row, and scrolls
   * the list when there is none on screen. Used by the Vertical navigation reading control and the
   * Move to item below and Move to item above commands, which leave the selected reading control
   * as it is.
   */
  public void onAccessibilityEvent(AccessibilityEvent event) {
    verticalNavigator.onAccessibilityEvent(event);
  }

  public void moveVertically(EventId eventId, boolean isNext) {
    verticalNavigator.move(eventId, isNext);
  }

  private void changeSpeechVolume(EventId eventId, boolean increase) {
    boolean announce = volumeMonitor.canAnnounceVolumeChange();
    int volume = SpeechVolumeControl.change(context, prefs, increase);
    String announcement = context.getString(R.string.selector_speech_volume_value, volume);
    if (announce) {
      announceVolumeSetting(eventId, announcement);
    }
    showQuickMenuActionOverlay(eventId, announcement);
  }

  public void cycleSpeechStream(EventId eventId, boolean forward) {
    String next = SpeechStreamSelection.next(
        FailoverTextToSpeech.chosenSpeechStream(prefs), forward);
    prefs.edit().putString(FailoverTextToSpeech.PREF_SPEECH_STREAM_KEY, next).apply();
    int label = switch (next) {
      case FailoverTextToSpeech.STREAM_VALUE_MEDIA -> R.string.speech_stream_media;
      case FailoverTextToSpeech.STREAM_VALUE_RING -> R.string.speech_stream_ring;
      default -> R.string.speech_stream_accessibility;
    };
    String announcement = context.getString(label);
    announceSetting(eventId, announcement, getAdjustSelectedSettingGestures());
    showQuickMenuActionOverlay(eventId, announcement);
  }

  private void changeTtsEngine(EventId eventId, boolean isNext) {
    // The engine of a voice profile in use is set in the profile, so changing Meridian default's
    // engine would do nothing.
    if (VoiceProfiles.isProfileActive()) {
      String displayText = context.getString(R.string.speech_engine_unavailable_with_profile);
      announceSetting(eventId, displayText, getSelectSettingGestures());
      showQuickMenuActionOverlay(eventId, displayText);
      return;
    }
    List<String> engines =
        FailoverTextToSpeech.getInstalledTtsEngines(context);
    if (engines.size() <= 1) {
      String displayText =
          engines.size() == 1
              ? context.getString(R.string.title_selector_switch_tts_engine)
                  + ": "
                  + FailoverTextToSpeech.getEngineDisplayName(context, engines.get(0))
              : context.getString(R.string.title_selector_switch_tts_engine);
      announceSetting(eventId, displayText, getSelectSettingGestures());
      showQuickMenuActionOverlay(eventId, displayText);
      return;
    }

    int currentIndex = engines.indexOf(FailoverTextToSpeech.getSelectedEngine(context));
    int nextIndex =
        (currentIndex < 0)
            ? (isNext ? 0 : engines.size() - 1)
            : Math.floorMod(currentIndex + (isNext ? 1 : -1), engines.size());
    String nextEngine = engines.get(nextIndex);
    prefs.edit().putString(context.getString(R.string.pref_tts_engine_key), nextEngine).apply();

    String displayText = FailoverTextToSpeech.getEngineDisplayName(context, nextEngine);
    announceSetting(eventId, displayText, getSelectSettingGestures());
    showQuickMenuActionOverlay(eventId, displayText);
  }

  /**
   * Changes to the previous or next voice profile from a gesture or keyboard shortcut, with
   * Meridian's default first.
   */
  public void changeVoiceProfile(EventId eventId, boolean isNext) {
    changeVoiceProfile(eventId, isNext, /* hint= */ null);
  }

  /**
   * Changes to the previous or next voice profile, with Meridian's default first, or says there are
   * none to change to.
   */
  private void changeVoiceProfile(EventId eventId, boolean isNext, @Nullable String hint) {
    if (VoiceProfiles.ids(prefs).isEmpty()) {
      String displayText = context.getString(R.string.no_voice_profiles);
      announceSetting(eventId, displayText, hint);
      showQuickMenuActionOverlay(eventId, displayText);
      return;
    }
    String nextId = VoiceProfiles.adjacentId(prefs, isNext);
    prefs.edit().putString(VoiceProfiles.PREF_ACTIVE, nextId).apply();

    String displayText = VoiceProfileNames.nameOf(context, prefs, nextId);
    announceSetting(eventId, displayText, hint);
    showQuickMenuActionOverlay(eventId, displayText);
  }

  private void changeGestureProfile(EventId eventId, boolean isNext, @Nullable String hint) {
    String displayText;
    if (GestureProfiles.read(prefs).isEmpty()) {
      displayText = context.getString(R.string.no_gesture_profiles);
    } else {
      String name =
          GestureProfiles.select(context, prefs, GestureProfiles.adjacentId(prefs, isNext));
      displayText = name != null ? name : context.getString(R.string.no_gesture_profiles);
    }
    announceSetting(eventId, displayText, hint);
    showQuickMenuActionOverlay(eventId, displayText);
  }

  public boolean selectGestureProfile(EventId eventId, String id) {
    @Nullable String name = GestureProfiles.select(context, prefs, id);
    if (name == null) {
      return false;
    }
    announceSetting(eventId, name, /* hint= */ null);
    showQuickMenuActionOverlay(eventId, name);
    return true;
  }

  /** Changes to the previous or next installed language. */
  private void changeLanguage(EventId eventId, boolean isNext) {
    // The reading control is hidden while a voice profile is in use, but it stays selected if the
    // profile was chosen in settings.
    if (VoiceProfiles.isProfileActive()) {
      String displayText = context.getString(R.string.spoken_language_unavailable_with_profile);
      announceSetting(eventId, displayText, getSelectSettingGestures());
      showQuickMenuActionOverlay(eventId, displayText);
      return;
    }
    pipeline.returnFeedback(eventId, Feedback.language(isNext ? NEXT_LANGUAGE : PREVIOUS_LANGUAGE));
    announceSetting(
        eventId,
        actorState.getLanguageState().getCurrentLanguageString(),
        getAdjustSelectedSettingGestures());
    showQuickMenuActionOverlay(eventId, actorState.getLanguageState().getCurrentLanguageString());
  }

  /** Set the current verbosity preset to the previous or next verbosity preset. */
  private void changeVerbosity(EventId eventId, boolean isNext) {
    List<String> verbosities =
        Arrays.asList(context.getResources().getStringArray(R.array.pref_verbosity_preset_values));
    int verbositiesSize = verbosities.size();
    if (verbositiesSize == 0) {
      return;
    }

    // Get the index of the current verbosity preset.
    String verbosityPresetKey = context.getString(R.string.pref_verbosity_preset_key);
    String currentVerbosity =
        prefs.getString(
            verbosityPresetKey, context.getString(R.string.pref_verbosity_preset_value_default));
    int index = verbosities.indexOf(currentVerbosity);

    // Change the verbosity preset.
    if (isNext) {
      index++;
      if (index >= verbositiesSize || index < 0) {
        // User has reached end of list so wrap to start of list.
        index = 0;
      }
    } else { // Choose previous preset.
      index--;
      if (index >= verbositiesSize || index < 0) {
        // User has reached start of list so wrap to end of list.
        index = verbositiesSize - 1;
      }
    }

    String newVerbosity = verbosities.get(index);
    analytics.onManuallyChangeSetting(verbosityPresetKey, TalkBackAnalytics.TYPE_SELECTOR);
    prefs.edit().putString(verbosityPresetKey, newVerbosity).apply();
    // Announce new preset. If the TalkBackVerbosityPreferencesActivity fragment is visible,
    // the fragment's OnSharedPreferenceChangeListener.onSharedPreferenceChanged will also call this
    // method. SpeechController will then deduplicate the announcement event so only one is spoken.
    announceSetting(
        eventId,
        VerbosityPreferences.getVerbosityChangeAnnouncement(newVerbosity, context),
        getAdjustSelectedSettingGestures());
    showQuickMenuActionOverlay(
        eventId, VerbosityPreferences.verbosityValueToName(newVerbosity, context));
  }

  /** Moves how emoji are read to the next or previous choice of the Emoji setting. */
  private void cycleEmojiSpeech(EventId eventId, boolean isNext) {
    String[] values = context.getResources().getStringArray(R.array.pref_emoji_speech_values);
    String[] entries = context.getResources().getStringArray(R.array.pref_emoji_speech_entries);
    String current =
        SharedPreferencesUtils.getStringPref(
            prefs,
            context.getResources(),
            R.string.pref_emoji_speech_key,
            R.string.pref_emoji_speech_default);
    int index = Math.max(0, Arrays.asList(values).indexOf(current));
    index = (index + (isNext ? 1 : values.length - 1)) % values.length;
    SharedPreferencesUtils.putStringPref(
        prefs, context.getResources(), R.string.pref_emoji_speech_key, values[index]);
    announceSetting(
        eventId,
        context.getString(R.string.emoji_speech_state, entries[index]),
        getAdjustSelectedSettingGestures());
    showQuickMenuActionOverlay(eventId, entries[index]);
  }

  /** Returns the way of typing whose keyboard echo a keyboard echo reading control changes. */
  private static TypingInput keyboardEchoInput(Setting setting) {
    return switch (setting) {
      case KEYBOARD_ECHO_PHYSICAL -> TypingInput.PHYSICAL_KEYBOARD;
      default -> TypingInput.ON_SCREEN_KEYBOARD;
    };
  }

  /** Moves the keyboard echo for {@code input} to the next or previous choice. */
  private void cycleKeyboardEcho(EventId eventId, TypingInput input, boolean isNext) {
    Resources res = context.getResources();
    int echo = KeyboardEchoSettings.cycle(prefs, res, input, isNext);
    announceSetting(
        eventId, KeyboardEchoSettings.state(res, input, echo), getAdjustSelectedSettingGestures());
    showQuickMenuActionOverlay(eventId, KeyboardEchoSettings.choiceName(res, echo));
  }

  /** Cycle the punctuation verbosity to the next value */
  public void cycleSpeakPunctuationVerbosity(EventId eventId, int triggerAction) {
    cycleSpeakPunctuationVerbosity(eventId, triggerAction, /* isNext= */ true);
  }

  /** Moves the punctuation verbosity to the next or previous value. */
  private void cycleSpeakPunctuationVerbosity(EventId eventId, int triggerAction, boolean isNext) {
    Resources res = context.getResources();
    int punctuationLevel =
        Integer.parseInt(
            SharedPreferencesUtils.getStringPref(
                prefs,
                res,
                R.string.pref_punctuation_verbosity,
                R.string.pref_punctuation_verbosity_default));
    analytics.onManuallyChangeSetting(
        res.getString(R.string.pref_punctuation_verbosity), triggerAction);
    String[] punctuationValues =
        context.getResources().getStringArray(R.array.pref_punctuation_values);
    punctuationLevel = ValueSteps.step(punctuationLevel, punctuationValues.length, isNext);
    String[] punctuationEntries =
        context.getResources().getStringArray(R.array.pref_punctuation_entries);
    SharedPreferencesUtils.putStringPref(
        prefs, res, R.string.pref_punctuation_verbosity, punctuationValues[punctuationLevel]);
    announceSetting(
        eventId,
        context.getString(R.string.punctuation_state, punctuationEntries[punctuationLevel]),
        getAdjustSelectedSettingGestures());
    showQuickMenuActionOverlay(eventId, punctuationEntries[punctuationLevel]);
  }

  /** Validate the verbosity index and set verbosity string if necessary */
  public void changeVerbosity(EventId eventId, int newIndex) {
    List<String> verbosities =
        Arrays.asList(context.getResources().getStringArray(R.array.pref_verbosity_preset_values));
    if (newIndex >= verbosities.size() || newIndex < 0) {
      return;
    }

    // Get the index of the current verbosity preset.
    String verbosityPresetKey = context.getString(R.string.pref_verbosity_preset_key);
    String currentVerbosity =
        prefs.getString(
            verbosityPresetKey, context.getString(R.string.pref_verbosity_preset_value_default));
    int currentIndex = verbosities.indexOf(currentVerbosity);
    String newVerbosity = verbosities.get(newIndex);
    if (currentIndex != newIndex) {
      prefs.edit().putString(verbosityPresetKey, newVerbosity).apply();
    }
    announceSetting(
        eventId,
        VerbosityPreferences.getVerbosityChangeAnnouncement(newVerbosity, context),
        getAdjustSelectedSettingGestures());
  }

  private void toggleTextFormatting(EventId eventId) {
    Resources res = context.getResources();
    boolean textFormattingOn =
        SharedPreferencesUtils.getBooleanPref(
            prefs, res, R.string.pref_formatting_inline_key, R.bool.pref_formatting_inline_default);
    boolean toggleTextFormatting = !textFormattingOn;
    analytics.onManuallyChangeSetting(
        res.getString(R.string.pref_formatting_inline_key), TalkBackAnalytics.TYPE_SELECTOR);
    SharedPreferencesUtils.putBooleanPref(
        prefs, res, R.string.pref_formatting_inline_key, toggleTextFormatting);
    announceSetting(
        eventId,
        context.getString(
            R.string.text_formatting_state,
            toggleTextFormatting
                ? context.getString(R.string.value_on)
                : context.getString(R.string.value_off)),
        getAdjustSelectedSettingGestures());
    showQuickMenuActionOverlay(
        eventId, context.getString(toggleTextFormatting ? R.string.value_on : R.string.value_off));
  }

  /** Shows (brightens) or hides (dims) the screen. */
  private void showOrHideScreen(EventId eventId) {
    if (actorState.getDimScreen().isDimmingEnabled()) {
      // Brightens the screen.
      pipeline.returnFeedback(eventId, Feedback.dimScreen(BRIGHTEN));
      announceSetting(
          eventId,
          context.getString(R.string.screen_brightness_restored),
          getAdjustSelectedSettingGestures());
      showQuickMenuActionOverlay(eventId, context.getString(R.string.shortcut_disable_dimming));
    } else {
      // Dims the screen.
      pipeline.returnFeedback(eventId, Feedback.dimScreen(DIM));
      // TODO Speaks the usage hint when dim screen dialog is dismissed.
      showQuickMenuActionOverlay(eventId, context.getString(R.string.shortcut_enable_dimming));
    }
  }

  /** Switch on or off audio ducking. */
  private void switchOnOrOffAudioDucking(EventId eventId) {
    if (com.google.android.accessibility.utils.output.FailoverTextToSpeech.getSpeechAudioStream(context)
        != android.media.AudioManager.STREAM_ACCESSIBILITY) {
      announceSetting(
          eventId,
          context.getString(R.string.summary_audio_ducking_accessibility_stream_only),
          null);
      return;
    }
    Resources res = context.getResources();
    boolean audioFocusOn =
        SharedPreferencesUtils.getBooleanPref(
            prefs, res, R.string.pref_use_audio_focus_key, R.bool.pref_use_audio_focus_default);
    analytics.onManuallyChangeSetting(
        res.getString(R.string.pref_use_audio_focus_key), TalkBackAnalytics.TYPE_SELECTOR);
    SharedPreferencesUtils.putBooleanPref(
        prefs, res, R.string.pref_use_audio_focus_key, !audioFocusOn);
    announceSetting(
        eventId,
        context.getString(
            R.string.audio_focus_state,
            !audioFocusOn
                ? context.getString(R.string.value_on)
                : context.getString(R.string.value_off)),
        getAdjustSelectedSettingGestures());
    showQuickMenuActionOverlay(
        eventId, context.getString(!audioFocusOn ? R.string.value_on : R.string.value_off));
  }

  private void switchOnOrOffAutoTranslation(EventId eventId) {
    boolean on = !TranslationSettings.INSTANCE.auto(prefs);
    TranslationSettings.INSTANCE.setAuto(prefs, on);
    String state = context.getString(on ? R.string.value_on : R.string.value_off);
    announceSetting(
        eventId,
        context.getString(R.string.translation_auto_state, state),
        getAdjustSelectedSettingGestures());
    showQuickMenuActionOverlay(eventId, state);
  }

  /**
   * Perform scrolling to previous/next page. Lists that don't move for their scroll action get a
   * swipe instead.
   */
  private void scrollForwardBackward(EventId eventId, boolean isNext) {
    if (pageScroller != null) {
      pageScroller.scroll(eventId, /* forward= */ !isNext);
      return;
    }
    pipeline.returnFeedback(eventId, Feedback.focusDirection(isNext ? PREVIOUS_PAGE : NEXT_PAGE));
  }

  /** Stops a swipe that the Scroll reading control has waiting, such as when a key is pressed. */
  public void cancelPageScroll() {
    if (pageScroller != null) {
      pageScroller.cancel();
    }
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

          String displayText =
              context.getString(
                  value < prevValue
                      ? R.string.template_accessibility_volume_change_decrease
                      : R.string.template_accessibility_volume_change_increase,
                  percent);
          if (announceAccessibilityChange) {
            announceVolumeSetting(lastChangeAccessibilityEventId, displayText);
          }
          TalkBackUI.Item item =
              value < prevValue
                  ? Item.ITEM_ACCESSIBILITY_VOLUME_DECREASE
                  : Item.ITEM_ACCESSIBILITY_VOLUME_INCREASE;
          showQuickMenuActionOverlay(lastChangeAccessibilityEventId, displayText, item);

          handler.post(() -> volumeMonitor.removeVolumeChangedListener(a11yVolumeChangedListener));
        }
      };

  public void adjustSettingByCommand(EventId eventId, Setting setting, boolean isNext) {
    if (setting == null) {
      return;
    }
    adjustingByCommand = true;
    try {
      if (STREAM_VOLUMES.containsKey(setting)) {
        changeStreamVolume(eventId, setting, isNext);
      } else {
        adjustSettingInternal(eventId, setting, isNext);
      }
    } finally {
      adjustingByCommand = false;
    }
  }

  /** Raises or lowers the stream volume of {@code setting} one step and says the new volume. */
  private void changeStreamVolume(EventId eventId, Setting setting, boolean isNext) {
    boolean announce = volumeMonitor.canAnnounceVolumeChange();
    String displayText =
        StreamVolumeControl.change(
            context,
            STREAM_VOLUMES.get(setting).stream,
            /* lower= */ NavigationMode.isModeTwo(context) ? !isNext : isNext);
    if (announce) {
      announceVolumeSetting(eventId, displayText);
    }
    showQuickMenuActionOverlay(eventId, displayText);
  }

  /** The stream and title of a stream volume reading control. */
  private static final class StreamVolume {
    final int stream;
    @StringRes final int titleResId;

    StreamVolume(int stream, @StringRes int titleResId) {
      this.stream = stream;
      this.titleResId = titleResId;
    }
  }

  /** The stream volume reading controls, which change a volume without Shizuku. */
  private static final ImmutableMap<Setting, StreamVolume> STREAM_VOLUMES =
      ImmutableMap.of(
          Setting.MEDIA_VOLUME,
          new StreamVolume(AudioManager.STREAM_MUSIC, R.string.quick_settings_media_volume),
          Setting.CALL_VOLUME,
          new StreamVolume(AudioManager.STREAM_VOICE_CALL, R.string.quick_settings_call_volume),
          Setting.RING_VOLUME,
          new StreamVolume(AudioManager.STREAM_RING, R.string.quick_settings_ring_volume),
          Setting.NOTIFICATION_VOLUME,
          new StreamVolume(
              AudioManager.STREAM_NOTIFICATION, R.string.quick_settings_notification_volume),
          Setting.ALARM_VOLUME,
          new StreamVolume(AudioManager.STREAM_ALARM, R.string.quick_settings_alarm_volume));

  /** Perform Accessibility volume change. */
  public void changeAccessibilityVolume(EventId eventId, boolean decreaseVolume) {
    boolean announce = volumeMonitor.canAnnounceVolumeChange();
    boolean result =
        pipeline.returnFeedback(
            eventId,
            Feedback.adjustVolume(
                decreaseVolume ? DECREASE_VOLUME : INCREASE_VOLUME, STREAM_TYPE_ACCESSIBILITY));
    if (result) {
      refreshVolumeChangedListener(eventId, announce);
    } else {
      String displayText =
          atLimit(
              decreaseVolume
                  ? R.string.template_volume_change_minimum
                  : R.string.template_volume_change_maximum,
              context.getString(
                  R.string.tb_template_percent, String.valueOf(accessibilityVolumePercent())));
      if (announce) {
        announceVolumeSetting(eventId, displayText);
      }
      TalkBackUI.Item item =
          decreaseVolume
              ? Item.ITEM_ACCESSIBILITY_VOLUME_MINIMUM
              : Item.ITEM_ACCESSIBILITY_VOLUME_MAXIMUM;
      showQuickMenuActionOverlay(eventId, displayText, item);
    }
  }

  private void announceVolumeSetting(EventId eventId, String text) {
    if (volumeMonitor.canAnnounceVolumeChange() && !TextUtils.isEmpty(text)) {
      pipeline.returnFeedback(eventId, Feedback.speech(text, VolumeFeedback.speakOptions()));
      selectorEventNotifier.onSelectorSettingAnnounced(text);
    }
  }

  private void changeBrightness(EventId eventId, boolean increase) {
    String displayText;
    if (!ScreenBrightness.canWrite(context)) {
      displayText = context.getString(R.string.brightness_needs_permission);
      ScreenBrightness.requestWritePermission(context);
    } else if (ScreenBrightness.isAdaptive(context)) {
      displayText = context.getString(R.string.brightness_adaptive_on);
    } else if (ScreenBrightness.adjust(context, increase)) {
      displayText =
          context.getString(
              R.string.template_brightness_changed, ScreenBrightness.getPercent(context));
    } else {
      displayText =
          atLimit(
              increase
                  ? R.string.template_volume_change_maximum
                  : R.string.template_volume_change_minimum,
              context.getString(
                  R.string.template_brightness_changed, ScreenBrightness.getPercent(context)));
    }
    announceSetting(eventId, displayText, getAdjustSelectedSettingGestures());
    showQuickMenuActionOverlay(eventId, displayText);
  }

  private void changeLiftToActivate(EventId eventId, boolean isNext) {
    LiftToActivateMode current =
        LiftToActivateMode.fromPrefValue(
            prefs.getString(context.getString(R.string.pref_lift_to_activate_key), null));
    LiftToActivateMode updated = isNext ? current.next() : current.previous();
    prefs
        .edit()
        .putString(context.getString(R.string.pref_lift_to_activate_key), updated.getPrefValue())
        .apply();

    String modeName =
        context.getResources().getStringArray(R.array.pref_lift_to_activate_entries)[
            updated.ordinal()];
    String displayText = context.getString(R.string.template_lift_to_activate_changed, modeName);
    announceSetting(eventId, displayText, getAdjustSelectedSettingGestures());
    showQuickMenuActionOverlay(eventId, displayText);
  }

  /**
   * Says that a setting is at its lowest or highest, as {@code limitResId} does, followed by its
   * value, so that each swipe past the end still says what the setting is.
   */
  private String atLimit(@StringRes int limitResId, CharSequence value) {
    return context.getString(R.string.template_setting_limit, context.getString(limitResId), value);
  }

  private int accessibilityVolumePercent() {
    AudioManager audioManager = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
    int min =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.P
            ? audioManager.getStreamMinVolume(AudioManager.STREAM_ACCESSIBILITY)
            : 0;
    int max = audioManager.getStreamMaxVolume(AudioManager.STREAM_ACCESSIBILITY);
    int volume = audioManager.getStreamVolume(AudioManager.STREAM_ACCESSIBILITY);
    return max > min ? Math.round(100f * (volume - min) / (max - min)) : 100;
  }

  private void announcement(int resourceId) {
    announcement(context.getString(resourceId));
  }

  private void announcement(CharSequence text) {
    if (pipeline == null) {
      return;
    }
    pipeline.returnFeedback(
        EVENT_ID_UNTRACKED,
        Feedback.speech(
            text.toString(),
            SpeakOptions.create()
                .setQueueMode(SpeechController.QUEUE_MODE_INTERRUPT)
                .setFlags(
                    FeedbackItem.FLAG_NO_HISTORY
                        | FeedbackItem.FLAG_FORCE_FEEDBACK_ALL
                        | FeedbackItem.FLAG_SKIP_DUPLICATE)));
  }

  private void refreshVolumeChangedListener(EventId eventId, boolean announce) {
    lastChangeAccessibilityEventId = eventId;
    announceAccessibilityChange = announce;
    volumeMonitor.removeVolumeChangedListener(a11yVolumeChangedListener);
    volumeMonitor.addVolumeChangedListener(a11yVolumeChangedListener);
  }

  private void switchWrapAroundOnOrOff(EventId eventId) {
    boolean switchedValue =
        !SharedPreferencesUtils.getBooleanPref(
            prefs,
            context.getResources(),
            R.string.pref_wrap_around_key,
            R.bool.pref_wrap_around_default);
    SharedPreferencesUtils.putBooleanPref(
        prefs, context.getResources(), R.string.pref_wrap_around_key, switchedValue);
    announceSetting(
        eventId,
        context.getString(switchedValue ? R.string.wrap_around_on : R.string.wrap_around_off),
        getAdjustSelectedSettingGestures());
    showQuickMenuActionOverlay(
        eventId, context.getString(switchedValue ? R.string.value_on : R.string.value_off));
  }

  private void switchTellingTimeOnOrOff(EventId eventId) {
    analytics.onManuallyChangeSetting(
        context.getString(R.string.pref_speak_time_key), TalkBackAnalytics.TYPE_SELECTOR);

    boolean switchedValue =
        !SharedPreferencesUtils.getBooleanPref(
            prefs,
            context.getResources(),
            R.string.pref_speak_time_key,
            R.bool.pref_tell_time_default);
    SharedPreferencesUtils.putBooleanPref(
        prefs, context.getResources(), R.string.pref_speak_time_key, switchedValue);
    String announcementText;
    if (switchedValue) {
      announcementText = context.getString(R.string.speak_time_on);
    } else {
      announcementText = context.getString(R.string.speak_time_off);
    }
    announceSetting(eventId, announcementText, getAdjustSelectedSettingGestures());
    showQuickMenuActionOverlay(
        eventId, context.getString(switchedValue ? R.string.value_on : R.string.value_off));
  }

  private void changeAction(EventId eventId, boolean isNext) {
    CharSequence displayText;
    @Nullable AccessibilityNodeInfoCompat node =
        accessibilityFocusMonitor.getAccessibilityFocus(false);
    if (node != null) {
      List<ContextMenuItem> menuItems = new ArrayList<>();
      int currentActionIndex = populateActionItemsForNode(node, menuItems);
      // This could happen when the accessibility focused node changed.
      int actionSize = menuItems.size();
      if (actionSize == 0) {
        announceSetting(
            eventId, context.getString(R.string.no_action_available), getSelectSettingGestures());
        return;
      }
      final ContextMenuItem item;
      if (currentActionIndex == -1) {
        item = menuItems.get(0);
      } else {
        if (isNext) {
          item = menuItems.get((currentActionIndex + 1) % actionSize);
        } else {
          item = menuItems.get((currentActionIndex - 1 + actionSize) % actionSize);
        }
      }
      currentActionId = item.getContextMenuItemId();
      displayText = item.getTitle();

      if (currentActionId.itemId() == AccessibilityNodeInfoCompat.ACTION_CLICK) {
        requestServiceHandlesDoubleTap(eventId, false);
      } else {
        // Actions request FLAG_SERVICE_HANDLES_DOUBLE_TAP to allow triggering by double-tap.
        requestServiceHandlesDoubleTap(eventId, true);
      }

      if (displayText == null) {
        displayText = context.getString(R.string.value_unlabelled);
      }

      announceSetting(
          eventId,
          displayText,
          item.getItemId() == R.id.typo_suggestions_menu
              ? context.getString(R.string.use_spelling_suggestion_hint)
              : context.getString(R.string.use_action_hint));
      showQuickMenuActionOverlay(eventId, displayText);
    }
  }

  /**
   * Populate eligible actions for the node. If this node doesn't have any eligible actions, search
   * it parents until eligible actions are found or until all the parents are searched.
   *
   * @param node current node.
   * @param menuItems list of eligible action.
   * @return the index of the action that has the same id with {@code currentActionIndex}, otherwise
   *     -1
   */
  private int populateActionItemsForNode(
      @Nullable AccessibilityNodeInfoCompat node, List<ContextMenuItem> menuItems) {
    if (node == null) {
      return -1;
    }

    List<ContextMenuItem> actions =
        nodeMenuCreator.getNodeMenuByRule(
            RULE_CUSTOM_ACTION, context, node, /* includeAncestors= */ true);
    if (actions.isEmpty()) {
      return -1;
    }

    // Add default action ACTION_CLICK to the menu.
    menuItems.add(
        ContextMenu.createMenuItem(
            context,
            Menu.NONE,
            AccessibilityNodeInfoCompat.ACTION_CLICK,
            Menu.NONE,
            context.getString(R.string.shortcut_perform_click_action)));

    int currentActionIndex = 0; // Point to the default action "Click".
    for (ContextMenuItem action : actions) {
      if (action.getContextMenuItemId().equals(currentActionId)) {
        currentActionIndex = menuItems.size();
      }
      menuItems.add(action);
    }
    return currentActionIndex;
  }

  private boolean isContextualSetting(Setting setting) {
    if (setting == null) {
      return false;
    }
    return contextualSettings.stream().anyMatch((s) -> s.getSetting() == setting);
  }

  private boolean isContextualSettingNotSupported(
      Setting setting, AccessibilityNodeInfoCompat node) {
    if (setting == null) {
      return false;
    }
    return contextualSettings.stream()
        .anyMatch((s) -> s.getSetting() == setting && !s.isNodeSupportSetting(context, node));
  }

  private void requestServiceHandlesDoubleTap(EventId eventId, boolean enableFlag) {
    if (enableFlag) {
      if (!hasRequestServiceHandlesDoubleTap) {
        pipeline.returnFeedback(
            eventId, Feedback.requestServiceFlag(ENABLE_FLAG, FLAG_SERVICE_HANDLES_DOUBLE_TAP));
        hasRequestServiceHandlesDoubleTap = true;
      }
    } else {
      if (hasRequestServiceHandlesDoubleTap) {
        pipeline.returnFeedback(
            eventId, Feedback.requestServiceFlag(DISABLE_FLAG, FLAG_SERVICE_HANDLES_DOUBLE_TAP));
        hasRequestServiceHandlesDoubleTap = false;
      }
    }
  }

  private Optional<ContextualSetting> findContextualSetting(Setting setting) {
    return contextualSettings.stream().filter((s) -> s.getSetting() == setting).findFirst();
  }

  private Optional<ContextualSetting> getMatchedContextualSettingForActivation(
      Context context, AccessibilityNodeInfoCompat node, List<Setting> hiddenSettings,
      boolean allowElementControls, boolean allowSmartContext) {
    List<String> priorities = SmartContextGestures.enabledPriorities(context);
    Optional<ContextualSetting> matchedSetting = Optional.empty();
    String matchedItem = null;
    for (String item : priorities) {
      if (SmartContextGestures.ITEM_ELEMENT_CONTROLS.equals(item)) {
        if (!allowElementControls) continue;
        Optional<ContextualSetting> element =
            contextualSettings.stream()
                .filter(
                    (s) ->
                        s.getSetting() != Setting.SMART_CONTEXT_GESTURES
                            && !hiddenSettings.contains(s.getSetting())
                            && allowedSetting(s.getSetting(), node)
                            && s.shouldActivateSetting(context, node)
                            && s.isNodeSupportSetting(context, node))
                .findFirst();
        if (element.isPresent()) {
          matchedSetting = element;
          matchedItem = item;
          break;
        }
      } else {
        if (!allowSmartContext) continue;
        Optional<ContextualSetting> smartMatch =
            findContextualSetting(Setting.SMART_CONTEXT_GESTURES)
                .filter(
                    s ->
                        !hiddenSettings.contains(Setting.SMART_CONTEXT_GESTURES)
                            && allowedSetting(Setting.SMART_CONTEXT_GESTURES, node)
                            && s instanceof SmartContextSetting smart
                            && smart.matchesPriorityItem(context, node, item));
        if (smartMatch.isPresent()) {
          matchedSetting = smartMatch;
          matchedItem = item;
          break;
        }
      }
    }
    Optional<ContextualSetting> currentSetting = findContextualSetting(getCurrentSetting(context));
    if (matchedSetting.isPresent()
        && currentSetting.isPresent()
        && currentSetting.get().isNodeSupportSetting(context, node)) {
      int matchedIndex;
      int currentIndex;
      if (currentSetting.get().getSetting() != Setting.SMART_CONTEXT_GESTURES) {
        currentIndex = priorities.indexOf(SmartContextGestures.ITEM_ELEMENT_CONTROLS);
        matchedIndex = priorities.indexOf(matchedItem);
      } else {
        currentIndex = Integer.MAX_VALUE;
        for (int i = 0; i < priorities.size(); i++) {
          String item = priorities.get(i);
          if (!SmartContextGestures.ITEM_ELEMENT_CONTROLS.equals(item)
              && currentSetting.get() instanceof SmartContextSetting smart
              && smart.matchesPriorityItem(context, node, item)) {
            currentIndex = i;
            break;
          }
        }
        matchedIndex = priorities.indexOf(matchedItem);
      }
      boolean currentHasHigherPriority =
          (currentIndex >= 0 && matchedIndex >= 0 && currentIndex < matchedIndex)
              || (currentIndex == matchedIndex
                  && contextualSettings.indexOf(currentSetting.get())
                      < contextualSettings.indexOf(matchedSetting.get()));
      if (currentHasHigherPriority) {
        // The current setting still works and has higher priority than the matched setting, so no
        // need to activate the matched setting.
        LogUtils.w(
            TAG,
            "Return, the current setting %s has higher priority than the matched setting %s.",
            currentSetting,
            matchedSetting);
        return Optional.empty();
      }
    }
    return matchedSetting;
  }

  /**
   * Resets the selector and removes non-useful preferences.
   *
   * <p>Resets the setting to granularity to ensure the behavior is the same as before.
   */
  public static void resetSelectorPreferences(Context context) {
    SharedPreferences prefs = SharedPreferencesUtils.getSharedPreferences(context);

    // Remove legacy preferences
    String hasActivated = context.getString(R.string.pref_selector_first_time_activation_key);
    if (prefs.contains(hasActivated)) {
      prefs.edit().remove(hasActivated).apply();
      removeLegacyPreference(context);
    }
    String selectorActivationKey = context.getString(R.string.pref_selector_activation_key);
    if (prefs.contains(selectorActivationKey)) {
      prefs.edit().remove(selectorActivationKey).apply();
    }

    resetSelectedSetting(context);
    assignSelectorShortcuts(context);
    resetSelectorFilterValue(context);
  }

  private static void resetSelectedSetting(Context context) {
    Setting defaultGranularitySetting = getDefaultSetting(context);
    SharedPreferencesUtils.getSharedPreferences(context)
        .edit()
        .putString(
            context.getString(R.string.pref_current_selector_setting_key),
            context.getString(defaultGranularitySetting.prefValueResId))
        .apply();
  }

  /** Assigns selector shortcuts by default. */
  private static void assignSelectorShortcuts(Context context) {
    String[] initialSelectorGestures =
        context.getResources().getStringArray(R.array.initial_selector_gestures);
    String[] selectorShortcutValues =
        context.getResources().getStringArray(R.array.selector_shortcut_values);

    if (initialSelectorGestures.length != selectorShortcutValues.length) {
      return;
    }

    Editor editor = SharedPreferencesUtils.getSharedPreferences(context).edit();
    for (int i = 0; i < initialSelectorGestures.length; i++) {
      // Assigns selector shortcuts to gestures.
      editor.putString(initialSelectorGestures[i], selectorShortcutValues[i]);
    }
    editor.apply();
  }

  private static void resetSelectorFilterValue(Context context) {
    Editor editor = SharedPreferencesUtils.getSharedPreferences(context).edit();
    for (Setting setting : Setting.values()) {
      editor.putBoolean(
          context.getString(setting.prefKeyResId),
          context.getResources().getBoolean(setting.defaultValueResId));
    }
    editor.apply();
  }

  /**
   * Removes selector/non-selector saved shortcuts.
   *
   * <p>From 9.0, the selector is always on and the backup preferences are unnecessary.
   *
   * <p>The method is for upgrading from a version earlier than 9.0.
   */
  private static void removeLegacyPreference(Context context) {
    SharedPreferences prefs = SharedPreferencesUtils.getSharedPreferences(context);
    String[] gestureShortcutKeys =
        context.getResources().getStringArray(R.array.pref_shortcut_keys);
    String selectorSavedKeySuffix = context.getString(R.string.pref_selector_saved_gesture_suffix);
    String notSelectorSavedKeySuffix =
        context.getString(R.string.pref_not_selector_saved_gesture_suffix);

    // Iterates through all the gestures and their shortcut assignments.
    for (String gestureShortcutKey : gestureShortcutKeys) {
      SharedPreferencesUtils.remove(
          prefs,
          gestureShortcutKey + selectorSavedKeySuffix,
          gestureShortcutKey + notSelectorSavedKeySuffix);
    }
  }

  private void showQuickMenuOverlay(EventId eventId, @Nullable CharSequence message) {
    String selectPreviousGroup = context.getString(R.string.shortcut_value_select_previous_group);
    String selectNextGroup = context.getString(R.string.shortcut_value_select_next_group);
    String selectPreviousSetting =
        context.getString(R.string.shortcut_value_select_previous_setting);
    String selectNextSetting = context.getString(R.string.shortcut_value_select_next_setting);

    if (FormFactorUtils.isAndroidWear()) {
      // Watch never uses multi-finger and won't show surrounding icons.
      pipeline.returnFeedback(
          eventId,
          Feedback.showSelectorUI(
              SELECTOR_MENU_ITEM_OVERLAY_SINGLE_FINGER, message, /* showIcon= */ false));
    } else if (FormFactorUtils.isAndroidXr()) {
      // XR doesn't uses multi-finger gestures and won't show surrounding icons.
      pipeline.returnFeedback(
          eventId,
          Feedback.showSelectorUI(
              SELECTOR_MENU_ITEM_OVERLAY_SINGLE_FINGER, message, /* showIcon= */ false));
    } else if (FeatureSupport.isMultiFingerGestureSupported()
        && selectPreviousGroup.equals(
            prefs.getString(
                context.getString(R.string.pref_shortcut_3finger_swipe_left_key),
                context.getString(R.string.pref_shortcut_3finger_swipe_left_default)))
        && selectNextGroup.equals(
            prefs.getString(
                context.getString(R.string.pref_shortcut_3finger_swipe_right_key),
                context.getString(R.string.pref_shortcut_3finger_swipe_right_default)))) {
      // Shows a selector overlay with 3-finger swipe left/right gesture icons.
      pipeline.returnFeedback(
          eventId,
          Feedback.showSelectorUI(
              SELECTOR_MENU_ITEM_OVERLAY_MULTI_FINGER, message, /* showIcon= */ true));
    } else {
      boolean isSwipeUpDownAndDownUpForSelector =
          selectPreviousSetting.equals(
                  prefs.getString(
                      context.getString(R.string.pref_shortcut_up_and_down_key),
                      context.getString(R.string.pref_shortcut_up_and_down_default)))
              && selectNextSetting.equals(
                  prefs.getString(
                      context.getString(R.string.pref_shortcut_down_and_up_key),
                      context.getString(R.string.pref_shortcut_down_and_up_default)));
      // Shows a selector overlay with swipe up-down/down-up gesture icons if swiping
      // up-down/down-up gestures are for selecting selector items. Otherwise, shows a selector
      // overlay without gesture icons.
      pipeline.returnFeedback(
          eventId,
          Feedback.showSelectorUI(
              SELECTOR_MENU_ITEM_OVERLAY_SINGLE_FINGER,
              message,
              isSwipeUpDownAndDownUpForSelector));
    }
  }

  private void showQuickMenuActionOverlay(EventId eventId, CharSequence message) {
    showQuickMenuActionOverlay(eventId, message, Item.ITEM_UNSPECIFIED);
  }

  private void showQuickMenuActionOverlay(
      EventId eventId, CharSequence message, TalkBackUI.Item item) {
    if (actorState.getDimScreen().isDimmingEnabled()) {
      // No need to show the UI when the screen is dimming.
      return;
    }

    String selectedSettingPreviousAction =
        context.getString(R.string.shortcut_value_selected_setting_previous_action);
    String selectedSettingNextAction =
        context.getString(R.string.shortcut_value_selected_setting_next_action);
    boolean isSwipeUpDownForSelector =
        !FormFactorUtils.isAndroidWear()
            && selectedSettingPreviousAction.equals(
                prefs.getString(
                    context.getString(R.string.pref_shortcut_up_key),
                    context.getString(R.string.pref_shortcut_up_default)))
            && selectedSettingNextAction.equals(
                prefs.getString(
                    context.getString(R.string.pref_shortcut_down_key),
                    context.getString(R.string.pref_shortcut_down_default)));
    // Shows a selector overlay with swipe up/down gesture icons if swiping up/down gestures are
    // for adjusting selected settings. Otherwise, shows a selector overlay without gesture icons.
    pipeline.returnFeedback(
        eventId,
        Feedback.showSelectorUI(
            SELECTOR_ITEM_ACTION_OVERLAY, message, isSwipeUpDownForSelector, item));
  }
}
