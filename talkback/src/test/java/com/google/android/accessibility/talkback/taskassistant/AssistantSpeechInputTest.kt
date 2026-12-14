package com.google.android.accessibility.talkback.taskassistant

import com.google.android.accessibility.talkback.appstore.selectMeridianReader
import android.content.Context
import android.os.Looper
import com.google.android.accessibility.talkback.dictation.AudioCapture
import com.google.android.accessibility.talkback.dictation.SpeechTranscriber
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import java.util.function.Consumer
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], instrumentedPackages = ["com.google.android.accessibility.talkback.taskassistant",
  "com.google.android.accessibility.talkback.dictation"],
  shadows = [AssistantSpeechInputTest.CaptureShadow::class, AssistantSpeechInputTest.RecognitionShadow::class])
class AssistantSpeechInputTest {
  @Implements(value = AudioCapture::class, isInAndroidSdk = false)
  class CaptureShadow {
    @Implementation fun start(): Boolean = acceptStart
    @Implementation fun stop(callback: (ByteArray) -> Unit) { stops.add(callback) }

    companion object {
      var acceptStart = true
      val stops = mutableListOf<(ByteArray) -> Unit>()
    }
  }

  @Implements(value = AssistantRecognition::class, isInAndroidSdk = false)
  class RecognitionShadow {
    @Implementation fun ready(context: Context): Boolean = true
    @Implementation fun newEngine(context: Context): SpeechTranscriber = engine

    companion object {
      lateinit var engine: BlockingTranscriber
    }
  }

  class BlockingTranscriber : SpeechTranscriber {
    val entered = CountDownLatch(1)
    val proceed = CountDownLatch(1)
    val returned = CountDownLatch(1)
    var cancelled = false
    override fun transcribe(samples: FloatArray, language: String): String? {
      entered.countDown()
      proceed.await(3, TimeUnit.SECONDS)
      returned.countDown()
      return if (cancelled) null else "mấy giờ rồi"
    }
    override fun cancel() {
      cancelled = true
      proceed.countDown()
    }
  }

  private lateinit var input: AssistantSpeechInput
  private var detectorClosed = false
  private fun detector(): AssistantVoiceActivity = AssistantVoiceActivity(object : SpeechProbability {
    override fun predict(samples: FloatArray) = 0.9f
    override fun close() { detectorClosed = true }
  })

  @Before fun setUp() {
    selectMeridianReader(true)
    CaptureShadow.acceptStart = true
    CaptureShadow.stops.clear()
    RecognitionShadow.engine = BlockingTranscriber()
    detectorClosed = false
    input = AssistantSpeechInput(RuntimeEnvironment.getApplication(), { detector() }, Executor { it.run() })
  }

  @After fun tearDown() {
    input.close()
    RecognitionShadow.engine.cancel()
    CaptureShadow.stops.toList().forEach { it(ByteArray(0)) }
    CaptureShadow.stops.clear()
    shadowOf(Looper.getMainLooper()).idle()
  }

  @Test fun readerOffPreventsCaptureAndSuppressesDelayedMicrophoneCallbacks() {
    var results = 0
    selectMeridianReader(false)
    assertFalse(input.start { results++ })
    assertTrue(CaptureShadow.stops.isEmpty())
    selectMeridianReader(true)
    assertTrue(input.start { results++ })
    shadowOf(Looper.getMainLooper()).idle()
    selectMeridianReader(false)
    shadowOf(Looper.getMainLooper()).idle()
    assertEquals(1, CaptureShadow.stops.size)
    CaptureShadow.stops.removeAt(0)(ByteArray(3200))
    shadowOf(Looper.getMainLooper()).idle()
    assertTrue(detectorClosed)
    assertEquals(1L, RecognitionShadow.engine.entered.count)
    assertEquals(0, results)
  }

  @Test fun captureEndsBeforeTranscriptionAndOnlyOnce() {
    val states = mutableListOf<Boolean>()
    val results = mutableListOf<String>()
    input.setCaptureStateListener(Consumer { states.add(it) })
    assertTrue(input.start { it.getOrNull()?.let(results::add) })
    shadowOf(Looper.getMainLooper()).idle()
    assertEquals(listOf(true), states)
    input.stop()
    input.stop()
    assertEquals(1, CaptureShadow.stops.size)
    CaptureShadow.stops.removeAt(0)(ByteArray(3200))
    shadowOf(Looper.getMainLooper()).idle()
    assertTrue(RecognitionShadow.engine.entered.await(2, TimeUnit.SECONDS))
    assertEquals(listOf(true, false), states)
    assertTrue(results.isEmpty())
    RecognitionShadow.engine.proceed.countDown()
    assertTrue(RecognitionShadow.engine.returned.await(2, TimeUnit.SECONDS))
    input.cancel()
    shadowOf(Looper.getMainLooper()).idle()
    assertEquals(listOf(true, false), states)
    assertTrue(results.isEmpty())
  }

  @Test fun cancellingCaptureRetainsItsCloseCallbackAndSuppressesResults() {
    val states = mutableListOf<Boolean>()
    var results = 0
    input.setCaptureStateListener(Consumer { states.add(it) })
    assertTrue(input.start { results++ })
    shadowOf(Looper.getMainLooper()).idle()
    input.cancel()
    input.cancel()
    assertEquals(1, CaptureShadow.stops.size)
    CaptureShadow.stops.removeAt(0)(ByteArray(3200))
    shadowOf(Looper.getMainLooper()).idle()
    assertEquals(listOf(true, false), states)
    assertEquals(0, results)
    assertEquals(1L, RecognitionShadow.engine.entered.count)
  }

  @Test fun failedMicrophoneStartDoesNotReportReadyOrClose() {
    CaptureShadow.acceptStart = false
    val states = mutableListOf<Boolean>()
    input.setCaptureStateListener(Consumer { states.add(it) })
    var failures = 0
    assertTrue(input.start { if (it.isFailure) failures++ })
    shadowOf(Looper.getMainLooper()).idle()
    assertEquals(1, failures)
    assertTrue(detectorClosed)
    assertTrue(states.isEmpty())
    assertTrue(CaptureShadow.stops.isEmpty())
  }

  @Test fun cancellingWhilePreparingNeverStartsCaptureOrSendsAResult() {
    input.close()
    val queued = mutableListOf<Runnable>()
    input = AssistantSpeechInput(RuntimeEnvironment.getApplication(), { detector() }, Executor { queued.add(it) })
    val states = mutableListOf<Boolean>()
    var results = 0
    input.setCaptureStateListener(Consumer { states.add(it) })
    assertTrue(input.start { results++ })
    input.cancel()
    queued.single().run()
    shadowOf(Looper.getMainLooper()).idle()
    assertTrue(states.isEmpty())
    assertTrue(CaptureShadow.stops.isEmpty())
    assertTrue(detectorClosed)
    assertEquals(0, results)
  }

}
