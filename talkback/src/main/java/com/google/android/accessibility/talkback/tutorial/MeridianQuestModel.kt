package com.google.android.accessibility.talkback.tutorial

import androidx.annotation.StringRes

data class SettingsTourTopic(
  val keyFragment: String,
  @StringRes val narrationRes: Int,
)
