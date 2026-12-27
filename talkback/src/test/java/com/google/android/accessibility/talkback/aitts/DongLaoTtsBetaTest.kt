package com.google.android.accessibility.talkback.aitts

import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertArrayEquals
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

  private fun wav(): ByteArray = ByteBuffer.allocate(48).order(ByteOrder.LITTLE_ENDIAN)
    .putInt(0x46464952).putInt(40).putInt(0x45564157)
    .putInt(0x20746d66).putInt(16).putShort(1.toShort()).putShort(1.toShort())
    .putInt(24000).putInt(48000).putShort(2.toShort()).putShort(16.toShort())
    .putInt(0x61746164).putInt(4).putShort(10.toShort()).putShort((-10).toShort()).array()

  @Test
  fun decodesCanonicalPcm() {
    assertArrayEquals(shortArrayOf(10, -10), DongLaoTtsBeta.pcm(wav()))
  }

  @Test(expected = IOException::class)
  fun rejectsInvalidPcm() {
    val raw = wav()
    raw[24] = 0
    DongLaoTtsBeta.pcm(raw)
  }
}
