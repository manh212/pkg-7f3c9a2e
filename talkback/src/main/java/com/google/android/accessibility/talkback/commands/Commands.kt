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
import androidx.annotation.StringRes
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.appstore.LauncherMacroCommands
import com.google.android.accessibility.talkback.recognition.RecognitionMode
import com.google.android.accessibility.talkback.actor.GestureReporter
import com.google.android.accessibility.talkback.actor.ImageCaptioner
import com.google.android.accessibility.talkback.actor.gemini.GeminiConfiguration
import com.google.android.accessibility.talkback.preference.base.GestureListPreference
import com.google.android.accessibility.talkback.gesture.CustomMenus
import com.google.android.accessibility.talkback.gesture.GestureProfiles
import com.google.android.accessibility.talkback.gesture.MenuGestureActions
import com.google.android.accessibility.talkback.flags.FeatureFlagReader
import com.google.android.accessibility.talkback.gesture.NavigationGestureActions
import com.google.android.accessibility.talkback.gesture.OpenAppActions
import com.google.android.accessibility.talkback.gesture.TapTextActions
import com.google.android.accessibility.talkback.keyboard.TalkBackPhysicalKeyboardShortcut
import com.google.android.accessibility.talkback.keyboard.TalkBackPhysicalKeyboardShortcut as Key
import com.google.android.accessibility.talkback.preference.base.SearchMatcher
import com.google.android.accessibility.talkback.sandflyai.SandflyAi
import com.google.android.accessibility.talkback.selector.SelectorController.Setting
import com.google.android.accessibility.talkback.scripting.ScriptCommands
import com.google.android.accessibility.talkback.speech.VoiceProfileNames
import com.google.android.accessibility.utils.FeatureSupport
import com.google.android.accessibility.utils.FormFactorUtils
import com.google.android.accessibility.utils.SettingsUtils
import com.google.android.accessibility.utils.SharedPreferencesUtils
import com.google.android.accessibility.utils.output.VoiceProfiles

/**
 * Every command that a gesture or a keyboard shortcut can run, in one list.
 *
 * A command is identified by its value, the string saved in a gesture preference. Commands that
 * only the keyboard code performs get the value [KEYBOARD_PREFIX] + the keyboard shortcut key, so a
 * gesture can run them too. Commands with a keyboard shortcut key of their own keep it, so their
 * default shortcuts and the shortcuts users set before still apply; any other command gets its
 * keyboard shortcut under [shortcutKey].
 */
object Commands {

  /** Prefix of the value of a command that the keyboard code performs. */
  const val KEYBOARD_PREFIX = "KEYCOMBO:"

  /** Prefix of the key combo model key that holds the keyboard shortcut of a command. */
  const val SHORTCUT_KEY_PREFIX = "command_shortcut_"

  class Category(
    @StringRes val titleRes: Int,
    val commands: List<Command>,
    val titleText: String? = null,
    val id: String = "res:$titleRes",
  ) {
    fun resolveTitle(context: Context): String = titleText ?: context.getString(titleRes)
  }

  /**
   * One command. [keyboardAction] is the keyboard action that performs the same thing, if there is
   * one.
   */
  class Command(
    val value: String,
    val label: String,
    val keyboardAction: TalkBackPhysicalKeyboardShortcut?,
  ) {
    /** Returns the key under which the key combo model keeps this command's keyboard shortcut. */
    fun keyboardKey(context: Context): String =
      keyboardAction?.getKey(context.resources) ?: shortcutKey(value)
  }

  /** Returns the key combo model key for the keyboard shortcut of the command saved as [value]. */
  @JvmStatic fun shortcutKey(value: String): String = SHORTCUT_KEY_PREFIX + value

  /** Prefix of the value of a command that changes one reading control without selecting it. */
  const val READING_CONTROL_VALUE_PREFIX = "READING_CONTROL_VALUE:"

  private const val READING_CONTROL_NEXT_SUFFIX = ":NEXT"
  private const val READING_CONTROL_PREVIOUS_SUFFIX = ":PREVIOUS"

  /**
   * Reading controls with next and previous value commands. Media volume is not one: it has its
   * own increase and decrease commands.
   */
  private val READING_CONTROL_VALUE_SETTINGS: List<Pair<Setting, Int>> =
    listOf(
      Setting.ACTIONS to R.string.command_rc_actions,
      Setting.GRANULARITY_SEARCH to R.string.command_rc_screen_search,
      Setting.ADJUSTABLE_WIDGET to R.string.command_rc_adjustable_widget,
      Setting.SCROLLING_SEQUENTIAL to R.string.command_rc_page_scroll,
      Setting.CHANGE_BRIGHTNESS to R.string.command_rc_brightness,
      Setting.CHANGE_LIFT_TO_ACTIVATE to R.string.command_rc_lift_to_activate,
      Setting.WRAP_AROUND to R.string.command_rc_wrap_around,
      Setting.SWITCH_TTS_ENGINE to R.string.command_rc_tts_engine,
      Setting.CLIPBOARD_HISTORY to R.string.command_rc_clipboard_history,
      Setting.CALL_VOLUME to R.string.quick_settings_call_volume,
      Setting.RING_VOLUME to R.string.quick_settings_ring_volume,
      Setting.NOTIFICATION_VOLUME to R.string.quick_settings_notification_volume,
      Setting.ALARM_VOLUME to R.string.quick_settings_alarm_volume,
    )

  /** The value of the command that sets the next (or previous) value of [setting]. */
  @JvmStatic
  fun readingControlValue(setting: Setting, next: Boolean): String =
    READING_CONTROL_VALUE_PREFIX +
      setting.name +
      if (next) READING_CONTROL_NEXT_SUFFIX else READING_CONTROL_PREVIOUS_SUFFIX

  /** The reading control the command saved as [value] changes, or null for other commands. */
  @JvmStatic
  fun readingControlSettingOf(value: String): Setting? {
    if (!value.startsWith(READING_CONTROL_VALUE_PREFIX)) return null
    val name =
      value
        .removePrefix(READING_CONTROL_VALUE_PREFIX)
        .removeSuffix(READING_CONTROL_NEXT_SUFFIX)
        .removeSuffix(READING_CONTROL_PREVIOUS_SUFFIX)
    return READING_CONTROL_VALUE_SETTINGS.firstOrNull { it.first.name == name }?.first
  }

  /** Whether the command saved as [value] sets the next value. */
  @JvmStatic
  fun isReadingControlNext(value: String): Boolean = value.endsWith(READING_CONTROL_NEXT_SUFFIX)

  /** Returns the command value kept under a key combo model [key], or null for other keys. */
  @JvmStatic
  fun valueOfShortcutKey(key: String?): String? =
    key?.takeIf { it.startsWith(SHORTCUT_KEY_PREFIX) }?.substring(SHORTCUT_KEY_PREFIX.length)

  /** Returns the value of the command performed by the keyboard [action]. */
  @JvmStatic
  fun keyboardValue(context: Context, action: TalkBackPhysicalKeyboardShortcut): String =
    KEYBOARD_PREFIX + action.getKey(context.resources)

