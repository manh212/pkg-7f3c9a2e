package vn.nghetruyen.app.audio.localtts

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceLengthEqTest {
    @Test fun oldEqMetadataCannotChangeTheChosenSampling() {
        val sampling = VoiceSampling(17, 32, 0.58f, 0.95f, 1.2f, true)
        val settings = CloneTrials.tuning(sampling)
        assertFalse(settings.has("brightness_db"))
        assertFalse(settings.has("length_eq_db"))
        val json = JSONObject().put("tuning", settings)
        val plain = requireNotNull(VoiceTuning.parse(json))
        settings.put("brightness_db", 1.6).put("length_eq_db", JSONArray("[0,0.4,3.6]"))
        val old = requireNotNull(VoiceTuning.parse(json))
        for (text in listOf("Mở!", "Cài đặt.", "Mở cài đặt.")) {
            assertEquals(sampling, old.sampling(text))
            assertEquals(plain.sampling(text), old.sampling(text))
        }
    }

    @Test fun importedLegacySettingsRemainValidated() {
        for (raw in listOf("[0,0]", "[0,0,0,0]", "[0,0,3.61]", "[-0.1,0,1]", "[0,null,1]", "[0,\"1\",1]")) {
            val settings = CloneTrials.tuning(VoiceSampling()).put("length_eq_db", JSONArray(raw))
            assertTrue(runCatching { VoiceTuning.parse(JSONObject().put("tuning", settings)) }.isFailure)
        }
    }
}
