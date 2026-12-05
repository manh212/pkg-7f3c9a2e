/*
 * Copyright (C) 2023 Google Inc.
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

package com.google.android.accessibility.talkback.training;

import static com.google.android.accessibility.talkback.trainingcommon.NavigationButtonBar.DEFAULT_BUTTONS;
import static com.google.android.accessibility.talkback.trainingcommon.PageConfig.PageAndContentPredicate.SUPPORT_SYSTEM_ACTIONS;

import com.google.android.accessibility.talkback.R;
import com.google.android.accessibility.talkback.trainingcommon.PageConfig;
import com.google.android.accessibility.talkback.trainingcommon.PageConfig.PageId;
import com.google.android.accessibility.talkback.trainingcommon.TrainingConfig;
import com.google.common.collect.ImmutableList;

/** The {@link PageConfig} and {@link TrainingConfig} of voice command and help page. */
final class VoiceCommandAndHelpConfigs {

  private VoiceCommandAndHelpConfigs() {}

  ////////////////////////////////////////////////////////////////////////////////////////////////
  // Pages
  static final PageConfig.Builder VoiceCommandOverView =
      PageConfig.builder(PageId.PAGE_ID_VOICE_COMMAND_OVERVIEW, R.string.voice_commands_help_title)
          .hidePageNumber()
          .setEndOfSection()
          .addText(
              R.string.voice_commands_help_description, ImmutableList.of(R.string.title_pref_help))
          .addText(R.string.voice_commands_help_hint)
          .addLink(
              R.string.shortcut_title_reading_control,
              R.string.voice_commands_help_reading_controls_description,
              R.drawable.quantum_gm_ic_hearing_googblue_24,
              R.string.voice_commands_help_reading_controls_title)
          .addLink(
              R.string.voice_commands_help_find_items_title,
              R.string.voice_commands_help_find_items_description,
              R.drawable.quantum_gm_ic_search_googblue_24,
              R.string.voice_commands_help_find_items_title)
          .addLink(
              R.string.shortcut_title_text_editing,
              R.string.voice_commands_help_text_editing_description,
              R.drawable.quantum_gm_ic_text_fields_alt_googblue_24,
              R.string.shortcut_title_text_editing)
          .addLink(
              R.string.voice_commands_help_device_navigation_title,
              R.string.voice_commands_help_device_navigation_description,
              R.drawable.quantum_gm_ic_smartphone_googblue_24,
              R.string.voice_commands_help_device_navigation_title)
          .addLink(
              R.string.voice_commands_help_other_commands_title,
              R.string.voice_commands_help_other_commands_description,
              R.drawable.quantum_gm_ic_more_horiz_googblue_24,
              R.string.voice_commands_help_other_commands_title);

  static final PageConfig.Builder VoiceCommandReadingControls =
      PageConfig.builder(
              PageId.PAGE_ID_VOICE_COMMAND_READING_CONTROLS,
              R.string.voice_commands_help_reading_controls_title)
          .addTextWithBullet(R.string.shortcut_read_from_current)
          .addTextWithBullet(R.string.title_read_from_top)
          .addTextWithBullet(R.string.voice_commands_help_next)
          .addSubText(R.string.voice_commands_help_next_description)
          .addTextWithBullet(R.string.voice_commands_help_navigation)
          .addSubText(R.string.voice_commands_help_navigation_description)
          .addTextWithBullet(R.string.voice_commands_help_speech_rate)
          .addSubText(R.string.voice_commands_help_speech_rate_description)
          .addTextWithBullet(R.string.voice_commands_help_verbosity)
          .addSubText(R.string.voice_commands_help_verbosity_description)
          .addTextWithBullet(R.string.voice_commands_first)
          .addSubText(R.string.voice_commands_help_first_description)
          .addTextWithBullet(R.string.voice_commands_last)
          .addSubText(R.string.voice_commands_help_last_description)
          .addTextWithBullet(R.string.voice_commands_help_item_number)
          .addSubText(R.string.voice_commands_help_item_number_description)
          .addTextWithBullet(R.string.voice_commands_languages)
          .addSubText(R.string.voice_commands_help_languages_description);

