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

package com.google.android.accessibility.talkback.assistantvoice

import android.content.SharedPreferences
import com.google.android.accessibility.talkback.livescreencontrol.LiveScreenControlSettings
import com.google.android.accessibility.utils.output.FailoverTextToSpeech

/**
 * One-time migration moving all four assistants' audio output channels to Media by default,
 * while preserving any subsequent user changes.
 */
object AssistantAudioChannelMigration {
  const val PREF_MIGRATED = "pref_assistants_audio_channel_media_v1_migrated"
  private const val PREF_SCREEN_NARRATION_MEDIA = "pref_screen_narration_media"
  private const val PREF_CAMERA_NARRATION_MEDIA = "pref_camera_narration_media"

  @JvmStatic
  fun ensureMigrated(prefs: SharedPreferences) {
    if (prefs.getBoolean(PREF_MIGRATED, false)) return
    prefs.edit()
      .putString(AssistantVoicePrefs.PREF_STREAM, FailoverTextToSpeech.STREAM_VALUE_MEDIA)
      .putString(LiveScreenControlSettings.PREF_AUDIO_CHANNEL, LiveScreenControlSettings.CHANNEL_MEDIA)
      .putBoolean(PREF_SCREEN_NARRATION_MEDIA, true)
      .putBoolean(PREF_CAMERA_NARRATION_MEDIA, true)
      .putBoolean(PREF_MIGRATED, true)
      .apply()
  }
}
