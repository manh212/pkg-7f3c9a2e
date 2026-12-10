package com.google.android.accessibility.talkback.appstore

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.google.android.libraries.accessibility.utils.log.LogUtils

/** Static SMS_DELIVER shell receiver forwarding to the optional `meridian_sms` plugin. */
class MeridianSmsReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) {
    if (!MeridianSmsIntegration.isAvailable(context)) return
    val pending = goAsync()
    val app = context.applicationContext
    Thread(
      {
        try {
          MeridianSmsIntegration.getHost(app)?.onSmsDeliver(app, intent)
        } catch (t: Throwable) {
          LogUtils.e(TAG, t, "Failed to deliver SMS to meridian_sms plugin")
        } finally {
          pending.finish()
        }
      },
      "MeridianSmsDeliver",
    ).start()
  }

  companion object {
    private const val TAG = "MeridianSmsReceiver"
  }
}
