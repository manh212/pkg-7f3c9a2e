package com.google.android.accessibility.utils.output

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeechCompressionTest {
  @Test fun losslessAcrossRatesChannelsAndBlockBoundaries() {
    val random = Random(7)
    for (channels in 1..2) {
      for (frames in listOf(1, 5, 19, 1023, 1024, 1025, 4097, 132000)) {
        val pcm = ByteArray(frames * channels * 2)
        val samples = ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        for (i in 0 until samples.limit()) {
          val value = when (i / 1024 % 5) {
            0 -> -32768
            1 -> random.nextInt()
            2 -> i % 32768
            3 -> (30000 * kotlin.math.sin(i * 0.11)).toInt()
            else -> if (i % 2 == 0) 32767 else -32768
          }
          samples.put(value.toShort())
        }
        val rate = if (channels == 1) 24000 else 48000
        val encoded = SpeechFlac.encode(pcm, rate, channels)
        assertEquals("fLaC", String(encoded, 0, 4, Charsets.US_ASCII))
        assertArrayEquals(pcm, SpeechFlac.decode(encoded, rate, channels, pcm.size))
        encoded[encoded.lastIndex] = (encoded.last().toInt() xor 1).toByte()
        assertTrue(runCatching { SpeechFlac.decode(encoded, rate, channels, pcm.size) }.isFailure)
      }
    }
  }

  @Test fun oldRecordsStayReadableAndIncompatibleDataIsRejected() {
    for (encoding in listOf(2, 4)) {
      val source = ByteArray(8192) { (it / 32).toByte() }
      val clip = SpeechArchive.Audio(source, 48000, 1, encoding, 3, 7, "CPU")
      val bytes = SpeechArchive.Format.pack("Home", clip)
      assertTrue(bytes.size < source.size)
      val decoded = SpeechArchive.Format.unpack(bytes)
      assertEquals("Home", decoded.first)
      assertEquals("CPU", decoded.second.backend)
      assertEquals(7, decoded.second.trailing)
      assertArrayEquals(source, decoded.second.pcm)
      bytes[3] = 2
      assertTrue(runCatching { SpeechArchive.Format.unpack(bytes) }.isFailure)
    }
  }

  @Test fun onlyKnownUiLabelsAreAllowed() {
    val labels = SafeSpeechLabels(listOf("Cài đặt", "Home", "OK"))
    assertTrue(labels.contains("Cài đặt, Nút"))
    assertTrue(labels.contains("HOME"))
    for (text in listOf("012345", "••••", "OK, 1234", "Cài đặt của bạn", "hello@example.com", "my message")) {
      assertFalse(labels.contains(text))
    }
  }

  @Test fun frequentDaysBeatOneBurstAndShortBreaksTies() {
    var frequent = SpeechArchive.Usage(1)
    var repeated = SpeechArchive.Usage(7)
    for (day in 1L..7L) frequent = frequent.played(day)
    repeat(1000) { repeated = repeated.played(7) }
    assertTrue(frequent.score(7, 4096) > repeated.score(7, 4096))
    assertTrue(frequent.score(7, 4096) > frequent.score(7, 16384))
    assertTrue(frequent.score(90, 4096) < SpeechArchive.Usage(90).played(90).score(90, 4096))
    assertTrue(SpeechArchive.identity("a", "bc") != SpeechArchive.identity("ab", "c"))
  }
}
