/* Copyright 2026 Meridian contributors. Licensed under the Apache License, Version 2.0. */
package com.google.android.accessibility.talkback.timer

import com.google.android.accessibility.talkback.timer.CountdownAlarm.Entry
import com.google.android.accessibility.talkback.timer.CountdownAlarm.Mode
import com.google.android.accessibility.talkback.timer.CountdownAlarm.Request
import java.time.Instant
import java.time.ZoneId
import org.junit.Assert.*
import org.junit.Test

class AlarmScheduleTest {
  private val utc = ZoneId.of("UTC")
  private val daily = Request("Morning", Mode.DAILY, hour = 6, minute = 30, ringCount = 1)
  private fun at(iso: String) = Instant.parse(iso).toEpochMilli()
  private fun first(request: Request, now: String, zone: ZoneId = utc): Entry =
    checkNotNull(AlarmSchedule.first(request, 42L, at(now), zone))

  @Test fun mondayAndSundayAreDifferentBitsAndTodayMustStillBeAhead() {
    val weekend = daily.copy(mode = Mode.CUSTOM, daysMask = 65)
    val sunday = first(weekend, "2026-12-12T11:00:00Z")
    assertEquals(at("2026-12-13T06:30:00Z"), sunday.deadlineMillis)
    val monday = AlarmSchedule.step(sunday, sunday.deadlineMillis, utc, false)
    assertTrue(monday.ring)
    assertEquals(at("2026-12-14T06:30:00Z"), monday.pending!!.deadlineMillis)
    val after = first(weekend, "2026-12-14T06:30:00Z")
    assertEquals(at("2026-12-20T06:30:00Z"), after.deadlineMillis)
    for (i in 0..6) {
      val weekly = first(daily.copy(mode = Mode.WEEKLY, daysMask = 1 shl i), "2026-12-14T06:00:00Z")
      assertEquals(at("2026-12-14T06:30:00Z") + i * 86_400_000L, weekly.deadlineMillis)
    }
  }

  @Test fun invalidRequestsCannotMakeAnImpossibleSchedule() {
    for (invalid in listOf(daily.copy(hour = 24), daily.copy(minute = -1),
        daily.copy(mode = Mode.MONTHLY, dayOfMonth = 32),
        daily.copy(mode = Mode.CUSTOM, daysMask = 0),
        daily.copy(mode = Mode.CUSTOM, daysMask = 128),
        daily.copy(mode = Mode.WEEKLY, daysMask = 3),
        daily.copy(mode = Mode.COUNTDOWN, durationMillis = 0),
        daily.copy(mode = Mode.COUNTDOWN, durationMillis = 360_000_000L),
        daily.copy(ringCount = 0), daily.copy(ringCount = 11),
        daily.copy(intervalMinutes = 0), daily.copy(intervalMinutes = 121))) {
      assertNull(AlarmSchedule.first(invalid, 10L, 0L, utc))
    }
  }

  @Test fun thirtyFirstSkipsFebruaryAndLeapDayIsReal() {
    val jan = first(daily.copy(mode = Mode.MONTHLY, dayOfMonth = 31), "2028-01-01T00:00:00Z")
    assertEquals(at("2028-01-31T06:30:00Z"), jan.deadlineMillis)
    val march = AlarmSchedule.step(jan, jan.deadlineMillis, utc, false).pending!!
    assertEquals(at("2028-03-31T06:30:00Z"), march.deadlineMillis)
    val leap = first(daily.copy(mode = Mode.MONTHLY, dayOfMonth = 29), "2028-02-01T00:00:00Z")
    assertEquals(at("2028-02-29T06:30:00Z"), leap.deadlineMillis)
  }

