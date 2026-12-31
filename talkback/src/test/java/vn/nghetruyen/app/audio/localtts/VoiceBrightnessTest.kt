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
        val tuning = CloneTrials.tuning(normal, 1.6).put("short_text", CloneTrials.tuning(short).put("max_words", 2))
        val profile = requireNotNull(VoiceTuning.parse(JSONObject().put("tuning", tuning)))
        assertEquals(normal, profile.sampling("Chiều nay mẹ về lúc mấy giờ?"))
        assertEquals(short, profile.sampling("Cảm ơn."))
        assertEquals(1.6, profile.brightness, 0.00001)
        for (option in CloneTrials.schedule(3)) {
            val stored = CloneTrials.tuning(option.sampling, 0.8)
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

    @Test fun rechecksEveryPromptAndKeepsTheWinningSampling() {
        val original = CloneTrials.Result(CloneTrials.schedule(1).first(), List(5) { 0.8 }, 512)
        val checked = mutableListOf<String>()
        val balanced = CloneTrials.balance(original, -15.0, List(5) { -17.0 }) { gain, text ->
            if (gain == 1.2) checked.add(text)
            when {
                gain == 1.6 && text == "Cảm ơn." -> null
                gain == 1.4 -> 0.71 to -15.0
                else -> 0.8 to (-17.0 + gain)
            }
        }
        assertEquals(1.2, balanced.brightnessDb, 0.0001)
        assertEquals(original.option, balanced.option)
        assertEquals(512, balanced.attempts)
        assertEquals(CloneTrials.screening + CloneTrials.validation, checked)
        assertTrue(requireNotNull(balanced.brightnessMatch) > VoiceBrightness.match(-15.0, -17.0))
        val untouched = CloneTrials.balance(original, -20.0, List(5) { -17.0 }) { _, _ -> error("Unexpected boost") }
        assertEquals(0.0, untouched.brightnessDb, 0.0)
    }
}
