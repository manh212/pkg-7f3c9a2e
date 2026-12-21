/*
 * Copyright 2026 Meridian contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License"); you may not
 * use this file except in compliance with the License. You may obtain a copy of
 * the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS, WITHOUT
 * WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied. See the
 * License for the specific language governing permissions and limitations under
 * the License.
 */

package com.google.android.accessibility.talkback.preference.base

import android.content.Context
import android.content.res.Resources
import androidx.annotation.StringRes
import androidx.annotation.XmlRes
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.preference.PreferencesActivityUtils
import com.google.android.accessibility.utils.SharedPreferencesUtils
import com.google.android.accessibility.utils.material.A11yAlertDialogWrapper
import com.google.android.accessibility.utils.output.LowLatencyAudio
import org.xmlpull.v1.XmlPullParser

/**
 * Targeted reset actions for settings groups that can easily make navigation, commands, or speech
 * unusable when misconfigured, without wiping the rest of Meridian's user data.
 */
object SectionSettingsReset {
  private const val ANDROID_NAMESPACE = "http://schemas.android.com/apk/res/android"

  @JvmStatic
  fun bind(fragment: PreferenceFragmentCompat) {
    bindRow(
      fragment,
      key = "pref_reset_navigation_settings",
      titleRes = R.string.title_pref_reset_navigation_settings,
      messageRes = R.string.message_reset_navigation_settings,
      doneRes = R.string.reset_navigation_settings_done,
      action = ::resetNavigationSettings,
    )
    bindRow(
      fragment,
      key = "pref_reset_commands_shortcuts",
      titleRes = R.string.title_pref_reset_commands_shortcuts,
      messageRes = R.string.message_reset_commands_shortcuts,
      doneRes = R.string.reset_commands_shortcuts_done,
      action = ::resetCommandsAndShortcuts,
    )
    bindRow(
      fragment,
      key = "pref_reset_speech_audio_settings",
      titleRes = R.string.title_pref_reset_speech_audio_settings,
      messageRes = R.string.message_reset_speech_audio_settings,
      doneRes = R.string.reset_speech_audio_settings_done,
      action = ::resetSpeechAndAudioSettings,
    )
  }

  private fun bindRow(
    fragment: PreferenceFragmentCompat,
    key: String,
    @StringRes titleRes: Int,
    @StringRes messageRes: Int,
    @StringRes doneRes: Int,
    action: (Context) -> Unit,
  ) {
    val row = fragment.findPreference<Preference>(key) ?: return
    row.setOnPreferenceClickListener {
      val context = fragment.requireContext()
      A11yAlertDialogWrapper.materialDialogBuilder(context, fragment.parentFragmentManager)
        .setTitle(titleRes)
        .setMessage(messageRes)
        .setNegativeButton(android.R.string.cancel, null)
        .setPositiveButton(android.R.string.ok) { _, _ ->
          action(context)
          PreferencesActivityUtils.announceText(fragment.getString(doneRes), context)
        }
        .create()
        .show()
      true
    }
  }

  /** Resets navigation, focus, touch activation, smart context, and direct touch settings. */
  @JvmStatic
  fun resetNavigationSettings(context: Context) {
    val prefs = SharedPreferencesUtils.getSharedPreferences(context)
    val keys = HashSet<String>()
    keys += keysFromXml(context.resources, R.xml.navigation_preferences)
    keys +=
      listOf(
        "pref_single_tap",
        "pref_explore_by_touch",
        "pref_speak_nav_bar_buttons",
      )
    for (existing in prefs.all.keys) {
      if (
        existing.startsWith("pref_direct_touch_") ||
          existing.startsWith("pref_smart_context_") ||
          existing.startsWith("pref_touch_activation")
      ) {
        keys += existing
      }
    }
    val editor = prefs.edit()
    for (key in keys) editor.remove(key)
    editor.apply()
  }

  /** Resets voice command customizations and keyboard shortcut / keymap overrides. */
  @JvmStatic
  fun resetCommandsAndShortcuts(context: Context) {
    val prefs = SharedPreferencesUtils.getSharedPreferences(context)
    val editor = prefs.edit()
    for (key in prefs.all.keys) {
      if (
        key.startsWith("pref_voice_command_") ||
          key.startsWith("new_key_combo_model|") ||
          key.startsWith("default_key_combo_model|") ||
          key.startsWith("pref_key_combo_") ||
          key.startsWith("pref_custom_keymap_") ||
          key.startsWith("pref_keymap") ||
          key.startsWith("pref_select_keymap")
      ) {
        editor.remove(key)
      }
    }
    editor.apply()
  }

  /** Resets sound, vibration, audio output, ducking, and TTS engine settings to safe defaults. */
  @JvmStatic
  fun resetSpeechAndAudioSettings(context: Context) {
    val prefs = SharedPreferencesUtils.getSharedPreferences(context)
    val keys = HashSet<String>()
    for (xmlRes in
      intArrayOf(
        R.xml.sound_and_vibration_preferences,
        R.xml.sound_output_preferences,
        R.xml.sound_feedback_preferences,
        R.xml.sound_ducking_preferences,
        R.xml.sound_vibration_preferences,
        R.xml.text_to_speech_preferences,
      )) {
      keys += keysFromXml(context.resources, xmlRes)
    }
    keys += context.getString(R.string.pref_tts_engine_key)
    keys += LowLatencyAudio.PREF_SMALL_AUDIO_BUFFER
    val editor = prefs.edit()
    for (key in keys) editor.remove(key)
    editor.apply()
  }

  private fun keysFromXml(resources: Resources, @XmlRes xmlRes: Int): Set<String> {
    val keys = HashSet<String>()
    try {
      resources.getXml(xmlRes).use { parser ->
        while (parser.next() != XmlPullParser.END_DOCUMENT) {
          if (parser.eventType != XmlPullParser.START_TAG) continue
          val resId = parser.getAttributeResourceValue(ANDROID_NAMESPACE, "key", 0)
          val key =
            if (resId != 0) resources.getString(resId)
            else parser.getAttributeValue(ANDROID_NAMESPACE, "key")
          if (!key.isNullOrEmpty()) keys += key
        }
      }
    } catch (_: Exception) {
      // Ignore missing or unreadable XML resources during reset.
    }
    return keys
  }
}
