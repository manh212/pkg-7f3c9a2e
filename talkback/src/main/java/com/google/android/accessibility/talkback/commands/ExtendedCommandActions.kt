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

import com.google.android.accessibility.talkback.appstore.MeridianReaderGate
import android.content.Context
import android.content.Intent
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.appstore.KeyboardIntegration
import com.google.android.accessibility.talkback.appstore.KeyboardModule
import com.google.android.accessibility.talkback.directtouch.DirectTouchSettings
import com.google.android.accessibility.talkback.gesture.BackTapCommands
import com.google.android.accessibility.talkback.livescreencontrol.LiveScreenControlFragment
import com.google.android.accessibility.talkback.recognition.ScreenAssistant
import com.google.android.accessibility.talkback.taskassistant.TaskAssistantFragment
import com.google.android.accessibility.talkback.notificationlist.NotificationListActivity
import com.google.android.accessibility.talkback.notifications.NotificationHistoryFragment
import com.google.android.accessibility.talkback.preference.TalkBackPreferencesActivity
import com.google.android.accessibility.talkback.preference.TalkBackPreferencesActivity.TalkBackSubSettings
import com.google.android.accessibility.talkback.quicksettings.QuickControl
import com.google.android.accessibility.talkback.quicksettings.QuickControls
import com.google.android.accessibility.talkback.quicksettings.SystemPanelClicker
import com.google.android.accessibility.talkback.recognition.LiveRecognitionActivity
import com.google.android.accessibility.talkback.recognition.RecognitionMode
import com.google.android.accessibility.talkback.translation.ManualTranslationActivity
import com.google.android.accessibility.utils.SharedPreferencesUtils
import com.google.android.accessibility.utils.preference.PreferencesActivity
import java.util.function.Consumer

/**
 * Extended assignable commands exposed in the unified Commands list:
 * - Live Recognition (main screen + all 12 modes)
 * - Additional Meridian features (Direct Touch, Notification List/History, Back Tap toggle, Settings)
 * - Braille keyboard commands (cycle table, eight-dot layout, contractions, ordered calibration)
 * - Quick device controls (Flashlight, Wi-Fi, Bluetooth, DND, Sound Mode, Auto-rotate, Extra Dim,
 *   Battery Saver, Airplane Mode)
 */
object ExtendedCommandActions {

  const val ACTION_ONLINE_SETTINGS = "EXTENDED_ONLINE_ASSISTANT_SETTINGS"
  const val ACTION_OFFLINE_SETTINGS = "EXTENDED_OFFLINE_ASSISTANT_SETTINGS"
  const val ACTION_ASSISTANT_FLASH = "EXTENDED_ASSISTANT_FLASH"
  const val ACTION_ASSISTANT_MIC = "EXTENDED_ASSISTANT_MIC"
  const val ACTION_SCREEN_ASSISTANT = "EXTENDED_SCREEN_ASSISTANT"
  const val ACTION_LIVE_SCREEN_CONTROL = "EXTENDED_LIVE_SCREEN_CONTROL"
  const val ACTION_LIVE_RECOGNITION_OPEN = "EXTENDED_LIVE_RECOGNITION_OPEN"
  const val PREFIX_LIVE_RECOGNITION_MODE = "EXTENDED_LIVE_RECOGNITION_MODE:"

  const val ACTION_CAMERA_ASSISTANT = PREFIX_LIVE_RECOGNITION_MODE + "CAMERA_ASSISTANT"
  const val ACTION_TOGGLE_DIRECT_TOUCH = "EXTENDED_TOGGLE_DIRECT_TOUCH"
  const val ACTION_OPEN_NOTIFICATION_LIST = "EXTENDED_OPEN_NOTIFICATION_LIST"
  const val ACTION_OPEN_NOTIFICATION_HISTORY = "EXTENDED_OPEN_NOTIFICATION_HISTORY"
  const val ACTION_TOGGLE_BACK_TAP = "EXTENDED_TOGGLE_BACK_TAP"
  const val ACTION_MANUAL_TRANSLATION = "EXTENDED_MANUAL_TRANSLATION"

  const val ACTION_BRAILLE_CYCLE_TABLE = "EXTENDED_BRAILLE_CYCLE_TABLE"
  const val ACTION_BRAILLE_TOGGLE_EIGHT_DOT = "EXTENDED_BRAILLE_TOGGLE_EIGHT_DOT"
  const val ACTION_BRAILLE_TOGGLE_CONTRACTIONS = "EXTENDED_BRAILLE_TOGGLE_CONTRACTIONS"
  const val ACTION_BRAILLE_ORDERED_CALIBRATION = "EXTENDED_BRAILLE_ORDERED_CALIBRATION"

