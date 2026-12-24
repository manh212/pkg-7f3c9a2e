package com.google.android.accessibility.talkback.subtitles

import android.os.Bundle
import android.text.InputFilter
import androidx.preference.EditTextPreference
import com.google.android.accessibility.talkback.BuildConfig
import com.google.android.accessibility.talkback.actor.gemini.GeminiApiKey
import android.view.View
import android.widget.Toast
import androidx.preference.ListPreference
import androidx.preference.Preference
import androidx.preference.SeekBarPreference
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.imagecaption.OcrModelDownload
import com.google.android.accessibility.talkback.imagecaption.TesseractOcr
import com.google.android.accessibility.talkback.preference.base.TalkbackBaseFragment
import com.google.android.accessibility.utils.SharedPreferencesUtils

/** Settings only. Start/stop remains in the existing subtitle gesture or context menu. */
class SubtitleSettingsFragment : TalkbackBaseFragment(R.xml.subtitle_preferences) {
  private val preview = VoicePreview()

  override fun onStop() {
    preview.stop()
    super.onStop()
  }

  override fun getTitle(): CharSequence = getString(R.string.subtitle_settings_title)

  override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
    super.onCreatePreferences(savedInstanceState, rootKey)
    for (key in listOf(SubtitleSettings.ENGINE, SubtitleSettings.REGION,
        SubtitleSettings.SPEECH, SubtitleSettings.INTERVAL,
        SubtitleSettings.GEMINI_VOICE, SubtitleSettings.GEMINI_CHANNEL)) {
      findPreference<ListPreference>(key)?.apply {
        if (key == SubtitleSettings.ENGINE && value == "mlkit") {
          value = SubtitleSettings.OFFLINE_ENGINE
        }
        summaryProvider = ListPreference.SimpleSummaryProvider.getInstance()
        setOnPreferenceChangeListener { _, value ->
          val engine = if (key == SubtitleSettings.ENGINE) value.toString() else null
          val voice = if (key == SubtitleSettings.GEMINI_VOICE) value.toString() else null
          if (engine != null || voice != null) refresh(engine, voice)
          // REGION and other values are persisted after this callback.
          view?.post { refresh() }
          true
        }
      }
    }
    val prefs = SharedPreferencesUtils.getSharedPreferences(requireContext())
    val voices = GeminiVoices.names
    val sample = findPreference<Preference>(SubtitleSettings.PREVIEW)
    findPreference<ListPreference>(SubtitleSettings.PRESET)?.apply {
      entries = (listOf("Theo giọng người nói") + voices.map(GeminiVoices::label)).toTypedArray<CharSequence>()
      entryValues = (listOf("") + voices).toTypedArray<CharSequence>()
      summaryProvider = ListPreference.SimpleSummaryProvider.getInstance()
      sample?.isEnabled = !value.isNullOrBlank()
      setOnPreferenceChangeListener { _, chosen ->
        preview.stop()
        sample?.isEnabled = chosen.toString().isNotBlank()
        true
      }
    }
    sample?.setOnPreferenceClickListener {
      val key = GeminiApiKey.effectiveKey(prefs, BuildConfig.GEMINI_API_KEY)
      val voice = prefs.getString(SubtitleSettings.PRESET, "").orEmpty()
      if (key.isBlank()) Toast.makeText(requireContext(), R.string.gemini_model_needs_key, Toast.LENGTH_SHORT).show()
      else if (voice.isNotBlank()) preview.play(key, voice) {
        context?.let { Toast.makeText(it, "Không nghe thử được giọng này", Toast.LENGTH_SHORT).show() }
      }
      true
    }
    findPreference<EditTextPreference>(SubtitleSettings.GLOSSARY)?.setOnBindEditTextListener { editor ->
      editor.setSingleLine(false)
      editor.minLines = 3
      editor.filters = arrayOf(InputFilter.LengthFilter(2000))
      editor.hint = "Ví dụ, giữ nguyên tên Meridian và dịch screen reader thành trình đọc màn hình"
    }
    val defaults = mapOf(
      SubtitleSettings.LEFT to 0, SubtitleSettings.TOP to 0,
      SubtitleSettings.RIGHT to 100, SubtitleSettings.BOTTOM to 20
    )
    for ((key, default) in defaults) {
      findPreference<SeekBarPreference>(key)?.apply {
        min = 0
        max = 100
        showSeekBarValue = true
        seekBarIncrement = 1
        setDefaultValue(default)
        setOnPreferenceChangeListener { _, value ->
          val prefs = SharedPreferencesUtils.getSharedPreferences(requireContext())
          fun edge(name: String) =
            if (name == key) value as Int else prefs.getInt(name, defaults.getValue(name))
          val valid = edge(SubtitleSettings.LEFT) < edge(SubtitleSettings.RIGHT) &&
            edge(SubtitleSettings.TOP) < edge(SubtitleSettings.BOTTOM)
          if (!valid) Toast.makeText(requireContext(), R.string.subtitle_invalid_region,
            Toast.LENGTH_SHORT).show()
          valid
        }
      }
    }
    refresh()
  }

  override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
    super.onViewCreated(view, savedInstanceState)
    val download =
      findPreference<Preference>(getString(R.string.pref_ocr_data_download_key)) ?: return
    download.setOnPreferenceClickListener {
      if (!com.google.android.accessibility.talkback.appstore.FeaturePlugins.isOfflineOcrInstalled(requireContext())) {
        com.google.android.accessibility.talkback.appstore.OnDemandPluginPrompt.promptAndInstall(
          requireActivity(),
          com.google.android.accessibility.talkback.appstore.FeaturePlugins.OCR,
          getString(R.string.optional_offline_ocr),
        ) {
          if (isAdded) refresh()
        }
        return@setOnPreferenceClickListener true
      }
      OcrModelDownload.start(requireContext())
      true
    }
    OcrModelDownload.status.observe(viewLifecycleOwner) { status ->
      refreshDownload(download, status)
    }
  }

  override fun onResume() {
    super.onResume()
    refresh()
  }

  private fun refreshDownload(download: Preference, status: OcrModelDownload.Status) {
    val ready = TesseractOcr.isDataDownloaded(requireContext())
    download.isEnabled = status.progress == null && !ready
    download.summary =
      when {
        status.progress != null ->
          getString(R.string.ocr_offline_download_progress, status.progress)
        ready -> getString(R.string.summary_ocr_data_downloaded)
        status.failed -> getString(R.string.summary_ocr_data_download_failed)
        else -> getString(R.string.summary_ocr_data_not_downloaded)
      }
  }

  private fun refresh(engineSelection: String? = null, voiceSelection: String? = null) {
    val prefs = SharedPreferencesUtils.getSharedPreferences(requireContext())
    val gemini = (engineSelection ?: SubtitleSettings.engine(prefs)) == SubtitleSettings.LIVE_ENGINE
    val voice = voiceSelection ?: SubtitleSettings.geminiVoice(prefs)
    for (key in listOf(SubtitleSettings.REGION, SubtitleSettings.INTERVAL, SubtitleSettings.SPEECH)) {
      findPreference<Preference>(key)?.isVisible = !gemini
    }
    val custom = !gemini && SubtitleSettings.region(prefs) == "custom"
    for (key in listOf(SubtitleSettings.LEFT, SubtitleSettings.TOP,
        SubtitleSettings.RIGHT, SubtitleSettings.BOTTOM)) {
      findPreference<Preference>(key)?.isVisible = custom
    }
    findPreference<Preference>(getString(R.string.pref_ocr_data_download_key))?.isVisible = !gemini
    findPreference<Preference>(SubtitleSettings.GEMINI_VOICE)?.isVisible = gemini
    for (key in listOf(SubtitleSettings.GLOSSARY, SubtitleSettings.DUCK)) {
      findPreference<Preference>(key)?.isVisible = gemini
    }
    for (key in listOf(SubtitleSettings.PRESET, SubtitleSettings.PREVIEW)) {
      findPreference<Preference>(key)?.isVisible = gemini && voice == SubtitleSettings.VOICE_GEMINI
    }
    if (!gemini || voice != SubtitleSettings.VOICE_GEMINI) preview.stop()
    findPreference<Preference>(SubtitleSettings.GEMINI_CHANNEL)?.isVisible =
      gemini && voice == SubtitleSettings.VOICE_GEMINI
    findPreference<Preference>("pref_subtitle_category_voice")?.isVisible = gemini
    findPreference<Preference>("pref_subtitle_category_translate")?.isVisible = gemini
  }
}
