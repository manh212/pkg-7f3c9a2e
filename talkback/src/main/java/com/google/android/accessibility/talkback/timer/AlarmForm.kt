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

import android.app.Activity
import android.content.Context
import android.text.InputType
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.notifications.TimerPermissionChecks
import com.google.android.accessibility.talkback.timer.CountdownAlarm.Mode
import com.google.android.accessibility.talkback.timer.CountdownAlarm.Request
import com.google.android.accessibility.talkback.timer.CountdownAlarm.Result
import java.time.LocalDateTime

/** The same editor is used in the normal activity (including Braille IMEs) and the service overlay. */
internal class AlarmForm(private val context: Context) {
  private val padding = (16 * context.resources.displayMetrics.density).toInt()
  private val content = LinearLayout(context).apply {
    orientation = LinearLayout.VERTICAL
    setPadding(padding, padding / 2, padding, padding / 2)
  }
  val view = ScrollView(context).apply { addView(content) }
  private val modes = context.resources.getStringArray(R.array.alarm_editor_modes)
  private val weekdays = context.resources.getStringArray(R.array.alarm_editor_weekdays)
  private val next = LocalDateTime.now().plusMinutes(1)
  private var mode = Mode.COUNTDOWN
  private var weekly = next.dayOfWeek.value - 1
  private var monthDay = next.dayOfMonth
  private var selected = 0
  private var rings = CountdownAlarm.repeats(context)
  private val presets = listOf(1, 5, 10)
  private var interval: Int? = 1

  val name = field(content, R.string.countdown_alarm_name_title, InputType.TYPE_CLASS_TEXT)
  private val schedule = button()
  private val duration = row()
  private val hours = field(duration, R.string.countdown_alarm_hours_title)
  private val minutes = field(duration, R.string.countdown_alarm_minutes_title)
  private val seconds = field(duration, R.string.countdown_alarm_seconds_title)
  private val clock = row()
  private val hour = field(clock, R.string.alarm_editor_hour).apply { setText(next.hour.toString()) }
  private val minute = field(clock, R.string.alarm_editor_minute).apply { setText(next.minute.toString()) }
  private val day = button()
  private val skip = TextView(context).apply {
    setText(R.string.alarm_editor_month_skip)
    content.addView(this)
  }
  private val count = button()
  private val gap = button()
  private val custom = field(content, R.string.alarm_editor_gap_minutes)
  private val error = TextView(context).apply {
    visibility = View.GONE
    accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    content.addView(this)
  }
  private val settings = button().apply {
    visibility = View.GONE
    setText(R.string.alarm_editor_settings)
    setOnClickListener { TimerPermissionChecks.openExactAlarmSettings(context) }
  }

  init {
    schedule.setOnClickListener {
      pick(R.string.alarm_editor_schedule, modes, mode.ordinal) { mode = Mode.values()[it] }
    }
    day.setOnClickListener {
      when (mode) {
        Mode.WEEKLY -> pick(R.string.alarm_editor_weekly_day, weekdays, weekly) { weekly = it }
        Mode.MONTHLY -> pick(R.string.alarm_editor_month_day, numbers(31), monthDay - 1) { monthDay = it + 1 }
        Mode.CUSTOM -> chooseWeekdays()
        else -> Unit
      }
    }
    count.setOnClickListener {
      pick(R.string.alarm_editor_count, numbers(10), rings - 1) { rings = it + 1 }
    }
    gap.setOnClickListener {
      val options = presets.map { minutesText(context, it) } + context.getString(R.string.alarm_editor_custom)
      val index = interval?.let { presets.indexOf(it) } ?: presets.size
      pick(R.string.alarm_editor_interval, options.toTypedArray(), index) { interval = presets.getOrNull(it) }
    }
    update()
  }

