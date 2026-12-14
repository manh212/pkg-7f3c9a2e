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

import android.content.Context
import android.content.Intent
import android.view.WindowManager
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.notifications.NotificationReader
import com.google.android.accessibility.utils.Performance.EventId
import com.google.android.accessibility.utils.output.FeedbackItem
import com.google.android.accessibility.utils.output.SpeechController
import com.google.android.accessibility.utils.output.SpeechController.SpeakOptions
import com.google.android.accessibility.utils.output.SpeechControllerImpl

/** Add or cancel a countdown or recurring alarm from an assigned action. */
object CountdownAlarmDialogs {

  @JvmStatic
  fun showAdd(context: Context, speaker: SpeechControllerImpl?, eventId: EventId) {
    val launched =
      runCatching {
        context.startActivity(
          Intent(context, CountdownAlarmDialogActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
      }.isSuccess
    if (launched) {
      return
    }
    showOverlay(buildAddDialog(context, speaker, eventId))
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

  /** Opens the list of alarms still to fire; choosing one offers to cancel it. */
  @JvmStatic
  fun showRunning(context: Context, speaker: SpeechControllerImpl?, eventId: EventId) {
    val now = System.currentTimeMillis()
    val running = NotificationReader.countdownAlarms().filter { it.deadlineMillis > now }
    if (running.isEmpty()) {
      speak(context, speaker, eventId, R.string.countdown_alarm_none_running)
      return
    }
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
          val label = AlarmLabels.title(context, entry)
          val confirmDialog =
            AlertDialog.Builder(context)
              .setMessage(context.getString(R.string.countdown_alarm_cancel_confirm, label))
              .setNegativeButton(android.R.string.cancel, null)
              .setPositiveButton(R.string.countdown_alarm_cancel_action) { _, _ ->
                NotificationReader.cancelCountdownAlarm(entry.id)
                if (NotificationReader.countdownAlarms().any { it.deadlineMillis > now }) {
                  showRunning(context, speaker, eventId)
                }
              }
              .create()
          showOverlay(confirmDialog)
        }
        .setNegativeButton(android.R.string.cancel, null)
        .create()
    showOverlay(listDialog)
  }

  /**
   * The typed countdown in seconds, or null when it is not usable: hours up to 99, minutes
   * and seconds up to 59, and the whole longer than zero. Empty fields count as zero.
   */
  fun durationSeconds(hours: String, minutes: String, seconds: String): Long? {
    val h = if (hours.isBlank()) 0 else hours.toIntOrNull() ?: return null
    val m = if (minutes.isBlank()) 0 else minutes.toIntOrNull() ?: return null
    val s = if (seconds.isBlank()) 0 else seconds.toIntOrNull() ?: return null
    if (h !in 0..99 || m !in 0..59 || s !in 0..59) return null
    val total = h * 3600L + m * 60L + s
    return if (total > 0) total else null
  }

  /**
   * Shows a dialog as an accessibility overlay. These dialogs are opened from the
   * accessibility service, whose context has no window token: a plain show() throws
   * BadTokenException and kills the process, so the overlay type is set first, exactly as
   * the clipboard history dialog does.
   */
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
