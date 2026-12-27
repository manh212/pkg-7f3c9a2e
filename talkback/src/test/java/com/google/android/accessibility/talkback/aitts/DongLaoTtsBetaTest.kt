package com.google.android.accessibility.talkback.aitts

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

@RunWith(JUnit4::class)
class DongLaoTtsBetaTest {
  @Test
  fun validPlaybackParametersRejectNonFiniteAndNonPositiveValues() {
    assertTrue(DongLaoTtsBeta.validPlaybackParameters(1.5f, 1.0f))
    assertFalse(DongLaoTtsBeta.validPlaybackParameters(0f, 1.0f))
    assertFalse(DongLaoTtsBeta.validPlaybackParameters(-1f, 1.0f))
    assertFalse(DongLaoTtsBeta.validPlaybackParameters(Float.NaN, 1.0f))
    assertFalse(DongLaoTtsBeta.validPlaybackParameters(1.0f, Float.POSITIVE_INFINITY))
  }

  @Test
  fun boundedPlaybackParameterClampsToSafeRange() {
    assertEquals(0.5f, DongLaoTtsBeta.boundedPlaybackParameter(0.1f), 0f)
    assertEquals(1.5f, DongLaoTtsBeta.boundedPlaybackParameter(1.5f), 0f)
    assertEquals(2.0f, DongLaoTtsBeta.boundedPlaybackParameter(4.0f), 0f)
  }

  @Test
  fun tempoParameterSupportsExtendedRateAndPitchRange() {
    assertEquals(0.1f, DongLaoTtsBeta.tempoParameter(0.01f), 0f)
    assertEquals(4.5f, DongLaoTtsBeta.tempoParameter(4.5f), 0f)
    assertEquals(8.0f, DongLaoTtsBeta.tempoParameter(12.0f), 0f)
  }

  @Test
  fun splitTextPreservesSurrogatePairs() {
    val chunks = DongLaoTtsBeta.splitText("😀".repeat(401))
    assertEquals(listOf(160, 160, 81), chunks.map { it.codePointCount(0, it.length) })
    assertEquals("😀".repeat(401), chunks.joinToString(""))
  }

  @Test
  fun splitTextForPlaybackKeepsShortTextIntactAndSplitsLongTextEarly() {
    val shortText = "Cài đặt hệ thống."
    assertEquals(listOf(shortText), DongLaoTtsBeta.splitTextForPlayback(shortText))

    val longText = "Bạn có một tin nhắn mới từ ngân hàng, số dư tài khoản vừa thay đổi hai triệu đồng lúc mười giờ sáng nay."
    val chunks = DongLaoTtsBeta.splitTextForPlayback(longText)
    assertTrue(chunks.size >= 2)
    assertTrue(chunks[0].codePointCount(0, chunks[0].length) in 18..64)
    assertEquals(longText, chunks.joinToString(""))
  }

  @Test
  fun audioCacheStoresEvictsAndBoundsEntries() {
    val cache = DongLaoAudioCache(maxBytes = 100)
    val a = ShortArray(30) { it.toShort() }
    val b = ShortArray(30) { (it + 10).toShort() }
    cache.put("bich-tinh", "Cài đặt.", a)
    assertArrayEquals(a, cache.get("bich-tinh", "Cài đặt."))
    assertNull(cache.get("other-voice", "Cài đặt."))
    cache.put("bich-tinh", "Quay lại.", b)
    assertNull(cache.get("bich-tinh", "Cài đặt."))
    assertNotNull(cache.get("bich-tinh", "Quay lại."))
    assertFalse(DongLaoAudioCache.isCacheableText("a".repeat(121)))
  }
}
