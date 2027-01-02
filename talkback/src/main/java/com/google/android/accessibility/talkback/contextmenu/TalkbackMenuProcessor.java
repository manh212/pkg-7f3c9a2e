/*
 * Copyright (C) 2020 The Android Open Source Project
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

import static com.google.android.accessibility.utils.Performance.EVENT_ID_UNTRACKED;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Resources;
import android.view.Menu;
import android.view.MenuInflater;
import androidx.annotation.BoolRes;
import androidx.annotation.IdRes;
import androidx.annotation.StringRes;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;
import com.google.android.accessibility.talkback.ActorState;
import com.google.android.accessibility.talkback.Feedback;
import com.google.android.accessibility.talkback.Pipeline;
import com.google.android.accessibility.talkback.R;
import com.google.android.accessibility.talkback.appstore.PluginManager;
import com.google.android.accessibility.talkback.appstore.PluginMenuHost;
import com.google.android.accessibility.talkback.appstore.RecorderHostBridge;
import com.google.android.accessibility.talkback.preference.ItemOrder;
import com.google.android.accessibility.talkback.TalkBackService;
import com.google.android.accessibility.talkback.actor.DimScreenActor;
import com.google.android.accessibility.talkback.actor.gemini.GeminiConfiguration;
import com.google.android.accessibility.talkback.contextmenu.ContextMenuItem.DeferredType;
import com.google.android.accessibility.talkback.flags.FeatureFlagReader;
import com.google.android.accessibility.talkback.keyboardecho.KeyboardEchoSettings;
import com.google.android.accessibility.talkback.menurules.NodeMenuRuleProcessor;
import com.google.android.accessibility.talkback.scripting.ItemInspector;
import com.google.android.accessibility.talkback.scripting.ScriptMenuItem;
import com.google.android.accessibility.talkback.sandflyai.SandflyAi;
import com.google.android.accessibility.talkback.sandflyai.SandflyAiFeatures;
import com.google.android.accessibility.talkback.scripting.Scripts;
import com.google.android.accessibility.utils.FeatureSupport;
import com.google.android.accessibility.utils.FormFactorUtils;
import com.google.android.accessibility.utils.SettingsUtils;
import com.google.android.accessibility.utils.SharedPreferencesUtils;
import com.google.android.accessibility.utils.input.TextEventFilter.TypingInput;
import com.google.android.accessibility.utils.monitor.ScreenMonitor;
import com.google.android.accessibility.utils.output.FeedbackItem;
import com.google.android.accessibility.utils.output.SpeechController.SpeakOptions;
import com.google.android.libraries.accessibility.utils.log.LogUtils;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import kotlin.Pair;
import org.checkerframework.checker.nullness.qual.Nullable;

/** Configure dynamic menu items on the talkback context menu. */
public class TalkbackMenuProcessor {

  private static final String TAG = "TalkbackMenuProcessor";
  private static final String CLIPBOARD_HISTORY_MIGRATED = "pref_context_menu_clipboard_history_migrated";
  private static final String OFFLINE_ASSISTANT_MENU_MIGRATED =
      "pref_context_menu_offline_assistant_migrated";
  private int requestedItemId;

  /*
   * Talkback context menu items order
   * Reserves for context_menu.xml to implement
   * ORDER_READ_FROM_TOP = 8;
   * ORDER_READ_FROM_NEXT_ITEM = 9;
   * ORDER_COPY_LAST_SPOKEN_PHRASE = 10;
   * ORDER_SPELL_LAST_SPOKEN_PHRASE = 11;
   * ORDER_REPEAT_LAST_SPOKEN_PHRASE = 12;
   * ORDER_TRANSLATE_LAST_SPOKEN_PHRASE = 13;
   * ORDER_VERBOSITY = 13;
   * ORDER_AUDIO_DUCKING = 16;
   * ORDER_SOUND_FEEDBACK = 17;
   * ORDER_VIBRATION_FEEDBACK = 18;
   * ORDER_SCREEN_SEARCH = 19;
   * ORDER_VOICE_COMMANDS = 21;
   * ORDER_TALKBACK_SETTINGS = 22;
   * ORDER_TTS_SETTINGS = 23;
   */
  private static final int ORDER_TYPO_SUGGESTIONS = 1;
  private static final int ORDER_ACTIONS = 2;
  private static final int ORDER_SCRIPT_COMMANDS = 3;
  private static final int ORDER_PAGE_NAVIGATION = 4;
  public static final int ORDER_LABELS = 5;
  public static final int ORDER_SUMMARIZE_VIEW = 6;
  public static final int ORDER_IMAGE_CAPTION = 6;
  private static final int ORDER_NAVIGATION = 7;
  public static final int ORDER_TEXT_FORMATTING = 13;
  private static final int ORDER_LANGUAGES = 18;
  private static final int ORDER_EMOJI = 19;
  // Shares Emoji's order; Emoji is added first to match menu settings sorting.
  private static final int ORDER_VOICE_PROFILES = 19;
  // Shares Verbosity's order.
  private static final int ORDER_KEYBOARD_ECHO = 17;
  private static final int ORDER_GRANULAR_EDITING = 23;
  private static final int ORDER_EDIT_SPOKEN_TEXT = 24;
  private static final int ORDER_SHOW_HIDE_SCREEN = 26;
  private static final int ORDER_PAUSE_BACKTALK = 27;
  private static final int ORDER_SYSTEM_ACTIONS = 30;
  private static final int ORDER_INSPECT_ITEM = 31;
  private static final int ORDER_COPY_ITEM_DETAILS = ORDER_INSPECT_ITEM;
  private static final int ORDER_COPY_SCREEN_TREE = ORDER_INSPECT_ITEM;
  private static final int ORDER_TELL_TIME = 32;
  private static final int ORDER_EXTRA_ACTIONS = 33;

  private final TalkBackService service;
  private final ActorState actorState;
  private final Pipeline.FeedbackReturner pipeline;
  private final NodeMenuRuleProcessor nodeMenuRuleProcessor;
  private final AccessibilityNodeInfoCompat currentNode;

  // TODO: Reduces dependency on TalkBackService to dependency on Context.
  public TalkbackMenuProcessor(
      TalkBackService service,
      ActorState actorState,
      Pipeline.FeedbackReturner pipeline,
      NodeMenuRuleProcessor nodeMenuRuleProcessor,
      AccessibilityNodeInfoCompat currentNode) {
    this.service = service;
    this.actorState = actorState;
    this.pipeline = pipeline;
    this.nodeMenuRuleProcessor = nodeMenuRuleProcessor;
    this.currentNode = currentNode;
  }

  public boolean prepareMenuForGesture(ContextMenu menu, int itemId) {
    requestedItemId = itemId;
    try { return prepareMenu(menu); } finally { requestedItemId = 0; }
  }

  public static java.util.Set<Integer> menuItemIds() {
    java.util.Set<Integer> ids = new java.util.HashSet<>();
    for (int[] group : MENU_ITEMS) for (int index = 1; index < group.length; index++) ids.add(group[index]);
    return ids;
  }

