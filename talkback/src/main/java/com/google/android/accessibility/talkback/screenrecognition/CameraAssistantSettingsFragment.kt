package com.google.android.accessibility.talkback.screenrecognition

import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import androidx.preference.Preference
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.preference.base.TalkbackBaseFragment
import com.google.android.accessibility.talkback.recognition.DescriptionTarget
import com.google.android.accessibility.talkback.recognition.LiveRecognition
import com.google.android.accessibility.talkback.recognition.LiveRecognitionActivity
import com.google.android.accessibility.talkback.recognition.RecognitionMode
import com.google.android.accessibility.talkback.recognition.ScreenAssistant
import com.google.android.accessibility.talkback.recognition.showDescriptionSettings

class CameraAssistantSettingsFragment : TalkbackBaseFragment(R.xml.camera_assistant_preferences) {
  private var descriptionDialog: AlertDialog? = null

  override fun onStop() {
    descriptionDialog?.dismiss()
    descriptionDialog = null
    super.onStop()
  }

  override fun getTitle(): CharSequence = getText(R.string.title_pref_camera_assistant)

  override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
    super.onCreatePreferences(savedInstanceState, rootKey)
    findPreference<Preference>("pref_camera_assistant_open")?.setOnPreferenceClickListener {
      val ctx = requireContext()
      startActivity(
        Intent(ctx, LiveRecognitionActivity::class.java)
          .putExtra(LiveRecognitionActivity.EXTRA_MODE, RecognitionMode.CAMERA_ASSISTANT.name)
          .putExtra(LiveRecognitionActivity.EXTRA_CAMERA_ASSISTANT_ONLY, true)
      )
      true
    }
    findPreference<Preference>("pref_camera_assistant_settings")?.setOnPreferenceClickListener {
      if (descriptionDialog == null) {
        val ctx = requireContext()
        ScreenAssistant.stopForSettings(ctx)
        LiveRecognition.stopCameraAssistant()
        descriptionDialog = showDescriptionSettings(ctx, DescriptionTarget.CAMERA) {
          descriptionDialog = null
        }
      }
      true
    }
  }
}
