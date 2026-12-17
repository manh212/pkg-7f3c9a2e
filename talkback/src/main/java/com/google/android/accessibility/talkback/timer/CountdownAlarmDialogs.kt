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
import android.content.Intent
import android.view.ContextThemeWrapper
import android.view.KeyEvent
import android.view.WindowManager
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.notifications.NotificationReader
import com.google.android.accessibility.talkback.timer.CountdownAlarm.Entry
import com.google.android.accessibility.utils.Performance.EventId
import com.google.android.accessibility.utils.output.FeedbackItem
import com.google.android.accessibility.utils.output.SpeechController
import com.google.android.accessibility.utils.output.SpeechController.SpeakOptions
import com.google.android.accessibility.utils.output.SpeechControllerImpl

object CountdownAlarmDialogs {

  private var ringingDialog: AlertDialog? = null

  @JvmStatic
  fun showAdd(context: Context, speaker: SpeechControllerImpl?, eventId: EventId) {
    val launched =
      runCatching {
        context.startActivity(
          Intent(context, CountdownAlarmDialogActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
      }.isSuccess
    if (launched) return
    showOverlay(buildAddDialog(context, speaker, eventId))
  }

  internal fun showAddInContext(context: Context, onSaved: () -> Unit = {}) {
    val form = AlarmForm(context)
    val dialog =
      AlertDialog.Builder(context)
        .setTitle(R.string.shortcut_add_countdown_alarm)
        .setView(form.view)
        .setNegativeButton(android.R.string.cancel, null)
        .setPositiveButton(R.string.countdown_alarm_add, null)
        .create()
    dialog.setOnShowListener {
      form.name.requestFocus()
      dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
        val request = form.submit { NotificationReader.addCountdownAlarm(it) }
        if (request != null) {
          dialog.dismiss()
          Toast.makeText(context, AlarmLabels.confirmation(context, request), Toast.LENGTH_LONG).show()
          onSaved()
        }
      }
    }
    dialog.window?.setSoftInputMode(
      WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE or
        WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
    )
    if (context !is Activity) showOverlay(dialog) else dialog.show()
  }

  internal fun showEditInContext(context: Context, entry: Entry, onSaved: () -> Unit = {}) {
    val form = AlarmForm(context).apply { prefill(entry) }
    val dialog =
      AlertDialog.Builder(context)
        .setTitle("Sửa báo thức")
        .setView(form.view)
        .setNegativeButton(android.R.string.cancel, null)
        .setPositiveButton("Lưu", null)
        .create()
    dialog.setOnShowListener {
      dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
        val request = form.submit { NotificationReader.updateCountdownAlarm(entry.id, it) }
        if (request != null) {
          dialog.dismiss()
          Toast.makeText(context, AlarmLabels.confirmation(context, request), Toast.LENGTH_LONG).show()
          onSaved()
        }
      }
    }
    if (context !is Activity) showOverlay(dialog) else dialog.show()
  }

