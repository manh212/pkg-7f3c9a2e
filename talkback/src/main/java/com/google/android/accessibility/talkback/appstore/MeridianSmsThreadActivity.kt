package com.google.android.accessibility.talkback.appstore

import android.app.Activity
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

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    if (!MeridianSmsIntegration.isAvailable(this)) {
      MeridianSmsIntegration.syncSms(this)
      failAndFinish()
      return
    }
    val created =
      runCatching { MeridianSmsIntegration.getHost(this)?.createThreadDelegate() }
        .onFailure { LogUtils.e(TAG, it, "Failed to start meridian_sms thread") }
        .getOrNull()
    if (created == null) {
      failAndFinish()
      return
    }
    delegate = created
    created.onCreate(this, savedInstanceState)
  }

  override fun onStart() {
    super.onStart()
    delegate?.onStart()
  }

  override fun onResume() {
    super.onResume()
    delegate?.onResume()
  }

  override fun onPause() {
    delegate?.onPause()
    super.onPause()
  }

  override fun onStop() {
    delegate?.onStop()
    super.onStop()
  }

  override fun onDestroy() {
    delegate?.onDestroy()
    delegate = null
    super.onDestroy()
  }

  override fun onWindowFocusChanged(hasFocus: Boolean) {
    super.onWindowFocusChanged(hasFocus)
    (delegate as? MeridianSmsHost.Delegate)?.onWindowFocusChanged(hasFocus)
  }

  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    setIntent(intent)
    delegate?.onNewIntent(intent)
  }

  @Deprecated("Deprecated in Java")
  override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
    super.onActivityResult(requestCode, resultCode, data)
    delegate?.onActivityResult(requestCode, resultCode, data)
  }

  override fun onRequestPermissionsResult(
    requestCode: Int,
    permissions: Array<String>,
    grantResults: IntArray,
  ) {
    super.onRequestPermissionsResult(requestCode, permissions, grantResults)
    delegate?.onRequestPermissionsResult(requestCode, permissions, grantResults)
  }

  override fun onSaveInstanceState(outState: Bundle) {
    super.onSaveInstanceState(outState)
    delegate?.onSaveInstanceState(outState)
  }

  @Deprecated("Deprecated in Java")
  override fun onBackPressed() {
    if (delegate?.onBackPressed() == true) return
    super.onBackPressed()
  }

  private fun failAndFinish() {
    Toast.makeText(this, R.string.plugin_app_load_failed, Toast.LENGTH_SHORT).show()
    finish()
  }

  companion object {
    private const val TAG = "MeridianSmsThread"
  }
}
