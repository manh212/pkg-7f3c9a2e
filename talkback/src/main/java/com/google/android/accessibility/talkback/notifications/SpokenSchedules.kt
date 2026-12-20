/*
 * Copyright 2026 Meridian contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License"); you may not
 * use this file except in compliance with the License. You may obtain a copy of
 * the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS, WITHOUT
 * WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied. See the
 * License for the specific language governing permissions and limitations under
 * the License.
 */

package com.google.android.accessibility.talkback.notifications

import android.app.AlarmManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.os.Build
import android.app.KeyguardManager
import android.app.NotificationManager
import android.media.AudioManager
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.os.Vibrator
import android.text.format.DateFormat
import androidx.annotation.MainThread
import androidx.core.content.ContextCompat
import androidx.core.os.UserManagerCompat
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.utils.DateTimeUtils
import com.google.android.accessibility.talkback.compositor.rule.EventTypeNotificationStateChangedFeedbackRule
import com.google.android.accessibility.talkback.notificationlist.NotificationListService
import com.google.android.accessibility.utils.SharedPreferencesUtils
import com.google.android.accessibility.utils.output.VibrationIntensity
import com.google.android.libraries.accessibility.utils.log.LogUtils
import java.util.Calendar
import java.util.Date
import java.util.TimeZone

/**
 * Speech at set times: the time, every so often, and a summary of the notifications once a day.
 * The alarms are set again after each one and when the settings change. A day's summary whose alarm is
 * lost — Meridian restarting across it, for one — is read when the engine next runs that day,
 * once, instead of being dropped.
 */
