package com.google.android.accessibility.utils.output

import org.junit.Assert.assertEquals
import org.junit.Test

class LowLatencyAudioHardwareDelayTest {

  @Test
  fun onsetTracksFirstNonzeroFrameInsteadOfTheEndOfTheBurst() {
    assertEquals(35L, LowLatencyAudio.firstFrameDelay(41_000_000, 256, 48000))
    assertEquals(39L, LowLatencyAudio.firstFrameDelay(41_000_000, 96, 48000))
    assertEquals(0L, LowLatencyAudio.firstFrameDelay(1_000_000, 256, 48000))
  }

  @Test
  fun preparedPlaybackPreservesTheAttackAndLimitsSilenceRemoval() {
    assertEquals(0, LowLatencyAudio.preparedLeadSkip(30, 48000))
    assertEquals(432, LowLatencyAudio.preparedLeadSkip(480, 48000))
    assertEquals(1152, LowLatencyAudio.preparedLeadSkip(9600, 48000))
  }

  @Test
  fun callbackIdleWaitBoundsWakeupsAndHonorsTheRemainingWarmWindow() {
    assertEquals(32L, LowLatencyAudio.callbackIdleWaitMs(true, 72000, 48000))
    assertEquals(5L, LowLatencyAudio.callbackIdleWaitMs(true, 256, 48000))
    assertEquals(1L, LowLatencyAudio.callbackIdleWaitMs(true, 1, 48000))
    assertEquals(8L, LowLatencyAudio.callbackIdleWaitMs(false, 72000, 48000))
  }

  @Test
  fun computeAudioTrackHardwareDelayMs_monotonicTimestamp_returnsPendingPlusClockDelta() {
    val monoNow = 5_000_000_000_000L
    val bootNow = 5_368_280_000_000L
    val tsNano = monoNow - 5_000_000L // 5 ms ago in CLOCK_MONOTONIC
    val delayMs =
      LowLatencyAudio.computeAudioTrackHardwareDelayMs(
        timestampFramePosition = 1000L,
        timestampNanoTime = tsNano,
        framesWritten = 2200L, // 1200 frames @ 48kHz = 25 ms
        sampleRate = 48_000,
        monoNowNano = monoNow,
        bootNowNano = bootNow,
        fallbackDelayMs = 20L,
      )
    assertEquals(20L, delayMs) // 25 ms pending - 5 ms ago = 20 ms
  }

  @Test
  fun computeAudioTrackHardwareDelayMs_boottimeTimestamp_ignoresDeepSleepOffset() {
    val monoNow = 5_000_000_000_000L
    val deepSleepOffsetNs = 368_280_000_000L // ~368.28 s deep sleep
    val bootNow = monoNow + deepSleepOffsetNs
    val tsNano = bootNow - 5_000_000L // 5 ms ago in CLOCK_BOOTTIME
    val delayMs =
      LowLatencyAudio.computeAudioTrackHardwareDelayMs(
        timestampFramePosition = 1000L,
        timestampNanoTime = tsNano,
        framesWritten = 2200L, // 25 ms
        sampleRate = 48_000,
        monoNowNano = monoNow,
        bootNowNano = bootNow,
        fallbackDelayMs = 20L,
      )
    assertEquals(20L, delayMs)
  }

  @Test
  fun computeAudioTrackHardwareDelayMs_staleOrBogusTimestamp_fallsBackToBufferDelay() {
    val monoNow = 5_000_000_000_000L
    val bootNow = 5_368_280_000_000L
    // Bogus future timestamp / mismatched frame counter yielding > 500 ms
    val delayMs =
      LowLatencyAudio.computeAudioTrackHardwareDelayMs(
        timestampFramePosition = 0L,
        timestampNanoTime = monoNow,
        framesWritten = 48_000L * 10L, // 10 seconds pending
        sampleRate = 48_000,
        monoNowNano = monoNow,
        bootNowNano = bootNow,
        fallbackDelayMs = 20L,
      )
    assertEquals(20L, delayMs)
  }

