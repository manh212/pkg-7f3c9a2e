package com.google.android.accessibility.talkback.screenrecognition

import android.app.AlertDialog
import android.os.Bundle
import androidx.preference.ListPreference
import androidx.preference.Preference
import androidx.preference.SwitchPreferenceCompat
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.preference.base.TalkbackBaseFragment
import com.google.android.accessibility.talkback.recognition.DescriptionTarget
import com.google.android.accessibility.talkback.recognition.ScreenAssistant
import com.google.android.accessibility.talkback.recognition.showDescriptionSettings
import com.google.android.accessibility.utils.SharedPreferencesUtils

class ScreenRecognitionSettingsFragment : TalkbackBaseFragment(R.xml.screen_recognition_preferences) {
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

  override fun getTitle(): CharSequence = getString(R.string.title_screen_recognition)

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
    val method = findPreference<ListPreference>("pref_screen_recognition_method")
    method?.summaryProvider = ListPreference.SimpleSummaryProvider.getInstance()
    val ocrSettings = findPreference<Preference>("pref_screen_recognition_ocr_settings")
    method?.setOnPreferenceChangeListener { _, value ->
      val useAi = value == "ai"
      ocrSettings?.isVisible = !useAi
      findPreference<Preference>("screen_recognition_privacy")?.isVisible = useAi
      true
    }
    val useAi =
      SharedPreferencesUtils.getSharedPreferences(requireContext())
        .getString("pref_screen_recognition_method", "ocr") == "ai"
    ocrSettings?.isVisible = !useAi
    findPreference<Preference>("screen_recognition_privacy")?.isVisible = useAi
  }
}
