package com.google.android.accessibility.talkback.screenrecognition

import android.app.AlertDialog
import android.os.Bundle
import androidx.preference.Preference
import androidx.preference.SwitchPreferenceCompat
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.preference.base.TalkbackBaseFragment
import com.google.android.accessibility.talkback.recognition.DescriptionTarget
import com.google.android.accessibility.talkback.recognition.ScreenAssistant
import com.google.android.accessibility.talkback.recognition.showDescriptionSettings

class ScreenAssistantSettingsFragment : TalkbackBaseFragment(R.xml.screen_assistant_preferences) {
  private var descriptionDialog: AlertDialog? = null
  private var microphone: SwitchPreferenceCompat? = null

  override fun onStart() {
    super.onStart()
    microphone?.isChecked = ScreenAssistant.micEnabled
    ScreenAssistant.onMicChanged = { microphone?.isChecked = it }
  }

  override fun onStop() {
    ScreenAssistant.onMicChanged = null
    descriptionDialog?.dismiss()
    descriptionDialog = null
    super.onStop()
  }

  override fun getTitle(): CharSequence = "Trợ lý mô tả màn hình"

  override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
    super.onCreatePreferences(savedInstanceState, rootKey)
    microphone = findPreference<SwitchPreferenceCompat>("pref_screen_assistant_mic")?.apply {
      setOnPreferenceChangeListener { _, value ->
        if (ScreenAssistant.running) {
          ScreenAssistant.changeMic(value == true)
          ScreenAssistant.micEnabled == (value == true)
        } else true
      }
    }
    findPreference<Preference>("pref_screen_assistant")?.setOnPreferenceClickListener {
      val selected = microphone?.isChecked == true
      microphone?.isChecked = false
      ScreenAssistant.toggle(requireContext(), selected)
      true
    }
    findPreference<Preference>("pref_screen_assistant_settings")?.setOnPreferenceClickListener {
      if (descriptionDialog == null) {
        ScreenAssistant.stopForSettings(requireContext())
        descriptionDialog = showDescriptionSettings(requireContext(), DescriptionTarget.SCREEN) {
          descriptionDialog = null
        }
      }
      true
    }
  }
}
