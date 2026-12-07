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

package com.google.android.accessibility.talkback.appstore

import android.content.Context
import android.content.SharedPreferences
import androidx.annotation.Keep
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.PreferenceScreen

/**
 * Host callbacks exposed to the dynamically loaded {@code meridian_assistant.mpk} plugin so both
 * Assistant logic and full Settings UI can be updated independently via the App Store.
 */
@Keep
interface AssistantHostCallbacks {
  companion object { const val SPEECH_INPUT_API = 16 }
  fun getPrefs(context: Context): SharedPreferences
  fun speak(context: Context, text: String)
  fun reportAssistantEvent(context: Context, event: String)
  fun openAssistantDialog(context: Context)
  fun runTaskPrompt(context: Context, prompt: String)
  fun runHostVoiceCommand(context: Context, text: String): Boolean
  fun openAiPicker(context: Context, onDismiss: Runnable)
  fun getAiSummary(context: Context): String
  fun handleOfflineVoiceClick(context: Context, onStateChanged: Runnable)
  fun getOfflineVoiceSummary(context: Context): String
  fun handleAssistantVoiceClick(context: Context, onStateChanged: Runnable)
  fun getAssistantVoiceSummary(context: Context): String
  fun openSystemAssistantSettings(context: Context)
  fun openPhraseList(fragment: PreferenceFragmentCompat)
  fun openFixedList(fragment: PreferenceFragmentCompat)
  fun openKeywordList(fragment: PreferenceFragmentCompat)
  fun openVoiceCommandHelp(context: Context)
  fun openAppStore(fragment: PreferenceFragmentCompat)
}

/**
 * Entry-point ABI implemented by {@code meridian_assistant.mpk}.
 */
@Keep
interface AssistantPluginBridge {
  fun buildSettingsScreen(
    fragment: PreferenceFragmentCompat,
    screen: PreferenceScreen,
    host: AssistantHostCallbacks,
  )

  fun onSettingsResume(
    fragment: PreferenceFragmentCompat,
    host: AssistantHostCallbacks,
  )

  fun handleAssistantTrigger(
    context: Context,
    initialQuery: String?,
    host: AssistantHostCallbacks,
  ): Boolean

  fun handleVoiceCommand(
    context: Context,
    text: String,
    host: AssistantHostCallbacks,
  ): Boolean

  fun stop(context: Context)
}

