package com.google.android.accessibility.utils.monitor

import android.media.MediaRecorder.AudioSource
import java.time.Duration
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PassiveMicrophoneCaptureTest {
  private val registrations = mutableListOf<PassiveMicrophoneCapture.Registration>()

  @After fun tearDown() {
    registrations.forEach { it.close() }
    ShadowSystemClock.advanceBy(Duration.ofSeconds(6))
    PassiveMicrophoneCapture.isPassiveSession(0, AudioSource.VOICE_RECOGNITION)
  }

  private fun register(session: Int, pause: Runnable = Runnable {}) =
    checkNotNull(PassiveMicrophoneCapture.register(session, AudioSource.VOICE_RECOGNITION, pause))
      .also { registrations += it }

  @Test fun onlyTheRegisteredSessionAndSourceArePassive() {
    register(301)
    assertTrue(PassiveMicrophoneCapture.isPassiveSession(301, AudioSource.VOICE_RECOGNITION))
    assertFalse(PassiveMicrophoneCapture.isPassiveSession(302, AudioSource.VOICE_RECOGNITION))
    assertFalse(PassiveMicrophoneCapture.isPassiveSession(301, AudioSource.MIC))
    assertNull(PassiveMicrophoneCapture.register(0, AudioSource.VOICE_RECOGNITION) {})
  }

  @Test fun speechPausesCaptureBeforeReturningAndPreventsAnImmediateRestart() {
    var paused = 0
    lateinit var registration: PassiveMicrophoneCapture.Registration
    registration = register(301) { paused++; registration.close() }
    PassiveMicrophoneCapture.pauseForSpeech()
    assertEquals(1, paused)
    assertTrue(PassiveMicrophoneCapture.isSpeechPending())
    assertNull(PassiveMicrophoneCapture.register(302, AudioSource.VOICE_RECOGNITION) {})
    PassiveMicrophoneCapture.pauseForSpeech()
    assertEquals(1, paused)
    ShadowSystemClock.advanceBy(Duration.ofMillis(501))
    assertFalse(PassiveMicrophoneCapture.isSpeechPending())
    register(302)
  }

  @Test fun lateRecordingCallbacksRemainPassiveAfterReleaseButTheIdentityExpires() {
    val registration = register(301)
    registration.close()
    assertTrue(PassiveMicrophoneCapture.isPassiveSession(301, AudioSource.VOICE_RECOGNITION))
    ShadowSystemClock.advanceBy(Duration.ofMillis(4999))
    assertTrue(PassiveMicrophoneCapture.isPassiveSession(301, AudioSource.VOICE_RECOGNITION))
    ShadowSystemClock.advanceBy(Duration.ofMillis(2))
    assertFalse(PassiveMicrophoneCapture.isPassiveSession(301, AudioSource.VOICE_RECOGNITION))
  }

  @Test fun activeCaptureDoesNotExpireAndAnOldCloseCannotRetireItsReplacement() {
    val old = register(301)
    ShadowSystemClock.advanceBy(Duration.ofSeconds(10))
    assertTrue(PassiveMicrophoneCapture.isPassiveSession(301, AudioSource.VOICE_RECOGNITION))
    old.close()
    var pauses = 0
    register(301) { pauses++ }
    old.close()
    PassiveMicrophoneCapture.pauseForSpeech()
    assertEquals(1, pauses)
  }

  @Test fun oneFailedPauseDoesNotPreventOtherCaptureFromYielding() {
    register(301) { throw IllegalStateException() }
    var paused = false
    register(302) { paused = true }
    PassiveMicrophoneCapture.pauseForSpeech()
    assertTrue(paused)
  }
}
