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

import android.app.Application
import android.content.ClipboardManager
import android.content.Context
import android.view.View
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.commands.Commands
import com.google.android.accessibility.talkback.commands.ExtendedCommandActions
import com.google.android.accessibility.utils.FormFactorUtils
import com.google.android.accessibility.utils.SharedPreferencesUtils
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "vi")
class ManualTranslationTest {
  private val app: Application = RuntimeEnvironment.getApplication()
  private val prefs by lazy { SharedPreferencesUtils.getSharedPreferences(app) }

  @Before
  fun setUp() {
    FormFactorUtils.initialize(app)
    prefs.edit().clear().commit()
  }

  @Test
  fun manualLanguageSettingsAreIndependentFromGlobalSettings() {
    TranslationSettings.setSource(prefs, "fr")
    TranslationSettings.setTarget(prefs, "de")

    // Default manual source is auto-detect (null), unaffected by global source ("fr").
    assertNull(TranslationSettings.manualSource(prefs))
    assertTrue(TranslationSettings.manualTargetFollowsDevice(prefs))

    // Changing manual languages does not touch global languages.
    TranslationSettings.setManualSource(prefs, "en")
    TranslationSettings.setManualTarget(prefs, "vi")
    assertEquals("en", TranslationSettings.manualSource(prefs))
    assertEquals("vi", TranslationSettings.manualTarget(prefs))
    assertFalse(TranslationSettings.manualTargetFollowsDevice(prefs))
    assertEquals("fr", TranslationSettings.source(prefs))
    assertEquals("de", TranslationSettings.target(prefs))

    // Swapping manual languages only swaps manual preferences.
    TranslationSettings.swapManual(prefs)
    assertEquals("vi", TranslationSettings.manualSource(prefs))
    assertEquals("en", TranslationSettings.manualTarget(prefs))
    assertEquals("fr", TranslationSettings.source(prefs))
    assertEquals("de", TranslationSettings.target(prefs))
  }

  @Test
  fun commandIsRegisteredInTranslationCategoryAndLaunchesActivity() {
    val action = ExtendedCommandActions.ACTION_MANUAL_TRANSLATION
    assertEquals("Nhập và dịch thủ công", ExtendedCommandActions.labelFor(app, action))
    val command = Commands.find(app, action)
    assertNotNull(command)
    assertEquals("Nhập và dịch thủ công", command!!.label)

    val translationCategory =
      Commands.categoriesWithoutApps(app).single {
        it.titleRes == R.string.commands_category_translation
      }
    assertTrue(translationCategory.commands.any { it.value == action })

    val handled = ExtendedCommandActions.perform(app, action) {}
    assertTrue(handled)
    val started = shadowOf(app).nextStartedActivity
    assertNotNull(started)
    assertEquals(ManualTranslationActivity::class.java.name, started.component?.className)
  }

  @Test
  fun activityTranslatesCopiesAndClearsUsingIndependentManualLanguages() {
    TranslationSettings.setSource(prefs, "fr")
    TranslationSettings.setTarget(prefs, "de")
    TranslationSettings.setManualSource(prefs, "en")
    TranslationSettings.setManualTarget(prefs, "vi")

    val controller = Robolectric.buildActivity(ManualTranslationActivity::class.java).setup()
    val activity = controller.get()

    assertEquals(View.GONE, activity.resultView.visibility)
    assertFalse(activity.copyButton.isEnabled)
    assertEquals(View.VISIBLE, activity.swapButton.visibility)

    var capturedFrom: String? = "unset"
    var capturedTo: String? = "unset"
    val cancelled = AtomicBoolean(false)
    var pendingCallback: ((Translator.Result) -> Unit)? = null
    activity.translateRunner = { text, from, to, onResult ->
      capturedFrom = from
      capturedTo = to
      pendingCallback = onResult
      Translator.RequestHandle { cancelled.set(true) }
    }

    activity.inputEditText.setText("Hello world")
    activity.translateButton.performClick()

    assertEquals("en", capturedFrom)
    assertEquals("vi", capturedTo)
    assertEquals(View.VISIBLE, activity.resultView.visibility)
    assertEquals(activity.getString(R.string.translation_manual_translating), activity.resultView.text.toString())

    pendingCallback?.invoke(Translator.Result.Done(Translation("Xin chào thế giới", "en", "vi")))
    assertEquals("Xin chào thế giới", activity.resultView.text.toString())
    assertTrue(activity.copyButton.isEnabled)

    activity.copyButton.performClick()
    val clipboard = app.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    assertEquals("Xin chào thế giới", clipboard.primaryClip?.getItemAt(0)?.text?.toString())

    // Start a second request and clear before completion to verify cancellation + reset.
    activity.translateButton.performClick()
    activity.clearButton.performClick()
    assertTrue(cancelled.get())
    assertEquals("", activity.inputEditText.text.toString())
    assertEquals("", activity.resultView.text.toString())
    assertEquals(View.GONE, activity.resultView.visibility)
    assertFalse(activity.copyButton.isEnabled)

    controller.destroy()
  }

