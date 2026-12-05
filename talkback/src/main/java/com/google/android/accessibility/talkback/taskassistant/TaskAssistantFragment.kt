package com.google.android.accessibility.talkback.taskassistant

import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.widget.ScrollView
import androidx.appcompat.app.AlertDialog
import androidx.preference.Preference
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.TalkBackService
import com.google.android.accessibility.talkback.actor.voicecommands.VoiceCommandFixedListFragment
import com.google.android.accessibility.talkback.actor.voicecommands.VoiceCommandKeywordListFragment
import com.google.android.accessibility.talkback.actor.voicecommands.VoiceCommandPhraseListFragment
import com.google.android.accessibility.talkback.actor.voicecommands.VoiceCommandPhrases
import com.google.android.accessibility.talkback.dictation.ZipformerModels
import com.google.android.accessibility.talkback.preference.base.TalkBackPreferenceFragment
import com.google.android.accessibility.talkback.training.VoiceCommandHelpInitiator
import com.google.android.accessibility.utils.SharedPreferencesUtils

/**
 * Unified "Cài đặt trợ lý" screen for Meridian Assistant, organizing behavior, call/message
 * platform defaults, AI & offline Vietnamese speech recognition, and full command customization
 * & help in four scannable groups.
 */
class TaskAssistantFragment : TalkBackPreferenceFragment(R.xml.task_assistant_preferences) {
  private val speechListener = { refresh() }

  override fun getTitle(): CharSequence = getText(R.string.title_pref_task_assistant)

  override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
    super.onCreatePreferences(savedInstanceState, rootKey)
    findPreference<Preference>("task_assistant_open")?.setOnPreferenceClickListener {
      TalkBackService.getInstance()?.let { TaskAssistant.show(it) }
      true
    }
    findPreference<Preference>("assistant_default_system")?.setOnPreferenceClickListener {
      val ctx = requireContext()
      val opened = runCatching {
        startActivity(Intent(Settings.ACTION_VOICE_INPUT_SETTINGS))
      }.isSuccess || runCatching {
        startActivity(Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS))
      }.isSuccess
      if (!opened) {
        runCatching { startActivity(Intent(Settings.ACTION_SETTINGS)) }
      }
      true
    }
    findPreference<Preference>("task_assistant_ai")?.setOnPreferenceClickListener {
      val context = requireContext()
      val picker = TaskAiPicker(context)
      AlertDialog.Builder(context).setTitle(R.string.task_ai)
        .setView(ScrollView(context).apply { addView(picker) })
        .setPositiveButton(R.string.task_close, null).create().apply {
          setOnDismissListener { refresh() }
          show()
        }
      true
    }
    findPreference<Preference>("assistant_offline_voice")?.setOnPreferenceClickListener {
      val context = requireContext()
      val models = ZipformerModels.get(context)
      when {
        models.state is ZipformerModels.State.Downloading -> {
          models.cancelDownload()
          refresh()
        }
        models.isInstalled() -> refresh()
        else -> {
          AlertDialog.Builder(context)
            .setTitle(R.string.task_offline_voice_download)
            .setMessage(R.string.task_offline_voice_download_message)
            .setPositiveButton(R.string.task_download_model) { _, _ ->
              models.startDownload()
              refresh()
            }
            .setNegativeButton(R.string.task_close, null)
            .show()
        }
      }
      true
    }
    findPreference<Preference>("assistant_voice_phrases")?.fragment =
      VoiceCommandPhraseListFragment::class.java.name
    findPreference<Preference>("assistant_voice_keywords")?.fragment =
      VoiceCommandKeywordListFragment::class.java.name
    findPreference<Preference>("assistant_voice_fixed_commands")?.fragment =
      VoiceCommandFixedListFragment::class.java.name
    findPreference<Preference>("assistant_voice_help")?.setOnPreferenceClickListener {
      startActivity(VoiceCommandHelpInitiator.createVoiceCommandHelpIntent(requireContext()))
      true
    }
  }

  override fun onResume() {
    super.onResume()
    context?.let { ZipformerModels.get(it).addListener(speechListener) }
    refresh()
  }

  override fun onPause() {
    context?.let { ZipformerModels.get(it).removeListener(speechListener) }
    super.onPause()
  }

  private fun refresh() {
    val context = context ?: return
    val prefs = SharedPreferencesUtils.getSharedPreferences(context)
    findPreference<Preference>("assistant_default_system")?.summary =
      if (MeridianVoiceInteractionService.isDefaultAssistant(context)) {
        context.getString(R.string.assistant_default_system_active)
      } else {
        context.getString(R.string.assistant_default_system_inactive)
      }
    findPreference<Preference>("task_assistant_ai")?.summary =
      TaskAiCatalog.selected(context)?.label
        ?: if (TaskAiCatalog.isLocal(prefs)) {
          context.getString(R.string.task_local)
        } else {
          context.getString(R.string.task_ai_missing)
        }

    val models = ZipformerModels.get(context)
    val state = models.state
    findPreference<Preference>("assistant_offline_voice")?.summary =
      when {
        models.isInstalled() -> context.getString(R.string.task_offline_voice_ready)
        state is ZipformerModels.State.Downloading -> {
          val total = ZipformerModels.Part.entries.sumOf { it.sizeBytes }.coerceAtLeast(1L)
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

    val count = VoiceCommandPhrases.load(context).size
    findPreference<Preference>("assistant_voice_phrases")?.summary =
      if (count == 0) {
        getString(R.string.voice_phrase_list_empty)
      } else {
        getString(R.string.voice_command_phrases_count, count)
      }
  }

  companion object {
    const val PREF_DEFAULT_CALL_PLATFORM = "pref_assistant_default_call_platform"
    const val PREF_DEFAULT_MESSAGE_PLATFORM = "pref_assistant_default_message_platform"
    const val PREF_CONFIRM_BEFORE_SEND = "pref_assistant_confirm_before_send"
  }
}
