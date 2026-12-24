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

package com.google.android.accessibility.talkback.translation

import com.google.android.accessibility.talkback.appstore.MeridianReaderGate
import android.content.ClipboardManager
import android.content.SharedPreferences
import android.icu.text.ListFormatter
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.widget.doAfterTextChanged
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.utils.ClipboardHistory
import com.google.android.accessibility.utils.SharedPreferencesUtils
import com.google.android.accessibility.utils.widget.KeyboardSafeEditText
import com.google.android.libraries.accessibility.utils.log.LogUtils
import java.util.Locale

class ManualTranslationActivity : AppCompatActivity() {
  private lateinit var prefs: SharedPreferences
  private val main = Handler(Looper.getMainLooper())
  private var translator: Translator? = null
  private var activeRequest: Translator.RequestHandle? = null
  private var requestSerial = 0
  private var translating = false
  private var translatedText = ""

  internal lateinit var sourceButton: Button
  internal lateinit var targetButton: Button
  internal lateinit var swapButton: Button
  internal lateinit var inputEditText: KeyboardSafeEditText
  internal lateinit var pasteButton: Button
  internal lateinit var translateButton: Button
  internal lateinit var cancelButton: Button
  internal lateinit var copyButton: Button
  internal lateinit var clearButton: Button
  internal lateinit var statusView: TextView
  internal lateinit var resultView: TextView

  internal var translateRunner:
    ((String, String?, String?, (Translator.Result) -> Unit) -> Translator.RequestHandle)? =
    null

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    title = getString(R.string.command_manual_translation)
    supportActionBar?.setDisplayHomeAsUpEnabled(true)
    prefs = SharedPreferencesUtils.getSharedPreferences(this)

    val density = resources.displayMetrics.density
    val pad = (16 * density).toInt()
    val gap = (8 * density).toInt()
    val minTouch = (48 * density).toInt()

