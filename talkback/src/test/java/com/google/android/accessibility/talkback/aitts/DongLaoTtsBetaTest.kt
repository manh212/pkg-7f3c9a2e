package com.google.android.accessibility.talkback.aitts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DongLaoTtsBetaTest {
  @Test
  fun catalogueContainsOnlyOfficialNorthernVietnameseVoices() {
    val context: android.content.Context = RuntimeEnvironment.getApplication()
    val provider = DongLaoTtsBeta()
    val voices = provider.voices(context)
    assertEquals(334, voices.size)
    assertEquals(334, voices.map { it.name }.toSet().size)
    assertTrue(voices.all { it.locale.toLanguageTag() == "vi-VN" })
    assertTrue(voices.none { it.isNetworkConnectionRequired })
    assertTrue(voices.all { provider.label(context, it.name).contains("miền Bắc") })
    assertTrue(voices.any { it.name == "bich-tinh" })
  }

  @Test
  fun acceptsMeridianReadingSpeedAndPitchRanges() {
    assertTrue(DongLaoTtsBeta.validPlaybackParameters(6f, 0.2f))
    assertTrue(DongLaoTtsBeta.validPlaybackParameters(0.1f, 2f))
    assertFalse(DongLaoTtsBeta.validPlaybackParameters(Float.NaN, 1f))
    assertFalse(DongLaoTtsBeta.validPlaybackParameters(1f, Float.POSITIVE_INFINITY))
    assertFalse(DongLaoTtsBeta.validPlaybackParameters(0f, 1f))
    assertEquals(2f, DongLaoTtsBeta.boundedPlaybackParameter(6f), 0f)
    assertEquals(0.5f, DongLaoTtsBeta.boundedPlaybackParameter(0.2f), 0f)
    assertEquals(1.5f, DongLaoTtsBeta.boundedPlaybackParameter(1.5f), 0f)
  }

  @Test
  fun splitsLongVietnameseSpeechWithoutLosingText() {
    val text = "Xin chào bạn. Đây là giọng đọc miền Bắc của Meridian! ".repeat(18)
    val chunks = DongLaoTtsBeta.splitText(text)
    assertTrue(chunks.size > 1)
    assertEquals(text, chunks.joinToString(""))
    assertTrue(chunks.all { it.codePointCount(0, it.length) <= 160 })
  }

  @Test
  fun splitsUnbrokenUnicodeWithoutBreakingSurrogatePairs() {
    val text = "😀".repeat(401)
    val chunks = DongLaoTtsBeta.splitText(text)
    assertEquals(text, chunks.joinToString(""))
    assertEquals(listOf(160, 160, 81), chunks.map { it.codePointCount(0, it.length) })
  }

  @Test
  fun sonicPreservesDefaultPcmAndSupportsScreenReaderSpeed() {
    val input = ShortArray(24000) { i -> (10000 * kotlin.math.sin(i * 2 * Math.PI * 220 / 24000)).toInt().toShort() }
    val plain = VoiceTempo(1f, 1f, 24000)
    org.junit.Assert.assertArrayEquals(input, plain.process(input, true))
    val fast = VoiceTempo(3f, 1f, 24000)
    val compressed = input.asList().chunked(960).flatMap {
      fast.process(it.toShortArray(), false).asList()
    } + fast.process(ShortArray(0), true).asList()
    assertTrue(compressed.size in 6000..10000)
    assertTrue(compressed.any { it.toInt() != 0 })
    assertEquals(6f, DongLaoTtsBeta.tempoParameter(6f), 0f)
    assertEquals(0.2f, DongLaoTtsBeta.tempoParameter(0.2f), 0f)
  }

  @Test
  fun pipelineDecodesInOrderWhileProducerContinuesAndFlushesOnce() {
    val entered = java.util.concurrent.CountDownLatch(1)
    val release = java.util.concurrent.CountDownLatch(1)
    val values = java.util.concurrent.CopyOnWriteArrayList<Int>()
    DongLaoDecodePipeline(java.util.function.BooleanSupplier { true }, {
      entered.countDown()
      assertTrue(release.await(2, java.util.concurrent.TimeUnit.SECONDS))
      values.add(it.single().toInt())
    }, { values.add(4) }, { values.add(5) }).use { pipeline ->
      try {
        pipeline.submit(floatArrayOf(1f))
        assertTrue(entered.await(2, java.util.concurrent.TimeUnit.SECONDS))
        pipeline.submit(floatArrayOf(2f))
        pipeline.submit(floatArrayOf(3f))
      } finally {
        release.countDown()
      }
      pipeline.complete()
    }
    assertEquals(listOf(1, 2, 3, 4, 5), values)
  }

  @Test
  fun pipelinePropagatesDecoderFailureAndClosesResources() {
    val clean = java.util.concurrent.atomic.AtomicBoolean(false)
    DongLaoDecodePipeline(java.util.function.BooleanSupplier { true }, {
      throw IllegalStateException("Decoder failed")
    }, {}, { clean.set(true) }).use { pipeline ->
      pipeline.submit(floatArrayOf(1f))
      try {
        pipeline.complete()
        org.junit.Assert.fail("Expected decoder failure")
      } catch (expected: IllegalStateException) {
        assertEquals("Decoder failed", expected.message)
      }
    }
    assertTrue(clean.get())
  }

  @Test
  fun pipelineCancellationDoesNotFlushStaleAudio() {
    val started = java.util.concurrent.CountDownLatch(1)
    val active = java.util.concurrent.atomic.AtomicBoolean(true)
    val flushed = java.util.concurrent.atomic.AtomicBoolean(false)
    val clean = java.util.concurrent.atomic.AtomicBoolean(false)
    DongLaoDecodePipeline(java.util.function.BooleanSupplier { active.get() }, {
      started.countDown()
      java.util.concurrent.CountDownLatch(1).await()
    }, { flushed.set(true) }, { clean.set(true) }).use { pipeline ->
      pipeline.submit(floatArrayOf(1f))
      assertTrue(started.await(2, java.util.concurrent.TimeUnit.SECONDS))
      active.set(false)
    }
    assertFalse(flushed.get())
    assertTrue(clean.get())
  }

}