  /** Returns the keyboard action that the command saved as [value] runs, or null. */
  @JvmStatic
  fun keyboardActionOf(context: Context, value: String?): TalkBackPhysicalKeyboardShortcut? {
    if (value == null || !value.startsWith(KEYBOARD_PREFIX)) {
      return null
    }
    val action =
      TalkBackPhysicalKeyboardShortcut.getActionFromKey(
        context.resources,
        value.substring(KEYBOARD_PREFIX.length),
      )
    return if (action == Key.ACTION_UNKNOWN) null else action
  }

  @Volatile private var keyboardActions: Map<String, TalkBackPhysicalKeyboardShortcut>? = null

  /**
   * Returns the keyboard action that runs the command saved as [value], whether the command has a
   * keyboard action of its own or only the keyboard code performs it, or null.
   */
  @JvmStatic
  fun keyboardActionFor(context: Context, value: String): TalkBackPhysicalKeyboardShortcut? {
    keyboardActionOf(context, value)?.let {
      return it
    }
    val actions =
      keyboardActions
        ?: categoriesWithoutApps(context)
          .flatMap { it.commands }
          .mapNotNull { command -> command.keyboardAction?.let { command.value to it } }
          .toMap()
          .also { keyboardActions = it }
    return actions[value]
  }

  @Volatile private var actionValues: Map<TalkBackPhysicalKeyboardShortcut, String>? = null

  /**
   * Returns the value of the command that the keyboard [action] runs: the command that has it as
   * its keyboard action, otherwise the keyboard action's own command.
   */
  @JvmStatic
  fun valueOfKeyboardAction(context: Context, action: TalkBackPhysicalKeyboardShortcut): String {
    val values =
      actionValues
        ?: categoriesWithoutApps(context)
          .flatMap { it.commands }
          .mapNotNull { command -> command.keyboardAction?.let { it to command.value } }
          .distinctBy { it.first }
          .toMap()
          .also { actionValues = it }
    return values[action] ?: keyboardValue(context, action)
  }

  @JvmStatic
  fun categories(context: Context): List<Category> = Builder(context, withApps = true).build()

  @JvmStatic
  fun categoriesWithoutApps(context: Context): List<Category> =
    Builder(context, withApps = false).build()

  fun searchForLauncher(context: Context, query: String): List<Command> {
    val normalized = SearchMatcher.normalize(query)
    if (normalized.isEmpty()) return emptyList()
    return Builder(context, withApps = true, withOpenAppCommands = false).build().asSequence()
      .flatMap { it.commands.asSequence() }
      .filterNot { OpenAppActions.isAction(it.value) || TapTextActions.isSentinel(it.value) || UnifiedCommandBindings.isPrunedCommand(it.value) }
      .filter { SearchMatcher.matchesNormalized(normalized, SearchMatcher.normalize(it.label)) }
      .distinctBy { it.value }
      .take(15)
      .toList()
  }

  /** Returns the command saved as [value], or null when it isn't one. */
  @JvmStatic
  fun find(context: Context, value: String?): Command? {
    if (value == null) {
      return null
    }
    OpenAppActions.label(context, value)?.let {
      return Command(value, it, keyboardAction = null)
    }
    TapTextActions.label(context, value)?.let {
      return Command(value, it, keyboardAction = null)
    }
    CustomMenus.label(context, value)?.let { return Command(value, it, keyboardAction = null) }
    gestureProfileLabel(context, value)?.let {
      return Command(value, it, keyboardAction = null)
    }
    voiceProfileLabel(context, value)?.let {
      return Command(value, it, keyboardAction = null)
    }
    scriptCommandLabel(context, value)?.let {
      return Command(value, it, keyboardAction = null)
    }
    PluginCommands.label(context, value)?.let {
      return Command(value, it, keyboardAction = null)
    }
    LauncherMacroCommands.label(context, value)?.let {
      return Command(value, it, keyboardAction = null)
    }
    categoriesWithoutApps(context).forEach { category ->
      category.commands.firstOrNull { it.value == value }?.let {
        return it
      }
    }
    return null
  }

  /** Returns the name of the command saved as [value], or null when it isn't one. */
  @JvmStatic
  fun label(context: Context, value: String?): String? {
    if (value == null) {
      return null
    }
    OpenAppActions.label(context, value)?.let {
      return it
    }
    TapTextActions.label(context, value)?.let {
      return it
    }
    gestureProfileLabel(context, value)?.let {
      return it
    }
    voiceProfileLabel(context, value)?.let {
      return it
    }
    NavigationGestureActions.label(context, value)?.let {
      return it
    }
    keyboardActionOf(context, value)?.let {
      return it.getDescription(context.resources)
    }
    scriptCommandLabel(context, value)?.let {
      return it
    }
    PluginCommands.label(context, value)?.let {
      return it
    }
    LauncherMacroCommands.label(context, value)?.let {
      return it
    }
    return find(context, value)?.label
  }

  private fun gestureProfileLabel(context: Context, value: String): String? =
    if (GestureProfiles.isAction(value)) {
      GestureProfiles.label(context, SharedPreferencesUtils.getSharedPreferences(context), value)
    } else {
      null
    }

  private fun voiceProfileLabel(context: Context, value: String): String? =
    VoiceProfileNames.commandLabel(context, SharedPreferencesUtils.getSharedPreferences(context), value)

  private fun scriptCommandLabel(context: Context, value: String): String? =
    if (ScriptCommands.isCommand(value)) {
      null
    } else {
      null
    }

  /**
   * Returns the name of the command whose keyboard shortcut is kept under the key combo model
   * [key], or null when no command has it.
   */
  @JvmStatic
  fun labelOfKeyboardKey(context: Context, key: String): String? {
    valueOfShortcutKey(key)?.let {
      return label(context, it)
    }
    categoriesWithoutApps(context).forEach { category ->
      category.commands.firstOrNull { it.keyboardAction?.getKey(context.resources) == key }?.let {
        return it.label
      }
    }
    val action = TalkBackPhysicalKeyboardShortcut.getActionFromKey(context.resources, key)
    return if (action == Key.ACTION_UNKNOWN) null else action.getDescription(context.resources)
  }

