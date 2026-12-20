package com.google.android.accessibility.talkback.livescreencontrol

import android.Manifest
import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.Rect
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.google.android.accessibility.talkback.BuildConfig
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.TalkBackService
import com.google.android.accessibility.talkback.actor.DimScreenActor
import com.google.android.accessibility.talkback.actor.gemini.GeminiApiKey
import com.google.android.accessibility.talkback.appstore.MeridianReaderGate
import com.google.android.accessibility.talkback.gesture.SyntheticTouches
import com.google.android.accessibility.talkback.pause.PauseController
import com.google.android.accessibility.talkback.recognition.LiveRecognition
import com.google.android.accessibility.talkback.recognition.ScreenAssistant
import com.google.android.accessibility.utils.SharedPreferencesUtils
import com.oai.geminilivetranslate.audio.StreamingPcmPlayer
import com.oai.geminilivetranslate.core.ScreenControlProtocol
import com.oai.geminilivetranslate.core.SessionLogger
import com.oai.geminilivetranslate.network.GeminiScreenDescriptionLiveClient
import com.oai.geminilivetranslate.video.ButtonBox
import com.oai.geminilivetranslate.video.ScreenFrameCapture
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicBoolean

class LiveScreenControlService : Service() {
    data class UiState(
        val running: Boolean = false,
        val status: String = "Đang tắt",
        val lastError: String? = null,
    )

    private val logger = SessionLogger()
    private val stats = LiveSessionStats()
    private val inactivity = SpeechInactivity()
    private val commandGate = UserCommandGate()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val stopping = AtomicBoolean(false)

    private var mediaProjection: MediaProjection? = null
    private var projectionCallback: MediaProjection.Callback? = null
    @Volatile private var frameCapture: ScreenFrameCapture? = null
    @Volatile private var bidiClient: GeminiScreenDescriptionLiveClient? = null
    @Volatile private var outputPlayer: StreamingPcmPlayer? = null
    private var audioManager: AudioManager? = null
    private var audioFocusRequest: AudioFocusRequest? = null
    @Volatile private var controlExecutor: LiveScreenControlExecutor? = null
    @Volatile private var silentOcr: SilentScreenOcr? = null
    @Volatile private var inputs: SessionAudio? = null
    @Volatile private var online = false
    @Volatile private var owner: TalkBackService? = null
    private var directTouchLostAt = 0L

    private fun permitted(): Boolean {
        val reader = owner ?: return false
        return LiveScreenControlSettings.isSupported() && !stopping.get() &&
            reader === TalkBackService.getInstance() && TalkBackService.isServiceActive() &&
            !PauseController.isPaused() && MeridianReaderGate.isEnabled(this) &&
            getSystemService(PowerManager::class.java)?.isInteractive == true &&
            getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == false &&
            !DimScreenActor.isDimScreenEnabled(this, SharedPreferencesUtils.getSharedPreferences(this)) &&
            getSystemService(AudioManager::class.java)?.isMicrophoneMute == false &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    }

    private fun blockedBy(): String? = when {
        !permitted() -> "reader_or_permission_lost"
        !SyntheticTouches.isAvailable() -> "direct_touch_unavailable"
        inputs?.healthy() != true -> "mic_unavailable"
        inactivity.remaining(SystemClock.elapsedRealtime()) == 0L -> "speech_timeout"
        else -> null
    }

    private fun allowed() = blockedBy() == null

