package com.google.android.accessibility.talkback.appstore

import android.app.Service
import android.content.Intent
import android.os.IBinder
import com.google.android.libraries.accessibility.utils.log.LogUtils

/** Static RESPOND_VIA_MESSAGE shell service required for Android's default SMS role. */
class MeridianSmsRespondService : Service() {
  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    if (intent == null || !MeridianSmsIntegration.isAvailable(this)) {
      stopSelf(startId)
      return START_NOT_STICKY
    }
    val app = applicationContext
    Thread(
      {
        try {
          MeridianSmsIntegration.getHost(app)?.onRespondViaMessage(app, intent)
        } catch (t: Throwable) {
          LogUtils.e(TAG, t, "Failed to respond via message in meridian_sms plugin")
        } finally {
          stopSelf(startId)
        }
      },
      "MeridianSmsRespond",
    ).start()
    return START_NOT_STICKY
  }

  override fun onBind(intent: Intent?): IBinder? = null

  companion object {
    private const val TAG = "MeridianSmsRespond"
  }
}
