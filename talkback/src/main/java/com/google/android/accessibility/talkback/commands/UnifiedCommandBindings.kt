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

package com.google.android.accessibility.talkback.commands

import android.content.Context
import android.content.SharedPreferences
import android.provider.Settings
import com.google.android.accessibility.talkback.appstore.MeridianLauncherIntegration
import com.google.android.accessibility.talkback.appstore.PluginManager
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.contextmenu.TalkbackMenuProcessor
import com.google.android.accessibility.talkback.selector.SelectorController.Setting
import com.google.android.accessibility.talkback.gesture.AppGestures
import com.google.android.accessibility.talkback.gesture.BackTapCommands
import com.google.android.accessibility.talkback.gesture.CustomMenus
import com.google.android.accessibility.talkback.gesture.GestureProfiles
import com.google.android.accessibility.talkback.floatingkeys.FloatingKeySettings
import com.google.android.accessibility.talkback.gesture.TapTextActions
import com.google.android.accessibility.talkback.gesture.extended.EdgeGesture
import com.google.android.accessibility.talkback.keyboard.KeyComboManager
import com.google.android.accessibility.talkback.keyboard.KeyComboModel
import com.google.android.accessibility.talkback.volume.VolumeKeyManager
import com.google.android.accessibility.utils.FeatureSupport
import java.util.LinkedHashSet

/**
 * Unified index and mutation layer for every assignable input and menu surface in Meridian:
 * screen gestures, fingerprint gestures, edge gestures, back-tap, hardware keyboard shortcuts,
 * volume keys, Meridian menu, custom menus, gesture profiles, and per-app gestures.
 */
object UnifiedCommandBindings {

  const val PREF_PINNED_MERIDIAN_MENU_COMMANDS = "pref_context_menu_pinned_commands"

  enum class TargetKind {
    TOUCH_GESTURE,
    FINGERPRINT_GESTURE,
    EDGE_GESTURE,
    BACK_TAP,
    KEYBOARD_SHORTCUT,
    VOLUME_KEY,
    FLOATING_KEY,
    MERIDIAN_MENU,
    CUSTOM_MENU,
    GESTURE_PROFILE,
    APP_GESTURE,
  }

  enum class ResetScope {
    TOUCH_AND_FINGERPRINT,
    EDGE_GESTURES,
    BACK_TAP,
    KEYBOARD_SHORTCUTS,
    VOLUME_KEYS,
    FLOATING_KEYS,
    MERIDIAN_MENU,
    ALL,
  }

  data class BindingEntry(
    val kind: TargetKind,
    val displayLabel: String,
    val slotKey: String,
    val extraId: String = "",
    val extraIndex: Int = -1,
  )

  data class VolumeSlot(val key: String, val label: String)

  data class FloatingKeySlotEntry(val slot: FloatingKeySettings.Slot, val label: String)

  private data class BuiltinMenuMapping(
    val shortcutValueRes: Int,
    val menuPrefKeyRes: Int,
    val defaultBoolRes: Int,
  )

