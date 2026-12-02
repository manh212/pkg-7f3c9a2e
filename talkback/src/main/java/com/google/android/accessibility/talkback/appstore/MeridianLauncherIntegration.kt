package com.google.android.accessibility.talkback.appstore

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager

/**
 * Coordinates the optional `meridian_launcher` `.mpk` package with Meridian's static Home launcher
 * shell activities, mirroring [VnspeakIntegration].
 *
 * When `meridian_launcher` is not installed from Meridian Store, both [MeridianLauncherActivity]
 * and [MeridianLauncherPinShortcutActivity] remain disabled so Meridian never appears in Android's
 * default Home app chooser.
 */
internal object MeridianLauncherIntegration {
  const val PLUGIN_ID = "meridian_launcher"
  const val ENTRY_CLASS = "com.ngocnhi.meridian.MeridianLauncherPlugin"
  const val MIN_HOST_API = 8
  const val LAYOUT_IMPORT_API = 9
  const val RUNTIME_API = 10

  fun isLauncher(manifest: PluginManager.Manifest): Boolean =
    manifest.id == PLUGIN_ID && manifest.type == PluginManager.TYPE_APP &&
      manifest.entryClass == ENTRY_CLASS && manifest.minHostApi >= MIN_HOST_API &&
      manifest.dex == "classes.dex"

  fun createHost(context: Context): MeridianLauncherHost? {
    val manifest = PluginManager.readManifest(context, PLUGIN_ID) ?: return null
    if (!isLauncher(manifest)) return null
    return PluginManager.loadClassOrNull(context, PLUGIN_ID, ENTRY_CLASS)
      ?.getDeclaredConstructor()?.newInstance() as? MeridianLauncherHost
  }

  @JvmStatic
  fun syncLauncher(context: Context) {
    val manager = context.packageManager
    val next =
      if (PluginManager.readManifest(context, PLUGIN_ID)?.let(::isLauncher) == true &&
          PluginManager.isInstalled(context, PLUGIN_ID)) {
        PackageManager.COMPONENT_ENABLED_STATE_ENABLED
      } else {
        PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
      }
    for (cls in listOf(
      MeridianLauncherActivity::class.java,
      MeridianLauncherPinShortcutActivity::class.java,
    )) {
      val component = ComponentName(context, cls)
      if (manager.getComponentEnabledSetting(component) != next) {
        manager.setComponentEnabledSetting(component, next, PackageManager.DONT_KILL_APP)
      }
    }
  }
}
