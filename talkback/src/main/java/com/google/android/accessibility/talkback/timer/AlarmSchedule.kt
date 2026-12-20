/* Copyright 2026 Meridian contributors. Licensed under the Apache License, Version 2.0. */
package com.google.android.accessibility.talkback.timer

import com.google.android.accessibility.talkback.timer.CountdownAlarm.Entry
import com.google.android.accessibility.talkback.timer.CountdownAlarm.Mode
import com.google.android.accessibility.talkback.timer.CountdownAlarm.Request
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** Pure calendar math. Never compute the next local clock reading by adding 24 hours. */
internal object AlarmSchedule {
  private const val MINUTE = 60_000L

  fun first(request: Request, id: Long, now: Long, zone: ZoneId): Entry? {
    if (!request.valid()) return null
    val deadline = when (request.mode) {
      Mode.COUNTDOWN -> now + request.durationMillis
      Mode.ONCE -> nextOnce(request.hour, request.minute, now, zone)
      Mode.ONCE_AT -> exactDateTime(request.dateEpochDay, request.hour, request.minute, zone)
        ?.takeIf { it > now } ?: return null
      else -> next(request, now, zone, null) ?: return null
    }
    return Entry(
      id = id,
      name = request.name.trim(),
      deadlineMillis = deadline,
      durationMillis = request.durationMillis,
      mode = request.mode,
      hour = request.hour,
      minute = request.minute,
      daysMask = request.daysMask,
      dayOfMonth = request.dayOfMonth,
      ringCount = request.ringCount,
      intervalMinutes = request.intervalMinutes,
      remainingRings = request.ringCount,
      lastDay = null,
      dateEpochDay = request.dateEpochDay,
      enabled = request.enabled,
      soundProfile = request.soundProfile,
      ringUntilStopped = request.ringUntilStopped,
      ascendingVolume = request.ascendingVolume,
    )
  }

  /** If hour:minute is still ahead today, returns today; otherwise returns tomorrow. */
  fun nextOnce(hour: Int, minute: Int, now: Long, zone: ZoneId): Long {
    val today = localDay(now, zone)
    val todayCandidate = today.atTime(hour, minute).atZone(zone).withEarlierOffsetAtOverlap().toInstant().toEpochMilli()
    if (todayCandidate > now) return todayCandidate
    return today.plusDays(1).atTime(hour, minute).atZone(zone).withEarlierOffsetAtOverlap().toInstant().toEpochMilli()
  }

  fun exactDateTime(epochDay: Long, hour: Int, minute: Int, zone: ZoneId): Long? {
    if (epochDay < 0L) return null
    val date = runCatching { LocalDate.ofEpochDay(epochDay) }.getOrNull() ?: return null
    return date.atTime(hour, minute).atZone(zone).withEarlierOffsetAtOverlap().toInstant().toEpochMilli()
  }

  private fun localDay(time: Long, zone: ZoneId) =
    Instant.ofEpochMilli(time).atZone(zone).toLocalDate()

  private fun next(request: Request, now: Long, zone: ZoneId, lastDay: Long?): Long? {
    val today = localDay(now, zone)
    for (offset in 0L..93L) {
      val date = today.plusDays(offset)
      if (date.toEpochDay() == lastDay) continue
      val matches = when (request.mode) {
        Mode.COUNTDOWN, Mode.ONCE, Mode.ONCE_AT -> false
        Mode.DAILY -> true
        Mode.WEEKLY, Mode.CUSTOM ->
          request.daysMask and (1 shl (date.dayOfWeek.value - 1)) != 0
        Mode.MONTHLY -> date.dayOfMonth == request.dayOfMonth
      }
      if (!matches) continue
      val time = date.atTime(request.hour, request.minute).atZone(zone).withEarlierOffsetAtOverlap()
      if (time.toLocalDate() != date) continue
      val millis = time.toInstant().toEpochMilli()
      if (millis > now) return millis
    }
    return null
  }

  data class Step(val ring: Boolean, val pending: Entry?)

  /**
   * Consume at most one due ring. Non-repeating alarms (COUNTDOWN, ONCE, ONCE_AT) are deleted
   * immediately after their final ring — never kept stored.
   */
  fun step(entry: Entry, now: Long, zone: ZoneId, resetClock: Boolean): Step {
    if (!entry.enabled) return Step(false, entry)
    val oneShot = !entry.isRepeating
    val due = entry.deadlineMillis <= now
    if (entry.legacy) return if (due) Step(true, null) else Step(false, entry)
    if (!due && (!resetClock || entry.mode == Mode.COUNTDOWN || entry.mode == Mode.ONCE_AT)) {
      return Step(false, entry)
    }
    val followUp = entry.remainingRings < entry.ringCount
    val timely = due && now - entry.deadlineMillis < MINUTE &&
      (oneShot || followUp || !resetClock)
    val ring = timely || (due && entry.mode == Mode.COUNTDOWN && !followUp)
    val lastDay = when {
      oneShot || followUp || !ring -> entry.lastDay
      else -> localDay(entry.deadlineMillis, zone).toEpochDay()
    }
    val nextDate = if (oneShot) null else next(entry.request(), now, zone, lastDay)
    if (!due && followUp && (nextDate == null || entry.deadlineMillis < nextDate)) {
      return Step(false, entry)
    }
    if (timely && entry.remainingRings > 1) {
      val deadline = now + entry.intervalMinutes * MINUTE
      if (nextDate == null || deadline < nextDate) {
        return Step(true, entry.copy(deadlineMillis = deadline,
          remainingRings = entry.remainingRings - 1, lastDay = lastDay))
      }
    }
    // Non-repeating alarms return pending = null -> automatically deleted, never stored.
    return Step(ring, nextDate?.let { entry.copy(deadlineMillis = it,
      remainingRings = entry.ringCount, lastDay = lastDay) })
  }
}
