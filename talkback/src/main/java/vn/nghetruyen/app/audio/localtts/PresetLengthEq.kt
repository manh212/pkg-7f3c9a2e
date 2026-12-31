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
            -6355902410571419367L -> VoiceLengthEq(1.6, 0.0, 3.6)
            2703852338940464795L -> VoiceLengthEq(1.4, 0.0, 0.0)
            7629727456189161568L -> VoiceLengthEq(0.0, 3.0, 0.6)
            -4647317380083456892L -> VoiceLengthEq(0.0, 1.6, 1.8)
            6809916340590938105L -> VoiceLengthEq(3.6, 2.8, 0.0)
            4714803787794349197L -> VoiceLengthEq(0.0, 0.4, 1.6)
            6160088102200697682L -> VoiceLengthEq(0.0, 2.6, 0.0)
            3183684876459023341L -> VoiceLengthEq(0.0, 1.2, 1.0)
            6067155687639607166L -> VoiceLengthEq(0.0, 1.6, 3.6)
            3148958497440145454L -> VoiceLengthEq(1.6, 0.0, 3.6)
            -3747242030873108006L -> VoiceLengthEq(0.0, 0.6, 1.2)
            5712381086790081994L -> VoiceLengthEq(0.0, 0.0, 0.0)
            8233174569724121451L -> VoiceLengthEq(2.2, 0.0, 0.4)
            -8720019013495448143L -> VoiceLengthEq(0.0, 1.4, 0.4)
            -5335619780319627371L -> VoiceLengthEq(0.0, 1.2, 1.6)
            501311412832257473L -> VoiceLengthEq(0.0, 0.4, 1.4)
            -3935980180170671079L -> VoiceLengthEq(0.6, 0.0, 0.6)
            1527486567278193939L -> VoiceLengthEq(0.0, 1.4, 2.8)
            -6965681219583317256L -> VoiceLengthEq(0.0, 0.0, 3.6)
            9084831398648892853L -> VoiceLengthEq(0.0, 0.2, 1.0)
            8169761406617095529L -> VoiceLengthEq(0.8, 0.0, 1.4)
            -5479070821828050160L -> VoiceLengthEq(0.0, 2.0, 3.2)
            -2849061651870724715L -> VoiceLengthEq(1.0, 0.0, 2.8)
            else -> VoiceLengthEq.NONE
        }
    }
}