  /**
   * Populates a {@link Menu} with dynamic items relevant to the current global TalkBack state.
   *
   * @param menu The menu to populate.
   * @return {@code true} if successful, {@code false} otherwise.
   */
  public boolean prepareMenu(ContextMenu menu) {
    // Apply attributes to menu items.
    SharedPreferences prefs = SharedPreferencesUtils.getSharedPreferences(service);
    migrateClipboardHistoryPreference(prefs);
    migrateOfflineAssistantMenuPreference(service, prefs);

    // Typo suggestions
    addItemOrSubMenuForCurrentNode(
        menu,
        R.id.typo_suggestions_menu,
        R.string.title_edittext_typo_suggestions,
        ORDER_TYPO_SUGGESTIONS);
    // Custom Action
    addItemOrSubMenuForCurrentNode(
        menu, R.id.custom_action_menu, R.string.title_custom_action, ORDER_ACTIONS);
    // Page Navigation
    addItemOrSubMenuForCurrentNode(
        menu, R.id.viewpager_menu, R.string.title_viewpager_controls, ORDER_PAGE_NAVIGATION);
    // Labeling
    addItemOrSubMenuForCurrentNode(
        menu, R.id.labeling_breakout_add_label, R.string.title_labeling_controls, ORDER_LABELS);

    // Navigation
    addItemOrSubMenuForCurrentNode(
        menu, R.id.granularity_menu, R.string.title_granularity, ORDER_NAVIGATION);

    // Image caption
    addItemOrSubMenuForCurrentNode(
        menu, R.id.image_caption_menu, R.string.title_image_caption, ORDER_IMAGE_CAPTION);

    if (GeminiConfiguration.screenOverviewEnabled(service)) {
      // Screen overview
      addItemOrSubMenuForCurrentNode(
          menu, R.id.summarize_view_menu, R.string.title_summarize_view, ORDER_SUMMARIZE_VIEW);
    }

    // Keyboard echo, added before context_menu.xml so that it comes before Verbosity, as it does
    // in the menu settings, which sort items with the same order by title.
    addKeyboardEchoMenuIfValid(
        menu,
        TypingInput.ON_SCREEN_KEYBOARD,
        R.id.keyboard_echo_on_screen_menu,
        R.string.pref_show_context_menu_keyboard_echo_on_screen_setting_key);
    addKeyboardEchoMenuIfValid(
        menu,
        TypingInput.PHYSICAL_KEYBOARD,
        R.id.keyboard_echo_physical_menu,
        R.string.pref_show_context_menu_keyboard_echo_physical_setting_key);
    // Read From & Last Phrase Spoken & screen search at context_menu.xml
    addContextMenuXmlMenu(menu);

    // New assignable actions: media, copy, clear, direct tap, screenshot, touch exploration.
    addNewActionMenus(menu);
    // Show/hide screen
    addDimOrBrightenScreen(menu);
    // Pause Meridian
    addPauseBacktalk(menu);
    addTurnOff(menu);
    // Tell time
    addTellingTimeActionMenu(menu, prefs);
    // Language
    addLanguageMenuIfValid(menu);
    addEmojiMenuIfValid(menu);
    // Voice profile
    addVoiceProfileMenuIfValid(menu);
    // System Action
    addWindowActionMenu(menu);
    addScriptCommands(menu);
    addSandflyProItems(menu);
    addScriptTool(
        menu,
        R.id.inspect_item,
        ORDER_INSPECT_ITEM,
        R.string.pref_show_context_menu_inspect_item_setting_key,
        R.bool.pref_show_context_menu_inspect_item_default,
        R.string.shortcut_inspect_item,
        (node, say) -> {
          @Nullable String message = ItemInspector.show(service, node);
          if (message != null) {
            say.accept(message);
          }
        });
    addScriptTool(
        menu,
        R.id.copy_item_details,
        ORDER_COPY_ITEM_DETAILS,
        R.string.pref_show_context_menu_copy_item_details_setting_key,
        R.bool.pref_show_context_menu_copy_item_details_default,
        R.string.shortcut_copy_item_details,
        (node, say) -> say.accept(ItemInspector.copy(service, node)));
    addScriptTool(
        menu,
        R.id.copy_screen_tree,
        ORDER_COPY_SCREEN_TREE,
        R.string.pref_show_context_menu_copy_screen_tree_setting_key,
        R.bool.pref_show_context_menu_copy_screen_tree_default,
        R.string.shortcut_copy_screen_tree,
        (node, say) -> ItemInspector.copyScreenTree(service, node, say));

    setMenuItemShowsDialog(
        menu,
        R.id.enable_dimming,
        prefs.getBoolean(
            service.getString(R.string.pref_show_dim_screen_confirmation_dialog), true));

    setMenuItemShowsDialog(
        menu,
        R.id.pause_backtalk,
        prefs.getBoolean(service.getString(R.string.pref_show_pause_confirmation_dialog), true));
    // Pause once the menu has closed, so closing it does not move focus or speak after the pause.
    setMenuItemDeferredType(menu, R.id.pause_backtalk, DeferredType.WINDOWS_STABLE);
    setSkipRefocusAndWindowAnnounce(menu, R.id.pause_backtalk, true);

    setMenuItemShowsDialog(menu, R.id.turn_off_sandfly, true);
    setMenuItemDeferredType(menu, R.id.turn_off_sandfly, DeferredType.WINDOWS_STABLE);

    setMenuItemShowsDialog(
        menu,
        R.id.read_from_top,
        prefs.getBoolean(
            service.getString(R.string.pref_show_continuous_reading_mode_dialog), true));
    setMenuItemShowsDialog(
        menu,
        R.id.read_from_current,
        prefs.getBoolean(
            service.getString(R.string.pref_show_continuous_reading_mode_dialog), true));

    setMenuItemDeferredType(menu, R.id.screen_search, DeferredType.ACCESSIBILITY_FOCUS_RECEIVED);
    setSkipRefocusAndWindowAnnounce(menu, R.id.screen_search, true);
    setMenuItemDeferredType(menu, R.id.voice_commands, DeferredType.WINDOWS_STABLE);
    setSkipRefocusAndWindowAnnounce(menu, R.id.voice_commands, true);

    setMenuItemDeferredType(menu, R.id.read_from_top, DeferredType.WINDOWS_STABLE);
    setSkipRefocusAndWindowAnnounce(menu, R.id.read_from_top, true);

    setMenuItemDeferredType(
        menu, R.id.read_from_current, DeferredType.ACCESSIBILITY_FOCUS_RECEIVED);
    setSkipRefocusAndWindowAnnounce(menu, R.id.read_from_current, true);

    setSkipRefocusAndWindowAnnounce(menu, R.id.spell_last_utterance, true);
    setSkipRefocusAndWindowAnnounce(menu, R.id.repeat_last_utterance, true);
    setSkipRefocusAndWindowAnnounce(menu, R.id.translate_last_utterance, true);
    setSkipRefocusAndWindowAnnounce(menu, R.id.command_search, true);
    setSkipRefocusAndWindowAnnounce(menu, R.id.speech_history, true);
    setSkipRefocusAndWindowAnnounce(menu, R.id.clipboard_history, true);
    setSkipRefocusAndWindowAnnounce(menu, R.id.favorites, true);
    setSkipRefocusAndWindowAnnounce(menu, R.id.copy_last_utterance_to_clipboard, true);
    setSkipRefocusAndWindowAnnounce(menu, R.id.audio_ducking, true);
    setSkipRefocusAndWindowAnnounce(menu, R.id.sound_feedback, true);
    setSkipRefocusAndWindowAnnounce(menu, R.id.vibration_feedback, true);

    if (RecorderHostBridge.isRecordingOrStarting()) {
      String recStatus = RecorderHostBridge.statusSummary(service);
      boolean isCountdown = recStatus.contains("chuẩn bị");
      if (!isCountdown) {
        String pauseTitle = recStatus.contains("tạm dừng")
            ? "Tiếp tục ghi (" + recStatus + ")"
            : "Tạm dừng ghi" + (recStatus.isEmpty() ? "" : " (" + recStatus + ")");
        menu.add(Menu.NONE, R.id.recorder_pause_resume, 1, pauseTitle);
        setSkipRefocusAndWindowAnnounce(menu, R.id.recorder_pause_resume, true);
      }
      String stopTitle = isCountdown ? "Hủy đếm ngược ghi âm" : "Dừng ghi âm và lưu";
      menu.add(Menu.NONE, R.id.recorder_stop, 2, stopTitle);
      setSkipRefocusAndWindowAnnounce(menu, R.id.recorder_stop, true);
    }

    PluginManager.clearDynamicMenuBindings();
    int[] pluginMenuIds = new int[] {
      R.id.plugin_menu_0, R.id.plugin_menu_1, R.id.plugin_menu_2, R.id.plugin_menu_3,
      R.id.plugin_menu_4, R.id.plugin_menu_5, R.id.plugin_menu_6, R.id.plugin_menu_7,
      R.id.plugin_menu_8, R.id.plugin_menu_9, R.id.plugin_menu_10, R.id.plugin_menu_11,
      R.id.plugin_menu_12, R.id.plugin_menu_13, R.id.plugin_menu_14, R.id.plugin_menu_15
    };
    java.util.List<kotlin.Pair<String, PluginMenuHost.MenuItemSpec>> dynamicItems =
        PluginManager.collectContextMenuItems(service);
    for (int i = 0; i < dynamicItems.size() && i < pluginMenuIds.length; i++) {
      String pId = dynamicItems.get(i).getFirst();
      PluginMenuHost.MenuItemSpec spec = dynamicItems.get(i).getSecond();
      int mId = pluginMenuIds[i];
      PluginManager.registerDynamicMenuBinding(mId, pId, spec.commandId);
      menu.add(Menu.NONE, mId, spec.order, spec.title);
      setSkipRefocusAndWindowAnnounce(menu, mId, true);
    }

    if (!showMenuItem(R.string.pref_show_context_menu_command_search_key, R.bool.pref_show_context_menu_extra_default)) {
      menu.removeItem(R.id.command_search);
    }
    if (!showMenuItem(R.string.pref_show_context_menu_speech_history_key, R.bool.pref_show_context_menu_extra_default)) {
      menu.removeItem(R.id.speech_history);
    }
    if (!showMenuItem(R.string.pref_show_context_menu_favorites_key, R.bool.pref_show_context_menu_extra_default)) {
      menu.removeItem(R.id.favorites);
    }
    if (!showMenuItem(R.string.pref_show_context_menu_text_statistics_key, R.bool.pref_show_context_menu_extra_hidden_default)) {
      menu.removeItem(R.id.text_statistics_menu);
    }
    if (!showMenuItem(R.string.pref_show_context_menu_lock_screen_key, R.bool.pref_show_context_menu_extra_hidden_default)) {
      menu.removeItem(R.id.lock_screen_menu);
    }
    if (!showMenuItem(R.string.pref_show_context_menu_media_previous_key, R.bool.pref_show_context_menu_extra_hidden_default)) {
      menu.removeItem(R.id.media_previous_menu);
    }
    if (!showMenuItem(R.string.pref_show_context_menu_media_next_key, R.bool.pref_show_context_menu_extra_hidden_default)) {
      menu.removeItem(R.id.media_next_menu);
    }
    if (!showMenuItem(R.string.pref_show_context_menu_copy_focused_key, R.bool.pref_show_context_menu_extra_hidden_default)) {
      menu.removeItem(R.id.copy_focused_menu);
    }
    if (!showMenuItem(R.string.pref_show_context_menu_granular_editing_key, R.bool.pref_show_context_menu_extra_default)) {
      menu.removeItem(R.id.granular_editing_menu);
    }
    if (!showMenuItem(R.string.pref_show_context_menu_edit_spoken_text_key, R.bool.pref_show_context_menu_extra_default)) {
      menu.removeItem(R.id.edit_spoken_text_menu);
    }
    if (!showMenuItem(R.string.pref_show_context_menu_clear_all_text_key, R.bool.pref_show_context_menu_extra_hidden_default)) {
      menu.removeItem(R.id.clear_all_text_menu);
    }
    if (!showMenuItem(R.string.pref_show_context_menu_direct_tap_key, R.bool.pref_show_context_menu_extra_hidden_default)) {
      menu.removeItem(R.id.direct_tap_menu);
    }
    if (!showMenuItem(R.string.pref_show_context_menu_take_screenshot_key, R.bool.pref_show_context_menu_extra_hidden_default)) {
      menu.removeItem(R.id.take_screenshot_menu);
    }
    if (!showMenuItem(R.string.pref_show_context_menu_touch_exploration_key, R.bool.pref_show_context_menu_extra_hidden_default)) {
      menu.removeItem(R.id.toggle_touch_exploration_menu);
    }
    if (!showMenuItem(R.string.pref_show_context_menu_monitor_focus_key, R.bool.pref_show_context_menu_extra_hidden_default)) {
      menu.removeItem(R.id.monitor_focus_menu);
    }
    if (!showMenuItem(R.string.pref_show_context_menu_auto_translate_key, R.bool.pref_show_context_menu_extra_hidden_default)) {
      menu.removeItem(R.id.auto_translate_menu);
    }
    if (!showMenuItem(R.string.pref_show_context_menu_copy_more_key, R.bool.pref_show_context_menu_extra_hidden_default)) {
      menu.removeItem(R.id.copy_more_menu);
    }
    if (!showMenuItem(R.string.pref_show_context_menu_copy_full_screen_key, R.bool.pref_show_context_menu_extra_hidden_default)) {
      menu.removeItem(R.id.copy_full_screen_menu);
    }
    if (!showMenuItem(R.string.pref_show_context_menu_focus_screenshot_key, R.bool.pref_show_context_menu_extra_hidden_default)) {
      menu.removeItem(R.id.take_focus_screenshot_menu);
    }
    if (!showMenuItem(R.string.pref_show_context_menu_screen_recognition_key, R.bool.pref_show_context_menu_extra_hidden_default)) {
      menu.removeItem(R.id.screen_recognition_menu);
    }
    if (!showMenuItem(R.string.pref_show_context_menu_read_captcha_key, R.bool.pref_show_context_menu_extra_hidden_default)) {
      menu.removeItem(R.id.read_captcha_menu);
    }
    if (!showMenuItem(R.string.pref_show_context_menu_subtitles_key, R.bool.pref_show_context_menu_extra_hidden_default)) {
      menu.removeItem(R.id.subtitles_menu);
    }
    if (!showMenuItem(R.string.pref_show_context_menu_subtitle_find_again_key, R.bool.pref_show_context_menu_extra_hidden_default)) {
      menu.removeItem(R.id.subtitle_find_again_menu);
    }
    appendPinnedCommandItems(menu, prefs);
    menu.sortItemsByOrder();
    applySavedOrder(menu);

    return true;
  }

