package com.google.android.accessibility.talkback.timer

import android.os.Bundle
import android.os.SystemClock
import androidx.appcompat.app.AppCompatActivity
import com.google.android.accessibility.talkback.TalkBackService
import com.google.android.accessibility.talkback.notifications.NotificationReader
import com.google.android.accessibility.utils.Performance

/**
 * Translucent dialog host activity for adding or editing a countdown alarm.
 *
 * Running the input dialog inside a normal application window (TYPE_APPLICATION) instead of
 * TYPE_ACCESSIBILITY_OVERLAY ensures Android places soft keyboards — including full-screen
 * multi-touch Braille keyboards — above the dialog with full touch passthrough.
 */
class CountdownAlarmDialogActivity : AppCompatActivity() {

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    val editId = intent?.getLongExtra(EXTRA_EDIT_ALARM_ID, NO_ALARM_ID) ?: NO_ALARM_ID
    val dialog =
      if (editId != NO_ALARM_ID) {
        val entry = NotificationReader.countdownAlarms().firstOrNull { it.id == editId }
        if (entry == null) {
          finish()
          return
        }
        CountdownAlarmDialogs.buildEditDialog(this, entry)
      } else {
        val speaker = TalkBackService.getInstance()?.speechController
        val eventId =
          Performance.EventId(
            SystemClock.uptimeMillis(), Performance.EVENT_TYPE_ACCESSIBILITY, 0)
        CountdownAlarmDialogs.buildAddDialog(this, speaker, eventId)
      }
    dialog.setOnDismissListener {
      if (!isFinishing) {
        finish()
      }
    }
    dialog.show()
  }

  companion object {
    const val EXTRA_EDIT_ALARM_ID = "extra_edit_alarm_id"
    private const val NO_ALARM_ID = -1L
  }
}
