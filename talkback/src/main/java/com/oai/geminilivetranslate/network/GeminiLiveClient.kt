package com.oai.geminilivetranslate.network

import com.oai.geminilivetranslate.core.SessionLogger
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicBoolean

/** Gemini API-only adapter of the original GeminiLiveClient; excludes the AI Studio WebView path. */
class GeminiLiveClient(
    private val apiKey: String,
    private val model: String,
    private val targetLanguage: String,
    private val echoTargetLanguage: Boolean,
    private val logger: SessionLogger,
    private val listener: Listener,
    private val resumeHandle: String? = null,
    private val maxQueuedWireBytes: Long = 512L * 1024L,
    private val operationMode: OperationMode = OperationMode.TRANSLATE,
    private val transcriptPlacement: TranscriptPlacement = TranscriptPlacement.LEGACY,
    private val voiceName: String = "",
    private val glossary: String = "",
) {
    /** LEGACY is the exact wire layout used by the original standalone integration. */
    enum class TranscriptPlacement { LEGACY, GENERATION_CONFIG }
    enum class OperationMode { TRANSLATE, TRANSCRIBE }

    interface Listener {
        fun onOpen() = Unit
        fun onSetupComplete()
        fun onText(text: String)
        fun onAudio(pcm24kMono: ByteArray)
        fun onInputTranscript(text: String) = Unit
        fun onInterimTranscript(text: String) = Unit
        fun onTurnComplete() = Unit
        fun onInterrupted() = Unit
        fun onSessionResumptionUpdate(resumable: Boolean, newHandle: String?) = Unit
        fun onGoAway(timeLeft: String?) = Unit
        fun onError(error: Throwable)
        fun onClosed(reason: String)
    }

    enum class SendResult {
        SENT,
        NOT_READY,
        BACKPRESSURED,
        CLOSED,
        FAILED,
    }

    data class BackpressureStats(
        val queuedWireBytes: Long,
        val maxObservedWireBytes: Long,
        val backpressureEvents: Long,
    )

    data class ResponseStats(
        val serverContentEvents: Long,
        val inputTranscriptEvents: Long,
        val outputTranscriptionObjects: Long,
        val outputTextEvents: Long,
        val modelTextEvents: Long,
        val textDispatchEvents: Long,
        val audioChunks: Long,
        val audioBytes: Long,
        val turnCompleteEvents: Long,
    )


    // Exception type used by the original GeminiApiLiveClient parser.
    class GeminiApiException(val code: Int, message: String) : Exception("Gemini API $code: $message")

    private val closed = AtomicBoolean(false)
    @Volatile private var apiBackend: GeminiApiLiveClient? = null

    fun connect() {
        if (closed.get()) return
        if (apiKey.isBlank()) {
            listener.onError(IllegalStateException("GEMINI_API_KEY_REQUIRED"))
            return
        }
        val backend = GeminiApiLiveClient(
            apiKey = apiKey,
            model = model,
            targetLanguage = targetLanguage,
            echoTargetLanguage = echoTargetLanguage,
            logger = logger,
            listener = listener,
            resumeHandle = resumeHandle,
            maxQueuedWireBytes = maxQueuedWireBytes,
            operationMode = operationMode,
            transcriptPlacement = transcriptPlacement,
            voiceName = voiceName,
            glossary = glossary,
        )
        apiBackend = backend
        backend.connect()
    }

    fun sendAudio(pcm16kMono: ByteArray): SendResult =
        apiBackend?.sendAudio(pcm16kMono) ?: SendResult.NOT_READY

    fun sendAudioStreamEnd(): SendResult =
        apiBackend?.sendAudioStreamEnd() ?: SendResult.NOT_READY

    fun backpressureStats(): BackpressureStats =
        apiBackend?.backpressureStats() ?: BackpressureStats(0L, 0L, 0L)

    fun responseStats(): ResponseStats =
        apiBackend?.responseStats() ?: ResponseStats(0L, 0L, 0L, 0L, 0L, 0L, 0L, 0L, 0L)

    fun close(graceful: Boolean = true) {
        if (!closed.compareAndSet(false, true)) return
        apiBackend?.close(graceful)
        apiBackend = null
    }

    companion object {
        internal fun speechConfig(voiceName: String): JSONObject = JSONObject().put(
            "voiceConfig", JSONObject().put("prebuiltVoiceConfig", JSONObject().put("voiceName", voiceName.trim()))
        )

        internal fun createSetupMessage(
            model: String,
            targetLanguage: String,
            echoTargetLanguage: Boolean,
            resumeHandle: String? = null,
            operationMode: OperationMode = OperationMode.TRANSLATE,
            transcriptPlacement: TranscriptPlacement = TranscriptPlacement.LEGACY,
            voiceName: String = "",
            glossary: String = "",
        ): String {
            val setup = JSONObject()
                .put("model", "models/${model.trim().removePrefix("models/")}")
            if (operationMode == OperationMode.TRANSCRIBE) {
                setup.put(
                    "generationConfig",
                    JSONObject().put("responseModalities", JSONArray().put("TEXT")),
                )
                setup.put(
                    "inputAudioTranscription",
                    JSONObject().put("languageCodes", JSONArray()),
                )
            } else {
                val translationConfig = JSONObject()
                    .put("targetLanguageCode", targetLanguage)
                    .put("echoTargetLanguage", echoTargetLanguage)
                setup.put(
                    "generationConfig",
                    JSONObject()
                        .put("responseModalities", JSONArray().put("AUDIO"))
                        .put("translationConfig", translationConfig)
                        .apply {
                            if (transcriptPlacement == TranscriptPlacement.GENERATION_CONFIG) {
                                put("outputAudioTranscription", JSONObject())
                            }
                        },
                )
                if (voiceName.isNotBlank()) {
                    setup.getJSONObject("generationConfig").put("speechConfig", speechConfig(voiceName))
                }
                if (glossary.isNotBlank()) {
                    val terms = glossary.trim().take(2000)
                    val part = JSONObject().put("text", "Apply these translation terms and preferences: " + terms)
                    setup.put("systemInstruction", JSONObject().put("parts", JSONArray().put(part)))
                }
                if (transcriptPlacement == TranscriptPlacement.LEGACY) {
                    // Preserve the layout previously used by the working standalone feature.
                    setup.put("outputAudioTranscription", JSONObject())
                }
                setup.put(
                    "contextWindowCompression",
                    JSONObject().put("slidingWindow", JSONObject()),
                )
                resumeHandle?.trim()?.takeIf(String::isNotBlank)?.let { handle ->
                    setup.put("sessionResumption", JSONObject().put("handle", handle))
                }
            }
            return JSONObject().put("setup", setup).toString()
        }


    }
}