  private static final int[][] MENU_ITEMS = {
    {R.string.pref_show_context_menu_typo_suggestions_setting_key, R.id.typo_suggestions_menu},
    {R.string.pref_show_context_menu_custom_action_setting_key, R.id.custom_action_menu},
    {R.string.pref_show_context_menu_page_navigation_setting_key, R.id.viewpager_menu},
    {R.string.pref_show_context_menu_labeling_setting_key, R.id.labeling_breakout_add_label},
    {R.string.pref_show_context_menu_image_caption_setting_key, R.id.image_caption_menu},
    {R.string.pref_show_context_menu_summarize_view_setting_key, R.id.summarize_view_menu},
    {R.string.pref_show_context_menu_recognize_screen_setting_key, R.id.recognize_screen_menu},
    {
      R.string.pref_show_context_menu_screen_recognition_app_setting_key,
      R.id.screen_recognition_app_menu
    },
    {R.string.pref_show_context_menu_granularity_setting_key, R.id.granularity_menu},
    {R.string.pref_show_context_menu_read_from_top_setting_key, R.id.read_from_top},
    {R.string.pref_show_context_menu_read_from_current_setting_key, R.id.read_from_current},
    {
      R.string.pref_show_context_menu_copy_last_spoken_phrase_setting_key,
      R.id.copy_last_utterance_to_clipboard
    },
    {
      R.string.pref_show_context_menu_spell_last_spoken_phrase_setting_key,
      R.id.spell_last_utterance
    },
    {
      R.string.pref_show_context_menu_repeat_last_spoken_phrase_setting_key,
      R.id.repeat_last_utterance
    },
    {R.string.pref_show_context_menu_translate_last_spoken_phrase_setting_key, R.id.translate_last_utterance},
    {R.string.pref_show_context_menu_speech_history_key, R.id.speech_history},
    {R.string.pref_show_context_menu_favorites_key, R.id.favorites},
    {
      R.string.pref_show_context_menu_keyboard_echo_on_screen_setting_key,
      R.id.keyboard_echo_on_screen_menu
    },
    {
      R.string.pref_show_context_menu_keyboard_echo_physical_setting_key,
      R.id.keyboard_echo_physical_menu
    },

    {R.string.pref_show_context_menu_verbosity_setting_key, R.id.verbosity},
    {R.string.pref_show_context_menu_language_setting_key, R.id.language_menu},
    {R.string.pref_show_context_menu_emoji_setting_key, R.id.emoji_menu},
    {R.string.pref_show_context_menu_voice_profile_setting_key, R.id.voice_profile_menu},
    {R.string.pref_show_context_menu_audio_ducking_setting_key, R.id.audio_ducking},
    {R.string.pref_show_context_menu_sound_feedback_setting_key, R.id.sound_feedback},
    {R.string.pref_show_context_menu_vibration_feedback_setting_key, R.id.vibration_feedback},
    {R.string.pref_show_context_menu_find_on_screen_setting_key, R.id.screen_search},
    {R.string.pref_show_context_menu_command_search_key, R.id.command_search},
    {
      R.string.pref_show_context_menu_dim_or_brighten_setting_key,
      R.id.enable_dimming,
      R.id.disable_dimming
    },
    {R.string.pref_show_context_menu_pause_backtalk_setting_key, R.id.pause_backtalk},
    {R.string.pref_show_context_menu_turn_off_setting_key, R.id.turn_off_sandfly},
    {
      R.string.pref_show_context_menu_show_keyboard_shortcuts_setting_key,
      R.id.show_keyboard_shortcuts
    },
    {R.string.pref_show_context_menu_talkback_settings_setting_key, R.id.talkback_settings},
    {R.string.pref_show_context_menu_clipboard_history_setting_key, R.id.clipboard_history},
    {R.string.pref_show_context_menu_tts_settings_setting_key, R.id.tts_settings},
    {R.string.pref_show_context_menu_system_action_setting_key, R.id.window_menu},

    {R.string.pref_show_context_menu_inspect_item_setting_key, R.id.inspect_item},
    {R.string.pref_show_context_menu_copy_item_details_setting_key, R.id.copy_item_details},
    {R.string.pref_show_context_menu_copy_screen_tree_setting_key, R.id.copy_screen_tree},
    {
      R.string.pref_show_context_menu_control_telling_time_setting_key,
      R.id.enable_telling_time,
      R.id.disable_telling_time
    },
    {R.string.pref_show_context_menu_text_statistics_key, R.id.text_statistics_menu},
    {R.string.pref_show_context_menu_lock_screen_key, R.id.lock_screen_menu},
    {R.string.pref_show_context_menu_media_previous_key, R.id.media_previous_menu},
    {R.string.pref_show_context_menu_media_next_key, R.id.media_next_menu},
    {R.string.pref_show_context_menu_copy_focused_key, R.id.copy_focused_menu},
    {R.string.pref_show_context_menu_granular_editing_key, R.id.granular_editing_menu},
    {R.string.pref_show_context_menu_edit_spoken_text_key, R.id.edit_spoken_text_menu},
    {R.string.pref_show_context_menu_clear_all_text_key, R.id.clear_all_text_menu},
    {R.string.pref_show_context_menu_direct_tap_key, R.id.direct_tap_menu},
    {R.string.pref_show_context_menu_take_screenshot_key, R.id.take_screenshot_menu},
    {R.string.pref_show_context_menu_touch_exploration_key, R.id.toggle_touch_exploration_menu},
    {R.string.pref_show_context_menu_monitor_focus_key, R.id.monitor_focus_menu},
    {R.string.pref_show_context_menu_auto_translate_key, R.id.auto_translate_menu},
    {R.string.pref_show_context_menu_copy_more_key, R.id.copy_more_menu},
    {R.string.pref_show_context_menu_copy_full_screen_key, R.id.copy_full_screen_menu},
    {R.string.pref_show_context_menu_focus_screenshot_key, R.id.take_focus_screenshot_menu},
    {R.string.pref_show_context_menu_voice_commands_setting_key, R.id.voice_commands},
    {R.string.pref_show_context_menu_screen_recognition_key, R.id.screen_recognition_menu},
    {R.string.pref_show_context_menu_read_captcha_key, R.id.read_captcha_menu},
    {R.string.pref_show_context_menu_subtitles_key, R.id.subtitles_menu},
    {R.string.pref_show_context_menu_subtitle_find_again_key, R.id.subtitle_find_again_menu},
  };

