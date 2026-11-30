package com.google.android.accessibility.utils.output

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ExternalPlaybackStateTest {
  @Test
  fun keepsCheckingUntilPlaybackEndsAndRestoresOnce() {
    val state = ExternalPlaybackState()
    assertFalse(state.observe(playing = false, nowMs = 0L))
    assertNull(state.nextCheckDelayMs(0L))
    assertFalse(state.observe(playing = true, nowMs = 100L))
    assertTrue(state.active)
    assertEquals(500L, state.nextCheckDelayMs(100L))
    assertFalse(state.observe(playing = true, nowMs = 600L))
    assertEquals(500L, state.nextCheckDelayMs(600L))
    assertFalse(state.observe(playing = false, nowMs = 1_100L))
    assertEquals(350L, state.nextCheckDelayMs(1_100L))
    assertFalse(state.observe(playing = false, nowMs = 1_449L))
    assertTrue(state.observe(playing = false, nowMs = 1_450L))
    assertFalse(state.active)
    assertNull(state.nextCheckDelayMs(1_450L))
    assertFalse(state.observe(playing = false, nowMs = 1_800L))
  }

  @Test
  fun resumedPlaybackCancelsPendingRestore() {
    val state = ExternalPlaybackState()
    assertFalse(state.observe(playing = true, nowMs = 0L))
    assertFalse(state.observe(playing = false, nowMs = 100L))
    assertFalse(state.observe(playing = true, nowMs = 400L))
    assertEquals(500L, state.nextCheckDelayMs(400L))
    assertFalse(state.observe(playing = false, nowMs = 460L))
    assertFalse(state.observe(playing = false, nowMs = 809L))
    assertTrue(state.observe(playing = false, nowMs = 810L))
  }
}
