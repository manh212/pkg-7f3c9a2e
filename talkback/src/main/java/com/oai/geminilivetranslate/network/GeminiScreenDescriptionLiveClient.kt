package com.oai.geminilivetranslate.network

import com.google.android.accessibility.talkback.actor.gemini.VpsLiveWebSocket
import com.google.android.accessibility.talkback.livescreencontrol.LiveControlTrace
import com.google.android.accessibility.talkback.livescreencontrol.LiveFailure
import com.google.android.accessibility.talkback.livescreencontrol.ServerEventTrace
import android.os.SystemClock
import com.oai.geminilivetranslate.core.ScreenControlProtocol
import com.oai.geminilivetranslate.core.SessionLogger
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONArray
import org.json.JSONObject
import java.util.Base64
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

class GeminiScreenDescriptionLiveClient(
    private val apiKey: String,
    private val outputLanguage: String,
    private val logger: SessionLogger,
    private val listener: Listener,
    private val systemPrompt: String? = null,
    private val voiceName: String? = null,
    private val proactiveVideo: Boolean = true,
    private val model: String = MODEL,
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
        CANCELLED,
        SENT,
        NOT_READY,
        BACKPRESSURED,
        CLOSED,
        FAILED,
    }

    private val serverEvents = if (screenControlEnabled) ServerEventTrace() else null
    private val cancelledCalls = LinkedHashSet<String>()
    private val explicitlyClosed = AtomicBoolean(false)
    private val terminalDelivered = AtomicBoolean(false)
    private val setupComplete = AtomicBoolean(false)
    private val turnInFlight = AtomicBoolean(false)
    private val latestResumptionHandle = AtomicReference<String?>(null)
    private val goAwayRequested = AtomicBoolean(false)
    private val reconnecting = AtomicBoolean(false)
    private val consecutiveRecoveries = java.util.concurrent.atomic.AtomicInteger(0)
    @Volatile private var currentUsedResumption = false
    private val connectionGeneration = AtomicLong(0L)
    private val serverFrames = AtomicLong(0L)
    private val droppedByBackpressure = AtomicLong(0L)
    private val lastBackpressureLogAt = AtomicLong(0L)

    private val httpClient = com.google.android.accessibility.talkback.actor.gemini.VpsLiveWebSocket.newClient(20, 15, true)

    @Volatile private var socket: WebSocket? = null

    fun connect() {
        check(apiKey.isNotBlank()) { "API Key đang trống" }
        openConnection(resumptionHandle = null, reason = "initial")
    }

    private fun openConnection(resumptionHandle: String?, reason: String) {
        if (explicitlyClosed.get()) return
        val generation = connectionGeneration.incrementAndGet()
        currentUsedResumption = !resumptionHandle.isNullOrBlank()
        setupComplete.set(false)
        turnInFlight.set(false)

        logger.log(2, TAG, "Mở Gemini Live Bidi generation=$generation reason=$reason model=$model")

        val newSocket = runCatching {
            com.google.android.accessibility.talkback.actor.gemini.VpsLiveWebSocket.open(null, httpClient, apiKey, object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    if (!isCurrentConnection(generation)) {
                        webSocket.close(1000, "superseded")
                        return
                    }
                    val setupMsg = createSetupMessage(
                        outputLanguage = outputLanguage,
                        resumptionHandle = resumptionHandle,
                        customPrompt = systemPrompt,
                        voiceName = voiceName,
                        proactiveVideo = proactiveVideo,
                        model = model,
                        screenControlEnabled = screenControlEnabled,
                    )
                    val offered = if (screenControlEnabled) ScreenControlProtocol.names.size else 0
                    LiveControlTrace.event("bidi setup declared=$offered")
                    if (!webSocket.send(setupMsg)) {
                        deliverError(IllegalStateException("Không gửi được cấu hình Gemini Live"))
                    }
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    if (isCurrentConnection(generation)) parseMessage(text, generation)
                }

                override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                    if (isCurrentConnection(generation)) parseMessage(bytes.utf8(), generation)
                }

                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    webSocket.close(code, reason)
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    if (!isCurrentConnection(generation)) return
                    val wasReady = setupComplete.getAndSet(false)
                    turnInFlight.set(false)
                    if (explicitlyClosed.get()) return
                    val failure = LiveFailure.classify(code, reason)
                    if (failure.recoverable && goAwayRequested.get()) {
                        reconnectFromGoAway("server-closed-after-goaway")
                        return
                    }
                    LiveControlTrace.event("bidi socket_closed code=$code ready=$wasReady")
                    if (failure.recoverable && !wasReady && currentUsedResumption && recoverWithoutResumption("close_$code")) return
                    if (failure.recoverable && wasReady && recoverableClose(code) && recoverConnection()) return
                    if (terminalDelivered.compareAndSet(false, true)) {
                        listener.onClosed("$code: $reason")
                    }
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    if (!isCurrentConnection(generation)) return
                    val wasReady = setupComplete.getAndSet(false)
                    turnInFlight.set(false)
                    if (explicitlyClosed.get()) return
                    val error = when {
                        response != null -> GeminiLiveClient.GeminiApiException(
                            response.code(),
                            handshakeDetail(response.code(), response.header("X-Meridian-Live-Error")),
                        )
                        t is VpsLiveWebSocket.SessionException ->
                            GeminiLiveClient.GeminiApiException(403, "meridian_session")
                        t is javax.net.ssl.SSLException ->
                            GeminiLiveClient.GeminiApiException(0, "meridian_tls")
                        else -> t
                    }
                    val failure = LiveFailure.classify(
                        (error as? GeminiLiveClient.GeminiApiException)?.code ?: 0,
                        error.message.orEmpty(),
                        error is java.io.IOException,
                    )
                    if (failure.recoverable && goAwayRequested.get()) {
                        reconnectFromGoAway("failure-after-goaway")
                        return
                    }
                    if (failure.recoverable && !wasReady && currentUsedResumption && recoverWithoutResumption("failure_${t.javaClass.simpleName}")) return
                    if (failure.recoverable && wasReady && response == null && t is java.io.IOException && recoverConnection()) return
                    deliverError(error)
                }
            })
        }.getOrElse { error ->
            reconnecting.set(false)
            deliverError(error)
            return
        }
        socket = newSocket
    }

    private fun recoverConnection(): Boolean {
        if (!screenControlEnabled || explicitlyClosed.get() || terminalDelivered.get()) return false
        val attempt = consecutiveRecoveries.incrementAndGet()
        if (attempt > MAX_CONSECUTIVE_RECOVERIES) return false
        listener.onDisconnect()
        val handle = latestResumptionHandle.getAndSet(null)
        LiveControlTrace.event("bidi reconnect attempt=$attempt resumable=${handle != null}")
        openConnection(handle, "unexpected-close")
        return true
    }

    private fun recoverWithoutResumption(detail: String): Boolean {
        if (!screenControlEnabled || explicitlyClosed.get() || terminalDelivered.get()) return false
        val attempt = consecutiveRecoveries.incrementAndGet()
        if (attempt > MAX_CONSECUTIVE_RECOVERIES) return false
        latestResumptionHandle.set(null)
        LiveControlTrace.event("bidi reconnect attempt=$attempt fallback=fresh_session detail=$detail")
        openConnection(resumptionHandle = null, reason = "resumption-rejected")
        return true
    }

    private fun isCurrentConnection(generation: Long): Boolean =
        !explicitlyClosed.get() && connectionGeneration.get() == generation

    fun sendAudioChunk(pcm16kMono: ByteArray): SendResult {
        if (explicitlyClosed.get()) return SendResult.CLOSED
        if (!setupComplete.get() || goAwayRequested.get()) return SendResult.NOT_READY
        if (pcm16kMono.isEmpty()) return SendResult.SENT
        return sendRealtimePayload(createAudioMessage(pcm16kMono), dropOnBackpressure = true)
    }

    fun sendToolResponse(callId: String, name: String, response: JSONObject): SendResult {
        synchronized(cancelledCalls) {
            if (callId in cancelledCalls) return SendResult.CANCELLED
            if (explicitlyClosed.get()) return SendResult.CLOSED
            if (!setupComplete.get()) return SendResult.NOT_READY
            return sendRealtimePayload(createToolResponseMessage(callId, name, response), dropOnBackpressure = false)
        }
    }

    fun sendVideoFrame(jpeg: ByteArray, force: Boolean = false): SendResult {
        if (jpeg.isEmpty()) return SendResult.SENT
        if (explicitlyClosed.get()) return SendResult.CLOSED
        if (!setupComplete.get()) return SendResult.NOT_READY
        return sendFrame(jpeg, force)
    }

    /**
     * Silently appends internal context (such as background OCR coordinates on games)
     * with turnComplete=false so Gemini never speaks or interrupts in response.
     */
    fun sendSilentContext(text: String): SendResult {
        if (text.isBlank()) return SendResult.SENT
        if (explicitlyClosed.get()) return SendResult.CLOSED
        if (!setupComplete.get() || goAwayRequested.get()) return SendResult.NOT_READY
        return sendRealtimePayload(createSilentContextMessage(text), dropOnBackpressure = true)
    }

    fun close(graceful: Boolean = true) {
        if (!explicitlyClosed.compareAndSet(false, true)) return
        serverEvents?.finish()
        terminalDelivered.set(true)
        connectionGeneration.incrementAndGet()
        setupComplete.set(false)
        turnInFlight.set(false)
        goAwayRequested.set(false)
        reconnecting.set(false)
        latestResumptionHandle.set(null)
        val current = socket
        socket = null
        if (graceful) current?.close(1000, "client stop") else current?.cancel()
        httpClient.dispatcher().executorService().shutdown()
        httpClient.connectionPool().evictAll()
    }

    private var lastVideoAt = -MIN_VIDEO_INTERVAL_MS
    @Synchronized private fun sendFrame(frame: ByteArray, force: Boolean): SendResult {
        val now = SystemClock.elapsedRealtime()
        if (!force && now - lastVideoAt < MIN_VIDEO_INTERVAL_MS) return SendResult.BACKPRESSURED
        if (explicitlyClosed.get()) return SendResult.CLOSED
        if (!setupComplete.get() || goAwayRequested.get()) return SendResult.NOT_READY
        val continuous = streamsContinuously(screenControlEnabled, proactiveVideo)
        if (!continuous && !turnInFlight.compareAndSet(false, true)) return SendResult.SENT

        val frameResult = sendRealtimePayload(createVideoMessage(frame), dropOnBackpressure = true)
        if (frameResult != SendResult.SENT) {
            if (!continuous) turnInFlight.set(false)
            return frameResult
        }
        lastVideoAt = now
        serverFrames.incrementAndGet()
        if (continuous) return SendResult.SENT

        val hb = socket?.send(createHeartbeatMessage()) == true
        if (!hb) {
            turnInFlight.set(false)
            return SendResult.FAILED
        }
        return SendResult.SENT
    }

    private fun sendRealtimePayload(payload: String, dropOnBackpressure: Boolean): SendResult {
        if (explicitlyClosed.get()) return SendResult.CLOSED
        if (!setupComplete.get()) return SendResult.NOT_READY
        val current = socket ?: return SendResult.CLOSED
        val queued = current.queueSize()
        if (dropOnBackpressure && queued >= maxQueuedWireBytes.coerceAtLeast(MIN_QUEUED_WIRE_BYTES)) {
            val dropped = droppedByBackpressure.incrementAndGet()
            val now = SystemClock.elapsedRealtime()
            if (dropped == 1L || now - lastBackpressureLogAt.get() >= 5_000L) {
                lastBackpressureLogAt.set(now)
                logger.log(1, TAG, "Backpressure dropped=$dropped queuedBytes=$queued")
            }
            return SendResult.BACKPRESSURED
        }
        return if (current.send(payload)) SendResult.SENT else SendResult.FAILED
    }

    private fun parseMessage(text: String, generation: Long) {
        runCatching parse@{
            if (!isCurrentConnection(generation)) return@parse
            val root = JSONObject(text)
            serverEvents?.bidi(root)
            root.optJSONObject("error")?.let { errorObject ->
                throw GeminiLiveClient.GeminiApiException(
                    errorObject.optInt("code", 0),
                    errorObject.optString("message", "Gemini API error"),
                )
            }

            root.optJSONObject("sessionResumptionUpdate")?.let { update ->
                val resumable = update.optBoolean("resumable", false)
                val newHandle = update.optString("newHandle").takeIf(String::isNotBlank)
                if (resumable && newHandle != null) {
                    latestResumptionHandle.set(newHandle)
                    if (goAwayRequested.get()) maybeReconnectAfterGoAway("resumption-handle-ready")
                }
            }
            root.optJSONObject("goAway")?.let {
                listener.onDisconnect()
                goAwayRequested.set(true)
                maybeReconnectAfterGoAway("goaway-idle")
            }

            if (root.has("setupComplete")) {
                LiveControlTrace.event("bidi rx=setupComplete")
                setupComplete.set(true)
                turnInFlight.set(false)
                reconnecting.set(false)
                consecutiveRecoveries.set(0)
                listener.onSetupComplete()
                return@parse
            }

            val interrupted = root.has("toolCallCancellation") ||
                root.optJSONObject("serverContent")?.optBoolean("interrupted", false) == true
            root.optJSONObject("toolCallCancellation")?.optJSONArray("ids")?.let { ids ->
                synchronized(cancelledCalls) {
                    for (i in 0 until ids.length()) {
                        val id = ids.optString(i)
                        if (id.isNotBlank()) cancelledCalls.add(id)
                        if (cancelledCalls.size > 128) cancelledCalls.remove(cancelledCalls.first())
                    }
                }
                LiveControlTrace.event("bidi tool_call_cancelled count=${ids.length()}")
            }
            if (interrupted) listener.onInterrupted()
            root.optJSONObject("serverContent")?.optJSONObject("inputTranscription")
                ?.optString("text")?.takeIf(String::isNotBlank)?.let(listener::onUserSpeech)
            if (root.has("toolCall")) {
                val calls = ScreenControlProtocol.bidiCalls(root)
                val count = root.optJSONObject("toolCall")?.optJSONArray("functionCalls")?.length() ?: 0
                val enabled = screenControlEnabled && setupComplete.get() && !interrupted
                LiveControlTrace.event("bidi rx=toolCall count=$count parsed=${calls.size} enabled=$enabled")
                if (enabled) for (call in calls) {
                    if (call.args == null) {
                        val number = LiveControlTrace.received(call.name)
                        val result = JSONObject().put("ok", false).put("message", "invalid_arguments")
                        val status = sendToolResponse(call.id, call.name, result)
                        LiveControlTrace.event("call=$number rejected invalid_arguments response=$status")
                    } else listener.onToolCall(call.id, call.name, call.args)
                }
            }

            val serverContent = playableContent(root) ?: return@parse

            serverContent.optJSONObject("outputTranscription")
                ?.optString("text")
                ?.takeIf(String::isNotBlank)
                ?.let { listener.onTranscript(it) }

            val parts = serverContent.optJSONObject("modelTurn")?.optJSONArray("parts")
            if (parts != null) {
                for (index in 0 until parts.length()) {
                    val part = parts.optJSONObject(index) ?: continue
                    part.optJSONObject("inlineData")?.let { inline ->
                        val mime = inline.optString("mimeType").lowercase()
                        val data = inline.optString("data")
                        if (data.isNotBlank() && (mime.isBlank() || mime.startsWith("audio/"))) {
                            runCatching { Base64.getDecoder().decode(data) }
                                .onSuccess { decoded -> if (decoded.isNotEmpty()) listener.onAudio(decoded) }
                        }
                    }
                    part.optString("text").takeIf(String::isNotBlank)?.let { listener.onTranscript(it) }
                }
            }

            val interactionStatus = serverContent.optString("interactionStatus").trim().uppercase()
            val turnComplete = serverContent.optBoolean("turnComplete", false)
            if (interactionStatus != "IN_PROGRESS" && (turnComplete || interactionStatus == "IDLE")) {
                turnInFlight.set(false)
                listener.onTurnComplete()
                if (goAwayRequested.get()) {
                    maybeReconnectAfterGoAway("turn-complete")
                    return@parse
                }
            }
        }.onFailure {
            LiveControlTrace.event("bidi parse_failed")
            deliverError(it)
        }
    }

    private fun maybeReconnectAfterGoAway(reason: String) {
        if (!goAwayRequested.get() || explicitlyClosed.get() || turnInFlight.get()) return
        if (latestResumptionHandle.get().isNullOrBlank()) return
        reconnectFromGoAway(reason)
    }

    private fun reconnectFromGoAway(reason: String) {
        if (explicitlyClosed.get()) return
        if (!reconnecting.compareAndSet(false, true)) return
        val handle = latestResumptionHandle.get()
        val oldSocket = socket
        goAwayRequested.set(false)
        setupComplete.set(false)
        turnInFlight.set(false)
        openConnection(resumptionHandle = handle, reason = reason)
        if (oldSocket != null && oldSocket !== socket) {
            runCatching { oldSocket.close(1000, "session rotation") }
        }
    }

    private fun deliverError(error: Throwable) {
        turnInFlight.set(false)
        reconnecting.set(false)
        if (!explicitlyClosed.get() && terminalDelivered.compareAndSet(false, true)) {
            listener.onError(error)
        }
    }

    companion object {
        const val MODEL = "gemini-live-1"
        private const val TAG = "LiveScreenBidi"
        private const val HOST = "generativelanguage.googleapis.com"
        private const val MIN_VIDEO_INTERVAL_MS = 350L
        private const val MAX_CONSECUTIVE_RECOVERIES = 2
        private const val DEFAULT_MAX_QUEUED_WIRE_BYTES = 1024L * 1024L
        private const val MIN_QUEUED_WIRE_BYTES = 64L * 1024L

        internal fun playableContent(event: JSONObject): JSONObject? =
            event.optJSONObject("serverContent")?.takeUnless {
                event.has("toolCallCancellation") || it.optBoolean("interrupted", false)
            }

        internal fun recoverableClose(code: Int) = code in setOf(1000, 1001, 1011, 1012, 1013, 1014)

        internal fun handshakeDetail(code: Int, marker: String?): String = when {
            marker != null && marker in setOf(
                "meridian_session", "meridian_access_denied", "meridian_rate_limited",
                "meridian_capacity", "api_key_invalid_or_unauthenticated",
            ) -> marker
            code == 401 || code == 403 -> "meridian_session"
            code == 429 -> "meridian_rate_limited"
            else -> "http_handshake"
        }

        internal fun streamsContinuously(control: Boolean, proactive: Boolean) = control || proactive

        internal fun createSetupMessage(
            outputLanguage: String,
            resumptionHandle: String? = null,
            customPrompt: String? = null,
            voiceName: String? = null,
            proactiveVideo: Boolean = true,
            model: String = MODEL,
            screenControlEnabled: Boolean = true,
        ): String {
            val sessionResumption = JSONObject().apply {
                resumptionHandle?.takeIf(String::isNotBlank)?.let { put("handle", it) }
            }
            val generationConfig = JSONObject()
                .put("responseModalities", JSONArray().put("AUDIO"))
            voiceName?.trim()?.takeIf(String::isNotBlank)?.let { chosenVoice ->
                generationConfig.put(
                    "speechConfig",
                    JSONObject().put(
                        "voiceConfig",
                        JSONObject().put(
                            "prebuiltVoiceConfig",
                            JSONObject().put("voiceName", chosenVoice),
                        ),
                    ),
                )
            }
            val instruction = if (screenControlEnabled) {
                ScreenControlProtocol.controlSystemInstruction(outputLanguage, useNativeTools = true) +
                    customPrompt?.let { "\n$it" }.orEmpty()
            } else {
                customPrompt?.trim()?.takeIf(String::isNotBlank)
                    ?: ScreenControlProtocol.controlSystemInstruction(outputLanguage, useNativeTools = false)
            }
            val setup = JSONObject()
                .put("model", "models/${model.ifBlank { MODEL }}")
                .put("generationConfig", generationConfig)
                .put(
                    "systemInstruction",
                    JSONObject().put("parts", JSONArray().put(JSONObject().put("text", instruction))),
                )
                .put("inputAudioTranscription", JSONObject())
                .put("outputAudioTranscription", JSONObject())
                .put("sessionResumption", sessionResumption)
                .put("contextWindowCompression", JSONObject().put("slidingWindow", JSONObject()))
            val describeChanges = screenControlEnabled || proactiveVideo
            if (describeChanges) {
                setup.put(
                    "proactivity",
                    JSONObject()
                        .put("proactiveAudio", true)
                        .put("proactiveVideo", true),
                )
            }
            if (screenControlEnabled) {
                setup.put("tools", ScreenControlProtocol.bidiToolsJson())
            }
            return JSONObject().put("setup", setup).toString()
        }

        internal fun createAudioMessage(pcm16kMono: ByteArray): String = JSONObject()
            .put(
                "realtimeInput",
                JSONObject().put(
                    "audio",
                    JSONObject()
                        .put("mimeType", "audio/pcm;rate=16000")
                        .put("data", Base64.getEncoder().encodeToString(pcm16kMono)),
                ),
            )
            .toString()

        internal fun createToolResponseMessage(callId: String, name: String, response: JSONObject): String =
            JSONObject()
                .put(
                    "toolResponse",
                    JSONObject().put(
                        "functionResponses",
                        JSONArray().put(
                            JSONObject()
                                .put("id", callId)
                                .put("name", name)
                                .put("scheduling", if (response.optString("message") in
                                    setOf("cancelled", "closed", "offline", "display_changed", "no_user_command") ||
                                    response.optString("blocked") == "no_user_command") "SILENT" else "WHEN_IDLE")
                                .put("response", response),
                        ),
                    ),
                )
                .toString()

        internal fun createVideoMessage(jpeg: ByteArray): String = JSONObject()
            .put(
                "realtimeInput",
                JSONObject().put(
                    "video",
                    JSONObject()
                        .put("mimeType", "image/jpeg")
                        .put("data", Base64.getEncoder().encodeToString(jpeg)),
                ),
            )
            .toString()

        internal fun createSilentContextMessage(text: String): String = JSONObject()
            .put(
                "clientContent",
                JSONObject()
                    .put(
                        "turns",
                        JSONArray().put(
                            JSONObject()
                                .put("role", "user")
                                .put("parts", JSONArray().put(JSONObject().put("text", text))),
                        ),
                    )
                    .put("turnComplete", false),
            )
            .toString()

        private fun createHeartbeatMessage(): String = JSONObject()
            .put("realtimeInput", JSONObject().put("text", "Quan sát khung hình mới nhất."))
            .toString()
    }
}