  public static List<String> defaultOrderKeys(Context context) {
    List<String> keys = new ArrayList<>();
    for (int[] item : MENU_ITEMS) {
      keys.add(context.getString(item[0]));
    }
    return keys;
  }

  private void applySavedOrder(ContextMenu menu) {
    List<String> saved =
        ItemOrder.stored(
            SharedPreferencesUtils.getSharedPreferences(service), ItemOrder.SANDFLY_MENU_KEY);
    if (saved.isEmpty()) {
      return;
    }
    List<String> order = ItemOrder.ordered(saved, defaultOrderKeys(service));
    Map<Integer, Integer> rankById = new HashMap<>();
    for (int[] item : MENU_ITEMS) {
      int rank = order.indexOf(service.getString(item[0]));
      for (int i = 1; i < item.length; i++) {
        rankById.put(item[i], rank);
      }
    }
    List<ContextMenuItem> items = menu.getItems();
    List<ContextMenuItem> ranked = new ArrayList<>();
    for (ContextMenuItem item : items) {
      if (rankById.containsKey(item.getItemId())) {
        ranked.add(item);
      }
    }
    ranked.sort(
        (a, b) -> Integer.compare(rankById.get(a.getItemId()), rankById.get(b.getItemId())));
    List<ContextMenuItem> result = new ArrayList<>();
    int next = 0;
    for (ContextMenuItem item : items) {
      result.add(rankById.containsKey(item.getItemId()) ? ranked.get(next++) : item);
    }
    menu.setItems(result);
  }

  public static void migrateOfflineAssistantMenuPreference(
      Context context, SharedPreferences prefs) {
    if (prefs.getBoolean(OFFLINE_ASSISTANT_MENU_MIGRATED, false)) {
      return;
    }

    String retiredKey = context.getString(R.string.pref_show_context_menu_task_assistant_key);
    String offlineKey = context.getString(R.string.pref_show_context_menu_voice_commands_setting_key);
    boolean oldAssistantEnabled =
        prefs.getBoolean(
            retiredKey,
            context.getResources().getBoolean(R.bool.pref_show_context_menu_extra_default));
    boolean oldVoiceEnabled =
        prefs.getBoolean(
            offlineKey,
            context.getResources().getBoolean(R.bool.pref_show_context_menu_voice_commands_default));
    SharedPreferences.Editor editor =
        prefs.edit()
            .putBoolean(offlineKey, oldAssistantEnabled || oldVoiceEnabled)
            .putBoolean(OFFLINE_ASSISTANT_MENU_MIGRATED, true);
    List<String> saved = ItemOrder.stored(prefs, ItemOrder.SANDFLY_MENU_KEY);
    if (saved.contains(retiredKey)) {
      List<String> migrated = new ArrayList<>(saved);
      if (oldAssistantEnabled || !migrated.contains(offlineKey)) {
        migrated.remove(offlineKey);
        migrated.set(migrated.indexOf(retiredKey), offlineKey);
      } else {
        migrated.remove(retiredKey);
      }
      editor.putString(ItemOrder.SANDFLY_MENU_KEY, String.join(",", migrated));
    }
    editor.apply();
  }

