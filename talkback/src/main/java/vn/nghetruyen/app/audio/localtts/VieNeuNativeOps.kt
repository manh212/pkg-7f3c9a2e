package vn.nghetruyen.app.audio.localtts

import java.nio.ByteBuffer

internal object VieNeuNativeOps {
    @Volatile private var loadAttempted = false
    @Volatile private var loaded = false
    @Volatile private var cachedCaps: String? = null

    val isLoaded: Boolean
        get() {
            if (loaded) return true
            if (loadAttempted) return false
            synchronized(this) {
                if (loaded) return true
                if (loadAttempted) return false
                loadAttempted = true
                loaded = try {
                    System.loadLibrary("vieneu_turbo_jni")
                    true
                } catch (_: Throwable) {
                    false
                }
                return loaded
            }
        }

    fun cpuCaps(): String {
        if (!isLoaded) return "JVM"
        return cachedCaps ?: synchronized(this) {
            cachedCaps ?: runCatching { nativeCpuCaps() }.getOrDefault("UNKNOWN").also { cachedCaps = it }
        }
    }

    fun embedInto(
        textEmb: ByteBuffer?,
        audioEmb: ByteBuffer?,
        textId: Int,
        codes: IntArray?,
        audioPad: Int,
        audioVocab: Int,
        hidden: Int,
        anchor: FloatArray,
        out: FloatArray,
        outOffset: Int = 0,
    ): Boolean {
        if (!isLoaded || textEmb == null || !textEmb.isDirect) return false
        val safeAudio = if (audioEmb != null && audioEmb.isDirect) audioEmb else null
        return runCatching {
            nativeEmbedInto(textEmb, safeAudio, textId, codes, audioPad, audioVocab, hidden, anchor, out, outOffset)
        }.getOrDefault(false)
    }

    fun sampleTopKP(
        logits: FloatArray,
        history: IntArray,
        draw: Double,
        penalty: Float = 1.2f,
        temp: Float = 0.8f,
        topK: Int = 25,
        topP: Float = 0.95f,
    ): Int? {
        if (!isLoaded) return null
        return runCatching {
            nativeSampleTopKP(logits, history, draw, penalty, temp, topK, topP)
        }.getOrNull()
    }

    fun planarToMonoBytes(
        src: ByteBuffer?,
        channels: Int,
        stride: Int,
        length: Int,
        out: FloatArray,
    ): Boolean {
        if (!isLoaded || src == null || !src.isDirect) return false
        return runCatching {
            nativePlanarToMono(src, channels, stride, length, out)
        }.getOrDefault(false)
    }

    @JvmStatic private external fun nativeCpuCaps(): String
    @JvmStatic private external fun nativeEmbedInto(
        textEmb: ByteBuffer,
        audioEmb: ByteBuffer?,
        textId: Int,
        codes: IntArray?,
        audioPad: Int,
        audioVocab: Int,
        hidden: Int,
        anchor: FloatArray,
        out: FloatArray,
        outOffset: Int,
    ): Boolean
    @JvmStatic private external fun nativeSampleTopKP(
        logits: FloatArray,
        history: IntArray,
        draw: Double,
        penalty: Float,
        temp: Float,
        topK: Int,
        topP: Float,
    ): Int
    @JvmStatic private external fun nativePlanarToMono(
        src: ByteBuffer,
        channels: Int,
        stride: Int,
        length: Int,
        out: FloatArray,
    ): Boolean
}