  @Test
  fun computeShrinkTargetFrames_shrinksOneStepAfterCleanCooldownAndStopsAtBaseline() {
    assertEquals(
      0,
      LowLatencyAudio.computeShrinkTargetFrames(
        currentFrames = 768,
        baselineFrames = 512,
        stepFrames = 256,
        cleanWrites = LowLatencyAudio.AAUDIO_SHRINK_CLEAN_WRITES - 1,
        elapsedSinceGrowthMs = LowLatencyAudio.AAUDIO_SHRINK_MIN_ELAPSED_MS,
      ),
    )
    assertEquals(
      0,
      LowLatencyAudio.computeShrinkTargetFrames(
        currentFrames = 768,
        baselineFrames = 512,
        stepFrames = 256,
        cleanWrites = LowLatencyAudio.AAUDIO_SHRINK_CLEAN_WRITES,
        elapsedSinceGrowthMs = LowLatencyAudio.AAUDIO_SHRINK_MIN_ELAPSED_MS - 1L,
      ),
    )
    assertEquals(
      512,
      LowLatencyAudio.computeShrinkTargetFrames(
        currentFrames = 768,
        baselineFrames = 512,
        stepFrames = 256,
        cleanWrites = LowLatencyAudio.AAUDIO_SHRINK_CLEAN_WRITES,
        elapsedSinceGrowthMs = LowLatencyAudio.AAUDIO_SHRINK_MIN_ELAPSED_MS,
      ),
    )
    assertEquals(
      0,
      LowLatencyAudio.computeShrinkTargetFrames(
        currentFrames = 512,
        baselineFrames = 512,
        stepFrames = 256,
        cleanWrites = LowLatencyAudio.AAUDIO_SHRINK_CLEAN_WRITES,
        elapsedSinceGrowthMs = LowLatencyAudio.AAUDIO_SHRINK_MIN_ELAPSED_MS,
      ),
    )
  }

  @Test
  fun computeShrinkTargetFrames_raisesFloorAndDoublesCleanWritesAfterUnderrunEpisode() {
    // After 1 underrun episode, floor rises from baseline (512) to baseline + step (768),
    // so currentFrames == 768 will not shrink further.
    assertEquals(
      0,
      LowLatencyAudio.computeShrinkTargetFrames(
        currentFrames = 768,
        baselineFrames = 512,
        stepFrames = 256,
        cleanWrites = LowLatencyAudio.AAUDIO_SHRINK_CLEAN_WRITES * 2,
        elapsedSinceGrowthMs = LowLatencyAudio.AAUDIO_SHRINK_MIN_ELAPSED_MS,
        sessionUnderrunEpisodes = 1,
      ),
    )
    // From 1024 frames, normal cleanWrites (100) is not enough when sessionUnderrunEpisodes > 0.
    assertEquals(
      0,
      LowLatencyAudio.computeShrinkTargetFrames(
        currentFrames = 1024,
        baselineFrames = 512,
        stepFrames = 256,
        cleanWrites = LowLatencyAudio.AAUDIO_SHRINK_CLEAN_WRITES,
        elapsedSinceGrowthMs = LowLatencyAudio.AAUDIO_SHRINK_MIN_ELAPSED_MS,
        sessionUnderrunEpisodes = 1,
      ),
    )
    // After 2x cleanWrites, shrinks one step down to the raised floor (768).
    assertEquals(
      768,
      LowLatencyAudio.computeShrinkTargetFrames(
        currentFrames = 1024,
        baselineFrames = 512,
        stepFrames = 256,
        cleanWrites = LowLatencyAudio.AAUDIO_SHRINK_CLEAN_WRITES * 2,
        elapsedSinceGrowthMs = LowLatencyAudio.AAUDIO_SHRINK_MIN_ELAPSED_MS,
        sessionUnderrunEpisodes = 1,
      ),
    )
  }

  @Test
  fun computeGrowTargetFrames_growsByOneStepOnSingleUnderrunAndTwoStepsOnBurstUnderrun() {
    // Single underrun: 512 -> 768 -> 1024, then stops at limit 1024.
    assertEquals(
      768,
      LowLatencyAudio.computeGrowTargetFrames(
        currentFrames = 512,
        stepFrames = 256,
        limitFrames = 1024,
        newUnderruns = 1,
      ),
    )
    assertEquals(
      1024,
      LowLatencyAudio.computeGrowTargetFrames(
        currentFrames = 768,
        stepFrames = 256,
        limitFrames = 1024,
        newUnderruns = 1,
      ),
    )
    assertEquals(
      0,
      LowLatencyAudio.computeGrowTargetFrames(
        currentFrames = 1024,
        stepFrames = 256,
        limitFrames = 1024,
        newUnderruns = 1,
      ),
    )
    // Multi-burst starvation (2+ underruns): jumps 512 -> 1024 immediately.
    assertEquals(
      1024,
      LowLatencyAudio.computeGrowTargetFrames(
        currentFrames = 512,
        stepFrames = 256,
        limitFrames = 1152,
        newUnderruns = 2,
      ),
    )
    assertEquals(1, LowLatencyAudio.SMALL_BUFFER_SHORTFALL_LIMIT)
  }
}
