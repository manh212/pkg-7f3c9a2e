package com.google.android.accessibility.talkback

import com.google.android.accessibility.utils.monitor.RecentUserInput
import java.time.Duration
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class HeldRecordingTest {
  @Test
  fun liftingTheRecordingButtonDoesNotEnableSpeech() {
    val recording = HeldRecording()
    recording.start(holding = true)
    ShadowSystemClock.advanceBy(Duration.ofMillis(20))
    RecentUserInput.mark()
    assertTrue(recording.isQuiet())

    recording.onTouchEnded()
    assertTrue(recording.isQuiet())
    ShadowSystemClock.advanceBy(Duration.ofMillis(20))
    RecentUserInput.mark()
    assertFalse(recording.isQuiet())

    recording.stop()
    ShadowSystemClock.advanceBy(Duration.ofSeconds(3))
    assertFalse(recording.isQuiet())
  }
}
