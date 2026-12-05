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
import android.content.Intent
import android.content.SharedPreferences
import android.provider.Settings
import android.widget.ScrollView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.preference.PreferenceFragmentCompat
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.TalkBackService
import com.google.android.accessibility.talkback.actor.voicecommands.VoiceCommandFixedListFragment
import com.google.android.accessibility.talkback.actor.voicecommands.VoiceCommandKeywordListFragment
import com.google.android.accessibility.talkback.actor.voicecommands.VoiceCommandPhraseListFragment
import com.google.android.accessibility.talkback.dictation.ZipformerModels
import com.google.android.accessibility.talkback.taskassistant.TaskAiPicker
import com.google.android.accessibility.talkback.taskassistant.TaskAssistant
import com.google.android.accessibility.talkback.training.VoiceCommandHelpInitiator
import com.google.android.accessibility.utils.SharedPreferencesUtils
import com.google.android.libraries.accessibility.utils.log.LogUtils

/**
 * Loads and manages the optional {@code meridian_assistant.mpk} plugin from the Meridian App Store.
 * When installed or updated, both Assistant UI and logic reload dynamically with zero main-app APK
 * update required.
 */
object MeridianAssistantIntegration {
  private const val TAG = "MeridianAssistant"
  const val PLUGIN_ID = "meridian_assistant"
  const val ENTRY_CLASS = "com.google.android.accessibility.talkback.plugins.MeridianAssistantPlugin"

  @Volatile private var cachedPlugin: AssistantPluginBridge? = null
  @Volatile private var cachedVersion: Int = -1

  @JvmStatic
  fun isInstalled(context: Context): Boolean =
    PluginManager.isInstalled(context.applicationContext, PLUGIN_ID)

  @JvmStatic
  fun syncAssistant(context: Context) {
    val app = context.applicationContext
    if (!PluginManager.isInstalled(app, PLUGIN_ID)) {
      cachedPlugin = null
      cachedVersion = -1
      return
    }
    val version = PluginManager.installedVersion(app, PLUGIN_ID)
    if (cachedPlugin != null && cachedVersion == version) return
    val entryClass =
      PluginManager.readManifest(app, PLUGIN_ID)?.entryClass?.takeIf { it.isNotBlank() }
        ?: ENTRY_CLASS
    cachedPlugin =
      try {
        val clazz = PluginManager.loadClass(app, PLUGIN_ID, entryClass)
        val instance = clazz.getDeclaredConstructor().newInstance()
        instance as? AssistantPluginBridge
      } catch (t: Throwable) {
        LogUtils.e(TAG, t, "Failed to load meridian_assistant plugin (%s)", entryClass)
        null
      }
    cachedVersion = if (cachedPlugin != null) version else -1
  }

  @JvmStatic
  fun getPlugin(context: Context): AssistantPluginBridge? {
    if (!isInstalled(context)) {
      cachedPlugin = null
      cachedVersion = -1
      return null
    }
    if (cachedPlugin == null) {
      syncAssistant(context)
    }
    return cachedPlugin
  }

  @JvmStatic
  fun triggerAssistant(context: Context, initialQuery: String? = null): Boolean {
    val plugin = getPlugin(context)
    if (plugin == null) {
      Toast.makeText(
          context.applicationContext,
          "Hãy cài đặt gói Trợ lý Meridian trong Kho ứng dụng",
          Toast.LENGTH_LONG,
        )
        .show()
      return false
    }
    return plugin.handleAssistantTrigger(context, initialQuery, hostCallbacks)
  }

  @JvmStatic
  val hostCallbacks: AssistantHostCallbacks =
    object : AssistantHostCallbacks {
      override fun getPrefs(context: Context): SharedPreferences =
        SharedPreferencesUtils.getSharedPreferences(context)

      override fun speak(context: Context, text: String) {
        Toast.makeText(context.applicationContext, text, Toast.LENGTH_SHORT).show()
      }

      override fun openAssistantDialog(context: Context) {
        TalkBackService.getInstance()?.let { TaskAssistant.show(it) }
      }

