package com.google.android.accessibility.talkback.appstore

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import org.robolectric.RuntimeEnvironment
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LauncherBadgeReceiverTest {
  private fun badge(count: Int) = Intent("android.intent.action.BADGE_COUNT_UPDATE")
    .putExtra("badge_count_package_name", "org.telegram.messenger").putExtra("badge_count", count)

  @Test fun zeroIsAnUpdateAndInvalidInputsAreRejected() {
    assertEquals("org.telegram.messenger" to 0, LauncherBadgeReceiver.parse(badge(0)))
    assertEquals("org.telegram.messenger" to 2, LauncherBadgeReceiver.parse(badge(2)))
    assertNull(LauncherBadgeReceiver.parse(badge(-1)))
    assertNull(LauncherBadgeReceiver.parse(badge(1000000)))
    assertNull(LauncherBadgeReceiver.parse(badge(2).setAction("other")))
    assertNull(LauncherBadgeReceiver.parse(badge(2).putExtra("badge_count_package_name", "")))
  }

  @Test fun knownProtocolsPreserveTheirCounts() {
    val variants = listOf(
      Intent("launcher.action.CHANGE_APPLICATION_NOTIFICATION_NUM").putExtra("packageName", "org.telegram.messenger").putExtra("notificationNum", 3),
      Intent("com.oppo.unsettledevent").putExtra("pakeageName", "org.telegram.messenger").putExtra("number", 3),
      Intent("com.sonyericsson.home.action.UPDATE_BADGE").putExtra("com.sonyericsson.home.intent.extra.badge.PACKAGE_NAME", "org.telegram.messenger").putExtra("com.sonyericsson.home.intent.extra.badge.MESSAGE", "3"),
      Intent("com.htc.launcher.action.SET_NOTIFICATION").putExtra("com.htc.launcher.extra.COMPONENT", "org.telegram.messenger/Main").putExtra("com.htc.launcher.extra.COUNT", 3),
      Intent("com.htc.launcher.action.UPDATE_SHORTCUT").putExtra("packagename", "org.telegram.messenger").putExtra("count", 3),
      Intent("com.anddoes.launcher.COUNTER_CHANGED").putExtra("package", "org.telegram.messenger").putExtra("count", 3))
    variants.forEach { assertEquals("org.telegram.messenger" to 3, LauncherBadgeReceiver.parse(it)) }
  }

  @Test fun zeroSurvivesStorageWhileExpiredAndUnknownPackagesDoNot() {
    val context = RuntimeEnvironment.getApplication()
    context.getSharedPreferences("launcher_badge_state", Context.MODE_PRIVATE).edit().clear().commit()
    val receiver = LauncherBadgeReceiver()
    receiver.onReceive(context, badge(3))
    assertFalse(LauncherBadgeReceiver.snapshot(context).getBundle("launcher_badge_counts")!!.containsKey("org.telegram.messenger"))
    shadowOf(context.packageManager).installPackage(PackageInfo().apply {
      packageName = "org.telegram.messenger"
      applicationInfo = ApplicationInfo().apply { packageName = "org.telegram.messenger" }
    })
    receiver.onReceive(context, badge(3))
    receiver.onReceive(context, badge(0))
    val snapshot = LauncherBadgeReceiver.snapshot(context)
    assertTrue(snapshot.getBundle("launcher_badge_counts")!!.containsKey("org.telegram.messenger"))
    assertEquals(0, snapshot.getBundle("launcher_badge_counts")!!.getInt("org.telegram.messenger"))
    val time = snapshot.getBundle("launcher_badge_times")!!.getLong("org.telegram.messenger")
    assertFalse(LauncherBadgeReceiver.snapshot(context, time + 900001).getBundle("launcher_badge_counts")!!.containsKey("org.telegram.messenger"))
  }

  @Test fun notificationChangedRecordsTimestampInSnapshot() {
    val context = RuntimeEnvironment.getApplication()
    context.getSharedPreferences("launcher_badge_state", Context.MODE_PRIVATE).edit().clear().commit()
    LauncherBadgeReceiver.notificationChanged(context, "org.telegram.messenger")
    val noticeTimes = LauncherBadgeReceiver.snapshot(context).getBundle("launcher_notification_times")!!
    assertTrue(noticeTimes.containsKey("org.telegram.messenger"))
    assertTrue(noticeTimes.getLong("org.telegram.messenger") > 0L)
  }

  @Test fun notifyLauncherSendsPackageScopedUnreadBroadcast() {
    val context = RuntimeEnvironment.getApplication()
    shadowOf(context).clearBroadcastIntents()
    LauncherBadgeReceiver.notifyLauncher(context)
    val broadcasts = shadowOf(context).broadcastIntents
    assertEquals(1, broadcasts.size)
    assertEquals("io.github.aaron_gh.meridian.LAUNCHER_UNREAD_CHANGED", broadcasts[0].action)
    assertEquals(context.packageName, broadcasts[0].`package`)
  }
}
