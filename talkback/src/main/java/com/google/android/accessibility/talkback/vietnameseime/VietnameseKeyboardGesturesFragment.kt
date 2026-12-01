package com.google.android.accessibility.talkback.vietnameseime

import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.preference.base.TalkBackPreferenceFragment

class VietnameseKeyboardGesturesFragment :
  TalkBackPreferenceFragment(R.xml.vietnamese_keyboard_gestures_preferences) {

  override fun getTitle(): CharSequence = getText(R.string.vietnamese_ime_gestures)
}