  @JvmStatic
  fun assistantActions(context: Context): Map<String, Int> = linkedMapOf(
    ACTION_ONLINE_SETTINGS to R.string.assistant_open_online,
    ACTION_OFFLINE_SETTINGS to R.string.assistant_open_offline,
    ACTION_SCREEN_ASSISTANT to R.string.toggle_screen_assistant,
    context.getString(R.string.shortcut_value_voice_commands) to R.string.assistant_talk_offline,
    ACTION_CAMERA_ASSISTANT to R.string.toggle_camera_assistant,
    ACTION_ASSISTANT_FLASH to R.string.assistant_toggle_flash,
    ACTION_ASSISTANT_MIC to R.string.assistant_toggle_mic,
    ACTION_LIVE_SCREEN_CONTROL to R.string.assistant_toggle_control,
  )

  private val BRAILLE_LABELS: Map<String, Int> =
    mapOf(
      ACTION_BRAILLE_CYCLE_TABLE to R.string.command_braille_cycle_table,
      ACTION_BRAILLE_TOGGLE_EIGHT_DOT to R.string.command_braille_toggle_eight_dot,
      ACTION_BRAILLE_TOGGLE_CONTRACTIONS to R.string.command_braille_toggle_contractions,
      ACTION_BRAILLE_ORDERED_CALIBRATION to R.string.command_braille_ordered_calibration,
    )

  /** The Braille keyboard commands, in the order they are listed. */
  val BRAILLE_ACTIONS: List<String> = BRAILLE_LABELS.keys.toList()

  const val PREFIX_QUICK_CONTROL = "EXTENDED_QUICK_CONTROL:"

  /** Curated high-utility device quick controls exposed as direct commands. */
  val QUICK_DEVICE_CONTROLS: List<QuickControl> =
    listOf(
      QuickControl.FLASHLIGHT,
      QuickControl.WIFI,
      QuickControl.BLUETOOTH,
      QuickControl.DO_NOT_DISTURB,
      QuickControl.SOUND_MODE,
      QuickControl.AUTO_ROTATE,
      QuickControl.EXTRA_DIM,
      QuickControl.BATTERY_SAVER,
      QuickControl.AIRPLANE_MODE,
      QuickControl.MOBILE_DATA,
      QuickControl.LOCATION,
      QuickControl.HOTSPOT,
      QuickControl.NFC,
      QuickControl.DARK_THEME,
      QuickControl.NIGHT_LIGHT,
    )

  @Volatile private var cachedQuickControls: QuickControls? = null

  fun liveRecognitionModeAction(mode: RecognitionMode): String =
    "$PREFIX_LIVE_RECOGNITION_MODE${mode.name}"

  fun parseLiveRecognitionMode(action: String?): RecognitionMode? {
    if (action == null || !action.startsWith(PREFIX_LIVE_RECOGNITION_MODE)) return null
    val name = action.removePrefix(PREFIX_LIVE_RECOGNITION_MODE)
    return RecognitionMode.entries.firstOrNull { it.name == name }
  }

  fun quickControlAction(control: QuickControl): String =
    "$PREFIX_QUICK_CONTROL${control.name}"

  fun parseQuickControl(action: String?): QuickControl? {
    if (action == null || !action.startsWith(PREFIX_QUICK_CONTROL)) return null
    val name = action.removePrefix(PREFIX_QUICK_CONTROL)
    return QUICK_DEVICE_CONTROLS.firstOrNull { it.name == name }
  }

  /** Returns the human-readable label for any extended command action, or null if not ours. */
  @JvmStatic
  fun labelFor(context: Context, action: String?): String? {
    if (action.isNullOrEmpty()) return null
    assistantActions(context)[action]?.let { return context.getString(it) }
    if (action == ACTION_LIVE_RECOGNITION_OPEN) {
      return context.getString(R.string.command_live_recognition_open)
    }
    parseLiveRecognitionMode(action)?.let { mode ->
      if (!mode.isAvailable(context)) return null
      if (mode == RecognitionMode.GUIDED_PHOTO) return context.getString(mode.label)
      return context.getString(R.string.command_live_recognition_mode_fmt, context.getString(mode.label))
    }
    when (action) {
      ACTION_TOGGLE_DIRECT_TOUCH -> return context.getString(R.string.command_toggle_direct_touch)
      ACTION_OPEN_NOTIFICATION_LIST -> return context.getString(R.string.command_open_notification_list)
      ACTION_OPEN_NOTIFICATION_HISTORY -> return context.getString(R.string.command_open_notification_history)
      ACTION_TOGGLE_BACK_TAP -> return context.getString(R.string.command_toggle_back_tap)
      ACTION_MANUAL_TRANSLATION -> return context.getString(R.string.command_manual_translation)
    }
    BRAILLE_LABELS[action]?.let { labelRes ->
      return if (KeyboardModule.BRAILLE.isInstalled(context)) {
        context.getString(labelRes)
      } else {
        null
      }
    }
    parseQuickControl(action)?.let { control ->
      return if (control == QuickControl.SOUND_MODE) {
        context.getString(R.string.command_quick_sound_mode)
      } else {
        context.getString(R.string.command_quick_toggle_fmt, context.getString(control.title))
      }
    }
    return null
  }

