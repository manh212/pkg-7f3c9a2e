/* Copyright 2026 Meridian contributors. Licensed under the Apache License, Version 2.0. */
package com.google.android.accessibility.utils.output

import android.content.Context
import android.os.Bundle
import android.speech.tts.Voice
import com.google.android.accessibility.utils.LatencyExperiments
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NavigationPcmCachePassiveCaptureTest {

  private lateinit var context: Context
  private lateinit var cache: NavigationPcmCache

  @Before
  fun setUp() {
    context = RuntimeEnvironment.getApplication()
    LatencyExperiments.setPreparationAllowed(true)
    LatencyExperiments.setEnabled(LatencyExperiments.Feature.PCM_ADJACENT, true)
    cache = NavigationPcmCache(context)
  }

  @After
  fun tearDown() {
    cache.shutdown()
    for (feature in LatencyExperiments.Feature.values()) {
      LatencyExperiments.setEnabled(feature, false)
    }
    LatencyExperiments.setPreparationAllowed(false)
  }

  private fun params(pitch: Int = 100, rate: Int = 100): Bundle =
    Bundle().apply {
      putInt("pitch", pitch)
      putInt("rate", rate)
    }

  @Test
  fun webPreparationRequiresAnOfflineVoice() {
    val offline = Voice("local", Locale.US, 300, 300, false, emptySet())
    val network = Voice("network", Locale.US, 300, 300, true, emptySet())
    assertTrue(NavigationPcmCache.canPrepareVoice(offline, localOnly = true))
    assertFalse(NavigationPcmCache.canPrepareVoice(network, localOnly = true))
    assertTrue(NavigationPcmCache.canPrepareVoice(network, localOnly = false))
  }

  @Test
  fun maskedAudioStaysOutOfTheCacheWithoutBlockingOrdinaryLists() {
    val pcm = floatArrayOf(0.1f, -0.1f, 0.25f, -0.25f)
    for (label in listOf("****", "• • ●", " * • ")) {
      assertFalse(cache.putCaptured(label, "tts", Locale.US, params(), 48000, pcm, "v1"))
    }
    assertTrue(cache.putCaptured("• Inbox", "tts", Locale.US, params(), 48000, pcm, "v1"))
  }

  @Test
  fun passiveCaptureStoresAndServesSubsequentLookup() {
    val pcm = floatArrayOf(0.1f, -0.1f, 0.25f, -0.25f)
    val stored = cache.putCaptured(
      text = "Quay lại",
      engineName = "com.google.android.tts",
      locale = Locale("vi", "VN"),
      params = params(100, 150),
      outputRate = 48000,
      stereo = pcm,
      voiceName = "vi-vn-x-gft-local",
    )
    assertTrue(stored)

    val found = cache.find(
      text = "Quay lại",
      engineName = "com.google.android.tts",
      locale = Locale("vi", "VN"),
      params = params(100, 150),
      outputRate = 48000,
      chunkIndex = 0,
      voiceName = "vi-vn-x-gft-local",
    )
    assertNotNull(found)
    assertArrayEquals(pcm, found, 0f)
    assertTrue(cache.summary().contains("captured=1"))
  }

  @Test
  fun passiveCaptureRejectsSilentOrOverlongOrMismatchedVoice() {
    val silent = FloatArray(16)
    assertFalse(
      cache.putCaptured("Im lặng", "com.google.android.tts", Locale.US, params(), 48000, silent, "v1")
    )

    val longText = "a".repeat(NavigationPcmCache.MAX_PASSIVE_CAPTURE_TEXT_CHARS + 1)
    assertFalse(
      cache.putCaptured(longText, "com.google.android.tts", Locale.US, params(), 48000, floatArrayOf(0.2f, 0.2f), "v1")
    )

    assertTrue(
      cache.putCaptured("Mở", "com.google.android.tts", Locale.US, params(), 48000, floatArrayOf(0.2f, 0.2f), "v1")
    )
    assertNull(
      cache.find("Mở", "com.google.android.tts", Locale.US, params(), 48000, 0, "v2")
    )
  }

  @Test
  fun onInputDoesNotAdvanceLatestGenerationAndCauseFalseCancellations() {
    val latestGen: AtomicLong = ReflectionHelpers.getField(cache, "latestGeneration")
    latestGen.set(5L)
    repeat(25) { cache.onInput() }
    assertEquals(5L, latestGen.get())
  }

  @Test
  fun cacheRetainsMoreThan32EntriesWithinByteBudget() {
    val pcm = floatArrayOf(0.15f, -0.15f, 0.3f, -0.3f)
    val p = params()
    for (i in 0 until 64) {
      assertTrue(
        cache.putCaptured("Mục $i", "com.google.android.tts", Locale("vi", "VN"), p, 48000, pcm, "v1")
      )
    }
    // Entry 0 would have been evicted under the old 32-entry cap.
    assertNotNull(cache.find("Mục 0", "com.google.android.tts", Locale("vi", "VN"), p, 48000, 0, "v1"))
    assertNotNull(cache.find("Mục 63", "com.google.android.tts", Locale("vi", "VN"), p, 48000, 0, "v1"))
  }

  @Test fun foregroundGuardOnlyShortensForAudioOfTheCurrentUtterance() {
    val now = android.os.SystemClock.uptimeMillis()
    cache.onForegroundSpeech("current")
    cache.onForegroundAudio("old")
    assertTrue(cache.foregroundWait(now + 60) > 0)
    cache.onForegroundAudio("current")
    assertEquals(0L, cache.foregroundWait(now + 60))
    cache.onForegroundSpeech("new")
    cache.onForegroundAudio("current")
    assertTrue(cache.foregroundWait(now + 60) > 0)
  }

  @Test fun newFocusInvalidatesPredictionsEvenIfItDoesNotPrepareAnySpeech() {
    val latest: AtomicLong = ReflectionHelpers.getField(cache, "latestGeneration")
    LatencyExperiments.setInputListener(cache::onInput, cache::advanceGeneration)
    try {
      val first = LatencyExperiments.beginFocusPreparation()
      repeat(5) { LatencyExperiments.onInput() }
      assertEquals(first, latest.get())
      val second = LatencyExperiments.beginFocusPreparation()
      cache.advanceGeneration(first)
      assertEquals(second, latest.get())
      assertTrue(second > first)
    } finally {
      LatencyExperiments.setInputListener(null)
    }
  }

  @Test fun delayedCaptureCannotRepopulateTheCacheAfterVoiceChanges() {
    val pcm = floatArrayOf(0.25f, -0.25f)
    val old = cache.captureConfiguration()
    cache.invalidate()
    assertFalse(cache.putCaptured("Next", "tts", Locale.US, params(), 48000, pcm, "old", old))
    assertNull(cache.find("Next", "tts", Locale.US, params(), 48000, 0, "old"))
    assertTrue(cache.putCaptured("Next", "tts", Locale.US, params(), 48000, pcm, "new"))
    assertNotNull(cache.find("Next", "tts", Locale.US, params(), 48000, 0, "new"))
    assertNull(cache.find("Next", "tts", Locale.US, params(), 48000, 0, "old"))
  }

  @Test fun pendingAudioRequiresCurrentEpochAndUnexpiredAgeAfterRemovingCachedHead() {
    assertTrue(NavigationPcmCache.validPending(5, 5, 1200))
    assertFalse(NavigationPcmCache.validPending(4, 5, 10))
    assertFalse(NavigationPcmCache.validPending(5, 5, 1201))
    assertFalse(NavigationPcmCache.validPending(5, 5, -1))
  }

  @Test fun urgentPreparationDoesNotYieldWhileTouching() {
    LatencyExperiments.onTouch(true)
    try {
      assertFalse(cache.shouldYieldFor(urgent = true, adjacent = true))
      assertTrue(cache.shouldYieldFor(urgent = false, adjacent = true))
      assertTrue(cache.shouldYieldFor(urgent = false, adjacent = false))
    } finally {
      LatencyExperiments.onTouch(false)
    }
  }

  @Test fun experimentalSwipeAndAsyncFocusFlagsDefaultOff() {
    assertFalse(LatencyExperiments.Feature.MOTION_PREPREPARE.defaultEnabled)
    assertFalse(LatencyExperiments.Feature.PREDICTIVE_SWIPE.defaultEnabled)
    assertFalse(LatencyExperiments.Feature.ASYNC_FOCUS_ACTION.defaultEnabled)
    assertEquals(40L, NavigationPcmCache.IN_FLIGHT_WAIT_MS)
  }
}
