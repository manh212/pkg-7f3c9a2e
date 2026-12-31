package vn.nghetruyen.app.audio.localtts

import java.nio.ByteBuffer
import java.security.MessageDigest
import org.json.JSONObject

internal object PresetLengthEq {
    fun lookup(voice: JSONObject, normal: VoiceSampling, short: VoiceSampling?, gain: Double): VoiceLengthEq {
        val speaker = voice.optJSONArray("speaker_emb") ?: return VoiceLengthEq.NONE
        if (speaker.length() != 192) return VoiceLengthEq.NONE
        val bytes = ByteBuffer.allocate(4 + 24 * (if (short == null) 1 else 2) + 192 * 4)
        bytes.putFloat(gain.toFloat())
        for (settings in listOfNotNull(normal, short)) {
            bytes.putInt(settings.style).putInt(settings.topK).putFloat(settings.temperature)
                .putFloat(settings.topP).putFloat(settings.penalty).putInt(if (settings.useReference) 1 else 0)
        }
        for (i in 0 until speaker.length()) bytes.putFloat(speaker.optDouble(i).toFloat())
        val key = MessageDigest.getInstance("SHA-256").digest(bytes.array())
        return when (ByteBuffer.wrap(key).long) {
            -6355902410571419367L -> VoiceLengthEq(1.3, 0.0, 3.6)
            2703852338940464795L -> VoiceLengthEq(3.3, 0.0, 1.6)
            7629727456189161568L -> VoiceLengthEq(0.7, 2.3, 0.0)
            -4647317380083456892L -> VoiceLengthEq(0.0, 2.9, 1.3)
            6809916340590938105L -> VoiceLengthEq(3.2, 2.9, 0.0)
            4714803787794349197L -> VoiceLengthEq(0.0, 0.3, 0.8)
            6160088102200697682L -> VoiceLengthEq(0.0, 2.0, 0.0)
            3183684876459023341L -> VoiceLengthEq(0.1, 0.0, 1.1)
            6067155687639607166L -> VoiceLengthEq(0.0, 1.7, 3.6)
            3148958497440145454L -> VoiceLengthEq(0.6, 0.0, 2.5)
            -3747242030873108006L -> VoiceLengthEq(0.0, 0.4, 1.0)
            5712381086790081994L -> VoiceLengthEq(0.7, 0.0, 0.3)
            8233174569724121451L -> VoiceLengthEq(2.3, 0.0, 0.5)
            -8720019013495448143L -> VoiceLengthEq(0.0, 2.8, 2.2)
            -5335619780319627371L -> VoiceLengthEq(0.0, 1.6, 1.3)
            501311412832257473L -> VoiceLengthEq(0.2, 0.0, 1.7)
            -3935980180170671079L -> VoiceLengthEq(0.2, 0.0, 0.4)
            1527486567278193939L -> VoiceLengthEq(0.0, 1.5, 3.2)
            -6965681219583317256L -> VoiceLengthEq(1.1, 0.0, 3.6)
            9084831398648892853L -> VoiceLengthEq(1.7, 0.0, 3.6)
            8169761406617095529L -> VoiceLengthEq(1.7, 0.0, 3.3)
            -5479070821828050160L -> VoiceLengthEq(0.0, 0.1, 1.6)
            -2849061651870724715L -> VoiceLengthEq(0.3, 0.0, 2.2)
            else -> VoiceLengthEq.NONE
        }
    }
}
