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

import com.google.android.accessibility.talkback.appstore.selectMeridianReader
import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Handler
import android.os.Looper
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
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "vi")
@LooperMode(LooperMode.Mode.PAUSED)
class ManualTranslationTest {
  private val app: Application = RuntimeEnvironment.getApplication()
  private val prefs by lazy { SharedPreferencesUtils.getSharedPreferences(app) }

  private fun idle() = shadowOf(Looper.getMainLooper()).idle()

  @Before
  fun setUp() {
    selectMeridianReader(true)
    FormFactorUtils.initialize(app)
    prefs.edit().clear().commit()
    TranslationSettings.setService(prefs, TranslationService.DEEPL)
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
    idle()

    assertEquals("en", capturedFrom)
    assertEquals("vi", capturedTo)
    assertEquals(View.GONE, activity.resultView.visibility)
    assertEquals(View.VISIBLE, activity.cancelButton.visibility)
    assertEquals(activity.getString(R.string.translation_manual_translating), activity.statusView.text.toString())

    pendingCallback?.invoke(Translator.Result.Done(Translation("Xin chào thế giới", "en", "vi")))
    idle()
    assertEquals("Xin chào thế giới", activity.resultView.text.toString())
    assertEquals(activity.getString(R.string.translation_manual_completed), activity.statusView.text.toString())
    assertEquals(View.GONE, activity.cancelButton.visibility)
    assertTrue(activity.copyButton.isEnabled)

    activity.copyButton.performClick()
    val clipboard = app.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    assertEquals("Xin chào thế giới", clipboard.primaryClip?.getItemAt(0)?.text?.toString())

    // Start a second request and clear before completion to verify cancellation + reset.
    activity.translateButton.performClick()
    idle()
    activity.clearButton.performClick()
    assertTrue(cancelled.get())
    assertEquals("", activity.inputEditText.text.toString())
    assertEquals("", activity.resultView.text.toString())
    assertEquals(View.GONE, activity.resultView.visibility)
    assertFalse(activity.copyButton.isEnabled)

    controller.destroy()
  }

  @Test fun disablingReaderCancelsManualTranslationButKeepsTypedText() {
    val controller = Robolectric.buildActivity(ManualTranslationActivity::class.java).setup()
    val activity = controller.get()
    var calls = 0
    var cancelled = false
    var response: ((Translator.Result) -> Unit)? = null
    activity.translateRunner = { _, _, _, result ->
      calls++
      response = result
      Translator.RequestHandle { cancelled = true }
    }
    activity.inputEditText.setText("Example")
    activity.translateButton.performClick()
    idle()
    selectMeridianReader(false)
    idle()
    assertTrue(cancelled)
    response?.invoke(Translator.Result.Done(Translation("Ví dụ", "en", "vi")))
    activity.translateButton.performClick()
    idle()
    assertEquals(1, calls)
    assertEquals("Example", activity.inputEditText.text.toString())
    assertEquals(View.GONE, activity.resultView.visibility)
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
    idle()
    assertFalse(called)
    assertEquals(View.GONE, activity.resultView.visibility)
    assertEquals(View.VISIBLE, activity.statusView.visibility)
    assertEquals(activity.getString(R.string.translation_nothing), activity.statusView.text.toString())
    assertFalse(activity.copyButton.isEnabled)

    activity.inputEditText.setText("Test")
    activity.translateButton.performClick()
    idle()
    assertTrue(called)
    assertTrue(activity.statusView.text.toString().contains("DeepL"))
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
    idle()

    assertEquals(hugeText, receivedText)
    assertEquals(hugeText, activity.resultView.text.toString())
    assertTrue(activity.copyButton.isEnabled)

    controller.destroy()
  }

