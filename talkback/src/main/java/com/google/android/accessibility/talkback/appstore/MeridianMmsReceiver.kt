package com.google.android.accessibility.talkback.appstore

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.google.android.libraries.accessibility.utils.log.LogUtils

/** Static WAP_PUSH_DELIVER shell receiver required for Android's default SMS role. */
class MeridianMmsReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) {
    if (!MeridianSmsIntegration.isAvailable(context)) return
    runCatching {
      val app = context.applicationContext
      MeridianSmsIntegration.getHost(app)?.onMmsDeliver(app, intent)
    }.onFailure { LogUtils.e(TAG, it, "Failed to deliver MMS to meridian_sms plugin") }
  }

  companion object {
    private const val TAG = "MeridianMmsReceiver"
  }
}
