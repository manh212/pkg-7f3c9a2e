/*
 * Copyright 2026 SandFly contributors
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
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.Vibrator
import androidx.annotation.MainThread
import androidx.core.content.ContextCompat
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.notifications.AlarmClockIntents
import com.google.android.accessibility.talkback.timer.CountdownAlarm.Entry
import com.google.android.accessibility.talkback.timer.CountdownAlarm.Mode
import com.google.android.accessibility.talkback.timer.CountdownAlarm.Request
import com.google.android.accessibility.talkback.timer.CountdownAlarm.Result
import com.google.android.accessibility.utils.SharedPreferencesUtils
import com.google.android.accessibility.utils.output.VibrationIntensity
import java.time.ZoneId
import java.util.Locale

/**
 * One immutable PendingIntent points at the soonest individual ring. The direct-boot-aware
 * service reattaches this engine and re-arms saved entries on connection. Only old countdowns
 * use the six-second in-process repeat queue; minute intervals never keep the phone awake.
 */
class CountdownAlarmEngine(
  private val context: Context,
  /** Says a text, interrupting what notifications are saying when the second value is true. */
  private val say: (CharSequence, Boolean) -> Unit,
  private val playSound: (Int) -> Unit,
) {
  private val alarms = context.getSystemService(AlarmManager::class.java)
  private val prefs = SharedPreferencesUtils.getSharedPreferences(context)
  private val handler = Handler(Looper.getMainLooper())
  private val wakeLock =
    context
      .getSystemService(PowerManager::class.java)
      ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Meridian:CountdownAlarm")

  private val alarmReceiver =
    object : BroadcastReceiver() {
      override fun onReceive(receiverContext: Context, intent: Intent) {
        when (intent.action) {
          alarmAction() -> reconcile(resetClock = false)
          Intent.ACTION_TIME_CHANGED, Intent.ACTION_TIMEZONE_CHANGED,
          AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED ->
            reconcile(resetClock = true)
        }
      }
    }
  private var started = false
  private var saving = false

  private val settingsListener =
    SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
      if (started && !saving && (key == null || key == CountdownAlarm.KEY_ALARMS)) schedule()
    }

  private fun persist(entries: List<Entry>) {
    saving = true
    try {
      CountdownAlarm.save(context, entries)
    } finally {
      saving = false
    }
  }

  /** The alarms waiting their turn to ring, soonest first. */
  private val ringQueue = ArrayDeque<CountdownAlarm.Entry>()
  private var repeatsLeft = 0

  private val repeatStep = Runnable { ringStep() }

  /** Rings the alarm at the head of the queue once, then queues the next ringing or alarm. */
  private fun ringStep() {
    val entry = ringQueue.firstOrNull() ?: return
    ringOnce(entry)
    repeatsLeft--
    if (repeatsLeft > 0) {
      handler.postDelayed(repeatStep, REPEAT_GAP_MS)
    } else {
      ringQueue.removeFirst()
      startNextRing()
    }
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
    reconcile(resetClock = true)
  }

  @MainThread
  fun stop() {
    if (!started) return
    started = false
    prefs.unregisterOnSharedPreferenceChangeListener(settingsListener)
    runCatching { context.unregisterReceiver(alarmReceiver) }
    alarms?.let { cancelAlarm(it) }
    handler.removeCallbacks(repeatStep)
    ringQueue.clear()
    repeatsLeft = 0
    wakeLock?.takeIf { it.isHeld }?.release()
  }

  /** Adds an alarm and confirms it in the alarm's voice. */
  @MainThread
  fun add(name: String, durationMillis: Long) {
    val entry = CountdownAlarm.add(context, name, durationMillis)
    schedule()
    val duration = Stopwatch.formatElapsed(context, entry.durationMillis)
    say(
      if (entry.name.isNotEmpty())
        context.getString(R.string.countdown_alarm_added_named, entry.name, duration)
      else context.getString(R.string.countdown_alarm_added, duration),
      false,
    )
  }

  /** Check exact access and arm the earliest time before accepting the new request. */
  @MainThread
  fun add(request: Request): Result {
    if (!started || alarms == null) return Result.UNAVAILABLE
    val now = System.currentTimeMillis()
    val existing = CountdownAlarm.alarms(context)
    val id = maxOf(now, (existing.maxOfOrNull { it.id } ?: 0L) + 1)
    val entry = AlarmSchedule.first(request, id, now, ZoneId.systemDefault()) ?: return Result.INVALID
    if (!canSchedule()) return Result.EXACT_PERMISSION_REQUIRED
    val pending = existing + entry
    val result = arm(alarms, pending.minOf { it.deadlineMillis }, legacy = false)
    if (result == Result.EXACT) persist(pending)
    return result
  }

  /** Cancels all future occurrences and in-progress repeats with the same id. */
  @MainThread
  fun cancel(id: Long) {
    val entries = CountdownAlarm.alarms(context)
    val entry = entries.firstOrNull { it.id == id } ?: ringQueue.firstOrNull { it.id == id }
      ?: return
    val current = ringQueue.firstOrNull()?.id == id
    ringQueue.removeAll { it.id == id }
    if (current) {
      handler.removeCallbacks(repeatStep)
      repeatsLeft = 0
      startNextRing()
    }
    persist(entries.filterNot { it.id == id })
    schedule()
    say(
      if (entry.name.isNotEmpty())
        context.getString(R.string.countdown_alarm_cancelled_named, entry.name)
      else context.getString(R.string.countdown_alarm_cancelled, label(entry)),
      false,
    )
  }

  private fun label(entry: Entry): String =
    if (entry.mode == Mode.COUNTDOWN) Stopwatch.formatElapsed(context, entry.durationMillis)
    else String.format(Locale.getDefault(), "%02d:%02d", entry.hour, entry.minute)

  private fun canSchedule(): Boolean =
    Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarms?.canScheduleExactAlarms() == true

  private fun schedule(entries: List<Entry> = CountdownAlarm.alarms(context)) {
    val manager = alarms ?: return
    val exact = canSchedule()
    val next = entries.filter { it.legacy || exact }.minByOrNull { it.deadlineMillis }
    if (next == null) {
      cancelAlarm(manager)
    } else {
      arm(manager, next.deadlineMillis, next.legacy)
    }
  }

  private fun arm(manager: AlarmManager, at: Long, legacy: Boolean): Result {
    val pending = AlarmClockIntents.alarm(context, AlarmClockIntents.ACTION_COUNTDOWN_ALARM)
    return try {
      manager.setAlarmClock(
        AlarmManager.AlarmClockInfo(at, AlarmClockIntents.showSettings(context)), pending)
      Result.EXACT
    } catch (e: SecurityException) {
      // Only pre-existing duration-only alarms had permission to fall back to inexact delivery.
      if (legacy) runCatching { manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pending) }
      Result.EXACT_PERMISSION_REQUIRED
    } catch (e: IllegalStateException) {
      Result.UNAVAILABLE
    }
  }

  private fun cancelAlarm(alarms: AlarmManager) {
    alarms.cancel(AlarmClockIntents.alarm(context, AlarmClockIntents.ACTION_COUNTDOWN_ALARM))
  }

  private fun alarmAction(): String =
    AlarmClockIntents.action(context, AlarmClockIntents.ACTION_COUNTDOWN_ALARM)

  /** Save the next state once, before speaking, so a duplicate broadcast cannot replay it. */
  private fun reconcile(resetClock: Boolean) {
    if (!started) return
    val now = System.currentTimeMillis()
    val zone = ZoneId.systemDefault()
    val entries = CountdownAlarm.alarms(context)
    val pending = mutableListOf<Entry>()
    val due = mutableListOf<Entry>()
    val exact = canSchedule()
    for (entry in entries) {
      if (!entry.legacy && !exact) {
        pending += entry
        continue
      }
      val step = AlarmSchedule.step(entry, now, zone, resetClock)
      step.pending?.let { pending += it }
      if (step.ring) due += entry
    }
    if (pending != entries) persist(pending)
    schedule(pending)
    for (entry in due) {
      if (entry.legacy) ringQueue.addLast(entry) else ringOnce(entry)
    }
    if (ringQueue.isNotEmpty() && repeatsLeft <= 0) startNextRing()
  }

  private fun startNextRing() {
    val entry = ringQueue.firstOrNull()
    if (entry == null) {
      wakeLock?.takeIf { it.isHeld }?.release()
      return
    }
    repeatsLeft = CountdownAlarm.repeats(context)
    if (wakeLock?.isHeld != true) wakeLock?.acquire(RING_WAKE_MS)
    handler.post(repeatStep)
  }

  private fun ringOnce(entry: CountdownAlarm.Entry) {
    if (prefs.getBoolean(CountdownAlarm.KEY_SOUND, true)) playSound(R.raw.countdown_finished)
    if (prefs.getBoolean(CountdownAlarm.KEY_VIBRATION, false)) vibrate()
    say(
      if (entry.name.isNotEmpty()) entry.name
      else
        context.getString(
          R.string.countdown_alarm_fired,
          label(entry),
        ),
      false,
    )
  }

  private fun vibrate() {
    val vibrator = context.getSystemService(Vibrator::class.java) ?: return
    if (!vibrator.hasVibrator()) return
    val strength =
      prefs
        .getInt(
          context.getString(R.string.pref_vibration_strength_key),
          context.resources.getInteger(R.integer.pref_vibration_strength_default),
        )
        .coerceIn(0, 100)
    if (strength == 0) return
    val timings = LongArray(RING_PULSES * 2) { index ->
      if (index == 0) 0L else if (index % 2 == 0) 140L else 60L
    }
    val effect = VibrationIntensity.createWaveform(vibrator, timings, strength / 100f)
    runCatching { vibrator.vibrate(effect) }
  }

  private companion object {
    /** The pause between one ringing of an alarm and the next. */
    const val REPEAT_GAP_MS = 6_000L
    /** Vibration pulses in one ringing. */
    const val RING_PULSES = 3
    /** How long the phone is held awake for one alarm's ringings. */
    const val RING_WAKE_MS = 120_000L
  }
}
