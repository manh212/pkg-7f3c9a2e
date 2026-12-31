package vn.nghetruyen.app.audio.localtts

import org.json.JSONObject

internal data class VoiceSampling(
    val style: Int = 16,
    val topK: Int = 25,
    val temperature: Float = 0.8f,
    val topP: Float = 0.95f,
    val penalty: Float = 1.2f,
    val useReference: Boolean = true,
)

internal data class VoiceTuning(
    val normal: VoiceSampling,
    val short: VoiceSampling?,
    val brightness: Double,
) {
    private fun count(text: String) = words.findAll(text).take(3).count()

    fun sampling(text: String): VoiceSampling =
        if (short != null && count(text) in 1..2) short else normal

    companion object {
        private val words = Regex("[\\p{L}\\p{M}\\p{N}]+")
        private fun number(value: JSONObject, key: String, range: ClosedFloatingPointRange<Double>): Double {
            val field = value.get(key) as? Number ?: error("Cấu hình giọng không hợp lệ.")
            return field.toDouble().also { require(it in range) }
        }

        private fun read(value: JSONObject): VoiceSampling {
            val style = value.get("style_token_id")
            val k = value.get("top_k")
            require(style is Int && style in 16..18 && k is Int && k in 1..64)
            return VoiceSampling(style, k, number(value, "temperature", 0.1..1.5).toFloat(),
                number(value, "top_p", 0.1..1.0).toFloat(),
                number(value, "repetition_penalty", 1.0..2.0).toFloat(),
                value.get("use_ref_codes") as Boolean)
        }

        fun parse(voice: JSONObject): VoiceTuning? {
            if (!voice.has("tuning")) return null
            val value = voice.getJSONObject("tuning")
            val short = if (value.has("short_text")) value.getJSONObject("short_text").let {
                require(it.get("max_words") == 2 && !it.has("short_text"))
                read(it)
            } else null
            val gain = if (value.has("brightness_db")) number(value, "brightness_db", 0.0..1.6) else 0.0
            if (value.has("length_eq_db")) {
                val legacy = value.getJSONArray("length_eq_db")
                require(legacy.length() == 3)
                for (i in 0..2) require((legacy.get(i) as Number).toDouble() in 0.0..3.6)
            }
            return VoiceTuning(read(value), short, gain)
        }
    }
}
