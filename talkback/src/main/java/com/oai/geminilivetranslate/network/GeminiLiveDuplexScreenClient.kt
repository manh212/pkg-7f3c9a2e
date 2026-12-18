package com.oai.geminilivetranslate.network

import com.google.android.accessibility.talkback.livescreencontrol.LiveControlTrace
import android.os.SystemClock
import com.oai.geminilivetranslate.core.ScreenControlProtocol
import com.oai.geminilivetranslate.core.SessionLogger
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONArray
import org.json.JSONObject
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

class GeminiLiveDuplexScreenClient(
    private val apiKey: String,
    private val outputLanguage: String,
    private val logger: SessionLogger,
    private val listener: Listener,
    private val systemPrompt: String? = null,
    private val voiceName: String? = null,
    private val voiceLanguage: String = DEFAULT_VOICE_LANGUAGE,
    private val thinkingLevel: String = DEFAULT_THINKING_LEVEL,
    private val screenControlEnabled: Boolean = true,
    private val maxQueuedWireBytes: Long = DEFAULT_MAX_QUEUED_WIRE_BYTES,
) {
    interface Listener {
        fun onSetupComplete()
        fun onAudio(pcm24kMono: ByteArray)
        fun onTranscript(text: String)
        fun onUserSpeech(text: String)
        fun onDisconnect()
        fun onTurnComplete() = Unit
        fun onInterrupted() = Unit
        fun onToolCall(callId: String, name: String, args: JSONObject) = Unit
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

    private val explicitlyClosed = AtomicBoolean(false)
    private val terminalDelivered = AtomicBoolean(false)
    private val setupComplete = AtomicBoolean(false)
    private val reconnectRequested = AtomicBoolean(false)
    private val generationSeq = AtomicLong(0L)
    private val lastFrameSentAtMs = AtomicLong(0L)
    private val lastAudioSentAtMs = AtomicLong(0L)
    private val nextKeepaliveDeadlineMs = AtomicLong(0L)
    private val activeWebSocket = AtomicReference<WebSocket?>(null)
    private val interactionIdRef = AtomicReference<String?>(null)
    private val transcriptSources = ConcurrentHashMap<String, String>()
    private val unknownEvents = AtomicLong()
    private val nativeCalls = AtomicLong()

    @Volatile private var keepaliveFuture: ScheduledFuture<*>? = null

    private val scheduler: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { runnable ->
        Thread(runnable, "MeridianLiveDuplexKeepalive").apply { isDaemon = true }
    }

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        .build()

    fun connect() {
        if (explicitlyClosed.get()) return
        openSocket(resumeInteractionId = null, reason = "initial")
    }

    fun sendAudioChunk(pcm16kMono: ByteArray): SendResult {
        if (explicitlyClosed.get()) return SendResult.CLOSED
        if (pcm16kMono.isEmpty()) return SendResult.SENT
        if (!setupComplete.get()) return SendResult.NOT_READY
        val ws = activeWebSocket.get() ?: return SendResult.NOT_READY
        if (ws.queueSize() > maxQueuedWireBytes) return SendResult.BACKPRESSURED
        val payload = JSONObject()
            .put("event_type", "input.audio.append")
            .put("data", Base64.getEncoder().encodeToString(pcm16kMono))
            .toString()
        return if (ws.send(payload)) {
            lastAudioSentAtMs.set(SystemClock.elapsedRealtime())
            SendResult.SENT
        } else {
            SendResult.FAILED
        }
    }

    fun sendToolResponse(callId: String, name: String, response: JSONObject): SendResult {
        if (explicitlyClosed.get()) return SendResult.CLOSED
        if (!setupComplete.get()) return SendResult.NOT_READY
        val ws = activeWebSocket.get() ?: return SendResult.NOT_READY
        val payload = toolResult(callId, name, response)
        return if (ws.send(payload)) SendResult.SENT else SendResult.FAILED
    }

    fun sendVideoFrame(jpeg: ByteArray): SendResult {
        if (explicitlyClosed.get()) return SendResult.CLOSED
        if (jpeg.isEmpty()) return SendResult.SENT
        if (!setupComplete.get()) return SendResult.NOT_READY
        return sendFrame(jpeg)
    }

    fun close(graceful: Boolean = true) {
        if (!explicitlyClosed.compareAndSet(false, true)) return
        setupComplete.set(false)
        stopLoops()
        val ws = activeWebSocket.getAndSet(null)
        if (graceful && ws != null) {
            runCatching { ws.send(JSONObject().put("event_type", "interaction.complete").toString()) }
            ws.close(1000, "client stop")
        } else {
            ws?.cancel()
        }
        scheduler.shutdownNow()
        httpClient.dispatcher().executorService().shutdown()
        httpClient.connectionPool().evictAll()
    }

    private fun openSocket(resumeInteractionId: String?, reason: String) {
        if (explicitlyClosed.get()) return
        val generation = generationSeq.incrementAndGet()
        val request = Request.Builder()
            .url(ENDPOINT_URL)
            .header("x-goog-api-key", apiKey)
            .build()
        logger.log(2, TAG, "Mở Duplex 1 WebSocket generation=$generation reason=$reason")

        val ws = httpClient.newWebSocket(
            request,
            object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    if (explicitlyClosed.get() || generation != generationSeq.get()) {
                        webSocket.cancel()
                        return
                    }
                    activeWebSocket.set(webSocket)
                    val payload = if (resumeInteractionId.isNullOrBlank()) {
                        createInteractionMessage(
                            outputLanguage = outputLanguage,
                            customPrompt = systemPrompt,
                            voiceName = voiceName,
                            voiceLanguage = voiceLanguage,
                            thinkingLevel = thinkingLevel,
                            screenControlEnabled = screenControlEnabled,
                        )
                    } else {
                        JSONObject()
                            .put("event_type", "interaction.connect")
                            .put("id", resumeInteractionId)
                            .toString()
                    }
                    val offered = if (screenControlEnabled && resumeInteractionId.isNullOrBlank()) ScreenControlProtocol.names.size else 0
                    LiveControlTrace.event("duplex setup declared=$offered resume=${!resumeInteractionId.isNullOrBlank()}")
                    if (!webSocket.send(payload)) {
                        deliverError(IllegalStateException("Không gửi được yêu cầu khởi tạo Duplex 1"))
                    }
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    if (!explicitlyClosed.get() && generation == generationSeq.get()) handleServerEvent(text)
                }

                override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                    if (!explicitlyClosed.get() && generation == generationSeq.get()) handleServerEvent(bytes.utf8())
                }

                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    webSocket.close(code, reason)
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    if (generation != generationSeq.get()) return
                    stopLoops()
                    if (explicitlyClosed.get()) {
                        deliverClosed(reason)
                        return
                    }
                    val resumeId = interactionIdRef.get()
                    if (reconnectRequested.getAndSet(false) && !resumeId.isNullOrBlank()) {
                        openSocket(resumeInteractionId = resumeId, reason = "requires_reconnection")
                        return
                    }
                    deliverClosed(reason.ifBlank { "closed" })
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    if (generation != generationSeq.get() || explicitlyClosed.get()) return
                    stopLoops()
                    deliverError(t)
                }
            },
        )
        activeWebSocket.set(ws)
    }

    private fun handleServerEvent(raw: String) {
        val json = runCatching { JSONObject(raw) }.getOrNull() ?: run {
            LiveControlTrace.event("duplex invalid_json")
            return
        }
        val eventType = json.optString("event_type")
        if (eventType.isBlank() && json.has("error")) {
            val errObj = json.optJSONObject("error")
            val message = errObj?.optString("message").orEmpty().ifBlank { raw.take(240) }
            stopLoops()
            deliverError(IllegalStateException(message))
            return
        }
        when (eventType) {
            "interaction.created" -> {
                LiveControlTrace.event("duplex rx=interaction.created")
                json.optString("interaction_id").takeIf(String::isNotBlank)?.let { interactionIdRef.set(it) }
                reconnectRequested.set(false)
                val firstReady = setupComplete.compareAndSet(false, true)
                startLoops()
                if (firstReady) listener.onSetupComplete()
            }
            "interaction.connected" -> {
                LiveControlTrace.event("duplex rx=interaction.connected")
                reconnectRequested.set(false)
                val firstReady = setupComplete.compareAndSet(false, true)
                startLoops()
                if (firstReady) listener.onSetupComplete()
            }
            "output.audio.append" -> {
                val data = json.optString("data")
                if (data.isNotBlank()) {
                    val pcm = runCatching { Base64.getDecoder().decode(data) }.getOrNull()
                    if (pcm != null && pcm.isNotEmpty()) listener.onAudio(pcm)
                }
            }
            "output.audio.stop" -> {
                LiveControlTrace.event("duplex rx=output.audio.stop nativeCalls=${nativeCalls.get()} unknown=${unknownEvents.get()}")
                listener.onTurnComplete()
            }
            "function_call" -> dispatchDuplexToolCalls(json)
            "output.transcript.start" -> {
                val transcriptId = json.optString("transcript_id")
                val source = json.optString("source")
                val speaker = when (source) {
                    "user", "model" -> source
                    else -> "unknown"
                }
                LiveControlTrace.event("duplex rx=output.transcript.start speaker=$speaker")
                if (transcriptId.isNotBlank()) transcriptSources[transcriptId] = source
            }
            "output.transcript.delta" -> {
                val transcriptId = json.optString("transcript_id")
                val type = json.optString("transcription_type")
                val text = json.optString("text")
                val source = json.optString("source").ifBlank { transcriptSources[transcriptId].orEmpty() }
                if (type != "interim" && text.isNotBlank() && source == "user") listener.onUserSpeech(text)
                if (type != "interim" && text.isNotBlank() && source == "model") listener.onTranscript(text)
            }
            "output.transcript.stop" -> {
                json.optString("transcript_id").takeIf(String::isNotBlank)?.let { transcriptSources.remove(it) }
            }
            "interaction.requires_reconnection" -> {
                listener.onDisconnect()
                transcriptSources.clear()
                if (!interactionIdRef.get().isNullOrBlank()) {
                    reconnectRequested.set(true)
                    setupComplete.set(false)
                    stopLoops()
                }
            }
            "interaction.status_update" -> {
                when (val status = json.optString("status")) {
                    "idle" -> listener.onTurnComplete()
                    "failed", "cancelled", "canceled", "completed" -> {
                        stopLoops()
                        deliverClosed(status)
                    }
                }
            }
            "interaction.completed", "interaction.cancelled", "interaction.canceled" -> {
                stopLoops()
                deliverClosed(eventType)
            }
            "error" -> {
                val errObj = json.optJSONObject("error")
                val message = errObj?.optString("message").orEmpty().ifBlank { "Lỗi Duplex 1" }
                stopLoops()
                deliverError(IllegalStateException(message))
            }
            else -> {
                val count = unknownEvents.incrementAndGet()
                if (count <= 3 || count % 100L == 0L || json.has("call_id")) {
                    LiveControlTrace.event(
                        "duplex rx=unknown count=$count hasCallId=${json.has("call_id")} " +
                            "hasArgs=${json.has("arguments")} hasName=${json.has("name")}"
                    )
                }
            }
        }
    }

    private fun dispatchDuplexToolCalls(json: JSONObject) {
        LiveControlTrace.event("duplex rx=function_call count=${nativeCalls.incrementAndGet()}")
        if (!screenControlEnabled || !setupComplete.get()) {
            LiveControlTrace.event("duplex ignored control_disabled_or_not_ready")
            return
        }
        val call = ScreenControlProtocol.duplexCall(json)
        if (call == null) {
            LiveControlTrace.event("duplex malformed_tool missing_name_or_id")
            return
        }
        if (call.args == null) {
            val number = LiveControlTrace.received(call.name)
            val result = JSONObject().put("ok", false).put("message", "invalid_arguments")
            val status = sendToolResponse(call.id, call.name, result)
            LiveControlTrace.event("call=$number rejected invalid_arguments response=$status")
        } else listener.onToolCall(call.id, call.name, call.args)
    }

    private fun startLoops() {
        if (explicitlyClosed.get()) return
        if (keepaliveFuture == null || keepaliveFuture?.isCancelled == true) {
            keepaliveFuture = scheduler.scheduleAtFixedRate(
                { sendSilenceKeepalive() },
                0L,
                KEEPALIVE_INTERVAL_MS,
                TimeUnit.MILLISECONDS,
            )
        }
    }

    private fun stopLoops() {
        keepaliveFuture?.cancel(false)
        keepaliveFuture = null
        nextKeepaliveDeadlineMs.set(0L)
    }

    private fun sendSilenceKeepalive() {
        if (explicitlyClosed.get() || !setupComplete.get()) return
        val ws = activeWebSocket.get() ?: return
        if (ws.queueSize() > maxQueuedWireBytes) return
        val now = SystemClock.elapsedRealtime()
        val deadline = nextKeepaliveDeadlineMs.get().let { if (it <= 0L) now else it }
        val blocks = (((now - deadline).coerceAtLeast(0L) / KEEPALIVE_INTERVAL_MS) + 1L)
            .coerceAtMost(SILENCE_KEEPALIVE_JSONS.size.toLong())
            .toInt()
        val nextDeadline = deadline + blocks * KEEPALIVE_INTERVAL_MS
        nextKeepaliveDeadlineMs.set(if (nextDeadline <= now) now + KEEPALIVE_INTERVAL_MS else nextDeadline)
        if (now - lastAudioSentAtMs.get() < REAL_AUDIO_GRACE_MS) return
        ws.send(SILENCE_KEEPALIVE_JSONS[blocks - 1])
    }

    @Synchronized private fun sendFrame(frame: ByteArray): SendResult {
        if (explicitlyClosed.get()) return SendResult.CLOSED
        if (!setupComplete.get()) return SendResult.NOT_READY
        val ws = activeWebSocket.get() ?: return SendResult.NOT_READY
        val now = SystemClock.elapsedRealtime()
        if (now - lastFrameSentAtMs.get() < VIDEO_MIN_INTERVAL_MS) return SendResult.BACKPRESSURED
        if (ws.queueSize() > maxQueuedWireBytes) return SendResult.BACKPRESSURED
        val payload = JSONObject()
            .put("event_type", "input.video.append")
            .put("mime_type", "image/jpeg")
            .put("data", Base64.getEncoder().encodeToString(frame))
            .toString()
        return if (ws.send(payload)) {
            lastFrameSentAtMs.set(now)
            SendResult.SENT
        } else {
            SendResult.FAILED
        }
    }

    private fun deliverError(error: Throwable) {
        if (terminalDelivered.compareAndSet(false, true)) listener.onError(error)
    }

    private fun deliverClosed(reason: String) {
        if (terminalDelivered.compareAndSet(false, true)) listener.onClosed(reason)
    }

    companion object {
        internal fun toolResult(id: String, name: String, response: JSONObject): String =
            JSONObject().put("event_type", "function_result")
                .put("call_id", id).put("name", name)
                .put("is_error", !response.optBoolean("ok", false))
                .put("result", response).toString()

        const val MODEL = "gemini-live-duplex-1"
        private const val TAG = "LiveScreenDuplex"
        private const val ENDPOINT_URL = "wss://generativelanguage.googleapis.com/v1beta/interactions/live"
        private const val DEFAULT_VOICE_LANGUAGE = "vi-VN"
        private const val DEFAULT_THINKING_LEVEL = "low"
        private const val DEFAULT_MAX_QUEUED_WIRE_BYTES = 512L * 1024L
        private const val KEEPALIVE_INTERVAL_MS = 100L
        private const val REAL_AUDIO_GRACE_MS = 250L
        private const val VIDEO_MIN_INTERVAL_MS = 1_000L
        private const val SILENCE_BLOCK_BYTES = 3_200

        private val SILENCE_KEEPALIVE_JSONS: List<String> = List(4) { index ->
            val pcmB64 = Base64.getEncoder().encodeToString(ByteArray(SILENCE_BLOCK_BYTES * (index + 1)))
            JSONObject()
                .put("event_type", "input.audio.append")
                .put("data", pcmB64)
                .toString()
        }

        internal fun createInteractionMessage(
            outputLanguage: String,
            customPrompt: String? = null,
            voiceName: String? = null,
            voiceLanguage: String = DEFAULT_VOICE_LANGUAGE,
            thinkingLevel: String = DEFAULT_THINKING_LEVEL,
            screenControlEnabled: Boolean = true,
        ): String {
            val basePrompt = if (screenControlEnabled) {
                ScreenControlProtocol.controlSystemInstruction(outputLanguage, useNativeTools = true)
            } else {
                customPrompt?.trim()?.takeIf(String::isNotBlank)
                    ?: ScreenControlProtocol.controlSystemInstruction(outputLanguage, useNativeTools = false)
            }
            val safeThinking = if (thinkingLevel in setOf("low", "medium", "high")) thinkingLevel else DEFAULT_THINKING_LEVEL
            val generationConfig = JSONObject()
                .put("thinking_level", safeThinking)
                .put("audio_config", JSONObject().put("input_stream", "audio/pcm;rate=16000"))

            voiceName?.trim()?.takeIf(String::isNotBlank)?.let { chosenVoice ->
                generationConfig.put(
                    "speech_config",
                    JSONArray().put(
                        JSONObject()
                            .put("voice", chosenVoice)
                            .put("language", voiceLanguage.ifBlank { DEFAULT_VOICE_LANGUAGE }),
                    ),
                )
            }

            return JSONObject()
                .put("event_type", "interaction.create")
                .put("model", MODEL)
                .put("store", false)
                .put("system_instruction", basePrompt)
                .put("generation_config", generationConfig)
                .apply {
                    if (screenControlEnabled) put("tools", ScreenControlProtocol.interactionsToolsJson())
                }
                .toString()
        }
    }
}
