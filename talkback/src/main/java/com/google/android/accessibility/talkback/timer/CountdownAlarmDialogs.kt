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
import android.content.Context
import android.content.Intent
import android.view.WindowManager
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.TalkBackService
import com.google.android.accessibility.talkback.notifications.NotificationReader
import com.google.android.accessibility.talkback.timer.CountdownAlarm.Entry
import com.google.android.accessibility.utils.Performance.EventId
import com.google.android.accessibility.utils.output.FeedbackItem
import com.google.android.accessibility.utils.output.SpeechController
import com.google.android.accessibility.utils.output.SpeechController.SpeakOptions
import com.google.android.accessibility.utils.output.SpeechControllerImpl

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
    if (launched) return
    showOverlay(context, buildAddDialog(context, speaker, eventId), hasEditText = true)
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
    if (context !is Activity) showOverlay(context, dialog, hasEditText = true) else dialog.show()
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
    if (context !is Activity) showOverlay(context, dialog, hasEditText = true, cacheFocus = false) else dialog.show()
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
    var openingActionDialog = false
    val listDialog =
      AlertDialog.Builder(context)
        .setTitle(R.string.countdown_alarm_running_category)
        .setItems(labels) { _, which ->
          openingActionDialog = true
          val entry = running[which]
          val toggle = if (entry.enabled) "Tắt" else "Bật"
          val actions = arrayOf(toggle, "Sửa", "Xóa")
          var openingEditDialog = false
          val actionDlg = AlertDialog.Builder(context)
            .setTitle(AlarmLabels.title(context, entry))
            .setItems(actions) { _, a ->
              when (a) {
                0 -> NotificationReader.setCountdownAlarmEnabled(entry.id, !entry.enabled)
                1 -> {
                  openingEditDialog = true
                  showEditInContext(context, entry)
                }
                2 -> NotificationReader.cancelCountdownAlarm(entry.id)
              }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .create()
          showOverlay(
            context,
            actionDlg,
            hasEditText = false,
            cacheFocus = false,
            shouldRestoreOnDismiss = { !openingEditDialog },
          )
        }
        .setNegativeButton(android.R.string.cancel, null)
        .create()
    showOverlay(
      context,
      listDialog,
      hasEditText = false,
      cacheFocus = true,
      shouldRestoreOnDismiss = { !openingActionDialog },
    )
  }

  fun durationSeconds(hours: String, minutes: String, seconds: String): Long? {
    val h = if (hours.isBlank()) 0 else hours.toIntOrNull() ?: return null
    val m = if (minutes.isBlank()) 0 else minutes.toIntOrNull() ?: return null
    val s = if (seconds.isBlank()) 0 else seconds.toIntOrNull() ?: return null
    if (h !in 0..99 || m !in 0..59 || s !in 0..59) return null
    val total = h * 3600L + m * 60L + s
    return if (total > 0) total else null
  }

  private fun showOverlay(
    context: Context,
    dialog: AlertDialog,
    hasEditText: Boolean = false,
    cacheFocus: Boolean = true,
    shouldRestoreOnDismiss: () -> Boolean = { true },
  ) {
    val talkBack = context as? TalkBackService
    if (cacheFocus) {
      talkBack?.cacheFocusForDialog(null)
    }
    talkBack?.registerDialog(dialog, hasEditText)
    dialog.setOnDismissListener {
      talkBack?.unregisterDialog(dialog)
      if (shouldRestoreOnDismiss()) {
        talkBack?.restoreFocusOnNextWindow()
      }
    }
    dialog.window?.setType(WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY)
    try {
      dialog.show()
    } catch (e: RuntimeException) {
      talkBack?.unregisterDialog(dialog)
    }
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
