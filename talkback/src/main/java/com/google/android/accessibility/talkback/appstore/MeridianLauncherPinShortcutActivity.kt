package com.google.android.accessibility.talkback.appstore

import android.app.Activity
import android.app.AlertDialog
import android.content.pm.LauncherApps
import android.os.Bundle
import com.google.android.accessibility.talkback.R
import com.google.android.libraries.accessibility.utils.log.LogUtils

/**
 * Static receiver Activity for `android.content.pm.action.CONFIRM_PIN_SHORTCUT`, enabled only
 * when the `meridian_launcher` `.mpk` plugin is installed from Meridian Store.
 */
class MeridianLauncherPinShortcutActivity : Activity() {
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    if (!MeridianReaderGate.checkStart(this, MeridianLauncherIntegration.PLUGIN_ID)) {
      finish()
      return
    }
    val shortcut = runCatching {
      if (intent.action != LauncherApps.ACTION_CONFIRM_PIN_SHORTCUT) return@runCatching null
      getSystemService(LauncherApps::class.java)?.getPinItemRequest(intent)?.takeIf {
        it.isValid && it.requestType == LauncherApps.PinItemRequest.REQUEST_TYPE_SHORTCUT
      }?.shortcutInfo
    }.getOrNull()
    if (shortcut == null) {
      finish()
      return
    }
    val label = shortcut.shortLabel ?: shortcut.longLabel ?: getString(R.string.meridian_launcher_title)
    AlertDialog.Builder(this)
      .setTitle(R.string.meridian_launcher_pin_title)
      .setMessage(label)
      .setPositiveButton(R.string.meridian_launcher_pin_add) { _, _ -> pinShortcut() }
      .setNegativeButton(android.R.string.cancel, null)
      .setOnDismissListener { finish() }
      .show()
  }

  private fun pinShortcut() {
    try {
      MeridianLauncherIntegration.createHost(this)?.onPinShortcutIntent(this, intent)
    } catch (t: Throwable) {
      LogUtils.e(TAG, t, "Failed to handle pin shortcut in meridian_launcher plugin")
    }
  }

  companion object {
    private const val TAG = "MeridianLauncherPinShortcut"
  }
}