  @Test
  fun repeatedClicksSubmitOnceAndCancellationKeepsInput() {
    val controller = Robolectric.buildActivity(ManualTranslationActivity::class.java).setup()
    val activity = controller.get()
    val callbacks = mutableListOf<(Translator.Result) -> Unit>()
    val cancelled = mutableListOf<Int>()
    activity.translateRunner = { _, _, _, done ->
      val index = callbacks.size
      callbacks += done
      Translator.RequestHandle { cancelled += index }
    }
    activity.inputEditText.setText("Hello")
    activity.translateButton.performClick()
    activity.translateButton.performClick()
    assertTrue(callbacks.isEmpty())
    idle()
    activity.translateButton.performClick()
    idle()
    assertEquals(1, callbacks.size)

    activity.cancelButton.performClick()
    assertEquals(listOf(0), cancelled)
    assertEquals("Hello", activity.inputEditText.text.toString())
    assertEquals(activity.getString(R.string.translation_manual_cancelled), activity.statusView.text.toString())
    callbacks[0](Translator.Result.Done(Translation("stale", "en", "vi")))
    idle()
    assertEquals(View.GONE, activity.resultView.visibility)
    assertFalse(activity.copyButton.isEnabled)

    activity.translateButton.performClick()
    idle()
    assertEquals(2, callbacks.size)
    callbacks[1](Translator.Result.Done(Translation("Xin chào", "en", "vi")))
    callbacks[1](Translator.Result.Failed(TranslationFailure(TranslationFailure.Kind.OTHER), TranslationService.AI))
    idle()
    assertEquals("Xin chào", activity.resultView.text.toString())
    assertTrue(activity.copyButton.isEnabled)
    controller.destroy()
  }

  @Test
  fun failedStartupAndPluginLinkageDoNotEscapeTheClickOrPreventRetry() {
    val controller = Robolectric.buildActivity(ManualTranslationActivity::class.java).setup()
    val activity = controller.get()
    activity.inputEditText.setText("Hello")
    var attempts = 0
    activity.translateRunner = { _, _, _, done ->
      attempts++
      when (attempts) {
        1 -> throw IllegalStateException("Startup failed")
        2 -> throw NoClassDefFoundError("Offline module")
      }
      done(Translator.Result.Done(Translation("Xin chào", "en", "vi")))
      Translator.RequestHandle {}
    }
    repeat(2) {
      activity.translateButton.performClick()
      idle()
      assertFalse(activity.isFinishing)
      assertFalse(activity.copyButton.isEnabled)
      assertEquals(activity.getString(R.string.translation_manual_failed), activity.statusView.text.toString())
      assertEquals("Hello", activity.inputEditText.text.toString())
      assertEquals(View.GONE, activity.cancelButton.visibility)
    }
    activity.translateButton.performClick()
    idle()
    assertEquals(3, attempts)
    assertEquals("Xin chào", activity.resultView.text.toString())
    assertTrue(activity.copyButton.isEnabled)
    controller.destroy()
  }

  @Test
  fun realTranslatorEntryReturnsAnErrorForAnUnconfiguredServiceWithoutExiting() {
    TranslationSettings.setService(prefs, TranslationService.DEEPL)
    val controller = Robolectric.buildActivity(ManualTranslationActivity::class.java).setup()
    val activity = controller.get()
    activity.inputEditText.setText("Hello")
    activity.translateButton.performClick()
    idle()
    assertFalse(activity.isFinishing)
    assertFalse(activity.copyButton.isEnabled)
    assertEquals(View.GONE, activity.cancelButton.visibility)
    assertTrue(activity.statusView.text.toString().contains("DeepL"))
    assertEquals("Hello", activity.inputEditText.text.toString())
    activity.translateButton.performClick()
    idle()
    assertFalse(activity.isFinishing)
    assertEquals(View.GONE, activity.cancelButton.visibility)
    controller.destroy()
  }

