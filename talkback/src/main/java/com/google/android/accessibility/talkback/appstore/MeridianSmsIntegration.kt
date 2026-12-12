package com.google.android.accessibility.talkback.appstore

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.os.UserManagerCompat

/**
 * Coordinates the optional `meridian_sms` `.mpk` package with Meridian's static Default SMS shell
 * components, mirroring [MeridianLauncherIntegration].
 *
 * When `meridian_sms` is not installed from Meridian Store, all static SMS activities, receivers,
 * and services remain disabled so Meridian never appears in Android's default SMS app chooser.
 */
internal object MeridianSmsIntegration {
  const val PLUGIN_ID = "meridian_sms"
  const val ENTRY_CLASS = "com.ngocnhi.tinnhan.MeridianSmsPlugin"
  const val MIN_HOST_API = 20

  @Volatile private var cachedHost: MeridianSmsHost? = null
  @Volatile private var cachedVersion: Int = -1

  fun isSms(manifest: PluginManager.Manifest): Boolean =
    manifest.id == PLUGIN_ID &&
      manifest.type == PluginManager.TYPE_APP &&
      manifest.entryClass == ENTRY_CLASS &&
      manifest.minHostApi >= MIN_HOST_API &&
      manifest.dex == "classes.dex"

  fun isAvailable(context: Context): Boolean =
    PluginManager.readManifest(context, PLUGIN_ID)?.let { isSms(it) } == true &&
      PluginManager.isInstalled(context, PLUGIN_ID)

  fun open(context: Context): Boolean {
    if (!isAvailable(context)) return false
    syncSms(context)
    return runCatching {
      context.startActivity(
        Intent(context, MeridianSmsActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
      )
    }.isSuccess
  }

  @Synchronized
  fun getHost(context: Context): MeridianSmsHost? {
    val manifest = PluginManager.readManifest(context, PLUGIN_ID) ?: return null
    if (!isSms(manifest)) return null
    val ver = PluginManager.installedVersion(context, PLUGIN_ID)
    if (cachedHost != null && cachedVersion == ver) return cachedHost
    val instance =
      PluginManager.loadClassOrNull(context, PLUGIN_ID, ENTRY_CLASS)
        ?.getDeclaredConstructor()
        ?.newInstance() as? MeridianSmsHost
    if (instance != null) {
      cachedHost = instance
      cachedVersion = ver
    }
    return instance
  }

  @JvmStatic
  fun syncSms(context: Context) {
    if (!UserManagerCompat.isUserUnlocked(context)) {
      return
    }
    val available = isAvailable(context)
    if (!available) {
      cachedHost = null
      cachedVersion = -1
    }
    val manager = context.packageManager
    val next =
      if (available) {
        PackageManager.COMPONENT_ENABLED_STATE_ENABLED
      } else {
        PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
      }
    for (cls in listOf(
      MeridianSmsActivity::class.java,
      MeridianSmsThreadActivity::class.java,
      MeridianSmsReceiver::class.java,
      MeridianMmsReceiver::class.java,
      MeridianSmsActionReceiver::class.java,
      MeridianSmsRespondService::class.java,
    )) {
      val component = ComponentName(context, cls)
      runCatching {
        if (manager.getComponentEnabledSetting(component) != next) {
          manager.setComponentEnabledSetting(component, next, PackageManager.DONT_KILL_APP)
        }
      }.onFailure {
        android.util.Log.w("MeridianSms", "Cannot synchronize ${cls.name}", it)
      }
    }
  }
}
