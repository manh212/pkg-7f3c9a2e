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

import android.app.Activity
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.timer.CountdownAlarm.Mode
import com.google.android.accessibility.talkback.timer.CountdownAlarm.Result
import com.google.android.accessibility.utils.SharedPreferencesUtils
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AlarmFormTest {
  private lateinit var activity: Activity
  private lateinit var form: AlarmForm

  @Before
  fun setup() {
    activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    activity.setTheme(R.style.TalkbackBaseTheme)
    SharedPreferencesUtils.getSharedPreferences(activity)
      .edit().putString(CountdownAlarm.KEY_REPEATS, "3").commit()
    form = AlarmForm(activity)
    activity.setContentView(form.view)
  }

  private fun views(root: View = form.view): List<View> {
    if (root.visibility != View.VISIBLE) return emptyList()
    if (root !is ViewGroup) return listOf(root)
    return (0 until root.childCount).flatMap { views(root.getChildAt(it)) }
  }

  private fun edit(label: Int): EditText {
    val id = views().filterIsInstance<TextView>().single { it.text.toString() == activity.getString(label) }.labelFor
    assertTrue(id != View.NO_ID)
    return views().filterIsInstance<EditText>().single { it.id == id }
  }

  private fun picker(label: Int): AlertDialog {
    views().filterIsInstance<Button>().single {
      it.text.toString().startsWith(activity.getString(label))
    }.performClick()
    return ShadowDialog.getLatestDialog() as AlertDialog
  }

  private fun choose(label: Int, index: Int) {
    val list = picker(label).listView
    list.performItemClick(list.getChildAt(index), index, index.toLong())
    shadowOf(Looper.getMainLooper()).idle()
  }

  @Test
  fun labelledCountdown_hidesIntervalForOneRing_andDoesNotChangeSharedDefaults() {
    assertEquals(Mode.ONCE, form.submit { Result.EXACT }!!.mode)
    choose(R.string.alarm_editor_schedule, Mode.COUNTDOWN.ordinal)
    assertEquals(4, views().filterIsInstance<EditText>().size)
    edit(R.string.countdown_alarm_name_title).setText(" Tea ")
    edit(R.string.countdown_alarm_hours_title).setText("99")
    edit(R.string.countdown_alarm_minutes_title).setText("59")
    edit(R.string.countdown_alarm_seconds_title).setText("59")
    assertEquals(3, form.submit { Result.EXACT }!!.ringCount)
    choose(R.string.alarm_editor_count, 0)
    assertTrue(views().filterIsInstance<Button>().none {
      it.text.toString().startsWith(activity.getString(R.string.alarm_editor_interval))
    })
    val request = form.submit { Result.EXACT }!!
    assertEquals(Mode.COUNTDOWN, request.mode)
    assertEquals("Tea", request.name)
    assertEquals(359999000L, request.durationMillis)
    assertEquals(1, request.ringCount)
    assertEquals(3, CountdownAlarm.repeats(activity))
  }

  @Test
  fun daily_rejectsInvalidTimeAndGap_thenSubmitsTenRings() {
    choose(R.string.alarm_editor_schedule, Mode.DAILY.ordinal)
    edit(R.string.alarm_editor_hour).setText("24")
    edit(R.string.alarm_editor_minute).setText("00")
    assertNull(form.submit { error("invalid hour") })
    edit(R.string.alarm_editor_hour).setText("0")
    choose(R.string.alarm_editor_count, 9)
    choose(R.string.alarm_editor_interval, 1)
    assertEquals(5, form.submit { Result.EXACT }!!.intervalMinutes)
    choose(R.string.alarm_editor_interval, 3)
    for (value in listOf("", "0", "121")) {
      edit(R.string.alarm_editor_gap_minutes).setText(value)
      assertNull(form.submit { error("invalid gap") })
    }
    edit(R.string.alarm_editor_gap_minutes).setText("120")
    val request = form.submit { Result.EXACT }!!
    assertEquals(0, request.hour)
    assertEquals(0, request.minute)
    assertEquals(120, request.intervalMinutes)
    assertEquals(10, request.ringCount)
    assertEquals(0L, request.durationMillis)
  }

  @Test
  fun weeklyAndMonthly_doNotSubmitHiddenValues() {
    choose(R.string.alarm_editor_schedule, Mode.WEEKLY.ordinal)
    choose(R.string.alarm_editor_weekly_day, 6)
    assertEquals(64, form.submit { Result.EXACT }!!.daysMask)
    choose(R.string.alarm_editor_schedule, Mode.MONTHLY.ordinal)
    choose(R.string.alarm_editor_month_day, 30)
    val monthly = form.submit { Result.EXACT }!!
    assertEquals(31, monthly.dayOfMonth)
    assertEquals(0, monthly.daysMask)
    assertTrue(views().filterIsInstance<TextView>().none { it.text == activity.getString(R.string.alarm_editor_month_skip) })
    choose(R.string.alarm_editor_schedule, Mode.COUNTDOWN.ordinal)
    assertNull(form.submit { error("blank countdown") })
  }

  @Test
  fun customDays_requireSelection_andPreserveCheckedDaysWhenCancelled() {
    choose(R.string.alarm_editor_schedule, Mode.CUSTOM.ordinal)
    assertEquals(31, form.submit { Result.EXACT }!!.daysMask)
    val initial = picker(R.string.alarm_editor_custom_days)
    shadowOf(Looper.getMainLooper()).idle()
    initial.getButton(AlertDialog.BUTTON_NEUTRAL).performClick()
    for (index in 0..4) {
      assertTrue(initial.listView.isItemChecked(index))
      initial.listView.performItemClick(initial.listView.getChildAt(index), index, index.toLong())
    }
    initial.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
    shadowOf(Looper.getMainLooper()).idle()
    assertNull(form.submit { error("no selected days") })
    val dialog = picker(R.string.alarm_editor_custom_days)
    val list = dialog.listView
    for (index in listOf(0, 2, 6)) {
      list.performItemClick(list.getChildAt(index), index, index.toLong())
    }
    dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
    shadowOf(Looper.getMainLooper()).idle()
    val second = picker(R.string.alarm_editor_custom_days)
    second.listView.performItemClick(second.listView.getChildAt(0), 0, 0L)
    second.cancel()
    shadowOf(Looper.getMainLooper()).idle()
    assertEquals(69, form.submit { Result.EXACT }!!.daysMask)
  }

  @Test
  fun summaries_showLegacySecondsAndScheduledWeekdays() {
    val legacy = CountdownAlarm.Entry(1L, "", 60_000L, 60_000L)
    val summary = AlarmLabels.summary(activity, legacy, 0L)
    assertTrue(summary.contains(activity.getString(R.string.alarm_editor_legacy)))
    val scheduled = legacy.copy(
      mode = Mode.WEEKLY, hour = 7, minute = 30, daysMask = 2,
      ringCount = 3, intervalMinutes = 5, remainingRings = 2,
    )
    val day = activity.resources.getStringArray(R.array.alarm_editor_weekdays)[1]
    assertTrue(AlarmLabels.title(activity, scheduled).contains(day))
    val remaining = activity.getString(R.string.alarm_editor_rings_remaining, 2, 3)
    assertTrue(AlarmLabels.summary(activity, scheduled, 0L).contains(remaining))
  }

  @Test
  fun noFalseSuccess_whenPermissionOrEngineIsMissing() {
    choose(R.string.alarm_editor_schedule, Mode.COUNTDOWN.ordinal)
    edit(R.string.countdown_alarm_minutes_title).setText("5")
    assertNull(form.submit { Result.EXACT_PERMISSION_REQUIRED })
    assertTrue(views().filterIsInstance<Button>().any { it.text == activity.getString(R.string.alarm_editor_settings) })
    assertNull(form.submit { Result.UNAVAILABLE })
    assertNull(form.submit { Result.INVALID })
    assertNotNull(form.submit { Result.EXACT })
  }
}
