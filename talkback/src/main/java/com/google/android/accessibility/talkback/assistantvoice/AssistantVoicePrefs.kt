package com.google.android.accessibility.talkback.assistantvoice

import android.content.Context
import android.os.Bundle
import com.google.android.accessibility.utils.output.FailoverTextToSpeech
import com.google.android.accessibility.utils.output.SpeechController
import com.google.android.accessibility.utils.output.SpeechControllerImpl
import com.google.android.accessibility.utils.SharedPreferencesUtils

object AssistantVoicePrefs {
  const val PREF_ENABLED = "pref_assistant_voice_enabled"
  const val PREF_PROMPTED = "pref_assistant_voice_prompted"

  const val PREF_STREAM = "pref_assistant_voice_stream"

  @JvmStatic
  fun stream(context: Context): String {
    val prefs = SharedPreferencesUtils.getSharedPreferences(context)
    AssistantAudioChannelMigration.ensureMigrated(prefs)
    return prefs.getString(PREF_STREAM, null)
      ?.takeIf { it in FailoverTextToSpeech.STREAM_VALUES }
      ?: FailoverTextToSpeech.STREAM_VALUE_MEDIA
  }

  @JvmStatic
  fun usage(context: Context, owner: String?): Int = FailoverTextToSpeech.audioUsageForStream(
    FailoverTextToSpeech.audioStreamForValue(
      if (owner == AssistantVoiceSpeaker.OWNER_ASSISTANT) stream(context)
      else FailoverTextToSpeech.STREAM_VALUE_ACCESSIBILITY))

  @JvmStatic
  fun speechOptions(context: Context, options: SpeechController.SpeakOptions): SpeechController.SpeakOptions {
    val params = options.mSpeechParams?.let { Bundle(it) } ?: Bundle()
    params.putString(SpeechControllerImpl.SPEECH_PARAM_AUDIO_STREAM, stream(context))
    return options.setSpeechParams(params)
  }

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
