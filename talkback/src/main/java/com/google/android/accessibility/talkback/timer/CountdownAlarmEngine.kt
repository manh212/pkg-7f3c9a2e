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
import android.media.AudioManager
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

class CountdownAlarmEngine(
  private val context: Context,
  private val say: (CharSequence, Boolean) -> Unit,
  private val playSound: (Int) -> Unit,
) {
  private val alarms = context.getSystemService(AlarmManager::class.java)
  private val prefs = SharedPreferencesUtils.getSharedPreferences(context)
  private val audioManager = context.getSystemService(AudioManager::class.java)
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

  private class Occurrence(val entry: Entry)

  private val ringQueue = ArrayDeque<Occurrence>()
  private val actionable = ArrayDeque<Occurrence>()
  private var activeRinging: Occurrence? = null
  private var displayed: Occurrence? = null
  private var dialogGeneration = 0L
  private var closeRingingDialog: (() -> Unit)? = null
  private var lastId = 0L
  private var repeatsLeft = 0
  private var loopCount = 0
  private var savedAlarmVolume: Int? = null

  internal var showAlarmActions: (Context, Entry, (Int?) -> Unit) -> (() -> Unit)? =
    CountdownAlarmDialogs::showRinging

  private val repeatStep = Runnable { ringStep() }

  private fun ringStep() {
    val occurrence = activeRinging ?: return
    val entry = occurrence.entry
    if (entry.ascendingVolume) applyAscendingVolume(loopCount)
    ringOnce(entry)
    loopCount++
    if (entry.ringUntilStopped) {
      handler.postDelayed(repeatStep, LOOP_GAP_MS)
      return
    }
    repeatsLeft--
    if (repeatsLeft > 0) {
      handler.postDelayed(repeatStep, REPEAT_GAP_MS)
    } else {
      finishRing(occurrence)
    }
  }

  private fun finishRing(occurrence: Occurrence) {
    if (activeRinging !== occurrence) return
    handler.removeCallbacks(repeatStep)
    activeRinging = null
    ringQueue.remove(occurrence)
    repeatsLeft = 0
    loopCount = 0
    restoreVolume()
    startNextRing()
  }

  private fun addAction(occurrence: Occurrence) {
    actionable.removeAll { it.entry.id == occurrence.entry.id }
    actionable.addLast(occurrence)
    if (actionable.size > MAX_ACTIONABLE_RINGS) {
      val oldestQuiet = actionable.firstOrNull { it !== activeRinging }
      if (oldestQuiet != null) actionable.remove(oldestQuiet)
    }
    refreshAlarmActions()
  }

  private fun clearAlarmActions() {
    dialogGeneration++
    displayed = null
    val close = closeRingingDialog
    closeRingingDialog = null
    close?.invoke()
  }

  private fun refreshAlarmActions() {
    val occurrence = actionable.lastOrNull()
    if (displayed === occurrence) return
    clearAlarmActions()
    if (occurrence == null) return
    val generation = dialogGeneration
    displayed = occurrence
    closeRingingDialog = showAlarmActions(context, occurrence.entry) { minutes ->
      if (started && generation == dialogGeneration && displayed === occurrence) {
        if (minutes == null) resolveAction(occurrence) else snooze(occurrence, minutes)
      }
    }
    if (closeRingingDialog == null) displayed = null
  }

  private fun resolveAction(occurrence: Occurrence) {
    actionable.remove(occurrence)
    if (activeRinging === occurrence) finishRing(occurrence)
    refreshAlarmActions()
  }

  private fun allocateId(now: Long, entries: List<Entry>): Long {
    lastId = maxOf(now, lastId + 1, (entries.maxOfOrNull { it.id } ?: 0L) + 1)
    return lastId
  }

  private fun applyAscendingVolume(step: Int) {
    val am = audioManager ?: return
    val maxVol = am.getStreamMaxVolume(AudioManager.STREAM_ALARM)
    if (maxVol <= 0) return
    if (savedAlarmVolume == null) {
      savedAlarmVolume = am.getStreamVolume(AudioManager.STREAM_ALARM)
    }
    val target = ((step + 1) * maxVol / 5).coerceIn(1, maxVol)
    runCatching { am.setStreamVolume(AudioManager.STREAM_ALARM, target, 0) }
  }

  private fun restoreVolume() {
    val prev = savedAlarmVolume ?: return
    savedAlarmVolume = null
    runCatching { audioManager?.setStreamVolume(AudioManager.STREAM_ALARM, prev, 0) }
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
    actionable.clear()
    clearAlarmActions()
    activeRinging = null
    repeatsLeft = 0
    loopCount = 0
    restoreVolume()
    wakeLock?.takeIf { it.isHeld }?.release()
  }

  @MainThread
  fun add(name: String, durationMillis: Long) {
    val now = System.currentTimeMillis()
    val existing = CountdownAlarm.alarms(context)
    val entry = Entry(
      allocateId(now, existing), name.trim(), now + durationMillis, durationMillis,
      ringCount = CountdownAlarm.repeats(context),
    )
    persist(existing + entry)
    schedule()
    val duration = Stopwatch.formatElapsed(context, entry.durationMillis)
    say(
      if (entry.name.isNotEmpty())
        context.getString(R.string.countdown_alarm_added_named, entry.name, duration)
      else context.getString(R.string.countdown_alarm_added, duration),
      false,
    )
  }

  @MainThread
  fun add(request: Request): Result {
    if (!started || alarms == null) return Result.UNAVAILABLE
    val now = System.currentTimeMillis()
    val existing = CountdownAlarm.alarms(context)
    val id = allocateId(now, existing)
    val entry = AlarmSchedule.first(request, id, now, ZoneId.systemDefault()) ?: return Result.INVALID
    if (!canSchedule()) return Result.EXACT_PERMISSION_REQUIRED
    val pending = existing + entry
    val earliest = pending.filter { it.enabled }.minOfOrNull { it.deadlineMillis }
    val result = if (earliest != null) arm(alarms, earliest, legacy = false) else Result.EXACT
    if (result == Result.EXACT) persist(pending)
    return result
  }

  @MainThread
  fun update(id: Long, request: Request): Result {
    if (!started || alarms == null) return Result.UNAVAILABLE
    val now = System.currentTimeMillis()
    val existing = CountdownAlarm.alarms(context)
    if (existing.none { it.id == id }) return Result.INVALID
    val updated = AlarmSchedule.first(request, id, now, ZoneId.systemDefault()) ?: return Result.INVALID
    if (!canSchedule()) return Result.EXACT_PERMISSION_REQUIRED
    val pending = existing.filterNot { it.id == id } + updated
    val earliest = pending.filter { it.enabled }.minOfOrNull { it.deadlineMillis }
    val result = if (earliest != null) arm(alarms, earliest, legacy = false) else Result.EXACT
    if (result == Result.EXACT) {
      persist(pending)
      removeOccurrences(id)
    }
    return result
  }

  @MainThread
  fun setEnabled(id: Long, enabled: Boolean) {
    val entries = CountdownAlarm.alarms(context)
    val now = System.currentTimeMillis()
    val zone = ZoneId.systemDefault()
    val updated = entries.map { entry ->
      if (entry.id != id) entry
      else if (enabled && !entry.isRepeating && entry.deadlineMillis <= now) {
        val next = AlarmSchedule.first(entry.request().copy(enabled = true), entry.id, now, zone)
        next ?: entry.copy(enabled = true)
      } else entry.copy(enabled = enabled)
    }
    persist(updated)
    schedule(updated)
    if (!enabled) removeOccurrences(id)
  }

  private fun snooze(occurrence: Occurrence, minutes: Int) {
    val manager = alarms ?: return
    if (!canSchedule()) {
      say("Chưa thể báo lại. Hãy cấp quyền báo thức và lời nhắc.", false)
      return
    }
    val ringing = occurrence.entry
    val delay = minutes.coerceIn(1, 60)
    val snoozeMs = delay * 60_000L
    val now = System.currentTimeMillis()
    val existing = CountdownAlarm.alarms(context)
    val id = allocateId(now, existing)
    val entry = Entry(
      id = id,
      name = ringing.name.ifBlank { label(ringing) },
      deadlineMillis = now + snoozeMs,
      durationMillis = snoozeMs,
      mode = Mode.COUNTDOWN,
      ringCount = 1,
      intervalMinutes = 1,
      remainingRings = 1,
      soundProfile = ringing.soundProfile,
      ringUntilStopped = ringing.ringUntilStopped,
      ascendingVolume = ringing.ascendingVolume,
    )
    val pending = existing + entry
    val next = pending.filter { it.enabled }.minBy { it.deadlineMillis }
    when (arm(manager, next.deadlineMillis, legacy = false)) {
      Result.EXACT -> {
        persist(pending)
        resolveAction(occurrence)
        say("Đã báo lại sau $delay phút", false)
      }
      Result.EXACT_PERMISSION_REQUIRED ->
        say("Chưa thể báo lại. Hãy cấp quyền báo thức và lời nhắc.", false)
      else -> say("Chưa thể báo lại. Hãy thử lại.", false)
    }
  }

  private fun removeOccurrences(id: Long) {
    val active = activeRinging?.takeIf { it.entry.id == id }
    actionable.removeAll { it.entry.id == id }
    ringQueue.removeAll { it.entry.id == id }
    if (active != null) finishRing(active)
    refreshAlarmActions()
  }

  @MainThread
  fun cancel(id: Long) {
    val entries = CountdownAlarm.alarms(context)
    val entry = entries.firstOrNull { it.id == id }
      ?: actionable.firstOrNull { it.entry.id == id }?.entry
      ?: ringQueue.firstOrNull { it.entry.id == id }?.entry
      ?: return
    persist(entries.filterNot { it.id == id })
    schedule()
    removeOccurrences(id)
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
    val next = entries.filter { it.enabled && (it.legacy || exact) }.minByOrNull { it.deadlineMillis }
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

  private fun reconcile(resetClock: Boolean) {
    if (!started) return
    val now = System.currentTimeMillis()
    val zone = ZoneId.systemDefault()
    val entries = CountdownAlarm.alarms(context)
    val pending = mutableListOf<Entry>()
    val due = mutableListOf<Entry>()
    val exact = canSchedule()
    for (entry in entries) {
      if (!entry.enabled || (!entry.legacy && !exact)) {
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
      lastId = maxOf(lastId, entry.id)
      if (ringQueue.any { it.entry.id == entry.id }) continue
      val occurrence = Occurrence(entry)
      if (entry.legacy || entry.ringUntilStopped || entry.ascendingVolume) {
        ringQueue.addLast(occurrence)
        startNextRing()
      } else {
        addAction(occurrence)
        ringOnce(entry)
      }
    }
  }

  private fun startNextRing() {
    if (activeRinging != null) return
    val occurrence = ringQueue.firstOrNull()
    if (occurrence == null) {
      wakeLock?.takeIf { it.isHeld }?.release()
      return
    }
    activeRinging = occurrence
    repeatsLeft = if (occurrence.entry.legacy) CountdownAlarm.repeats(context) else 1
    loopCount = 0
    if (wakeLock?.isHeld != true) wakeLock?.acquire(RING_WAKE_MS)
    addAction(occurrence)
    handler.post(repeatStep)
  }

  private fun ringOnce(entry: Entry) {
    val profile = entry.soundProfile
    val playAlarmSound = when (profile) {
      CountdownAlarm.PROFILE_VIBRATE_ONLY, CountdownAlarm.PROFILE_SPEECH_ONLY -> false
      CountdownAlarm.PROFILE_SOFT, CountdownAlarm.PROFILE_LOUD -> true
      else -> prefs.getBoolean(CountdownAlarm.KEY_SOUND, true)
    }
    val doVibrate = when (profile) {
      CountdownAlarm.PROFILE_VIBRATE_ONLY, CountdownAlarm.PROFILE_LOUD -> true
      CountdownAlarm.PROFILE_SPEECH_ONLY -> false
      else -> prefs.getBoolean(CountdownAlarm.KEY_VIBRATION, false)
    }
    if (playAlarmSound) playSound(R.raw.countdown_finished)
    if (doVibrate) vibrate(if (profile == CountdownAlarm.PROFILE_LOUD) 5 else RING_PULSES)
    if (profile != CountdownAlarm.PROFILE_VIBRATE_ONLY) {
      say(
        if (entry.name.isNotEmpty()) entry.name
        else context.getString(R.string.countdown_alarm_fired, label(entry)),
        false,
      )
    }
  }

  private fun vibrate(pulses: Int) {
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
    val timings = LongArray(pulses * 2) { index ->
      if (index == 0) 0L else if (index % 2 == 0) 140L else 60L
    }
    val effect = VibrationIntensity.createWaveform(vibrator, timings, strength / 100f)
    runCatching { vibrator.vibrate(effect) }
  }

  private companion object {
    const val REPEAT_GAP_MS = 6_000L
    const val LOOP_GAP_MS = 4_000L
    const val RING_PULSES = 3
    const val MAX_ACTIONABLE_RINGS = 16
    const val RING_WAKE_MS = 120_000L
  }
}
