package com.google.android.accessibility.talkback.floatingkeys

import android.content.Context
import android.os.Bundle
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.commands.ExtendedCommandActions
import com.google.android.accessibility.talkback.commands.LauncherCommandActions.Action
import com.google.android.accessibility.talkback.gesture.OpenAppActions
import com.google.android.accessibility.talkback.quicksettings.QuickControl
import com.google.android.accessibility.utils.SharedPreferencesUtils
import kotlin.math.roundToInt

internal object LegacyFloatingKeyMigration {
  private const val MIGRATED = "floating_key_launcher_migration_complete"

  fun migrate(context: Context, settings: Bundle) {
    if (!settings.containsKey("keys_runtime_enabled")) return
    val prefs = SharedPreferencesUtils.getSharedPreferences(context)
    if (prefs.getBoolean(MIGRATED, false)) return
    val edit = prefs.edit()
    for ((old, new) in booleanKeys) {
      if (!prefs.contains(new) && settings.containsKey(old)) {
        edit.putBoolean(new, settings.getBoolean(old))
      }
    }
    for ((old, new) in dimensionKeys) {
      if (!prefs.contains(new) && settings.containsKey(old)) {
        val mm = settings.getFloat(old)
        if (mm.isFinite()) edit.putInt(new, mm.roundToInt())
      }
    }
    for ((old, new) in stringKeys) {
      if (!prefs.contains(new)) {
        settings.getString(old)?.let { edit.putString(new, it) }
      }
    }
    for (slot in FloatingKeySettings.Slot.entries) {
      if (!slot.isHold || prefs.contains(slot.prefKey)) continue
      val primary = slot.id.removeSuffix("_hold")
      val explicit = settings.getString("fn_$primary")
      val legacy = explicit ?: oldHoldDefaults[primary] ?: continue
      if (legacy == "vol_repeat" || (slot == FloatingKeySettings.Slot.POWER_HOLD && legacy == "power_menu")) continue
      resolve(context, legacy)?.let { edit.putString(slot.prefKey, it) }
    }
    edit.putBoolean(MIGRATED, true).apply()
  }

  private fun resolve(context: Context, value: String): String? {
    upstream[value]?.let { return context.getString(it) }
    added[value]?.let { return it.value }
    controls[value]?.let { return ExtendedCommandActions.quickControlAction(it) }
    if (value == "meridian_notifs") return ExtendedCommandActions.ACTION_OPEN_NOTIFICATION_LIST
    if (!value.startsWith("app:")) return null
    val component = context.packageManager.getLaunchIntentForPackage(value.removePrefix("app:"))?.component
      ?: return null
    return OpenAppActions.valueOf(component)
  }

  private val upstream = mapOf(
    "none" to R.string.shortcut_value_unassigned,
    "lock" to R.string.shortcut_value_lock_screen,
    "power_menu" to R.string.shortcut_value_power_menu,
    "home" to R.string.shortcut_value_home,
    "back" to R.string.shortcut_value_back,
    "recents" to R.string.shortcut_value_overview,
    "last_app" to R.string.edge_gesture_value_previous_recent,
    "notifications" to R.string.shortcut_value_system_notifications,
    "quick_settings" to R.string.shortcut_value_system_quick_settings,
    "screenshot" to R.string.shortcut_value_take_screenshot,
    "media_play_pause" to R.string.shortcut_value_media_control,
    "media_next" to R.string.shortcut_value_media_next,
    "media_prev" to R.string.shortcut_value_media_previous,
    "a11y_menu" to R.string.shortcut_value_all_apps,
  )

  private val added = mapOf(
    "meridian_apps" to Action.OPEN_DRAWER,
    "time_battery" to Action.TIME_AND_BATTERY,
    "ringer_toggle" to Action.TOGGLE_RING_VIBRATE,
    "assistant" to Action.OPEN_ASSISTANT,
    "split_screen" to Action.SPLIT_SCREEN,
    "settings" to Action.SYSTEM_SETTINGS,
    "a11y_settings" to Action.ACCESSIBILITY_SETTINGS,
    "current_app" to Action.CURRENT_APP,
    "volume_info" to Action.VOLUME_LEVELS,
    "latest_notif" to Action.LATEST_ACTIVE_NOTIFICATION,
    "camera" to Action.CAMERA,
    "dialer" to Action.DIALER,
    "wifi_settings" to Action.WIFI_SETTINGS,
    "bluetooth_settings" to Action.BLUETOOTH_SETTINGS,
    "app_info_current" to Action.CURRENT_APP_INFO,
    "screen_record" to Action.SCREEN_RECORDING,
    "quick_share" to Action.QUICK_SHARE,
    "dolby_atmos" to Action.DOLBY_ATMOS,
    "qs_list" to Action.COPY_QUICK_SETTINGS_TILES,
  )

  private val controls = mapOf(
    "torch" to QuickControl.FLASHLIGHT,
    "wifi" to QuickControl.WIFI,
    "bluetooth" to QuickControl.BLUETOOTH,
    "mobile_data" to QuickControl.MOBILE_DATA,
    "airplane" to QuickControl.AIRPLANE_MODE,
    "battery_saver" to QuickControl.BATTERY_SAVER,
    "dnd" to QuickControl.DO_NOT_DISTURB,
    "auto_rotate" to QuickControl.AUTO_ROTATE,
    "location" to QuickControl.LOCATION,
    "hotspot" to QuickControl.HOTSPOT,
    "nfc" to QuickControl.NFC,
    "dark_mode" to QuickControl.DARK_THEME,
    "eye_comfort" to QuickControl.NIGHT_LIGHT,
  )

  private val booleanKeys = mapOf(
    "keys_runtime_enabled" to FloatingKeySettings.KEY_ENABLED,
    "keys_side_enabled" to FloatingKeySettings.KEY_SIDE_ENABLED,
    "nav_enabled" to FloatingKeySettings.KEY_NAV_ENABLED,
    "nav_hide_keyboard" to FloatingKeySettings.KEY_NAV_HIDE_KEYBOARD,
    "nav_a11y_key" to FloatingKeySettings.KEY_NAV_A11Y_KEY,
    "nav_a11y_left" to FloatingKeySettings.KEY_NAV_A11Y_LEFT,
    "nav_reversed" to FloatingKeySettings.KEY_NAV_REVERSED,
  )

  private val dimensionKeys = mapOf(
    "keys_offset_mm" to FloatingKeySettings.KEY_SIDE_OFFSET_MM,
    "nav_height_mm" to FloatingKeySettings.KEY_NAV_HEIGHT_MM,
    "nav_offset_mm" to FloatingKeySettings.KEY_NAV_OFFSET_MM,
  )

  private val stringKeys = mapOf(
    "side_mode" to FloatingKeySettings.KEY_SIDE_MODE,
    "keys_stream" to FloatingKeySettings.KEY_VOLUME_STREAM,
    "nav_mode" to FloatingKeySettings.KEY_NAV_MODE,
  )

  private val oldHoldDefaults = mapOf(
    "home" to "meridian_notifs",
    "back" to "quick_settings",
    "recents" to "last_app",
    "a11y" to "a11y_settings",
  )
}
