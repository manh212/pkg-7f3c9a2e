package vn.nghetruyen.app.audio.localtts

import kotlin.math.PI
import kotlin.math.sin
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceBrightnessTest {
    @Test fun configuredInt4NeverUsesTheFixedSampler() {
        assertFalse(TurboFrameState.useFixedFrame(true, true))
        assertFalse(TurboFrameState.useFixedFrame(false, true))
        assertTrue(TurboFrameState.useFixedFrame(true, false))
        val normal = VoiceSampling(17, 10, 0.65f, 0.95f, 1.2f, true)
        val short = VoiceSampling(16, 8, 0.45f, 0.95f, 1.2f, false)
        val tuning = CloneTrials.tuning(normal).put("brightness_db", 1.6).put("short_text", CloneTrials.tuning(short).put("max_words", 2))
        val profile = requireNotNull(VoiceTuning.parse(JSONObject().put("tuning", tuning)))
        assertEquals(normal, profile.sampling("Chiều nay mẹ về lúc mấy giờ?"))
        assertEquals(short, profile.short)
        for (text in listOf("Xuân", "Xuân Hoa", "Xuân Hoa Trần")) {
            assertEquals(normal, profile.sampling(text))
        }
        assertEquals(1.6, profile.brightness, 0.00001)
        for (option in CloneTrials.schedule(3)) {
            val stored = CloneTrials.tuning(option.sampling)
            val saved = requireNotNull(VoiceTuning.parse(JSONObject().put("tuning", stored)))
            assertEquals(option.sampling, saved.sampling("Cảm ơn."))
            assertEquals(option.sampling, saved.sampling("Chúng ta về thôi."))
        }
    }

    @Test fun measurementIgnoresVolumeAndSilence() {
        val x = FloatArray(16000) { i ->
            (0.3 * sin(2 * PI * 500 * i / 16000) + 0.03 * sin(2 * PI * 4000 * i / 16000)).toFloat()
        }
        assertEquals(-20.0, requireNotNull(VoiceBrightness.measure16k(x)), 0.1)
        val quiet = FloatArray(x.size) { x[it] * 0.2f }
        assertEquals(-20.0, requireNotNull(VoiceBrightness.measure16k(quiet)), 0.1)
        assertNull(VoiceBrightness.measure16k(FloatArray(16000)))
    }

    @Test fun brightnessIsScoredWithoutModifyingTheSelectedVoice() {
        val original = CloneTrials.Result(CloneTrials.schedule(1).first(), List(5) { 0.8 }, 512)
        val measured = CloneTrials.measureBrightness(original, -15.0, List(5) { -17.0 })
        assertEquals(VoiceBrightness.match(-15.0, -17.0), requireNotNull(measured.brightnessMatch), 0.0001)
        assertEquals(original, measured.copy(brightnessMatch = null))
        assertEquals(original, CloneTrials.measureBrightness(original, null, List(5) { -17.0 }))
        assertEquals(original, CloneTrials.measureBrightness(original, -15.0, emptyList()))
    }
}