    @Volatile private var privacyHold = false
    private val monitor = object : Runnable {
        override fun run() {
            if (stopping.get()) return
            val now = SystemClock.elapsedRealtime()
            val remaining = inactivity.remaining(now)
            if (remaining == 0L) {
                LiveControlTrace.event("stop reason=no_activity_timeout")
                val message = "Đã dừng trợ lý sau 5 phút không có tương tác."
                stopSession(message)
                LiveRecognition.speak(message, false)
                return
            }
            if (!runCatching { permitted() && inputs?.expired(now) != true }.getOrDefault(false)) {
                failSession("session_unavailable", "Đã dừng vì micro hoặc trình đọc màn hình không còn sẵn sàng.")
                return
            }
            if (!SyntheticTouches.isAvailable()) {
                if (directTouchLostAt == 0L) {
                    directTouchLostAt = now
                    LiveControlTrace.event("direct_touch transiently_unavailable graceMs=$DIRECT_TOUCH_GRACE_MS")
                } else if (now - directTouchLostAt >= DIRECT_TOUCH_GRACE_MS) {
                    failSession("direct_touch_unavailable", getString(R.string.live_screen_control_no_direct_touch))
                    return
                }
            } else if (directTouchLostAt != 0L) {
                LiveControlTrace.event("direct_touch recovered afterMs=${now - directTouchLostAt}")
                directTouchLostAt = 0L
            }
            val privateInput = runCatching {
                owner?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.isPassword == true ||
                    owner?.findFocus(AccessibilityNodeInfo.FOCUS_ACCESSIBILITY)?.isPassword == true
            }.getOrDefault(false)
            if (privateInput != privacyHold) {
                LiveControlTrace.event("privacy_hold active=$privateInput")
                privacyHold = privateInput
                if (privateInput) {
                    silentOcr?.invalidate()
                } else {
                    frameCapture?.requestImmediateFrame()
                }
            }
            mainHandler.postDelayed(this, minOf(300L, remaining))
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                clearPendingStart()
                stopSession("Đang tắt", announce = true)
            }
            ACTION_START -> try {
                startSession(intent)
            } catch (e: RuntimeException) {
                clearPendingStart()
                failSession("service_start", "Không khởi động được phiên điều khiển.", e)
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        stopSession("Đang tắt", stopSelfAfter = false)
        super.onDestroy()
    }

    private fun startSession(intent: Intent) {
        if (activeInstance != null || uiState.value.running || stopping.get()) return
        directTouchLostAt = 0L
        LiveControlTrace.event("service start directTouch=${SyntheticTouches.isAvailable()}")
        if (!LiveScreenControlSettings.isSupported() || !TalkBackService.isServiceActive() || !MeridianReaderGate.isEnabled(this)) {
            clearPendingStart()
            stopSelf()
            return
        }
        if (!hasPendingStart()) {
            stopSelf()
            return
        }

        val resultCode = intent.getIntExtra(EXTRA_PROJECTION_CODE, Int.MIN_VALUE)
        @Suppress("DEPRECATION")
        val projectionData: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(EXTRA_PROJECTION_DATA, Intent::class.java)
        } else {
            intent.getParcelableExtra(EXTRA_PROJECTION_DATA)
        }
        if (resultCode == Int.MIN_VALUE || projectionData == null) {
            clearPendingStart()
            failSession("projection_denied", "Thiếu quyền quay màn hình")
            return
        }

        val prefs = SharedPreferencesUtils.getSharedPreferences(this)
        if (DimScreenActor.isDimScreenEnabled(this, prefs)) {
            clearPendingStart()
            failSession("dim_screen_enabled", LiveScreenControlActivity.DIM_SCREEN_BLOCKED_MESSAGE)
            return
        }
        val apiKey = GeminiApiKey.effectiveKey(prefs, BuildConfig.GEMINI_API_KEY)
        if (apiKey.isBlank()) {
            clearPendingStart()
            failSession("missing_api_key", "Chưa thiết lập khóa Gemini API dùng chung của trình đọc màn hình")
            return
        }

        clearPendingStart()
        owner = TalkBackService.getInstance()
        if (!permitted()) {
            failSession("permission_check", "Cần micro hoạt động và trình đọc màn hình đang bật.")
            return
        }
        if (!SyntheticTouches.isAvailable()) {
            failSession("direct_touch_unavailable", getString(R.string.live_screen_control_no_direct_touch))
            return
        }
        ScreenAssistant.stop()
        LiveRecognition.stopCameraAssistant()
        privacyHold = false
        createChannel()
        startForegroundNow("Đang kiểm tra micro và chia sẻ màn hình…")
        activeInstance = this
        publish(running = false, status = "Đang kiểm tra âm thanh…", error = null)

        val projection = runCatching {
            requireNotNull(getSystemService(MediaProjectionManager::class.java)).getMediaProjection(resultCode, projectionData)
        }.getOrElse {
            failSession("projection_failed", "Không tạo được phiên quay màn hình: ${it.message ?: it.javaClass.simpleName}", it)
            return
        } ?: run {
            failSession("projection_missing", "Android không trả về phiên quay màn hình")
            return
        }
        mediaProjection = projection
        val callback = object : MediaProjection.Callback() {
            override fun onCapturedContentResize(width: Int, height: Int) {
                LiveControlTrace.event("projection resized width=$width height=$height")
                if (!stopping.get()) frameCapture?.resize(width, height)
            }
            override fun onStop() {
                if (!stopping.get()) {
                    LiveControlTrace.event("projection stopped")
                    stopSession("Quyền quay màn hình đã kết thúc")
                }
            }
        }
        projectionCallback = callback
        projection.registerCallback(callback, mainHandler)

        val audioUsage = if (LiveScreenControlSettings.audioChannel(prefs) == LiveScreenControlSettings.CHANNEL_MEDIA) {
            AudioAttributes.USAGE_MEDIA
        } else {
            AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY
        }
        val player = StreamingPcmPlayer(
            sampleRate = 24_000,
            bufferBytes = 12_000,
            queueCapacity = 24,
            speechBufferMs = 40,
            usage = audioUsage,
            logger = logger,
            diagnosticName = "LiveScreenControlAudio",
        )
        player.setVolume(LiveScreenControlSettings.voiceVolume(prefs))
        runCatching { player.start() }.onFailure {
            failSession("playback_init", "Không khởi tạo được đầu ra âm thanh: ${it.message ?: it.javaClass.simpleName}", it)
            return
        }
        outputPlayer = player
        if (LiveScreenControlSettings.duckAudio(prefs)) {
            runCatching {
                val am = getSystemService(AudioManager::class.java)
                audioManager = am
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                        .setAudioAttributes(
                            AudioAttributes.Builder()
                                .setUsage(audioUsage)
                                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                                .build(),
                        )
                        .build()
                    audioFocusRequest = req
                    am?.requestAudioFocus(req)
                }
            }
        }

