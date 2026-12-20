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

import android.content.SharedPreferences
import android.os.Bundle
import android.text.format.DateFormat
import androidx.appcompat.app.AlertDialog
import androidx.preference.ListPreference
import androidx.preference.Preference
import androidx.preference.PreferenceCategory
import androidx.preference.PreferenceGroup
import androidx.preference.SwitchPreferenceCompat
import com.google.android.accessibility.talkback.notifications.ExactAlarmSettingsRow
import com.google.android.accessibility.talkback.notifications.NotificationReader
import com.google.android.accessibility.talkback.notifications.SpokenSchedules
import com.google.android.accessibility.talkback.speech.VoiceProfileNames
import com.google.android.accessibility.utils.output.VoiceProfiles
import com.google.android.accessibility.utils.SharedPreferencesUtils
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.notifications.NotificationCodeFragment
import com.google.android.accessibility.talkback.notifications.NotificationXmlFragment
import java.util.Date

/**
 * The timers' door: the exact-alarm warning while that access is missing, and the way into
 * the speaking clock's settings and the stopwatch's, which are separate from each other.
 */
class TimerSettingsFragment :
  NotificationXmlFragment(R.xml.timer_preferences, R.string.title_pref_clock_stopwatch) {

  override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
    super.onCreatePreferences(savedInstanceState, rootKey)
    findPreference<Preference>(ExactAlarmSettingsRow.KEY)?.let {
      ExactAlarmSettingsRow.bind(it, requireContext())
    }
  }

  override fun onResume() {
    super.onResume()
    findPreference<Preference>(ExactAlarmSettingsRow.KEY)?.let {
      ExactAlarmSettingsRow.refresh(it, requireContext())
    }
  }
}

