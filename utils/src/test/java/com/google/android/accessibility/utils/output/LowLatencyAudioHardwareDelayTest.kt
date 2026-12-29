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
  fun escalatingConsecutiveUnderrunThresholds_requireThreeThenSixThenNineConsecutiveShortfalls() {
    assertEquals(0, LowLatencyAudio.computeGrowthLevel(192, 192, 96))
    assertEquals(1, LowLatencyAudio.computeGrowthLevel(288, 192, 96))
    assertEquals(2, LowLatencyAudio.computeGrowthLevel(384, 192, 96))
    assertEquals(3, LowLatencyAudio.requiredUnderrunStreak(0))
    assertEquals(6, LowLatencyAudio.requiredUnderrunStreak(1))
    assertEquals(9, LowLatencyAudio.requiredUnderrunStreak(2))
    assertEquals(false, LowLatencyAudio.shouldGrowForConsecutiveUnderruns(2, 0))
    assertEquals(true, LowLatencyAudio.shouldGrowForConsecutiveUnderruns(3, 0))
    assertEquals(false, LowLatencyAudio.shouldGrowForConsecutiveUnderruns(5, 1))
    assertEquals(true, LowLatencyAudio.shouldGrowForConsecutiveUnderruns(6, 1))
    assertEquals(false, LowLatencyAudio.shouldGrowForConsecutiveUnderruns(8, 2))
    assertEquals(true, LowLatencyAudio.shouldGrowForConsecutiveUnderruns(9, 2))
    val slowStep = LowLatencyAudio.slowBufferStepFrames(burstFrames = 240, baselineFrames = 1920)
    assertEquals(480, slowStep)
    assertEquals(0, LowLatencyAudio.computeGrowthLevel(1920, 1920, slowStep))
    assertEquals(1, LowLatencyAudio.computeGrowthLevel(2400, 1920, slowStep))
    assertEquals(6, LowLatencyAudio.requiredUnderrunStreak(1))
  }

  @Test
  fun computeGrowTargetFrames_growsByOneStepAtATimeUpToLimit() {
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
      768,
      LowLatencyAudio.computeGrowTargetFrames(
        currentFrames = 512,
        stepFrames = 256,
        limitFrames = 1152,
        newUnderruns = 4,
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
    assertEquals(1, LowLatencyAudio.SMALL_BUFFER_SHORTFALL_LIMIT)
  }

  @Test
  fun nativeBaselineFrames_startsAtLeast700OnMmapAndKeepsDefaultOnNonMmap() {
    // AAudio MMAP (VERY_FAST): burst=96 -> 8 * 96 = 768 (>= 700)
    assertEquals(768, LowLatencyAudio.nativeBaselineFrames(burstFrames = 96, mmapUsed = true))
    assertEquals(768, LowLatencyAudio.fastBufferFrames(96, smallBuffer = false, rememberedFrames = 0, mmapUsed = true))
    // Burst=192 -> 4 * 192 = 768; Burst=256 -> 3 * 256 = 768
    assertEquals(768, LowLatencyAudio.nativeBaselineFrames(burstFrames = 192, mmapUsed = true))
    assertEquals(768, LowLatencyAudio.nativeBaselineFrames(burstFrames = 256, mmapUsed = true))
    // Non-MMAP (Legacy AAudio): keeps 2 * burst baseline (e.g. 512 on burst=256, 192 on burst=96)
    assertEquals(512, LowLatencyAudio.nativeBaselineFrames(burstFrames = 256, mmapUsed = false))
    assertEquals(192, LowLatencyAudio.nativeBaselineFrames(burstFrames = 96, mmapUsed = false))
    assertEquals(512, LowLatencyAudio.fastBufferFrames(256, smallBuffer = false, rememberedFrames = 0, mmapUsed = false))
    // Step-up from MMAP 768 baseline still advances one burst at a time up to limit
    assertEquals(
      864,
      LowLatencyAudio.computeGrowTargetFrames(
        currentFrames = 768,
        stepFrames = 96,
        limitFrames = 1152,
        newUnderruns = 1,
      ),
    )
    // Shrink never drops below MMAP 768 baseline
    assertEquals(
      0,
      LowLatencyAudio.computeShrinkTargetFrames(
        currentFrames = 768,
        baselineFrames = 768,
        stepFrames = 96,
        cleanWrites = LowLatencyAudio.AAUDIO_SHRINK_CLEAN_WRITES,
        elapsedSinceGrowthMs = LowLatencyAudio.AAUDIO_SHRINK_MIN_ELAPSED_MS,
      ),
    )
  }
}