    val column =
      LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(pad, pad, pad, pad)
      }

    fun button(viewId: Int, label: Int? = null, action: () -> Unit): Button =
      Button(this).apply {
        id = viewId
        minHeight = minTouch
        label?.let { setText(it) }
        setOnClickListener { action() }
      }

    sourceButton = button(R.id.manual_translation_source) { chooseSource() }
    column.addView(sourceButton, fullWidthParams())

    targetButton = button(R.id.manual_translation_target) { chooseTarget() }
    column.addView(targetButton, fullWidthParams(topMargin = gap))

    swapButton = button(R.id.manual_translation_swap, R.string.title_pref_translation_swap) { swapLanguages() }
    column.addView(swapButton, fullWidthParams(topMargin = gap))

    inputEditText =
      KeyboardSafeEditText(this).apply {
        id = R.id.manual_translation_input
        isSaveEnabled = false
        hint = getString(R.string.translation_manual_input_hint)
        minLines = 3
        gravity = Gravity.TOP or Gravity.START
        inputType =
          InputType.TYPE_CLASS_TEXT or
            InputType.TYPE_TEXT_FLAG_MULTI_LINE or
            InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        maxLines = 8
      }
    column.addView(inputEditText, fullWidthParams(topMargin = gap))

    pasteButton = button(R.id.manual_translation_paste, R.string.translation_manual_paste) { pasteText() }
    column.addView(pasteButton, fullWidthParams(topMargin = gap))

    clearButton = button(R.id.manual_translation_clear, R.string.translation_manual_clear) { clearContent() }
    column.addView(clearButton, fullWidthParams(topMargin = gap))

    translateButton = button(R.id.manual_translation_translate, R.string.translation_title) { requestTranslation() }
    column.addView(translateButton, fullWidthParams(topMargin = gap))

    cancelButton = button(R.id.manual_translation_cancel, R.string.translation_manual_cancel) { cancelTranslation() }
    cancelButton.visibility = View.GONE
    column.addView(cancelButton, fullWidthParams(topMargin = gap))

    statusView =
      TextView(this).apply {
        id = R.id.manual_translation_status
        isSaveEnabled = false
        textSize = 16f
        visibility = View.GONE
      }
    column.addView(statusView, fullWidthParams(topMargin = gap))

    resultView =
      TextView(this).apply {
        id = R.id.manual_translation_result
        isSaveEnabled = false
        textSize = 18f
        setTextIsSelectable(true)
        visibility = View.GONE
      }
    column.addView(resultView, fullWidthParams(topMargin = gap))

    copyButton = button(R.id.manual_translation_copy, R.string.translation_manual_copy) { copyResult() }
    copyButton.isEnabled = false
    column.addView(copyButton, fullWidthParams(topMargin = gap))

    val scroll =
      ScrollView(this).apply {
        isFillViewport = true
        fitsSystemWindows = true
        addView(column)
      }
    setContentView(scroll)

    val retained = lastCustomNonConfigurationInstance as? Draft
    val draft = retained ?: Draft(
      savedInstanceState?.getString(STATE_INPUT).orEmpty(),
      savedInstanceState?.getString(STATE_RESULT).orEmpty(),
    )
    inputEditText.setText(draft.input)
    if (draft.result.isNotEmpty()) showResult(draft.result)
    inputEditText.doAfterTextChanged { invalidateTranslation() }
    refreshLanguageButtons()
  }

  override fun onSupportNavigateUp(): Boolean {
    finish()
    return true
  }

  override fun onRetainCustomNonConfigurationInstance(): Any =
    Draft(inputEditText.text?.toString().orEmpty(), translatedText)

  override fun onSaveInstanceState(outState: Bundle) {
    super.onSaveInstanceState(outState)
    val input = inputEditText.text?.toString().orEmpty()
    if (input.length <= MAX_SAVED_STATE_CHARS) outState.putString(STATE_INPUT, input)
    if (translatedText.length <= MAX_SAVED_STATE_CHARS - input.length) {
      outState.putString(STATE_RESULT, translatedText)
    }
  }

  override fun onDestroy() {
    cancelPendingRequest()
    main.removeCallbacksAndMessages(null)
    guarded("close translator", {}) { translator?.shutdown() }
    translator = null
    super.onDestroy()
  }

  private fun getOrCreateTranslator(): Translator =
    translator ?: Translator(applicationContext).also { translator = it }

  private fun refreshLanguageButtons() {
    val source = TranslationSettings.manualSource(prefs)
    val sourceLabel =
      source?.let { TranslationLanguages.name(it) } ?: getString(R.string.translation_detect)
    sourceButton.text = getString(R.string.translation_manual_source_fmt, sourceLabel)

    val targetLabel =
      if (TranslationSettings.manualTargetFollowsDevice(prefs)) {
        getString(
          R.string.translation_device_language,
          TranslationLanguages.name(TranslationSettings.manualTarget(prefs)),
        )
      } else {
        TranslationLanguages.name(TranslationSettings.manualTarget(prefs))
      }
    targetButton.text = getString(R.string.translation_manual_target_fmt, targetLabel)
    swapButton.visibility = if (source != null) View.VISIBLE else View.GONE
  }

  private fun availableLanguages(): List<String> {
    val chosen = TranslationService.of(prefs.getString(TranslationSettings.PREF_SERVICE, null))
    if (chosen != null && chosen != TranslationService.ON_DEVICE) return TranslationLanguages.sorted()
    val onDevice = OnDeviceTranslations.get()
    val service = TranslationSettings.service(prefs, onDevice != null)
    return TranslationLanguages.sorted(
      if (service == TranslationService.ON_DEVICE) onDevice?.languages else null
    )
  }

  private fun chooseLanguage(
    titleRes: Int,
    firstLabel: String,
    current: String?,
    onChoose: (String?) -> Unit,
  ) {
    guarded("choose language", { showStatus(getString(R.string.translation_manual_failed)) }) {
      val languages = availableLanguages()
      val labels = listOf(firstLabel) + languages.map { TranslationLanguages.name(it) }
      val checked = if (current == null) 0 else languages.indexOf(current).let { if (it < 0) -1 else it + 1 }
      AlertDialog.Builder(this)
        .setTitle(titleRes)
        .setSingleChoiceItems(labels.toTypedArray(), checked) { dialog, which ->
          dialog.dismiss()
          val selected = if (which == 0) null else languages[which - 1]
          if (selected != current) {
            onChoose(selected)
            invalidateTranslation()
            refreshLanguageButtons()
          }
        }
        .setNegativeButton(R.string.on_device_ai_cancel, null)
        .show()
    }
  }

  private fun chooseSource() {
    chooseLanguage(
      R.string.title_pref_translation_source,
      getString(R.string.translation_detect),
      TranslationSettings.manualSource(prefs),
    ) {
      TranslationSettings.setManualSource(prefs, it)
    }
  }

  private fun chooseTarget() {
    val deviceName = TranslationLanguages.name(TranslationLanguages.of(Locale.getDefault()))
    chooseLanguage(
      R.string.title_pref_translation_target,
      getString(R.string.translation_device_language, deviceName),
      if (TranslationSettings.manualTargetFollowsDevice(prefs)) null
      else TranslationSettings.manualTarget(prefs),
    ) {
      TranslationSettings.setManualTarget(prefs, it)
    }
  }

  private fun swapLanguages() {
    if (TranslationSettings.manualSource(prefs) == null) return
    TranslationSettings.swapManual(prefs)
    invalidateTranslation()
    refreshLanguageButtons()
    val source = TranslationSettings.manualSource(prefs) ?: return
    announce(swapButton, getString(
      R.string.translation_swapped,
      TranslationLanguages.name(source),
      TranslationLanguages.name(TranslationSettings.manualTarget(prefs)),
    ))
  }

  private fun pasteText() {
    guarded("paste", { showStatus(getString(R.string.translation_manual_paste_failed)) }) {
      val clip = getSystemService(ClipboardManager::class.java)?.primaryClip
      val text = if (clip != null && clip.itemCount > 0) clip.getItemAt(0).text else null
      if (text.isNullOrEmpty()) {
        showStatus(getString(R.string.translation_manual_paste_empty))
      } else {
        val editable = inputEditText.text ?: return
        val start = inputEditText.selectionStart.takeIf { it in 0..editable.length } ?: editable.length
        val end = inputEditText.selectionEnd.takeIf { it in 0..editable.length } ?: start
        editable.replace(minOf(start, end), maxOf(start, end), text)
        inputEditText.setSelection((minOf(start, end) + text.length).coerceAtMost(editable.length))
      }
    }
  }

  private var stopWatching: Runnable? = null

  private fun requestTranslation() {
    if (translating || isFinishing || isDestroyed || !MeridianReaderGate.check(this)) return
    val serial = ++requestSerial
    stopWatching = MeridianReaderGate.watch(this) { if (serial == requestSerial) cancelTranslation() }
    translating = true
    main.post {
      if (isCurrent(serial)) startTranslation(serial)
    }
  }

  private fun isCurrent(serial: Int): Boolean =
    translating && !isFinishing && !isDestroyed && serial == requestSerial

  private fun startTranslation(serial: Int) {
    if (!MeridianReaderGate.isEnabled(this)) { cancelTranslation(); return }
    guarded("start translation", { failRequest(serial) }) {
      val text = inputEditText.text?.toString().orEmpty()
      clearResult()
      if (text.isBlank()) {
        finishRequest()
        showStatus(getString(R.string.translation_nothing))
        return
      }

      val chosenSvc = TranslationSettings.service(prefs, OnDeviceTranslations.get() != null)
      if (chosenSvc == TranslationService.ON_DEVICE && OnDeviceTranslations.get() == null) {
        finishRequest()
        val stale = com.google.android.accessibility.talkback.appstore.PluginManager.isInstalled(
          this,
          com.google.android.accessibility.talkback.appstore.FeaturePlugins.OFFLINE_TRANSLATION,
        )
        com.google.android.accessibility.talkback.appstore.OnDemandPluginPrompt.promptAndInstall(
          this,
          com.google.android.accessibility.talkback.appstore.FeaturePlugins.OFFLINE_TRANSLATION,
          "Dịch ngoại tuyến và gói ngôn ngữ",
          forceReplace = stale,
        ) {
          if (!isFinishing && !isDestroyed) requestTranslation()
        }
        return
      }
      cancelButton.visibility = View.VISIBLE
      showStatus(getString(R.string.translation_manual_translating))
      val from = TranslationSettings.manualSource(prefs)
      val to = TranslationSettings.manualTarget(prefs)
      val callback: (Translator.Result) -> Unit = { result ->
        main.post {
          if (isCurrent(serial)) {
            if (!MeridianReaderGate.isEnabled(this)) { cancelTranslation(); return@post }
            guarded("receive translation", { failRequest(serial) }) { handleResult(result) }
          }
        }
      }
      activeRequest =
        translateRunner?.invoke(text, from, to, callback)
          ?: getOrCreateTranslator().translateUnlimitedCancellable(text, from, to, callback)
    }
  }

  private fun handleResult(result: Translator.Result) {
    when (result) {
      is Translator.Result.Downloading -> {
        val names =
          ListFormatter.getInstance()
            .format(result.languages.map { TranslationLanguages.name(it) })
        showStatus(getString(R.string.translation_downloading, names))
      }
      is Translator.Result.Done -> {
        showResult(result.translation.text)
        finishRequest()
        showStatus(getString(R.string.translation_manual_completed))
      }
      is Translator.Result.Failed -> {
        val message = TranslateCommand.failureText(this, result.failure, result.service)
        clearResult()
        finishRequest()
        showStatus(message)
      }
    }
  }

  private fun finishRequest() {
    stopWatching?.run()
    stopWatching = null
    translating = false
    activeRequest = null
    cancelButton.visibility = View.GONE
  }

  private fun failRequest(serial: Int) {
    if (!isCurrent(serial)) return
    cancelPendingRequest()
    clearResult()
    showStatus(getString(R.string.translation_manual_failed))
  }

  private fun showStatus(message: String) {
    statusView.text = message
    statusView.visibility = View.VISIBLE
    announce(statusView, if (message.length <= MAX_SPOKEN_STATUS_CHARS) message else message.take(MAX_SPOKEN_STATUS_CHARS) + "…")
  }

  private fun showResult(text: String) {
    translatedText = text
    resultView.text = text
    resultView.visibility = if (text.isEmpty()) View.GONE else View.VISIBLE
    copyButton.isEnabled = text.isNotEmpty()
  }

  private fun clearResult() = showResult("")

  private fun copyResult() {
    if (translatedText.isEmpty()) return
    guarded("copy translation", { showStatus(getString(R.string.translation_manual_copy_failed)) }) {
      if (ClipboardHistory.copy(this, translatedText)) {
        showStatus(getString(R.string.translation_manual_copied))
      } else {
        showStatus(getString(R.string.translation_manual_copy_failed))
      }
    }
  }

  private fun clearContent() {
    invalidateTranslation()
    inputEditText.setText("")
    announce(clearButton, getString(R.string.translation_manual_cleared))
  }

  private fun invalidateTranslation() {
    cancelPendingRequest()
    clearResult()
    statusView.text = ""
    statusView.visibility = View.GONE
  }

  private fun cancelTranslation() {
    if (!translating) return
    cancelPendingRequest()
    showStatus(getString(R.string.translation_manual_cancelled))
  }

  private fun cancelPendingRequest() {
    stopWatching?.run()
    stopWatching = null
    requestSerial++
    translating = false
    if (::cancelButton.isInitialized) cancelButton.visibility = View.GONE
    val pending = activeRequest
    activeRequest = null
    guarded("cancel translation", {}) { pending?.cancel() }
  }

  private fun announce(view: View, message: String) {
    guarded("announce status", {}) { view.announceForAccessibility(message) }
  }

  private inline fun guarded(operation: String, onFailure: () -> Unit, block: () -> Unit) {
    try {
      block()
    } catch (error: Exception) {
      LogUtils.e(TAG, error, "Manual translation: %s", operation)
      onFailure()
    } catch (error: LinkageError) {
      LogUtils.e(TAG, error, "Manual translation: %s", operation)
      onFailure()
    }
  }

  private fun fullWidthParams(topMargin: Int = 0): LinearLayout.LayoutParams =
    LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT,
        LinearLayout.LayoutParams.WRAP_CONTENT,
      )
      .apply { this.topMargin = topMargin }

  private data class Draft(val input: String, val result: String)

  companion object {
    private const val TAG = "ManualTranslation"
    private const val STATE_INPUT = "manual_translation_input"
    private const val STATE_RESULT = "manual_translation_result"
    private const val MAX_SPOKEN_STATUS_CHARS = 250
    private const val MAX_SAVED_STATE_CHARS = 100_000
  }
}
