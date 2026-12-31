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
    val tone: VoiceTone = VoiceTone(),
    val vowels: Map<Char, Int> = emptyMap(),
    val shortVariants: Map<String, Int> = emptyMap(),
    val applyPresetTone: Boolean = false,
) {
    // Validate legacy short_text on import, but keep a single sampling profile at playback.
    @Suppress("UNUSED_PARAMETER")
    fun sampling(text: String): VoiceSampling = normal

    fun variantMask(phones: String): Long = (shortVariants[phones.trim()] ?: 0).toLong() shl 32

    companion object {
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
            val gain = if (value.has("brightness_db")) number(value, "brightness_db", 0.0..1.6) else 1.6
            if (value.has("length_eq_db")) {
                val legacy = value.getJSONArray("length_eq_db")
                require(legacy.length() == 3)
                for (i in 0..2) require((legacy.get(i) as Number).toDouble() in 0.0..3.6)
            }
            val tone = if (value.has("tone")) VoiceTone.read(value.getJSONObject("tone")) else VoiceTone()
            val vowels = mutableMapOf<Char, Int>()
            if (value.has("vowels")) {
                val variants = value.getJSONObject("vowels")
                for (key in variants.keys()) {
                    val mode = variants.get(key)
                    require(key.length == 1 && key[0] in "ioe" && mode is Int && mode in 0..3)
                    vowels[key[0]] = mode
                }
            }
            val selected = mutableMapOf<String, Int>()
            if (value.has("short_variants")) {
                val variants = value.getJSONObject("short_variants")
                require(variants.length() <= 64)
                for (key in variants.keys()) {
                    val index = variants.get(key)
                    require(key.length in 1..96 && key == key.trim() && key.none { it.isISOControl() })
                    require(!key.contains("<|") && TurboAudioQuality.syllables(key) in 1..3)
                    require(index is Int && index in 1..15)
                    selected[key] = index
                }
            }
            val enabled = if (value.has("apply_tone")) {
                val flag = value.get("apply_tone")
                require(flag is Boolean)
                require(!flag || (value.has("tone") && value.has("brightness_db")))
                flag
            } else false
            return VoiceTuning(read(value), short, gain, tone, vowels, selected, enabled)
        }
    }
}
