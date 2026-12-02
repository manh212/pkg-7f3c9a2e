package com.google.android.accessibility.talkback.appstore

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.os.Process
import android.view.KeyEvent
import android.widget.Toast
import com.google.android.accessibility.talkback.R
import com.google.android.libraries.accessibility.utils.log.LogUtils

/**
 * Static Home launcher shell Activity (`CATEGORY_HOME`, disabled by default in AndroidManifest.xml)
 * enabled only when the `meridian_launcher` `.mpk` plugin is installed from Meridian Store.
 *
 * Runs in an isolated `:meridian_launcher` process so launcher crashes never disrupt TalkBack.
 */
class MeridianLauncherActivity : Activity() {
  private var appHost: MeridianLauncherHost? = null

  override fun onCreate(savedInstanceState: Bundle?) {
    installCrashGuard()
    super.onCreate(savedInstanceState)
    try {
      val instance = MeridianLauncherIntegration.createHost(this)
      if (instance == null) {
        failAndFinish()
        return
      }
      appHost = instance
      val view = instance.onCreateView(this, savedInstanceState)
      if (view.parent == null) setContentView(view)
    } catch (t: Throwable) {
      LogUtils.e(TAG, t, "Failed to start meridian_launcher plugin")
      failAndFinish()
    }
  }

  private fun installCrashGuard() {
    Thread.setDefaultUncaughtExceptionHandler { _, throwable ->
      LogUtils.e(TAG, throwable, "Uncaught exception in :meridian_launcher process")
      runCatching { finish() }
      Process.killProcess(Process.myPid())
    }
  }

  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    setIntent(intent)
    runCatching { appHost?.onNewIntent(intent) }
  }

  override fun onResume() {
    super.onResume()
    runCatching { appHost?.onResume() }
  }

  override fun onPause() {
    runCatching { appHost?.onPause() }
    super.onPause()
  }

  override fun onDestroy() {
    runCatching { appHost?.onDestroy() }
    appHost = null
    super.onDestroy()
  }

  override fun onWindowFocusChanged(hasFocus: Boolean) {
    super.onWindowFocusChanged(hasFocus)
    runCatching { appHost?.onWindowFocusChanged(hasFocus) }
  }

  override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
    val handled =
      runCatching { appHost?.onKeyDown(keyCode, event) ?: false }
        .getOrDefault(false)
    return if (handled) true else super.onKeyDown(keyCode, event)
  }

  @Deprecated("Deprecated in Java")
  override fun onBackPressed() {
    val handled = runCatching { appHost?.onBackPressed() ?: false }.getOrDefault(false)
    if (!handled) {
      @Suppress("DEPRECATION")
      super.onBackPressed()
    }
  }

  @Deprecated("Deprecated in Java")
  override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
    @Suppress("DEPRECATION")
    super.onActivityResult(requestCode, resultCode, data)
    runCatching { appHost?.onActivityResult(requestCode, resultCode, data) }
  }

  private fun failAndFinish() {
    Toast.makeText(this, R.string.plugin_app_load_failed, Toast.LENGTH_SHORT).show()
    finish()
  }

  companion object {
    private const val TAG = "MeridianLauncherActivity"
  }
}
