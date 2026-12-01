package com.google.android.accessibility.talkback.appstore

import android.content.Context
import java.io.File

/**
 * Installs, updates, and removes `.mpk` keyboard plugin packages directly inside Meridian's
 * private plugin storage without invoking Android's APK PackageInstaller or restarting Meridian.
 */
internal object KeyboardInstaller {
  fun install(context: Context, module: KeyboardModule, file: File, expectedSha256: String? = null) {
    PluginManager.install(context, module.splitName, file, expectedSha256)
    module.invalidateActions()
    module.setComponentsAvailable(context, true)
  }

  fun remove(context: Context, module: KeyboardModule) {
    check(module.isInstalled(context) && !module.isSelected(context))
    module.setComponentsAvailable(context, false)
    module.invalidateActions()
    PluginManager.remove(context, module.splitName)
  }
}