  private void migrateClipboardHistoryPreference(SharedPreferences prefs) {
    if (prefs.getBoolean(CLIPBOARD_HISTORY_MIGRATED, false)) {
      return;
    }
    String legacyKey = service.getString(R.string.pref_show_context_menu_clipboard_history_key);
    String settingKey =
        service.getString(R.string.pref_show_context_menu_clipboard_history_setting_key);
    if (prefs.contains(legacyKey)) {
      boolean legacyEnabled =
          prefs.getBoolean(
              legacyKey,
              service.getResources().getBoolean(R.bool.pref_show_context_menu_extra_default));
      boolean settingEnabled =
          prefs.getBoolean(
              settingKey,
              service
                  .getResources()
                  .getBoolean(R.bool.pref_show_context_menu_clipboard_history_default));
      prefs.edit()
          .putBoolean(settingKey, legacyEnabled && settingEnabled)
          .remove(legacyKey)
          .putBoolean(CLIPBOARD_HISTORY_MIGRATED, true)
          .apply();
    } else {
      prefs.edit().putBoolean(CLIPBOARD_HISTORY_MIGRATED, true).apply();
    }
  }

  private boolean showMenuItem(@StringRes int prefKeyId, @BoolRes int defaultValueResId) {
    if (requestedItemId != 0) {
      for (int[] group : MENU_ITEMS) {
        if (group[0] != prefKeyId) continue;
        for (int index = 1; index < group.length; index++) if (group[index] == requestedItemId) return true;
      }
    }
    SharedPreferences prefs = SharedPreferencesUtils.getSharedPreferences(service);
    return prefs.getBoolean(
        service.getString(prefKeyId), service.getResources().getBoolean(defaultValueResId));
  }

  // Adds context_menu.xml, such as read from, last spoken, find on screen sub menu, .., to menu
  private void addContextMenuXmlMenu(ContextMenu menu) {
    new MenuInflater(service).inflate(R.menu.context_menu, menu);

    // Removes talkback TTS settings if phone is locked, Setup Wizard doesn't complete or uncheck
    // show item.
    if (ScreenMonitor.isDeviceLocked(service)
        || !SettingsUtils.allowLinksOutOfSettings(service)
        || !showMenuItem(
            R.string.pref_show_context_menu_tts_settings_setting_key,
            R.bool.pref_show_context_menu_tts_settings_default)) {
      menu.removeItem(R.id.tts_settings);
    }

    if (!showMenuItem(
        R.string.pref_show_context_menu_read_from_top_setting_key,
        R.bool.pref_show_context_menu_read_from_top_default)) {
      menu.removeItem(R.id.read_from_top);
    }

    if (!showMenuItem(
        R.string.pref_show_context_menu_read_from_current_setting_key,
        R.bool.pref_show_context_menu_read_from_current_default)) {
      menu.removeItem(R.id.read_from_current);
    }

    if (!showMenuItem(
        R.string.pref_show_context_menu_copy_last_spoken_phrase_setting_key,
        R.bool.pref_show_context_menu_copy_last_spoken_phrase_default)) {
      menu.removeItem(R.id.copy_last_utterance_to_clipboard);
    }

    if (!showMenuItem(
        R.string.pref_show_context_menu_spell_last_spoken_phrase_setting_key,
        R.bool.pref_show_context_menu_spell_last_spoken_phrase_default)) {
      menu.removeItem(R.id.spell_last_utterance);
    }

    if (!showMenuItem(
        R.string.pref_show_context_menu_repeat_last_spoken_phrase_setting_key,
        R.bool.pref_show_context_menu_repeat_last_spoken_phrase_default)) {
      menu.removeItem(R.id.repeat_last_utterance);
    }

    if (!showMenuItem(
        R.string.pref_show_context_menu_translate_last_spoken_phrase_setting_key,
        R.bool.pref_show_context_menu_translate_last_spoken_phrase_default)) {
      menu.removeItem(R.id.translate_last_utterance);
    }

    // Removes screen search if this is watch or uncheck show item.
    if (FormFactorUtils.isAndroidWear()
        || !showMenuItem(
            R.string.pref_show_context_menu_find_on_screen_setting_key,
            R.bool.pref_show_context_menu_find_on_screen_default)) {
      menu.removeItem(R.id.screen_search);
    }

    // Removes voice command if phone is locked, Setup Wizard doesn't complete or uncheck show item,
    // or in the Wear build.
    if (ScreenMonitor.isDeviceLocked(service)
        || !SettingsUtils.allowLinksOutOfSettings(service)
        || FormFactorUtils.isAndroidWear()
        || FormFactorUtils.isAndroidXr()
        || !showMenuItem(
            R.string.pref_show_context_menu_voice_commands_setting_key,
            R.bool.pref_show_context_menu_extra_default)) {
      menu.removeItem(R.id.voice_commands);
    }

    // Removes talkback settings if phone is locked, Setup Wizard does not complete or uncheck show
    // item.
    if (ScreenMonitor.isDeviceLocked(service)
        || !SettingsUtils.allowLinksOutOfSettings(service)
        || !showMenuItem(
            R.string.pref_show_context_menu_talkback_settings_setting_key,
            R.bool.pref_show_context_menu_talkback_settings_default)) {
      menu.removeItem(R.id.talkback_settings);
    }

    // The history can hold private text, so it isn't shown on the lock screen.
    if (ScreenMonitor.isDeviceLocked(service)
        || !showMenuItem(
            R.string.pref_show_context_menu_clipboard_history_setting_key,
            R.bool.pref_show_context_menu_clipboard_history_default)) {
      menu.removeItem(R.id.clipboard_history);
    }

    if (!FeatureFlagReader.enableShowKeyboardShortcutsDialog(service)
        || !showMenuItem(
            R.string.pref_show_context_menu_show_keyboard_shortcuts_setting_key,
            R.bool.pref_show_context_menu_show_keyboard_shortcuts_default)) {
      menu.removeItem(R.id.show_keyboard_shortcuts);
    }

    if (ScreenMonitor.isDeviceLocked(service)
        || !showMenuItem(
            R.string.pref_show_context_menu_verbosity_setting_key,
            R.bool.pref_show_context_menu_verbosity_default)) {
      menu.removeItem(R.id.verbosity);
    }

    if (showMenuItem(
        R.string.pref_show_context_menu_audio_ducking_setting_key,
        R.bool.pref_show_context_menu_audio_ducking_default)) {
      computeTitleForMenuItem(
          menu.findItem(R.id.audio_ducking),
          R.string.audio_focus_state,
          R.string.pref_use_audio_focus_key,
          R.bool.pref_use_audio_focus_default);
    } else {
      menu.removeItem(R.id.audio_ducking);
    }

    if (showMenuItem(
        R.string.pref_show_context_menu_sound_feedback_setting_key,
        R.bool.pref_show_context_menu_sound_feedback_default)) {
      computeTitleForMenuItem(
          menu.findItem(R.id.sound_feedback),
          R.string.sound_feedback_state,
          R.string.pref_soundback_key,
          R.bool.pref_soundback_default);
    } else {
      menu.removeItem(R.id.sound_feedback);
    }

    if (FeatureSupport.isVibratorSupported(service)
        && showMenuItem(
            R.string.pref_show_context_menu_vibration_feedback_setting_key,
            R.bool.pref_show_context_menu_vibration_feedback_default)) {
      computeTitleForMenuItem(
          menu.findItem(R.id.vibration_feedback),
          R.string.vibration_feedback_state,
          R.string.pref_vibration_key,
          R.bool.pref_vibration_default);
    } else {
      menu.removeItem(R.id.vibration_feedback);
    }
  }

