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
import android.app.DatePickerDialog
import android.content.Context
import android.text.InputType
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.notifications.TimerPermissionChecks
import com.google.android.accessibility.talkback.timer.CountdownAlarm.Entry
import com.google.android.accessibility.talkback.timer.CountdownAlarm.Mode
import com.google.android.accessibility.talkback.timer.CountdownAlarm.Request
import com.google.android.accessibility.talkback.timer.CountdownAlarm.Result
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Compact alarm editor: defaults to ONCE (HH:mm, auto today/tomorrow). */
internal class AlarmForm(private val context: Context) {
  private val padding = (14 * context.resources.displayMetrics.density).toInt()
  private val content = LinearLayout(context).apply {
    orientation = LinearLayout.VERTICAL
    setPadding(padding, padding / 2, padding, padding / 2)
  }
  val view = ScrollView(context).apply { addView(content) }
  private val modes = context.resources.getStringArray(R.array.alarm_editor_modes)
  private val weekdays = context.resources.getStringArray(R.array.alarm_editor_weekdays)
  private val profileLabels = arrayOf("Mặc định", "Chuông nhẹ", "Chuông mạnh", "Chỉ rung", "Đọc giọng")
  private val next = LocalDateTime.now().plusMinutes(1)

  private var mode = Mode.ONCE
  private var weekly = next.dayOfWeek.value - 1
  private var monthDay = next.dayOfMonth
  private var selected = 0b0011111 // Mon-Fri default when switching to CUSTOM
  private var chosenDate: LocalDate = LocalDate.now()
  private var rings = CountdownAlarm.repeats(context)
  private val presets = listOf(1, 5, 10)
  private var interval: Int? = 1
  private var soundProfile = CountdownAlarm.PROFILE_DEFAULT