  @Test fun localGapMovesForwardAndOverlapRingsOnce() {
    val ny = ZoneId.of("America/New_York")
    val gap = first(daily.copy(hour = 2), "2026-03-08T00:00:00Z", ny)
    assertEquals(at("2026-03-08T07:30:00Z"), gap.deadlineMillis)
    assertEquals(at("2026-03-09T06:30:00Z"),
      AlarmSchedule.step(gap, gap.deadlineMillis, ny, false).pending!!.deadlineMillis)
    val overlap = first(daily.copy(hour = 1), "2026-11-01T00:00:00Z", ny)
    assertEquals(at("2026-11-01T05:30:00Z"), overlap.deadlineMillis)
    val next = AlarmSchedule.step(overlap, overlap.deadlineMillis, ny, false).pending!!
    assertEquals(at("2026-11-02T06:30:00Z"), next.deadlineMillis)
    assertFalse(AlarmSchedule.step(next, at("2026-11-01T06:30:00Z"), ny, false).ring)
  }

  @Test fun timezoneRebasesWallTimeNotDurationOrAlreadyFiredSlot() {
    val vietnam = ZoneId.of("Asia/Ho_Chi_Minh")
    val now = at("2026-12-14T01:00:00Z")
    val alarm = first(daily, "2026-12-14T00:00:00Z")
    val relocated = AlarmSchedule.step(alarm, now, vietnam, true).pending!!
    assertEquals(at("2026-12-14T23:30:00Z"), relocated.deadlineMillis)
    val countdown = first(Request("x", Mode.COUNTDOWN, 7_200_000), "2026-12-14T00:00:00Z")
    assertEquals(countdown, AlarmSchedule.step(countdown, now, vietnam, true).pending)
    val tomorrow = AlarmSchedule.step(alarm, alarm.deadlineMillis, utc, false).pending!!
    assertEquals(tomorrow, AlarmSchedule.step(tomorrow, now, utc, true).pending)
  }

  @Test fun expiredOldZoneSlotDoesNotSuppressTodaysLocalTime() {
    val alarm = first(daily, "2026-12-14T00:00:00Z")
    val switched = AlarmSchedule.step(alarm, alarm.deadlineMillis + 5_000L,
      ZoneId.of("America/New_York"), true)
    assertFalse(switched.ring)
    assertEquals(at("2026-12-14T11:30:00Z"), switched.pending!!.deadlineMillis)
  }

  @Test fun tenRingsAreTotalNotTenExtrasAndNextDayStartsFresh() {
    var pending = first(daily.copy(ringCount = 10, intervalMinutes = 120), "2026-12-14T05:00:00Z")
    val start = pending.deadlineMillis
    repeat(10) { index ->
      assertEquals(10 - index, pending.remainingRings)
      assertEquals(start + index * 7_200_000L, pending.deadlineMillis)
      val step = AlarmSchedule.step(pending, pending.deadlineMillis, utc, false)
      assertTrue(step.ring)
      pending = step.pending!!
    }
    assertEquals(at("2026-12-15T06:30:00Z"), pending.deadlineMillis)
    assertEquals(10, pending.remainingRings)
  }

  @Test fun noBacklogAfterLongAbsenceOrDuplicateBroadcast() {
    val alarm = first(daily.copy(ringCount = 4), "2026-12-14T05:00:00Z")
    val missed = AlarmSchedule.step(alarm, at("2027-06-30T12:00:00Z"), utc, true)
    assertFalse(missed.ring)
    assertEquals(at("2027-07-01T06:30:00Z"), missed.pending!!.deadlineMillis)
    val firstRing = AlarmSchedule.step(alarm, alarm.deadlineMillis, utc, false)
    assertTrue(firstRing.ring)
    val again = AlarmSchedule.step(firstRing.pending!!, alarm.deadlineMillis, utc, false)
    assertFalse(again.ring)
    assertEquals(firstRing.pending, again.pending)
    val single = first(Request("x", Mode.COUNTDOWN, 1000L, ringCount = 1), "2026-12-14T05:00:00Z")
    assertNull(AlarmSchedule.step(single, single.deadlineMillis, utc, false).pending)
  }
}