  /**
   * Updates title of menu item by current status, on or off, of item.
   *
   * @param item The menu item to update title.
   * @param titleResId The menu title to update.
   * @param prefKeyResId The pref key id of status of feedback that item likes to change.
   * @param defaultPrefKeyResId The default setting of status of feedback.
   */
  private void computeTitleForMenuItem(
      ContextMenuItem item, int titleResId, int prefKeyResId, int defaultPrefKeyResId) {
    boolean preferenceValue =
        SharedPreferencesUtils.getBooleanPref(
            SharedPreferencesUtils.getSharedPreferences(service),
            service.getResources(),
            prefKeyResId,
            defaultPrefKeyResId);

    String newTitle =
        service.getString(
            titleResId,
            preferenceValue
                ? service.getString(R.string.value_on)
                : service.getString(R.string.value_off));

    item.setTitle(newTitle);
  }

  /**
   * Adds sub menu to menu by current node
   *
   * @param menu The menu to add sub menu.
   * @param itemId The item Id on menu.
   * @param titleId The title Id on sub menu.
   */
  private void addItemOrSubMenuForCurrentNode(
      ContextMenu menu, int itemId, int titleId, int itemOrder) {
    menu.removeItem(itemId);

    // If itemId is to add label item, removes edit label item after removes add label,
    if (itemId == R.id.labeling_breakout_add_label) {
      menu.removeItem(R.id.labeling_breakout_edit_label);
    }

    if (requestedItemId == itemId && currentNode != null) {
      ContextMenu choices = new ContextMenu(service);
      nodeMenuRuleProcessor.prepareRuleMenuForNode(choices, currentNode, itemId);
      if (choices.size() > 0) {
        ListSubMenu subMenu = menu.addSubMenu(0, itemId, itemOrder, service.getString(titleId));
        for (ContextMenuItem choice : choices.getItems()) subMenu.add(choice);
      }
      return;
    }
    if (!nodeMenuRuleProcessor.isEnabled(itemId)) {
      return;
    }

    if (currentNode == null) {
      return;
    }
    AccessibilityNodeInfoCompat node = currentNode;
    nodeMenuRuleProcessor.prepareTalkbackMenuForNode(menu, node, itemId, titleId, itemOrder);
  }

  private void addLanguageMenuIfValid(ContextMenu menu) {
    // If the menu already has languages menu item, remove it. This will avoid multiple language
    // options appearing in the global context menu. This will dismiss the menu and clears the menu.
    menu.removeItem(R.id.language_menu);

    if (!showMenuItem(
        R.string.pref_show_context_menu_language_setting_key,
        R.bool.pref_show_context_menu_language_default)) {
      return;
    }

    // The Languages menu item will be shown only if there is more than 1 language installed and
    // is populated dynamically.
    boolean shouldShowLanguageMenu = actorState.getLanguageState().allowSelectLanguage();
    LogUtils.v(TAG, "Language menu added: " + shouldShowLanguageMenu);
    if (!shouldShowLanguageMenu) {
      return;
    }
    // Add the latest set of languages in the sub menu.
    ListSubMenu subMenu =
        menu.addSubMenu(
            /* groupId= */ 0,
            /* itemId= */ R.id.language_menu,
            ORDER_LANGUAGES,
            service.getString(R.string.spoken_language));
    if (!LanguageMenuProcessor.prepareLanguageSubMenu(service, pipeline, actorState, subMenu)) {
      menu.removeItem(R.id.language_menu);
    }
  }

  private void addVoiceProfileMenuIfValid(ContextMenu menu) {
    menu.removeItem(R.id.voice_profile_menu);

    if (!showMenuItem(
        R.string.pref_show_context_menu_voice_profile_setting_key,
        R.bool.pref_show_context_menu_voice_profile_default)) {
      return;
    }

    ListSubMenu subMenu =
        menu.addSubMenu(
            /* groupId= */ 0,
            /* itemId= */ R.id.voice_profile_menu,
            ORDER_VOICE_PROFILES,
            service.getString(R.string.title_selector_voice_profile));
    // Shown only once there is a profile to choose besides Meridian default.
    if (!VoiceProfileMenuProcessor.prepareVoiceProfileSubMenu(service, pipeline, subMenu)) {
      menu.removeItem(R.id.voice_profile_menu);
    }
  }

  /** Adds a sub menu to choose how emoji are read, titled with the current choice. */
  private void addEmojiMenuIfValid(ContextMenu menu) {
    menu.removeItem(R.id.emoji_menu);
    if (!showMenuItem(
        R.string.pref_show_context_menu_emoji_setting_key,
        R.bool.pref_show_context_menu_emoji_default)) {
      return;
    }
    SharedPreferences prefs = SharedPreferencesUtils.getSharedPreferences(service);
    String[] values = service.getResources().getStringArray(R.array.pref_emoji_speech_values);
    String[] entries = service.getResources().getStringArray(R.array.pref_emoji_speech_entries);
    String current =
        SharedPreferencesUtils.getStringPref(
            prefs,
            service.getResources(),
            R.string.pref_emoji_speech_key,
            R.string.pref_emoji_speech_default);
    int currentIndex = Math.max(0, Arrays.asList(values).indexOf(current));
    ListSubMenu subMenu =
        menu.addSubMenu(
            /* groupId= */ 0,
            /* itemId= */ R.id.emoji_menu,
            ORDER_EMOJI,
            service.getString(R.string.emoji_speech_state, entries[currentIndex]));
    for (int i = 0; i < values.length; i++) {
      String value = values[i];
      String entry = entries[i];
      ContextMenuItem item =
          ContextMenu.createMenuItem(service, R.id.group_emoji, Menu.NONE, Menu.NONE, entry);
      item.setOnMenuItemClickListener(
          (OnContextMenuItemClickListener)
              clicked -> {
                SharedPreferencesUtils.putStringPref(
                    prefs, service.getResources(), R.string.pref_emoji_speech_key, value);
                pipeline.returnFeedback(
                    EVENT_ID_UNTRACKED,
                    Feedback.speech(
                        service.getString(R.string.emoji_speech_state, entry),
                        SpeakOptions.create()
                            .setFlags(
                                FeedbackItem.FLAG_NO_HISTORY
                                    | FeedbackItem.FLAG_FORCE_FEEDBACK_ALL)));
                return true;
              });
      subMenu.add(item);
    }
  }

  /**
   * Adds a sub menu to choose the keyboard echo for {@code input}, titled with the current choice.
   * Watches have only the on-screen keyboard's.
   */
  private void addKeyboardEchoMenuIfValid(
      ContextMenu menu, TypingInput input, @IdRes int menuId, @StringRes int prefKeyId) {
    menu.removeItem(menuId);
    if (!showMenuItem(prefKeyId, R.bool.pref_show_context_menu_keyboard_echo_default)
        || (FormFactorUtils.isAndroidWear() && input != TypingInput.ON_SCREEN_KEYBOARD)) {
      return;
    }
    SharedPreferences prefs = SharedPreferencesUtils.getSharedPreferences(service);
    Resources res = service.getResources();
    ListSubMenu subMenu =
        menu.addSubMenu(
            /* groupId= */ 0,
            menuId,
            ORDER_KEYBOARD_ECHO,
            KeyboardEchoSettings.state(res, input, KeyboardEchoSettings.read(prefs, res, input)));
    for (int echo : KeyboardEchoSettings.choices(res)) {
      ContextMenuItem item =
          ContextMenu.createMenuItem(
              service,
              R.id.group_keyboard_echo,
              Menu.NONE,
              Menu.NONE,
              KeyboardEchoSettings.choiceName(res, echo));
      item.setOnMenuItemClickListener(
          (OnContextMenuItemClickListener)
              clicked -> {
                KeyboardEchoSettings.write(prefs, res, input, echo);
                pipeline.returnFeedback(
                    EVENT_ID_UNTRACKED,
                    Feedback.speech(
                        KeyboardEchoSettings.state(res, input, echo),
                        SpeakOptions.create()
                            .setFlags(
                                FeedbackItem.FLAG_NO_HISTORY
                                    | FeedbackItem.FLAG_FORCE_FEEDBACK_ALL)));
                return true;
              });
      subMenu.add(item);
    }
  }