  @Test
  fun activityHandlesEmptyInputAndFailureGracefully() {
    val controller = Robolectric.buildActivity(ManualTranslationActivity::class.java).setup()
    val activity = controller.get()
    var called = false
    activity.translateRunner = { _, _, _, onResult ->
      called = true
      onResult(
        Translator.Result.Failed(
          TranslationFailure(TranslationFailure.Kind.CONNECTION),
          TranslationService.DEEPL,
        )
      )
      Translator.RequestHandle {}
    }

    activity.inputEditText.setText("   ")
    activity.translateButton.performClick()
    assertFalse(called)
    assertEquals(View.VISIBLE, activity.resultView.visibility)
    assertEquals(activity.getString(R.string.translation_nothing), activity.resultView.text.toString())
    assertFalse(activity.copyButton.isEnabled)

    activity.inputEditText.setText("Test")
    activity.translateButton.performClick()
    assertTrue(called)
    assertTrue(activity.resultView.text.toString().contains("DeepL"))
    assertFalse(activity.copyButton.isEnabled)

    controller.destroy()
  }

  @Test
  fun splitIntoChunksPreservesFullLongTextWithoutTruncation() {
    val para1 = "Sentence one. ".repeat(250) // 3,500 chars
    val para2 = "Paragraph two line.\n".repeat(200) // 4,000 chars
    val para3 = "a".repeat(6_000) // 6,000 chars with no spaces (hard split)
    val full = "$para1\n\n$para2\n\n$para3"
    assertTrue(full.length > 13_000)

    val chunks = Translator.splitIntoChunks(full, Translator.MANUAL_CHUNK_MAX_CHARS)
    assertTrue(chunks.size >= 3)
    assertTrue(chunks.all { it.text.length <= Translator.MANUAL_CHUNK_MAX_CHARS })
    val reassembled = chunks.joinToString("") { it.text + it.separator }
    assertEquals(full, reassembled)
  }

  @Test
  fun hardBoundaryDoesNotSplitSurrogatePair() {
    val limit = Translator.MANUAL_CHUNK_MAX_CHARS
    val full = "a".repeat(limit - 1) + "\uD83D\uDE00" + "b".repeat(10)
    val chunks = Translator.splitIntoChunks(full)
    assertEquals(limit - 1, chunks.first().text.length)
    assertTrue(chunks[1].text.startsWith("\uD83D\uDE00"))
    assertTrue(chunks.all { it.text.length <= limit })
    assertEquals(full, chunks.joinToString("") { it.text + it.separator })
  }

  @Test
  fun usesCjkSentenceBoundaryWithoutWhitespace() {
    val first = "甲".repeat(2999) + "。"
    val full = first + "乙".repeat(5000)
    val chunks = Translator.splitIntoChunks(full)
    assertEquals(first, chunks.first().text)
    assertEquals(full, chunks.joinToString("") { it.text + it.separator })
  }

  @Test
  fun activityAcceptsUnlimitedInputLengthAndSavesStateSafely() {
    val controller = Robolectric.buildActivity(ManualTranslationActivity::class.java).setup()
    val activity = controller.get()

    // No InputFilter.LengthFilter cap on the input box.
    assertTrue(activity.inputEditText.filters.none { it is android.text.InputFilter.LengthFilter })

    val hugeText = "Xin chào Meridian! ".repeat(800) // 15,200 chars > 5,000 old limit
    var receivedText = ""
    activity.translateRunner = { text, _, _, onResult ->
      receivedText = text
      onResult(Translator.Result.Done(Translation(text, "vi", "en")))
      Translator.RequestHandle {}
    }

    activity.inputEditText.setText(hugeText)
    activity.translateButton.performClick()

    assertEquals(hugeText.trim(), receivedText)
    assertEquals(hugeText.trim(), activity.resultView.text.toString())
    assertTrue(activity.copyButton.isEnabled)

    controller.destroy()
  }
}