/** The speaking clock: when it speaks, what it says, and the voice it says it with. */
class SpokenClockSettingsFragment :
  NotificationXmlFragment(R.xml.spoken_clock_preferences, R.string.spoken_clock_title) {

  private val soundChooser = TimerSoundChooser(this, TimerSounds.Slot.CLOCK)

  override fun onPause() {
    soundChooser.stopPreview()
    super.onPause()
  }

  override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
    super.onCreatePreferences(savedInstanceState, rootKey)
    val prefs = SharedPreferencesUtils.getSharedPreferences(requireContext())
    findPreference<Preference>(TimerSounds.Slot.CLOCK.key)?.let { soundChooser.bind(it) }
    findPreference<SwitchPreferenceCompat>(SpokenSchedules.KEY_CLOCK_ENABLED)?.let {
      it.isChecked = SpokenSchedules.clockEnabled(prefs)
    }
    findPreference<ListPreference>(SpokenSchedules.KEY_CLOCK_INTERVAL)?.let {
      it.value = SpokenSchedules.clockIntervalMinutes(prefs).toString()
    }
    bindVoiceChoice(TimerSpeechSettings.KEY_PROFILE) { TimerSpeechSettings.profileId(it) }
    findPreference<Preference>("pref_notification_clock_hours_screen")?.let { hours ->
      fun updateSummary() {
        val selected = SpokenSchedules.selectedHours(prefs)
        hours.summary =
          when (selected.size) {
            0 -> getString(R.string.timer_clock_hours_off)
            24 -> getString(R.string.timer_clock_hours_all)
            else -> getString(R.string.timer_clock_hours_count, selected.size)
          }
      }
      updateSummary()
      hours.setOnPreferenceClickListener {
        val labels = (0..23).map { getString(R.string.timer_clock_hour_label, it) }.toTypedArray()
        val selected =
          if (prefs.contains(SpokenSchedules.KEY_CLOCK_HOURS))
            SpokenSchedules.selectedHours(prefs)
          else SpokenSchedules.ALL_CLOCK_HOURS
        val checked = BooleanArray(24) { it in selected }
        val ctx = requireContext()
        val dlg = AlertDialog.Builder(ctx)
          .setTitle(R.string.timer_clock_hours_title)
          .setMultiChoiceItems(labels, checked) { _, position, isChecked ->
            checked[position] = isChecked
          }
          .setNeutralButton("Chọn nhanh", null)
          .setNegativeButton(android.R.string.cancel, null)
          .setPositiveButton(android.R.string.ok) { _, _ ->
            prefs.edit().putStringSet(
              SpokenSchedules.KEY_CLOCK_HOURS,
              (0..23).filter { checked[it] }.map { it.toString() }.toSet()
            ).apply()
            updateSummary()
          }
          .create()
        dlg.setOnShowListener {
          dlg.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
            val presets = arrayOf("Tất cả", "Bỏ chọn tất cả", "Giờ hành chính (8–18h)", "Ban ngày (6–22h)")
            AlertDialog.Builder(ctx)
              .setItems(presets) { _, which ->
                for (h in 0..23) {
                  val on = when (which) {
                    0 -> true
                    1 -> false
                    2 -> h in 8..18
                    else -> h in 6..22
                  }
                  checked[h] = on
                  dlg.listView.setItemChecked(h, on)
                }
              }
              .show()
          }
        }
        dlg.show()
        true
      }
    }
    findPreference<Preference>("pref_notification_clock_days_screen")?.let { daysPref ->
      val dayNames = resources.getStringArray(R.array.alarm_editor_weekdays)
      fun updateDaysSummary() {
        val mask = SpokenSchedules.clockDaysMask(prefs)
        daysPref.summary = when (mask) {
          SpokenSchedules.ALL_DAYS_MASK -> "Cả tuần"
          0b0011111 -> "T2–T6"
          0b1100000 -> "T7–CN"
          0 -> "Tắt"
          else -> dayNames.indices.filter { mask and (1 shl it) != 0 }.joinToString(", ") { dayNames[it] }
        }
      }
      updateDaysSummary()
      daysPref.setOnPreferenceClickListener {
        val mask = SpokenSchedules.clockDaysMask(prefs)
        val checked = BooleanArray(7) { mask and (1 shl it) != 0 }
        val dlg = AlertDialog.Builder(requireContext())
          .setTitle("Ngày trong tuần")
          .setMultiChoiceItems(dayNames, checked) { _, idx, on -> checked[idx] = on }
          .setNeutralButton("T2–T6", null)
          .setNegativeButton("T7–CN", null)
          .setPositiveButton(android.R.string.ok) { _, _ ->
            val newMask = checked.indices.filter { checked[it] }.sumOf { 1 shl it }
            prefs.edit().putInt(SpokenSchedules.KEY_CLOCK_DAYS_MASK, newMask).apply()
            updateDaysSummary()
          }
          .create()
        dlg.setOnShowListener {
          dlg.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
            for (i in 0..6) { checked[i] = i < 5; dlg.listView.setItemChecked(i, checked[i]) }
          }
          dlg.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener {
            for (i in 0..6) { checked[i] = i >= 5; dlg.listView.setItemChecked(i, checked[i]) }
          }
        }
        dlg.show()
        true
      }
    }
  }
}

/** The stopwatch: its reminders, its signals, and the voice it speaks with. */
class StopwatchSettingsFragment :
  NotificationXmlFragment(R.xml.stopwatch_preferences, R.string.stopwatch_title) {

  private val soundChooser = TimerSoundChooser(this, TimerSounds.Slot.STOPWATCH)
  private val startSoundChooser = TimerSoundChooser(this, TimerSounds.Slot.STOPWATCH_START)
  private val stopSoundChooser = TimerSoundChooser(this, TimerSounds.Slot.STOPWATCH_STOP)

  override fun onPause() {
    soundChooser.stopPreview()
    startSoundChooser.stopPreview()
    stopSoundChooser.stopPreview()
    super.onPause()
  }

  override fun onCreate(savedInstanceState: Bundle?) {
    val prefs = SharedPreferencesUtils.getSharedPreferences(requireContext())
    if (prefs.contains(Stopwatch.KEY_INTERVAL_SLIDER)) {
      // The reminder interval is a list now: the slider's last value becomes the list's,
      // and the slider's key goes away so the list's key is the only one.
      prefs.edit()
        .putString(
          Stopwatch.KEY_INTERVAL_MINUTES,
          Stopwatch.intervalMinutes(requireContext()).toString(),
        )
        .remove(Stopwatch.KEY_INTERVAL_SLIDER)
        .apply()
    }
    super.onCreate(savedInstanceState)
  }

  override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
    super.onCreatePreferences(savedInstanceState, rootKey)
    val prefs = SharedPreferencesUtils.getSharedPreferences(requireContext())
    findPreference<Preference>(TimerSounds.Slot.STOPWATCH.key)?.let { soundChooser.bind(it) }
    findPreference<Preference>(TimerSounds.Slot.STOPWATCH_START.key)?.let { startSoundChooser.bind(it) }
    findPreference<Preference>(TimerSounds.Slot.STOPWATCH_STOP.key)?.let { stopSoundChooser.bind(it) }
    findPreference<ListPreference>(Stopwatch.KEY_INTERVAL_MINUTES)?.let {
      it.value = Stopwatch.intervalMinutes(requireContext()).toString()
    }
    bindVoiceChoice(TimerSpeechSettings.KEY_STOPWATCH_PROFILE) {
      TimerSpeechSettings.stopwatchProfileId(it)
    }
    findPreference<ListPreference>(TimerSpeechSettings.KEY_STOPWATCH_STREAM)?.let {
      it.value = TimerSpeechSettings.stopwatchStreamValue(prefs)
    }
  }
}

