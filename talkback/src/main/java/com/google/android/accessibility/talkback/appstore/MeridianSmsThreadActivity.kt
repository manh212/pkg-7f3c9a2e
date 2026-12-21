package com.google.android.accessibility.talkback.appstore

import android.app.Activity
import android.app.ActivityManager
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import com.google.android.accessibility.talkback.R
import com.google.android.libraries.accessibility.utils.log.LogUtils

/**
 * Static host shell activity for the optional `meridian_sms` conversation thread & compose screen.
 * Declares `SENDTO`/`VIEW` (`sms:`, `smsto:`, `mms:`, `mmsto:`) so Android accepts Meridian as
 * default SMS app while `meridian_sms` is installed.
 */
class MeridianSmsThreadActivity : Activity() {
  private var delegate: PluginActivityDelegate? = null
  private var unregisterBackCallback: Runnable? = null
  private var releaseReaderWatch: Runnable? = null

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    runCatching {
      setTaskDescription(ActivityManager.TaskDescription(getString(R.string.meridian_sms_title)))
    }
    if (!MeridianReaderGate.checkStart(this, MeridianSmsIntegration.PLUGIN_ID)) {
      finish()
      return
    }
    if (!MeridianSmsIntegration.isAvailable(this)) {
      MeridianSmsIntegration.syncSms(this)
      failAndFinish()
      return
    }
    releaseReaderWatch = MeridianReaderGate.watchScreen(this, MeridianSmsIntegration.PLUGIN_ID)
    val created =
      runCatching {
        MeridianSmsIntegration.getHost(this)?.createThreadDelegate()?.also {
          unregisterBackCallback = PluginActivityBack.register(this, ::handleBack)
          it.onCreate(this, savedInstanceState)
        }
      }
        .onFailure { LogUtils.e(TAG, it, "Failed to start meridian_sms thread") }
        .getOrNull()
    if (created == null) {
      failAndFinish()
      return
    }
    delegate = created
  }

  override fun onStart() {
    super.onStart()
    if (!MeridianReaderGate.canResume(this, MeridianSmsIntegration.PLUGIN_ID)) return
    dispatch("onStart", finishOnFailure = true) { it.onStart() }
  }

  override fun onResume() {
    super.onResume()
    if (!MeridianReaderGate.canResume(this, MeridianSmsIntegration.PLUGIN_ID)) return
    dispatch("onResume", finishOnFailure = true) { it.onResume() }
  }

  override fun onPause() {
    dispatch("onPause") { it.onPause() }
    super.onPause()
  }

  override fun onStop() {
    dispatch("onStop") { it.onStop() }
    super.onStop()
  }

  override fun onDestroy() {
    releaseReaderWatch?.run()
    releaseReaderWatch = null
    unregisterBackCallback?.run()
    unregisterBackCallback = null
    dispatch("onDestroy") { it.onDestroy() }
    delegate = null
    super.onDestroy()
  }

  override fun onWindowFocusChanged(hasFocus: Boolean) {
    super.onWindowFocusChanged(hasFocus)
    dispatch("onWindowFocusChanged") {
      (it as? MeridianSmsHost.Delegate)?.onWindowFocusChanged(hasFocus)
    }
  }

  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    setIntent(intent)
    dispatch("onNewIntent") { it.onNewIntent(intent) }
  }

  @Deprecated("Deprecated in Java")
  override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
    super.onActivityResult(requestCode, resultCode, data)
    dispatch("onActivityResult") { it.onActivityResult(requestCode, resultCode, data) }
  }

  override fun onRequestPermissionsResult(
    requestCode: Int,
    permissions: Array<String>,
    grantResults: IntArray,
  ) {
    super.onRequestPermissionsResult(requestCode, permissions, grantResults)
    dispatch("onRequestPermissionsResult") {
      it.onRequestPermissionsResult(requestCode, permissions, grantResults)
    }
  }

  override fun onSaveInstanceState(outState: Bundle) {
    super.onSaveInstanceState(outState)
    dispatch("onSaveInstanceState") { it.onSaveInstanceState(outState) }
  }

  @Deprecated("Deprecated in Java")
  override fun onBackPressed() {
    handleBack()
  }

  @Suppress("DEPRECATION")
  private fun handleBack() {
    if (isFinishing || isDestroyed) return
    val handled =
      runCatching { delegate?.onBackPressed() == true }
        .onFailure { LogUtils.e(TAG, it, "Failed meridian_sms onBackPressed") }
        .getOrDefault(false)
    if (!handled) super.onBackPressed()
  }

  private fun dispatch(
    phase: String,
    finishOnFailure: Boolean = false,
    callback: (PluginActivityDelegate) -> Unit,
  ) {
    val current = delegate ?: return
    runCatching { callback(current) }
      .onFailure {
        LogUtils.e(TAG, it, "Failed meridian_sms $phase")
        if (finishOnFailure && !isFinishing) failAndFinish()
      }
  }

  private fun failAndFinish() {
    Toast.makeText(this, R.string.plugin_app_load_failed, Toast.LENGTH_SHORT).show()
    finish()
  }

  companion object {
    private const val TAG = "MeridianSmsThread"
  }
}
