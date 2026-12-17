package com.google.android.accessibility.talkback.timer

import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.accessibility.talkback.R

class RingingAlarmActivity : AppCompatActivity() {
  private var presentation: RingingAlarmUi.Presentation? = null
  private val close: () -> Unit = { finish() }

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    supportActionBar?.hide()
    onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
      override fun handleOnBackPressed() {
        presentation?.act(null)
      }
    })
    showOccurrence(intent)
  }

  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    if (RingingAlarmUi.forActivity(intent) != null || presentation == null) {
      setIntent(intent)
      showOccurrence(intent)
    }
  }

  override fun onDestroy() {
    presentation?.closeListeners?.remove(close)
    presentation = null
    super.onDestroy()
  }

  private fun showOccurrence(intent: Intent) {
    presentation?.closeListeners?.remove(close)
    val item = RingingAlarmUi.forActivity(intent).also { presentation = it }
    if (item == null) {
      finish()
      return
    }
    item.closeListeners.add(close)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
      setShowWhenLocked(true)
      setTurnScreenOn(true)
    } else {
      @Suppress("DEPRECATION")
      window.addFlags(
        WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
          WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON,
      )
    }

    val padding = (24 * resources.displayMetrics.density).toInt()
    val column = LinearLayout(this).apply {
      orientation = LinearLayout.VERTICAL
    }
    column.addView(TextView(this).apply {
      text = item.title
      textSize = 24f
      ViewCompat.setAccessibilityHeading(this, true)
    })
    fun addAction(label: CharSequence, minutes: Int?) {
      column.addView(Button(this).apply {
        text = label
        isAllCaps = false
        setOnClickListener { item.act(minutes) }
      })
    }
    addAction(getText(R.string.countdown_ringing_cancel), null)
    for (minutes in RingingAlarmUi.snoozeMinutes) {
      addAction(getString(R.string.countdown_ringing_snooze_minutes, minutes), minutes)
    }
    val content = ScrollView(this).apply {
      isFillViewport = true
      addView(column)
    }
    ViewCompat.setOnApplyWindowInsetsListener(content) { _, insets ->
      val bars = insets.getInsets(
        WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout(),
      )
      column.setPadding(padding + bars.left, padding + bars.top, padding + bars.right, padding + bars.bottom)
      insets
    }
    column.setPadding(padding, padding, padding, padding)
    setContentView(content)
  }

  override fun dispatchKeyEvent(event: KeyEvent): Boolean =
    when (event.keyCode) {
      KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_VOLUME_DOWN -> {
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
          presentation?.act(if (event.keyCode == KeyEvent.KEYCODE_VOLUME_UP) 5 else null)
        }
        true
      }
      else -> super.dispatchKeyEvent(event)
    }
}
