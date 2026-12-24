package com.google.android.accessibility.talkback.actor.gemini

import android.content.Context
import android.content.SharedPreferences
import android.net.ConnectivityManager
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.preference.CheckBoxPreference
import androidx.preference.DropDownPreference
import androidx.preference.ListPreference
import androidx.preference.Preference
import androidx.preference.PreferenceCategory
import androidx.preference.PreferenceFragmentCompat
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.actor.gemini.local.DownloadProgress
import com.google.android.accessibility.talkback.actor.gemini.local.LocalModel
import com.google.android.accessibility.talkback.actor.gemini.local.LocalModelManager
import com.google.android.accessibility.talkback.actor.gemini.local.LocalModelManager.State
import com.google.android.accessibility.talkback.actor.gemini.local.ManageModelsFragment
import com.google.android.accessibility.talkback.actor.gemini.local.OnDeviceAiSettings
import com.google.android.accessibility.talkback.actor.gemini.local.OnDeviceAiSettings.Support
import com.google.android.accessibility.talkback.appstore.FeaturePlugins
import com.google.android.accessibility.talkback.appstore.FeaturePlugins
import com.google.android.accessibility.talkback.appstore.OnDemandPluginPrompt
import com.google.android.accessibility.talkback.appstore.PluginManager
import com.google.android.accessibility.utils.SharedPreferencesUtils

/**
 * Unified AI settings screen:
 * - First dropdown: Online / Offline mode
 * - Online: Provider dropdown + single Settings row for the selected provider
 * - Offline: Model dropdown + Download button right below it + Manage + optional Engine + Performance (Timeout dropdown)
 * Every row is a single clean control with no verbose description text.
 */
class UnifiedAiSettingsController(private val fragment: PreferenceFragmentCompat) {

  companion object {
    const val KEY_MODE = "pref_ai_mode_choice"
    const val MODE_ONLINE = "online"
    const val MODE_OFFLINE = "offline"
  }

  private lateinit var prefs: SharedPreferences
  private lateinit var manager: LocalModelManager

  private lateinit var modePref: DropDownPreference
  private lateinit var onlineGroup: PreferenceCategory
  private lateinit var providerPref: DropDownPreference
  private lateinit var providerSettingsPref: Preference

  private lateinit var offlineModelsCategory: PreferenceCategory
  private lateinit var offlinePerfCategory: PreferenceCategory
  private lateinit var modelPref: DropDownPreference
  private lateinit var statusPref: Preference
  private lateinit var managePref: Preference
  private lateinit var installEnginePref: Preference
  private lateinit var shortPromptsPref: CheckBoxPreference
  private lateinit var timeoutPref: DropDownPreference

  private var selectedMode: String = MODE_ONLINE
  private var selectedProvider: AiProvider = AiProvider.GEMINI
  private var lastModelLabels: List<String> = emptyList()
  private var lastAnnounced = -1
  private var wasDownloading = false

  private val listener: () -> Unit = {
    if (fragment.isAdded) {
      if (selectedMode == MODE_OFFLINE && manager.isReady() && !OnDeviceAiSettings.isOnDevice(prefs)) {
        OnDeviceAiSettings.setOnDevice(prefs, true)
      }
      refresh()
    }
  }

