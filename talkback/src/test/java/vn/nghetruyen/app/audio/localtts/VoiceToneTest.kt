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
        for (balance in listOf(a, b)) {
            assertEquals(0.0, balance.tone.reductionDb, 0.0)
            assertTrue(balance.tone.ratio in 2.35..3.05)
            assertTrue(balance.tone.makeupDb in 2.20..4.80)
            assertTrue(balance.brightness in 0.25..1.35)
            assertEquals(balance.tone, VoiceTone.read(balance.tone.json()))
        }
        val pcm = com.google.android.accessibility.talkback.aitts.VieNeuClarity(a.brightness, a.tone)
            .toPcm16(speech(200, 0.08))
        assertEquals(96000, pcm.size)
        assertTrue(pcm.any { it.toInt() != 0 })
        assertNull(VoiceBalance.measure(listOf(FloatArray(96000))) {})
        assertNull(VoiceBalance.measure(listOf(floatArrayOf(0.1f))) {})
        assertTrue(runCatching { VoiceBalance.measure(listOf(speech(200, 0.02))) { throw InterruptedException() } }.isFailure)
    }

    @Test fun presetToneIsOptInAndRequiresACompleteProfile() {
        val balance = VoiceBalance(VoiceTone(ratio = 2.35, reductionDb = 0.31), 1.43)
        val data = CloneTrials.tuning(VoiceSampling(), balance)
        val preset = JSONObject().put("tuning", data)
        fun parsed() = requireNotNull(VoiceTuning.parse(JSONObject(preset.toString())))
        assertFalse(parsed().applyPresetTone)
        data.put("apply_tone", true)
        assertTrue(parsed().applyPresetTone)
        assertEquals(balance.tone, parsed().tone)
        data.put("apply_tone", false)
        assertFalse(parsed().applyPresetTone)
        assertEquals(balance.tone, parsed().tone)
        data.put("apply_tone", "true")
        assertTrue(runCatching { parsed() }.isFailure)
        data.put("apply_tone", true)
        data.remove("tone")
        assertTrue(runCatching { parsed() }.isFailure)
        data.put("tone", balance.tone.json())
        data.remove("brightness_db")
        assertTrue(runCatching { parsed() }.isFailure)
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

    @Test fun packagedVoicesCompleteThreeSyllablesAndUseShortChecks() {
        for (id in listOf("Ngọc Huyền", "Đức Trí", "preset_test", "custom_test")) {
            assertTrue(TurboAudioQuality.guardShort(id, "i."))
            assertTrue(TurboAudioQuality.guardShort(id, "ma ma ma"))
            assertEquals("ma ma ma.", TurboAudioQuality.completePrompt(id, "ma ma ma"))
            assertEquals("ma ma ma!", TurboAudioQuality.completePrompt(id, "ma ma ma!"))
            assertEquals("ma ma ma ma", TurboAudioQuality.completePrompt(id, "ma ma ma ma"))
            assertFalse(TurboAudioQuality.guardShort(id, "<|emotion_2|> ma"))
            assertFalse(TurboAudioQuality.guardShort(id, "ma ma ma ma"))
        }
    }

    @Test fun verifiedPronunciationsAreBoundedAndLocalToOnePrompt() {
        val variants = JSONObject().put("i.", 3).put("ma ma ma.", 1)
        val tuning = CloneTrials.tuning(VoiceSampling())
        val raw = JSONObject().put("tuning", tuning)
        assertEquals(0L, requireNotNull(VoiceTuning.parse(raw)).variantMask("i."))
        tuning.put("short_variants", variants)
        val parsed = requireNotNull(VoiceTuning.parse(JSONObject(raw.toString())))
        assertEquals(3L shl 32, parsed.variantMask("i."))
        assertEquals(1L shl 32, parsed.variantMask("ma ma ma."))
        assertEquals(0L, parsed.variantMask("ma."))
        for (bad in listOf(JSONObject().put("i.", 16), JSONObject().put("i.", "1"),
            JSONObject().put("ma ma ma ma.", 1), JSONObject().put("<|emotion_1|> i", 2))) {
            tuning.put("short_variants", bad)
            assertTrue(runCatching { VoiceTuning.parse(raw) }.isFailure)
        }
    }

    @Test fun finalistOrderRewardsConsistencyAndShortChecks() {
        val option = CloneTrials.Option(0, VoiceSampling())
        val same = CloneTrials.Result(option, listOf(0.85, 0.85), shortChecks = 4)
        val lower = same.copy(scores = listOf(0.84, 0.84), shortChecks = 5)
        val weak = same.copy(scores = listOf(0.50, 0.50), shortChecks = 5)
        assertEquals(listOf(lower, same, weak), listOf(same, weak, lower).sortedWith(CloneTrials.playbackOrder))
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
