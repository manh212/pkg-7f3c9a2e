package com.google.android.accessibility.talkback.assistantvoice

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.google.android.accessibility.talkback.R

class AssistantVoiceDownloadService : Service() {
  private lateinit var models: AssistantVoiceModels
  private val listener: () -> Unit = { updateNotification() }

  override fun onCreate() {
    super.onCreate()
    models = AssistantVoiceModels.get(this)
    createChannel()
    val state = models.state as? AssistantVoiceModels.State.Downloading
    val started =
      runCatching {
        ServiceCompat.startForeground(
          this,
          NOTIFICATION_ID,
          buildNotification(state?.let { models.percent(it) } ?: 0),
          ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
        )
      }.isSuccess
    if (!started) {
      stopSelf()
      return
    }
    models.addListener(listener)
    updateNotification()
  }

  override fun onTimeout(startId: Int, fgsType: Int) {
    models.cancelDownload()
    stopSelf(startId)
  }

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    if (intent?.action == ACTION_CANCEL) {
      models.cancelDownload()
      AssistantVoicePrefs.setEnabled(this, false)
      stopSelf()
      return START_NOT_STICKY
    }
    updateNotification()
    return START_NOT_STICKY
  }

  override fun onDestroy() {
    models.removeListener(listener)
    super.onDestroy()
  }

  override fun onBind(intent: Intent?): IBinder? = null

  private fun updateNotification() {
    val state = models.state
    if (state is AssistantVoiceModels.State.Downloading) {
      val nm = getSystemService(NotificationManager::class.java)
      nm?.notify(NOTIFICATION_ID, buildNotification(models.percent(state)))
    } else {
      stopSelf()
    }
  }

  private fun buildNotification(percent: Int): Notification {
    val cancelIntent = Intent(this, AssistantVoiceDownloadService::class.java).setAction(ACTION_CANCEL)
    val cancelPending =
      PendingIntent.getService(
        this,
        0,
        cancelIntent,
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
      )
    return NotificationCompat.Builder(this, CHANNEL_ID)
      .setSmallIcon(android.R.drawable.stat_sys_download)
      .setContentTitle(getString(R.string.assistant_voice_setting_title))
      .setContentText(getString(R.string.assistant_voice_downloading_notification, percent))
      .setProgress(100, percent, percent <= 0)
      .setOngoing(true)
      .setOnlyAlertOnce(true)
      .addAction(0, getString(R.string.task_close), cancelPending)
      .build()
  }

  private fun createChannel() {
    val nm = getSystemService(NotificationManager::class.java) ?: return
    if (nm.getNotificationChannel(CHANNEL_ID) == null) {
      val channel =
        NotificationChannel(
          CHANNEL_ID,
          getString(R.string.assistant_voice_setting_title),
          NotificationManager.IMPORTANCE_LOW,
        )
      nm.createNotificationChannel(channel)
    }
  }

  companion object {
    private const val CHANNEL_ID = "meridian_assistant_voice_download"
    private const val NOTIFICATION_ID = 49102
    private const val ACTION_CANCEL = "com.google.android.accessibility.talkback.assistantvoice.CANCEL"

    fun start(context: Context) {
      runCatching {
        ContextCompat.startForegroundService(
          context.applicationContext,
          Intent(context.applicationContext, AssistantVoiceDownloadService::class.java),
        )
      }
    }
  }
}
