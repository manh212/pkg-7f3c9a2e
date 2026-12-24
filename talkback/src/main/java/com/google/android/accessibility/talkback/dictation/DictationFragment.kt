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

package com.google.android.accessibility.talkback.dictation

import android.content.Context
import android.content.SharedPreferences
import android.net.ConnectivityManager
import android.os.Build
import android.os.Bundle
import android.text.format.Formatter
import androidx.appcompat.app.AlertDialog
import androidx.preference.Preference
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.appstore.FeaturePlugins
import com.google.android.accessibility.talkback.actor.gemini.AiProvider
import com.google.android.accessibility.talkback.actor.gemini.local.LocalModelManager
import com.google.android.accessibility.talkback.actor.gemini.local.ModelFiles
import com.google.android.accessibility.talkback.dictation.DictationSettings.Recognition
import com.google.android.accessibility.talkback.preference.base.TalkbackBaseFragment
import com.google.android.accessibility.utils.SharedPreferencesUtils

/**
 * Dictation settings: how speech is recognized, and the AI service that corrects dictation.
 */
class DictationFragment : TalkbackBaseFragment(R.xml.dictation_preferences) {
  private lateinit var prefs: SharedPreferences
  private lateinit var zipformerModels: ZipformerModels
  private lateinit var sodaModels: SodaModels
  private lateinit var sodaModelPref: Preference
  private lateinit var recognitionPref: Preference
  private lateinit var aiServicePref: Preference
  private lateinit var zipformerModelPref: Preference
  private lateinit var onlineRoutePref: Preference
  private lateinit var advancedPref: Preference
  private var advancedExpanded = false
  private var zipformerAnnouncedMilestone = -1
  private var zipformerDownloading = false
  private var sodaMilestone = -1

  private val zipformerListener: () -> Unit = { if (isAdded) refresh() }
  private val sodaListener: () -> Unit = { if (isAdded) refresh() }

  public override fun getTitle(): CharSequence = getText(R.string.title_pref_dictation)

  override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
    super.onCreatePreferences(savedInstanceState, rootKey)
    val context = requireContext()
    prefs = SharedPreferencesUtils.getSharedPreferences(context)
    zipformerModels = ZipformerModels.get(context)
    sodaModels = SodaModels.get(context)
    advancedExpanded = savedInstanceState?.getBoolean("dictation_advanced_expanded") ?: false