  /**
   * Executes an extended command if [action] matches one of ours.
   * Returns true if handled, false otherwise.
   */
  @JvmStatic
  fun perform(context: Context, action: String?, speak: Consumer<String>): Boolean {
    if (action.isNullOrEmpty()) return false
    when (action) {
      ACTION_ONLINE_SETTINGS, ACTION_OFFLINE_SETTINGS -> {
        val page = if (action == ACTION_ONLINE_SETTINGS) LiveScreenControlFragment::class.java
          else TaskAssistantFragment::class.java
        launchActivity(context, Intent(context, TalkBackSubSettings::class.java)
          .putExtra(PreferencesActivity.FRAGMENT_NAME, page.name))
        return true
      }
      ACTION_SCREEN_ASSISTANT, ACTION_CAMERA_ASSISTANT, ACTION_ASSISTANT_FLASH,
      ACTION_ASSISTANT_MIC, ACTION_LIVE_SCREEN_CONTROL -> {
        ScreenAssistant.perform(context, action, speak)
        return true
      }
    }

    if (action == ACTION_LIVE_RECOGNITION_OPEN) {
      if (!MeridianReaderGate.check(context)) return true
      launchActivity(context, Intent(context, LiveRecognitionActivity::class.java))
      return true
    }
    parseLiveRecognitionMode(action)?.let { mode ->
      if (!mode.isAvailable(context)) {
        speak.accept(
          context.getString(
            R.string.optional_feature_install_from_store,
            context.getString(mode.label),
          )
        )
        return true
      }
      if (!MeridianReaderGate.check(context)) return true
      val intent =
        Intent(context, LiveRecognitionActivity::class.java).apply {
          putExtra(LiveRecognitionActivity.EXTRA_MODE, mode.name)
        }
      launchActivity(context, intent)
      return true
    }

    when (action) {
      ACTION_TOGGLE_DIRECT_TOUCH -> {
        val prefs = SharedPreferencesUtils.getSharedPreferences(context)
        val next = !DirectTouchSettings.isMasterEnabled(prefs)
        DirectTouchSettings.setMasterEnabled(prefs, next)
        val name = context.getString(R.string.title_pref_direct_touch)
        speak.accept(
          context.getString(
            if (next) R.string.command_feedback_enabled_fmt else R.string.command_feedback_disabled_fmt,
            name,
          )
        )
        return true
      }
      ACTION_OPEN_NOTIFICATION_LIST -> {
        launchActivity(context, Intent(context, NotificationListActivity::class.java))
        return true
      }
      ACTION_MANUAL_TRANSLATION -> {
        launchActivity(context, Intent(context, ManualTranslationActivity::class.java))
        return true
      }
      ACTION_OPEN_NOTIFICATION_HISTORY -> {
        val intent =
          Intent(context, TalkBackSubSettings::class.java).apply {
            putExtra(PreferencesActivity.FRAGMENT_NAME, NotificationHistoryFragment::class.java.name)
          }
        launchActivity(context, intent)
        return true
      }
      ACTION_TOGGLE_BACK_TAP -> {
        val prefs = SharedPreferencesUtils.getSharedPreferences(context)
        val next = !prefs.getBoolean(BackTapCommands.PREF_BACK_TAP_ENABLED, false)
        prefs.edit().putBoolean(BackTapCommands.PREF_BACK_TAP_ENABLED, next).apply()
        val name = context.getString(R.string.title_pref_category_back_tap)
        speak.accept(
          context.getString(
            if (next) R.string.command_feedback_enabled_fmt else R.string.command_feedback_disabled_fmt,
            name,
          )
        )
        return true
      }
      ACTION_BRAILLE_CYCLE_TABLE -> return KeyboardIntegration.cycleBrailleTable(context)
      ACTION_BRAILLE_TOGGLE_EIGHT_DOT -> return KeyboardIntegration.toggleBrailleEightDot(context)
      ACTION_BRAILLE_TOGGLE_CONTRACTIONS ->
        return KeyboardIntegration.toggleBrailleContractions(context)
      ACTION_BRAILLE_ORDERED_CALIBRATION ->
        return KeyboardIntegration.startBrailleOrderedCalibration(context)
    }

    parseQuickControl(action)?.let { control ->
      performQuickControl(context, control, speak)
      return true
    }

    return false
  }

