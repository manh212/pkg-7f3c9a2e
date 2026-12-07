package com.google.android.accessibility.talkback.actor.voicecommands

import android.os.Looper
import java.time.Duration
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], shadows = [VoiceCommandLifecycleTest.ActiveServiceShadow::class])
class VoiceCommandCompletionTest {
  @Test fun acceptedOperationWaitsForObservedCompletion() {
    val outcomes = mutableListOf<Boolean>()
    var observed = false
    val completion = VoiceCommandCompletion({ outcomes.add(it) }, { true })
    completion.await { observed }
    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(450))
    assertTrue(outcomes.isEmpty())
    observed = true
    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(200))
    assertEquals(listOf(true), outcomes)
    completion.finish(false)
    assertEquals(listOf(true), outcomes)
  }

  @Test fun cancellationRejectsLateSuccessExactlyOnce() {
    val outcomes = mutableListOf<Boolean>()
    val completion = VoiceCommandCompletion({ outcomes.add(it) }, { true })
    completion.await { true }
    completion.finish(false)
    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(10))
    completion.finish(true)
    assertEquals(listOf(false), outcomes)
  }

  @Test fun unavailableServiceAndUnconfirmedStateCannotFinishSuccessfully() {
    val stopped = mutableListOf<Boolean>()
    var active = true
    val completion = VoiceCommandCompletion({ stopped.add(it) }, { active })
    completion.await { true }
    active = false
    shadowOf(Looper.getMainLooper()).idle()
    assertEquals(listOf(false), stopped)
    val timedOut = mutableListOf<Boolean>()
    VoiceCommandCompletion({ timedOut.add(it) }, { true }).await { false }
    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(9))
    assertEquals(listOf(false), timedOut)
  }

  @Test fun anAlarmWithoutADurationIsHandledButDoesNotCompleteAChainStep() {
    val service = org.robolectric.Robolectric.buildService(com.google.android.accessibility.talkback.TalkBackService::class.java).get()
    val processor = VoiceCommandProcessor(service, null, null, null, null)
    processor.setPipeline(com.google.android.accessibility.talkback.Pipeline.FeedbackReturner { true })
    val outcomes = mutableListOf<Boolean>()
    assertTrue(processor.handleDirectFromAssistant("Hẹn giờ") { outcomes.add(it) })
    assertEquals(listOf(false), outcomes)
    processor.cancelDirectFromAssistant()
    assertEquals(listOf(false), outcomes)
  }
}
