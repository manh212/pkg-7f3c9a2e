package com.google.android.accessibility.talkback.notifications

import android.app.Notification
import android.app.NotificationManager
import com.google.android.accessibility.talkback.licensing.ForumNotifications
import com.google.android.accessibility.talkback.licensing.InboxPushClient

internal object NotificationListenerPolicy {
  private val OWN_READABLE_CHANNELS =
    setOf(
      InboxPushClient.CHANNEL_ID,
      "meridian_support_updates",
      ForumNotifications.CHANNEL,
      "meridian_role_updates",
    )

  fun isIncomingSms(notification: Notification): Boolean =
    notification.category == Notification.CATEGORY_MESSAGE &&
      (notification.channelId == "tin_moi" || notification.channelId == "tin_moi_am_rieng")

  fun isOwnReadableNotification(notification: Notification): Boolean =
    isIncomingSms(notification) || notification.channelId in OWN_READABLE_CHANNELS

  fun accepts(own: Boolean, notification: Notification, importance: Int): Boolean {
    val flags = notification.flags
    return (!own || isOwnReadableNotification(notification)) &&
      notification.category != Notification.CATEGORY_CALL &&
      notification.category != Notification.CATEGORY_PROGRESS &&
      (notification.extras?.getInt(Notification.EXTRA_PROGRESS_MAX, 0) ?: 0) <= 0 &&
      flags and (Notification.FLAG_ONGOING_EVENT or Notification.FLAG_FOREGROUND_SERVICE) == 0 &&
      flags and Notification.FLAG_GROUP_SUMMARY == 0 &&
      importance >= NotificationManager.IMPORTANCE_LOW
  }

  fun shouldHandle(own: Boolean, seen: Boolean, lockedListener: Boolean): Boolean =
    !seen || (!own && lockedListener)

  fun redact(info: NotificationInfo): NotificationInfo =
    NotificationInfo(info.packageName, info.appName, info.category, postedAtMillis = info.postedAtMillis)

  fun redact(decision: Decision, visibility: Int, label: String): Decision =
    when {
      !decision.read -> Decision(decision.outcome)
      visibility == Notification.VISIBILITY_SECRET -> Decision(Outcome.LOCKED)
      else -> decision.copy(text = label, fullText = label, private = true, rules = emptyList())
    }
}
