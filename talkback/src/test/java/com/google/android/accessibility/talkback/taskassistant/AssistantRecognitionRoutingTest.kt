package com.google.android.accessibility.talkback.taskassistant

import android.speech.SpeechRecognizer
import com.google.android.accessibility.talkback.appstore.FeaturePlugins
import com.google.android.accessibility.talkback.utils.SpeechRecognizerPerformer
import java.util.function.Consumer
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], instrumentedPackages = ["com.google.android.accessibility.talkback.taskassistant"],
  shadows = [AssistantRecognitionRoutingTest.InputShadow::class])
class AssistantRecognitionRoutingTest {
  @Implements(value = AssistantSpeechInput::class, isInAndroidSdk = false)
  class InputShadow {
    @Implementation fun startText(done: Consumer<String?>): Boolean {
      starts++
      callback = done
      return acceptStart
    }
    @Implementation fun stop() { callback?.accept("mấy giờ rồi") }
    @Implementation fun close() { closes++ }
    companion object {
      var callback: Consumer<String?>? = null
      var starts = 0
      var closes = 0
      var acceptStart = true
    }
  }

  @Before fun setUp() {
    FeaturePlugins.setInstalledForTest(FeaturePlugins.ASSISTANT, true)
    InputShadow.callback = null
    InputShadow.starts = 0
    InputShadow.closes = 0
    InputShadow.acceptStart = true
  }
  @After fun tearDown() { FeaturePlugins.setInstalledForTest(FeaturePlugins.ASSISTANT, null) }

  private fun performer(results: MutableList<String>, errors: MutableList<Int>): SpeechRecognizerPerformer {
    val performer = SpeechRecognizerPerformer(RuntimeEnvironment.getApplication(), 10000, true)
    SpeechRecognizerPerformer::class.java.getDeclaredField("hasMicPermission").apply { isAccessible = true }.setBoolean(performer, true)
    performer.setListener(object : SpeechRecognizerPerformer.SpeechRecognizerRequester {
      override fun onResult(command: String, partial: Boolean): Boolean { results.add(command); return true }
      override fun onError(error: Int) { errors.add(error) }
    })
    return performer
  }

  @Test fun continuousSessionsUseAssistantRecognitionAndIgnoreCancelledResults() {
    val results = mutableListOf<String>()
    val errors = mutableListOf<Int>()
    val performer = performer(results, errors)
    try {
      performer.doListening()
      assertEquals(1, InputShadow.starts)
      assertNull(performer.speechRecognizer)
      performer.stopListening()
      assertEquals(listOf("mấy giờ rồi"), results)
      performer.doListening()
      val late = InputShadow.callback
      performer.cancelListening()
      late?.accept("kết quả cũ")
      assertEquals(listOf("mấy giờ rồi"), results)
      assertTrue(errors.isEmpty())
      assertTrue(InputShadow.closes > 0)
    } finally { performer.cancelListening() }
  }

  @Test fun missingAssistantRecognitionDoesNotFallBackToAnotherRecognizer() {
    InputShadow.acceptStart = false
    val results = mutableListOf<String>()
    val errors = mutableListOf<Int>()
    val performer = performer(results, errors)
    try {
      performer.doListening()
      assertEquals(1, InputShadow.starts)
      assertEquals(listOf(SpeechRecognizer.ERROR_CLIENT), errors)
      assertNull(performer.speechRecognizer)
      assertTrue(results.isEmpty())
    } finally { performer.cancelListening() }
  }
}
