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
        var start = 0
        var end = codes.size
        while (start < end && codes[start][0] == SILENCE_CB0_TOKEN) start++
        while (end > start && codes[end - 1][0] == SILENCE_CB0_TOKEN) end--
        if (start >= end) return codes.take(limit)
        val trimmed = if (start == 0 && end == codes.size) codes else codes.subList(start, end)
        if (trimmed.size <= limit) return trimmed

        fun silCount(offset: Int, window: Int): Int {
            val stop = minOf(trimmed.size, offset + window)
            var count = 0
            for (i in offset until stop) if (trimmed[i][0] == SILENCE_CB0_TOKEN) count++
            return count
        }

        val probe = minOf(32, limit)
        if (silCount(0, probe) == 0) return trimmed.take(limit)

        val maxOffset = trimmed.size - limit
        var bestOffset = 0
        var bestShort = silCount(0, minOf(16, limit))
        var bestProbe = silCount(0, probe)
        var bestFull = silCount(0, limit)
        for (offset in 1..maxOffset) {
            if (trimmed[offset][0] == SILENCE_CB0_TOKEN) continue
            val sShort = silCount(offset, minOf(16, limit))
            if (sShort > bestShort) continue
            val sProbe = silCount(offset, probe)
            if (sShort == bestShort && sProbe > bestProbe) continue
            val sFull = silCount(offset, limit)
            if (sShort < bestShort || sProbe < bestProbe || sFull < bestFull) {
                bestOffset = offset
                bestShort = sShort
                bestProbe = sProbe
                bestFull = sFull
                if (bestFull == 0) break
            }
        }
        return trimmed.subList(bestOffset, bestOffset + limit)
    }
}
