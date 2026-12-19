package com.google.android.accessibility.talkback.screenrecognition

import android.os.Bundle
import androidx.preference.ListPreference
import androidx.preference.Preference
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.preference.base.TalkbackBaseFragment

class ScreenRecognitionSettingsFragment : TalkbackBaseFragment(R.xml.screen_recognition_preferences) {
  override fun getTitle(): CharSequence = getString(R.string.title_screen_recognition)

  override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
    super.onCreatePreferences(savedInstanceState, rootKey)
    val method = findPreference<ListPreference>("pref_screen_recognition_method")
    val privacy = findPreference<Preference>("screen_recognition_privacy")
    val ocr = findPreference<Preference>("pref_ocr_settings_screen")
    method?.summaryProvider = ListPreference.SimpleSummaryProvider.getInstance()
    privacy?.isVisible = method?.value == "ai"
    ocr?.isVisible = method?.value != "ai"
    method?.setOnPreferenceChangeListener { _, value ->
      privacy?.isVisible = value == "ai"
      ocr?.isVisible = value != "ai"
      true
    }
  }
}
