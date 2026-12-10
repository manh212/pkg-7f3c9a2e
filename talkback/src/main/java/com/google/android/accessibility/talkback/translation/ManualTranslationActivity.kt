/*
 * Copyright 2026 SandFly contributors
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

import android.content.SharedPreferences
import android.icu.text.ListFormatter
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.utils.ClipboardHistory
import com.google.android.accessibility.utils.SharedPreferencesUtils
import com.google.android.accessibility.utils.widget.KeyboardSafeEditText
import java.util.Locale

/** Lightweight screen for entering or pasting arbitrary text and translating it on demand. */
class ManualTranslationActivity : AppCompatActivity() {

  private lateinit var prefs: SharedPreferences
  private var translator: Translator? = null
  private var activeRequest: Translator.RequestHandle? = null
  private var requestSerial = 0
  private var translatedText = ""

  internal lateinit var sourceButton: Button
  internal lateinit var targetButton: Button
  internal lateinit var swapButton: Button
  internal lateinit var inputEditText: KeyboardSafeEditText
  internal lateinit var translateButton: Button
  internal lateinit var copyButton: Button
  internal lateinit var clearButton: Button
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

    sourceButton =
      Button(this).apply {
        minHeight = minTouch
        setOnClickListener { chooseSource() }
      }
    column.addView(sourceButton, fullWidthParams())

    targetButton =
      Button(this).apply {
        minHeight = minTouch
        setOnClickListener { chooseTarget() }
      }
    column.addView(targetButton, fullWidthParams(topMargin = gap))

    swapButton =
      Button(this).apply {
        minHeight = minTouch
        text = getString(R.string.title_pref_translation_swap)
        setOnClickListener { swapLanguages() }
      }
    column.addView(swapButton, fullWidthParams(topMargin = gap))

    inputEditText =
      KeyboardSafeEditText(this).apply {
        hint = getString(R.string.translation_manual_input_hint)
        minLines = 3
        gravity = Gravity.TOP or Gravity.START
        inputType =
          InputType.TYPE_CLASS_TEXT or
            InputType.TYPE_TEXT_FLAG_MULTI_LINE or
            InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
      }
    column.addView(inputEditText, fullWidthParams(topMargin = gap))

