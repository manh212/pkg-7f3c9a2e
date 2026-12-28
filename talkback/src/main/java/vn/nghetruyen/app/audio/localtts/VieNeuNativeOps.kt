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

    fun createHeadBank(
        textEmb: ByteBuffer?,
        audioEmb: ByteBuffer?,
        textVocab: Int,
        audioVocab: Int,
        codebooks: Int,
        hidden: Int,
    ): Long {
        if (!isLoaded || textEmb == null || audioEmb == null || !textEmb.isDirect || !audioEmb.isDirect) return 0L
        return runCatching {
            nativeCreateHeadBank(textEmb, audioEmb, textVocab, audioVocab, codebooks, hidden)
        }.getOrDefault(0L)
    }

    fun destroyHeadBank(handle: Long) {
        if (handle != 0L && isLoaded) runCatching { nativeDestroyHeadBank(handle) }
    }

    fun projectAndSampleAudio(
        handle: Long,
        channel: Int,
        hidden: FloatArray,
        history: IntArray,
        draw: Double,
        penalty: Float = 1.2f,
        temp: Float = 0.8f,
        topK: Int = 25,
        topP: Float = 0.95f,
    ): Int? {
        if (handle == 0L || !isLoaded) return null
        val token = runCatching {
            nativeProjectAndSampleAudio(handle, channel, hidden, history, draw, penalty, temp, topK, topP)
        }.getOrDefault(-1)
        return if (token >= 0) token else null
    }

    fun isSpeechEnd(
        handle: Long,
        slot: FloatArray,
        textEmb: ByteBuffer?,
        speechEndId: Int,
    ): Boolean? {
        if (handle == 0L || !isLoaded) return null
        val safeText = if (textEmb != null && textEmb.isDirect) textEmb else null
        return runCatching {
            nativeIsSpeechEnd(handle, slot, safeText, speechEndId)
        }.getOrNull()
    }

    fun openGguf(path: String, maxThreads: Int = 4): Long {
        if (!isLoaded) return 0L
        return runCatching { nativeOpenGguf(path, maxThreads) }.getOrDefault(0L)
    }

    fun closeGguf(handle: Long) {
        if (handle != 0L && isLoaded) runCatching { nativeCloseGguf(handle) }
    }

    fun ggufSummary(handle: Long): String {
        if (handle == 0L || !isLoaded) return "open=0"
        return runCatching { nativeGgufSummary(handle) }.getOrDefault("open=0")
    }

    fun requestCancel(handle: Long) {
        if (handle != 0L && isLoaded) runCatching { nativeRequestCancel(handle) }
    }

    fun clearCancel(handle: Long) {
        if (handle != 0L && isLoaded) runCatching { nativeClearCancel(handle) }
    }

    fun isCancelled(handle: Long): Boolean =
        handle != 0L && isLoaded && runCatching { nativeIsCancelled(handle) }.getOrDefault(false)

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
    @JvmStatic private external fun nativeCreateHeadBank(
        textEmb: ByteBuffer,
        audioEmb: ByteBuffer,
        textVocab: Int,
        audioVocab: Int,
        codebooks: Int,
        hidden: Int,
    ): Long
    @JvmStatic private external fun nativeDestroyHeadBank(handle: Long)
    @JvmStatic private external fun nativeProjectAndSampleAudio(
        handle: Long,
        channel: Int,
        hidden: FloatArray,
        history: IntArray,
        draw: Double,
        penalty: Float,
        temp: Float,
        topK: Int,
        topP: Float,
    ): Int
    @JvmStatic private external fun nativeIsSpeechEnd(
        handle: Long,
        slot: FloatArray,
        textEmb: ByteBuffer?,
        speechEndId: Int,
    ): Boolean
    @JvmStatic private external fun nativeOpenGguf(path: String, maxThreads: Int): Long
    @JvmStatic private external fun nativeCloseGguf(handle: Long)
    @JvmStatic private external fun nativeGgufSummary(handle: Long): String
    @JvmStatic private external fun nativeRequestCancel(handle: Long)
    @JvmStatic private external fun nativeClearCancel(handle: Long)
    @JvmStatic private external fun nativeIsCancelled(handle: Long): Boolean
}