  internal fun buildAddDialog(
    context: Context,
    speaker: SpeechControllerImpl?,
    eventId: EventId,
  ): AlertDialog {
    val form = AlarmForm(context)
    val dialog =
      AlertDialog.Builder(context)
        .setTitle(R.string.shortcut_add_countdown_alarm)
        .setView(form.view)
        .setNegativeButton(android.R.string.cancel, null)
        .setPositiveButton(R.string.countdown_alarm_add, null)
        .create()
    dialog.setOnShowListener {
      form.name.requestFocus()
      dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
        val request = form.submit { NotificationReader.addCountdownAlarm(it) }
        if (request != null) {
          val confirmation = AlarmLabels.confirmation(context, request)
          dialog.dismiss()
          if (speaker == null) {
            Toast.makeText(context, confirmation, Toast.LENGTH_LONG).show()
          } else {
            speaker.speak(
              confirmation,
              eventId,
              SpeakOptions.create()
                .setQueueMode(SpeechController.QUEUE_MODE_INTERRUPT)
                .setFlags(FeedbackItem.FLAG_NO_HISTORY or FeedbackItem.FLAG_FORCE_FEEDBACK_ALL),
            )
          }
        }
      }
    }
    dialog.window?.setSoftInputMode(
      WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE or
        WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
    )
    return dialog
  }

  /** Shows compact ringing overlay with Stop and Snooze (5/10/15m) + volume keys. */
  internal fun showRinging(context: Context, entry: Entry) {
    runCatching { ringingDialog?.dismiss() }
    val title = AlarmLabels.title(context, entry)
    val options = arrayOf("Dừng", "Báo lại 5 phút", "Báo lại 10 phút", "Báo lại 15 phút")
    val dialog =
      AlertDialog.Builder(ContextThemeWrapper(context, R.style.TalkbackBaseTheme))
        .setTitle(title)
        .setCancelable(false)
        .setItems(options) { d, which ->
          d.dismiss()
          ringingDialog = null
          when (which) {
            0 -> NotificationReader.dismissCountdownAlarm()
            1 -> NotificationReader.snoozeCountdownAlarm(5)
            2 -> NotificationReader.snoozeCountdownAlarm(10)
            3 -> NotificationReader.snoozeCountdownAlarm(15)
          }
        }
        .create()
    dialog.setOnKeyListener { d, keyCode, event ->
      if (event.action == KeyEvent.ACTION_DOWN) {
        when (keyCode) {
          KeyEvent.KEYCODE_VOLUME_UP -> {
            d.dismiss()
            ringingDialog = null
            NotificationReader.snoozeCountdownAlarm(5)
            return@setOnKeyListener true
          }
          KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.KEYCODE_BACK -> {
            d.dismiss()
            ringingDialog = null
            NotificationReader.dismissCountdownAlarm()
            return@setOnKeyListener true
          }
        }
      }
      false
    }
    ringingDialog = dialog
    runCatching { showOverlay(dialog) }
  }

  @JvmStatic
  fun showRunning(context: Context, speaker: SpeechControllerImpl?, eventId: EventId) {
    val running = NotificationReader.countdownAlarms()
    if (running.isEmpty()) {
      speak(context, speaker, eventId, R.string.countdown_alarm_none_running)
      return
    }
    val now = System.currentTimeMillis()
    val labels =
      running
        .map { entry ->
          AlarmLabels.title(context, entry) + ", " + AlarmLabels.summary(context, entry, now)
        }
        .toTypedArray()
    val listDialog =
      AlertDialog.Builder(context)
        .setTitle(R.string.countdown_alarm_running_category)
        .setItems(labels) { _, which ->
          val entry = running[which]
          val toggle = if (entry.enabled) "Tắt" else "Bật"
          val actions = arrayOf(toggle, "Sửa", "Xóa")
          val actionDlg = AlertDialog.Builder(context)
            .setTitle(AlarmLabels.title(context, entry))
            .setItems(actions) { _, a ->
              when (a) {
                0 -> NotificationReader.setCountdownAlarmEnabled(entry.id, !entry.enabled)
                1 -> showEditInContext(context, entry)
                2 -> NotificationReader.cancelCountdownAlarm(entry.id)
              }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .create()
          showOverlay(actionDlg)
        }
        .setNegativeButton(android.R.string.cancel, null)
        .create()
    showOverlay(listDialog)
  }

  fun durationSeconds(hours: String, minutes: String, seconds: String): Long? {
    val h = if (hours.isBlank()) 0 else hours.toIntOrNull() ?: return null
    val m = if (minutes.isBlank()) 0 else minutes.toIntOrNull() ?: return null
    val s = if (seconds.isBlank()) 0 else seconds.toIntOrNull() ?: return null
    if (h !in 0..99 || m !in 0..59 || s !in 0..59) return null
    val total = h * 3600L + m * 60L + s
    return if (total > 0) total else null
  }

  private fun showOverlay(dialog: AlertDialog) {
    dialog.window?.setType(WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY)
    dialog.show()
  }

  private fun speak(
    context: Context,
    speaker: SpeechControllerImpl?,
    eventId: EventId,
    textResource: Int,
  ) {
    speaker?.speak(
      context.getString(textResource),
      eventId,
      SpeakOptions.create()
        .setQueueMode(SpeechController.QUEUE_MODE_INTERRUPT)
        .setFlags(FeedbackItem.FLAG_NO_HISTORY or FeedbackItem.FLAG_FORCE_FEEDBACK_ALL),
    )
  }
}