  private val BUILTIN_MERIDIAN_MENU_MAPPINGS =
    listOf(
      BuiltinMenuMapping(
        R.string.shortcut_value_show_custom_actions,
        R.string.pref_show_context_menu_custom_action_setting_key,
        R.bool.pref_show_context_menu_custom_action_default,
      ),
      BuiltinMenuMapping(
        R.string.shortcut_value_describe_image,
        R.string.pref_show_context_menu_image_caption_setting_key,
        R.bool.pref_show_context_menu_image_caption_default,
      ),
      BuiltinMenuMapping(
        R.string.shortcut_value_screen_overview,
        R.string.pref_show_context_menu_summarize_view_setting_key,
        R.bool.pref_show_context_menu_summarize_view_default,
      ),
      BuiltinMenuMapping(
        R.string.shortcut_value_read_from_top,
        R.string.pref_show_context_menu_read_from_top_setting_key,
        R.bool.pref_show_context_menu_read_from_top_default,
      ),
      BuiltinMenuMapping(
        R.string.shortcut_value_read_from_current,
        R.string.pref_show_context_menu_read_from_current_setting_key,
        R.bool.pref_show_context_menu_read_from_current_default,
      ),
      BuiltinMenuMapping(
        R.string.shortcut_value_copy_last_spoken_phrase,
        R.string.pref_show_context_menu_copy_last_spoken_phrase_setting_key,
        R.bool.pref_show_context_menu_copy_last_spoken_phrase_default,
      ),
      BuiltinMenuMapping(
        R.string.shortcut_value_spell_last_spoken_phrase,
        R.string.pref_show_context_menu_spell_last_spoken_phrase_setting_key,
        R.bool.pref_show_context_menu_spell_last_spoken_phrase_default,
      ),
      BuiltinMenuMapping(
        R.string.shortcut_value_repeat_last_spoken_phrase,
        R.string.pref_show_context_menu_repeat_last_spoken_phrase_setting_key,
        R.bool.pref_show_context_menu_repeat_last_spoken_phrase_default,
      ),
      BuiltinMenuMapping(
        R.string.shortcut_value_translate_last_spoken_phrase,
        R.string.pref_show_context_menu_translate_last_spoken_phrase_setting_key,
        R.bool.pref_show_context_menu_translate_last_spoken_phrase_default,
      ),
      BuiltinMenuMapping(
        R.string.shortcut_value_show_language_options,
        R.string.pref_show_context_menu_language_setting_key,
        R.bool.pref_show_context_menu_language_default,
      ),
      BuiltinMenuMapping(
        R.string.shortcut_value_voice_profiles,
        R.string.pref_show_context_menu_voice_profile_setting_key,
        R.bool.pref_show_context_menu_voice_profile_default,
      ),
      BuiltinMenuMapping(
        R.string.shortcut_value_screen_search,
        R.string.pref_show_context_menu_find_on_screen_setting_key,
        R.bool.pref_show_context_menu_find_on_screen_default,
      ),
      BuiltinMenuMapping(
        R.string.shortcut_value_show_hide_screen,
        R.string.pref_show_context_menu_dim_or_brighten_setting_key,
        R.bool.pref_show_context_menu_dim_or_brighten_default,
      ),
      BuiltinMenuMapping(
        R.string.shortcut_value_pause_backtalk,
        R.string.pref_show_context_menu_pause_backtalk_setting_key,
        R.bool.pref_show_context_menu_pause_backtalk_default,
      ),
      BuiltinMenuMapping(
        R.string.shortcut_value_turn_off_sandfly,
        R.string.pref_show_context_menu_turn_off_setting_key,
        R.bool.pref_show_context_menu_turn_off_default,
      ),
      BuiltinMenuMapping(
        R.string.shortcut_value_inspect_item,
        R.string.pref_show_context_menu_inspect_item_setting_key,
        R.bool.pref_show_context_menu_inspect_item_default,
      ),
      BuiltinMenuMapping(
        R.string.shortcut_value_copy_item_details,
        R.string.pref_show_context_menu_copy_item_details_setting_key,
        R.bool.pref_show_context_menu_copy_item_details_default,
      ),
      BuiltinMenuMapping(
        R.string.shortcut_value_copy_screen_tree,
        R.string.pref_show_context_menu_copy_screen_tree_setting_key,
        R.bool.pref_show_context_menu_copy_screen_tree_default,
      ),
      BuiltinMenuMapping(
        R.string.shortcut_value_voice_commands,
        R.string.pref_show_context_menu_voice_commands_setting_key,
        R.bool.pref_show_context_menu_extra_default,
      ),
      BuiltinMenuMapping(
        R.string.shortcut_value_clipboard_history,
        R.string.pref_show_context_menu_clipboard_history_setting_key,
        R.bool.pref_show_context_menu_clipboard_history_default,
      ),
      BuiltinMenuMapping(
        R.string.shortcut_value_lock_screen,
        R.string.pref_show_context_menu_lock_screen_key,
        R.bool.pref_show_context_menu_extra_hidden_default,
      ),
      BuiltinMenuMapping(
        R.string.shortcut_value_copy_focused,
        R.string.pref_show_context_menu_copy_focused_key,
        R.bool.pref_show_context_menu_extra_hidden_default,
      ),
      BuiltinMenuMapping(
        R.string.shortcut_value_command_search,
        R.string.pref_show_context_menu_command_search_key,
        R.bool.pref_show_context_menu_extra_default,
      ),
      BuiltinMenuMapping(
        R.string.shortcut_value_speech_history,
        R.string.pref_show_context_menu_speech_history_key,
        R.bool.pref_show_context_menu_extra_default,
      ),
      BuiltinMenuMapping(
        R.string.shortcut_value_favorites,
        R.string.pref_show_context_menu_favorites_key,
        R.bool.pref_show_context_menu_extra_default,
      ),
      BuiltinMenuMapping(
        R.string.shortcut_value_edit_spoken_text,
        R.string.pref_show_context_menu_edit_spoken_text_key,
        R.bool.pref_show_context_menu_extra_default,
      ),
      BuiltinMenuMapping(
        R.string.shortcut_value_direct_tap,
        R.string.pref_show_context_menu_direct_tap_key,
        R.bool.pref_show_context_menu_extra_hidden_default,
      ),
      BuiltinMenuMapping(
        R.string.shortcut_value_monitor_focus,
        R.string.pref_show_context_menu_monitor_focus_key,
        R.bool.pref_show_context_menu_extra_hidden_default,
      ),
      BuiltinMenuMapping(
        R.string.shortcut_value_copy_full_screen,
        R.string.pref_show_context_menu_copy_full_screen_key,
        R.bool.pref_show_context_menu_extra_hidden_default,
      ),
      BuiltinMenuMapping(
        R.string.shortcut_value_take_focus_screenshot,
        R.string.pref_show_context_menu_focus_screenshot_key,
        R.bool.pref_show_context_menu_extra_hidden_default,
      ),
      BuiltinMenuMapping(
        R.string.shortcut_value_subtitle_find_again,
        R.string.pref_show_context_menu_subtitle_find_again_key,
        R.bool.pref_show_context_menu_extra_hidden_default,
      ),
      BuiltinMenuMapping(
        R.string.shortcut_value_granular_editing,
        R.string.pref_show_context_menu_granular_editing_key,
        R.bool.pref_show_context_menu_extra_default,
      ),
      BuiltinMenuMapping(
        R.string.shortcut_value_read_captcha,
        R.string.pref_show_context_menu_read_captcha_key,
        R.bool.pref_show_context_menu_extra_hidden_default,
      ),
    )

  @JvmStatic
  fun pinnedMeridianMenuCommands(prefs: SharedPreferences): Set<String> =
    prefs.getStringSet(PREF_PINNED_MERIDIAN_MENU_COMMANDS, emptySet()).orEmpty()