  private class Builder(
    private val context: Context,
    private val withApps: Boolean,
    private val withOpenAppCommands: Boolean = withApps,
  ) {
    private val categories = mutableListOf<Category>()
    private var commands = mutableListOf<Command>()

    private val wear = FormFactorUtils.isAndroidWear()

    fun build(): List<Category> {
      navigation()
      objectNavigation()
      screenReview()
      activation()
      scrolling()
      textNavigation()
      elementNavigation()
      tables()
      web()
      reading()
      speech()
      feedbackAndVerbosity()
      readingControls()
      textEditing()
      clipboardAndCopy()
      device()
      quickDeviceControls()
      media()
      notifications()
      clockAndTimers()
      translation()
      assistants()
      descriptions()
      liveRecognition()
      brailleKeyboard()
      smartContextAndMonitor()
      sandFly()
      developer()
      if (withApps) {
        customMenus()
        scripts()
        categories.addAll(PluginCommands.categories(context))
        val macroCommands = LauncherMacroCommands.commands(context)
        if (macroCommands.isNotEmpty()) {
          categories.add(Category(R.string.commands_category_launcher_macros, macroCommands))
        }
        gestureProfiles()
        voiceProfiles()
        if (withOpenAppCommands) openApp()
      }
      missingGestureActions()
      return categories
    }

    private fun missingGestureActions() {
      val alreadyListed = categories.flatMap { it.commands }.map { it.value }.toMutableSet()
      category(R.string.shortcut_title_special_features) {
        for ((value, label) in GestureListPreference.getAssignableGestureActions(context)) {
          if (!withApps
              && (OpenAppActions.isAction(value)
                  || GestureProfiles.isAction(value)
                  || CustomMenus.label(context, value) != null)) {
            continue
          }
          if (value != context.getString(R.string.shortcut_value_unassigned)
              && alreadyListed.add(value)) {
            commands.add(Command(value, label, null))
          }
        }
      }
    }

    private fun category(@StringRes titleRes: Int, add: () -> Unit) {
      commands = mutableListOf()
      add()
      if (commands.isNotEmpty()) {
        categories.add(Category(titleRes, commands))
      }
    }

    /** Adds a menu-derived gesture action from MenuGestureActions by its entry name. */
    private fun menuAction(entryName: String, keyboard: TalkBackPhysicalKeyboardShortcut? = null) {
      val entry = MenuGestureActions.ENTRIES.firstOrNull { it.value(context) == "MENU_ACTION:$entryName" } ?: return
      commands.add(Command(entry.value(context), context.getString(entry.label), keyboard))
    }

    private fun readingControlPair(setting: Setting, @StringRes titleRes: Int) {
      if (wear) return
      val title = context.getString(titleRes)
      commands.add(
        Command(
          readingControlValue(setting, next = true),
          context.getString(R.string.command_next_value, title),
          null,
        )
      )
      commands.add(
        Command(
          readingControlValue(setting, next = false),
          context.getString(R.string.command_previous_value, title),
          null,
        )
      )
    }

    /** Adds a gesture command whose value is [valueRes]. */
    private fun gesture(
      @StringRes valueRes: Int,
      @StringRes labelRes: Int,
      keyboard: TalkBackPhysicalKeyboardShortcut? = null,
      available: Boolean = true,
    ) {
      if (available) {
        commands.add(Command(context.getString(valueRes), context.getString(labelRes), keyboard))
      }
    }

    /** Adds a command only the keyboard code performs. */
    private fun keyboard(action: TalkBackPhysicalKeyboardShortcut, available: Boolean = true) {
      if (available) {
        commands.add(
          Command(
            keyboardValue(context, action),
            action.getDescription(context.resources),
            keyboardAction = null,
          )
        )
      }
    }

    /** Adds the navigation actions of [category], with the keyboard actions that match them. */
    private fun navigationActions(category: Int, keyboardActions: Boolean = true) {
      for (action in NavigationGestureActions.CATEGORIES[category].actions) {
        commands.add(
          Command(
            action.value,
            context.getString(action.labelRes),
            if (keyboardActions) NAVIGATION_KEYS[action.value] else null,
          )
        )
      }
    }

    private fun navigation() =
      category(R.string.title_pref_navigation) {
        gesture(R.string.shortcut_value_next, R.string.shortcut_next, Key.NAVIGATE_NEXT_DEFAULT)
        gesture(
          R.string.shortcut_value_previous,
          R.string.shortcut_previous,
          Key.NAVIGATE_PREVIOUS_DEFAULT,
        )
        gesture(R.string.shortcut_value_move_to_item_below, R.string.shortcut_move_to_item_below)
        gesture(R.string.shortcut_value_move_to_item_above, R.string.shortcut_move_to_item_above)
        keyboard(Key.NAVIGATE_NEXT)
        keyboard(Key.NAVIGATE_PREVIOUS)
        keyboard(Key.NAVIGATE_BELOW)
        keyboard(Key.NAVIGATE_ABOVE)
        gesture(
          R.string.shortcut_value_first_in_screen,
          R.string.shortcut_first_in_screen,
          Key.NAVIGATE_FIRST,
        )
        gesture(
          R.string.shortcut_value_last_in_screen,
          R.string.shortcut_last_in_screen,
          Key.NAVIGATE_LAST,
        )
        gesture(
          R.string.shortcut_value_next_container,
          R.string.shortcut_next_container,
          Key.NAVIGATE_NEXT_CONTAINER,
        )
        gesture(
          R.string.shortcut_value_prev_container,
          R.string.shortcut_prev_container,
          Key.NAVIGATE_PREVIOUS_CONTAINER,
        )
        gesture(
          R.string.shortcut_value_next_window,
          R.string.shortcut_next_window,
          Key.NAVIGATE_NEXT_WINDOW,
        )
        gesture(
          R.string.shortcut_value_previous_window,
          R.string.shortcut_previous_window,
          Key.NAVIGATE_PREVIOUS_WINDOW,
        )
        keyboard(Key.REFOCUS_CURRENT_NODE)
        menuAction("window_menu")
        menuAction("viewpager_menu")
        readingControlPair(Setting.GRANULARITY_SEARCH, R.string.command_rc_screen_search)
        readingControlPair(Setting.WRAP_AROUND, R.string.command_rc_wrap_around)
        gesture(
          R.string.shortcut_value_screen_search,
          R.string.title_show_screen_search,
          Key.SEARCH_SCREEN_FOR_ITEM,
          available = !wear,
        )
        gesture(R.string.shortcut_value_toggle_arrow_key_nav, R.string.arrow_key_nav_toggle)
        gesture(
          R.string.shortcut_value_toggle_focus_text_inside_items,
          R.string.shortcut_toggle_focus_text_inside_items,
        )
      }

    private fun activation() =
      category(R.string.commands_category_activation) {
        commands.add(Command(TapTextActions.SENTINEL, context.getString(R.string.tap_text_title), null))
        gesture(
          R.string.shortcut_value_action_setting_activate_current_action,
          R.string.command_activate_current_action,
        )
        gesture(
          R.string.shortcut_value_perform_click_action,
          R.string.shortcut_perform_click_action,
          Key.PERFORM_CLICK,
        )
        gesture(
          R.string.shortcut_value_perform_long_click_action,
          R.string.shortcut_perform_long_click_action,
          Key.PERFORM_LONG_CLICK,
        )
        gesture(
          R.string.shortcut_value_perform_double_click_action,
          R.string.shortcut_perform_double_click_action,
          Key.PERFORM_DOUBLE_CLICK,
          available = FeatureFlagReader.enableDoubleClickKeyboard(context),
        )
        gesture(
          R.string.shortcut_value_show_custom_actions,
          R.string.shortcut_show_custom_actions,
          Key.SHOW_ACTIONS,
        )
        commands.add(
          Command(
            ExtendedCommandActions.ACTION_TOGGLE_DIRECT_TOUCH,
            context.getString(R.string.command_toggle_direct_touch),
            keyboardAction = null,
          )
        )
        commands.add(
          Command(
            ExtendedCommandActions.ACTION_TOGGLE_BACK_TAP,
            context.getString(R.string.command_toggle_back_tap),
            keyboardAction = null,
          )
        )
        gesture(
          R.string.shortcut_value_pass_through_next_gesture,
          R.string.shortcut_pass_through_next,
          available = FeatureSupport.supportPassthrough(),
        )
        keyboard(Key.TOGGLE_KEY_COMBO_PASS_THROUGH_ONCE)
        gesture(R.string.shortcut_value_direct_tap, R.string.shortcut_direct_tap)
        gesture(R.string.shortcut_value_direct_long_press, R.string.shortcut_direct_long_press)
        gesture(R.string.shortcut_value_direct_swipe_up, R.string.shortcut_direct_swipe_up)
        gesture(R.string.shortcut_value_direct_swipe_down, R.string.shortcut_direct_swipe_down)
        gesture(R.string.shortcut_value_direct_swipe_left, R.string.shortcut_direct_swipe_left)
        gesture(R.string.shortcut_value_direct_swipe_right, R.string.shortcut_direct_swipe_right)
        gesture(R.string.shortcut_value_increase_slider, R.string.shortcut_increase_slider)
        gesture(R.string.shortcut_value_decrease_slider, R.string.shortcut_decrease_slider)
        gesture(R.string.shortcut_value_adjust_slider_value, R.string.shortcut_adjust_slider_value)
        gesture(R.string.shortcut_value_open_link, R.string.shortcut_open_link)
        gesture(R.string.shortcut_value_split_screen, R.string.shortcut_split_screen)
        gesture(R.string.shortcut_value_list_browsing, R.string.shortcut_list_browsing)
        gesture(R.string.shortcut_value_edit_node_alias, R.string.shortcut_edit_node_alias)
        gesture(R.string.shortcut_value_toggle_touch_exploration, R.string.shortcut_toggle_touch_exploration)
        gesture(R.string.shortcut_value_tap_text_add, R.string.tap_text_add)
        readingControlPair(Setting.ACTIONS, R.string.command_rc_actions)
        readingControlPair(Setting.ADJUSTABLE_WIDGET, R.string.command_rc_adjustable_widget)
        readingControlPair(Setting.CHANGE_LIFT_TO_ACTIVATE, R.string.command_rc_lift_to_activate)
      }

    private fun scrolling() =
      category(R.string.commands_category_scrolling) {
        gesture(R.string.shortcut_value_scroll_forward, R.string.shortcut_scroll_forward)
        gesture(R.string.shortcut_value_scroll_back, R.string.shortcut_scroll_back)
        val directions = FeatureSupport.isMultiFingerGestureSupported() && !wear
        gesture(R.string.shortcut_value_scroll_up, R.string.shortcut_scroll_up, available = directions)
        gesture(
          R.string.shortcut_value_scroll_down,
          R.string.shortcut_scroll_down,
          available = directions,
        )
        gesture(
          R.string.shortcut_value_scroll_left,
          R.string.shortcut_scroll_left,
          available = directions,
        )
        gesture(
          R.string.shortcut_value_scroll_right,
          R.string.shortcut_scroll_right,
          available = directions,
        )
        gesture(R.string.shortcut_value_scroll_to_top, R.string.shortcut_scroll_to_top)
        gesture(R.string.shortcut_value_scroll_to_bottom, R.string.shortcut_scroll_to_bottom)
        // The pull passes through touch exploration, which needs Android 11.
        gesture(
          R.string.shortcut_value_refresh,
          R.string.shortcut_refresh,
          Key.REFRESH,
          available = FeatureSupport.supportPassthrough(),
        )
        gesture(R.string.shortcut_value_auto_scroll, R.string.shortcut_auto_scroll)
        readingControlPair(Setting.SCROLLING_SEQUENTIAL, R.string.command_rc_page_scroll)
      }

    private fun textNavigation() =
      category(R.string.shortcut_title_navigate_by_text) {
        navigationActions(0)
        gesture(R.string.edge_gesture_value_previous_sentence, R.string.edge_gesture_previous_sentence)
        gesture(R.string.edge_gesture_value_next_sentence, R.string.edge_gesture_next_sentence)
      }

    private fun elementNavigation() =
      category(R.string.shortcut_title_navigate_by_element) {
        navigationActions(1)
        navigationActions(2)
      }

    private fun tables() =
      category(R.string.commands_category_tables) {
        val tableGestures = FeatureFlagReader.enableTableNavigation(context)
        gesture(
          R.string.shortcut_value_row_down,
          R.string.shortcut_row_down,
          Key.NAVIGATE_NEXT_ROW,
          available = tableGestures,
        )
        gesture(
          R.string.shortcut_value_row_up,
          R.string.shortcut_row_up,
          Key.NAVIGATE_PREVIOUS_ROW,
          available = tableGestures,
        )
        gesture(
          R.string.shortcut_value_column_right,
          R.string.shortcut_column_right,
          Key.NAVIGATE_NEXT_COLUMN,
          available = tableGestures,
        )
        gesture(
          R.string.shortcut_value_column_left,
          R.string.shortcut_column_left,
          Key.NAVIGATE_PREVIOUS_COLUMN,
          available = tableGestures,
        )
        keyboard(Key.NAVIGATE_PREVIOUS_ROW_BOUNDS)
        keyboard(Key.NAVIGATE_NEXT_ROW_BOUNDS)
        keyboard(Key.NAVIGATE_PREVIOUS_COLUMN_BOUNDS)
        keyboard(Key.NAVIGATE_NEXT_COLUMN_BOUNDS)
        keyboard(Key.NAVIGATE_PREVIOUS_TABLE_BOUNDS)
        keyboard(Key.NAVIGATE_NEXT_TABLE_BOUNDS)
        keyboard(Key.ANNOUNCE_ROW_HEADER)
        keyboard(Key.ANNOUNCE_COLUMN_HEADER)
      }

    private fun web() =
      category(R.string.commands_category_web) {
        navigationActions(3, keyboardActions = false)
        navigationActions(4, keyboardActions = false)
        gesture(
          R.string.shortcut_value_toggle_browse_mode,
          R.string.keycombo_menu_other_toggle_browse_mode,
          Key.TOGGLE_BROWSE_MODE,
        )
        keyboard(Key.SHOW_HEADING_LIST)
        keyboard(Key.SHOW_LANDMARK_LIST)
        keyboard(Key.SHOW_LINK_LIST)
        keyboard(Key.SHOW_CONTROL_LIST)
        keyboard(Key.SHOW_TABLE_LIST)
        keyboard(Key.READ_LINK_URL)
        keyboard(Key.READ_CURRENT_URL)
      }

    private fun objectNavigation() = category(R.string.commands_category_object_navigation) {
      keyboard(Key.NAVIGATE_NEXT_FOCUSABLE)
      keyboard(Key.NAVIGATE_PREVIOUS_FOCUSABLE)
      keyboard(Key.OBJECT_PARENT)
      keyboard(Key.OBJECT_FIRST_CHILD)
      keyboard(Key.OBJECT_NEXT)
      keyboard(Key.OBJECT_PREVIOUS)
    }

    private fun screenReview() = category(R.string.commands_category_screen_review) {
      keyboard(Key.REVIEW_PREVIOUS_LINE)
      keyboard(Key.REVIEW_CURRENT_LINE)
      keyboard(Key.REVIEW_NEXT_LINE)
      keyboard(Key.REVIEW_PREVIOUS_WORD)
      keyboard(Key.REVIEW_CURRENT_WORD)
      keyboard(Key.REVIEW_NEXT_WORD)
      keyboard(Key.REVIEW_PREVIOUS_CHARACTER)
      keyboard(Key.REVIEW_CURRENT_CHARACTER)
      keyboard(Key.REVIEW_NEXT_CHARACTER)
      keyboard(Key.REVIEW_TOP)
      keyboard(Key.REVIEW_BOTTOM)
      keyboard(Key.REVIEW_LINE_START)
      keyboard(Key.REVIEW_LINE_END)
      keyboard(Key.REVIEW_CLICK)
      keyboard(Key.REVIEW_LONG_CLICK)
      keyboard(Key.REVIEW_MOVE_TO_FOCUS)
      keyboard(Key.REVIEW_CURSOR_ON)
      keyboard(Key.REVIEW_CURSOR_OFF)
      keyboard(Key.FOCUS_REVIEW_CURSOR)
    }

    private fun reading() =
      category(R.string.shortcut_title_reading_control) {
        gesture(R.string.shortcut_value_next_granularity, R.string.command_next_granularity)
        gesture(R.string.shortcut_value_previous_granularity, R.string.command_previous_granularity)
        gesture(
          R.string.shortcut_value_read_from_top,
          R.string.shortcut_read_from_top,
          Key.READ_FROM_TOP,
        )
        gesture(
          R.string.shortcut_value_read_from_current,
          R.string.shortcut_read_from_current,
          Key.READ_FROM_CURSOR_ITEM,
        )
        gesture(
          R.string.shortcut_value_repeat_last_spoken_phrase,
          R.string.title_repeat_last_spoken_phrase,
        )
        gesture(
          R.string.shortcut_value_spell_last_spoken_phrase,
          R.string.title_spell_last_spoken_phrase,
        )
        gesture(R.string.shortcut_value_text_statistics, R.string.shortcut_text_statistics)
        gesture(R.string.shortcut_value_read_current_location, R.string.shortcut_read_current_location)
        gesture(R.string.shortcut_value_announce_status, R.string.shortcut_announce_status)
        gesture(
          R.string.shortcut_value_announce_battery_state,
          R.string.shortcut_announce_battery_state,
          Key.ANNOUNCE_BATTERY_STATE,
          available = FeatureFlagReader.enableAnnounceBatteryState(context),
        )
        gesture(
          R.string.shortcut_value_announce_current_title,
          R.string.shortcut_announce_current_title,
          Key.ANNOUNCE_CURRENT_TITLE,
          available = FeatureFlagReader.enableAnnounceCurrentTitle(context),
        )
        gesture(R.string.shortcut_value_speak_network_info, R.string.shortcut_speak_network_info)
        gesture(R.string.shortcut_value_speak_lighting, R.string.shortcut_speak_lighting)
        gesture(R.string.shortcut_value_reading_mode, R.string.shortcut_reading_mode)
      }

    private fun speech() =
      category(R.string.commands_category_speech) {
        gesture(R.string.shortcut_value_speech_history, R.string.menu_gesture_speech_history)
        gesture(R.string.shortcut_value_edit_spoken_text, R.string.shortcut_edit_spoken_text)
        gesture(R.string.shortcut_value_switch_speech_stream, R.string.command_switch_speech_stream)
        gesture(
          R.string.shortcut_value_pause_or_resume_feedback,
          R.string.shortcut_pause_or_resume_feedback,
        )
        gesture(
          R.string.shortcut_value_toggle_voice_feedback,
          R.string.shortcut_toggle_voice_feedback,
          Key.TOGGLE_VOICE_FEEDBACK,
        )
        gesture(
          R.string.shortcut_value_speech_rate_increase,
          R.string.shortcut_speech_rate_increase,
          Key.SPEECH_RATE_INCREASE,
          available = FeatureFlagReader.enableSpeechRateKeyboard(context),
        )
        gesture(
          R.string.shortcut_value_speech_rate_decrease,
          R.string.shortcut_speech_rate_decrease,
          Key.SPEECH_RATE_DECREASE,
          available = FeatureFlagReader.enableSpeechRateKeyboard(context),
        )
        gesture(
          R.string.shortcut_value_speech_pitch_increase,
          R.string.shortcut_speech_pitch_increase,
          Key.SPEECH_PITCH_INCREASE,
          available = FeatureFlagReader.enableSpeechPitchKeyboard(context),
        )
        gesture(
          R.string.shortcut_value_speech_pitch_decrease,
          R.string.shortcut_speech_pitch_decrease,
          Key.SPEECH_PITCH_DECREASE,
          available = FeatureFlagReader.enableSpeechPitchKeyboard(context),
        )
        keyboard(Key.SPEECH_VOLUME_INCREASE)
        keyboard(Key.SPEECH_VOLUME_DECREASE)
        keyboard(Key.RESET_SPEECH_SETTINGS)
        gesture(
          R.string.shortcut_value_show_language_options,
          R.string.shortcut_show_language_options,
          Key.SHOW_LANGUAGES_AVAILABLE,
        )
        gesture(
          R.string.shortcut_value_voice_profiles,
          R.string.shortcut_voice_profiles,
          Key.SHOW_VOICE_PROFILES,
        )
        gesture(
          R.string.shortcut_value_next_voice_profile,
          R.string.shortcut_next_voice_profile,
          Key.NEXT_VOICE_PROFILE,
        )
        gesture(
          R.string.shortcut_value_previous_voice_profile,
          R.string.shortcut_previous_voice_profile,
          Key.PREVIOUS_VOICE_PROFILE,
        )
        menuAction("tts_settings", Key.OPEN_TTS_SETTINGS)
        readingControlPair(Setting.SWITCH_TTS_ENGINE, R.string.command_rc_tts_engine)
      }

    private fun readingControls() =
      category(R.string.title_pref_category_selector_menu) {
        gesture(
          R.string.shortcut_value_select_next_setting,
          R.string.shortcut_select_next_setting,
          Key.SELECT_NEXT_READING_MENU,
        )
        gesture(
          R.string.shortcut_value_select_previous_setting,
          R.string.shortcut_select_previous_setting,
          Key.SELECT_PREVIOUS_READING_MENU,
        )
        gesture(R.string.shortcut_value_select_next_group, R.string.shortcut_select_next_group)
        gesture(R.string.shortcut_value_select_previous_group, R.string.shortcut_select_previous_group)
        gesture(
          R.string.shortcut_value_selected_setting_next_action,
          R.string.shortcut_selected_setting_next_action,
          Key.ADJUST_READING_MENU_DOWN,
        )
        gesture(
          R.string.shortcut_value_selected_setting_previous_action,
          R.string.shortcut_selected_setting_previous_action,
          Key.ADJUST_READING_MENU_UP,
        )
        gesture(
          R.string.shortcut_value_write_reading_control,
          R.string.shortcut_write_reading_control,
        )
        keyboard(Key.NEXT_NAVIGATION_SETTING)
        keyboard(Key.PREVIOUS_NAVIGATION_SETTING)
        menuAction("granularity_menu")
      }

    private fun settingValues() =
      category(R.string.commands_category_setting_values_vi) {
        if (wear) return@category
        for ((setting, titleRes) in READING_CONTROL_VALUE_SETTINGS) {
          val title = context.getString(titleRes)
          commands.add(
            Command(
              readingControlValue(setting, next = true),
              context.getString(R.string.command_next_value, title),
              null,
            )
          )
          commands.add(
            Command(
              readingControlValue(setting, next = false),
              context.getString(R.string.command_previous_value, title),
              null,
            )
          )
        }
      }

    private fun textEditing() =
      category(R.string.shortcut_title_text_editing) {
        gesture(R.string.shortcut_value_choose_keyboard, R.string.command_choose_keyboard)
        gesture(R.string.shortcut_value_split_typing, R.string.command_split_typing)
        gesture(
          R.string.shortcut_value_start_selection_mode,
          R.string.title_edittext_breakout_start_selection_mode,
          Key.TOGGLE_SELECTION,
        )
        gesture(
          R.string.shortcut_value_move_cursor_to_beginning,
          R.string.title_edittext_breakout_move_to_beginning,
        )
        gesture(
          R.string.shortcut_value_move_cursor_to_end,
          R.string.title_edittext_breakout_move_to_end,
        )
        gesture(R.string.shortcut_value_select_all, android.R.string.selectAll)
        gesture(R.string.shortcut_value_clear_selection, R.string.title_clear_selection)
        gesture(R.string.shortcut_value_full_text_selection, R.string.shortcut_full_text_selection)
        gesture(R.string.shortcut_value_cut, android.R.string.cut)
        gesture(R.string.shortcut_value_paste, android.R.string.paste)
        gesture(R.string.shortcut_value_submit_text, R.string.shortcut_submit_text)
        gesture(R.string.shortcut_value_correct_text, R.string.correction_title)
        gesture(R.string.shortcut_value_check_spelling_all, R.string.editor_action_check_spelling_all)
        gesture(R.string.shortcut_value_granular_editing, R.string.granular_editing_title)
        gesture(R.string.shortcut_value_text_editor, R.string.text_editor_title)
        gesture(R.string.shortcut_value_clear_all_text, R.string.shortcut_clear_all_text)
        menuAction("typo_suggestions_menu")
        gesture(R.string.shortcut_value_dictate, R.string.shortcut_dictate)
      }

    private fun device() =
      category(R.string.shortcut_title_system_actions) {
        gesture(R.string.shortcut_value_home, R.string.shortcut_home, Key.HOME)
        gesture(R.string.shortcut_value_back, R.string.shortcut_back, Key.BACK)
        gesture(R.string.shortcut_value_overview, R.string.shortcut_overview, Key.RECENT_APPS)
        gesture(R.string.edge_gesture_value_previous_recent, R.string.edge_gesture_previous_recent)
        gesture(R.string.edge_gesture_value_next_recent, R.string.edge_gesture_next_recent)
        gesture(R.string.shortcut_value_answer_call, R.string.shortcut_answer_call)
        gesture(R.string.shortcut_value_end_call, R.string.shortcut_end_call)
        gesture(R.string.shortcut_value_quick_settings, R.string.shortcut_quick_settings)
        gesture(
          R.string.shortcut_value_system_quick_settings,
          R.string.shortcut_system_quick_settings,
        )
        gesture(R.string.shortcut_value_lock_screen, R.string.shortcut_lock_screen)
        gesture(R.string.shortcut_value_power_menu, R.string.shortcut_power_menu)
        gesture(R.string.shortcut_value_take_screenshot, R.string.shortcut_take_screenshot)
        gesture(R.string.shortcut_value_take_focus_screenshot, R.string.shortcut_take_focus_screenshot)
        val systemActions = FeatureSupport.supportGetSystemActions(context)
        gesture(R.string.shortcut_value_all_apps, R.string.shortcut_all_apps, available = systemActions)
        gesture(
          R.string.shortcut_value_a11y_button,
          R.string.shortcut_a11y_button,
          available = systemActions,
        )
        gesture(
          R.string.shortcut_value_a11y_button_long_press,
          R.string.shortcut_a11y_button_long_press,
          available = systemActions,
        )
        gesture(R.string.shortcut_value_write_app_name, R.string.shortcut_write_app_name)
        for (action in LauncherCommandActions.Action.entries) {
          if (action.isAvailable(context)) {
            commands.add(Command(action.value, context.getString(action.label), keyboardAction = null))
          }
        }
      }

    private fun media() =
      category(R.string.commands_category_media) {
        if (FeatureSupport.supportMediaControls()) {
          gesture(
            R.string.shortcut_value_media_control,
            R.string.shortcut_media_control,
            Key.PLAY_PAUSE_MEDIA,
          )
        }
        gesture(R.string.shortcut_value_rewind, R.string.shortcut_rewind)
        gesture(R.string.shortcut_value_fast_forward, R.string.shortcut_fast_forward)
        gesture(R.string.shortcut_value_media_previous, R.string.shortcut_media_previous)
        gesture(R.string.shortcut_value_media_next, R.string.shortcut_media_next)
        gesture(R.string.shortcut_value_increase_contextual_volume, R.string.shortcut_increase_contextual_volume)
        gesture(R.string.shortcut_value_decrease_contextual_volume, R.string.shortcut_decrease_contextual_volume)
        gesture(R.string.shortcut_value_increase_volume, R.string.shortcut_increase_volume)
        gesture(R.string.shortcut_value_decrease_volume, R.string.shortcut_decrease_volume)
        gesture(
          R.string.shortcut_value_increase_media_volume,
          R.string.shortcut_increase_media_volume,
        )
        gesture(
          R.string.shortcut_value_decrease_media_volume,
          R.string.shortcut_decrease_media_volume,
        )
        readingControlPair(Setting.CALL_VOLUME, R.string.quick_settings_call_volume)
        readingControlPair(Setting.RING_VOLUME, R.string.quick_settings_ring_volume)
        readingControlPair(
          Setting.NOTIFICATION_VOLUME,
          R.string.quick_settings_notification_volume,
        )
        readingControlPair(Setting.ALARM_VOLUME, R.string.quick_settings_alarm_volume)
      }

    private fun notifications() =
      category(R.string.notification_category_title) {
        gesture(
          R.string.shortcut_value_notifications,
          R.string.shortcut_notifications,
          Key.NOTIFICATIONS,
        )
        gesture(
          R.string.shortcut_value_system_notifications,
          R.string.shortcut_system_notifications,
        )
        commands.add(
          Command(
            ExtendedCommandActions.ACTION_OPEN_NOTIFICATION_LIST,
            context.getString(R.string.command_open_notification_list),
            keyboardAction = null,
          )
        )
        commands.add(
          Command(
            ExtendedCommandActions.ACTION_OPEN_NOTIFICATION_HISTORY,
            context.getString(R.string.command_open_notification_history),
            keyboardAction = null,
          )
        )
        gesture(R.string.shortcut_value_read_notifications, R.string.shortcut_read_notifications)
        gesture(
          R.string.shortcut_value_read_last_notification,
          R.string.shortcut_read_last_notification,
        )
        gesture(R.string.shortcut_value_stop_notification, R.string.shortcut_stop_notification)
        gesture(
          R.string.shortcut_value_toggle_notification_speech,
          R.string.shortcut_toggle_notification_speech,
        )
      }

    private fun assistants() = category(R.string.title_pref_group_assistants) {
      val offline = context.getString(R.string.shortcut_value_voice_commands)
      for ((value, label) in ExtendedCommandActions.assistantActions(context)) {
        commands.add(Command(value, context.getString(label), if (value == offline) Key.OPEN_VOICE_COMMANDS else null))
      }
    }

    private fun descriptions() =
      category(R.string.commands_category_descriptions_extended) {
        val captions = ImageCaptioner.supportsImageCaption(context)
        gesture(
          R.string.shortcut_value_describe_image,
          R.string.title_image_caption,
          Key.DESCRIBE_IMAGE,
          available = captions,
        )
        gesture(
          R.string.shortcut_value_screen_overview,
          R.string.title_summarize_view,
          Key.SCREEN_OVERVIEW,
          available = captions && GeminiConfiguration.screenOverviewEnabled(context),
        )
        gesture(R.string.shortcut_value_read_captcha, R.string.shortcut_read_captcha)
        gesture(R.string.shortcut_value_screen_recognition, R.string.shortcut_screen_recognition)
        menuAction("recognize_screen_menu")
        menuAction("screen_recognition_app_menu")
        gesture(R.string.shortcut_value_subtitles, R.string.subtitle_toggle)
        gesture(R.string.shortcut_value_subtitle_find_again, R.string.subtitle_find_again)
        // Meridian Pro's screen recognition commands, named by the module.
        SandflyAi.features?.let {
          for ((value, label) in it.commands(context)) {
            commands.add(Command(value, label, null))
          }
        }
      }

    private fun sandFly() =
      category(R.string.commands_category_sandfly) {
        gesture(
          R.string.shortcut_value_pause_backtalk,
          R.string.title_pause_backtalk,
          Key.PAUSE_OR_RESUME_BACKTALK,
        )
        gesture(
          R.string.shortcut_value_show_hide_screen,
          R.string.title_show_hide_screen,
          Key.HIDE_OR_SHOW_SCREEN,
        )
        gesture(
          R.string.shortcut_value_talkback_breakout,
          R.string.shortcut_talkback_breakout,
          Key.SHOW_GLOBAL_CONTEXT_MENU,
        )
        // Meridian AI names its own command, so its label is only in builds that include it.
        SandflyAi.features?.let {
          val value = context.getString(R.string.shortcut_value_ai_agent)
          commands.add(Command(value, it.agentCommandLabel(context), null))
        }
        gesture(R.string.shortcut_value_gesture_profiles, R.string.shortcut_gesture_profiles)
        gesture(
          R.string.shortcut_value_next_gesture_profile,
          R.string.shortcut_next_gesture_profile,
        )
        gesture(
          R.string.shortcut_value_previous_gesture_profile,
          R.string.shortcut_previous_gesture_profile,
        )
        gesture(R.string.shortcut_value_settings_profiles, R.string.shortcut_settings_profiles)
        gesture(
          R.string.shortcut_value_next_settings_profile,
          R.string.shortcut_next_settings_profile,
        )
        gesture(
          R.string.shortcut_value_previous_settings_profile,
          R.string.shortcut_previous_settings_profile,
        )
        gesture(R.string.shortcut_value_toggle_scripts, R.string.shortcut_toggle_scripts)
        gesture(R.string.shortcut_value_favorites, R.string.menu_gesture_favorites)
        menuAction("labeling_breakout_add_label")
        gesture(R.string.shortcut_value_add_content_blacklist, R.string.shortcut_add_content_blacklist)
        gesture(R.string.shortcut_value_edit_dictionary, R.string.shortcut_edit_dictionary)
        gesture(R.string.shortcut_value_turn_off_sandfly, R.string.turn_off_talkback)
        menuAction("talkback_settings", Key.OPEN_TALKBACK_SETTINGS)
        gesture(R.string.shortcut_value_tutorial, R.string.shortcut_tutorial, Key.SHOW_TUTORIAL)
        keyboard(
          Key.SHOW_LEARN_MODE_PAGE,
          available = FeatureFlagReader.enableKeyboardLearnModePage(context),
        )
        menuAction("show_keyboard_shortcuts", Key.SHOW_KEYBOARD_SHORTCUTS_DIALOG)
      }

    private fun feedbackAndVerbosity() =
      category(R.string.commands_category_feedback_verbosity) {
        gesture(R.string.shortcut_value_toggle_silent_mode, R.string.shortcut_toggle_silent_mode)
        menuAction("audio_ducking")
        menuAction("sound_feedback", Key.TOGGLE_SOUND_FEEDBACK)
        menuAction("vibration_feedback")
        menuAction("emoji_menu")
        menuAction("verbosity")
        keyboard(Key.CYCLE_PUNCTUATION_VERBOSITY)
        keyboard(Key.CYCLE_TYPING_ECHO)
        menuAction("keyboard_echo_on_screen_menu")
        menuAction("keyboard_echo_physical_menu")
      }

    private fun clipboardAndCopy() =
      category(R.string.commands_category_clipboard_copy) {
        gesture(R.string.shortcut_value_copy, android.R.string.copy)
        gesture(R.string.shortcut_value_add_to_clipboard, R.string.shortcut_add_to_clipboard)
        gesture(R.string.shortcut_value_clipboard_history, R.string.title_clipboard_history)
        gesture(
          R.string.shortcut_value_copy_last_spoken_phrase,
          R.string.title_copy_last_spoken_phrase,
          Key.COPY_LAST_SPOKEN_PHRASE,
        )
        gesture(R.string.shortcut_value_copy_focused, R.string.shortcut_copy_focused)
        gesture(R.string.shortcut_value_copy_more, R.string.shortcut_copy_more)
        gesture(R.string.shortcut_value_copy_full_screen, R.string.shortcut_copy_full_screen)
        readingControlPair(Setting.CLIPBOARD_HISTORY, R.string.command_rc_clipboard_history)
      }

    private fun clockAndTimers() =
      category(R.string.commands_category_clock_timer) {
        gesture(R.string.shortcut_value_read_current_time, R.string.shortcut_read_current_time)
        gesture(
          R.string.shortcut_value_announce_current_time_and_date,
          R.string.shortcut_announce_current_time_and_date,
        )
        gesture(
          R.string.shortcut_value_control_telling_time,
          R.string.shortcut_control_speak_time,
        )
        gesture(R.string.shortcut_value_toggle_stopwatch, R.string.shortcut_toggle_stopwatch)
        gesture(
          R.string.shortcut_value_pause_resume_stopwatch,
          R.string.shortcut_pause_resume_stopwatch,
        )
        gesture(
          R.string.shortcut_value_speak_stopwatch_elapsed,
          R.string.shortcut_speak_stopwatch_elapsed,
        )
        gesture(
          R.string.shortcut_value_add_countdown_alarm,
          R.string.shortcut_add_countdown_alarm,
        )
        gesture(
          R.string.shortcut_value_show_countdown_alarms,
          R.string.shortcut_show_countdown_alarms,
        )
      }

    private fun translation() =
      category(R.string.commands_category_translation) {
        gesture(
          R.string.shortcut_value_translate_last_spoken_phrase,
          R.string.title_translate_last_spoken_phrase,
        )
        gesture(R.string.shortcut_value_auto_translate, R.string.shortcut_auto_translate)
        gesture(R.string.shortcut_value_translate_dictation, R.string.shortcut_translate_dictation)
        commands.add(
          Command(
            ExtendedCommandActions.ACTION_MANUAL_TRANSLATION,
            context.getString(R.string.command_manual_translation),
            keyboardAction = null,
          )
        )
      }

    private fun smartContextAndMonitor() =
      category(R.string.commands_category_smart_context_monitor) {
        gesture(
          R.string.shortcut_value_smart_context_gesture_1,
          R.string.shortcut_smart_context_gesture_1,
        )
        gesture(
          R.string.shortcut_value_smart_context_gesture_2,
          R.string.shortcut_smart_context_gesture_2,
        )
        gesture(R.string.shortcut_value_smart_context_add, R.string.smart_context_add)
        gesture(R.string.shortcut_value_smart_context_read, R.string.smart_context_read_app)
        gesture(
          R.string.shortcut_value_full_screen_monitor,
          R.string.full_screen_monitor_toggle_command,
        )
        gesture(
          R.string.shortcut_value_full_screen_monitor_history,
          R.string.full_screen_monitor_history_command,
        )
        gesture(
          R.string.shortcut_value_full_screen_monitor_mode,
          R.string.full_screen_monitor_mode_command,
        )
        gesture(
          R.string.shortcut_value_full_screen_monitor_region,
          R.string.full_screen_monitor_region_command,
        )
        gesture(R.string.shortcut_value_monitor_focus, R.string.shortcut_monitor_focus)
      }

    private fun customMenus() =
      category(R.string.commands_category_custom_menus) {
        for (menu in CustomMenus.menus(context)) {
          commands.add(Command(CustomMenus.actionFor(menu.id), menu.name, keyboardAction = null))
        }
      }

    private fun liveRecognition() =
      category(R.string.commands_category_live_recognition) {
        commands.add(
          Command(
            ExtendedCommandActions.ACTION_LIVE_RECOGNITION_OPEN,
            context.getString(R.string.command_live_recognition_open),
            keyboardAction = null,
          )
        )
        for (mode in RecognitionMode.availableEntries(context)) {
          if (mode == RecognitionMode.CAMERA_ASSISTANT) continue
          val value = ExtendedCommandActions.liveRecognitionModeAction(mode)
          val label = ExtendedCommandActions.labelFor(context, value) ?: continue
          commands.add(Command(value, label, keyboardAction = null))
        }
      }

    private fun brailleKeyboard() =
      category(R.string.commands_category_braille_keyboard) {
        for (action in ExtendedCommandActions.BRAILLE_ACTIONS) {
          val label = ExtendedCommandActions.labelFor(context, action) ?: continue
          commands.add(Command(action, label, keyboardAction = null))
        }
      }

    private fun quickDeviceControls() =
      category(R.string.commands_category_quick_device_controls) {
        for (control in ExtendedCommandActions.QUICK_DEVICE_CONTROLS) {
          val value = ExtendedCommandActions.quickControlAction(control)
          val label = ExtendedCommandActions.labelFor(context, value) ?: continue
          commands.add(Command(value, label, keyboardAction = null))
        }
        readingControlPair(Setting.CHANGE_BRIGHTNESS, R.string.command_rc_brightness)
      }

    private fun developer() =
      category(R.string.title_pref_category_developer_settings) {
        val prefs = SharedPreferencesUtils.getSharedPreferences(context)
        gesture(R.string.shortcut_value_inspect_item, R.string.shortcut_inspect_item)
        gesture(R.string.shortcut_value_copy_item_details, R.string.shortcut_copy_item_details)
        gesture(R.string.shortcut_value_copy_screen_tree, R.string.shortcut_copy_screen_tree)
        gesture(
          R.string.shortcut_value_print_node_tree,
          R.string.shortcut_print_node_tree,
        )
        gesture(
          R.string.shortcut_value_print_performance_stats,
          R.string.shortcut_print_performance_stats,
          available =
            prefs.getBoolean(context.getString(R.string.pref_performance_stats_key), true),
        )
        gesture(
          R.string.shortcut_value_report_gesture,
          R.string.shortcut_report_gesture,
          available = GestureReporter.ENABLED && SettingsUtils.allowLinksOutOfSettings(context),
        )
      }

    private fun scripts() = Unit

    private fun gestureProfiles() =
      category(R.string.title_pref_gesture_profiles) {
        val prefs = SharedPreferencesUtils.getSharedPreferences(context)

        if (GestureProfiles.read(prefs).isEmpty()) return@category
        for ((id, name) in GestureProfiles.choices(context, prefs)) {
          commands.add(
            Command(
              GestureProfiles.valueOf(id),
              context.getString(R.string.shortcut_use_gesture_profile, name),
              keyboardAction = null,
            )
          )
        }
      }

    private fun voiceProfiles() =
      category(R.string.title_pref_voice_profiles) {
        val prefs = SharedPreferencesUtils.getSharedPreferences(context)
        // Without a profile, the default is the only choice and changes nothing.
        if (VoiceProfiles.ids(prefs).isEmpty()) return@category
        val ids = listOf("") + VoiceProfiles.ids(prefs)
        for (id in ids) {
          val label = VoiceProfileNames.commandLabel(context, prefs, VoiceProfileNames.commandOf(id))
          if (label != null) {
            commands.add(Command(VoiceProfileNames.commandOf(id), label, keyboardAction = null))
          }
        }
      }

    private fun openApp() =
      category(R.string.shortcut_title_open_app) {
        for (app in OpenAppActions.apps(context)) {
          commands.add(Command(app.value, app.label, keyboardAction = null))
        }
      }
  }

  /** The keyboard actions that move to the same items as navigation gesture actions. */
  private val NAVIGATION_KEYS: Map<String, TalkBackPhysicalKeyboardShortcut> =
    buildMap {
      fun pair(name: String, keyName: String = name) {
        put("NEXT_$name", Key.valueOf("NAVIGATE_NEXT_$keyName"))
        put("PREVIOUS_$name", Key.valueOf("NAVIGATE_PREVIOUS_$keyName"))
      }
      listOf(
          "CHARACTER",
          "WORD",
          "LINE",
          "PARAGRAPH",
          "HEADING",
          "LINK",
          "CONTROL",
          "BUTTON",
          "CHECKBOX",
          "RADIO",
          "EDIT_FIELD",
          "COMBOBOX",
          "FOCUSABLE_ITEM",
          "GRAPHIC",
          "LIST",
          "LIST_ITEM",
          "TABLE",
          "VISITED_LINK",
          "UNVISITED_LINK",
          "HEADING_1",
          "HEADING_2",
          "HEADING_3",
          "HEADING_4",
          "HEADING_5",
          "HEADING_6",
        )
        .forEach { pair(it) }
      pair("LANDMARK", "ARIA_LANDMARK")
    }
}