  fun setUp() {
    val context = fragment.requireContext()
    prefs = SharedPreferencesUtils.getSharedPreferences(context)
    manager = LocalModelManager.get(context)

    modePref = fragment.findPreference(KEY_MODE)!!
    onlineGroup = fragment.findPreference("pref_ai_online_group")!!
    providerPref = fragment.findPreference(AiProviderPreferences.KEY_CHOICE)!!
    providerSettingsPref = fragment.findPreference("pref_ai_provider_settings")!!
    offlineModelsCategory = fragment.findPreference("pref_ai_offline_models")!!
    offlinePerfCategory = fragment.findPreference("pref_ai_offline_perf")!!
    modelPref = fragment.findPreference("pref_ai_offline_model")!!
    timeoutPref = fragment.findPreference("pref_ai_offline_timeout")!!

    val localEngineInstalled = PluginManager.isInstalled(context, FeaturePlugins.LOCAL_LLM)
    selectedMode =
      if (localEngineInstalled && OnDeviceAiSettings.isOnDevice(prefs)) MODE_OFFLINE else MODE_ONLINE
    selectedProvider = AiProvider.active(prefs)

    // 1. First dropdown: Online / Offline (show Offline only when local_llm plugin is installed)
    modePref.entries = if (localEngineInstalled) arrayOf("Trực tuyến", "Ngoại tuyến") else arrayOf("Trực tuyến")
    modePref.entryValues = if (localEngineInstalled) arrayOf(MODE_ONLINE, MODE_OFFLINE) else arrayOf(MODE_ONLINE)
    modePref.value = selectedMode
    modePref.summaryProvider = ListPreference.SimpleSummaryProvider.getInstance()
    modePref.setOnPreferenceChangeListener { _, newValue ->
      val chosen = newValue.toString()
      selectedMode = chosen
      GeminiFunctionUtils.setImageDescriptionOfflineRequested(prefs, chosen == MODE_OFFLINE)
      if (chosen == MODE_ONLINE) {
        OnDeviceAiSettings.setOnDevice(prefs, false)
      } else {
        OnDeviceAiSettings.setOnDevice(prefs, manager.isReady())
      }
      refresh()
      true
    }

    // 2. Online: Provider dropdown + single provider settings row
    val allProviders = AiProvider.entries
    providerPref.entries = allProviders.map { context.getString(it.label) }.toTypedArray()
    providerPref.entryValues = allProviders.map { it.id }.toTypedArray()
    providerPref.value = selectedProvider.id
    providerPref.summaryProvider = ListPreference.SimpleSummaryProvider.getInstance()
    providerPref.setOnPreferenceChangeListener { _, newValue ->
      val chosen = AiProvider.of(newValue.toString()) ?: AiProvider.GEMINI
      selectedProvider = chosen
      AiProvider.setActive(prefs, chosen)
      refresh()
      true
    }

    // 3. Offline: Model dropdown + Download button right below it + Manage + optional Engine + Perf
    modelPref.order = 0
    modelPref.summaryProvider = ListPreference.SimpleSummaryProvider.getInstance()
    modelPref.setOnPreferenceChangeListener { _, newValue ->
      val chosen = manager.availableModels().firstOrNull { it.id == newValue.toString() }
      if (chosen != null) {
        if (support(chosen) == Support.NOT_ENOUGH_RAM) {
          toast(R.string.on_device_ai_model_too_big)
          false
        } else {
          OnDeviceAiSettings.setPreferredModel(prefs, chosen)
          if (selectedMode == MODE_OFFLINE && manager.isReady()) {
            OnDeviceAiSettings.setOnDevice(prefs, true)
          }
          refresh()
          true
        }
      } else {
        false
      }
    }

    statusPref =
      action(context, "pref_ai_offline_status", R.string.pref_on_device_ai_download) {
        onStatusClicked()
      }.apply { order = 1 }

    managePref =
      Preference(context).apply {
        key = "pref_ai_offline_manage"
        order = 2
        isPersistent = false
        layoutResource = R.layout.listitem_2texts
        setTitle(R.string.pref_on_device_ai_manage)
        fragment = ManageModelsFragment::class.java.name
      }

    installEnginePref =
      Preference(context).apply {
        key = "pref_ai_offline_install_engine"
        order = 3
        isPersistent = false
        layoutResource = R.layout.listitem_2texts
        setTitle(R.string.pref_on_device_ai_install_engine)
        setOnPreferenceClickListener {
          OnDemandPluginPrompt.promptAndInstall(
            context,
            FeaturePlugins.LOCAL_LLM,
            context.getString(R.string.title_pref_on_device_ai),
          )
          true
        }
      }

    shortPromptsPref =
      checkBox(context, OnDeviceAiSettings.PREF_SHORT_PROMPTS, R.string.pref_on_device_ai_short_prompts) { short ->
        OnDeviceAiSettings.setShortPrompts(prefs, short)
        true
      }.apply { order = 0 }

    val timeoutChoices = OnDeviceAiSettings.TIMEOUT_CHOICES_SECONDS
    timeoutPref.order = 1
    timeoutPref.entries = timeoutChoices.map { timeoutLabel(it) }.toTypedArray()
    timeoutPref.entryValues = timeoutChoices.map { it.toString() }.toTypedArray()
    timeoutPref.summaryProvider = ListPreference.SimpleSummaryProvider.getInstance()
    timeoutPref.setOnPreferenceChangeListener { _, newValue ->
      newValue.toString().toIntOrNull()?.let { seconds ->
        OnDeviceAiSettings.setTimeoutSeconds(prefs, seconds)
      }
      refresh()
      true
    }

    listOf(statusPref, managePref, installEnginePref).forEach {
      offlineModelsCategory.addPreference(it)
    }
    offlinePerfCategory.addPreference(shortPromptsPref)

    refresh()
  }

