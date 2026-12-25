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
import android.view.ContextThemeWrapper
import android.view.WindowManager
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.TalkBackService
import com.google.android.accessibility.talkback.notifications.NotificationReader
import com.google.android.accessibility.talkback.timer.CountdownAlarm.Entry
import com.google.android.accessibility.utils.Performance.EventId
import com.google.android.accessibility.utils.material.MaterialComponentUtils
import com.google.android.accessibility.utils.output.FeedbackItem
import com.google.android.accessibility.utils.output.SpeechController
import com.google.android.accessibility.utils.output.SpeechController.SpeakOptions
import com.google.android.accessibility.utils.output.SpeechControllerImpl
import com.google.android.libraries.accessibility.utils.log.LogUtils

object CountdownAlarmDialogs {
  private const val TAG = "CountdownAlarmDialogs"

  private fun themedContext(context: Context): Context =
    if (context is Activity) context else ContextThemeWrapper(context, R.style.TalkbackBaseTheme)

  private fun dialogBuilder(context: Context): AlertDialog.Builder =
    MaterialComponentUtils.alertDialogBuilder(themedContext(context))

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
    runCatching {
      showOverlay(context, buildAddDialog(context, speaker, eventId), hasEditText = true)
    }.onFailure { e ->
      LogUtils.e(TAG, "Failed to open add-alarm dialog: %s", e.message)
    }
  }

  internal fun showAddInContext(context: Context, onSaved: () -> Unit = {}) {
    val uiContext = themedContext(context)
    val form = AlarmForm(uiContext)
    val dialog =
      dialogBuilder(uiContext)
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
          Toast.makeText(uiContext, AlarmLabels.confirmation(uiContext, request), Toast.LENGTH_LONG).show()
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
    if (context !is Activity) {
      val launched =
        runCatching {
          context.startActivity(
            Intent(context, CountdownAlarmDialogActivity::class.java)
              .putExtra(CountdownAlarmDialogActivity.EXTRA_EDIT_ALARM_ID, entry.id)
              .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
          )
        }.isSuccess
      if (launched) return
    }
    runCatching {
      val dialog = buildEditDialog(context, entry, onSaved)
      if (context !is Activity) showOverlay(context, dialog, hasEditText = true, cacheFocus = false) else dialog.show()
    }.onFailure { e ->
      LogUtils.e(TAG, "Failed to open edit-alarm dialog: %s", e.message)
    }
  }

  internal fun buildEditDialog(
    context: Context,
    entry: Entry,
    onSaved: () -> Unit = {},
  ): AlertDialog {
    val uiContext = themedContext(context)
    val form = AlarmForm(uiContext).apply { prefill(entry) }
    val dialog =
      dialogBuilder(uiContext)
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
          Toast.makeText(uiContext, AlarmLabels.confirmation(uiContext, request), Toast.LENGTH_LONG).show()
          onSaved()
        }
      }
    }
    dialog.window?.setSoftInputMode(
      WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE or
        WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
    )
    return dialog
  }

  internal fun buildAddDialog(
    context: Context,
    speaker: SpeechControllerImpl?,
    eventId: EventId,
  ): AlertDialog {
    val uiContext = themedContext(context)
    val form = AlarmForm(uiContext)
    val dialog =
      dialogBuilder(uiContext)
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
          val confirmation = AlarmLabels.confirmation(uiContext, request)
          dialog.dismiss()
          if (speaker == null) {
            Toast.makeText(uiContext, confirmation, Toast.LENGTH_LONG).show()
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
    val running = CountdownAlarm.alarms(context)
    if (running.isEmpty()) {
      speak(context, speaker, eventId, R.string.countdown_alarm_none_running)
      return
    }
    runCatching {
      val now = System.currentTimeMillis()
      val labels =
        running
          .map { entry ->
            AlarmLabels.title(context, entry) + ", " + AlarmLabels.summary(context, entry, now)
          }
          .toTypedArray()
      var openingActionDialog = false
      val listDialog =
        dialogBuilder(context)
          .setTitle(R.string.countdown_alarm_running_category)
          .setItems(labels) { _, which ->
            openingActionDialog = true
            val entry = running[which]
            val toggle = if (entry.enabled) "Tắt" else "Bật"
            val actions = arrayOf(toggle, "Sửa", "Xóa")
            var openingEditDialog = false
            runCatching {
              val actionDlg =
                dialogBuilder(context)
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
            }.onFailure { e ->
              LogUtils.e(TAG, "Failed to open alarm action dialog: %s", e.message)
            }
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
    }.onFailure { e ->
      LogUtils.e(TAG, "Failed to open running alarms dialog: %s", e.message)
    }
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
      LogUtils.e(TAG, "Failed to show alarm overlay dialog: %s", e.message)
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
