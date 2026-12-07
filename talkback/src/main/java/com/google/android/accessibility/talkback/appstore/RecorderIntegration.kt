package com.google.android.accessibility.talkback.appstore

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.os.UserManagerCompat

/**
 * Coordinates the optional `meridian_recorder` `.mpk` package with Meridian's static shell
 * components declared in `AndroidManifest.xml`.
 */
internal object RecorderIntegration {
  const val PLUGIN_ID = "meridian_recorder"
  const val ENTRY_ACTIVITY = "vn.ghiam.cuocgoi.MainActivity"
  const val RUNTIME_API = 13

  private val componentClasses =
    listOf(
      "vn.ghiam.cuocgoi.MainActivity",
      "vn.ghiam.cuocgoi.PermissionSetupActivity",
      "vn.ghiam.cuocgoi.QuickRecordActivity",
      "vn.ghiam.cuocgoi.PostRecordActivity",
      "vn.ghiam.cuocgoi.RecordService",
      "vn.ghiam.cuocgoi.ScheduleReceiver",
      "vn.ghiam.cuocgoi.ShareProvider",
      "vn.ghiam.cuocgoi.BridgeProvider",
    )

  fun isAvailable(context: Context): Boolean = PluginManager.isInstalled(context, PLUGIN_ID)

  fun createLaunchIntent(context: Context): Intent =
    Intent().setClassName(context, ENTRY_ACTIVITY).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

  @JvmStatic
  fun syncRecorder(context: Context) {
    if (!UserManagerCompat.isUserUnlocked(context)) {
      return
    }
    val available = isAvailable(context)
    RecorderHostBridge.invalidateMonitor()
    if (available) {
      RecorderHostBridge.preloadMonitorAsync(context)
    }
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