        val capture = ScreenFrameCapture(
            context = this,
            mediaProjection = projection,
            logger = logger,
            canShare = { online && !privacyHold && allowed() },
            onFrame = { jpeg, force ->
                if (!online || privacyHold || !allowed()) false else {
                    val status = bidiClient?.sendVideoFrame(jpeg, force)?.name ?: "OFFLINE"
                    stats.frame(status)
                    status == "SENT"
                }
            },
            onInvalidated = {
                silentOcr?.invalidate()
                controlExecutor?.cancelPending("display_changed")
            },
            onFailure = { mainHandler.post {
                if (!stopping.get()) failSession("screen_mapping", "Không thể ánh xạ toàn màn hình. Hãy bắt đầu lại phiên.")
            } },
        )
        capture.focusedButton = {
            val reader = owner
            val node = reader?.findFocus(AccessibilityNodeInfo.FOCUS_ACCESSIBILITY)
            if (node != null && node.isAccessibilityFocused && node.isVisibleToUser &&
                node.isEnabled && node.isClickable && !node.isPassword &&
                node.windowId == reader?.rootInActiveWindow?.windowId) {
                val bounds = Rect().also { node.getBoundsInScreen(it) }
                ButtonBox(bounds.left, bounds.top, bounds.right, bounds.bottom)
            } else null
        }
        capture.missedTap = { controlExecutor?.currentMissedTap() }
        val ocrScanner = SilentScreenOcr(applicationContext)
        silentOcr = ocrScanner
        capture.onSent = { frame ->
            inactivity.screenReady(SystemClock.elapsedRealtime())
            controlExecutor?.observe(frame)
            if (online && !privacyHold && !stopping.get()) {
                val (dw, dh, _) = ScreenFrameCapture.resolveRealDisplayMetrics(this)
                val hasNativeUi = runCatching {
                    NativeUiInspector.hasNativeAccessibilityTargets(owner?.rootInActiveWindow, dw, dh)
                }.getOrDefault(false)
                ocrScanner.maybeScanAsync(
                    frame = frame,
                    displayVersion = frame.display,
                    hasNativeUi = hasNativeUi,
                    copyRawBitmap = capture::copyLatestRawBitmap,
                ) { targets, contextText ->
                    if (online && !privacyHold && !stopping.get()) {
                        val status = bidiClient?.sendSilentContext(contextText)?.name ?: "OFFLINE"
                        LiveControlTrace.event("silent_ocr sent status=$status targets=${targets.size}")
                    }
                }
            }
        }
        frameCapture = capture
        controlExecutor = LiveScreenControlExecutor(
            blockedBy = { if (online) blockedBy() else "offline" },
            version = capture::currentVersion,
            latestFrame = capture::latestFrame,
            requestFrame = { redrawOverlay -> frameCapture?.requestImmediateFrame(redrawOverlay) },
            onActionCompleted = {
                inactivity.active(SystemClock.elapsedRealtime())
            },
            ocrTargetsProvider = { x, y, ver -> ocrScanner.nearbyTargetsFor(x, y, ver) },
        )
        inputs = SessionAudio(this, projection,
            onReady = { mainHandler.post {
                LiveControlTrace.event("audio mic_ready playback=optional")
                if (!stopping.get()) runCatching { connect(prefs, apiKey) }.onFailure {
                    failSession("connect", "Không kết nối được Gemini.", it)
                }
            } },
            onSpeech = { now ->
                inactivity.heard(now)
                commandGate.onMicSpeech(now)
            },
            send = { pcm ->
                if (online && !stopping.get() && !privacyHold) {
                    val status = bidiClient?.sendAudioChunk(pcm)?.name ?: "OFFLINE"
                    stats.input(status)
                }
            },
            failed = { mainHandler.post {
                if (!stopping.get()) failSession("mic_capture", "Không thu được tiếng từ micro. Đã dừng trợ lý.")
            } },
        ).also { it.start() }
        mainHandler.post(monitor)
        mainHandler.postDelayed({
            if (!stopping.get() && (!online || capture.currentVersion() == null)) {
                failSession("setup_timeout", "Quá thời gian chờ kết nối, micro hoặc ảnh màn hình đầu tiên.")
            }
        }, 25000)
    }

    private fun connect(prefs: android.content.SharedPreferences, apiKey: String) {
        if (!permitted() || inputs?.healthy() != true) return failSession("mic_unavailable", "Micro không hoạt động.")
        publish(true, "Đang kết nối Gemini…", null)
        val selectedModel = GeminiScreenDescriptionLiveClient.MODEL
        LiveControlTrace.event("connecting model=$selectedModel")
        val voiceName = LiveScreenControlSettings.voiceName(prefs).takeIf { it.isNotBlank() }

        val ready: () -> Unit = {
            mainHandler.post {
                if (!stopping.get()) {
                    if (!permitted() || inputs?.healthy() != true) failSession("mic_unavailable", "Micro không hoạt động.")
                    else runCatching {
                        LiveControlTrace.event("connected model=$selectedModel")
                        commandGate.onConnected(SystemClock.elapsedRealtime())
                        online = true
                        frameCapture?.start()
                        updateNotification("Đang điều khiển ($selectedModel)")
                        publish(true, "Đang hoạt động ($selectedModel)", null)
                        LiveRecognition.speak("Đã bật trợ lý điều khiển điện thoại.", false)
                    }.onFailure { failSession("capture_start", "Không bắt đầu được quay màn hình.", it) }
                }
            }
        }
        val disconnected: () -> Unit = {
            stats.summary("disconnected")
            online = false
            commandGate.reset()
            silentOcr?.invalidate()
            controlExecutor?.cancelPending("disconnect")
            outputPlayer?.flush()
            mainHandler.postDelayed({
                if (!online && !stopping.get()) failSession("disconnected", "Mất kết nối với Gemini.")
            }, 15000)
        }
        val handleAudio: (ByteArray) -> Unit = { pcm ->
            if (!stopping.get() && online) {
                commandGate.onModelAudio(SystemClock.elapsedRealtime())
                stats.output()
                outputPlayer?.enqueue(pcm)
            }
        }
        val handleToolCall: (String, String, JSONObject) -> Unit = { callId, name, args ->
            inactivity.active(SystemClock.elapsedRealtime())
            stats.tool()
            val number = LiveControlTrace.received(name, args, privacyHold)
            val executor = controlExecutor
            val callNow = SystemClock.elapsedRealtime()
            if (stopping.get() || executor == null) {
                LiveControlTrace.event("call=$number rejected session_closed")
            } else if (!commandGate.canExecuteTool(name, args, callNow)) {
                LiveControlTrace.event("call=$number blocked no_user_command")
                val blocked = JSONObject()
                    .put("ok", false)
                    .put("blocked", "no_user_command")
                    .put("message", "no_user_command")
                if (!stopping.get() && online) {
                    val status = bidiClient?.sendToolResponse(callId, name, blocked)?.name ?: "OFFLINE"
                    LiveControlTrace.event("call=$number response status=$status result=$blocked")
                }
            } else {
                commandGate.onToolDispatched()
                executor.executeToolCallAsync(number, callId, name, args) { result ->
                    val allowFollowUp = !result.optBoolean("ok", true) ||
                        result.optString("visual_change") in setOf("no_change_detected", "no_fresh_frame") ||
                        name == ScreenControlProtocol.TOOL_TYPE_TEXT
                    commandGate.onToolFinished(allowFollowUp, SystemClock.elapsedRealtime())
                    if (!stopping.get() && online) {
                        val status = bidiClient?.sendToolResponse(callId, name, result)?.name ?: "OFFLINE"
                        LiveControlTrace.event("call=$number response status=$status result=$result")
                        if (status != "SENT" && status != "CANCELLED") mainHandler.post {
                            if (!stopping.get() && online) failSession("response_failed", "Không gửi được kết quả thao tác. Đã dừng.")
                        }
                    } else LiveControlTrace.event("call=$number response skipped offline_or_stopped")
                }
            }
        }
        val handleInterrupted = {
            stats.summary("interrupted")
            commandGate.onInterrupted()
            controlExecutor?.cancelPending("interrupted")
            outputPlayer?.flush()
            Unit
        }
        val handleError: (Throwable) -> Unit = { err ->
            mainHandler.post {
                if (!stopping.get()) {
                    failSession("connection_error", "Lỗi kết nối Gemini Live.", err)
                }
            }
        }
        val handleClosed: (String) -> Unit = { _ ->
            mainHandler.post {
                if (!stopping.get()) failSession("connection_closed", "Phiên Gemini Live đã đóng.")
            }
        }

        val client = GeminiScreenDescriptionLiveClient(
            apiKey = apiKey,
            outputLanguage = "Vietnamese",
            logger = logger,
            listener = object : GeminiScreenDescriptionLiveClient.Listener {
                override fun onSetupComplete() = ready()
                override fun onDisconnect() = disconnected()
                override fun onUserSpeech(text: String) {
                    val now = SystemClock.elapsedRealtime()
                    inactivity.active(now)
                    if (text.isNotBlank()) commandGate.onUserSpeech(now)
                    stats.userSpeech(text, privacyHold)
                    frameCapture?.requestImmediateFrame()
                }
                override fun onAudio(pcm24kMono: ByteArray) = handleAudio(pcm24kMono)
                override fun onTranscript(text: String) = stats.modelText(text)
                override fun onTurnComplete() {
                    val now = SystemClock.elapsedRealtime()
                    inactivity.active(now)
                    commandGate.onTurnComplete(now)
                    stats.summary("response_end")
                }
                override fun onInterrupted() = handleInterrupted()
                override fun onToolCall(callId: String, name: String, args: JSONObject) =
                    handleToolCall(callId, name, args)
                override fun onError(error: Throwable) = handleError(error)
                override fun onClosed(reason: String) = handleClosed(reason)
            },
            voiceName = voiceName,
            proactiveVideo = true,
            screenControlEnabled = true,
        )
        bidiClient = client
        client.connect()
    }

    private fun failSession(reason: String, message: String, error: Throwable? = null) {
        LiveControlTrace.event("failure reason=$reason type=${error?.javaClass?.simpleName ?: "none"}")
        publish(running = false, status = message, error = message)
        LiveRecognition.speak(message, false)
        stopSession(message, preserveError = true)
    }

    private fun stopSession(
        status: String,
        stopSelfAfter: Boolean = true,
        preserveError: Boolean = false,
        announce: Boolean = false,
    ) {
        if (!stopping.compareAndSet(false, true)) return
        directTouchLostAt = 0L
        stats.summary(if (preserveError) "session_failed" else "session_stopped")
        clearPendingStart()
        if (activeInstance === this) activeInstance = null
        online = false
        mainHandler.removeCallbacksAndMessages(null)
        runCatching { inputs?.close() }
        inputs = null
        owner = null
        commandGate.reset()
        runCatching { silentOcr?.close() }
        silentOcr = null
        runCatching { controlExecutor?.close() }
        controlExecutor = null
        runCatching { frameCapture?.stop() }
        frameCapture = null
        runCatching { bidiClient?.close(graceful = true) }
        bidiClient = null
        outputPlayer?.let { player ->
            val audio = player.stats()
            LiveControlTrace.event("audio writtenBytes=${audio.writtenBytes} dropped=${audio.droppedChunks} " +
                "underruns=${player.underruns()}")
            runCatching { player.stop() }
        }
        outputPlayer = null
        val am = audioManager
        val req = audioFocusRequest
        audioManager = null
        audioFocusRequest = null
        if (am != null && req != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            runCatching { am.abandonAudioFocusRequest(req) }
        }
        val projection = mediaProjection
        val callback = projectionCallback
        mediaProjection = null
        projectionCallback = null
        if (projection != null) {
            if (callback != null) runCatching { projection.unregisterCallback(callback) }
            runCatching { projection.stop() }
        }
        if (!preserveError) publish(running = false, status = status, error = null)
        LiveControlTrace.event("session resources_released")
        if (announce) LiveRecognition.speak("Đã tắt trợ lý điều khiển điện thoại.", false)
        if (stopSelfAfter) {
            runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
            stopSelf()
        }
    }

    private fun createChannel() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Trợ lý điều khiển điện thoại",
            NotificationManager.IMPORTANCE_LOW,
        )
        manager.createNotificationChannel(channel)
    }

    private fun buildNotification(text: String): Notification {
        val stopIntent = PendingIntent.getService(
            this,
            0,
            Intent(this, LiveScreenControlService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .setContentTitle("Trợ lý điều khiển điện thoại")
            .setContentText(text)
            .setOngoing(true)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Dừng", stopIntent)
            .build()
    }

    private fun updateNotification(text: String) {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        manager.notify(NOTIFICATION_ID, buildNotification(text))
    }

    @SuppressLint("InlinedApi")
    private fun startForegroundNow(text: String) {
        val type = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION or
            (if (Build.VERSION.SDK_INT >= 30) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0)
        ServiceCompat.startForeground(this, NOTIFICATION_ID, buildNotification(text), type)
    }

    companion object {
        private const val CHANNEL_ID = "meridian_live_screen_control"
        private const val NOTIFICATION_ID = 63790
        private const val DIRECT_TOUCH_GRACE_MS = 1_500L

        const val ACTION_START = "com.google.android.accessibility.talkback.livescreencontrol.START"
        const val ACTION_STOP = "com.google.android.accessibility.talkback.livescreencontrol.STOP"
        const val EXTRA_PROJECTION_CODE = "extra_projection_code"
        const val EXTRA_PROJECTION_DATA = "extra_projection_data"

        @Volatile
        private var activeInstance: LiveScreenControlService? = null

        @JvmStatic
        fun interruptCurrentWork(reason: String) {
            val instance = activeInstance ?: return
            if (instance.stopping.get()) return
            instance.inactivity.active(SystemClock.elapsedRealtime())
            instance.controlExecutor?.cancelPending(reason)
            if (reason != "user_touch") instance.outputPlayer?.flush()
        }

        private val pendingStart = AtomicBoolean(false)
        private val _uiState = MutableStateFlow(UiState())
        val uiState: StateFlow<UiState> = _uiState.asStateFlow()

        @JvmStatic
        fun isRunning(): Boolean = activeInstance != null || _uiState.value.running

        @JvmStatic
        fun markPendingStart() {
            pendingStart.set(true)
        }

        @JvmStatic
        fun hasPendingStart(): Boolean = pendingStart.get()

        @JvmStatic
        fun clearPendingStart() {
            pendingStart.set(false)
        }

        @JvmStatic
        fun stop(context: Context) {
            clearPendingStart()
            val instance = activeInstance ?: return
            instance.online = false
            instance.controlExecutor?.cancelPending("stop")
            if (Looper.myLooper() == Looper.getMainLooper()) instance.stopSession("Đang tắt")
            else instance.mainHandler.post { instance.stopSession("Đang tắt") }
        }

        private fun publish(running: Boolean, status: String, error: String?) {
            _uiState.value = UiState(running = running, status = status, lastError = error)
        }
    }
}
