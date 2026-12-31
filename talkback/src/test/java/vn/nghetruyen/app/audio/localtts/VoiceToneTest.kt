package vn.nghetruyen.app.audio.localtts

import kotlin.math.PI
import kotlin.math.sin
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class VoiceToneTest {
    private fun speech(hz: Int, hiss: Double) = FloatArray(96000) { i ->
        val t = i * 2.0 * PI / 48000
        (0.12 * sin(hz * t) + 0.08 * sin(520 * t) + 0.02 * sin(3200 * t) + hiss * sin(7100 * t)).toFloat()
    }

    @Test fun measurementDistinguishesSpeakersAndFallsBackOnSilence() {
        val a = requireNotNull(VoiceBalance.measure(listOf(speech(140, 0.004))) {})
        val b = requireNotNull(VoiceBalance.measure(listOf(speech(230, 0.065))) {})
        assertTrue(a.tone.warmthHz < b.tone.warmthHz)
        assertTrue(a.tone.reductionDb < b.tone.reductionDb)
        assertNull(VoiceBalance.measure(listOf(FloatArray(96000))) {})
        assertNull(VoiceBalance.measure(listOf(floatArrayOf(0.1f))) {})
        assertTrue(runCatching { VoiceBalance.measure(listOf(speech(200, 0.02))) { throw InterruptedException() } }.isFailure)
    }

    @Test fun savedProfileSurvivesTransferAndRejectsInvalidParameters() {
        val balance = VoiceBalance(VoiceTone(ratio = 2.0, reductionDb = 1.2), 0.8)
        val sampling = VoiceSampling(topK = 8)
        val raw = JSONObject().put("tuning", CloneTrials.tuning(sampling, balance))
        val saved = requireNotNull(VoiceTuning.parse(JSONObject(raw.toString())))
        assertEquals(balance.tone, saved.tone)
        assertEquals(balance.brightness, saved.brightness, 0.0001)
        for (text in listOf("I", "Xin chào", "Tôi về rồi")) assertEquals(sampling, saved.sampling(text))
        for ((key, value) in listOf("ratio" to 9, "s_max_db" to 7, "warm_hz" to 10, "version" to 2)) {
            val invalid = JSONObject(raw.toString())
            invalid.getJSONObject("tuning").getJSONObject("tone").put(key, value)
            assertTrue(runCatching { VoiceTuning.parse(invalid) }.isFailure)
        }
    }

    @Test fun shortPromptsKeepDefaultVoicesAndDetectExtraBursts() {
        val id = "preset_example"
        for (ch in listOf("i","I","o","O","y","Y","e","E","r","R","w","W")) {
            val text = VietnameseSpeechNormalizer.normalize(ch)
            assertEquals(VietnameseSpeechNormalizer.normalize(ch.lowercase()), text)
        }
        for (vowel in listOf("i","ɔ","ɛ")) {
            assertEquals(vowel, TurboAudioQuality.completePrompt("default", vowel))
            assertEquals("$vowel.", TurboAudioQuality.completePrompt(id, vowel))
            assertEquals("$vowel.", TurboAudioQuality.completePrompt("custom_example", "$vowel."))
        }
        for ((letter, symbol) in listOf('i' to "i", 'o' to "ɔ", 'e' to "ɛ", 'y' to "i")) {
            for (input in listOf(letter.toString(), letter.uppercase())) {
                assertEquals("$symbol.", TurboAudioQuality.completePrompt(id, symbol, input))
                assertEquals("ˈ${symbol}ː.", TurboAudioQuality.completePrompt(id, symbol, input,
                    mapOf((if (letter == 'y') 'i' else letter) to 3)))
            }
        }
        val one = speech(200, 0.01).copyOf(9600) + FloatArray(9600)
        assertFalse(TurboAudioQuality.needsRetry(one, "i.", 13, 5, true))
        assertTrue(TurboAudioQuality.needsRetry(one + one, "i.", 13, 10, true))
        assertTrue(TurboAudioQuality.needsRetry(one, "i.", 13, 5, false))
        assertFalse(TurboAudioQuality.guardShort("default", "i."))
        assertTrue(TurboAudioQuality.guardShort(id, "ɛ ɹˈəː2."))
    }
}
