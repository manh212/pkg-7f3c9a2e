/* Copyright 2026 Meridian contributors. Licensed under the Apache License, Version 2.0. */
package com.google.android.accessibility.talkback.timer

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Looper
import android.view.KeyEvent
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.FrameLayout
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.notifications.AlarmClockIntents
import com.google.android.accessibility.talkback.timer.CountdownAlarm.Mode
import com.google.android.accessibility.talkback.timer.CountdownAlarm.Request
import com.google.android.accessibility.talkback.timer.CountdownAlarm.Result
import com.google.android.accessibility.utils.SharedPreferencesUtils
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AlarmRecurrenceEngineTest {
  private val context: Context = RuntimeEnvironment.getApplication()
  private val prefs = SharedPreferencesUtils.getSharedPreferences(context)
  private val manager = context.getSystemService(AlarmManager::class.java)
  private val notifications = context.getSystemService(NotificationManager::class.java)
  private var sounds = 0
  private val said = mutableListOf<String>()
  private val engine = CountdownAlarmEngine(context, { text, _ -> said += text.toString() }) { sounds++ }

  private data class PresentedAlarm(
    val entry: CountdownAlarm.Entry,
    val action: (Int?) -> Unit,
    var closed: Boolean = false,
  )

  private fun recordDialogs(): MutableList<PresentedAlarm> {
    val views = mutableListOf<PresentedAlarm>()
    engine.showAlarmActions = { _, entry, select ->
      val presented = PresentedAlarm(entry, select)
      views.add(presented)
      val close: () -> Unit = { presented.closed = true }
      close
    }
    return views
  }

  private val countdown =
    Request("Tea", Mode.COUNTDOWN, durationMillis = 600_000L, ringCount = 2, intervalMinutes = 5)

  @Before fun setup() {
    prefs.edit().clear().commit()
    ShadowAlarmManager.setCanScheduleExactAlarms(true)
    shadowOf(notifications).setNotificationsEnabled(true)
    engine.start()
  }

  @After fun stop() {
    engine.stop()
    prefs.edit().clear().commit()
    ShadowAlarmManager.setCanScheduleExactAlarms(false)
  }

  private fun tick() {
    context.sendBroadcast(
      Intent(AlarmClockIntents.action(context, AlarmClockIntents.ACTION_COUNTDOWN_ALARM))
        .setPackage(context.packageName))
    shadowOf(Looper.getMainLooper()).idle()
  }

  private fun dueNow(id: Long = CountdownAlarm.alarms(context).single().id) {
    val entries = CountdownAlarm.alarms(context)
    CountdownAlarm.save(context, entries.map {
      if (it.id == id) it.copy(deadlineMillis = System.currentTimeMillis() - 1) else it
    })
    tick()
  }

  private fun addOne(
    name: String,
    loop: Boolean = false,
    mode: Mode = Mode.ONCE,
    ascendingVolume: Boolean = false,
  ): Long {
    assertEquals(Result.EXACT, engine.add(Request(
      name, mode, hour = 8, durationMillis = 60_000L, ringCount = 1, ringUntilStopped = loop,
      ascendingVolume = ascendingVolume,
    )))
    return CountdownAlarm.alarms(context).single { it.name == name }.id
  }

  private fun ringingNotification(): Notification =
    notifications.activeNotifications.single { it.id == RingingAlarmUi.NOTIFICATION_ID }.notification

  private fun openAlarm(intent: PendingIntent) =
    Robolectric.buildActivity(RingingAlarmActivity::class.java, shadowOf(intent).savedIntent)
      .also { it.get().setTheme(R.style.TalkBackSettings) }
      .setup()

  private fun RingingAlarmActivity.actionButton(index: Int): Button {
    val content = findViewById<FrameLayout>(android.R.id.content)
    val scroller = content.getChildAt(0) as ScrollView
    val column = scroller.getChildAt(0) as LinearLayout
    return column.getChildAt(index + 1) as Button
  }

  @Test fun finishedOneTimeAlarm_snoozesFromFullScreenAndRingsOnceForEachPreset() {
    for ((row, minutes) in listOf(5, 10, 15).withIndex()) {
      val start = sounds
      val original = addOne("One time")
      dueNow(original)
      assertEquals(start + 1, sounds)
      assertTrue(CountdownAlarm.alarms(context).isEmpty())
      val notification = ringingNotification()
      assertEquals(Notification.CATEGORY_ALARM, notification.category)
      assertEquals(notification.contentIntent, notification.fullScreenIntent)
      assertEquals(notification.contentIntent, notification.actions[1].actionIntent)
      assertEquals("Hủy", notification.actions[0].title.toString())
      assertEquals("Báo lại", notification.actions[1].title.toString())
      assertEquals(NotificationManager.IMPORTANCE_HIGH,
        notifications.getNotificationChannel(notification.channelId).importance)
      assertNull(notifications.getNotificationChannel(notification.channelId).sound)
      val screen = openAlarm(notification.fullScreenIntent)
      assertEquals("Hủy", screen.get().actionButton(0).text.toString())
      val action = screen.get().actionButton(row + 1)
      assertEquals("Báo lại $minutes phút", action.text.toString())
      val before = System.currentTimeMillis()
      action.performClick()
      assertTrue(screen.get().isFinishing)
      screen.destroy()
      assertTrue(notifications.activeNotifications.isEmpty())
      val followUp = CountdownAlarm.alarms(context).single()
      assertEquals("One time", followUp.name)
      assertNotEquals(original, followUp.id)
      assertTrue(followUp.deadlineMillis in
        (before + minutes * 60_000L)..(System.currentTimeMillis() + minutes * 60_000L))
      assertEquals(followUp.deadlineMillis, manager.nextAlarmClock!!.triggerTime)
      tick()
      assertEquals(start + 1, sounds)
      dueNow(followUp.id)
      tick()
      assertEquals(start + 2, sounds)
      assertTrue(CountdownAlarm.alarms(context).isEmpty())
      assertNull(manager.nextAlarmClock)
      val followUpScreen = openAlarm(ringingNotification().contentIntent)
      followUpScreen.get().actionButton(0).performClick()
      assertTrue(followUpScreen.get().isFinishing)
      followUpScreen.destroy()
    }
  }

  @Test fun volumeUpSnoozesAfterLastVolumeBurstAndBackStopsTheDisplayedAlarm() {
    dueNow(addOne("Volume", ascendingVolume = true))
    assertEquals(1, sounds)
    val first = openAlarm(ringingNotification().contentIntent)
    first.get().dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_VOLUME_UP))
    assertTrue(first.get().isFinishing)
    first.destroy()
    val snoozed = CountdownAlarm.alarms(context).single()
    assertEquals(300_000L, snoozed.durationMillis)
    assertTrue(snoozed.ascendingVolume)
    dueNow(snoozed.id)
    val second = openAlarm(ringingNotification().contentIntent)
    second.get().onBackPressedDispatcher.onBackPressed()
    assertTrue(second.get().isFinishing)
    second.destroy()
    assertTrue(CountdownAlarm.alarms(context).isEmpty())
  }

  @Test fun notificationCancelIsBoundToTheOccurrenceAndPreservesTheNextDailyAlarm() {
    dueNow(addOne("First"))
    val staleNotification = ringingNotification()
    val daily = addOne("Daily", mode = Mode.DAILY)
    dueNow(daily)
    val next = CountdownAlarm.alarms(context).single()
    val notification = ringingNotification()
    assertNotEquals(staleNotification.contentIntent, notification.contentIntent)
    staleNotification.actions[0].actionIntent.send()
    shadowOf(Looper.getMainLooper()).idle()
    assertEquals(notification.contentIntent, ringingNotification().contentIntent)
    val staleScreen = openAlarm(staleNotification.contentIntent)
    assertTrue(staleScreen.get().isFinishing)
    staleScreen.destroy()
    val currentScreen = openAlarm(notification.contentIntent)
    notification.actions[0].actionIntent.send()
    shadowOf(Looper.getMainLooper()).idle()
    assertTrue(currentScreen.get().isFinishing)
    currentScreen.destroy()
    assertEquals(next, CountdownAlarm.alarms(context).single())
  }

  @Test fun blockingNotificationsDoesNotSilenceTheAlarm() {
    shadowOf(notifications).setNotificationsEnabled(false)
    dueNow(addOne("Blocked"))
    assertEquals(1, sounds)
    assertTrue(notifications.activeNotifications.isEmpty())
    assertEquals(R.string.countdown_ringing_notification_access,
      RingingAlarmUi.missingAccess(context)?.first)
  }

  @Test fun oneShotDoesNotStopOlderLoop_staleAndRepeatedActionsAreIgnored() {
    val views = recordDialogs()
    dueNow(addOne("A", loop = true))
    val a = views.single()
    dueNow(addOne("B"))
    val b = views.last()
    assertEquals("B", b.entry.name)
    assertTrue(a.closed)
    a.action(null)
    assertFalse(b.closed)
    b.action(10)
    val resumed = views.last()
    assertEquals("A", resumed.entry.name)
    assertTrue(resumed !== a)
    a.action(null)
    b.action(10)
    assertEquals("B", CountdownAlarm.alarms(context).single().name)
    assertFalse(resumed.closed)
    val before = sounds
    shadowOf(Looper.getMainLooper()).idleFor(4, TimeUnit.SECONDS)
    assertEquals(before + 1, sounds)
    resumed.action(null)
    shadowOf(Looper.getMainLooper()).idleFor(8, TimeUnit.SECONDS)
    assertEquals(before + 1, sounds)
    assertTrue(resumed.closed)
  }

  @Test fun cancellationEditAndServiceStopInvalidateActionsWithoutLosingTheNewSchedule() {
    val views = recordDialogs()
    val dailyId = addOne("Daily", mode = Mode.DAILY)
    dueNow(dailyId)
    val beforeEdit = views.last()
    val daily = CountdownAlarm.alarms(context).single()
    assertEquals(Result.EXACT, engine.update(dailyId, daily.request().copy(hour = 9)))
    assertTrue(beforeEdit.closed)
    beforeEdit.action(5)
    assertEquals(9, CountdownAlarm.alarms(context).single().hour)
    dueNow(dailyId)
    val beforeCancel = views.last()
    beforeEdit.action(null)
    assertFalse(beforeCancel.closed)
    engine.cancel(dailyId)
    beforeCancel.action(10)
    assertTrue(beforeCancel.closed)
    assertTrue(CountdownAlarm.alarms(context).isEmpty())
    dueNow(addOne("Last"))
    val beforeStop = views.last()
    engine.stop()
    engine.start()
    beforeStop.action(15)
    assertTrue(beforeStop.closed)
    assertTrue(CountdownAlarm.alarms(context).isEmpty())
  }

  @Test fun snoozeOfRecurringAlarmPreservesNextScheduledDateAndDoesNotClaimSuccessWithoutPermission() {
    val views = recordDialogs()
    val id = addOne("Daily", mode = Mode.DAILY)
    dueNow(id)
    val current = views.single()
    val nextDate = CountdownAlarm.alarms(context).single()
    ShadowAlarmManager.setCanScheduleExactAlarms(false)
    current.action(5)
    assertFalse(current.closed)
    assertEquals(listOf(nextDate), CountdownAlarm.alarms(context))
    assertTrue(said.last().startsWith("Chưa thể báo lại"))
    ShadowAlarmManager.setCanScheduleExactAlarms(true)
    current.action(5)
    assertTrue(current.closed)
    assertEquals(nextDate, CountdownAlarm.alarms(context).single { it.id == id })
    val snoozed = CountdownAlarm.alarms(context).single { it.id != id }
    assertEquals(minOf(snoozed.deadlineMillis, nextDate.deadlineMillis), manager.nextAlarmClock!!.triggerTime)
  }

  @Test fun deniedInvalidAndDetachedNeverCreateAnAlarm() {
    assertEquals(Result.INVALID, engine.add(countdown.copy(ringCount = 11)))
    ShadowAlarmManager.setCanScheduleExactAlarms(false)
    assertEquals(Result.EXACT_PERMISSION_REQUIRED, engine.add(countdown.copy(mode = Mode.DAILY)))
    assertEquals(Result.EXACT_PERMISSION_REQUIRED, engine.add(countdown))
    assertTrue(CountdownAlarm.alarms(context).isEmpty())
    assertNull(manager.nextAlarmClock)
    engine.stop()
    assertEquals(Result.UNAVAILABLE, engine.add(countdown))
  }

  @Test fun deniedNewRequestKeepsPriorAlarmAndRegrantRestoresItsDeadline() {
    assertEquals(Result.EXACT, engine.add(countdown))
    val entry = CountdownAlarm.alarms(context).single()
    engine.stop()
    ShadowAlarmManager.setCanScheduleExactAlarms(false)
    engine.start()
    assertNull(manager.nextAlarmClock)
    assertEquals(Result.EXACT_PERMISSION_REQUIRED, engine.add(countdown.copy(name = "Denied")))
    assertEquals(listOf(entry), CountdownAlarm.alarms(context))
    ShadowAlarmManager.setCanScheduleExactAlarms(true)
    context.sendBroadcast(Intent(AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED)
      .setPackage(context.packageName))
    shadowOf(Looper.getMainLooper()).idle()
    assertEquals(entry.deadlineMillis, manager.nextAlarmClock!!.triggerTime)
  }

  @Test fun legacyJsonSurvivesNewAlarmAndNewAlarmKeepsItsOwnCount() {
    val deadline = System.currentTimeMillis() + 3_600_000L
    prefs.edit().putString(CountdownAlarm.KEY_REPEATS, "4")
      .putString(CountdownAlarm.KEY_ALARMS,
        """[{"id":10,"name":"Legacy","duration":3600000,"deadline":$deadline}]""").commit()
    assertEquals(Result.EXACT, engine.add(countdown))
    val (new, old) = CountdownAlarm.alarms(context)
    assertEquals(2, new.ringCount)
    assertEquals(5, new.intervalMinutes)
    assertEquals(4, old.ringCount)
    assertTrue(old.legacy)
    assertEquals(deadline, old.deadlineMillis)
    assertEquals(new.deadlineMillis, manager.nextAlarmClock!!.triggerTime)
    engine.cancel(new.id)
    assertEquals(listOf(old), CountdownAlarm.alarms(context))
    assertEquals(deadline, manager.nextAlarmClock!!.triggerTime)
  }

  @Test fun minuteGapSurvivesReconnectAndCanBeCancelledBetweenRings() {
    assertEquals(Result.EXACT, engine.add(countdown))
    val before = System.currentTimeMillis()
    dueNow()
    assertEquals(1, sounds)
    val pending = CountdownAlarm.alarms(context).single()
    assertEquals(1, pending.remainingRings)
    assertTrue(pending.deadlineMillis in (before + 300_000L)..(System.currentTimeMillis() + 300_000L))
    assertEquals(pending.deadlineMillis, manager.nextAlarmClock!!.triggerTime)
    engine.stop()
    assertNull(manager.nextAlarmClock)
    engine.start()
    assertEquals(pending.deadlineMillis, manager.nextAlarmClock!!.triggerTime)
    tick()
    assertEquals(1, sounds)
    engine.cancel(pending.id)
    tick()
    assertEquals(1, sounds)
    assertTrue(CountdownAlarm.alarms(context).isEmpty())
    assertNull(manager.nextAlarmClock)
  }

  @Test fun twoRingsStopAndOneRingDoesNotArmAGap() {
    engine.add(countdown)
    dueNow()
    dueNow()
    assertEquals(2, sounds)
    assertTrue(CountdownAlarm.alarms(context).isEmpty())
    assertNull(manager.nextAlarmClock)
    engine.add(countdown.copy(ringCount = 1))
    dueNow()
    assertEquals(3, sounds)
    assertNull(manager.nextAlarmClock)
  }

  @Test fun calendarMaskSurvivesReloadAndLateSlotSkipsToTheFuture() {
    val request = Request("School", Mode.CUSTOM, hour = 7, minute = 45,
      daysMask = 0b0011111, ringCount = 10, intervalMinutes = 120)
    assertEquals(Result.EXACT, engine.add(request))
    val entry = CountdownAlarm.alarms(context).single()
    assertEquals(request, entry.request())
    engine.stop()
    CountdownAlarm.save(context, listOf(entry.copy(deadlineMillis = System.currentTimeMillis() - 86_400_000L)))
    engine.start()
    assertEquals(0, sounds)
    val next = CountdownAlarm.alarms(context).single()
    assertEquals(request, next.request())
    assertTrue(next.deadlineMillis > System.currentTimeMillis())
    assertEquals(next.deadlineMillis, manager.nextAlarmClock!!.triggerTime)
    engine.cancel(next.id)
    assertNull(manager.nextAlarmClock)
  }
}
