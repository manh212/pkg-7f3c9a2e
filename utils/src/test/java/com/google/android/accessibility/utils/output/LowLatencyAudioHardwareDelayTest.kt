package com.google.android.accessibility.utils.output

import org.junit.Assert.assertEquals
import org.junit.Test

class LowLatencyAudioHardwareDelayTest {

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
  fun computeShrinkTargetFrames_shrinksAllTheWayBackToBaselineAfterUnderrunEpisodes() {
    assertEquals(
      512,
      LowLatencyAudio.computeShrinkTargetFrames(
        currentFrames = 768,
        baselineFrames = 512,
        stepFrames = 256,
        cleanWrites = LowLatencyAudio.AAUDIO_SHRINK_CLEAN_WRITES,
        elapsedSinceGrowthMs = LowLatencyAudio.AAUDIO_SHRINK_MIN_ELAPSED_MS,
        sessionUnderrunEpisodes = 1,
      ),
    )
    assertEquals(
      0,
      LowLatencyAudio.computeShrinkTargetFrames(
        currentFrames = 1024,
        baselineFrames = 512,
        stepFrames = 256,
        cleanWrites = LowLatencyAudio.AAUDIO_SHRINK_CLEAN_WRITES,
        elapsedSinceGrowthMs = LowLatencyAudio.AAUDIO_SHRINK_MIN_ELAPSED_MS,
        sessionUnderrunEpisodes = 2,
      ),
    )
    assertEquals(
      768,
      LowLatencyAudio.computeShrinkTargetFrames(
        currentFrames = 1024,
        baselineFrames = 512,
        stepFrames = 256,
        cleanWrites = LowLatencyAudio.AAUDIO_SHRINK_CLEAN_WRITES * 3 / 2,
        elapsedSinceGrowthMs = LowLatencyAudio.AAUDIO_SHRINK_MIN_ELAPSED_MS,
        sessionUnderrunEpisodes = 2,
      ),
    )
  }

  @Test
  fun initialSizeUsesLiveBurstAndHonorsCapacity() {
    assertEquals(192, LowLatencyAudio.initialFastFrames(96, false))
    assertEquals(96, LowLatencyAudio.initialFastFrames(96, true))
    assertEquals(384, LowLatencyAudio.initialFastFrames(192, false))
    assertEquals(512, LowLatencyAudio.initialFastFrames(256, false))
    assertEquals(96, AdaptiveAudioBuffer.initial(192, 96, 96, 1152))
    assertEquals(192, AdaptiveAudioBuffer.initial(192, 2048, 96, 1152))
    assertEquals(96, AdaptiveAudioBuffer.initial(192, 0, 96, 96))
    assertEquals(480, LowLatencyAudio.slowBufferStepFrames(240, 1920))
  }

  @Test
  fun growthTakesOneStepUpToCapacity() {
    assertEquals(768, LowLatencyAudio.computeGrowTargetFrames(512, 256, 1024))
    assertEquals(900, LowLatencyAudio.computeGrowTargetFrames(768, 256, 900))
    assertEquals(0, LowLatencyAudio.computeGrowTargetFrames(900, 256, 900))
  }

  @Test
  fun mmapBaselineEnforcesSafeFloorAndRejectsSmallerLearnedSizes() {
    assertEquals(768, LowLatencyAudio.initialFastFrames(96, small = false, mmapUsed = true))
    assertEquals(768, LowLatencyAudio.initialFastFrames(192, small = false, mmapUsed = true))
    assertEquals(720, LowLatencyAudio.initialFastFrames(240, small = false, mmapUsed = true))
    assertEquals(96, LowLatencyAudio.initialFastFrames(96, small = true, mmapUsed = true))
    assertEquals(768, AdaptiveAudioBuffer.initial(768, 192, 768, 1152))
    assertEquals(960, AdaptiveAudioBuffer.initial(768, 960, 768, 1152))
  }
}
