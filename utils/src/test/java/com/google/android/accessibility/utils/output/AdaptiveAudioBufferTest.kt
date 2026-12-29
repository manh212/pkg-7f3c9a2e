package com.google.android.accessibility.utils.output

import org.junit.Assert.assertEquals
import org.junit.Test

class AdaptiveAudioBufferTest {
  private val utterance = Any()
  private val saved = mutableListOf<Int>()
  private val buffer = AdaptiveAudioBuffer(
    "speaker", null, 96, 96, 1152, 48000, 96,
  ) { _, frames, unstable -> if (!unstable) saved.add(frames) }

  private fun feed(
    time: Long, count: Int, source: Any? = utterance, head: Boolean = true,
    tail: Boolean = true, size: Int = 192,
  ) = buffer.next(time, count, size, source, head, tail)

  @Test
  fun startupSilenceInterruptAndCounterResetAreExcluded() {
    buffer.restart(192)
    repeat(4) { assertEquals(0, feed(it * 2L, it)) }
    feed(100, 4, null, false, false)
    feed(200, 5)
    feed(300, 6, Any())
    feed(400, 7, head = false)
    feed(500, 8, tail = false)
    feed(600, 9)
    feed(700, 0)
    assertEquals(0, buffer.confirmedGaps)
    assertEquals(false, AdaptiveAudioBuffer.edge(FloatArray(20) { 1e-6f }, 0))
    assertEquals(true, AdaptiveAudioBuffer.edge(floatArrayOf(0f, -0.02f), 0))
  }

  @Test
  fun twoSeparateGapsDuringSoundGrowOneBurst() {
    feed(0, 0)
    assertEquals(0, feed(100, 10))
    assertEquals(0, feed(102, 11))
    feed(104, 11)
    assertEquals(0, feed(110, 12))
    feed(112, 12)
    assertEquals(1, buffer.confirmedGaps)
    assertEquals(288, feed(330, 13))
    buffer.resized(330, 192, 288, 288)
    assertEquals(1, buffer.increases)
    repeat(6) { assertEquals(0, feed(332L + it * 2, 14 + it, size = 288)) }
    assertEquals(2, buffer.confirmedGaps)
  }

  @Test
  fun resumedCallbackAndHardwareReportDoNotDoubleCount() {
    feed(0, 0)
    assertEquals(0, buffer.next(100, 1, 192, utterance, true, true, 1))
    assertEquals(0, buffer.next(103, 2, 192, utterance, true, true, 1))
    assertEquals(1, buffer.confirmedGaps)
    assertEquals(288, buffer.next(260, 2, 192, utterance, true, true, 2))
  }

  @Test
  fun oldGapAndGapOnPreviousRouteDoNotTriggerResize() {
    feed(0, 0)
    feed(100, 1)
    feed(102, 1)
    assertEquals(0, feed(5101, 2))
    buffer.restart(192)
    repeat(6) { feed(5200L + it * 2, 2) }
    assertEquals(0, feed(5500, 3))
  }

  @Test
  fun onlyCleanAudioCanTrainAndProbeOneBurst() {
    repeat(8000) { feed(it * 2L, 0, null, false, false) }
    assertEquals(emptyList<Int>(), saved)
    feed(16000, 0)
    repeat(7499) { assertEquals(0, feed(16002L + it * 2, 0)) }
    assertEquals(listOf(192), saved)
    assertEquals(96, feed(31000, 0))
    buffer.resized(31000, 192, 96, 96)
    repeat(8000) { assertEquals(0, feed(31002L + it * 2, 0, size = 96)) }
    assertEquals(listOf(192, 96), saved)
    assertEquals(1, buffer.decreases)
  }

  @Test
  fun hardwareFloorAndFailedProbeAvoidRepeatedResizes() {
    buffer.resized(100, 192, 96, 192)
    repeat(9000) { assertEquals(0, feed(102L + it * 2, 0)) }
    assertEquals(0, buffer.decreases)
    buffer.resized(19000, 96, 192, 192)
    repeat(10000) { assertEquals(0, feed(19002L + it * 2, 0)) }
  }

  @Test
  fun autoSelectionUsesStableSizesAndSkipsRepeatedlyFailingProfiles() {
    val profiles = listOf(5, 3, 1)
    assertEquals(3, AdaptiveAudioBuffer.chooseProfile(5, 384, profiles) { if (it == 3) 192 else 0 })
    assertEquals(5, AdaptiveAudioBuffer.chooseProfile(5, 192, profiles) { 192 })
    assertEquals(1, AdaptiveAudioBuffer.chooseProfile(5, -1, profiles) { if (it == 1) 0 else -1 })
    assertEquals(5, AdaptiveAudioBuffer.chooseProfile(5, -1, profiles) { -1 })
  }
}