  private fun update() {
    schedule.label(R.string.alarm_editor_schedule, modes[mode.ordinal])
    duration.showWhen(mode == Mode.COUNTDOWN)
    clock.showWhen(mode != Mode.COUNTDOWN)
    day.showWhen(mode == Mode.WEEKLY || mode == Mode.MONTHLY || mode == Mode.CUSTOM)
    when (mode) {
      Mode.WEEKLY -> day.label(R.string.alarm_editor_weekly_day, weekdays[weekly])
      Mode.MONTHLY -> day.label(R.string.alarm_editor_month_day, monthDay.toString())
      Mode.CUSTOM -> day.label(
        R.string.alarm_editor_custom_days,
        selectedDays(weekdays, selected).ifEmpty { context.getString(R.string.alarm_editor_select_days) },
      )
      else -> Unit
    }
    skip.showWhen(mode == Mode.MONTHLY && monthDay > 28)
    count.label(R.string.alarm_editor_count, rings.toString())
    gap.showWhen(rings > 1)
    gap.label(
      R.string.alarm_editor_interval,
      interval?.let { minutesText(context, it) } ?: context.getString(R.string.alarm_editor_custom),
    )
    (custom.parent as View).showWhen(rings > 1 && interval == null)
    error.visibility = View.GONE
    settings.visibility = View.GONE
  }

  /** Never validate or submit a hidden control, even after switching back and forth. */
  fun submit(save: (Request) -> Result): Request? {
    val countdown = mode == Mode.COUNTDOWN
    val durationSeconds =
      if (countdown) {
        CountdownAlarmDialogs.durationSeconds(
          hours.text.toString(), minutes.text.toString(), seconds.text.toString(),
        ) ?: run {
          val target = when {
            hours.text.isNotBlank() && hours.number(0..99) == null -> hours
            minutes.text.isNotBlank() && minutes.number(0..59) == null -> minutes
            seconds.text.isNotBlank() && seconds.number(0..59) == null -> seconds
            else -> hours
          }
          return invalid(R.string.countdown_alarm_invalid, target)
        }
      } else 0L
    val h = if (countdown) 0 else hour.number(0..23) ?: return invalid(R.string.alarm_editor_invalid_clock, hour)
    val m = if (countdown) 0 else minute.number(0..59) ?: return invalid(R.string.alarm_editor_invalid_clock, minute)
    val mask =
      when (mode) {
        Mode.WEEKLY -> 1 shl weekly
        Mode.CUSTOM ->
          if (selected != 0) selected else return invalid(R.string.alarm_editor_invalid_days, day)
        else -> 0
      }
    val spacing =
      if (rings == 1) 1
      else interval ?: custom.number(1..120) ?: return invalid(R.string.alarm_editor_invalid_gap, custom)
    val request = Request(
      name = name.text.toString().trim(),
      mode = mode,
      durationMillis = durationSeconds * 1000L,
      hour = h,
      minute = m,
      daysMask = mask,
      dayOfMonth = if (mode == Mode.MONTHLY) monthDay else 1,
      ringCount = rings,
      intervalMinutes = spacing,
    )
    return when (save(request)) {
      Result.EXACT -> request
      Result.INVALID -> invalid(R.string.alarm_editor_invalid)
      Result.UNAVAILABLE -> invalid(R.string.alarm_editor_unavailable)
      Result.EXACT_PERMISSION_REQUIRED -> invalid(R.string.alarm_editor_permission)
    }
  }

  private fun EditText.number(range: IntRange) = text.toString().toIntOrNull()?.takeIf { it in range }

  private fun invalid(message: Int, target: View? = null): Nothing? {
    settings.showWhen(message == R.string.alarm_editor_permission)
    // Place the live message beside its field so it stays readable above the keyboard.
    content.removeView(error)
    var anchor = target ?: settings
    while (anchor.parent is View && anchor.parent !== content) anchor = anchor.parent as View
    content.addView(error, content.indexOfChild(anchor))
    target?.requestFocus()
    error.visibility = View.VISIBLE
    error.setText(message)
    view.post {
      val group = error.parent as? LinearLayout ?: return@post
      val index = group.indexOfChild(error)
      if (index >= 0) view.smoothScrollTo(0, error.top)
    }
    return null
  }

  private fun row() = LinearLayout(context).also { content.addView(it) }

