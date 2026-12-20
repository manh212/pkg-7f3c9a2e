package com.google.android.accessibility.talkback.recognition

import org.junit.Assert.*
import org.junit.Test

class NarrationBufferTest {
  @Test fun reservoirIsMeasuredInAudioTimeRatherThanPackets() {
    val buffer = NarrationBuffer()
    val block = ByteArray(960)
    repeat(119) { assertTrue(buffer.offer(ByteArray(96), 0)) }
    assertEquals(0, buffer.read(block, 130))
    assertTrue(buffer.offer(ByteArray(96), 140))
    assertEquals(960, buffer.read(block, 140))
    assertEquals(10560, buffer.size)
  }

  @Test fun shortReplyPlaysOnStopOrAfterBoundedWait() {
    val buffer = NarrationBuffer()
    val block = ByteArray(960)
    assertTrue(buffer.offer(byteArrayOf(12, 13), 50))
    assertEquals(0, buffer.read(block, 289))
    assertEquals(2, buffer.read(block, 290))
    assertTrue(buffer.offer(byteArrayOf(44, 55), 1000))
    assertEquals(0, buffer.read(block, 1050))
    buffer.finish()
    assertEquals(2, buffer.read(block, 1050))
    assertArrayEquals(byteArrayOf(44, 55), block.copyOf(2))
  }

  @Test fun variableBurstsPreserveEverySampleAcrossWrapAndUnalignedPackets() {
    val buffer = NarrationBuffer()
    val original = ByteArray(610000) { (it * 31).toByte() }
    val received = java.io.ByteArrayOutputStream()
    val block = ByteArray(960)
    var offset = 0
    while (offset < original.size) {
      val next = minOf(original.size, offset + 133333)
      assertTrue(buffer.offer(original.copyOfRange(offset, next), 0))
      offset = next
      while (buffer.size >= 2) {
        val count = buffer.read(block, 300)
        assertTrue(count > 0 && count % 2 == 0)
        received.write(block, 0, count)
      }
    }
    assertArrayEquals(original, received.toByteArray())
  }

  @Test fun livePlaybackDropsOldestWholeSamplesAndReportsOverflows() {
    val buffer = NarrationBuffer()
    val capacity = 8 * 48000
    val first = ByteArray(capacity) { it.toByte() }
    assertFalse(buffer.offerLatest(first, 10))
    assertTrue(buffer.offerLatest(byteArrayOf(9, 8, 7, 6), 11))
    val block = ByteArray(capacity)
    assertEquals(capacity, buffer.read(block, 12))
    assertArrayEquals(first.copyOfRange(4, capacity) + byteArrayOf(9, 8, 7, 6), block)
    assertTrue(buffer.offerLatest(byteArrayOf(1, 2) + first, 13))
    assertEquals(capacity, buffer.read(block, 14))
    assertArrayEquals(first, block)
  }

  @Test fun overflowCannotSilentlyOverwriteQueuedSpeech() {
    val buffer = NarrationBuffer()
    val first = byteArrayOf(7, 8)
    assertTrue(buffer.offer(first, 0))
    assertFalse(buffer.offer(ByteArray(8 * 48000), 0))
    val block = ByteArray(2)
    buffer.finish()
    assertEquals(2, buffer.read(block, 1))
    assertArrayEquals(first, block)
  }
}