  private fun quickControls(context: Context): QuickControls {
    val existing = cachedQuickControls
    if (existing != null) return existing
    return synchronized(this) {
      cachedQuickControls ?: QuickControls(context.applicationContext).also { qc ->
        // Register callbacks (such as CameraManager.TorchCallback) so flashlight state stays accurate.
        qc.start {}
        cachedQuickControls = qc
      }
    }
  }

  private fun performQuickControl(
    context: Context,
    control: QuickControl,
    speak: Consumer<String>,
  ) {
    val controls = quickControls(context)
    val label = context.getString(control.title)

    if (control == QuickControl.NIGHT_LIGHT &&
      (!controls.isAvailable(control) || controls.isOn(control) == null)
    ) {
      SystemPanelClicker.clickAny(
        listOf("Bảo vệ mắt", "Chế độ đọc sách", "Reading mode", "Eye comfort shield", "Night Light"),
      ) { result ->
        when (result) {
          is SystemPanelClicker.Result.Clicked -> {
            val text = result.state?.toString()?.takeIf { it.isNotBlank() }
              ?: context.getString(R.string.command_device_tile_clicked_fmt, label)
            speak.accept(text)
          }
          else -> speak.accept(context.getString(R.string.command_feedback_unavailable_fmt, label))
        }
      }
      return
    }

    if (!controls.isAvailable(control)) {
      speak.accept(context.getString(R.string.command_feedback_unavailable_fmt, label))
      return
    }

    if (control == QuickControl.SOUND_MODE) {
      val state = controls.choice(control)
      if (state == null || state.options.isEmpty()) {
        speak.accept(context.getString(R.string.command_feedback_unavailable_fmt, label))
        return
      }
      val currentIndex = state.options.indexOfFirst { it.value == state.current.value }
      val nextOption = state.options[(currentIndex + 1) % state.options.size]
      val change =
        controls.setChoice(control, nextOption.value) {
          speak.accept(context.getString(R.string.command_feedback_unavailable_fmt, label))
        }
      when (change) {
        QuickControls.Change.DONE, QuickControls.Change.STARTED ->
          speak.accept(context.getString(R.string.command_feedback_sound_mode_fmt, nextOption.label))
        QuickControls.Change.OPENED ->
          speak.accept(context.getString(R.string.command_feedback_opened_settings_fmt, label))
        QuickControls.Change.FAILED ->
          speak.accept(context.getString(R.string.command_feedback_unavailable_fmt, label))
      }
      return
    }

    if (control == QuickControl.FLASHLIGHT && controls.isOn(control) == null) {
      controls.ensureTorchState { resolvedOn ->
        if (resolvedOn == null) {
          speak.accept(context.getString(R.string.command_feedback_unavailable_fmt, label))
        } else {
          applySwitchControl(context, controls, control, label, !resolvedOn, speak)
        }
      }
      return
    }

    val currentOn = controls.isOn(control)
    if (currentOn == null) {
      val opened = controls.openSettings(control)
      if (opened == QuickControls.Change.OPENED) {
        speak.accept(context.getString(R.string.command_feedback_opened_settings_fmt, label))
      } else {
        speak.accept(context.getString(R.string.command_feedback_unavailable_fmt, label))
      }
      return
    }

    applySwitchControl(context, controls, control, label, !currentOn, speak)
  }

  private fun applySwitchControl(
    context: Context,
    controls: QuickControls,
    control: QuickControl,
    label: String,
    targetOn: Boolean,
    speak: Consumer<String>,
  ) {
    val toggledText =
      context.getString(
        if (targetOn) R.string.command_feedback_enabled_fmt else R.string.command_feedback_disabled_fmt,
        label,
      )
    val change =
      controls.setSwitch(
        control,
        targetOn,
        onSuccess = { speak.accept(toggledText) },
        onFailed = {
          speak.accept(context.getString(R.string.command_feedback_opened_settings_fmt, label))
        },
      )
    when (change) {
      QuickControls.Change.DONE -> speak.accept(toggledText)
      QuickControls.Change.STARTED -> {}
      QuickControls.Change.OPENED ->
        speak.accept(context.getString(R.string.command_feedback_opened_settings_fmt, label))
      QuickControls.Change.FAILED ->
        speak.accept(context.getString(R.string.command_feedback_unavailable_fmt, label))
    }
  }

  @JvmStatic
  fun releaseQuickControls() {
    synchronized(this) {
      cachedQuickControls?.stop()
      cachedQuickControls = null
    }
  }

  private fun launchActivity(context: Context, intent: Intent) {
    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
    try {
      context.startActivity(intent)
    } catch (e: RuntimeException) {
      // Avoid crashing AccessibilityService if target activity cannot be resolved.
    }
  }
}