  private fun field(parent: LinearLayout, title: Int, type: Int = InputType.TYPE_CLASS_NUMBER): EditText {
    val column = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    if (parent === content) parent.addView(column)
    else parent.addView(column, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
    val edit = EditText(context).apply {
      id = View.generateViewId()
      inputType = type
      isSingleLine = true
      setSelectAllOnFocus(true)
    }
    column.addView(TextView(context).apply {
      setText(title)
      labelFor = edit.id
    })
    column.addView(edit)
    return edit
  }

  private fun button() = Button(context).apply {
    isAllCaps = false
    content.addView(this, LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
  }

  private fun Button.label(title: Int, value: String) {
    text = context.getString(R.string.alarm_editor_choice, context.getString(title), value)
  }

  private fun View.showWhen(visible: Boolean) {
    visibility = if (visible) View.VISIBLE else View.GONE
  }

  private fun numbers(size: Int) = Array(size) { (it + 1).toString() }

  private fun pick(title: Int, options: Array<String>, index: Int, applyChoice: (Int) -> Unit) {
    AlertDialog.Builder(context)
      .setTitle(title)
      .setSingleChoiceItems(options, index) { dialog, which ->
        applyChoice(which)
        update()
        dialog.dismiss()
      }
      .setNegativeButton(android.R.string.cancel, null)
      .create()
      .showPicker()
  }

  private fun chooseWeekdays() {
    val checked = BooleanArray(7) { selected and (1 shl it) != 0 }
    AlertDialog.Builder(context)
      .setTitle(R.string.alarm_editor_custom_days)
      .setMultiChoiceItems(weekdays, checked) { _, index, value -> checked[index] = value }
      .setNegativeButton(android.R.string.cancel, null)
      .setPositiveButton(android.R.string.ok) { _, _ ->
        selected = checked.indices.filter { checked[it] }.sumOf { 1 shl it }
        update()
      }
      .create()
      .showPicker()
  }

  private fun AlertDialog.showPicker() {
    if (this@AlarmForm.context !is Activity) {
      window?.setType(WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY)
    }
    show()
  }
}

private fun minutesText(context: Context, value: Int) =
  if (value == 1) context.getString(R.string.alarm_editor_one_minute)
  else context.getString(R.string.alarm_editor_minutes, value)

private fun selectedDays(days: Array<String>, mask: Int) =
  days.indices.filter { mask and (1 shl it) != 0 }.joinToString(", ") { days[it] }

/** The quick list and the settings list describe the same schedule, including unnamed alarms. */
internal object AlarmLabels {
  private fun schedule(
    context: Context,
    mode: Mode,
    duration: Long,
    hour: Int,
    minute: Int,
    days: Int,
    monthDay: Int,
  ): String {
    if (mode == Mode.COUNTDOWN) return Stopwatch.formatElapsed(context, duration)
    val title = context.resources.getStringArray(R.array.alarm_editor_modes)[mode.ordinal]
    val repeat =
      when (mode) {
        Mode.WEEKLY, Mode.CUSTOM ->
          selectedDays(context.resources.getStringArray(R.array.alarm_editor_weekdays), days)
        Mode.MONTHLY -> context.getString(R.string.alarm_editor_monthly, monthDay)
        else -> title
      }
    return "%02d:%02d, %s".format(hour, minute, repeat)
  }

  private fun details(context: Context, rings: Int, interval: Int, left: Int): String {
    val count =
      if (left in 1 until rings) context.getString(R.string.alarm_editor_rings_remaining, left, rings)
      else context.getString(R.string.alarm_editor_times, rings)
    if (rings <= 1) return count
    val spacing =
      if (interval == 0) context.getString(R.string.alarm_editor_legacy)
      else context.getString(R.string.alarm_editor_gap, minutesText(context, interval))
    return "$count, $spacing"
  }

  fun confirmation(context: Context, request: Request): String = with(request) {
    val whenText =
      schedule(context, mode, durationMillis, hour, minute, daysMask, dayOfMonth)
    val text = listOf(name, whenText, details(context, ringCount, intervalMinutes, ringCount))
      .filter { it.isNotBlank() }.joinToString(", ")
    context.getString(R.string.alarm_editor_success, text)
  }

  fun title(context: Context, entry: CountdownAlarm.Entry): String = with(entry) {
    val whenText = schedule(context, mode, durationMillis, hour, minute, daysMask, dayOfMonth)
    if (name.isEmpty()) whenText else "$name, $whenText"
  }

  fun summary(context: Context, entry: CountdownAlarm.Entry, now: Long): String = with(entry) {
    val remaining =
      context.getString(
        R.string.countdown_alarm_remaining,
        Stopwatch.formatElapsed(context, (deadlineMillis - now).coerceAtLeast(0L)),
      )
    remaining + ", " + details(context, ringCount, intervalMinutes, remainingRings)
  }
}