  private val REMOVED_DUPLICATE_COMMANDS: Set<String> =
    buildSet {
      // Duplicate, dead, or overly specific system/launcher commands
      add("SYSTEM_NOTIFICATIONS")
      add("SYSTEM_QUICK_SETTINGS")
      add(LauncherCommandActions.Action.SYSTEM_ACCESSIBILITY_SHORTCUT.value)
      add(LauncherCommandActions.Action.LATEST_ACTIVE_NOTIFICATION.value)
      add(LauncherCommandActions.Action.TOGGLE_RING_VIBRATE.value)
      add(LauncherCommandActions.Action.TIME_AND_BATTERY.value)
      add(LauncherCommandActions.Action.SCREEN_RECORDING.value)
      add(LauncherCommandActions.Action.DOLBY_ATMOS.value)
      add(LauncherCommandActions.Action.QUICK_SHARE.value)
      add(LauncherCommandActions.Action.COPY_QUICK_SETTINGS_TILES.value)
      add(LauncherCommandActions.Action.CAMERA.value)
      add(LauncherCommandActions.Action.DIALER.value)
      add(LauncherCommandActions.Action.WIFI_SETTINGS.value)
      add(LauncherCommandActions.Action.BLUETOOTH_SETTINGS.value)
      add("MENU_ACTION:recognize_screen_menu")
      add("MENU_ACTION:screen_recognition_app_menu")
      add("NEXT_GRANULARITY")
      add("PREVIOUS_GRANULARITY")
      add("EDGE_GESTURE_PREVIOUS_SENTENCE")
      add("EDGE_GESTURE_NEXT_SENTENCE")
      add("CHECK_SPELLING_ALL")
      add("WRITE_READING_CONTROL")
      add("WRITE_APP_NAME")

      // Redundant or unintuitive reading-control next/previous pairs
      // (keeps CHANGE_BRIGHTNESS and SWITCH_TTS_ENGINE)
      for (setting in listOf(
        Setting.GRANULARITY_SEARCH,
        Setting.WRAP_AROUND,
        Setting.ACTIONS,
        Setting.ADJUSTABLE_WIDGET,
        Setting.CHANGE_LIFT_TO_ACTIVATE,
        Setting.SCROLLING_SEQUENTIAL,
        Setting.CLIPBOARD_HISTORY,
        Setting.CALL_VOLUME,
        Setting.RING_VOLUME,
        Setting.NOTIFICATION_VOLUME,
        Setting.ALARM_VOLUME,
      )) {
        add(Commands.readingControlValue(setting, next = true))
        add(Commands.readingControlValue(setting, next = false))
      }

      // Overly granular web, heading-level (H1-H6), and form navigation commands
      for (name in listOf(
        "HEADING_1",
        "HEADING_2",
        "HEADING_3",
        "HEADING_4",
        "HEADING_5",
        "HEADING_6",
        "VISITED_LINK",
        "UNVISITED_LINK",
        "GRAPHIC",
        "LIST",
        "CHECKBOX",
        "RADIO",
        "COMBOBOX",
        "FOCUSABLE_ITEM",
      )) {
        add("PREVIOUS_$name")
        add("NEXT_$name")
      }
    }

  fun isPrunedCommand(value: String): Boolean = value in REMOVED_DUPLICATE_COMMANDS

  private val EXTRA_KEYBOARD_ONLY_COMMANDS: Set<String> =
    setOf(
      "TOGGLE_ARROW_KEY_NAV",
      "MENU_ACTION:keyboard_echo_physical_menu",
      "MENU_ACTION:show_keyboard_shortcuts",
    )

  private val LAUNCHER_ONLY_COMMANDS: Set<String> =
    setOf(
      LauncherCommandActions.Action.OPEN_DRAWER.value,
      LauncherCommandActions.Action.OPEN_LAUNCHER_SETTINGS.value,
    )

  fun isExternalKeyboardEnabled(context: Context, prefs: SharedPreferences): Boolean =
    prefs.getBoolean(
      context.getString(R.string.pref_use_external_keyboard_key),
      context.resources.getBoolean(R.bool.pref_use_external_keyboard_default),
    )

  fun isEdgeGesturesEnabled(prefs: SharedPreferences): Boolean =
    prefs.getBoolean(EdgeGesture.ENABLED, false)

  fun isBackTapEnabled(prefs: SharedPreferences): Boolean =
    prefs.getBoolean(BackTapCommands.PREF_BACK_TAP_ENABLED, false)

  fun isVolumeKeysManaged(prefs: SharedPreferences): Boolean =
    prefs.getBoolean(VolumeKeyManager.KEY_MANAGED, true)

  data class TargetOption(val id: String, val label: String)

  fun availableTargetOptions(
    context: Context,
    prefs: SharedPreferences,
    allGestureSlots: List<CommandBindings.GestureSlot>,
    command: Commands.Command? = null,
    keyComboManager: KeyComboManager? = null,
  ): List<TargetOption> {
    val touchSlots = filterAvailableTouchSlots(context, prefs, allGestureSlots)
    return buildList {
      if (touchSlots.any { it.fingerCount == 1 }) add(TargetOption("touch:1", "Chạm — 1 ngón tay"))
      if (touchSlots.any { it.fingerCount == 2 }) add(TargetOption("touch:2", "Chạm — 2 ngón tay"))
      if (touchSlots.any { it.fingerCount == 3 }) add(TargetOption("touch:3", "Chạm — 3 ngón tay"))
      if (touchSlots.any { it.fingerCount == 4 }) add(TargetOption("touch:4", "Chạm — 4 ngón tay"))
      if (isEdgeGesturesEnabled(prefs)) {
        add(TargetOption("edge:1:swipe", "Cạnh — 1 ngón tay (Vuốt)"))
        add(TargetOption("edge:1:tap", "Cạnh — 1 ngón tay (Chạm)"))
        add(TargetOption("edge:2", "Cạnh — 2 ngón tay"))
        add(TargetOption("edge:3", "Cạnh — 3 ngón tay"))
        add(TargetOption("edge:4", "Cạnh — 4 ngón tay"))
      }
      if (supportsFingerprintGestures(context)) {
        add(TargetOption("fingerprint", context.getString(R.string.commands_target_fingerprint_gesture)))
      }
      if (isBackTapEnabled(prefs)) {
        add(TargetOption("back_tap", context.getString(R.string.commands_target_back_tap)))
      }
      if (isVolumeKeysManaged(prefs)) {
        add(TargetOption("volume", context.getString(R.string.commands_target_volume_key)))
      }
      if (activeFloatingKeySlots(context, prefs).isNotEmpty()) {
        add(TargetOption("floating", context.getString(R.string.commands_target_floating_key)))
      }
      if (isExternalKeyboardEnabled(context, prefs)) {
        val canAssignKeyboard =
          if (command == null || keyComboManager == null) {
            true
          } else {
            val keyModel = keyComboManager.keyComboModel
            keyModel != null &&
              CommandBindings.isCustomizable(context, CommandBindings.keyboardKey(context, keyModel, command))
          }
        if (canAssignKeyboard) {
          add(TargetOption("keyboard", context.getString(R.string.commands_target_keyboard_shortcut)))
        }
      }
      add(TargetOption("meridian_menu", context.getString(R.string.commands_target_meridian_menu)))
      if (CustomMenus.menus(context).isNotEmpty()) {
        add(TargetOption("custom_menu", context.getString(R.string.commands_target_custom_menu)))
      }
      if (GestureProfiles.read(prefs).isNotEmpty()) {
        add(TargetOption("gesture_profile", context.getString(R.string.commands_target_gesture_profile)))
      }
      if (AppGestures.read(prefs).isNotEmpty()) {
        add(TargetOption("app_gesture", context.getString(R.string.commands_target_app_gesture)))
      }
    }
  }

