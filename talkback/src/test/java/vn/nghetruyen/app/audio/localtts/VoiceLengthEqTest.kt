package vn.nghetruyen.app.audio.localtts

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceLengthEqTest {
    @Test fun roundTripAppliesOneCorrectionWithoutChangingSampling() {
        val normal = VoiceSampling(17, 32, 0.58f, 0.95f, 1.2f, true)
        val short = VoiceSampling(16, 8, 0.45f, 0.9f, 1.1f, false)
        val settings = CloneTrials.tuning(normal, 1.6, VoiceLengthEq(0.1, 0.3, 1.2))
            .put("short_text", CloneTrials.tuning(short).put("max_words", 2))
        val json = JSONObject().put("tuning", settings)
        val profile = requireNotNull(VoiceTuning.parse(JSONObject(json.toString())))
        assertEquals(short, profile.sampling("Mở!"))
        assertEquals(short, profile.sampling("Cài   đặt."))
        assertEquals(normal, profile.sampling("Mở cài đặt."))
        assertEquals(1.6, profile.brightnessFor("..."), 0.00001)
        assertEquals(1.7, profile.brightnessFor("Mở!"), 0.00001)
        assertEquals(1.9, profile.brightnessFor("Cài   đặt."), 0.00001)
        assertEquals(2.8, profile.brightnessFor("Mở cài đặt."), 0.00001)
        settings.remove("length_eq_db")
        val legacy = requireNotNull(VoiceTuning.parse(json))
        assertEquals(1.6, legacy.brightnessFor("Mở cài đặt."), 0.00001)
    }

    @Test fun malformedOrExcessiveGainsAreRejected() {
        for (raw in listOf("[0,0]", "[0,0,0,0]", "[0,0,3.61]", "[-0.1,0,1]", "[0,null,1]", "[0,\"1\",1]")) {
            assertTrue(runCatching { VoiceLengthEq.read(JSONArray(raw)) }.isFailure)
        }
    }

    @Test fun calibrationRequiresVerifiedImprovementOnTheSameWords() {
        fun probe(text: String, eq: VoiceLengthEq): FloatArray {
            val n = text.split(' ').size
            val gap = (if (n < 3) 2.0 else 0.0) + eq.offset(n) * 0.85
            val air = 0.04 * Math.pow(10.0, gap / 20.0)
            return FloatArray(3200 * n) {
                val phase = 2.0 * Math.PI * it / 16000
                (0.2 * kotlin.math.sin(500 * phase) + air * kotlin.math.sin(4000 * phase)).toFloat()
            }
        }
        val eq = VoiceLengthEq.calibrate(::probe)
        assertTrue(eq.sentence in 2.2..2.5)
        assertEquals(0.0, eq.single, 0.0)
        assertEquals(0.0, eq.pair, 0.0)
        val rejected = VoiceLengthEq.calibrate { text, gain ->
            if (gain != VoiceLengthEq.NONE) null else probe(text, gain)
        }
        assertEquals(VoiceLengthEq.NONE, rejected)
    }

    @Test fun correctsOnlyDarkerGroupsWithinBounds() {
        assertEquals(VoiceLengthEq.NONE, VoiceLengthEq.fromGaps(null, null))
        assertEquals(VoiceLengthEq.NONE, VoiceLengthEq.fromGaps(0.15, -0.1))
        assertEquals(VoiceLengthEq(0.0, 1.0, 2.0), VoiceLengthEq.fromGaps(1.7, 0.85))
        assertEquals(VoiceLengthEq(3.6, 0.0, 0.0), VoiceLengthEq.fromGaps(-6.0, null))
        assertEquals(VoiceLengthEq.NONE, VoiceLengthEq.calibrate { _, _ -> null })
        assertEquals(VoiceLengthEq.NONE, VoiceLengthEq.calibrate { _, _ -> FloatArray(4800) })
    }
}
