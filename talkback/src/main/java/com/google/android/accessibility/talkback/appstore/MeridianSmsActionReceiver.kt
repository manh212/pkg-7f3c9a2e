package com.google.android.accessibility.talkback.appstore

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.google.android.libraries.accessibility.utils.log.LogUtils

/** Static receiver for SMS send status, scheduled SMS alarms, notification actions, and boot. */
class MeridianSmsActionReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) {
    if (!MeridianSmsIntegration.isAvailable(context)) return
    val code = resultCode
    val pending = goAsync()
    val app = context.applicationContext
    Thread(
      {
        try {
          MeridianSmsIntegration.getHost(app)?.onActionBroadcast(app, intent, code)
        } catch (t: Throwable) {
          LogUtils.e(TAG, t, "Failed to handle meridian_sms action broadcast")
        } finally {
          pending.finish()
        }
      },
      "MeridianSmsAction",
    ).start()
  }

  companion object {
    private const val TAG = "MeridianSmsAction"
  }
}