  fun onStart() {
    manager.addListener(listener)
    refresh()
  }

  fun onStop() {
    manager.removeListener(listener)
  }

  fun onResume() {
    if (OnDeviceAiSettings.isOnDevice(prefs) && selectedMode != MODE_OFFLINE) {
      selectedMode = MODE_OFFLINE
    }
    refresh()
  }

  fun refresh() {
    val context = fragment.context ?: return
    val localEngineInstalled = PluginManager.isInstalled(context, FeaturePlugins.LOCAL_LLM)
    val expectedEntries =
      if (localEngineInstalled) arrayOf("Trực tuyến", "Ngoại tuyến") else arrayOf("Trực tuyến")
    val expectedValues =
      if (localEngineInstalled) arrayOf(MODE_ONLINE, MODE_OFFLINE) else arrayOf(MODE_ONLINE)
    if (!modePref.entryValues.contentEquals(expectedValues)) {
      modePref.entries = expectedEntries
      modePref.entryValues = expectedValues
    }
    if (!localEngineInstalled && selectedMode == MODE_OFFLINE) {
      selectedMode = MODE_ONLINE
    }
    val isOffline = selectedMode == MODE_OFFLINE
    if (modePref.value != selectedMode) {
      modePref.value = selectedMode
    }

    onlineGroup.isVisible = !isOffline
    offlineModelsCategory.isVisible = isOffline
    offlinePerfCategory.isVisible = isOffline

    if (!isOffline) {
      if (providerPref.value != selectedProvider.id) {
        providerPref.value = selectedProvider.id
      }
      val configurable = selectedProvider != AiProvider.NONE
      providerSettingsPref.isVisible = configurable
      if (configurable) {
        val label = context.getString(selectedProvider.label)
        providerSettingsPref.title = context.getString(R.string.title_ai_provider_settings, label)
        providerSettingsPref.summary = null
        providerSettingsPref.fragment =
          if (selectedProvider == AiProvider.GEMINI) GeminiSettingsFragment::class.java.name
          else AiProviderFragment::class.java.name
        providerSettingsPref.extras.putString(AiProviderFragment.ARG_PROVIDER, selectedProvider.id)
      }
      return
    }

    val models = manager.availableModels()
    val model = manager.preferredModel()
    val state = manager.state
    val busy = state is State.Downloading || state == State.Importing
    val support = support(model)
    val engineInstalled = PluginManager.isInstalled(context, FeaturePlugins.LOCAL_LLM)

    val labels = models.map { compactModelLabel(it) }
    if (labels != lastModelLabels) {
      lastModelLabels = labels
      modelPref.entries = labels.toTypedArray()
      modelPref.entryValues = models.map { it.id }.toTypedArray()
    }
    if (modelPref.value != model.id) {
      modelPref.value = model.id
    }
    modelPref.isEnabled = !busy

    val installed = manager.store.isInstalled(model)
    statusPref.isVisible = true
    statusPref.summary = null
    when {
      state is State.Downloading -> {
        val percent = DownloadProgress.percent(state.bytes, state.model.sizeBytes)
        statusPref.title = context.getString(R.string.pref_on_device_ai_downloading, percent)
        statusPref.isEnabled = true
      }
      state == State.Importing -> {
        statusPref.setTitle(R.string.pref_on_device_ai_importing)
        statusPref.isEnabled = false
      }
      installed -> {
        statusPref.setTitle(R.string.on_device_ai_tag_downloaded)
        statusPref.isEnabled = false
      }
      else -> {
        statusPref.title = context.getString(R.string.pref_on_device_ai_download, sizeLabel(model))
        statusPref.isEnabled = support != Support.UNSUPPORTED_CPU
      }
    }

    installEnginePref.isVisible = !engineInstalled && support != Support.UNSUPPORTED_CPU
    installEnginePref.summary = null

    shortPromptsPref.isChecked = OnDeviceAiSettings.shortPrompts(prefs)
    shortPromptsPref.summary = null
    val timeoutStr = OnDeviceAiSettings.timeoutSeconds(prefs).toString()
    if (timeoutPref.value != timeoutStr) {
      timeoutPref.value = timeoutStr
    }

    managePref.summary = null

    announceProgress(state)
  }