  val name = field(content, R.string.countdown_alarm_name_title, InputType.TYPE_CLASS_TEXT)
  private val schedule = button()
  private val clock = row()
  private val hour = field(clock, R.string.alarm_editor_hour).apply { setText(next.hour.toString()) }
  private val minute = field(clock, R.string.alarm_editor_minute).apply { setText(next.minute.toString()) }
  private val duration = row()
  private val hours = field(duration, R.string.countdown_alarm_hours_title)
  private val minutes = field(duration, R.string.countdown_alarm_minutes_title)
  private val seconds = field(duration, R.string.countdown_alarm_seconds_title)
  private val quickDurationRow = buildQuickDurationRow()
  private val day = button()
  private val profileBtn = button()
  private val loopUntilStopped = CheckBox(context).apply {
    text = "Kêu lặp đến khi dừng"
    content.addView(this)
  }
  private val ascendingCheck = CheckBox(context).apply {
    text = "Tăng dần âm lượng"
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
        Mode.ONCE_AT -> pickDate()
        else -> Unit
      }
    }
    profileBtn.setOnClickListener {
      pick("Âm thanh", profileLabels, soundProfile) { soundProfile = it }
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

  fun prefill(entry: Entry) {
    name.setText(entry.name)
    mode = entry.mode
    if (entry.mode == Mode.COUNTDOWN) {
      val totalSec = entry.durationMillis / 1000L
      hours.setText((totalSec / 3600).toString())
      minutes.setText(((totalSec % 3600) / 60).toString())
      seconds.setText((totalSec % 60).toString())
    } else {
      hour.setText(entry.hour.toString())
      minute.setText(entry.minute.toString())
    }
    when (entry.mode) {
      Mode.WEEKLY -> {
        val bit = (0..6).firstOrNull { entry.daysMask and (1 shl it) != 0 } ?: 0
        weekly = bit
      }
      Mode.CUSTOM -> selected = entry.daysMask
      Mode.MONTHLY -> monthDay = entry.dayOfMonth
      Mode.ONCE_AT -> if (entry.dateEpochDay >= 0L) chosenDate = LocalDate.ofEpochDay(entry.dateEpochDay)
      else -> Unit
    }
    rings = entry.ringCount
    interval = if (entry.intervalMinutes in presets) entry.intervalMinutes else null
    if (interval == null && entry.intervalMinutes > 0) custom.setText(entry.intervalMinutes.toString())
    soundProfile = entry.soundProfile
    loopUntilStopped.isChecked = entry.ringUntilStopped
    ascendingCheck.isChecked = entry.ascendingVolume
    update()
  }

  private fun buildQuickDurationRow(): View {
    val scroll = HorizontalScrollView(context)
    val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
    val items = listOf("1p" to 1, "3p" to 3, "5p" to 5, "10p" to 10, "15p" to 15, "30p" to 30, "1g" to 60)
    for ((label, mins) in items) {
      val b = Button(context).apply {
        text = label
        isAllCaps = false
        setOnClickListener {
          hours.setText((mins / 60).toString())
          minutes.setText((mins % 60).toString())
          seconds.setText("0")
        }
      }
      row.addView(b)
    }
    scroll.addView(row)
    content.addView(scroll)
    return scroll
  }

  private fun update() {
    schedule.label(R.string.alarm_editor_schedule, modes[mode.ordinal])
    val isCountdown = mode == Mode.COUNTDOWN
    duration.showWhen(isCountdown)
    quickDurationRow.showWhen(isCountdown)
    clock.showWhen(!isCountdown)
    day.showWhen(mode == Mode.WEEKLY || mode == Mode.MONTHLY || mode == Mode.CUSTOM || mode == Mode.ONCE_AT)
    when (mode) {
      Mode.WEEKLY -> day.label(R.string.alarm_editor_weekly_day, weekdays[weekly])
      Mode.MONTHLY -> day.label(R.string.alarm_editor_month_day, monthDay.toString())
      Mode.CUSTOM -> day.label(
        R.string.alarm_editor_custom_days,
        selectedDays(weekdays, selected).ifEmpty { context.getString(R.string.alarm_editor_select_days) },
      )
      Mode.ONCE_AT -> day.text = "Ngày: ${chosenDate.format(DateTimeFormatter.ofPattern("dd/MM/yyyy"))}"
      else -> Unit
    }
    profileBtn.text = "Âm thanh: ${profileLabels[soundProfile]}"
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
    val epochDay = if (mode == Mode.ONCE_AT) chosenDate.toEpochDay() else -1L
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
      dateEpochDay = epochDay,
      enabled = true,
      soundProfile = soundProfile,
      ringUntilStopped = loopUntilStopped.isChecked,
      ascendingVolume = ascendingCheck.isChecked,
    )
    return when (save(request)) {
      Result.EXACT -> request
      Result.INVALID -> invalid(R.string.alarm_editor_invalid)
      Result.UNAVAILABLE -> invalid(R.string.alarm_editor_unavailable)
      Result.EXACT_PERMISSION_REQUIRED -> invalid(R.string.alarm_editor_permission)
    }
  }

  private fun pickDate() {
    val dlg = DatePickerDialog(
      context,
      { _, y, mo, d ->
        chosenDate = LocalDate.of(y, mo + 1, d)
        update()
      },
      chosenDate.year,
      chosenDate.monthValue - 1,
      chosenDate.dayOfMonth,
    )
    if (context !is Activity) {
      dlg.window?.setType(WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY)
    }
    dlg.show()
  }

  private fun EditText.number(range: IntRange) = text.toString().toIntOrNull()?.takeIf { it in range }

  private fun invalid(message: Int, target: View? = null): Nothing? {
    settings.showWhen(message == R.string.alarm_editor_permission)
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

  private fun pick(title: Any, options: Array<String>, index: Int, applyChoice: (Int) -> Unit) {
    runCatching {
      val uiCtx = if (context is Activity) context else android.view.ContextThemeWrapper(context, R.style.TalkbackBaseTheme)
      val builder = AlertDialog.Builder(uiCtx)
      if (title is Int) builder.setTitle(title) else builder.setTitle(title.toString())
      builder.setSingleChoiceItems(options, index) { dialog, which ->
        applyChoice(which)
        update()
        dialog.dismiss()
      }.setNegativeButton(android.R.string.cancel, null).create().showPicker()
    }
  }

  private fun chooseWeekdays() {
    runCatching {
      val uiCtx = if (context is Activity) context else android.view.ContextThemeWrapper(context, R.style.TalkbackBaseTheme)
      val checked = BooleanArray(7) { selected and (1 shl it) != 0 }
      val dlg = AlertDialog.Builder(uiCtx)
        .setTitle(R.string.alarm_editor_custom_days)
        .setMultiChoiceItems(weekdays, checked) { _, index, value -> checked[index] = value }
        .setNeutralButton("T2–T6", null)
        .setNegativeButton("T7–CN", null)
        .setPositiveButton(android.R.string.ok) { _, _ ->
          selected = checked.indices.filter { checked[it] }.sumOf { 1 shl it }
          update()
        }
        .create()
      dlg.setOnShowListener {
        dlg.getButton(AlertDialog.BUTTON_NEUTRAL)?.setOnClickListener {
          for (i in 0..6) {
            checked[i] = i < 5
            dlg.listView.setItemChecked(i, checked[i])
          }
        }
        dlg.getButton(AlertDialog.BUTTON_NEGATIVE)?.setOnClickListener {
          for (i in 0..6) {
            checked[i] = i >= 5
            dlg.listView.setItemChecked(i, checked[i])
          }
        }
      }
      dlg.showPicker()
    }
  }

  private fun AlertDialog.showPicker() {
    if (this@AlarmForm.context !is Activity) {
      window?.setType(WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY)
    }
    runCatching { show() }
  }
}

