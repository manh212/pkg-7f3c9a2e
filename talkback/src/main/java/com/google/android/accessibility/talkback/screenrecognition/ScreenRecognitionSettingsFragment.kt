package com.google.android.accessibility.talkback.screenrecognition

import android.os.Bundle
import androidx.preference.ListPreference
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.preference.base.TalkbackBaseFragment

class ScreenRecognitionSettingsFragment : TalkbackBaseFragment(R.xml.screen_recognition_preferences) {
  override fun getTitle(): CharSequence = getString(R.string.title_screen_recognition)

  override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
    super.onCreatePreferences(savedInstanceState, rootKey)
    findPreference<ListPreference>("pref_screen_recognition_method")?.summaryProvider =
      ListPreference.SimpleSummaryProvider.getInstance()
  }
}
