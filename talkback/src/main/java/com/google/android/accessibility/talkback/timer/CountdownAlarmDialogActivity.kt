package com.google.android.accessibility.talkback.timer

import android.os.Bundle
import android.os.SystemClock
import androidx.appcompat.app.AppCompatActivity
import com.google.android.accessibility.talkback.TalkBackService
import com.google.android.accessibility.utils.Performance

/**
 * Translucent dialog host activity for adding a countdown alarm.
 *
 * Running the input dialog inside a normal application window (TYPE_APPLICATION) instead of
 * TYPE_ACCESSIBILITY_OVERLAY ensures Android places soft keyboards — including full-screen
 * multi-touch Braille keyboards — above the dialog with full touch passthrough.
 */
class CountdownAlarmDialogActivity : AppCompatActivity() {

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    val speaker = TalkBackService.getInstance()?.speechController
    val eventId =
      Performance.EventId(
        SystemClock.uptimeMillis(), Performance.EVENT_TYPE_ACCESSIBILITY, 0)
    val dialog = CountdownAlarmDialogs.buildAddDialog(this, speaker, eventId)
    dialog.setOnDismissListener {
      if (!isFinishing) {
        finish()
      }
    }
    dialog.show()
  }
}