  private void addNewActionMenus(ContextMenu menu) {
    addAfterMenuCloses(
        menu,
        R.id.text_statistics_menu,
        ORDER_EXTRA_ACTIONS,
        service.getString(R.string.shortcut_text_statistics),
        node -> service.performCatalogAction(service.getString(R.string.shortcut_value_text_statistics)));
    addAfterMenuCloses(
        menu,
        R.id.lock_screen_menu,
        ORDER_EXTRA_ACTIONS,
        service.getString(R.string.shortcut_lock_screen),
        node -> service.performCatalogAction(service.getString(R.string.shortcut_value_lock_screen)));
    addAfterMenuCloses(
        menu,
        R.id.media_previous_menu,
        ORDER_EXTRA_ACTIONS,
        service.getString(R.string.shortcut_media_previous),
        node -> service.performCatalogAction(service.getString(R.string.shortcut_value_media_previous)));
    addAfterMenuCloses(
        menu,
        R.id.media_next_menu,
        ORDER_EXTRA_ACTIONS,
        service.getString(R.string.shortcut_media_next),
        node -> service.performCatalogAction(service.getString(R.string.shortcut_value_media_next)));
    addAfterMenuCloses(
        menu,
        R.id.copy_focused_menu,
        ORDER_EXTRA_ACTIONS,
        service.getString(R.string.shortcut_copy_focused),
        node -> service.performCatalogAction(service.getString(R.string.shortcut_value_copy_focused)));
    addAfterMenuCloses(
        menu,
        R.id.granular_editing_menu,
        ORDER_GRANULAR_EDITING,
        service.getString(R.string.granular_editing_title),
        node -> service.performCatalogAction(service.getString(R.string.shortcut_value_granular_editing)));
    addAfterMenuCloses(
        menu,
        R.id.edit_spoken_text_menu,
        ORDER_EDIT_SPOKEN_TEXT,
        service.getString(R.string.shortcut_edit_spoken_text),
        node -> service.performCatalogAction(service.getString(R.string.shortcut_value_edit_spoken_text)));
    addAfterMenuCloses(
        menu,
        R.id.clear_all_text_menu,
        ORDER_EXTRA_ACTIONS,
        service.getString(R.string.shortcut_clear_all_text),
        node -> service.performCatalogAction(service.getString(R.string.shortcut_value_clear_all_text)));
    addAfterMenuCloses(
        menu,
        R.id.direct_tap_menu,
        ORDER_EXTRA_ACTIONS,
        service.getString(R.string.shortcut_direct_tap),
        node -> service.performCatalogAction(service.getString(R.string.shortcut_value_direct_tap)));
    addAfterMenuCloses(
        menu,
        R.id.take_screenshot_menu,
        ORDER_EXTRA_ACTIONS,
        service.getString(R.string.shortcut_take_screenshot),
        node -> service.performCatalogAction(service.getString(R.string.shortcut_value_take_screenshot)));
    addAfterMenuCloses(
        menu,
        R.id.toggle_touch_exploration_menu,
        ORDER_EXTRA_ACTIONS,
        service.getString(R.string.shortcut_toggle_touch_exploration),
        node ->
            service.performCatalogAction(
                service.getString(R.string.shortcut_value_toggle_touch_exploration)));
    addAfterMenuCloses(
        menu,
        R.id.monitor_focus_menu,
        ORDER_EXTRA_ACTIONS,
        service.getString(R.string.shortcut_monitor_focus),
        node -> service.performCatalogAction(service.getString(R.string.shortcut_value_monitor_focus)));
    addAfterMenuCloses(
        menu,
        R.id.auto_translate_menu,
        ORDER_EXTRA_ACTIONS,
        service.getString(R.string.shortcut_auto_translate),
        node ->
            service.performCatalogAction(service.getString(R.string.shortcut_value_auto_translate)));
    addAfterMenuCloses(
        menu,
        R.id.copy_more_menu,
        ORDER_EXTRA_ACTIONS,
        service.getString(R.string.shortcut_copy_more),
        node -> service.performCatalogAction(service.getString(R.string.shortcut_value_copy_more)));
    addAfterMenuCloses(
        menu,
        R.id.copy_full_screen_menu,
        ORDER_EXTRA_ACTIONS,
        service.getString(R.string.shortcut_copy_full_screen),
        node ->
            service.performCatalogAction(
                service.getString(R.string.shortcut_value_copy_full_screen)));
    addAfterMenuCloses(
        menu,
        R.id.take_focus_screenshot_menu,
        ORDER_EXTRA_ACTIONS,
        service.getString(R.string.shortcut_take_focus_screenshot),
        node ->
            service.performCatalogAction(
                service.getString(R.string.shortcut_value_take_focus_screenshot)));
    addAfterMenuCloses(
        menu,
        R.id.screen_recognition_menu,
        ORDER_EXTRA_ACTIONS,
        service.getString(R.string.shortcut_screen_recognition),
        node ->
            service.performCatalogAction(
                service.getString(R.string.shortcut_value_screen_recognition)));
    addAfterMenuCloses(
        menu, R.id.read_captcha_menu, ORDER_EXTRA_ACTIONS, service.getString(R.string.shortcut_read_captcha),
        node -> service.performCatalogActionOnNode(
            service.getString(R.string.shortcut_value_read_captcha), node));
    addAfterMenuCloses(menu, R.id.subtitles_menu, ORDER_EXTRA_ACTIONS, service.getString(R.string.subtitle_toggle),
        node -> service.performCatalogAction(service.getString(R.string.shortcut_value_subtitles)));
    addAfterMenuCloses(menu, R.id.subtitle_find_again_menu, ORDER_EXTRA_ACTIONS, service.getString(R.string.subtitle_find_again),
        node -> service.performCatalogAction(service.getString(R.string.shortcut_value_subtitle_find_again)));
  }

  private void addDimOrBrightenScreen(ContextMenu menu) {
    menu.removeItem(R.id.disable_dimming);
    menu.removeItem(R.id.enable_dimming);

    if (FormFactorUtils.isAndroidXr()) {
      return;
    }

    if (!showMenuItem(
        R.string.pref_show_context_menu_dim_or_brighten_setting_key,
        R.bool.pref_show_context_menu_dim_or_brighten_default)) {
      return;
    }

    // Add Dim Screen items depending on API level and current device lock state.
    boolean shouldShowDimOrBrightenScreen = DimScreenActor.isSupportedbyPlatform(service);
    LogUtils.d(TAG, "Dim or Brighten screen functionality added: " + shouldShowDimOrBrightenScreen);
    if (!shouldShowDimOrBrightenScreen) {
      return;
    }
    if (actorState.getDimScreen().isDimmingEnabled()) {
      menu.add(
          /* groupId= */ 0,
          R.id.disable_dimming,
          ORDER_SHOW_HIDE_SCREEN,
          R.string.shortcut_disable_dimming);
    } else {
      menu.add(
          /* groupId= */ 0,
          R.id.enable_dimming,
          ORDER_SHOW_HIDE_SCREEN,
          R.string.shortcut_enable_dimming);
    }
  }

  private void addPauseBacktalk(ContextMenu menu) {
    menu.removeItem(R.id.pause_backtalk);

    // A watch has no volume keys or keyboard to resume with, and the paused notification needs a
    // permission watches rarely grant, so pausing could leave the user without a screen reader. On
    // a TV, the volume keys often go to the TV or a soundbar, and there is no notification shade.
    if (FormFactorUtils.isAndroidWear() || FormFactorUtils.isAndroidTv()) {
      return;
    }
    if (!showMenuItem(
        R.string.pref_show_context_menu_pause_backtalk_setting_key,
        R.bool.pref_show_context_menu_pause_backtalk_default)) {
      return;
    }

    menu.add(
        /* groupId= */ 0, R.id.pause_backtalk, ORDER_PAUSE_BACKTALK, R.string.title_pause_backtalk);
  }

