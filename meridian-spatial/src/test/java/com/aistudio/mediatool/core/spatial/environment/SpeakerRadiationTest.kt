package com.aistudio.mediatool.core.spatial.environment

import java.io.File
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeakerRadiationTest {
    @Test fun allSpeakerProfilesAreDistinctAndReachBothRoomRenderers() {
        assertEquals((1..13).toList(), SpeakerType.entries.map { it.nativeProfile }.sorted())
        SpeakerType.entries.forEach { type ->
            val placed = EnvironmentAudioPlayer.PlacedAudioDevice(
                "fixture", 0, "Speaker", 0.3f, 1.5f, 1.7f, File("unused"), 512L,
                speakerType = type,
            )
            val source = EnvironmentMixPolicy.source(placed, 0, true, RoomDimensions())
            assertEquals(type, source.speakerType)
            assertEquals(type, source.clampedTo(RoomDimensions()).speakerType)
            assertEquals(placed.z, source.z, 1e-5f)
        }
        assertEquals(null, EnvironmentSource(0, "Cue", 0f, 0f).speakerType)
    }

    private fun signal(n: Int, frequency: Double): FloatArray =
        FloatArray(n) { (.1 * sin(2 * PI * frequency * it / 48000)).toFloat() }

    private fun rms(values: FloatArray): Double =
        sqrt(values.drop(values.size / 2).sumOf { (it * it).toDouble() } / (values.size / 2))

    @Test fun cabinetAndCrossoverFiltersMaintainExpectedBands() {
        fun rendered(type: SpeakerType, frequency: Double): Double {
            val values = signal(8192, frequency)
            SpeakerToneProcessor().apply { configure(type); process(values, 0, values.size) }
            assertTrue(values.all { it.isFinite() })
            return rms(values)
        }
        assertTrue(rendered(SpeakerType.SUBWOOFER, 65.0) > 20 * rendered(SpeakerType.SUBWOOFER, 4000.0))
        assertTrue(rendered(SpeakerType.SUPER_TWEETER, 8000.0) > 20 * rendered(SpeakerType.SUPER_TWEETER, 90.0))
        assertTrue(rendered(SpeakerType.STUDIO_MONITOR, 2200.0) > 10 * rendered(SpeakerType.STUDIO_MONITOR, 10.0))
        SpeakerType.entries.forEach { type ->
            assertTrue(rendered(type, 1000.0).isFinite())
        }
    }

    @Test fun changesCrossfadeAndProcessIdenticallyAcrossBlockBoundaries() {
        fun render(chunks: Int): FloatArray {
            val values = signal(4096, 523.0)
            val processor = SpeakerToneProcessor()
            processor.configure(SpeakerType.BOOKSHELF)
            processor.process(values, 0, 1024)
            processor.configure(SpeakerType.FLOORSTANDING)
            var offset = 1024
            while (offset < values.size) {
                val n = minOf(chunks, values.size - offset)
                processor.process(values, offset, n)
                offset += n
            }
            return values
        }
        val whole = render(3072)
        val chunked = render(127)
        assertTrue(whole.indices.all { abs(whole[it] - chunked[it]) < 1e-5f })
        assertTrue(abs(whole[1024] - whole[1023]) < .10f)
    }
}
