package com.google.android.accessibility.talkback.gesture

import android.media.AudioManager
import android.telephony.TelephonyManager
import com.google.android.accessibility.talkback.gesture.CallMediaGesture.CallPriority
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CallMediaGestureTest {
  @Test
  fun telecomCallOverridesIdleTelephonyAndNormalAudio() {
    assertEquals(
      CallPriority.CALL,
      CallMediaGesture.classify(TelephonyManager.CALL_STATE_IDLE, true, AudioManager.MODE_NORMAL)
    )
  }

  @Test
  fun ringingOrOffhookOverridesNegativeTelecomRead() {
    for (state in listOf(TelephonyManager.CALL_STATE_RINGING, TelephonyManager.CALL_STATE_OFFHOOK)) {
      assertEquals(CallPriority.CALL, CallMediaGesture.classify(state, false, AudioManager.MODE_NORMAL))
    }
  }

  @Test
  fun unknownPermissionOrAudioIsNotIdle() {
    assertEquals(
      CallPriority.POSSIBLE,
      CallMediaGesture.classify(TelephonyManager.CALL_STATE_IDLE, null, AudioManager.MODE_NORMAL)
    )
    assertEquals(CallPriority.POSSIBLE, CallMediaGesture.classify(null, false, null))
  }

  @Test
  fun audioCallModesAreConservativeHints() {
    for (mode in listOf(
      AudioManager.MODE_RINGTONE,
      AudioManager.MODE_IN_CALL,
      AudioManager.MODE_IN_COMMUNICATION,
      AudioManager.MODE_CALL_SCREENING,
      AudioManager.MODE_CALL_REDIRECT,
      AudioManager.MODE_COMMUNICATION_REDIRECT,
    )) {
      assertEquals(
        CallPriority.POSSIBLE,
        CallMediaGesture.classify(TelephonyManager.CALL_STATE_IDLE, false, mode)
      )
    }
  }

  @Test
  fun freshNegativeTelecomAndNormalAudioAllowMedia() {
    assertEquals(
      CallPriority.NONE,
      CallMediaGesture.classify(TelephonyManager.CALL_STATE_IDLE, false, AudioManager.MODE_NORMAL)
    )
  }

  @Test
  fun knownOrPossibleCallDoesNotUseContextOrDirectMedia() {
    for (priority in listOf(CallPriority.CALL, CallPriority.POSSIBLE)) {
      val events = mutableListOf<String>()
      assertTrue(
        CallMediaGesture.route(
          { priority },
          { events.add("context"); true },
          { events.add("system"); true },
          { events.add("legacy"); true },
          { events.add("media"); true },
        )
      )
      assertEquals(listOf("system"), events)
    }
  }

  @Test
  fun failedSystemCallUsesOnlyManagedFallback() {
    val events = mutableListOf<String>()
    assertTrue(
      CallMediaGesture.route(
        { CallPriority.CALL },
        { events.add("context"); true },
        { events.add("system"); false },
        { events.add("legacy"); true },
        { events.add("media"); true },
      )
    )
    assertEquals(listOf("system", "legacy"), events)
  }

  @Test
  fun failedCallActionsNeverFallThroughToMedia() {
    val events = mutableListOf<String>()
    assertFalse(
      CallMediaGesture.route(
        { CallPriority.POSSIBLE },
        { events.add("context"); true },
        { events.add("system"); false },
        { events.add("legacy"); false },
        { events.add("media"); true },
      )
    )
    assertEquals(listOf("system", "legacy"), events)
  }

  @Test
  fun noCallKeepsContextAction() {
    val events = mutableListOf<String>()
    assertTrue(
      CallMediaGesture.route(
        { CallPriority.NONE },
        { events.add("context"); true },
        { events.add("system"); true },
        { events.add("legacy"); true },
        { events.add("media"); true },
      )
    )
    assertEquals(listOf("context"), events)
  }

  @Test
  fun noCallKeepsDirectPlaybackWithoutDuplicateDispatch() {
    val events = mutableListOf<String>()
    assertTrue(
      CallMediaGesture.route(
        { CallPriority.NONE },
        { events.add("context"); false },
        { events.add("system"); true },
        { events.add("legacy"); true },
        { events.add("media"); true },
      )
    )
    assertEquals(listOf("context", "media"), events)
  }

  @Test
  fun noAccessibleMediaControllerFallsBackToSystemOnce() {
    val events = mutableListOf<String>()
    assertTrue(
      CallMediaGesture.route(
        { CallPriority.NONE },
        { false },
        { events.add("system"); true },
        { events.add("legacy"); true },
        { events.add("media"); false },
      )
    )
    assertEquals(listOf("media", "system"), events)
  }

  @Test
  fun callArrivingWhileResolvingContextWinsBeforeMedia() {
    val events = mutableListOf<String>()
    var priority = CallPriority.NONE
    assertTrue(
      CallMediaGesture.route(
        { priority },
        { priority = CallPriority.CALL; false },
        { events.add("system"); true },
        { events.add("legacy"); true },
        { events.add("media"); true },
      )
    )
    assertEquals(listOf("system"), events)
  }
}