class SpokenSchedules(
  private val context: Context,
  private val clockSound: () -> Unit = {},
  private val isUserUnlocked: () -> Boolean = { UserManagerCompat.isUserUnlocked(context) },
  private val clockNow: () -> Long = System::currentTimeMillis,
  /** Says a text, interrupting what notifications are saying when the second value is true. */
  private val say: (CharSequence, Boolean) -> Unit,
) {
  private val alarms = context.getSystemService(AlarmManager::class.java)
  private val prefs = SharedPreferencesUtils.getSharedPreferences(context)
  private val clockWakeLock =
    context.getSystemService(PowerManager::class.java)
      ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Meridian:SpokenClock")
      ?.apply { setReferenceCounted(false) }

  /** Receives a clock or summary time when its alarm clock fires, and runs it. */
  private val alarmReceiver =
    object : BroadcastReceiver() {
      override fun onReceive(receiverContext: Context, intent: Intent) {
        if (!started) return
        when (intent.action) {
          AlarmClockIntents.action(context, AlarmClockIntents.ACTION_SPOKEN_CLOCK) -> {
            clockWakeLock?.acquire(CLOCK_WAKE_MS)
            onClock()
          }
          Intent.ACTION_TIME_CHANGED, Intent.ACTION_TIMEZONE_CHANGED,
          AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED -> schedule()
          AlarmClockIntents.action(context, AlarmClockIntents.ACTION_SPOKEN_SUMMARY) -> onSummary()
        }
      }
    }
  private var started = false
  private var lastClockAt = 0L

  private val settingsListener =
    SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
      if (key == null || key.startsWith(CLOCK_PREFIX) || key.startsWith(SUMMARY_PREFIX)) schedule()
    }

  @MainThread
  fun start() {
    if (started) return
    started = true
    ContextCompat.registerReceiver(
      context,
      alarmReceiver,
      IntentFilter().apply {
        addAction(AlarmClockIntents.action(context, AlarmClockIntents.ACTION_SPOKEN_CLOCK))
        addAction(AlarmClockIntents.action(context, AlarmClockIntents.ACTION_SPOKEN_SUMMARY))
        addAction(Intent.ACTION_TIME_CHANGED)
        addAction(Intent.ACTION_TIMEZONE_CHANGED)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
          addAction(AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED)
        }
      },
      ContextCompat.RECEIVER_NOT_EXPORTED,
    )
    prefs.registerOnSharedPreferenceChangeListener(settingsListener)
    schedule()
    catchUpSummary()
  }

  @MainThread
  fun stop() {
    if (!started) return
    started = false
    prefs.unregisterOnSharedPreferenceChangeListener(settingsListener)
    runCatching { context.unregisterReceiver(alarmReceiver) }
    clockWakeLock?.takeIf { it.isHeld }?.release()
    alarms?.let {
      cancelAlarm(it, AlarmClockIntents.ACTION_SPOKEN_CLOCK)
      cancelAlarm(it, AlarmClockIntents.ACTION_SPOKEN_SUMMARY)
    }
  }

  private fun schedule() {
    val alarms = alarms ?: return
    cancelAlarm(alarms, AlarmClockIntents.ACTION_SPOKEN_CLOCK)
    cancelAlarm(alarms, AlarmClockIntents.ACTION_SPOKEN_SUMMARY)
    val now = System.currentTimeMillis()
    if (clockEnabled(prefs)) {
      nextClockTime(now, selectedHours(prefs), intervalMinutes = clockIntervalMinutes(prefs))?.let {
        set(alarms, it, AlarmClockIntents.ACTION_SPOKEN_CLOCK)
      }
    }
    if (prefs.getBoolean(KEY_SUMMARY_DAILY, false) && isUserUnlocked()) {
      val minutes = NotificationSettings.int(prefs, KEY_SUMMARY_TIME, 8 * 60)
      set(alarms, nextDailyTime(now, minutes), AlarmClockIntents.ACTION_SPOKEN_SUMMARY)
    }
  }

  private fun set(alarms: AlarmManager, at: Long, actionSuffix: String) {
    val pending = AlarmClockIntents.alarm(context, actionSuffix)
    // Android 12+ also requires special access for setAlarmClock(), not just setExact().
    // Permission requests belong in the settings screens; never open settings from a timer.
    val exactAllowed =
      Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarms.canScheduleExactAlarms()
    if (exactAllowed) {
      try {
        alarms.setAlarmClock(
          AlarmManager.AlarmClockInfo(at, AlarmClockIntents.showSettings(context)),
          pending,
        )
        return
      } catch (_: SecurityException) {
        // Access may have changed; try the other exact alarm API, then degrade gracefully.
      }
      try {
        alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pending)
        return
      } catch (_: SecurityException) {
        // Exact access was revoked: use the inexact fallback without a permission prompt.
      }
    }
    // Inexact while-idle alarms can be delayed by the system.
    alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pending)
  }

  private fun cancelAlarm(alarms: AlarmManager, actionSuffix: String) {
    alarms.cancel(AlarmClockIntents.alarm(context, actionSuffix))
  }

  private fun onClock() {
    val now = clockNow()
    schedule()
    if (MINUTE_MS - Math.floorMod(now, MINUTE_MS) < EARLY_CLOCK_MS) return
    catchUpSummary()
    if (!clockEnabled(prefs)) return
    val cal = Calendar.getInstance().apply { timeInMillis = now }
    val hour = cal.get(Calendar.HOUR_OF_DAY)
    val minute = cal.get(Calendar.MINUTE)
    if (hour !in selectedHours(prefs)) return
    val dayIndex = (cal.get(Calendar.DAY_OF_WEEK) + 5) % 7 // Mon=0..Sun=6
    if ((clockDaysMask(prefs) and (1 shl dayIndex)) == 0) return
    if (shouldAutoSilence(context, prefs)) return
    val elapsed = SystemClock.elapsedRealtime()
    if (lastClockAt != 0L && elapsed - lastClockAt < MIN_CLOCK_GAP_MS) return
    lastClockAt = elapsed
    val text = clockText(context, prefs.getString(KEY_CLOCK_FORMAT, null).orEmpty())
    if (text.isNotBlank()) {
      val onHour = minute == 0
      val distinct = prefs.getBoolean(KEY_CLOCK_HOUR_DISTINCT, true)
      if (prefs.getBoolean(KEY_CLOCK_SOUND, true)) {
        clockSound()
        if (onHour && distinct) Handler(Looper.getMainLooper()).postDelayed({ clockSound() }, 260L)
      }
      if (prefs.getBoolean(KEY_CLOCK_VIBRATION, false)) {
        vibrateClock(if (onHour && distinct) 2 else 1)
      }
    }
    speak(text)
  }

  /** One pulse at the strength the vibration settings choose, with a clock announcement. */
  private fun vibrateClock(pulses: Int = 1) {
    val vibrator = context.getSystemService(Vibrator::class.java) ?: return
    if (!vibrator.hasVibrator()) return
    val strength =
      prefs.getInt(
        context.getString(R.string.pref_vibration_strength_key),
        context.resources.getInteger(R.integer.pref_vibration_strength_default),
      ).coerceIn(0, 100)
    if (strength == 0) return
    val timings = if (pulses >= 2) longArrayOf(0L, 140L, 80L, 140L) else longArrayOf(0L, 140L)
    val effect = VibrationIntensity.createWaveform(vibrator, timings, strength / 100f)
    runCatching { vibrator.vibrate(effect) }
  }

  private fun onSummary() {
    prefs.edit().putInt(KEY_SUMMARY_LAST_DAY, todayKey()).apply()
    schedule()
    readSummary(context, say)
  }

  /**
   * Reads today's summary when its time has passed and it has not been read today: its alarm
   * was lost, and waiting for tomorrow would drop the day altogether.
   */
  private fun catchUpSummary() {
    if (!isUserUnlocked()) return
    if (!prefs.getBoolean(KEY_SUMMARY_DAILY, false)) return
    if (prefs.getInt(KEY_SUMMARY_LAST_DAY, 0) == todayKey()) return
    val minutes = NotificationSettings.int(prefs, KEY_SUMMARY_TIME, 8 * 60)
    val calendar =
      Calendar.getInstance().apply {
        set(Calendar.HOUR_OF_DAY, minutes / 60)
        set(Calendar.MINUTE, minutes % 60)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
      }
    if (calendar.timeInMillis <= System.currentTimeMillis()) onSummary()
  }

  /** The day now, as a number that changes at midnight: year, month and day in one. */
  private fun todayKey(): Int {
    val calendar = Calendar.getInstance()
    return calendar.get(Calendar.YEAR) * 10_000 +
      (calendar.get(Calendar.MONTH) + 1) * 100 +
      calendar.get(Calendar.DAY_OF_MONTH)
  }

  private fun speak(text: CharSequence) {
    if (text.isNotBlank()) say(text, false)
  }

  companion object {
    private const val CLOCK_WAKE_MS = 15_000L
    private const val TAG = "SpokenSchedules"
    private const val MINUTE_MS = 60_000L
    private const val MINUTES_PER_DAY = 24 * 60
    private const val EARLY_CLOCK_MS = 2_000L
    private const val MIN_CLOCK_GAP_MS = 60_000L
    private const val KEEP_FOR_SUMMARY_MS = 60_000L
    private const val RETRY_MS = 1_500L
    private const val MS_PER_CHAR = 70L
    private const val CLOCK_PREFIX = "pref_notification_clock"
    private const val SUMMARY_PREFIX = "pref_notification_summary"
    /** Runs the summary's later lines, so that stopping notification speech drops them. */
    private val summaryHandler = Handler(Looper.getMainLooper())
    const val KEY_CLOCK_INTERVAL = "pref_notification_clock_interval"
    const val KEY_CLOCK_HOURS = "pref_notification_clock_hours"
    const val KEY_CLOCK_FORMAT = "pref_notification_clock_format"
    const val KEY_CLOCK_ENABLED = "pref_notification_clock_enabled"
    const val KEY_CLOCK_SOUND = "pref_notification_clock_sound"
    const val KEY_CLOCK_VIBRATION = "pref_notification_clock_vibration"
    const val KEY_CLOCK_DAYS_MASK = "pref_notification_clock_days_mask"
    const val KEY_CLOCK_SKIP_DND = "pref_notification_clock_skip_dnd"
    const val KEY_CLOCK_SKIP_CALL = "pref_notification_clock_skip_call"
    const val KEY_CLOCK_SKIP_FACE_DOWN = "pref_notification_clock_skip_face_down"
    const val KEY_CLOCK_HOUR_DISTINCT = "pref_notification_clock_hour_distinct"
    const val ALL_DAYS_MASK = 127

    fun clockDaysMask(prefs: SharedPreferences): Int =
      prefs.getInt(KEY_CLOCK_DAYS_MASK, ALL_DAYS_MASK)

    fun shouldAutoSilence(context: Context, prefs: SharedPreferences): Boolean {
      if (prefs.getBoolean(KEY_CLOCK_SKIP_DND, true)) {
        val nm = context.getSystemService(NotificationManager::class.java)
        val filter = nm?.currentInterruptionFilter ?: NotificationManager.INTERRUPTION_FILTER_ALL
        if (filter != NotificationManager.INTERRUPTION_FILTER_ALL) return true
      }
      if (prefs.getBoolean(KEY_CLOCK_SKIP_CALL, true)) {
        val am = context.getSystemService(AudioManager::class.java)
        val mode = am?.mode ?: AudioManager.MODE_NORMAL
        if (mode == AudioManager.MODE_IN_CALL || mode == AudioManager.MODE_IN_COMMUNICATION ||
          mode == AudioManager.MODE_RINGTONE) return true
      }
      if (prefs.getBoolean(KEY_CLOCK_SKIP_FACE_DOWN, false)) {
        val km = context.getSystemService(KeyguardManager::class.java)
        if (km?.isKeyguardLocked == true) return true
      }
      return false
    }
    val ALL_CLOCK_HOURS: Set<Int> = (0..23).toSet()
    val CLOCK_INTERVAL_MINUTES = listOf(5, 10, 15, 20, 25, 30, 45, 60)

    fun selectedHours(prefs: SharedPreferences): Set<Int> {
      if (!prefs.contains(KEY_CLOCK_HOURS)) {
        return if (NotificationSettings.int(prefs, KEY_CLOCK_INTERVAL, 0) > 0) ALL_CLOCK_HOURS
        else emptySet()
      }
      return prefs.getStringSet(KEY_CLOCK_HOURS, emptySet()).orEmpty()
        .mapNotNull { it.toIntOrNull()?.takeIf { hour -> hour in 0..23 } }
        .toSet()
    }

    /**
     * Whether the speaking clock is on. Before the switch existed, the clock was on exactly
     * when hours were in effect, and an upgrade keeps that state until the switch is touched.
     */
    fun clockEnabled(prefs: SharedPreferences): Boolean =
      if (prefs.contains(KEY_CLOCK_ENABLED)) prefs.getBoolean(KEY_CLOCK_ENABLED, false)
      else selectedHours(prefs).isNotEmpty()

    /**
     * How often within a chosen hour the clock speaks. Sixty is the on-the-hour behaviour
     * every existing setting had, and any older value outside the choices means that too.
     */
    fun clockIntervalMinutes(prefs: SharedPreferences): Int {
      val saved = NotificationSettings.int(prefs, KEY_CLOCK_INTERVAL, 0)
      return if (saved in CLOCK_INTERVAL_MINUTES) saved else 60
    }
    const val KEY_SUMMARY_DAILY = "pref_notification_summary_daily"
    const val KEY_SUMMARY_LAST_DAY = "pref_notification_summary_last_day"
    const val KEY_SUMMARY_TIME = "pref_notification_summary_time"
    const val KEY_SUMMARY_NEWEST_FIRST = "pref_notification_summary_newest_first"
    const val KEY_SUMMARY_NAME = "pref_notification_summary_name"
    const val KEY_SUMMARY_GAP = "pref_notification_summary_gap"

    fun nextClockTime(
      now: Long,
      hours: Set<Int>,
      zone: TimeZone = TimeZone.getDefault(),
      intervalMinutes: Int = 60,
    ): Long? {
      if (hours.isEmpty()) return null
      val interval = if (intervalMinutes in CLOCK_INTERVAL_MINUTES) intervalMinutes else 60
      var at = Math.floorDiv(now, MINUTE_MS) * MINUTE_MS + MINUTE_MS
      repeat(2 * MINUTES_PER_DAY + 120) {
        val minuteOfDay =
          Math.floorMod(Math.floorDiv(at + zone.getOffset(at), MINUTE_MS), MINUTES_PER_DAY.toLong()).toInt()
        if ((minuteOfDay % 60) % interval == 0 && minuteOfDay / 60 in hours) return at
        at += MINUTE_MS
      }
      return null
    }

    /** The next time it is [minuteOfDay] minutes past midnight, after [now]. */
    fun nextDailyTime(now: Long, minuteOfDay: Int): Long {
      val calendar = Calendar.getInstance().apply {
        timeInMillis = now
        set(Calendar.HOUR_OF_DAY, minuteOfDay / 60)
        set(Calendar.MINUTE, minuteOfDay % 60)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
      }
      if (calendar.timeInMillis <= now) calendar.add(Calendar.DAY_OF_YEAR, 1)
      return calendar.timeInMillis
    }

    /** The time as [format] says, with {time}, {date} and {battery} filled in. */
    fun clockText(context: Context, format: String): String {
      val now = Date()
      val battery = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
      val level = battery?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
      val scale = battery?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
      val percent = if (level >= 0 && scale > 0) (level * 100 / scale).toString() else ""
      val template = format.ifBlank { context.getString(R.string.notification_clock_format_default) }
      return NotificationText.tidySeparators(
        template
          .replace("{time}", DateTimeUtils.formatTime(context, now.time))
          .replace("{date}", DateFormat.getLongDateFormat(context).format(now))
          .replace("{battery}", percent)
      )
    }

    /**
     * Reads every notification in the shade, as the notification settings say how, with a
     * greeting and how many there are. Needs notification access.
     */
    @JvmStatic
    @MainThread
    fun readSummary(context: Context, speak: (CharSequence, Boolean) -> Unit) {
      cancelSummary()
      readSummary(context, speak, retry = true)
    }

    private fun readSummary(context: Context, speak: (CharSequence, Boolean) -> Unit, retry: Boolean) {
      val prefs = SharedPreferencesUtils.getSharedPreferences(context)
      val listener = NotificationListService.instance
      fun say(text: CharSequence, interrupt: Boolean = false) = speak(text, interrupt)
      if (listener == null) {
        // The listener connects only while something needs it; it is needed now for a minute.
        if (retry && NotificationListService.isAccessGranted(context)) {
          NotificationListService.keepConnected(context, KEEP_FOR_SUMMARY_MS)
          summaryHandler.postDelayed({ readSummary(context, speak, retry = false) }, RETRY_MS)
          return
        }
        say(context.getString(R.string.notification_summary_no_access), interrupt = true)
        return
      }
      val settings = NotificationSettings.read(prefs)
      val decider = NotificationDecider()
      val notifications =
        runCatching { listener.activeNotifications }.getOrNull().orEmpty()
          .filter { it.packageName != context.packageName || it.notification.channelId != null }
          .filterNot { NotificationInfo.isSamsungPlaceholder(it.packageName, it.notification) }
          .sortedBy { it.postTime }
          .let { if (prefs.getBoolean(KEY_SUMMARY_NEWEST_FIRST, true)) it.reversed() else it }
      val format = context.getString(R.string.notification_summary_item_format)
      val state = DeviceStateReader(context).read(settings)
      val lines =
        notifications.mapNotNull { sbn ->
          val info =
            NotificationInfo.from(sbn.packageName, NotificationReader.appName(context, sbn.packageName), sbn.notification)
          if (info.groupSummary || info.ongoing) return@mapNotNull null
          val category =
            EventTypeNotificationStateChangedFeedbackRule.getNotificationCategoryStateText(context, sbn.notification)
              .toString()
          decider.describe(info, settings, format, state, category)
        }
      val name = prefs.getString(KEY_SUMMARY_NAME, null).orEmpty().trim()
      val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
      val greeting =
        context.getString(
          when {
            hour < 12 -> R.string.notification_summary_morning
            hour < 18 -> R.string.notification_summary_afternoon
            else -> R.string.notification_summary_evening
          }
        )
      val intro =
        listOfNotNull(
            if (name.isEmpty()) greeting else context.getString(R.string.notification_summary_greeting_name, greeting, name),
            context.resources.getQuantityString(R.plurals.notification_summary_count, lines.size, lines.size),
          )
          .joinToString(" ")
      LogUtils.d(TAG, "Reading a summary of %d notifications", lines.size)
      say(intro, interrupt = true)
      if (lines.isEmpty()) return
      val gap = NotificationSettings.int(prefs, KEY_SUMMARY_GAP, 2).coerceIn(0, 10)
      if (gap == 0) {
        lines.forEach { say(it) }
        return
      }
      val gapMs = gap * 1000L
      fun scheduleNext(index: Int, previous: CharSequence) {
        val delayMs = estimatedSpeechMs(previous) + gapMs
        summaryHandler.postDelayed(
          {
            val line = lines[index]
            say(line)
            if (index + 1 < lines.size) {
              scheduleNext(index + 1, line)
            }
          },
          delayMs,
        )
      }
      scheduleNext(0, intro)
    }

    private fun estimatedSpeechMs(text: CharSequence): Long =
      (text.trim().length * MS_PER_CHAR).coerceAtLeast(0L)

    /** Drops the summary's lines that are still to be said. */
    @JvmStatic
    @MainThread
    fun cancelSummary() = summaryHandler.removeCallbacksAndMessages(null)
  }
}
