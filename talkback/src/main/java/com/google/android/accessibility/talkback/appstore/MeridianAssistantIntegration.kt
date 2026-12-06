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
import com.google.android.accessibility.talkback.assistantvoice.AssistantVoiceModels
import com.google.android.accessibility.talkback.assistantvoice.AssistantVoicePrefs
import com.google.android.accessibility.talkback.assistantvoice.AssistantVoiceSpeaker
import com.google.android.accessibility.talkback.dictation.ZipformerModels
import com.google.android.accessibility.talkback.taskassistant.TaskAiCatalog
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
  private val inPluginDispatch = ThreadLocal<Boolean>()

  private fun releasePlugin(context: Context) {
    val previous = cachedPlugin ?: return
    runCatching { previous.stop(context) }
    runCatching { previous.javaClass.getMethod("close", Context::class.java).invoke(previous, context) }
    cachedPlugin = null
    cachedVersion = -1
  }

  @JvmStatic
  fun isInstalled(context: Context): Boolean =
    PluginManager.isInstalled(context.applicationContext, PLUGIN_ID)

  @JvmStatic
  fun syncAssistant(context: Context) {
    val app = context.applicationContext
    if (!PluginManager.isInstalled(app, PLUGIN_ID)) {
      releasePlugin(app)
      cachedPlugin = null
      cachedVersion = -1
      return
    }
    val version = PluginManager.installedVersion(app, PLUGIN_ID)
    if (cachedPlugin != null && cachedVersion == version) return
    releasePlugin(app)
    val entryClass =
      PluginManager.readManifest(app, PLUGIN_ID)?.entryClass?.takeIf { it.isNotBlank() }
        ?: ENTRY_CLASS
    cachedPlugin =
      try {
        val clazz = PluginManager.loadClassOrNull(app, PLUGIN_ID, entryClass)
        clazz?.getDeclaredConstructor()?.newInstance() as? AssistantPluginBridge
      } catch (t: Throwable) {
        LogUtils.e(TAG, t, "Failed to load meridian_assistant plugin (%s)", entryClass)
        null
      }
    cachedVersion = if (cachedPlugin != null) version else -1
  }

  @JvmStatic
  fun getPlugin(context: Context): AssistantPluginBridge? {
    if (!isInstalled(context)) {
      releasePlugin(context)
      cachedPlugin = null
      cachedVersion = -1
      return null
    }
    if (cachedPlugin == null || cachedVersion != PluginManager.installedVersion(context, PLUGIN_ID)) {
      runCatching { cachedPlugin?.stop(context) }
      syncAssistant(context)
    }
    return cachedPlugin
  }

  /**
   * Gives the dynamically loaded {@code meridian_assistant.mpk} plugin first priority to handle
   * any voice command before the host's built-in processor runs. Protected against re-entrancy
   * when the plugin delegates back to {@code host.runHostVoiceCommand(...)}.
   */
  @JvmStatic
  fun handleVoiceCommand(context: Context, text: String): Boolean {
    if (inPluginDispatch.get() == true) return false
    val plugin = getPlugin(context) ?: return false
    inPluginDispatch.set(true)
    return try {
      plugin.handleVoiceCommand(context, text, hostCallbacks).also {
        LogUtils.i(TAG, "voice length=%d handled=%b pluginVersion=%d", text.length, it, cachedVersion)
      }
    } catch (t: Throwable) {
      LogUtils.e(TAG, t, "meridian_assistant.handleVoiceCommand failed")
      false
    } finally {
      inPluginDispatch.set(false)
    }
  }

  @JvmStatic
  fun hasPendingWork(): Boolean {
    val plugin = cachedPlugin ?: return false
    return runCatching { plugin.javaClass.getMethod("hasPendingWork").invoke(plugin) == true }.getOrDefault(false)
  }

  @JvmStatic
  fun cancelPending(context: Context) {
    runCatching { cachedPlugin?.stop(context) }
  }

  @JvmStatic fun clearConversation(context: Context) {
    runCatching { cachedPlugin?.javaClass?.getMethod("clearConversation")?.invoke(cachedPlugin) }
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
        if (com.google.android.accessibility.talkback.pause.PauseController.isPaused()) return
        if (context.getSystemService(android.app.KeyguardManager::class.java)?.isKeyguardLocked == true) return
        LogUtils.i(TAG, "reply=%s", text.take(1500))
        com.google.android.accessibility.talkback.taskassistant.AssistantRequestTrace.note("plugin_reply")
        if (TalkBackService.getInstance() != null) {
          AssistantVoiceSpeaker.get(context)
            .speak(
              AssistantVoiceSpeaker.OWNER_ASSISTANT,
              text,
              fallback = { PluginHostBridge.speak(text, false) },
            )
        } else {
          Toast.makeText(context.applicationContext, text, Toast.LENGTH_SHORT).show()
        }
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
        return service.processVoiceCommandFromAssistant(text) || TaskAssistant.runFromVoice(service, text)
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

      override fun getAiSummary(context: Context): String {
        val prefs = SharedPreferencesUtils.getSharedPreferences(context)
        return TaskAiCatalog.selected(context)?.label
          ?: if (TaskAiCatalog.isLocal(prefs)) {
            context.getString(R.string.task_local)
          } else {
            context.getString(R.string.task_ai_missing)
          }
      }

      override fun handleOfflineVoiceClick(context: Context, onStateChanged: Runnable) {
        val models = ZipformerModels.get(context)
        when {
          models.state is ZipformerModels.State.Downloading -> {
            models.cancelDownload()
            onStateChanged.run()
          }
          models.isInstalled() -> onStateChanged.run()
          else -> {
            AlertDialog.Builder(context)
              .setTitle(R.string.task_offline_voice_download)
              .setMessage(R.string.task_offline_voice_download_message)
              .setPositiveButton(R.string.task_download_model) { _, _ ->
                models.startDownload()
                onStateChanged.run()
              }
              .setNegativeButton(R.string.task_close, null)
              .show()
          }
        }
      }

      override fun getOfflineVoiceSummary(context: Context): String {
        val models = ZipformerModels.get(context)
        val state = models.state
        return when {
          models.isInstalled() -> context.getString(R.string.task_offline_voice_ready)
          state is ZipformerModels.State.Downloading -> {
            val total = ZipformerModels.TOTAL_BYTES.coerceAtLeast(1L)
            val percent = ((state.bytes * 100L) / total).toInt().coerceIn(0, 100)
            context.getString(
              R.string.task_download_progress,
              context.getString(R.string.task_offline_voice_model),
              percent,
              "${state.bytes / (1024 * 1024)} MB",
              "${total / (1024 * 1024)} MB",
            )
          }
          state is ZipformerModels.State.Failed ->
            context.getString(R.string.task_download_failed, state.failure.name)
          else -> context.getString(R.string.task_offline_voice_not_downloaded)
        }
      }

      override fun handleAssistantVoiceClick(context: Context, onStateChanged: Runnable) {
        val models = AssistantVoiceModels.get(context)
        when {
          models.state is AssistantVoiceModels.State.Downloading -> {
            models.cancelDownload()
            onStateChanged.run()
          }
          models.isInstalled() -> {
            AlertDialog.Builder(context)
              .setTitle(R.string.assistant_voice_delete_title)
              .setMessage(R.string.assistant_voice_delete_message)
              .setPositiveButton(R.string.assistant_voice_delete_confirm) { _, _ ->
                AssistantVoiceSpeaker.get(context).release()
                AssistantVoicePrefs.setEnabled(context, false)
                models.delete { onStateChanged.run() }
              }
              .setNegativeButton(R.string.task_close, null)
              .show()
          }
          else -> {
            AlertDialog.Builder(context)
              .setTitle(R.string.assistant_voice_prompt_title)
              .setMessage(R.string.assistant_voice_prompt_message)
              .setPositiveButton(R.string.assistant_voice_download_confirm) { _, _ ->
                AssistantVoicePrefs.setEnabled(context, true)
                models.startDownload()
                onStateChanged.run()
              }
              .setNegativeButton(R.string.task_close, null)
              .show()
          }
        }
      }

      override fun getAssistantVoiceSummary(context: Context): String {
        val models = AssistantVoiceModels.get(context)
        val state = models.state
        return when {
          models.isInstalled() -> context.getString(R.string.assistant_voice_ready_delete_summary)
          state is AssistantVoiceModels.State.Downloading ->
            context.getString(R.string.assistant_voice_downloading_summary, models.percent(state))
          else -> context.getString(R.string.assistant_voice_not_downloaded_summary)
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