      override fun runTaskPrompt(context: Context, prompt: String) {
        TalkBackService.getInstance()?.let { service ->
          TaskAssistant.runFromVoice(service, prompt)
        }
      }

      override fun runHostVoiceCommand(context: Context, text: String): Boolean {
        val service = TalkBackService.getInstance() ?: return false
        return TaskAssistant.runFromVoice(service, text)
      }

      override fun openAiPicker(context: Context, onDismiss: Runnable) {
        val picker = TaskAiPicker(context)
        AlertDialog.Builder(context)
          .setTitle(R.string.task_ai)
          .setView(ScrollView(context).apply { addView(picker) })
          .setPositiveButton(R.string.task_close, null)
          .create()
          .apply {
            setOnDismissListener { onDismiss.run() }
            show()
          }
      }

      override fun getAiSummary(context: Context): String = TaskAiPicker.summary(context)

      override fun handleOfflineVoiceClick(context: Context, onStateChanged: Runnable) {
        val models = ZipformerModels.get(context)
        when {
          models.state is ZipformerModels.State.Downloading -> {
            models.pauseDownload()
            onStateChanged.run()
          }
          models.isInstalled -> {
            AlertDialog.Builder(context)
              .setTitle(R.string.title_pref_assistant_offline_voice)
              .setMessage(R.string.assistant_offline_voice_remove_confirm)
              .setPositiveButton(R.string.task_ai_local_remove) { _, _ ->
                models.remove()
                onStateChanged.run()
              }
              .setNegativeButton(android.R.string.cancel, null)
              .show()
          }
          else -> {
            models.download()
            onStateChanged.run()
          }
        }
      }

      override fun getOfflineVoiceSummary(context: Context): String {
        val models = ZipformerModels.get(context)
        return when (val st = models.state) {
          is ZipformerModels.State.Downloading ->
            context.getString(R.string.assistant_offline_voice_downloading, st.percent)
          is ZipformerModels.State.Error ->
            context.getString(R.string.assistant_offline_voice_error)
          else ->
            if (models.isInstalled) {
              context.getString(R.string.assistant_offline_voice_installed)
            } else {
              context.getString(R.string.assistant_offline_voice_not_installed)
            }
        }
      }

      override fun openSystemAssistantSettings(context: Context) {
        val opened =
          runCatching { context.startActivity(Intent(Settings.ACTION_VOICE_INPUT_SETTINGS)) }
            .isSuccess ||
            runCatching {
                context.startActivity(Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS))
              }
              .isSuccess
        if (!opened) {
          runCatching { context.startActivity(Intent(Settings.ACTION_SETTINGS)) }
        }
      }

      override fun openPhraseList(fragment: PreferenceFragmentCompat) {
        pushSubFragment(fragment, VoiceCommandPhraseListFragment())
      }

      override fun openFixedList(fragment: PreferenceFragmentCompat) {
        pushSubFragment(fragment, VoiceCommandFixedListFragment())
      }

      override fun openKeywordList(fragment: PreferenceFragmentCompat) {
        pushSubFragment(fragment, VoiceCommandKeywordListFragment())
      }

      override fun openVoiceCommandHelp(context: Context) {
        context.startActivity(VoiceCommandHelpInitiator.createVoiceCommandHelpIntent(context))
      }

      override fun openAppStore(fragment: PreferenceFragmentCompat) {
        val containerId = (fragment.view?.parent as? android.view.ViewGroup)?.id ?: return
        fragment.parentFragmentManager
          .beginTransaction()
          .replace(containerId, KeyboardStoreFragment())
          .addToBackStack(null)
          .commit()
      }

      private fun pushSubFragment(
        parent: PreferenceFragmentCompat,
        child: PreferenceFragmentCompat,
      ) {
        val containerId = (parent.view?.parent as? android.view.ViewGroup)?.id ?: return
        parent.parentFragmentManager
          .beginTransaction()
          .replace(containerId, child)
          .addToBackStack(null)
          .commit()
      }
    }
}
