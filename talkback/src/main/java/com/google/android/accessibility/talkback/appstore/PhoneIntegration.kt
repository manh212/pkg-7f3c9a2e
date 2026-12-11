package com.google.android.accessibility.talkback.appstore

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.os.UserManagerCompat

internal object PhoneIntegration {
  const val PLUGIN_ID = "meridian_phone"
  const val ENTRY_ACTIVITY = "com.khiemthi.dienthoai.MainActivity"
  const val RUNTIME_API = 19

  private val componentClasses =
    listOf(
      "com.khiemthi.dienthoai.MainActivity",
      "com.khiemthi.dienthoai.CallActivity",
      "com.khiemthi.dienthoai.SettingsActivity",
      "com.khiemthi.dienthoai.VoiceDialActivity",
      "com.khiemthi.dienthoai.FakeCallActivity",
      "com.khiemthi.dienthoai.FakeCallEditActivity",
      "com.khiemthi.dienthoai.FakeLineActivity",
      "com.khiemthi.dienthoai.SosActivity",
      "com.khiemthi.dienthoai.PhoneService",
      "com.khiemthi.dienthoai.Screener",
      "com.khiemthi.dienthoai.FakeConnectionService",
      "com.khiemthi.dienthoai.FakeTalkService",
      "com.khiemthi.dienthoai.FakeCallService",
      "com.khiemthi.dienthoai.SosService",
      "com.khiemthi.dienthoai.MissedCalls\$Receiver",
      "com.khiemthi.dienthoai.CallNotifications\$Receiver",
      "com.khiemthi.dienthoai.FakeCallReceiver",
      "com.khiemthi.dienthoai.AutoBackup",
    )

  fun isAvailable(context: Context): Boolean = PluginManager.isInstalled(context, PLUGIN_ID)

  fun createLaunchIntent(context: Context): Intent {
    if (isAvailable(context)) {
      val entry = ComponentName(context.packageName, ENTRY_ACTIVITY)
      val state = runCatching { context.packageManager.getComponentEnabledSetting(entry) }.getOrNull()
      if (state != PackageManager.COMPONENT_ENABLED_STATE_ENABLED) {
        syncPhone(context)
      }
    }
    return Intent().setClassName(context, ENTRY_ACTIVITY).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
  }

  @JvmStatic
  fun syncPhone(context: Context) {
    if (!UserManagerCompat.isUserUnlocked(context)) {
      return
    }
    val available = isAvailable(context)
    val manager = context.packageManager
    val next =
      if (available) {
        PackageManager.COMPONENT_ENABLED_STATE_ENABLED
      } else {
        PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
      }
    for (cls in componentClasses) {
      val component = ComponentName(context.packageName, cls)
      runCatching {
        if (manager.getComponentEnabledSetting(component) != next) {
          manager.setComponentEnabledSetting(component, next, PackageManager.DONT_KILL_APP)
        }
      }
    }
  }
}
