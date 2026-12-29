package com.google.android.accessibility.talkback.tutorial

import android.os.Bundle
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.TalkBackService
import com.google.android.accessibility.utils.SharedPreferencesUtils

class FirstRunActivity : AppCompatActivity() {
  private lateinit var titleView: TextView
  private lateinit var messageView: TextView
  private lateinit var continueButton: Button
  private lateinit var yesButton: Button
  private lateinit var noButton: Button

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    setContentView(R.layout.activity_first_run)
    titleView = findViewById(R.id.first_run_title)
    messageView = findViewById(R.id.first_run_message)
    continueButton = findViewById(R.id.first_run_continue)
    yesButton = findViewById(R.id.first_run_yes)
    noButton = findViewById(R.id.first_run_no)
    continueButton.visibility = View.GONE
    yesButton.setOnClickListener { acceptTutorial() }
    noButton.setOnClickListener { declineTutorial() }
    onBackPressedDispatcher.addCallback(
      this,
      object : OnBackPressedCallback(true) {
        override fun handleOnBackPressed() {
          declineTutorial()
        }
      },
    )
    showQuestion()
  }

  private fun showQuestion() {
    titleView.setText(R.string.first_run_tutorial_question)
    messageView.visibility = View.GONE
    continueButton.visibility = View.GONE
    yesButton.visibility = View.VISIBLE
    noButton.visibility = View.VISIBLE
    titleView.post { titleView.performAccessibilityAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null) }
  }

  private fun acceptTutorial() {
    startActivity(MeridianTutorialActivity.intent(this))
    finish()
  }

  private fun declineTutorial() {
    val service = TalkBackService.getInstance()
    if (service != null) {
      service.onTutorialClosed()
    } else {
      SharedPreferencesUtils.getSharedPreferences(this)
        .edit()
        .putBoolean(TalkBackService.PREF_HAS_TRAINING_FINISHED, true)
        .apply()
    }
    finish()
  }
}
