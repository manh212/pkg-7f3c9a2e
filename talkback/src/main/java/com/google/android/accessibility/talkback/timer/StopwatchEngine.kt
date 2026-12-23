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

package com.google.android.accessibility.talkback.timer

import android.app.AlarmManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.text.format.DateFormat
import com.google.android.accessibility.utils.output.VibrationIntensity
import android.os.Build
import android.os.SystemClock
import android.os.Vibrator
import androidx.annotation.MainThread
import androidx.core.content.ContextCompat
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.utils.DateTimeUtils
import com.google.android.accessibility.talkback.notifications.AlarmClockIntents
import com.google.android.accessibility.utils.SharedPreferencesUtils
import java.util.Date

/**
 * Runs the stopwatch: at each multiple of the reminder interval it says how long the stopwatch
 * has run, with the sound and vibration the stopwatch settings choose. A reminder is a system
 * alarm clock, so it still fires on time while the phone rests. If a reminder's alarm is lost —
 * Meridian restarting across it, for one — the milestone is not dropped: the last announced
 * milestone is kept, and when the engine next runs it says the newest milestone it owes, once.
 */
class StopwatchEngine(
  private val context: Context,
  /** Says a text, interrupting what notifications are saying when the second value is true. */
  private val say: (CharSequence, Boolean) -> Unit,
  private val playSound: (Int) -> Unit,
) {
  private val alarms = context.getSystemService(AlarmManager::class.java)
  private val prefs = SharedPreferencesUtils.getSharedPreferences(context)

  /** Receives a reminder when its alarm clock fires, and runs the reminder. */
  private val alarmReceiver =
    object : BroadcastReceiver() {
      override fun onReceive(receiverContext: Context, intent: Intent) {
        when (intent.action) {
          alarmAction() -> onReminder()
          Intent.ACTION_TIME_CHANGED,
          Intent.ACTION_TIMEZONE_CHANGED,
          AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED -> schedule()
        }
      }
    }
  private var started = false

  private val settingsListener =
    SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
      if (key == Stopwatch.KEY_INTERVAL_SLIDER || key == Stopwatch.KEY_INTERVAL_MINUTES) schedule()
    }

  @MainThread
  fun start() {
    if (started) return
    started = true
    ContextCompat.registerReceiver(
      context,
      alarmReceiver,
      IntentFilter().apply {
        addAction(alarmAction())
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
    announceLatestMilestone()
  }

  @MainThread
  fun stop() {
    if (!started) return
    started = false
    prefs.unregisterOnSharedPreferenceChangeListener(settingsListener)
    runCatching { context.unregisterReceiver(alarmReceiver) }
    alarms?.let { cancelAlarm(it) }
  }

  /** Starts the stopwatch if it is stopped, and stops it if it is running. */
  @MainThread
  fun toggle() {
    if (Stopwatch.isRunning(context)) stopStopwatch() else startStopwatch()
  }

  /** Pauses the stopwatch while it runs, and resumes it while it is paused. */
  @MainThread
  fun pauseOrResume() {
    if (!Stopwatch.isRunning(context)) {
      say(context.getString(R.string.stopwatch_not_running), false)
      return
    }
    if (Stopwatch.isPaused(context)) {
      val now = System.currentTimeMillis()
      val elapsedNow = SystemClock.elapsedRealtime()
      val pausedAt = prefs.getLong(Stopwatch.KEY_PAUSED_AT, 0)
      val pausedElapsedAt = prefs.getLong(Stopwatch.KEY_PAUSED_ELAPSED_AT, 0)
      val editor =
        prefs
          .edit()
          .putLong(
            Stopwatch.KEY_PAUSED_TOTAL,
            prefs.getLong(Stopwatch.KEY_PAUSED_TOTAL, 0) + (now - pausedAt).coerceAtLeast(0),
          )
          .putLong(Stopwatch.KEY_PAUSED_AT, 0)
          .putLong(Stopwatch.KEY_PAUSED_ELAPSED_AT, 0)
      if (pausedElapsedAt > 0 && elapsedNow >= pausedElapsedAt) {
        editor.putLong(
          Stopwatch.KEY_PAUSED_ELAPSED_TOTAL,
          prefs.getLong(Stopwatch.KEY_PAUSED_ELAPSED_TOTAL, 0) + (elapsedNow - pausedElapsedAt),
        )
      }
      editor.apply()
      say(context.getString(R.string.stopwatch_resumed), false)
      schedule()
      announceLatestMilestone()
    } else {
      prefs
        .edit()
        .putLong(Stopwatch.KEY_PAUSED_AT, System.currentTimeMillis())
        .putLong(Stopwatch.KEY_PAUSED_ELAPSED_AT, SystemClock.elapsedRealtime())
        .apply()
      alarms?.let { cancelAlarm(it) }
      say(context.getString(R.string.stopwatch_paused), false)
    }
  }

  /** Says how long the stopwatch has run and the time now, or that it is not running. */
  @MainThread
  fun speakElapsed() {
    if (!Stopwatch.isRunning(context)) {
      say(context.getString(R.string.stopwatch_not_running), false)
      return
    }
    say(
      context.getString(
        R.string.stopwatch_elapsed_now,
        Stopwatch.formatElapsed(context, Stopwatch.activeElapsedMillis(context)),
        DateTimeUtils.formatTime(context, System.currentTimeMillis()),
      ),
      false,
    )
  }

  private fun startStopwatch() {
    prefs
      .edit()
      .putLong(Stopwatch.KEY_STARTED_AT, System.currentTimeMillis())
      .putLong(Stopwatch.KEY_STARTED_ELAPSED, SystemClock.elapsedRealtime())
      .putLong(Stopwatch.KEY_LAST_ANNOUNCED, 0)
      .putLong(Stopwatch.KEY_PAUSED_AT, 0)
      .putLong(Stopwatch.KEY_PAUSED_ELAPSED_AT, 0)
      .putLong(Stopwatch.KEY_PAUSED_TOTAL, 0)
      .putLong(Stopwatch.KEY_PAUSED_ELAPSED_TOTAL, 0)
      .apply()
    signal(R.raw.stopwatch_started)
    say(context.getString(R.string.stopwatch_started), false)
    schedule()
  }

  private fun stopStopwatch() {
    val startedAt = Stopwatch.startedAt(context)
    val duration = Stopwatch.activeElapsedMillis(context)
    prefs
      .edit()
      .putLong(Stopwatch.KEY_STARTED_AT, 0)
      .putLong(Stopwatch.KEY_STARTED_ELAPSED, 0)
      .putLong(Stopwatch.KEY_LAST_ANNOUNCED, 0)
      .putLong(Stopwatch.KEY_PAUSED_AT, 0)
      .putLong(Stopwatch.KEY_PAUSED_ELAPSED_AT, 0)
      .putLong(Stopwatch.KEY_PAUSED_TOTAL, 0)
      .putLong(Stopwatch.KEY_PAUSED_ELAPSED_TOTAL, 0)
      .apply()
    alarms?.let { cancelAlarm(it) }
    if (startedAt > 0 && duration >= MIN_HISTORY_MS) {
      Stopwatch.addHistory(context, Stopwatch.Entry(startedAt, duration))
    }
    signal(R.raw.stopwatch_stopped)
    say(
      context.getString(R.string.stopwatch_stopped, Stopwatch.formatElapsed(context, duration)),
      false,
    )
  }

  private fun schedule() {
    val alarms = alarms ?: return
    cancelAlarm(alarms)
    if (Stopwatch.startedAt(context) <= 0 || Stopwatch.isPaused(context)) return
    val intervalMs = Stopwatch.intervalMinutes(context) * 60_000L
    if (intervalMs <= 0) return
    val now = System.currentTimeMillis()
    val elapsed = Stopwatch.activeElapsedMillis(context, now)
    val next = now + (elapsed / intervalMs + 1) * intervalMs - elapsed
    set(alarms, next)
  }

  private fun set(alarms: AlarmManager, at: Long) {
    val pending = AlarmClockIntents.alarm(context, AlarmClockIntents.ACTION_STOPWATCH)
    try {
      alarms.setAlarmClock(AlarmManager.AlarmClockInfo(at, AlarmClockIntents.showSettings(context)), pending)
    } catch (e: SecurityException) {
      // An alarm clock needs no permission; should a system ever refuse one, an alarm that may
      // run late still beats none — a late milestone is still announced, a lost one caught up.
      alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pending)
    }
  }

  private fun cancelAlarm(alarms: AlarmManager) {
    alarms.cancel(AlarmClockIntents.alarm(context, AlarmClockIntents.ACTION_STOPWATCH))
  }

  private fun alarmAction(): String =
    AlarmClockIntents.action(context, AlarmClockIntents.ACTION_STOPWATCH)

  private fun onReminder() {
    schedule()
    announceLatestMilestone()
  }

  /**
   * Says the newest milestone the stopwatch has reached and not yet said, with the reminder's
   * sound. A milestone an alarm delivered late, or one whose alarm never arrived, is said here
   * instead of being lost; one already said is not said again.
   */
  private fun announceLatestMilestone() {
    if (Stopwatch.startedAt(context) <= 0 || Stopwatch.isPaused(context)) return
    val intervalMinutes = Stopwatch.intervalMinutes(context)
    val intervalMs = intervalMinutes * 60_000L
    if (intervalMs <= 0) return
    val milestone = Stopwatch.activeElapsedMillis(context) / intervalMs * intervalMs
    if (milestone <= 0) return
    if (milestone <= prefs.getLong(Stopwatch.KEY_LAST_ANNOUNCED, 0)) return
    prefs.edit().putLong(Stopwatch.KEY_LAST_ANNOUNCED, milestone).apply()
    signal(R.raw.stopwatch_milestone, Stopwatch.pulsesForMilestone(milestone / 60_000L, intervalMinutes))
    if (prefs.getBoolean(Stopwatch.KEY_SPEECH, true)) {
      say(Stopwatch.formatElapsed(context, milestone), false)
    }
  }

  private fun signal(soundResource: Int, pulses: Int = 1) {
    if (prefs.getBoolean(Stopwatch.KEY_SOUND, true)) playSound(soundResource)
    if (prefs.getBoolean(Stopwatch.KEY_VIBRATION, true)) vibrate(pulses)
  }

  private fun vibrate(pulses: Int) {
    val vibrator = context.getSystemService(Vibrator::class.java) ?: return
    if (!vibrator.hasVibrator()) return
    val strength =
      prefs.getInt(
        context.getString(R.string.pref_vibration_strength_key),
        context.resources.getInteger(R.integer.pref_vibration_strength_default),
      ).coerceIn(0, 100)
    if (strength == 0) return
    val count = pulses.coerceIn(1, 6)
    val timings =
      LongArray(count * 2) { index ->
        if (index == 0) 0L else if (index % 2 == 0) 140L else 60L
      }
    val effect = VibrationIntensity.createWaveform(vibrator, timings, strength / 100f)
    runCatching { vibrator.vibrate(effect) }
  }

  private companion object {
    /** Runs shorter than this are a mistaken start, not a run worth keeping in the history. */
    const val MIN_HISTORY_MS = 5_000L
  }
}
