package com.google.android.accessibility.talkback.appstore

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import androidx.core.os.UserManagerCompat

/**
 * Coordinates the optional `meridian_recorder` `.mpk` package with Meridian's static shell
 * components declared in `AndroidManifest.xml`.
 */
internal object RecorderIntegration {
  const val PLUGIN_ID = "meridian_recorder"
  const val ENTRY_ACTIVITY = "vn.ghiam.cuocgoi.MainActivity"
  const val RUNTIME_API = 19
  private val main = Handler(Looper.getMainLooper())
  private var refresh: RecorderRuntimeRefresh? = null

  private val componentClasses =
    listOf(
      "vn.ghiam.cuocgoi.MainActivity",
      "vn.ghiam.cuocgoi.PermissionSetupActivity",
      "vn.ghiam.cuocgoi.QuickRecordActivity",
      "vn.ghiam.cuocgoi.PostRecordActivity",
      "vn.ghiam.cuocgoi.RecordService",
      "vn.ghiam.cuocgoi.PlaybackService",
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
    val app = context.applicationContext
    val version = if (available) PluginManager.installedVersion(app, PLUGIN_ID) else 0
    main.post {
      val runtime = refresh ?: RecorderRuntimeRefresh(
        busy = { RecorderHostBridge.isRecordingOrStarting() || RecorderHostBridge.isPlaybackActive() },
        suspendMonitor = { RecorderHostBridge.setMonitorSuspended(true) },
        stopService = {
          runCatching {
            app.stopService(Intent().setClassName(app, "vn.ghiam.cuocgoi.RecordService"))
            app.stopService(Intent().setClassName(app, "vn.ghiam.cuocgoi.PlaybackService"))
          }
        },
        resumeMonitor = {
          RecorderHostBridge.invalidateMonitor()
          RecorderHostBridge.setMonitorSuspended(false)
        },
        preload = { RecorderHostBridge.preloadMonitorAsync(app) },
        schedule = { delay, task -> main.postDelayed({ task() }, delay); Unit },
      ).also { refresh = it }
      runtime.sync(version)
      RecorderHostBridge.startMonitorIfLoaded(app)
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