    val actionRow =
      LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
      }

    translateButton =
      Button(this).apply {
        minHeight = minTouch
        text = getString(R.string.translation_title)
        setOnClickListener { runTranslation() }
      }
    actionRow.addView(translateButton, weightedParams())

    copyButton =
      Button(this).apply {
        minHeight = minTouch
        text = getString(R.string.translation_manual_copy)
        isEnabled = false
        setOnClickListener { copyResult() }
      }
    actionRow.addView(copyButton, weightedParams(startMargin = gap))

    clearButton =
      Button(this).apply {
        minHeight = minTouch
        text = getString(R.string.translation_manual_clear)
        setOnClickListener { clearContent() }
      }
    actionRow.addView(clearButton, weightedParams(startMargin = gap))

    column.addView(actionRow, fullWidthParams(topMargin = gap))

    resultView =
      TextView(this).apply {
        textSize = 18f
        setTextIsSelectable(true)
        visibility = View.GONE
      }
    column.addView(resultView, fullWidthParams(topMargin = (12 * density).toInt()))

    val scroll =
      ScrollView(this).apply {
        isFillViewport = true
        fitsSystemWindows = true
        addView(column)
      }
    setContentView(scroll)

    if (savedInstanceState != null) {
      inputEditText.setText(savedInstanceState.getString(STATE_INPUT, ""))
      translatedText = savedInstanceState.getString(STATE_RESULT, "")
      if (translatedText.isNotEmpty()) {
        resultView.text = translatedText
        resultView.visibility = View.VISIBLE
        copyButton.isEnabled = true
      }
    }

    refreshLanguageButtons()
  }

  override fun onSupportNavigateUp(): Boolean {
    finish()
    return true
  }

  override fun onSaveInstanceState(outState: Bundle) {
    super.onSaveInstanceState(outState)
    val input = inputEditText.text?.toString().orEmpty()
    if (input.length <= MAX_SAVED_STATE_CHARS) {
      outState.putString(STATE_INPUT, input)
    }
    if (translatedText.length <= MAX_SAVED_STATE_CHARS) {
      outState.putString(STATE_RESULT, translatedText)
    }
  }

  override fun onDestroy() {
    cancelPendingRequest()
    translator?.shutdown()
    translator = null
    super.onDestroy()
  }

  private fun getOrCreateTranslator(): Translator =
    translator ?: Translator(this).also { translator = it }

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
    val languages = availableLanguages()
    val labels = listOf(firstLabel) + languages.map { TranslationLanguages.name(it) }
    val checked = if (current == null) 0 else languages.indexOf(current) + 1
    AlertDialog.Builder(this)
      .setTitle(titleRes)
      .setSingleChoiceItems(labels.toTypedArray(), checked) { dialog, which ->
        dialog.dismiss()
        onChoose(if (which == 0) null else languages[which - 1])
        refreshLanguageButtons()
      }
      .setNegativeButton(R.string.on_device_ai_cancel, null)
      .show()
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
    TranslationSettings.swapManual(prefs)
    refreshLanguageButtons()
    val source = TranslationSettings.manualSource(prefs) ?: return
    val message =
      getString(
        R.string.translation_swapped,
        TranslationLanguages.name(source),
        TranslationLanguages.name(TranslationSettings.manualTarget(prefs)),
      )
    swapButton.announceForAccessibility(message)
  }

  private fun runTranslation() {
    cancelPendingRequest()
    val text = inputEditText.text?.toString()?.trim().orEmpty()
    if (text.isEmpty()) {
      translatedText = ""
      copyButton.isEnabled = false
      val emptyMessage = getString(R.string.translation_nothing)
      resultView.text = emptyMessage
      resultView.visibility = View.VISIBLE
      resultView.announceForAccessibility(emptyMessage)
      return
    }

    val serial = ++requestSerial
    translatedText = ""
    copyButton.isEnabled = false
    resultView.text = getString(R.string.translation_manual_translating)
    resultView.visibility = View.VISIBLE

    val from = TranslationSettings.manualSource(prefs)
    val to = TranslationSettings.manualTarget(prefs)
    val callback: (Translator.Result) -> Unit = { result ->
      runOnUiThread {
        if (!isFinishing && !isDestroyed && serial == requestSerial) {
          handleResult(result)
        }
      }
    }
    activeRequest =
      translateRunner?.invoke(text, from, to, callback)
        ?: getOrCreateTranslator().translateUnlimitedCancellable(text, from, to, callback)
  }

  private fun handleResult(result: Translator.Result) {
    when (result) {
      is Translator.Result.Downloading -> {
        val names =
          ListFormatter.getInstance()
            .format(result.languages.map { TranslationLanguages.name(it) })
        val message = getString(R.string.translation_downloading, names)
        resultView.text = message
        resultView.visibility = View.VISIBLE
        resultView.announceForAccessibility(message)
      }
      is Translator.Result.Done -> {
        activeRequest = null
        translatedText = result.translation.text
        resultView.text = translatedText
        resultView.visibility = View.VISIBLE
        copyButton.isEnabled = translatedText.isNotEmpty()
        resultView.announceForAccessibility(translatedText)
      }
      is Translator.Result.Failed -> {
        activeRequest = null
        translatedText = ""
        copyButton.isEnabled = false
        val message = TranslateCommand.failureText(this, result.failure, result.service)
        resultView.text = message
        resultView.visibility = View.VISIBLE
        resultView.announceForAccessibility(message)
      }
    }
  }

  private fun copyResult() {
    if (translatedText.isEmpty()) return
    ClipboardHistory.copy(this, translatedText)
    copyButton.announceForAccessibility(getString(R.string.translation_manual_copied))
  }

  private fun clearContent() {
    cancelPendingRequest()
    inputEditText.setText("")
    translatedText = ""
    resultView.text = ""
    resultView.visibility = View.GONE
    copyButton.isEnabled = false
    clearButton.announceForAccessibility(getString(R.string.translation_manual_cleared))
  }

  private fun cancelPendingRequest() {
    requestSerial++
    activeRequest?.cancel()
    activeRequest = null
  }

  private fun fullWidthParams(topMargin: Int = 0): LinearLayout.LayoutParams =
    LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT,
        LinearLayout.LayoutParams.WRAP_CONTENT,
      )
      .apply { this.topMargin = topMargin }

  private fun weightedParams(startMargin: Int = 0): LinearLayout.LayoutParams =
    LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
      marginStart = startMargin
    }

  companion object {
    private const val STATE_INPUT = "manual_translation_input"
    private const val STATE_RESULT = "manual_translation_result"
    private const val MAX_SAVED_STATE_CHARS = 100_000
  }
}
