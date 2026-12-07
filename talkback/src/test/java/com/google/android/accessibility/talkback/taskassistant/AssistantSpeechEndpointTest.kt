package com.google.android.accessibility.talkback.taskassistant

import com.google.android.accessibility.talkback.dictation.AudioSpeechDetector
import org.junit.Assert.*
import org.junit.Test

class AssistantSpeechEndpointTest {
  @Test fun shortRepliesFinishSoonAfterSpeechEnds() {
    val endpoint = AssistantSpeechEndpoint(0)
    endpoint.speech(100)
    endpoint.speech(200)
    assertFalse(endpoint.shouldFinish(2199))
    assertTrue(endpoint.shouldFinish(2200))
  }

  @Test fun ongoingSpeechIsNeverCutAtTheOldTwentySecondDeadline() {
    val endpoint = AssistantSpeechEndpoint(0)
    for (now in 100L..90_000L step 100L) {
      endpoint.speech(now)
      assertFalse(endpoint.shouldFinish(now))
    }
    assertFalse(endpoint.shouldFinish(91_999))
    assertTrue(endpoint.shouldFinish(92_000))
  }

  @Test fun aPauseInsideALongRequestDoesNotFinishTheTurn() {
    val endpoint = AssistantSpeechEndpoint(0)
    for (now in 100L..7000L step 100L) endpoint.speech(now)
    assertFalse(endpoint.shouldFinish(8400))
    endpoint.speech(8500)
    assertFalse(endpoint.shouldFinish(9900))
    assertTrue(endpoint.shouldFinish(10_500))
  }

  @Test fun silenceBeforeTheFirstWordHasItsOwnDeadline() {
    val endpoint = AssistantSpeechEndpoint(100)
    assertFalse(endpoint.shouldFinish(8099))
    assertTrue(endpoint.shouldFinish(8100))
  }

  @Test fun sustainedSpeechRemainsSpeechAndDoesNotBecomeTheNoiseFloor() {
    val detector = AudioSpeechDetector().apply { preserveSustainedSpeech = true }
    repeat(10) { detector.isSpeechLevel(100.0) }
    repeat(3) { detector.isSpeechLevel(1500.0) }
    repeat(300) { assertTrue(detector.isSpeechLevel(1500.0)) }
    assertFalse(detector.isSpeechLevel(80.0))
  }
  @Test fun aShortReplyCanStartImmediatelyWithoutABackgroundCalibrationPause() {
    val detector = AudioSpeechDetector().apply { preserveSustainedSpeech = true }
    assertFalse(detector.isSpeechLevel(1500.0))
    assertTrue(detector.isSpeechLevel(1500.0))
  }

}
