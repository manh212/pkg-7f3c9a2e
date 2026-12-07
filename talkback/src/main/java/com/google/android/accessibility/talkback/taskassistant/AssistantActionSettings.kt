package com.google.android.accessibility.talkback.taskassistant

import android.content.Context
import com.google.android.accessibility.utils.SharedPreferencesUtils

object AssistantActionSettings {
  const val PREF_CONFIRM_IMPORTANT = "pref_assistant_confirm_before_send"

  @JvmStatic
  fun confirmationsEnabled(context: Context): Boolean =
    SharedPreferencesUtils.getSharedPreferences(context).getBoolean(PREF_CONFIRM_IMPORTANT, true)
}