/**
 * The countdown alarms: the ones still to fire, with how each rings and the voice it speaks
 * with. Alarms are added from the assignable action, not from here; this page lists them so
 * each can be cancelled, and holds the settings.
 */
class CountdownAlarmSettingsFragment :
  NotificationXmlFragment(R.xml.countdown_alarm_preferences, R.string.countdown_alarm_title) {

  private val soundChooser = TimerSoundChooser(this, TimerSounds.Slot.COUNTDOWN)

  override fun onPause() {
    soundChooser.stopPreview()
    super.onPause()
  }
  private var runningCategory: PreferenceCategory? = null
  private var accessRow: Preference? = null

  override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
    super.onCreatePreferences(savedInstanceState, rootKey)
    val prefs = SharedPreferencesUtils.getSharedPreferences(requireContext())
    findPreference<Preference>(TimerSounds.Slot.COUNTDOWN.key)?.let { soundChooser.bind(it) }
    bindVoiceChoice(TimerSpeechSettings.KEY_COUNTDOWN_PROFILE) {
      TimerSpeechSettings.countdownProfileId(it)
    }
    findPreference<ListPreference>(TimerSpeechSettings.KEY_COUNTDOWN_STREAM)?.let {
      it.value = TimerSpeechSettings.countdownStreamValue(prefs)
    }
    val category =
      PreferenceCategory(requireContext()).apply {
        order = -100
        title = getString(R.string.countdown_alarm_running_category)
      }
    preferenceScreen.addPreference(category)
    runningCategory = category
    accessRow = Preference(requireContext()).apply {
      isPersistent = false
      isIconSpaceReserved = false
      order = -101
      preferenceScreen.addPreference(this)
    }
    refreshRingingAccess()
    showRunningAlarms()
  }

  override fun onResume() {
    super.onResume()
    refreshRingingAccess()
    showRunningAlarms()
  }

  private fun refreshRingingAccess() {
    val row = accessRow ?: return
    val access = RingingAlarmUi.missingAccess(requireContext())
    row.isVisible = access != null
    if (access != null) {
      row.title = getString(access.first)
      row.setOnPreferenceClickListener {
        runCatching { startActivity(access.second) }
        true
      }
    }
  }

  /** Lists the alarms still to fire; choosing one offers to cancel it. */
  private fun showRunningAlarms() {
    val category = runningCategory ?: return
    val context = requireContext()
    category.removeAll()
    category.addPreference(
      Preference(context).apply {
        isPersistent = false
        title = "Thêm báo thức mới"
        setOnPreferenceClickListener {
          CountdownAlarmDialogs.showAddInContext(context) { showRunningAlarms() }
          true
        }
      }
    )
    val now = System.currentTimeMillis()
    val running = CountdownAlarm.alarms(context)
    if (running.isEmpty()) {
      category.addPreference(
        Preference(context).apply {
          isSelectable = false
          title = getString(R.string.countdown_alarm_none_running)
        }
      )
      return
    }
    for (entry in running) {
      val label = AlarmLabels.title(context, entry)
      category.addPreference(
        Preference(context).apply {
          isPersistent = false
          title = label
          summary = AlarmLabels.summary(context, entry, now)
          setOnPreferenceClickListener {
            val toggle = if (entry.enabled) "Tắt" else "Bật"
            AlertDialog.Builder(context)
              .setTitle(label)
              .setItems(arrayOf(toggle, "Sửa", "Xóa")) { _, which ->
                when (which) {
                  0 -> {
                    NotificationReader.setCountdownAlarmEnabled(entry.id, !entry.enabled)
                    showRunningAlarms()
                  }
                  1 -> CountdownAlarmDialogs.showEditInContext(context, entry) { showRunningAlarms() }
                  2 -> {
                    NotificationReader.cancelCountdownAlarm(entry.id)
                    showRunningAlarms()
                  }
                }
              }
              .setNegativeButton(android.R.string.cancel, null)
              .show()
            true
          }
        }
      )
    }
  }
}

