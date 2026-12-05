package com.google.android.accessibility.talkback.assistantvoice

import android.content.Context
import com.google.android.accessibility.utils.SharedPreferencesUtils

object AssistantVoicePrefs {
  const val PREF_ENABLED = "pref_assistant_voice_enabled"
  const val PREF_PROMPTED = "pref_assistant_voice_prompted"

  @JvmStatic
  fun isEnabled(context: Context): Boolean =
    SharedPreferencesUtils.getSharedPreferences(context).getBoolean(PREF_ENABLED, false)

  @JvmStatic
  fun setEnabled(context: Context, enabled: Boolean) {
    SharedPreferencesUtils.getSharedPreferences(context)
      .edit()
      .putBoolean(PREF_ENABLED, enabled)
      .apply()
  }

  @JvmStatic
  fun isPrompted(context: Context): Boolean =
    SharedPreferencesUtils.getSharedPreferences(context).getBoolean(PREF_PROMPTED, false)

  @JvmStatic
  fun markPrompted(context: Context) {
    SharedPreferencesUtils.getSharedPreferences(context)
      .edit()
      .putBoolean(PREF_PROMPTED, true)
      .apply()
  }
}
