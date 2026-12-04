package com.google.android.accessibility.talkback.commands

import android.accessibilityservice.AccessibilityService
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.provider.MediaStore
import android.provider.Settings
import android.text.format.DateFormat
import androidx.annotation.StringRes
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.TalkBackService
import com.google.android.accessibility.talkback.appstore.LauncherRuntimeBridge
import com.google.android.accessibility.talkback.appstore.MeridianLauncherIntegration
import com.google.android.accessibility.talkback.notifications.NotificationReader
import com.google.android.accessibility.talkback.quicksettings.SystemPanelClicker
import java.util.Date
import java.util.function.Consumer
import kotlin.math.roundToInt

object LauncherCommandActions {
  enum class Action(@StringRes val label: Int) {
    OPEN_DRAWER(R.string.command_launcher_open_drawer),
    OPEN_LAUNCHER_SETTINGS(R.string.command_launcher_open_settings),
    TIME_AND_BATTERY(R.string.command_device_time_and_battery),
    TOGGLE_RING_VIBRATE(R.string.command_device_ring_vibrate),
    OPEN_ASSISTANT(R.string.command_device_open_assistant),
    SPLIT_SCREEN(R.string.command_device_split_screen),
    SYSTEM_SETTINGS(R.string.command_device_system_settings),
    ACCESSIBILITY_SETTINGS(R.string.command_device_accessibility_settings),
    SYSTEM_ACCESSIBILITY_SHORTCUT(R.string.command_device_system_a11y_shortcut),
    WIFI_SETTINGS(R.string.command_device_wifi_settings),
    BLUETOOTH_SETTINGS(R.string.command_device_bluetooth_settings),
    CURRENT_APP(R.string.command_device_current_app),
    CURRENT_APP_INFO(R.string.command_device_current_app_info),
    VOLUME_LEVELS(R.string.command_device_volume_levels),
    LATEST_ACTIVE_NOTIFICATION(R.string.command_device_latest_active_notification),
    CAMERA(R.string.command_device_camera),
    DIALER(R.string.command_device_dialer),
    SCREEN_RECORDING(R.string.command_device_screen_record),
    QUICK_SHARE(R.string.command_device_quick_share),
    DOLBY_ATMOS(R.string.command_device_dolby_atmos),
    COPY_QUICK_SETTINGS_TILES(R.string.command_device_copy_quick_settings_tiles);

    val value: String get() = "DEVICE_COMMAND:" + name