  private void addTurnOff(ContextMenu menu) {
    menu.removeItem(R.id.turn_off_sandfly);
    if (!showMenuItem(
        R.string.pref_show_context_menu_turn_off_setting_key,
        R.bool.pref_show_context_menu_turn_off_default)) {
      return;
    }
    menu.add(
        /* groupId= */ 0, R.id.turn_off_sandfly, ORDER_PAUSE_BACKTALK, R.string.turn_off_talkback);
  }

  private void addTellingTimeActionMenu(ContextMenu menu, SharedPreferences prefs) {
    menu.removeItem(R.id.disable_telling_time);
    menu.removeItem(R.id.enable_telling_time);

    if (!showMenuItem(
        R.string.pref_show_context_menu_control_telling_time_setting_key,
        R.bool.pref_show_context_menu_control_telling_time_default)) {
      return;
    }

    boolean enabledTellTime =
        SharedPreferencesUtils.getBooleanPref(
            prefs,
            service.getResources(),
            R.string.pref_speak_time_key,
            R.bool.pref_tell_time_default);
    if (enabledTellTime) {
      menu.add(
          /* groupId= */ 0,
          R.id.disable_telling_time,
          ORDER_TELL_TIME,
          R.string.shortcut_disable_speak_time);
    } else {
      menu.add(
          /* groupId= */ 0,
          R.id.enable_telling_time,
          ORDER_TELL_TIME,
          R.string.shortcut_enable_speak_time);
    }
  }

  // Adds menu item of window action to menu
  private void addWindowActionMenu(ContextMenu menu) {
    menu.removeItem(R.id.window_menu);

    if (!showMenuItem(
        R.string.pref_show_context_menu_system_action_setting_key,
        R.bool.pref_show_context_menu_system_action_default)) {
      return;
    }

    if (!FeatureSupport.supportGetSystemActions(service)
        || ScreenMonitor.isDeviceLocked(service)
        || !SettingsUtils.allowLinksOutOfSettings(service)) {
      return;
    }
    ListSubMenu subMenu =
        menu.addSubMenu(
            /* groupId= */ 0,
            /* itemId= */ R.id.window_menu,
            ORDER_SYSTEM_ACTIONS,
            /* title= */ service.getString(R.string.system_actions));
    if (!WindowNavigationMenuProcessor.prepareWindowSubMenu(service, subMenu, pipeline)) {
      menu.removeItem(R.id.window_menu);
    }
  }

  private void addSandflyProItems(ContextMenu menu) {
    addSandflyProItem(
        menu,
        R.id.recognize_screen_menu,
        R.string.pref_show_context_menu_recognize_screen_setting_key,
        R.bool.pref_show_context_menu_recognize_screen_default,
        SandflyAi.COMMAND_RECOGNIZE_SCREEN);
    addSandflyProItem(
        menu,
        R.id.screen_recognition_app_menu,
        R.string.pref_show_context_menu_screen_recognition_app_setting_key,
        R.bool.pref_show_context_menu_screen_recognition_app_default,
        SandflyAi.COMMAND_SCREEN_RECOGNITION_IN_APP);
  }

  private void addSandflyProItem(
      ContextMenu menu, int itemId, @StringRes int showKey, @BoolRes int showDefault, String command) {
    SandflyAiFeatures features = SandflyAi.getFeatures();
    if (features == null || !showMenuItem(showKey, showDefault)) {
      return;
    }
    @Nullable Pair<CharSequence, Runnable> item = features.menuItem(service, command);
    if (item != null) {
      addAfterMenuCloses(
          menu, itemId, ORDER_IMAGE_CAPTION, item.getFirst(), node -> item.getSecond().run());
    }
  }

  private void addScriptCommands(ContextMenu menu) {
    if (requestedItemId == R.id.script_command) {
      List<ScriptMenuItem> scripts = Scripts.menuItems();
      if (!scripts.isEmpty()) {
        ListSubMenu subMenu = menu.addSubMenu(0, R.id.script_command, ORDER_SCRIPT_COMMANDS,
            service.getString(R.string.menu_gesture_script_command));
        for (ScriptMenuItem script : scripts) {
          addAfterMenuCloses(subMenu, R.id.script_command, ORDER_SCRIPT_COMMANDS, script.getTitle(), script::run);
        }
      }
      return;
    }
    for (ScriptMenuItem scriptItem : Scripts.menuItems()) {
      addAfterMenuCloses(
          menu, R.id.script_command, ORDER_SCRIPT_COMMANDS, scriptItem.getTitle(), scriptItem::run);
    }
  }

  private void addScriptTool(
      ContextMenu menu,
      int itemId,
      int order,
      @StringRes int showKey,
      @BoolRes int showDefault,
      @StringRes int title,
      BiConsumer<@Nullable AccessibilityNodeInfoCompat, Consumer<String>> tool) {
    menu.removeItem(itemId);
    if (showMenuItem(showKey, showDefault)) {
      addAfterMenuCloses(
          menu,
          itemId,
          order,
          service.getString(title),
          node ->
              tool.accept(
                  node,
                  message ->
                      pipeline.returnFeedback(EVENT_ID_UNTRACKED, Feedback.speech(message))));
    }
  }

  private void addAfterMenuCloses(
      ContextMenu menu,
      int itemId,
      int order,
      CharSequence title,
      Consumer<@Nullable AccessibilityNodeInfoCompat> action) {
    @Nullable AccessibilityNodeInfoCompat node = currentNode;
    ContextMenuItem item = menu.add(0, itemId, order, title);
    item.setOnMenuItemClickListener(
        clicked -> {
          action.accept(node);
          return true;
        });
    item.setDeferredType(DeferredType.WINDOWS_STABLE);
    item.setSkipRefocusEvents(true);
    item.setSkipWindowEvents(true);
  }

  private static void setMenuItemShowsDialog(ContextMenu menu, int itemId, boolean showsDialog) {
    @Nullable ContextMenuItem item = menu.findItemInMenuOrSubmenus(itemId);
    if (item != null) {
      item.setShowsAlertDialog(showsDialog);
    }
  }

  private static void setMenuItemDeferredType(
      ContextMenu menu, int itemId, DeferredType deferAction) {
    @Nullable ContextMenuItem item = menu.findItemInMenuOrSubmenus(itemId);
    if (item != null) {
      item.setDeferredType(deferAction);
    }
  }

  private static void setSkipRefocusAndWindowAnnounce(ContextMenu menu, int itemId, boolean skip) {
    @Nullable ContextMenuItem item = menu.findItemInMenuOrSubmenus(itemId);
    if (item != null) {
      item.setSkipRefocusEvents(skip);
      item.setSkipWindowEvents(skip);
    }
  }

  /** Appends any extra commands pinned to the Meridian menu from the unified Commands list. */
  private void appendPinnedCommandItems(ContextMenu menu, SharedPreferences prefs) {
    java.util.Set<String> pinned =
        com.google.android.accessibility.talkback.commands.UnifiedCommandBindings
            .pinnedMeridianMenuCommands(prefs);
    if (pinned.isEmpty()) {
      return;
    }
    int order = 9000;
    for (String commandValue : pinned) {
      if (commandValue == null
          || commandValue.isEmpty()
          || commandValue.equals(service.getString(R.string.shortcut_value_voice_commands))) {
        continue;
      }
      String label =
          com.google.android.accessibility.talkback.commands.Commands.label(service, commandValue);
      if (label == null || label.isEmpty()) {
        continue;
      }
      ContextMenuItem item = menu.add(0, Menu.NONE, order++, label);
      item.setOnMenuItemClickListener(
          clicked -> {
            service.performUnifiedCommand(commandValue);
            return true;
          });
      item.setDeferredType(DeferredType.WINDOWS_STABLE);
    }
  }
}