  static final PageConfig.Builder VoiceCommandFindItems =
      PageConfig.builder(
              PageId.PAGE_ID_VOICE_COMMAND_FIND_ITEMS,
              R.string.voice_commands_help_find_items_title)
          .addTextWithBullet(R.string.voice_commands_help_find_text)
          .addSubText(R.string.voice_commands_help_find_text_description)
          .addTextWithBullet(R.string.voice_commands_find)
          .addSubText(R.string.voice_commands_help_find_description)
          .addTextWithBullet(R.string.voice_commands_screen_search)
          .addSubText(R.string.voice_commands_help_screen_search_description)
          .addTextWithBullet(R.string.voice_commands_help_web_search_title)
          .addSubText(R.string.voice_commands_help_web_search_description);

  static final PageConfig.Builder VoiceCommandTextEditing =
      PageConfig.builder(
              PageId.PAGE_ID_VOICE_COMMAND_TEXT_EDITING, R.string.shortcut_title_text_editing)
          .addTextWithBullet(R.string.voice_commands_help_type_text)
          .addSubText(R.string.voice_commands_help_type_text_description)
          .addTextWithBullet(android.R.string.selectAll)
          .addTextWithBullet(R.string.voice_commands_select)
          .addTextWithBullet(R.string.voice_commands_deselect)
          .addTextWithBullet(android.R.string.copy)
          .addSubText(R.string.voice_commands_help_copy_description)
          .addTextWithBullet(android.R.string.cut)
          .addSubText(R.string.voice_commands_help_cut_description)
          .addTextWithBullet(R.string.voice_commands_delete)
          .addSubText(R.string.voice_commands_help_delete_description)
          .addTextWithBullet(android.R.string.paste)
          .addTextWithBullet(R.string.voice_commands_edit_options);

  static final PageConfig.Builder VoiceCommandDeviceNavigation =
      PageConfig.builder(
              PageId.PAGE_ID_VOICE_COMMAND_DEVICE_NAVIGATION,
              R.string.voice_commands_help_device_navigation_title)
          .hidePageNumber()
          .addTextWithBullet(R.string.voice_commands_home)
          .addTextWithBullet(R.string.voice_commands_back)
          .addTextWithBullet(R.string.voice_commands_notifications)
          .addTextWithBullet(R.string.voice_commands_quick_settings)
          .addTextWithBullet(R.string.voice_commands_overview)
          .addSubText(R.string.voice_commands_help_overview_description)
          .addTextWithBullet(R.string.voice_commands_all_apps, SUPPORT_SYSTEM_ACTIONS)
          .addTextWithBullet(R.string.voice_commands_assistant)
          .addSubText(R.string.voice_commands_help_assistant_description)
          .addTextWithBullet(R.string.voice_commands_help_device_controls_title)
          .addSubText(R.string.voice_commands_help_device_controls_description)
          .addTextWithBullet(R.string.voice_commands_help_quick_status_title)
          .addSubText(R.string.voice_commands_help_quick_status_description);

  static final PageConfig.Builder VoiceCommandOtherCommands =
      PageConfig.builder(
              PageId.PAGE_ID_VOICE_COMMAND_OTHER_COMMANDS,
              R.string.voice_commands_help_other_commands_title)
          .addTextWithBullet(R.string.voice_commands_talkback_settings)
          .addTextWithBullet(R.string.shortcut_enable_dimming)
          .addSubText(R.string.voice_commands_help_hide_screen_description)
          .addTextWithBullet(R.string.shortcut_disable_dimming)
          .addSubText(R.string.voice_commands_help_show_screen_description)
          .addTextWithBullet(R.string.title_custom_action)
          .addSubText(R.string.voice_commands_help_actions_description)
          .addTextWithBullet(R.string.voice_commands_help_label)
          .addSubText(R.string.voice_commands_help_label_description)
          .addTextWithBullet(R.string.voice_commands_help_live_recognition_title)
          .addSubText(R.string.voice_commands_help_live_recognition_description)
          .addTextWithBullet(R.string.voice_commands_help_daily_shortcuts_title)
          .addSubText(R.string.voice_commands_help_daily_shortcuts_description)
          .addTextWithBullet(R.string.voice_commands_help_widget_title)
          .addSubText(R.string.voice_commands_help_widget_description)
          .addTextWithBullet(R.string.voice_commands_stop)
          .addSubText(R.string.voice_commands_help_stop_description);