  private fun announceProgress(state: State) {
    val view = fragment.view ?: return
    if (state is State.Downloading) {
      val milestone = DownloadProgress.milestone(state.bytes, state.model.sizeBytes)
      if (milestone > lastAnnounced) {
        view.announceForAccessibility(fragment.getString(R.string.on_device_ai_announce_progress, milestone))
      }
      lastAnnounced = milestone
      wasDownloading = true
    } else {
      if (wasDownloading && manager.isReady()) {
        view.announceForAccessibility(fragment.getString(R.string.on_device_ai_announce_done))
      }
      lastAnnounced = -1
      wasDownloading = false
    }
  }

  private fun onStatusClicked() {
    val context = fragment.requireContext()
    val model = manager.preferredModel()
    when {
      manager.state is State.Downloading -> manager.cancelDownload()
      manager.store.isInstalled(model) -> {}
      !PluginManager.isInstalled(context, FeaturePlugins.LOCAL_LLM) -> {
        toast(R.string.pref_on_device_ai_install_engine)
        installEnginePref.performClick()
      }
      isMetered() -> confirmMeteredDownload(model)
      else -> manager.startDownload(model)
    }
  }

  private fun confirmMeteredDownload(model: LocalModel) {
    AlertDialog.Builder(fragment.requireContext())
      .setTitle(R.string.on_device_ai_metered_title)
      .setMessage(R.string.on_device_ai_metered_message)
      .setPositiveButton(R.string.on_device_ai_metered_download) { _, _ ->
        manager.startDownload(model)
      }
      .setNegativeButton(R.string.on_device_ai_cancel, null)
      .show()
  }

  private fun timeoutLabel(seconds: Int): String {
    val minutes = seconds / 60
    return fragment.resources.getQuantityString(R.plurals.on_device_ai_timeout_minutes, minutes, minutes)
  }

  private fun isMetered(): Boolean =
    (fragment.requireContext().getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager)
      .isActiveNetworkMetered

  private fun compactModelLabel(model: LocalModel): String {
    val downloaded =
      if (manager.store.isInstalled(model)) " · ${fragment.getString(R.string.on_device_ai_tag_downloaded)}"
      else ""
    return "${model.name} (${sizeLabel(model)}$downloaded)"
  }

  private fun sizeLabel(model: LocalModel) = "%.1f GB".format(model.sizeBytes / 1_000_000_000.0)

  private fun checkBox(
    context: Context,
    key: String,
    title: Int,
    onChange: (Boolean) -> Boolean,
  ) =
    CheckBoxPreference(context).apply {
      this.key = key
      isPersistent = false
      layoutResource = R.layout.listitem_2texts
      setTitle(title)
      setOnPreferenceChangeListener { _, newValue -> onChange(newValue as Boolean) }
    }

  private fun action(context: Context, key: String, title: Int, onClick: () -> Unit) =
    Preference(context).apply {
      this.key = key
      isPersistent = false
      layoutResource = R.layout.listitem_2texts
      setTitle(title)
      setOnPreferenceClickListener {
        onClick()
        true
      }
    }

  private fun support(model: LocalModel): Support =
    manager.support(model).let {
      if (it == Support.NOT_ENOUGH_RAM && OnDeviceAiSettings.ignoreMemoryLimits(prefs)) {
        Support.OK
      } else {
        it
      }
    }

  private fun toast(message: Int) {
    Toast.makeText(fragment.requireContext(), message, Toast.LENGTH_LONG).show()
  }
}
