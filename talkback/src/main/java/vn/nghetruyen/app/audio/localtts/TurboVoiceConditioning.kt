package vn.nghetruyen.app.audio.localtts

import org.json.JSONObject
import java.nio.ByteBuffer
import java.security.MessageDigest

internal object TurboVoiceConditioning {
    const val BEST_RANGE_VERSION = 2

    data class Profile(
        val speaker: FloatArray,
        val codes: List<IntArray>,
        val originalFrames: Int,
        val identity: String,
        val isCustom: Boolean = false,
        val bestStart: Int = 0,
        val bestEnd: Int = codes.size,
        val hasBestRange: Boolean = false,
        val tuning: VoiceTuning? = null,
    )

    fun resolve(value: JSONObject, custom: Boolean): Profile {
        val vector = value.getJSONArray("speaker_emb")
        require(vector.length() == 192) { "Hồ sơ giọng không có đủ 192 chiều." }
        val speaker = FloatArray(192) { vector.getDouble(it).toFloat() }
        require(speaker.all { it.isFinite() } && speaker.any { it != 0f }) { "Vector giọng không hợp lệ." }
        val references = value.getJSONArray("codes")
        require(references.length() in 1..375) { "Độ dài tham chiếu giọng không hợp lệ." }
        val all = List(references.length()) { index ->
            val row = references.getJSONArray(index)
            require(row.length() == 16) { "Mã giọng không có đủ 16 kênh." }
            IntArray(16) { channel ->
                val token = row.get(channel)
                require(token is Int && token in 0..1023) { "Mã âm thanh giọng không hợp lệ." }
                token
            }
        }
        val tuning = VoiceTuning.parse(value)
        val codes = all
        val rangeVersion = value.optInt("best_range_v", 0)
        val rangeArray = value.optJSONArray("best_range")
        val parsedStart = if (rangeArray != null && rangeArray.length() == 2) rangeArray.optInt(0, -1) else -1
        val parsedEnd = if (rangeArray != null && rangeArray.length() == 2) rangeArray.optInt(1, -1) else -1
        val validRange = rangeVersion == BEST_RANGE_VERSION &&
            parsedStart in 0 until all.size &&
            parsedEnd in (parsedStart + 1)..all.size &&
            parsedEnd - parsedStart <= VieNeuTurboRuntime.CUSTOM_REFERENCE_FRAME_LIMIT
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update("vieneu-turbo-conditioning-v2".toByteArray(Charsets.UTF_8))
        if (tuning == null && !value.has("preset_source")) {
            digest.update(value.optString("revision").toByteArray(Charsets.UTF_8))
        }
        val buffer = ByteBuffer.allocate(4)
        fun number(value: Int) { buffer.clear(); buffer.putInt(value); digest.update(buffer.array()) }
        speaker.forEach { number(it.toRawBits()) }
        number(codes.size)
        codes.forEach { row -> row.forEach(::number) }
        return Profile(
            speaker = speaker,
            codes = codes,
            originalFrames = all.size,
            identity = digest.digest().joinToString("") { "%02x".format(it) },
            isCustom = custom || tuning != null,
            bestStart = if (validRange) parsedStart else 0,
            bestEnd = if (validRange) parsedEnd else all.size,
            hasBestRange = validRange,
            tuning = tuning,
        )
    }

    private const val SILENCE_CB0_TOKEN = 482

    /**
     * Strips leading/trailing codec silence frames (cb0 == 482) and, when a voice reference exceeds
     * [limit], chooses the earliest speech-dense window so short reference budgets (e.g. 16 frames)
     * never consist of silence.
     */
    fun selectReferenceFrames(codes: List<IntArray>, limit: Int): List<IntArray> {
        if (codes.isEmpty() || limit <= 0) return emptyList()
        val voiced = codes.filter { it[0] != SILENCE_CB0_TOKEN }
        if (voiced.size < 8) return codes.take(limit)
        return voiced.take(limit)
    }
}
