/* Copyright 2026 SandFly contributors. Licensed under the Apache License, Version 2.0. */
package com.google.android.accessibility.talkback.timer

import com.google.android.accessibility.talkback.timer.CountdownAlarm.Entry
import com.google.android.accessibility.talkback.timer.CountdownAlarm.Mode
import com.google.android.accessibility.talkback.timer.CountdownAlarm.Request
import java.time.Instant
import java.time.ZoneId

/** Pure calendar math. Never compute the next local clock reading by adding 24 hours. */
internal object AlarmSchedule {
  private const val MINUTE = 60_000L

  fun first(request: Request, id: Long, now: Long, zone: ZoneId): Entry? {
    if (!request.valid()) return null
    val deadline = if (request.mode == Mode.COUNTDOWN) now + request.durationMillis
      else next(request, now, zone, null) ?: return null
    return Entry(id, request.name.trim(), deadline, request.durationMillis, request.mode,
      request.hour, request.minute, request.daysMask, request.dayOfMonth, request.ringCount,
      request.intervalMinutes)
  }

  private fun localDay(time: Long, zone: ZoneId) =
    Instant.ofEpochMilli(time).atZone(zone).toLocalDate()

  private fun next(request: Request, now: Long, zone: ZoneId, lastDay: Long?): Long? {
    val today = localDay(now, zone)
    // Even the 31st skips at most one ordinary month. Bound the search for bad saved inputs.
    for (offset in 0L..93L) {
      val date = today.plusDays(offset)
      if (date.toEpochDay() == lastDay) continue
      val matches = when (request.mode) {
        Mode.COUNTDOWN -> false
        Mode.DAILY -> true
        Mode.WEEKLY, Mode.CUSTOM ->
          request.daysMask and (1 shl (date.dayOfWeek.value - 1)) != 0
        Mode.MONTHLY -> date.dayOfMonth == request.dayOfMonth
      }
      if (!matches) continue
      // atZone advances a nonexistent local time through a DST gap; an overlap rings once.
      val time = date.atTime(request.hour, request.minute).atZone(zone).withEarlierOffsetAtOverlap()
      if (time.toLocalDate() != date) continue
      val millis = time.toInstant().toEpochMilli()
      if (millis > now) return millis
    }
    return null
  }

  data class Step(val ring: Boolean, val pending: Entry?)

  /** Consume at most one due ring. A stale calendar slot never generates a backlog. */
  fun step(entry: Entry, now: Long, zone: ZoneId, resetClock: Boolean): Step {
    val countdown = entry.mode == Mode.COUNTDOWN
    val due = entry.deadlineMillis <= now
    if (entry.legacy) return if (due) Step(true, null) else Step(false, entry)
    if (!due && (!resetClock || countdown)) return Step(false, entry)
    val followUp = entry.remainingRings < entry.ringCount
    // On a wall-clock reset the old epoch may represent a completely different local hour.
    // Re-evaluate pending calendar slots, not a just-expired slot in the previous zone.
    val timely = due && now - entry.deadlineMillis < MINUTE &&
      (countdown || followUp || !resetClock)
    val ring = timely || (due && countdown && !followUp)
    val lastDay = when {
      countdown || followUp || !ring -> entry.lastDay
      else -> localDay(entry.deadlineMillis, zone).toEpochDay()
    }
    val nextDate = if (countdown) null else next(entry.request(), now, zone, lastDay)
    // Keep a live chain on reconnect. Never wake or run a Handler during the minute gap.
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
    return Step(ring, nextDate?.let { entry.copy(deadlineMillis = it,
      remainingRings = entry.ringCount, lastDay = lastDay) })
  }
}
