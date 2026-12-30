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

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.os.UserManagerCompat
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
import com.google.android.accessibility.talkback.assistantvoice.AssistantSoundEffects
import com.google.android.accessibility.talkback.taskassistant.TaskAiCatalog
import com.google.android.accessibility.talkback.taskassistant.TaskAiPicker
import com.google.android.accessibility.talkback.taskassistant.AssistantAvailability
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
  private val syncLock = Any()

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
  fun syncComponents(context: Context) {
    val app = context.applicationContext
    if (!UserManagerCompat.isUserUnlocked(app)) return
    val next =
      if (PluginManager.isInstalled(app, PLUGIN_ID)) {
        PackageManager.COMPONENT_ENABLED_STATE_ENABLED
      } else {
        PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
      }
    val manager = app.packageManager
    for (cls in listOf(
      com.google.android.accessibility.talkback.taskassistant.MeridianVoiceInteractionService::class.java,
      com.google.android.accessibility.talkback.taskassistant.MeridianAssistActivity::class.java,
    )) {
      val component = ComponentName(app, cls)
      runCatching {
        if (manager.getComponentEnabledSetting(component) != next) {
          manager.setComponentEnabledSetting(component, next, PackageManager.DONT_KILL_APP)
        }
      }.onFailure {
        LogUtils.w(TAG, "Cannot synchronize %s: %s", cls.name, it.message)
      }
    }
  }

  @JvmStatic
  fun syncAssistant(context: Context) {
    synchronized(syncLock) {
      val app = context.applicationContext
      syncComponents(app)
      if (!UserManagerCompat.isUserUnlocked(app)) return
      if (!PluginManager.isInstalled(app, PLUGIN_ID)) {
        releasePlugin(app)
        cachedPlugin = null
        cachedVersion = -1
        com.google.android.accessibility.talkback.taskassistant.AssistantRuntimeBridge.refresh(app)
        return
      }
      val version = PluginManager.installedVersion(app, PLUGIN_ID)
      if (cachedPlugin != null && cachedVersion == version) {
        if (com.google.android.accessibility.talkback.taskassistant.AssistantRuntimeBridge.available(app) == null) {
          com.google.android.accessibility.talkback.taskassistant.AssistantRuntimeBridge.refresh(app)
        }
        if (com.google.android.accessibility.talkback.taskassistant.AssistantRuntimeBridge.available(app) == null) {
          KeyboardStore.autoReplaceIncompatiblePlugin(app, PLUGIN_ID, forceReplace = true)
        }
        return
      }
      releasePlugin(app)
      val entryClass =
        PluginManager.readManifest(app, PLUGIN_ID)?.entryClass?.takeIf { it.isNotBlank() }
          ?: ENTRY_CLASS
      cachedPlugin =
        try {
          val clazz = PluginManager.loadClassOrNull(app, PLUGIN_ID, entryClass)
          if (clazz != null && FeaturePlugins.isContractCompatible(clazz, AssistantPluginBridge::class.java)) {
            clazz.getDeclaredConstructor().newInstance() as? AssistantPluginBridge
          } else {
            null
          }
        } catch (t: Throwable) {
          LogUtils.e(TAG, t, "Failed to load meridian_assistant plugin (%s)", entryClass)
          null
        }
      cachedVersion = if (cachedPlugin != null) version else -1
      com.google.android.accessibility.talkback.taskassistant.AssistantRuntimeBridge.refresh(app)
      if (cachedPlugin == null ||
          com.google.android.accessibility.talkback.taskassistant.AssistantRuntimeBridge.available(app) == null) {
        KeyboardStore.autoReplaceIncompatiblePlugin(app, PLUGIN_ID, forceReplace = true)
      }
    }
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
    if (!AssistantAvailability.available(context)) return false
    if (inPluginDispatch.get() == true || !com.google.android.accessibility.talkback.taskassistant.AssistantLanguage.usable(text)) return false
    val plugin = getPlugin(context) ?: return false
    inPluginDispatch.set(true)
    return try {
      plugin.handleVoiceCommand(context, com.google.android.accessibility.talkback.taskassistant.AssistantLanguage.pluginCommand(text), hostCallbacks).also {
        LogUtils.i(TAG, "voice length=%d handled=%b pluginVersion=%d", text.length, it, cachedVersion)
      }
    } catch (e: LinkageError) {
      LogUtils.e(TAG, e, "meridian_assistant.handleVoiceCommand ABI error")
      KeyboardStore.autoReplaceIncompatiblePlugin(context, PLUGIN_ID, forceReplace = true)
      false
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
    com.google.android.accessibility.talkback.taskassistant.AssistantLocations.cancel()
    runCatching { cachedPlugin?.stop(context) }
  }

  @JvmStatic fun clearConversation(context: Context) {
    runCatching { cachedPlugin?.javaClass?.getMethod("clearConversation")?.invoke(cachedPlugin) }
  }

  @JvmStatic
  fun isRuntimeReady(context: Context): Boolean =
    isInstalled(context) &&
      com.google.android.accessibility.talkback.taskassistant.AssistantRuntimeBridge.available(context) != null

  @JvmStatic
  fun triggerAssistant(context: Context, initialQuery: String? = null): Boolean {
    if (!MeridianReaderGate.check(context) || !AssistantAvailability.available(context)) return false
    val plugin = getPlugin(context)
    val runtimeReady =
      com.google.android.accessibility.talkback.taskassistant.AssistantRuntimeBridge.available(context) != null
    if (plugin == null || !runtimeReady) {
      val needsReplace = isInstalled(context)
      OnDemandPluginPrompt.autoInstall(
        context,
        PLUGIN_ID,
        "Trợ lý Meridian",
        onInstalled = { triggerAssistant(context, initialQuery) },
        forceReplace = needsReplace,
      )
      return false
    }
    return try {
      plugin.handleAssistantTrigger(context, initialQuery, hostCallbacks)
    } catch (t: Throwable) {
      LogUtils.e(TAG, t, "meridian_assistant.handleAssistantTrigger failed")
      OnDemandPluginPrompt.autoInstall(
        context,
        PLUGIN_ID,
        "Trợ lý Meridian",
        forceReplace = true,
      )
      false
    }
  }

  @JvmStatic
  val hostCallbacks: AssistantHostCallbacks =
    object : AssistantHostCallbacks {
      override fun getPrefs(context: Context): SharedPreferences =
        SharedPreferencesUtils.getSharedPreferences(context)

      override fun reportAssistantEvent(context: Context, event: String) {
        if (event != "cancel" && !MeridianReaderGate.isEnabled(context)) return
        if (event !in setOf("processing", "waiting", "success", "error", "cancel")) return
        AssistantSoundEffects.reportEvent(context.applicationContext, event)
      }

      override fun speak(context: Context, text: String) {
        if (!AssistantAvailability.available(context)) return
        if (context.getSystemService(android.app.KeyguardManager::class.java)?.isKeyguardLocked == true) return
        LogUtils.i(TAG, "reply=%s", text.take(1500))
        com.google.android.accessibility.talkback.taskassistant.AssistantRequestTrace.note("plugin_reply")
        if (TalkBackService.getInstance() != null) {
          AssistantVoiceSpeaker.get(context)
            .speak(
              AssistantVoiceSpeaker.OWNER_ASSISTANT,
              text,
              fallback = {
                if (AssistantAvailability.available(context)) TalkBackService.getInstance()?.speechController?.speak(text, null,
                  AssistantVoicePrefs.speechOptions(context,
                    com.google.android.accessibility.utils.output.SpeechController.SpeakOptions.create()
                      .setQueueMode(com.google.android.accessibility.utils.output.SpeechController.QUEUE_MODE_QUEUE)
                      .setFlags(com.google.android.accessibility.utils.output.FeedbackItem.FLAG_FORCE_FEEDBACK_ALL)))
              },
            )
        } else {
          Toast.makeText(context.applicationContext, text, Toast.LENGTH_SHORT).show()
        }
      }

      override fun openAssistantDialog(context: Context) {
        if (!MeridianReaderGate.check(context) || !AssistantAvailability.available(context)) return
        TalkBackService.getInstance()?.let { TaskAssistant.show(it) }
      }

      override fun runTaskPrompt(context: Context, prompt: String) {
        if (!AssistantAvailability.available(context)) return
        TalkBackService.getInstance()?.let { service ->
          TaskAssistant.runFromVoice(service, prompt)
        }
      }

      override fun runHostVoiceCommand(context: Context, text: String): Boolean {
        if (!AssistantAvailability.available(context)) return false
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
        OnDemandPluginPrompt.autoInstall(
          context,
          PLUGIN_ID,
          "Trợ lý Meridian",
          forceReplace = isInstalled(context),
          onInstalled = onStateChanged,
        )
      }

      override fun getOfflineVoiceSummary(context: Context): String =
        if (com.google.android.accessibility.talkback.taskassistant.AssistantRecognition.ready(context)) "Sẵn sàng"
        else "Cài hoặc cập nhật Trợ lý Meridian"

      override fun handleAssistantVoiceClick(context: Context, onStateChanged: Runnable) {
        if (!com.google.android.accessibility.talkback.licensing.DeviceLicenseManager.isLicensed(context)) return
        val models = AssistantVoiceModels.get(context)
        when {
          models.state is AssistantVoiceModels.State.Downloading -> {
            models.cancelDownload()
            onStateChanged.run()
          }
          models.isInstalled() -> {
            AlertDialog.Builder(context)
              .setTitle("Giọng nói trợ lý")
              .setSingleChoiceItems(arrayOf("Giọng trợ lý", "Giọng trình đọc màn hình"),
                if (AssistantVoicePrefs.isEnabled(context)) 0 else 1) { dialog, index ->
                AssistantVoiceSpeaker.get(context).stop(AssistantVoiceSpeaker.OWNER_ASSISTANT)
                AssistantVoicePrefs.setEnabled(context, index == 0)
                onStateChanged.run()
                dialog.dismiss()
              }
              .setNeutralButton("Xóa giọng trợ lý") { _, _ ->
                AlertDialog.Builder(context)
                  .setTitle(R.string.assistant_voice_delete_title)
                  .setPositiveButton(R.string.assistant_voice_delete_confirm) { _, _ ->
                    AssistantVoiceSpeaker.get(context).release()
                    AssistantVoicePrefs.setEnabled(context, false)
                    models.delete { onStateChanged.run() }
                  }
                  .setNegativeButton(R.string.task_close, null).show()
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
          models.isInstalled() -> if (AssistantVoicePrefs.isEnabled(context)) "Giọng trợ lý" else "Giọng trình đọc màn hình"
          state is AssistantVoiceModels.State.Downloading ->
            context.getString(R.string.assistant_voice_downloading_summary, models.percent(state))
          state is AssistantVoiceModels.State.Failed ->
            when (state.failure) {
              com.google.android.accessibility.talkback.actor.gemini.local.ModelFiles.Failure.LOW_SPACE ->
                "Tải thất bại (không đủ bộ nhớ) · Nhấn để thử lại"
              com.google.android.accessibility.talkback.actor.gemini.local.ModelFiles.Failure.NETWORK ->
                "Tải thất bại (lỗi mạng) · Nhấn để tải tiếp"
              com.google.android.accessibility.talkback.actor.gemini.local.ModelFiles.Failure.HTTP ->
                "Tải thất bại (lỗi máy chủ hoặc tài khoản) · Nhấn để thử lại"
              else ->
                "Tải thất bại · Nhấn để thử lại"
            }
          else -> "Giọng trình đọc màn hình"
        }
      }

      override fun openSystemAssistantSettings(context: Context) {
        com.google.android.accessibility.talkback.taskassistant.AssistantSystemSettings.open(context)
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

