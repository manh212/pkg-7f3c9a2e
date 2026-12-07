package com.google.android.accessibility.talkback.assistantvoice

import android.os.Looper
import java.io.File
import java.time.Duration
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
@Config(sdk = [34], instrumentedPackages = ["com.google.android.accessibility.talkback.assistantvoice"],
  shadows = [AssistantGreetingsTest.SpeakerShadow::class])
class AssistantGreetingsTest {
  @Implements(value = AssistantVoiceSpeaker::class, isInAndroidSdk = false)
  class SpeakerShadow {
    @Implementation fun isAvailable(): Boolean = true
    @Implementation fun speakAndCacheWav(ownerToken: String, text: String, wavFile: File,
      interrupt: Boolean, onDone: (() -> Unit)?, fallback: (() -> Unit)?): Boolean {
      completion = onDone
      return true
    }
    @Implementation fun stop(ownerToken: String?) { stopped.add(ownerToken) }
    @Implementation fun prebakePhrasesToWav(entries: List<Pair<String, File>>) {}

    companion object {
      var completion: (() -> Unit)? = null
      val stopped = mutableListOf<String?>()
    }
  }

  @Before fun setUp() {
    AssistantGreetings.cancelPendingGreeting()
    SpeakerShadow.completion = null
    SpeakerShadow.stopped.clear()
  }

  @After fun tearDown() { AssistantGreetings.cancelPendingGreeting() }

  @Test fun longGreetingCannotStartTheMicrophoneBeforePlaybackCompletes() {
    var starts = 0
    AssistantGreetings.playGreetingThenListen(RuntimeEnvironment.getApplication()) { starts++ }
    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(6))
    assertNotNull(SpeakerShadow.completion)
    assertEquals(0, starts)
    SpeakerShadow.completion?.invoke()
    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(150))
    assertEquals(1, starts)
    SpeakerShadow.completion?.invoke()
    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
    assertEquals(1, starts)
  }

  @Test fun cancellationStopsOnlyTheGreetingAndIgnoresItsLateCallback() {
    var starts = 0
    AssistantGreetings.playGreetingThenListen(RuntimeEnvironment.getApplication()) { starts++ }
    shadowOf(Looper.getMainLooper()).idle()
    val late = SpeakerShadow.completion
    AssistantGreetings.cancelPendingGreeting()
    late?.invoke()
    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
    assertEquals(listOf(AssistantVoiceSpeaker.OWNER_GREETING), SpeakerShadow.stopped)
    assertEquals(0, starts)
  }
}