/** Fills a voice-profile list with the profiles on the phone and shows the one in effect. */
private fun NotificationXmlFragment.bindVoiceChoice(
  key: String,
  currentId: (SharedPreferences) -> String,
) {
  val prefs = SharedPreferencesUtils.getSharedPreferences(requireContext())
  findPreference<ListPreference>(key)?.let { voiceChoice ->
    val ids = VoiceProfiles.ids(prefs)
    voiceChoice.entries =
      (listOf(getString(R.string.timer_voice_default)) +
        ids.map { VoiceProfileNames.nameOf(requireContext(), prefs, it) }).toTypedArray()
    voiceChoice.entryValues = (listOf("") + ids).toTypedArray()
    voiceChoice.value = currentId(prefs)
    voiceChoice.summary = voiceChoice.entry ?: getString(R.string.timer_voice_default)
    voiceChoice.setOnPreferenceChangeListener { preference, value ->
      val id = value as String
      preference.summary =
        if (id.isEmpty()) getString(R.string.timer_voice_default)
        else VoiceProfileNames.nameOf(requireContext(), prefs, id)
      true
    }
  }
}

/** Timer history: the stopwatch runs that have finished, with when each started and ran for. */
class StopwatchHistoryFragment : NotificationCodeFragment(R.string.stopwatch_history_title) {

  override fun build(screen: PreferenceGroup) {
    val context = requireContext()
    val entries = Stopwatch.history(context)
    if (entries.isNotEmpty()) {
      val (today, week, month) = Stopwatch.computeStats(entries)
      val statsCat = PreferenceCategory(context).also {
        it.title = "Thống kê"
        it.isIconSpaceReserved = false
        screen.addPreference(it)
      }
      fun fmt(s: Stopwatch.PeriodStats): String {
        val base = "${s.count} ca · ${Stopwatch.formatElapsed(context, s.totalDurationMillis)}"
        return if (s.totalIncome > 0L) "$base · ${s.totalIncome}" else base
      }
      statsCat.information("Hôm nay", fmt(today))
      statsCat.information("Tuần này", fmt(week))
      statsCat.information("Tháng này", fmt(month))
      screen.action(getString(R.string.stopwatch_history_clear)) {
        AlertDialog.Builder(context)
          .setMessage("Xóa toàn bộ lịch sử?")
          .setNegativeButton(android.R.string.cancel, null)
          .setPositiveButton("Xóa") { _, _ ->
            Stopwatch.clearHistory(context)
            view?.post { rebuild() }
          }
          .show()
      }
    }
    val list = screen.category(R.string.stopwatch_history_title)
    if (entries.isEmpty()) {
      list.information(getString(R.string.stopwatch_history_empty))
      return
    }
    val date = DateFormat.getDateFormat(context)
    val time = DateFormat.getTimeFormat(context)
    for (entry in entries) {
      val started = Date(entry.startedAtMillis)
      list.information(
        "${date.format(started)}, ${time.format(started)}",
        Stopwatch.formatElapsed(context, entry.durationMillis),
      )
    }
  }
}