  fun matchesTargetFilter(
    entry: BindingEntry,
    targetFilterId: String,
    allGestureSlots: List<CommandBindings.GestureSlot>,
  ): Boolean {
    if (targetFilterId == "all") return true
    return when (targetFilterId) {
      "touch:1", "touch:2", "touch:3", "touch:4" -> {
        if (entry.kind != TargetKind.TOUCH_GESTURE) return false
        val fingers = targetFilterId.substringAfter(':').toIntOrNull() ?: return false
        val slot = allGestureSlots.firstOrNull { it.key == entry.slotKey }
        slot?.fingerCount == fingers
      }
      "edge:1:swipe" -> {
        if (entry.kind != TargetKind.EDGE_GESTURE) return false
        val edge = EdgeGesture.values().firstOrNull { it.key == entry.slotKey }
        edge != null && edge.fingers == 1 && edge.isSwipe
      }
      "edge:1:tap" -> {
        if (entry.kind != TargetKind.EDGE_GESTURE) return false
        val edge = EdgeGesture.values().firstOrNull { it.key == entry.slotKey }
        edge != null && edge.fingers == 1 && edge.isTap
      }
      "edge:2", "edge:3", "edge:4" -> {
        if (entry.kind != TargetKind.EDGE_GESTURE) return false
        val fingers = targetFilterId.substringAfter(':').toIntOrNull() ?: return false
        val edge = EdgeGesture.values().firstOrNull { it.key == entry.slotKey }
        edge != null && edge.fingers == fingers
      }
      "fingerprint" -> entry.kind == TargetKind.FINGERPRINT_GESTURE
      "back_tap" -> entry.kind == TargetKind.BACK_TAP
      "volume" -> entry.kind == TargetKind.VOLUME_KEY
      "floating" -> entry.kind == TargetKind.FLOATING_KEY
      "keyboard" -> entry.kind == TargetKind.KEYBOARD_SHORTCUT
      "meridian_menu" -> entry.kind == TargetKind.MERIDIAN_MENU
      "custom_menu" -> entry.kind == TargetKind.CUSTOM_MENU
      "gesture_profile" -> entry.kind == TargetKind.GESTURE_PROFILE
      "app_gesture" -> entry.kind == TargetKind.APP_GESTURE
      else -> true
    }
  }

  fun isDeveloperCommandsEnabled(context: Context, prefs: SharedPreferences): Boolean =
    prefs.getBoolean(context.getString(R.string.pref_tree_debug_key), false)