    recognitionPref = onClick("pref_dictation_recognition_choice") { chooseRecognition() }
    zipformerModelPref = onClick("pref_dictation_zipformer_model_choice") { chooseZipformerModel() }
    sodaModelPref = onClick("pref_dictation_soda_model_choice") { chooseSodaData() }
    onlineRoutePref = onClick("pref_dictation_online_route_choice") { chooseOnlineRoute() }
    advancedPref = onClick("pref_dictation_advanced_toggle") {
      advancedExpanded = !advancedExpanded
      refresh()
    }
    aiServicePref = onClick("pref_dictation_ai_service_choice") { chooseAiService() }
    findPreference<Preference>(DictationSettings.PREF_SPEECH_THRESHOLD)?.onPreferenceChangeListener =
      Preference.OnPreferenceChangeListener { preference, value ->
        preference.summary = speechThresholdSummary((value as Int) - 60)
        true
      }
    refresh()
  }

  override fun onSaveInstanceState(outState: Bundle) {
    outState.putBoolean("dictation_advanced_expanded", advancedExpanded)
    super.onSaveInstanceState(outState)
  }

  override fun onStart() {
    super.onStart()
    zipformerModels.addListener(zipformerListener)
    sodaModels.addListener(sodaListener)
    refresh()
  }

  override fun onStop() {
    zipformerModels.removeListener(zipformerListener)
    sodaModels.removeListener(sodaListener)
    super.onStop()
  }

  private fun refresh() {
    val context = requireContext()
    val chosen = DictationSettings.effectiveRecognition(context, prefs)
    recognitionPref.title =
      getString(R.string.dictation_compact_service_selected, recognitionLabel(chosen))
    recognitionPref.summary = null

    zipformerModelPref.isVisible = chosen == Recognition.ZIPFORMER
    zipformerModelPref.title =
      getString(R.string.dictation_compact_model_selected, ZipformerModels.LABEL)
    zipformerModelPref.summary = null

    sodaModelPref.isVisible = chosen == Recognition.SODA
    sodaModelPref.summary = null
    val sodaState = sodaModels.state
    sodaModelPref.title = when {
      sodaState is SodaModels.State.Downloading -> getString(R.string.dictation_soda_downloading, sodaState.percent)
      sodaState is SodaModels.State.Failed -> getString(R.string.dictation_soda_retry)
      sodaModels.isInstalled() -> getString(R.string.dictation_soda_installed)
      else -> getString(R.string.dictation_soda_data)
    }
    if (sodaState is SodaModels.State.Downloading) {
      val milestone = sodaState.percent / 25 * 25
      if (milestone > sodaMilestone && chosen == Recognition.SODA) {
        view?.announceForAccessibility(getString(R.string.on_device_ai_announce_progress, milestone))
      }
      sodaMilestone = milestone
    } else {
      if (sodaMilestone >= 0 && sodaModels.isInstalled() && chosen == Recognition.SODA) {
        view?.announceForAccessibility(getString(R.string.dictation_soda_ready))
      }
      sodaMilestone = -1
    }

    onlineRoutePref.isVisible = chosen == Recognition.RAMBLER
    onlineRoutePref.title = getString(
      R.string.dictation_compact_route_selected,
      onlineRouteLabel(DictationSettings.onlineRoute(prefs)),
    )
    onlineRoutePref.summary = null
    findPreference<Preference>(DictationSettings.PREF_RAMBLER_LIVE)?.isVisible =
      chosen == Recognition.RAMBLER

    advancedPref.title =
      getString(R.string.dictation_compact_advanced) + if (advancedExpanded) " ▴" else " ▾"
    advancedPref.summary = null
    listOf(
      "pref_dictation_advanced_recording",
      "pref_dictation_ai",
      "pref_dictation_translation",
    ).forEach { key -> findPreference<Preference>(key)?.isVisible = advancedExpanded }

    findPreference<Preference>(DictationSettings.PREF_SPEECH_THRESHOLD)?.summary =
      speechThresholdSummary(DictationSettings.speechThresholdDbfs(prefs))
    aiServicePref.summary = aiServiceSummary(context)
    announceZipformerProgress(zipformerModels.state)
  }

  private fun speechThresholdSummary(dbfs: Int): String =
    getString(R.string.dictation_speech_threshold_summary, dbfs)

  private fun recognitionLabel(recognition: Recognition): String =
    getString(
      when (recognition) {
        Recognition.RAMBLER -> R.string.dictation_compact_gemini
        Recognition.ZIPFORMER -> R.string.dictation_recognition_zipformer
        Recognition.SODA -> R.string.dictation_soda_name
        Recognition.ANDROID -> R.string.dictation_compact_android
      }
    )

  private fun onlineRouteLabel(route: DictationSettings.OnlineRoute): String =
    getString(
      when (route) {
        DictationSettings.OnlineRoute.GEMINI -> R.string.dictation_compact_gemini
        DictationSettings.OnlineRoute.DESCRIPTIONS -> R.string.dictation_compact_descriptions
      }
    )

  private fun chooseRecognition() {
    val choices = listOf(Recognition.ZIPFORMER, Recognition.SODA, Recognition.RAMBLER, Recognition.ANDROID)
    AlertDialog.Builder(requireContext())
      .setTitle(R.string.dictation_compact_service)
      .setSingleChoiceItems(
        choices.map { recognitionLabel(it) }.toTypedArray(),
        choices.indexOf(DictationSettings.recognition(prefs)),
      ) { dialog, which ->
        dialog.dismiss()
        val chosen = choices[which]
        if ((chosen == Recognition.ZIPFORMER || chosen == Recognition.SODA) &&
            !FeaturePlugins.isOfflineDictationInstalled(requireContext())) {
          com.google.android.accessibility.talkback.appstore.OnDemandPluginPrompt.promptAndInstall(
            requireActivity(),
            FeaturePlugins.DICTATION,
            getString(R.string.optional_offline_dictation),
          ) {
            if (isAdded) {
              DictationSettings.setRecognition(prefs, chosen)
              refresh()
            }
          }
          return@setSingleChoiceItems
        }
        DictationSettings.setRecognition(prefs, chosen)
        refresh()
      }
      .setNegativeButton(R.string.on_device_ai_cancel, null)
      .show()
  }

  private fun chooseOnlineRoute() {
    val choices = DictationSettings.OnlineRoute.entries.toList()
    AlertDialog.Builder(requireContext())
      .setTitle(R.string.dictation_compact_route)
      .setSingleChoiceItems(
        choices.map { onlineRouteLabel(it) }.toTypedArray(),
        choices.indexOf(DictationSettings.onlineRoute(prefs)),
      ) { dialog, which ->
        dialog.dismiss()
        DictationSettings.setOnlineRoute(prefs, choices[which])
        refresh()
      }
      .setNegativeButton(R.string.on_device_ai_cancel, null)
      .show()
  }

  private fun chooseSodaData() {
    when {
      !SodaModels.supported() -> AlertDialog.Builder(requireContext())
        .setMessage(R.string.dictation_soda_unsupported)
        .setPositiveButton(android.R.string.ok, null).show()
      sodaModels.state is SodaModels.State.Downloading -> sodaModels.cancelDownload()
      sodaModels.isInstalled() -> AlertDialog.Builder(requireContext())
        .setTitle(R.string.dictation_soda_installed)
        .setItems(arrayOf(getString(R.string.manage_models_delete))) { _, _ ->
          sodaModels.delete()
        }
        .setNegativeButton(R.string.on_device_ai_cancel, null).show()
      isMetered() -> AlertDialog.Builder(requireContext())
        .setTitle(R.string.on_device_ai_metered_title)
        .setMessage(size(sodaModels.pendingDownloadBytes()))
        .setPositiveButton(R.string.on_device_ai_metered_download) { _, _ -> sodaModels.startDownload() }
        .setNegativeButton(R.string.on_device_ai_cancel, null).show()
      else -> sodaModels.startDownload()
    }
  }

  /** [DictationSettings.AI_SAME], the services that are set up, and on-device AI when installed. */
  private fun aiServiceChoices(context: Context): List<String> =
    buildList {
      add(DictationSettings.AI_SAME)
      AiProvider.entries
        .filter { it != AiProvider.NONE && it.isReady(prefs) }
        .forEach { add(it.id) }
      if (LocalModelManager.get(context).isReady()) add(DictationSettings.AI_DEVICE)
    }

  private fun aiServiceLabel(service: String): String =
    when (service) {
      DictationSettings.AI_SAME -> getString(R.string.dictation_ai_same)
      DictationSettings.AI_DEVICE -> getString(R.string.title_pref_on_device_ai)
      else -> AiProvider.of(service)?.let { getString(it.label) } ?: service
    }

  private fun aiServiceSummary(context: Context): String {
    val label = aiServiceLabel(DictationSettings.aiService(prefs))
    return if (DictationSettings.correctingService(context, prefs) == null) {
      getString(R.string.ai_provider_chosen_not_ready, label)
    } else {
      label
    }
  }

  private fun chooseAiService() {
    val context = requireContext()
    val choices = aiServiceChoices(context)
    AlertDialog.Builder(context)
      .setTitle(R.string.title_pref_dictation_ai_service)
      .setSingleChoiceItems(
        choices.map { aiServiceLabel(it) }.toTypedArray(),
        choices.indexOf(DictationSettings.aiService(prefs)),
      ) { dialog, which ->
        dialog.dismiss()
        DictationSettings.setAiService(prefs, choices[which])
        refresh()
      }
      .setNegativeButton(R.string.on_device_ai_cancel, null)
      .show()
  }

  private fun chooseZipformerModel() {
    AlertDialog.Builder(requireContext())
      .setTitle(R.string.dictation_compact_model)
      .setSingleChoiceItems(
        arrayOf(ZipformerModels.LABEL),
        if (zipformerModels.isInstalled()) 0 else -1,
      ) { dialog, _ ->
        dialog.dismiss()
        onZipformerModelClicked()
      }
      .setNegativeButton(R.string.on_device_ai_cancel, null)
      .show()
  }

  private fun onZipformerModelClicked() {
    when {
      !FeaturePlugins.isOfflineDictationInstalled(requireContext()) || zipformerModels.isBundled() ->
        com.google.android.accessibility.talkback.appstore.OnDemandPluginPrompt.promptAndInstall(
          requireActivity(),
          FeaturePlugins.DICTATION,
          getString(R.string.optional_offline_dictation),
        ) {
          if (isAdded) refresh()
        }
      zipformerModels.state is ZipformerModels.State.Downloading -> zipformerModels.cancelDownload()
      zipformerModels.isInstalled() -> zipformerModelActions()
      isMetered() ->
        AlertDialog.Builder(requireContext())
          .setTitle(R.string.on_device_ai_metered_title)
          .setMessage(size(ZipformerModels.TOTAL_BYTES))
          .setPositiveButton(R.string.on_device_ai_metered_download) { _, _ ->
            zipformerModels.startDownload()
          }
          .setNegativeButton(R.string.on_device_ai_cancel, null)
          .show()
      else -> zipformerModels.startDownload()
    }
  }

  /** Offers to delete the downloaded Zipformer model. */
  private fun zipformerModelActions() {
    AlertDialog.Builder(requireContext())
      .setTitle(ZipformerModels.LABEL)
      .setItems(arrayOf(getString(R.string.manage_models_delete))) { _, _ ->
        confirmDeleteZipformer()
      }
      .setNegativeButton(R.string.on_device_ai_cancel, null)
      .show()
  }

  private fun confirmDeleteZipformer() {
    AlertDialog.Builder(requireContext())
      .setTitle(getString(R.string.manage_models_delete_title, ZipformerModels.LABEL))
      .setMessage(
        getString(R.string.manage_models_delete_message, size(ZipformerModels.TOTAL_BYTES))
      )
      .setPositiveButton(R.string.manage_models_delete) { _, _ -> zipformerModels.delete() }
      .setNegativeButton(R.string.on_device_ai_cancel, null)
      .show()
  }

  /** Speaks each quarter of the Zipformer download and its end, because the numbers change silently. */
  private fun announceZipformerProgress(state: ZipformerModels.State) {
    val view = view ?: return
    if (state is ZipformerModels.State.Downloading) {
      val milestone = zipformerModels.percent(state) / 25 * 25
      if (milestone > zipformerAnnouncedMilestone) {
        view.announceForAccessibility(getString(R.string.on_device_ai_announce_progress, milestone))
      }
      zipformerAnnouncedMilestone = milestone
      zipformerDownloading = true
    } else {
      if (zipformerDownloading && zipformerModels.isInstalled()) {
        view.announceForAccessibility(getString(R.string.on_device_ai_announce_done))
      }
      zipformerAnnouncedMilestone = -1
      zipformerDownloading = false
    }
  }

  private fun size(bytes: Long): String = Formatter.formatShortFileSize(requireContext(), bytes)

  private fun isMetered(): Boolean =
    (requireContext().getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager)
      .isActiveNetworkMetered

  private fun errorText(failure: ModelFiles.Failure) =
    when (failure) {
      ModelFiles.Failure.NETWORK -> R.string.on_device_ai_error_network
      ModelFiles.Failure.HTTP -> R.string.on_device_ai_error_http
      ModelFiles.Failure.SIZE_MISMATCH,
      ModelFiles.Failure.HASH_MISMATCH -> R.string.on_device_ai_error_corrupt
      ModelFiles.Failure.STORAGE -> R.string.on_device_ai_error_storage
      ModelFiles.Failure.LOW_SPACE -> R.string.on_device_ai_error_low_space
      ModelFiles.Failure.TIME_LIMIT -> R.string.on_device_ai_error_time_limit
    }

  private fun onClick(key: String, action: () -> Unit): Preference =
    findPreference<Preference>(key)!!.apply {
      setOnPreferenceClickListener {
        action()
        true
      }
    }
}