  static final PageConfig.Builder VoiceCommandNumbers =
      PageConfig.builder(
              PageId.PAGE_ID_VOICE_COMMAND_NUMBERS, R.string.voice_commands_help_numbers_title)
          .addTextWithBullet(R.string.voice_commands_help_volume)
          .addSubText(R.string.voice_commands_help_volume_description)
          .addTextWithBullet(R.string.voice_commands_help_volume_step)
          .addSubText(R.string.voice_commands_help_volume_step_description)
          .addTextWithBullet(R.string.voice_commands_help_brightness_title)
          .addSubText(R.string.voice_commands_help_brightness_description)
          .addTextWithBullet(R.string.voice_commands_help_alarm)
          .addSubText(R.string.voice_commands_help_alarm_description)
          .addTextWithBullet(R.string.voice_commands_help_alarm_clock)
          .addSubText(R.string.voice_commands_help_alarm_clock_description)
          .addTextWithBullet(R.string.voice_commands_help_repeat)
          .addSubText(R.string.voice_commands_help_repeat_description)
          .addTextWithBullet(R.string.voice_commands_help_word_numbers)
          .addSubText(R.string.voice_commands_help_word_numbers_description);

  static final PageConfig.Builder VoiceCommandYourWay =
      PageConfig.builder(
              PageId.PAGE_ID_VOICE_COMMAND_YOUR_WAY, R.string.voice_commands_help_your_way_title)
          .addTextWithBullet(R.string.voice_commands_help_call_title)
          .addSubText(R.string.voice_commands_help_call_description)
          .addTextWithBullet(R.string.voice_commands_help_message_title)
          .addSubText(R.string.voice_commands_help_message_description)
          .addTextWithBullet(R.string.voice_commands_help_task_assistant_title)
          .addSubText(R.string.voice_commands_help_task_assistant_description)
          .addTextWithBullet(R.string.voice_commands_help_open_app)
          .addSubText(R.string.voice_commands_help_open_app_description)
          .addTextWithBullet(R.string.voice_commands_help_chain)
          .addSubText(R.string.voice_commands_help_chain_description)
          .addTextWithBullet(R.string.voice_commands_help_continuous)
          .addSubText(R.string.voice_commands_help_continuous_description)
          .addTextWithBullet(R.string.voice_commands_help_teach)
          .addSubText(R.string.voice_commands_help_teach_description)
          .addTextWithBullet(R.string.voice_commands_help_ai)
          .addSubText(R.string.voice_commands_help_ai_description)
          .addTextWithBullet(R.string.voice_commands_help_custom_words)
          .addSubText(R.string.voice_commands_help_custom_words_description);

  ////////////////////////////////////////////////////////////////////////////////////////////////
  // Training

  public static final TrainingConfig VOICE_COMMAND_HELP =
      TrainingConfig.builder(R.string.voice_commands_help_title)
          .addPageWithoutNumberAndNavigationBar(VoiceCommandOverView)
          .addPageEndOfSection(VoiceCommandReadingControls)
          .addPageEndOfSection(VoiceCommandFindItems)
          .addPageEndOfSection(VoiceCommandTextEditing)
          .addPageEndOfSection(VoiceCommandDeviceNavigation)
          .addPageEndOfSection(VoiceCommandNumbers)
          .addPageEndOfSection(VoiceCommandYourWay)
          .addPageEndOfSection(VoiceCommandOtherCommands)
          .setButtons(DEFAULT_BUTTONS)
          .setSupportNavigateUpArrow(true)
          .build();
}
