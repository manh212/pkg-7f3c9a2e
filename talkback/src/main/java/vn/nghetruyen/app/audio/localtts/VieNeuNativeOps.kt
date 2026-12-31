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

    fun hasIndependentCodecPool(): Boolean {
        if (!isLoaded) return false
        return runCatching { nativeHasIndependentCodecPool() }.getOrDefault(false)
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

    fun createAcousticEngine(onnxPath: String): Long {
        if (!isLoaded || onnxPath.isEmpty()) return 0L
        return runCatching { nativeCreateAcousticEngine(onnxPath) }.getOrDefault(0L)
    }

    fun destroyAcousticEngine(handle: Long) {
        if (handle != 0L && isLoaded) runCatching { nativeDestroyAcousticEngine(handle) }
    }

    fun acousticMaxCodebooks(handle: Long): Int {
        if (handle == 0L || !isLoaded) return 0
        return runCatching { nativeAcousticMaxCodebooks(handle) }.getOrDefault(0)
    }

    fun acousticEngineMode(handle: Long): String {
        if (handle == 0L || !isLoaded) return "onnx"
        return runCatching { nativeAcousticEngineMode(handle) }.getOrDefault("onnx")
    }

    fun generateFrame(
        acousticHandle: Long,
        headBankHandle: Long,
        globalHidden: FloatArray,
        speechStartEmb: FloatArray,
        audioEmb: ByteBuffer?,
        textEmb: ByteBuffer?,
        speechEndId: Int,
        audioVocab: Int,
        codebooks: Int,
        draws: DoubleArray,
        historiesFlat: IntArray,
        ringBufFlat: IntArray,
        ringPos: IntArray,
        ringSize: IntArray,
        outCodes: IntArray,
        penalty: Float = 1.2f,
        temp: Float = 0.8f,
        topK: Int = 25,
        topP: Float = 0.95f,
        tuned: Boolean = false,
    ): Boolean? {
        if (acousticHandle == 0L || headBankHandle == 0L || !isLoaded || audioEmb == null || !audioEmb.isDirect) return null
        val safeText = if (textEmb != null && textEmb.isDirect) textEmb else null
        val res = runCatching {
            nativeGenerateFrame(
                acousticHandle,
                headBankHandle,
                globalHidden,
                speechStartEmb,
                audioEmb,
                safeText,
                speechEndId,
                audioVocab,
                codebooks,
                draws,
                historiesFlat,
                ringBufFlat,
                ringPos,
                ringSize,
                penalty,
                temp,
                topK,
                topP,
                tuned,
                outCodes,
            )
        }.getOrDefault(-1)
        return when (res) {
            0 -> false
            1 -> true
            else -> null
        }
    }

    fun createBackboneEngine(decodeOnnxPath: String, sharedDataPath: String = ""): Long {
        if (!isLoaded || decodeOnnxPath.isEmpty()) return 0L
        return runCatching { nativeCreateBackboneEngine(decodeOnnxPath, sharedDataPath) }.getOrDefault(0L)
    }

    fun destroyBackboneEngine(handle: Long) {
        if (handle != 0L && isLoaded) runCatching { nativeDestroyBackboneEngine(handle) }
    }

    fun backboneEngineMode(handle: Long): String {
        if (handle == 0L || !isLoaded) return "onnx"
        return runCatching { nativeBackboneEngineMode(handle) }.getOrDefault("onnx")
    }

    fun backbonePrefill(handle: Long, prompt: FloatArray, promptLen: Int, outHidden: FloatArray): Boolean {
        if (handle == 0L || !isLoaded) return false
        return runCatching { nativeBackbonePrefill(handle, prompt, promptLen, outHidden) }.getOrDefault(false)
    }

    fun backboneDecodeStep(handle: Long, token: FloatArray, pos: Int, outHidden: FloatArray): Boolean {
        if (handle == 0L || !isLoaded) return false
        return runCatching { nativeBackboneDecodeStep(handle, token, pos, outHidden) }.getOrDefault(false)
    }

    fun createCodecEngine(onnxPath: String): Long {
        if (!isLoaded || onnxPath.isEmpty()) return 0L
        return runCatching { nativeCreateCodecEngine(onnxPath) }.getOrDefault(0L)
    }

    fun destroyCodecEngine(handle: Long) {
        if (handle != 0L && isLoaded) runCatching { nativeDestroyCodecEngine(handle) }
    }

    fun codecEngineMode(handle: Long): String {
        if (handle == 0L || !isLoaded) return "onnx"
        return runCatching { nativeCodecEngineMode(handle) }.getOrDefault("onnx")
    }

    fun codecDecode(handle: Long, codes: IntArray, numFrames: Int, codebooks: Int, outMono: FloatArray): Boolean {
        if (handle == 0L || !isLoaded) return false
        return runCatching { nativeCodecDecode(handle, codes, numFrames, codebooks, outMono) }.getOrDefault(false)
    }

    fun codecResetStream(handle: Long) {
        if (handle != 0L && isLoaded) runCatching { nativeCodecResetStream(handle) }
    }

    fun codecDecodeStream(
        handle: Long,
        codes: IntArray,
        numFrames: Int,
        codebooks: Int,
        outMono: FloatArray,
        useFastPool: Boolean = false,
    ): Boolean {
        if (handle == 0L || !isLoaded) return false
        return runCatching {
            nativeCodecDecodeStream(handle, codes, numFrames, codebooks, outMono, useFastPool)
        }.getOrDefault(false)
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
    @JvmStatic private external fun nativeHasIndependentCodecPool(): Boolean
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
    @JvmStatic private external fun nativeCreateAcousticEngine(onnxPath: String): Long
    @JvmStatic private external fun nativeDestroyAcousticEngine(handle: Long)
    @JvmStatic private external fun nativeAcousticMaxCodebooks(handle: Long): Int
    @JvmStatic private external fun nativeAcousticEngineMode(handle: Long): String
    @JvmStatic private external fun nativeGenerateFrame(
        acousticHandle: Long,
        headBankHandle: Long,
        globalHidden: FloatArray,
        speechStartEmb: FloatArray,
        audioEmb: ByteBuffer,
        textEmb: ByteBuffer?,
        speechEndId: Int,
        audioVocab: Int,
        codebooks: Int,
        draws: DoubleArray,
        historiesFlat: IntArray,
        ringBufFlat: IntArray,
        ringPos: IntArray,
        ringSize: IntArray,
        penalty: Float,
        temp: Float,
        topK: Int,
        topP: Float,
        tuned: Boolean,
        outCodes: IntArray,
    ): Int
    @JvmStatic private external fun nativeCreateBackboneEngine(decodeOnnxPath: String, sharedDataPath: String): Long
    @JvmStatic private external fun nativeDestroyBackboneEngine(handle: Long)
    @JvmStatic private external fun nativeBackboneEngineMode(handle: Long): String
    @JvmStatic private external fun nativeBackbonePrefill(handle: Long, prompt: FloatArray, promptLen: Int, outHidden: FloatArray): Boolean
    @JvmStatic private external fun nativeBackboneDecodeStep(handle: Long, token: FloatArray, pos: Int, outHidden: FloatArray): Boolean
    @JvmStatic private external fun nativeCreateCodecEngine(onnxPath: String): Long
    @JvmStatic private external fun nativeDestroyCodecEngine(handle: Long)
    @JvmStatic private external fun nativeCodecEngineMode(handle: Long): String
    @JvmStatic private external fun nativeCodecDecode(handle: Long, codes: IntArray, numFrames: Int, codebooks: Int, outMono: FloatArray): Boolean
    @JvmStatic private external fun nativeCodecResetStream(handle: Long)
    @JvmStatic private external fun nativeCodecDecodeStream(
        handle: Long,
        codes: IntArray,
        numFrames: Int,
        codebooks: Int,
        outMono: FloatArray,
        useFastPool: Boolean,
    ): Boolean
    @JvmStatic private external fun nativeOpenGguf(path: String, maxThreads: Int): Long
    @JvmStatic private external fun nativeCloseGguf(handle: Long)
    @JvmStatic private external fun nativeGgufSummary(handle: Long): String
    @JvmStatic private external fun nativeRequestCancel(handle: Long)
    @JvmStatic private external fun nativeClearCancel(handle: Long)
    @JvmStatic private external fun nativeIsCancelled(handle: Long): Boolean
}