    fun isAvailable(context: Context): Boolean = when (this) {
      OPEN_DRAWER -> MeridianLauncherIntegration.isAvailable(context)
      OPEN_LAUNCHER_SETTINGS -> MeridianLauncherIntegration.isAvailable(
        context, MeridianLauncherIntegration.EXTENDED_RUNTIME_API,
      )
      SPLIT_SCREEN -> Build.VERSION.SDK_INT >= Build.VERSION_CODES.N &&
        context.packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_TOUCHSCREEN)
      else -> true
    }
  }

  @JvmStatic
  fun perform(service: TalkBackService, value: String, speak: Consumer<String>): Boolean {
    if (!value.startsWith("DEVICE_COMMAND:")) return false
    val action = Action.entries.firstOrNull { it.value == value } ?: return false
    if (!action.isAvailable(service)) {
      if (action == Action.OPEN_DRAWER || action == Action.OPEN_LAUNCHER_SETTINGS) {
        return true
      }
      speak.accept(service.getString(R.string.command_feedback_unavailable_fmt, service.getString(action.label)))
      return true
    }
    val completed = runCatching { execute(service, action, speak) }.getOrDefault(false)
    if (!completed) {
      speak.accept(service.getString(R.string.command_feedback_unavailable_fmt, service.getString(action.label)))
    }
    return true
  }

  private fun execute(service: TalkBackService, action: Action, speak: Consumer<String>): Boolean {
    when (action) {
      Action.OPEN_DRAWER -> return MeridianLauncherIntegration.open(service, MeridianLauncherIntegration.ACTION_OPEN_DRAWER)
      Action.OPEN_LAUNCHER_SETTINGS -> return MeridianLauncherIntegration.open(service, MeridianLauncherIntegration.ACTION_OPEN_SETTINGS)
      Action.TIME_AND_BATTERY -> {
        val now = Date()
        val parts = mutableListOf(DateFormat.getTimeFormat(service).format(now), DateFormat.getLongDateFormat(service).format(now))
        val level = service.getSystemService(BatteryManager::class.java)?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        if (level != null && level in 0..100) parts.add(service.getString(R.string.template_battery_level, level))
        speak.accept(parts.joinToString(", "))
      }
      Action.TOGGLE_RING_VIBRATE -> {
        val audio = service.getSystemService(AudioManager::class.java) ?: return false
        val vibrate = audio.ringerMode == AudioManager.RINGER_MODE_NORMAL
        audio.ringerMode = if (vibrate) AudioManager.RINGER_MODE_VIBRATE else AudioManager.RINGER_MODE_NORMAL
        speak.accept(service.getString(if (vibrate) R.string.command_device_ring_vibrate_on else R.string.command_device_ring_vibrate_off))
      }
      Action.OPEN_ASSISTANT -> {
        return open(service, Intent(Intent.ACTION_VOICE_COMMAND)) || open(service, Intent(Intent.ACTION_ASSIST))
      }
      Action.SPLIT_SCREEN -> return service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_TOGGLE_SPLIT_SCREEN)
      Action.SYSTEM_SETTINGS -> return open(service, Intent(Settings.ACTION_SETTINGS))
      Action.ACCESSIBILITY_SETTINGS -> return open(service, Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
      Action.SYSTEM_ACCESSIBILITY_SHORTCUT -> {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
          service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_ACCESSIBILITY_SHORTCUT)
        } else {
          open(service, Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
      }
      Action.WIFI_SETTINGS -> return open(service, Intent(Settings.ACTION_WIFI_SETTINGS))
      Action.BLUETOOTH_SETTINGS -> return open(service, Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
      Action.CURRENT_APP, Action.CURRENT_APP_INFO -> {
        val root = service.rootInActiveWindow ?: return false
        val name = try { root.packageName?.toString() } finally { root.recycle() } ?: return false
        if (action == Action.CURRENT_APP_INFO) {
          return open(service, Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", name, null)))
        }
        speak.accept(NotificationReader.appName(service, name))
      }
      Action.VOLUME_LEVELS -> {
        val audio = service.getSystemService(AudioManager::class.java) ?: return false
        val streams = listOf(
          AudioManager.STREAM_MUSIC to R.string.quick_settings_media_volume,
          AudioManager.STREAM_RING to R.string.quick_settings_ring_volume,
          AudioManager.STREAM_ACCESSIBILITY to R.string.quick_settings_accessibility_volume,
        )
        val levels = streams.mapNotNull { (stream, title) ->
          val max = audio.getStreamMaxVolume(stream)
          if (max <= 0) null else service.getString(
            R.string.command_device_volume_level_fmt,
            service.getString(title), (audio.getStreamVolume(stream) * 100f / max).roundToInt(),
          )
        }
        if (levels.isEmpty()) return false
        speak.accept(levels.joinToString(", "))
      }
      Action.CAMERA -> return open(service, Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA))
      Action.DIALER -> return open(service, Intent(Intent.ACTION_DIAL))
      Action.LATEST_ACTIVE_NOTIFICATION -> LauncherRuntimeBridge.readLatestNotification(service, speak)
      Action.SCREEN_RECORDING, Action.QUICK_SHARE, Action.DOLBY_ATMOS -> {
        val labels = when (action) {
          Action.SCREEN_RECORDING -> listOf("Screen recorder", "Screen recording", "Screen record", "Ghi màn hình", "Quay màn hình", "Trình ghi màn hình")
          Action.QUICK_SHARE -> listOf("Quick Share", "Nearby Share", "Chia sẻ nhanh")
          else -> listOf("Dolby Atmos", "Dolby")
        }
        SystemPanelClicker.clickAny(labels) { result ->
          if (result is SystemPanelClicker.Result.Clicked) {
            speak.accept(result.state?.toString()?.takeIf { it.isNotBlank() } ?: service.getString(R.string.command_device_tile_clicked_fmt, service.getString(action.label)))
          } else {
            speak.accept(service.getString(R.string.command_feedback_unavailable_fmt, service.getString(action.label)))
          }
        }
      }
      Action.COPY_QUICK_SETTINGS_TILES -> {
        SystemPanelClicker.scan { labels ->
          val copied = !labels.isNullOrEmpty() && runCatching {
            val clipboard = service.getSystemService(ClipboardManager::class.java) ?: return@runCatching false
            clipboard.setPrimaryClip(ClipData.newPlainText(service.getString(action.label), labels.joinToString("\n")))
            true
          }.getOrDefault(false)
          if (copied) speak.accept(service.getString(R.string.command_device_tiles_copied_fmt, labels?.size ?: 0))
          else speak.accept(service.getString(R.string.command_feedback_unavailable_fmt, service.getString(action.label)))
        }
      }
    }
    return true
  }

  private fun open(service: TalkBackService, intent: Intent): Boolean = runCatching {
    service.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
  }.isSuccess
}