  fun isBrailleKeyboardEnabled(context: Context): Boolean =
    try {
      val enabled =
        Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_INPUT_METHODS)
      !enabled.isNullOrEmpty() && enabled.contains("braille", ignoreCase = true)
    } catch (_: Throwable) {
      false
    }

  fun isMeridianLauncherEnabled(context: Context): Boolean =
    PluginManager.isInstalled(context, MeridianLauncherIntegration.PLUGIN_ID)

  fun isExtendedThreeFingerGesturesEnabled(prefs: SharedPreferences): Boolean =
    com.google.android.accessibility.talkback.gesture.extended.ExtendedGestures.isThreeFingerEnabled(prefs)

  fun isExtendedFourFingerGesturesEnabled(prefs: SharedPreferences): Boolean =
    com.google.android.accessibility.talkback.gesture.extended.ExtendedGestures.isFourFingerEnabled(prefs)

  fun isExtendedThreeFingerSlotKey(key: String): Boolean =
    stripGestureSetSuffix(key).startsWith("pref_extended_3finger_")

  fun isExtendedFourFingerSlotKey(key: String): Boolean =
    stripGestureSetSuffix(key).startsWith("pref_extended_4finger_")

  fun filterAvailableTouchSlots(
    context: Context,
    prefs: SharedPreferences,
    allGestureSlots: List<CommandBindings.GestureSlot>,
  ): List<CommandBindings.GestureSlot> {
    val threeExtended = isExtendedThreeFingerGesturesEnabled(prefs)
    val fourExtended = isExtendedFourFingerGesturesEnabled(prefs)
    return allGestureSlots.filter {
      !isBackTapKey(context, it.key) &&
        !isFingerprintKey(context, it.key) &&
        (threeExtended || !isExtendedThreeFingerSlotKey(it.key)) &&
        (fourExtended || !isExtendedFourFingerSlotKey(it.key))
    }
  }

  fun groupEdgeGesturesForFilter(
    context: Context,
    fingers: Int,
    swipesOnly: Boolean? = null,
  ): List<SlotGroup<EdgeGesture>> {
    val items =
      EdgeGesture.values().filter {
        it.fingers == fingers &&
          when (swipesOnly) {
            true -> it.isSwipe
            false -> it.isTap
            null -> true
          }
      }
    return EdgeGesture.Edge.values().mapNotNull { edge ->
      val sideItems = items.filter { it.edge == edge }
      if (sideItems.isEmpty()) null
      else {
        val edgeName = context.getString(edge.title)
        val title =
          when (swipesOnly) {
            true -> context.getString(R.string.commands_edge_group_swipe_fmt, edgeName)
            false -> context.getString(R.string.commands_edge_group_tap_fmt, edgeName)
            null -> edgeName
          }
        SlotGroup(title, sideItems)
      }
    }
  }

  fun filterVisibleCategories(
    context: Context,
    prefs: SharedPreferences,
    rawCategories: List<Commands.Category>,
  ): List<Commands.Category> {
    val keyboardOn = isExternalKeyboardEnabled(context, prefs)
    val devOn = isDeveloperCommandsEnabled(context, prefs)
    val brailleOn = isBrailleKeyboardEnabled(context)
    val launcherOn = isMeridianLauncherEnabled(context)
    return rawCategories.mapNotNull { cat ->
      if (!devOn && cat.titleRes == R.string.title_pref_category_developer_settings) return@mapNotNull null
      if (!brailleOn && cat.titleRes == R.string.commands_category_braille_keyboard) return@mapNotNull null
      val filtered =
        cat.commands.filter { cmd ->
          if (cmd.value in REMOVED_DUPLICATE_COMMANDS) return@filter false
          if (!keyboardOn && (cmd.value.startsWith(Commands.KEYBOARD_PREFIX) || cmd.value in EXTRA_KEYBOARD_ONLY_COMMANDS)) {
            return@filter false
          }
          if (!launcherOn && cmd.value in LAUNCHER_ONLY_COMMANDS) return@filter false
          true
        }
      if (filtered.isEmpty()) null
      else Commands.Category(cat.titleRes, filtered, cat.titleText, cat.id)
    }
  }

  fun isInMeridianMenu(context: Context, prefs: SharedPreferences, commandValue: String): Boolean {
    if (commandValue == context.getString(R.string.shortcut_value_voice_commands)) {
      TalkbackMenuProcessor.migrateOfflineAssistantMenuPreference(context, prefs)
    }
    val builtin = findBuiltinMenuMapping(context, commandValue)
    if (builtin != null) {
      return prefs.getBoolean(
        context.getString(builtin.menuPrefKeyRes),
        context.resources.getBoolean(builtin.defaultBoolRes),
      )
    }
    return commandValue in pinnedMeridianMenuCommands(prefs)
  }

  fun setInMeridianMenu(
    context: Context,
    prefs: SharedPreferences,
    commandValue: String,
    enabled: Boolean,
  ) {
    if (commandValue == context.getString(R.string.shortcut_value_voice_commands)) {
      TalkbackMenuProcessor.migrateOfflineAssistantMenuPreference(context, prefs)
    }
    val builtin = findBuiltinMenuMapping(context, commandValue)
    if (builtin != null) {
      prefs.edit().putBoolean(context.getString(builtin.menuPrefKeyRes), enabled).apply()
      return
    }
    val next = LinkedHashSet(pinnedMeridianMenuCommands(prefs))
    if (enabled) next.add(commandValue) else next.remove(commandValue)
    prefs.edit().putStringSet(PREF_PINNED_MERIDIAN_MENU_COMMANDS, next).apply()
  }

  private fun findBuiltinMenuMapping(context: Context, commandValue: String): BuiltinMenuMapping? =
    BUILTIN_MERIDIAN_MENU_MAPPINGS.firstOrNull { context.getString(it.shortcutValueRes) == commandValue }

  fun isBackTapKey(context: Context, key: String): Boolean {
    val dbl = context.getString(R.string.pref_shortcut_back_tap_double_key)
    val trp = context.getString(R.string.pref_shortcut_back_tap_triple_key)
    return key == dbl || key == trp || key.startsWith("$dbl-") || key.startsWith("$trp-")
  }

  fun isFingerprintKey(context: Context, key: String): Boolean {
    return key.startsWith("pref_shortcut_fingerprint_")
  }

  fun volumeSlots(context: Context): List<VolumeSlot> {
    val list = mutableListOf<VolumeSlot>()
    val sides = listOf("up" to "Tăng âm lượng", "down" to "Giảm âm lượng")
    val states =
      listOf(
        "" to "Màn hình bật",
        "_locked" to "Màn hình khóa",
        "_screen_off" to "Màn hình tắt",
      )
    for ((sideKey, sideLabel) in sides) {
      for ((stateSuffix, stateLabel) in states) {
        val actions =
          listOf(
            "pref_volume_${sideKey}_press${stateSuffix}_action" to "Nhấn 1 lần",
            "pref_volume_${sideKey}_2_press${stateSuffix}_action" to "Nhấn 2 lần",
            "pref_volume_${sideKey}_3_press${stateSuffix}_action" to "Nhấn 3 lần",
            "pref_volume_${sideKey}_4_press${stateSuffix}_action" to "Nhấn 4 lần",
            "pref_volume_${sideKey}_hold${stateSuffix}_action" to "Giữ ngắn",
            "pref_volume_${sideKey}_hold_long${stateSuffix}_action" to "Giữ dài",
          )
        for ((prefKey, actionLabel) in actions) {
          list.add(VolumeSlot(prefKey, "$sideLabel · $actionLabel ($stateLabel)"))
        }
      }
    }
    list.add(VolumeSlot(VolumeKeyManager.KEY_BOTH_ACTION, "Nhấn đồng thời hai phím âm lượng"))
    return list
  }

  fun edgeSlotLabel(context: Context, gesture: EdgeGesture): String =
    "${context.getString(gesture.edge.title)}: ${gesture.title(context)}"

  fun assignEdgeGesture(prefs: SharedPreferences, gesture: EdgeGesture, commandValue: String) {
    prefs.edit()
      .putBoolean(EdgeGesture.ENABLED, true)
      .putString(gesture.key, commandValue)
      .apply()
  }

  fun clearEdgeGesture(context: Context, prefs: SharedPreferences, gestureKey: String) {
    prefs.edit().putString(gestureKey, context.getString(R.string.shortcut_value_unassigned)).apply()
  }

  fun assignVolumeSlot(prefs: SharedPreferences, slotKey: String, commandValue: String) {
    prefs.edit()
      .putBoolean(VolumeKeyManager.KEY_MANAGED, true)
      .putString(slotKey, commandValue)
      .apply()
  }

  fun clearVolumeSlot(context: Context, prefs: SharedPreferences, slotKey: String) {
    prefs.edit().putString(slotKey, context.getString(R.string.shortcut_value_unassigned)).apply()
  }

  fun activeFloatingKeySlots(context: Context, prefs: SharedPreferences): List<FloatingKeySlotEntry> =
    FloatingKeySettings.activeSlots(prefs).map { slot ->
      FloatingKeySlotEntry(slot, context.getString(slot.labelRes))
    }

  fun assignFloatingKeySlot(
    prefs: SharedPreferences,
    slot: FloatingKeySettings.Slot,
    commandValue: String,
  ) {
    prefs.edit().putString(slot.prefKey, commandValue).apply()
  }

  fun clearFloatingKeySlot(context: Context, prefs: SharedPreferences, slotKey: String) {
    prefs.edit().putString(slotKey, context.getString(R.string.shortcut_value_unassigned)).apply()
  }

  fun assignToProfile(
    prefs: SharedPreferences,
    profileId: String,
    gestureBaseKey: String,
    commandValue: String,
  ) {
    val profiles = GestureProfiles.read(prefs).toMutableList()
    val idx = profiles.indexOfFirst { it.id == profileId }
    if (idx < 0) return
    val p = profiles[idx]
    val nextGestures = p.gestures.toMutableMap()
    nextGestures[gestureBaseKey] = commandValue
    profiles[idx] = p.copy(gestures = nextGestures)
    GestureProfiles.write(prefs, profiles)
  }

  fun removeFromProfile(prefs: SharedPreferences, profileId: String, gestureBaseKey: String) {
    val profiles = GestureProfiles.read(prefs).toMutableList()
    val idx = profiles.indexOfFirst { it.id == profileId }
    if (idx < 0) return
    val p = profiles[idx]
    val nextGestures = p.gestures.toMutableMap()
    nextGestures.remove(gestureBaseKey)
    profiles[idx] = p.copy(gestures = nextGestures)
    GestureProfiles.write(prefs, profiles)
  }

  fun assignToApp(
    prefs: SharedPreferences,
    packageName: String,
    appName: String,
    gestureBaseKey: String,
    commandValue: String,
  ) {
    val apps = AppGestures.read(prefs).toMutableMap()
    val existing = apps[packageName] ?: AppGestures.App(appName, emptyMap())
    val nextGestures = existing.gestures.toMutableMap()
    nextGestures[gestureBaseKey] = commandValue
    apps[packageName] = existing.copy(gestures = nextGestures)
    AppGestures.write(prefs, apps)
  }

  fun removeFromApp(prefs: SharedPreferences, packageName: String, gestureBaseKey: String) {
    val apps = AppGestures.read(prefs).toMutableMap()
    val existing = apps[packageName] ?: return
    val nextGestures = existing.gestures.toMutableMap()
    nextGestures.remove(gestureBaseKey)
    if (nextGestures.isEmpty() && existing.keys.isEmpty()) {
      apps.remove(packageName)
    } else {
      apps[packageName] = existing.copy(gestures = nextGestures)
    }
    AppGestures.write(prefs, apps)
  }

  /**
   * Builds an in-memory map from `commandValue` to all active [BindingEntry] records across all
   * 10 supported surfaces so the Commands List renders and filters instantaneously.
   */
  fun buildBindingIndex(
    context: Context,
    prefs: SharedPreferences,
    allGestureSlots: List<CommandBindings.GestureSlot>,
    keyComboManager: KeyComboManager,
    allCommands: List<Commands.Command>,
  ): Map<String, List<BindingEntry>> {
    val index = LinkedHashMap<String, MutableList<BindingEntry>>()
    val unassigned = context.getString(R.string.shortcut_value_unassigned)

    fun put(cmdValue: String, entry: BindingEntry) {
      if (cmdValue.isEmpty() || cmdValue == unassigned) return
      index.getOrPut(cmdValue) { mutableListOf() }.add(entry)
    }

    // 1. Touch, fingerprint & back-tap slots from gesture_preferences (only enabled surfaces)
    val availableTouchKeys = filterAvailableTouchSlots(context, prefs, allGestureSlots).map { it.key }.toHashSet()
    val fingerprintEnabled = supportsFingerprintGestures(context)
    val backTapEnabled = isBackTapEnabled(prefs)
    val baseKeyToName = HashMap<String, String>()
    for (slot in allGestureSlots) {
      val baseKey = stripGestureSetSuffix(slot.key)
      baseKeyToName[baseKey] = slot.name.toString()
      val value = slot.value(context, prefs)
      val kind =
        when {
          isBackTapKey(context, slot.key) -> {
            if (!backTapEnabled) continue
            TargetKind.BACK_TAP
          }
          isFingerprintKey(context, slot.key) -> {
            if (!fingerprintEnabled) continue
            TargetKind.FINGERPRINT_GESTURE
          }
          else -> {
            if (slot.key !in availableTouchKeys) continue
            TargetKind.TOUCH_GESTURE
          }
        }
      put(value, BindingEntry(kind, slot.name.toString(), slot.key))
    }

    // 2. Edge gestures (only when enabled)
    if (isEdgeGesturesEnabled(prefs)) {
      for (edge in EdgeGesture.values()) {
        val value = edge.action(prefs, unassigned)
        if (!value.isNullOrEmpty() && value != unassigned) {
          put(value, BindingEntry(TargetKind.EDGE_GESTURE, edgeSlotLabel(context, edge), edge.key))
        }
      }
    }

    // 3. Volume keys (only when managed volume keys are enabled)
    if (isVolumeKeysManaged(prefs)) {
      for (slot in volumeSlots(context)) {
        val value = prefs.getString(slot.key, unassigned) ?: unassigned
        if (value.isNotEmpty() && value != unassigned) {
          put(value, BindingEntry(TargetKind.VOLUME_KEY, slot.label, slot.key))
        }
      }
    }

    // 3b. Floating keys (active slots show their default or custom assignment)
    for (slot in FloatingKeySettings.activeSlots(prefs)) {
      val value = FloatingKeySettings.assignedCommand(context, prefs, slot)
      if (value.isNotEmpty() && value != unassigned) {
        put(value, BindingEntry(TargetKind.FLOATING_KEY, context.getString(slot.labelRes), slot.prefKey))
      }
    }

    // 4. Hardware keyboard shortcuts (only when external keyboard is enabled)
    val model = keyComboManager.keyComboModel
    if (isExternalKeyboardEnabled(context, prefs) && model != null) {
      for (cmd in allCommands) {
        val kbKey = CommandBindings.keyboardKey(context, model, cmd)
        val text = CommandBindings.keyboardShortcutText(keyComboManager, kbKey)
        if (!text.isNullOrEmpty()) {
          put(cmd.value, BindingEntry(TargetKind.KEYBOARD_SHORTCUT, "Phím tắt: $text", kbKey))
        }
      }
    }

    // 5. Meridian Menu (built-in + dynamic pinned)
    for (mapping in BUILTIN_MERIDIAN_MENU_MAPPINGS) {
      val cmdValue = context.getString(mapping.shortcutValueRes)
      if (isInMeridianMenu(context, prefs, cmdValue)) {
        put(
          cmdValue,
          BindingEntry(
            TargetKind.MERIDIAN_MENU,
            "Menu Meridian",
            context.getString(mapping.menuPrefKeyRes),
          ),
        )
      }
    }
    for (pinned in pinnedMeridianMenuCommands(prefs)) {
      if (findBuiltinMenuMapping(context, pinned) == null) {
        put(
          pinned,
          BindingEntry(TargetKind.MERIDIAN_MENU, "Menu Meridian", PREF_PINNED_MERIDIAN_MENU_COMMANDS),
        )
      }
    }

    // 6. Custom menus
    for (menu in CustomMenus.menus(context)) {
      menu.items.forEachIndexed { itemIdx, item ->
        put(
          item.value,
          BindingEntry(
            TargetKind.CUSTOM_MENU,
            "Menu ${menu.name}",
            CustomMenus.PREF_KEY,
            extraId = menu.id,
            extraIndex = itemIdx,
          ),
        )
      }
    }

    // 7. Gesture profiles
    for (profile in GestureProfiles.read(prefs)) {
      for ((gestureBaseKey, value) in profile.gestures) {
        val gName = baseKeyToName[gestureBaseKey] ?: gestureBaseKey
        put(
          value,
          BindingEntry(
            TargetKind.GESTURE_PROFILE,
            "Hồ sơ ${profile.name}: $gName",
            gestureBaseKey,
            extraId = profile.id,
          ),
        )
      }
    }

    // 8. Per-app gestures
    for ((pkg, app) in AppGestures.read(prefs)) {
      for ((gestureBaseKey, value) in app.gestures) {
        val gName = baseKeyToName[gestureBaseKey] ?: gestureBaseKey
        put(
          value,
          BindingEntry(
            TargetKind.APP_GESTURE,
            "${app.name}: $gName",
            gestureBaseKey,
            extraId = pkg,
          ),
        )
      }
    }

    return index
  }

  /** Collects every existing TapText (`TAP_TEXT:...`) command across all bindings. */
  fun collectTapTextCommands(
    context: Context,
    bindingIndex: Map<String, List<BindingEntry>>,
  ): List<Commands.Command> {
    val result = mutableListOf<Commands.Command>()
    for (cmdValue in bindingIndex.keys) {
      if (TapTextActions.isAction(cmdValue)) {
        val label = TapTextActions.label(context, cmdValue) ?: cmdValue
        result.add(Commands.Command(cmdValue, label, keyboardAction = null))
      }
    }
    return result
  }

  fun removeBinding(
    context: Context,
    prefs: SharedPreferences,
    keyComboManager: KeyComboManager,
    commandValue: String,
    entry: BindingEntry,
  ) {
    val unassigned = context.getString(R.string.shortcut_value_unassigned)
    when (entry.kind) {
      TargetKind.TOUCH_GESTURE,
      TargetKind.FINGERPRINT_GESTURE,
      TargetKind.BACK_TAP -> prefs.edit().putString(entry.slotKey, unassigned).apply()
      TargetKind.EDGE_GESTURE -> clearEdgeGesture(context, prefs, entry.slotKey)
      TargetKind.VOLUME_KEY -> clearVolumeSlot(context, prefs, entry.slotKey)
      TargetKind.FLOATING_KEY -> clearFloatingKeySlot(context, prefs, entry.slotKey)
      TargetKind.KEYBOARD_SHORTCUT -> {
        keyComboManager.keyComboModel?.clearKeyCombo(entry.slotKey)
      }
      TargetKind.MERIDIAN_MENU -> setInMeridianMenu(context, prefs, commandValue, enabled = false)
      TargetKind.CUSTOM_MENU -> {
        if (entry.extraId.isNotEmpty() && entry.extraIndex >= 0) {
          CustomMenus.removeItem(context, entry.extraId, entry.extraIndex)
        }
      }
      TargetKind.GESTURE_PROFILE -> removeFromProfile(prefs, entry.extraId, entry.slotKey)
      TargetKind.APP_GESTURE -> removeFromApp(prefs, entry.extraId, entry.slotKey)
    }
  }

  fun resetBindings(
    context: Context,
    prefs: SharedPreferences,
    allGestureSlots: List<CommandBindings.GestureSlot>,
    keyComboManager: KeyComboManager,
    scope: ResetScope,
  ) {
    val editor = prefs.edit()
    if (scope == ResetScope.TOUCH_AND_FINGERPRINT || scope == ResetScope.ALL) {
      for (slot in allGestureSlots) {
        if (!isBackTapKey(context, slot.key)) {
          editor.remove(slot.key)
        }
      }
    }
    if (scope == ResetScope.BACK_TAP || scope == ResetScope.ALL) {
      for (slot in allGestureSlots) {
        if (isBackTapKey(context, slot.key)) {
          editor.remove(slot.key)
        }
      }
    }
    if (scope == ResetScope.EDGE_GESTURES || scope == ResetScope.ALL) {
      for (edge in EdgeGesture.values()) {
        editor.remove(edge.key)
      }
    }
    if (scope == ResetScope.VOLUME_KEYS || scope == ResetScope.ALL) {
      for (slot in volumeSlots(context)) {
        editor.remove(slot.key)
      }
    }
    if (scope == ResetScope.FLOATING_KEYS || scope == ResetScope.ALL) {
      for (slot in FloatingKeySettings.Slot.entries) {
        editor.remove(slot.prefKey)
      }
    }
    if (scope == ResetScope.MERIDIAN_MENU || scope == ResetScope.ALL) {
      for (mapping in BUILTIN_MERIDIAN_MENU_MAPPINGS) {
        editor.remove(context.getString(mapping.menuPrefKeyRes))
      }
      editor.remove(PREF_PINNED_MERIDIAN_MENU_COMMANDS)
    }
    editor.apply()

    if (scope == ResetScope.KEYBOARD_SHORTCUTS || scope == ResetScope.ALL) {
      val model = keyComboManager.keyComboModel
      if (model != null) {
        for (key in model.keyComboMap.keys.toList()) {
          if (key.startsWith(Commands.SHORTCUT_KEY_PREFIX)) {
            model.clearKeyCombo(key)
          } else {
            model.saveKeyCombo(key, model.getDefaultKeyCombo(key))
          }
        }
      }
    }
  }

  fun supportsFingerprintGestures(context: Context): Boolean =
    FeatureSupport.isFingerprintGestureSupported(context)

  fun stripGestureSetSuffix(slotKey: String): String {
    val dash = slotKey.lastIndexOf('-')
    if (dash > 0 && slotKey.substring(dash + 1).all { it.isDigit() }) {
      return slotKey.substring(0, dash)
    }
    return slotKey
  }

  data class SlotGroup<T>(
    val title: String,
    val items: List<T>,
    val groups: List<SlotGroup<T>> = emptyList(),
  )

  fun groupTouchGestureSlots(
    context: Context,
    slots: List<CommandBindings.GestureSlot>,
  ): List<SlotGroup<CommandBindings.GestureSlot>> {
    val titles = listOf(
      R.string.commands_touch_group_one_finger,
      R.string.commands_touch_group_two_finger,
      R.string.commands_touch_group_three_finger,
      R.string.commands_touch_group_four_finger,
    )
    return titles.mapIndexedNotNull { index, title ->
      val items = slots.filter { it.fingerCount == index + 1 }
      items.takeIf { it.isNotEmpty() }?.let { SlotGroup(context.getString(title), it) }
    }
  }

  fun groupEdgeGestures(context: Context): List<SlotGroup<EdgeGesture>> {
    val all = EdgeGesture.values().toList()
    val titles = listOf(
      R.string.commands_touch_group_one_finger,
      R.string.commands_touch_group_two_finger,
      R.string.commands_touch_group_three_finger,
      R.string.commands_touch_group_four_finger,
    )
    return titles.mapIndexedNotNull { index, title ->
      val items = all.filter { it.fingers == index + 1 }
      if (items.isEmpty()) return@mapIndexedNotNull null
      val sides = buildList {
        for (edge in EdgeGesture.Edge.values()) {
          val edgeName = context.getString(edge.title)
          val swipes = items.filter { it.edge == edge && it.isSwipe }
          val taps = items.filter { it.edge == edge && it.isTap }
          if (swipes.isNotEmpty()) {
            add(SlotGroup(context.getString(R.string.commands_edge_group_swipe_fmt, edgeName), swipes))
          }
          if (taps.isNotEmpty()) {
            add(SlotGroup(context.getString(R.string.commands_edge_group_tap_fmt, edgeName), taps))
          }
        }
      }
      SlotGroup(context.getString(title), items, sides)
    }
  }

  /** Groups VolumeSlot entries by button (Volume Up/Down) and screen state (On/Locked/Off), plus Both Keys. */
  fun groupVolumeSlots(context: Context): List<SlotGroup<VolumeSlot>> {
    val all = volumeSlots(context)
    val groups = linkedMapOf<String, MutableList<VolumeSlot>>()
    val bothLabel = context.getString(R.string.commands_volume_group_both)
    for (slot in all) {
      val groupTitle =
        when {
          slot.key == VolumeKeyManager.KEY_BOTH_ACTION -> bothLabel
          slot.key.startsWith("pref_volume_up_") && slot.key.contains("_locked_") -> "Tăng âm lượng — Màn hình khóa"
          slot.key.startsWith("pref_volume_up_") && slot.key.contains("_screen_off_") -> "Tăng âm lượng — Màn hình tắt"
          slot.key.startsWith("pref_volume_up_") -> "Tăng âm lượng — Màn hình bật"
          slot.key.startsWith("pref_volume_down_") && slot.key.contains("_locked_") -> "Giảm âm lượng — Màn hình khóa"
          slot.key.startsWith("pref_volume_down_") && slot.key.contains("_screen_off_") -> "Giảm âm lượng — Màn hình tắt"
          slot.key.startsWith("pref_volume_down_") -> "Giảm âm lượng — Màn hình bật"
          else -> bothLabel
        }
      groups.getOrPut(groupTitle) { mutableListOf() }.add(slot)
    }
    return groups.map { (title, items) -> SlotGroup(title, items) }
  }

}

