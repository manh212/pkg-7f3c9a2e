package com.aistudio.mediatool.core.spatial.environment

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.*
import org.junit.Test

class RoomQueuePcmTest {
    @Test fun openingAndSeekingRespectCompleteFrames() {
        val pcm = RoomQueuePcm(File("."))
        pcm.publish(95999L * 8L + 7L, false, 240000L)
        assertFalse(pcm.prepared)
        pcm.publish(96000L * 8L, false, 240000L)
        assertTrue(pcm.prepared)
        assertEquals(240000L, pcm.durationFrames)
        assertTrue(pcm.canRead(95488L, 512))
        assertFalse(pcm.canRead(95489L, 512))
        pcm.publish(110000L * 8L, true)
        assertTrue(pcm.canRead(109999L, 512))
        assertEquals(110000L, pcm.durationFrames)
    }

    @Test fun shortTrackAndCorruptFinalFrames() {
        val pcm = RoomQueuePcm(File("."))
        assertTrue(runCatching { pcm.publish(0L, true) }.isFailure)
        assertTrue(runCatching { pcm.publish(13L, true) }.isFailure)
        pcm.publish(64L, true)
        assertTrue(pcm.prepared)
        assertEquals(8L, pcm.durationFrames)
    }

    @Test fun sharedStereoCacheKeepsLeftRightAndMonoAlignedAcrossReadsAndSeeks() {
        val file = File.createTempFile("room", ".f32")
        try {
            val bytes = ByteBuffer.allocate(8194 * 8).order(ByteOrder.LITTLE_ENDIAN)
            repeat(8194) { index -> bytes.putFloat(index.toFloat()).putFloat(-0.5f * index) }
            file.writeBytes(bytes.array())
            for ((channel, scale) in listOf(RoomChannel.LEFT to 1f, RoomChannel.RIGHT to -0.5f, RoomChannel.MIX to 0.25f)) {
                BufferedPcmReader(RandomAccessFile(file, "r"), channel).use { reader ->
                    val samples = FloatArray(8196)
                    assertEquals(8194, reader.readFrames(samples, 1, 8195))
                    assertEquals(8193 * scale, samples[8194], 0f)
                    reader.seekFrame(3L)
                    assertEquals(1, reader.readFrames(samples, 0, 1))
                    assertEquals(3 * scale, samples[0], 0f)
                }
            }
            BufferedPcmReader(RandomAccessFile(file, "r")).use { reader ->
                val samples = FloatArray(2)
                reader.seekFrame(4L)
                assertEquals(2, reader.readFrames(samples, 0, 2))
                assertArrayEquals(floatArrayOf(2f, -1f), samples, 0f)
            }
        } finally {
            file.delete()
        }
    }
}
