package com.google.android.accessibility.talkback.timer

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import com.google.android.accessibility.talkback.R
import java.util.UUID

internal object RingingAlarmUi {
  const val CHANNEL_ID = "countdown_alarm_ringing"
  const val NOTIFICATION_ID = 0x0DA4
  private const val NOTIFICATION_TAG = "countdown_alarm"
  private const val OPEN = "com.meridian.alarm.OPEN"
  private const val CANCEL = "com.meridian.alarm.CANCEL"
  val snoozeMinutes = listOf(5, 10, 15)

  class Presentation(
    val title: String,
    private val onAction: (Int?) -> Unit,
  ) {
    val token: String = UUID.randomUUID().toString()
    val closeListeners = mutableSetOf<() -> Unit>()

    fun act(minutes: Int?) {
      if (current === this && (minutes == null || minutes in snoozeMinutes)) onAction(minutes)
    }
  }

  private var current: Presentation? = null

  fun forActivity(intent: Intent): Presentation? =
    if (intent.action == OPEN) forToken(intent) else null

  fun cancel(intent: Intent) {
    if (intent.action == CANCEL) forToken(intent)?.act(null)
  }

  private fun forToken(intent: Intent): Presentation? =
    current?.takeIf { it.token == intent.data?.lastPathSegment }

  fun show(context: Context, entry: CountdownAlarm.Entry, onAction: (Int?) -> Unit): () -> Unit {
    val presentation = Presentation(AlarmLabels.title(context, entry), onAction)
    current = presentation
    val manager = context.getSystemService(NotificationManager::class.java)
    if (manager != null) {
      runCatching { postNotification(context, manager, presentation) }
    }
    return {
      if (current === presentation) {
        current = null
        runCatching { manager?.cancel(NOTIFICATION_TAG, NOTIFICATION_ID) }
      }
      presentation.closeListeners.toList().forEach { it() }
      presentation.closeListeners.clear()
    }
  }

  private fun postNotification(
    context: Context,
    manager: NotificationManager,
    presentation: Presentation,
  ) {
    val channel = NotificationChannel(
      CHANNEL_ID, context.getString(R.string.countdown_ringing_title),
      NotificationManager.IMPORTANCE_HIGH,
    ).apply {
      setSound(null, null)
      enableVibration(false)
    }
    manager.createNotificationChannel(channel)
    if (!manager.areNotificationsEnabled() ||
      manager.getNotificationChannel(CHANNEL_ID)?.importance == NotificationManager.IMPORTANCE_NONE
    ) return

    val occurrenceUri = Uri.Builder()
      .scheme("meridian-alarm").authority(context.packageName).appendPath(presentation.token).build()
    val openIntent = Intent(context, RingingAlarmActivity::class.java)
      .setAction(OPEN).setData(occurrenceUri)
      .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
    val cancelIntent = Intent(context, RingingAlarmActionReceiver::class.java)
      .setAction(CANCEL).setData(occurrenceUri)
    val open = PendingIntent.getActivity(context, 0, openIntent, PendingIntent.FLAG_IMMUTABLE)
    val cancel = PendingIntent.getBroadcast(context, 0, cancelIntent, PendingIntent.FLAG_IMMUTABLE)
    val notification = Notification.Builder(context, CHANNEL_ID)
      .setSmallIcon(R.drawable.icon)
      .setContentTitle(context.getString(R.string.countdown_ringing_title))
      .setContentText(presentation.title)
      .setCategory(Notification.CATEGORY_ALARM)
      .setContentIntent(open)
      .setFullScreenIntent(open, true)
      .setOngoing(true)
      .setOnlyAlertOnce(true)
      .setAutoCancel(false)
      .addAction(Notification.Action.Builder(
        null, context.getString(R.string.countdown_ringing_cancel), cancel,
      ).build())
      .addAction(Notification.Action.Builder(
        null, context.getString(R.string.countdown_ringing_snooze), open,
      ).build())
      .build()
    manager.notify(NOTIFICATION_TAG, NOTIFICATION_ID, notification)
  }

  fun missingAccess(context: Context): Pair<Int, Intent>? {
    val manager = context.getSystemService(NotificationManager::class.java) ?: return null
    if (!manager.areNotificationsEnabled()) {
      return R.string.countdown_ringing_notification_access to
        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
          .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
    }
    if (manager.getNotificationChannel(CHANNEL_ID)?.importance?.let {
        it < NotificationManager.IMPORTANCE_HIGH
      } == true
    ) {
      return R.string.countdown_ringing_notification_access to
        Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
          .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
          .putExtra(Settings.EXTRA_CHANNEL_ID, CHANNEL_ID)
    }
    if (Build.VERSION.SDK_INT >= 34 && !manager.canUseFullScreenIntent()) {
      return R.string.countdown_ringing_fullscreen_access to
        Intent(
          Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT,
          Uri.fromParts("package", context.packageName, null),
        )
    }
    return null
  }
}

class RingingAlarmActionReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) {
    RingingAlarmUi.cancel(intent)
  }
}