private fun minutesText(context: Context, value: Int) =
  if (value == 1) context.getString(R.string.alarm_editor_one_minute)
  else context.getString(R.string.alarm_editor_minutes, value)

private fun selectedDays(days: Array<String>, mask: Int) =
  days.indices.filter { mask and (1 shl it) != 0 }.joinToString(", ") { days[it] }

internal object AlarmLabels {
  private fun schedule(
    context: Context,
    mode: Mode,
    duration: Long,
    hour: Int,
    minute: Int,
    days: Int,
    monthDay: Int,
    dateEpochDay: Long = -1L,
  ): String {
    if (mode == Mode.COUNTDOWN) return Stopwatch.formatElapsed(context, duration)
    if (mode == Mode.ONCE) {
      val now = System.currentTimeMillis()
      val zone = ZoneId.systemDefault()
      val target = Instant.ofEpochMilli(AlarmSchedule.nextOnce(hour, minute, now, zone)).atZone(zone).toLocalDate()
      val dayLabel = if (target == LocalDate.now(zone)) "hôm nay" else "ngày mai"
      return "%02d:%02d, %s".format(hour, minute, dayLabel)
    }
    if (mode == Mode.ONCE_AT && dateEpochDay >= 0L) {
      val dateStr = LocalDate.ofEpochDay(dateEpochDay).format(DateTimeFormatter.ofPattern("dd/MM"))
      return "%02d:%02d, %s".format(hour, minute, dateStr)
    }
    val modeLabels = context.resources.getStringArray(R.array.alarm_editor_modes)
    val title = modeLabels.getOrElse(mode.ordinal) { mode.name }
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
      schedule(context, mode, durationMillis, hour, minute, daysMask, dayOfMonth, dateEpochDay)
    val text = listOf(name, whenText, details(context, ringCount, intervalMinutes, ringCount))
      .filter { it.isNotBlank() }.joinToString(", ")
    context.getString(R.string.alarm_editor_success, text)
  }

  fun title(context: Context, entry: Entry): String = with(entry) {
    val whenText = schedule(context, mode, durationMillis, hour, minute, daysMask, dayOfMonth, dateEpochDay)
    val state = if (!enabled) " (Đã tắt)" else ""
    (if (name.isEmpty()) whenText else "$name, $whenText") + state
  }

  fun summary(context: Context, entry: Entry, now: Long): String = with(entry) {
    if (!enabled) return "Đã tắt"
    val remaining =
      context.getString(
        R.string.countdown_alarm_remaining,
        Stopwatch.formatElapsed(context, (deadlineMillis - now).coerceAtLeast(0L)),
      )
    remaining + ", " + details(context, ringCount, intervalMinutes, remainingRings)
  }
}