  @Test
  fun pastedTextAndLanguageChangesInvalidatePreviousResults() {
    TranslationSettings.setManualSource(prefs, "en")
    TranslationSettings.setManualTarget(prefs, "vi")
    val controller = Robolectric.buildActivity(ManualTranslationActivity::class.java).setup()
    val activity = controller.get()
    val clipboard = activity.getSystemService(ClipboardManager::class.java)!!
    clipboard.setPrimaryClip(ClipData.newPlainText("text", "  Hello\n"))
    activity.pasteButton.performClick()
    assertEquals("  Hello\n", activity.inputEditText.text.toString())
    activity.translateRunner = { text, _, _, done ->
      assertEquals("  Hello\n", text)
      done(Translator.Result.Done(Translation("Xin chào", "en", "vi")))
      Translator.RequestHandle {}
    }
    activity.translateButton.performClick()
    idle()
    assertTrue(activity.copyButton.isEnabled)
    activity.swapButton.performClick()
    assertEquals("vi", TranslationSettings.manualSource(prefs))
    assertEquals("en", TranslationSettings.manualTarget(prefs))
    assertEquals(View.GONE, activity.resultView.visibility)
    assertFalse(activity.copyButton.isEnabled)
    assertEquals("  Hello\n", activity.inputEditText.text.toString())
    controller.destroy()
  }

  @Test
  fun chunkCoordinatorIgnoresDuplicateCallbacksAndCancelsTheCurrentChunk() {
    val text = "a".repeat(Translator.MANUAL_CHUNK_MAX_CHARS + 20)
    val calls = mutableListOf<String>()
    val sources = mutableListOf<String?>()
    val callbacks = mutableListOf<(Translator.Result) -> Unit>()
    val cancelled = mutableListOf<Int>()
    val results = mutableListOf<Translator.Result>()
    val handle = Translator.translateManualChunks(
      Handler(Looper.getMainLooper()), text, null, "vi", { TranslationService.DEEPL },
      { chunk, _, source, target, done ->
        val index = calls.size
        calls += chunk
        sources += source
        callbacks += done
        if (index == 0) {
          done(Translator.Result.Done(Translation(chunk, "en", target)))
          done(Translator.Result.Done(Translation("duplicate", "en", target)))
        }
        Translator.RequestHandle { cancelled += index }
      },
      { results += it },
    )
    idle()
    assertEquals(2, calls.size)
    assertEquals(listOf(null, "en"), sources)
    assertTrue(results.isEmpty())
    handle.cancel()
    assertEquals(listOf(1), cancelled)
    callbacks[1](Translator.Result.Done(Translation("late", "en", "vi")))
    idle()
    assertTrue(results.isEmpty())
  }

  @Test
  fun chunkCoordinatorReassemblesAllTextWithSynchronousProviders() {
    val text = "Sentence.\n\n".repeat(1000) + "z".repeat(6000)
    val results = mutableListOf<Translator.Result>()
    Translator.translateManualChunks(
      Handler(Looper.getMainLooper()), text, "en", "vi", { TranslationService.AI },
      { chunk, _, source, target, done ->
        done(Translator.Result.Done(Translation(chunk, source, target)))
        Translator.RequestHandle {}
      },
      { results += it },
    )
    idle()
    assertEquals(listOf(Translator.Result.Done(Translation(text, "en", "vi"))), results)
  }

  @Test
  fun failureInLaterChunkReturnsOneFailureNotAPartialTranslation() {
    val text = "a".repeat(Translator.MANUAL_CHUNK_MAX_CHARS + 20)
    val results = mutableListOf<Translator.Result>()
    var calls = 0
    Translator.translateManualChunks(
      Handler(Looper.getMainLooper()), text, "en", "vi", { TranslationService.ON_DEVICE },
      { chunk, _, source, target, done ->
        if (++calls == 2) throw IllegalStateException("Model failed")
        done(Translator.Result.Done(Translation(chunk, source, target)))
        Translator.RequestHandle {}
      },
      { results += it },
    )
    idle()
    assertEquals(2, calls)
    assertEquals(1, results.size)
    assertEquals(
      Translator.Result.Failed(TranslationFailure(TranslationFailure.Kind.OTHER), TranslationService.ON_DEVICE),
      results.single(),
    )
  }

  @Test
  fun missingOfflineModuleHasAnOfflineSetupMessage() {
    val message = TranslateCommand.failureText(
      app, TranslationFailure(TranslationFailure.Kind.NOT_SET_UP), TranslationService.ON_DEVICE,
    )
    assertEquals(app.getString(R.string.translation_error_offline_missing), message)
  }

}
