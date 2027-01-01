package com.google.android.accessibility.talkback.remotecontrol

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.app.AlertDialog
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.TextView
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Path
import android.graphics.Rect
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.text.SpannableString
import android.text.Spanned
import android.text.style.LocaleSpan
import android.view.KeyEvent
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.TalkBackService
import com.google.android.accessibility.talkback.focusmanagement.FocusProcessorForTapAndTouchExploration
import com.google.android.accessibility.talkback.clipboard.ClipboardHistory
import com.google.android.accessibility.talkback.licensing.AccountSession
import com.google.android.accessibility.utils.Performance
import com.google.android.accessibility.utils.SharedPreferencesUtils
import android.net.ConnectivityManager
import android.net.Network
import com.google.android.accessibility.utils.output.FeedbackController
import com.google.android.accessibility.utils.output.SpeechController
import io.meridian.licensing.VpsConnection
import io.meridian.licensing.VpsTlsPinning
import java.net.InetAddress
import java.net.Socket
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import javax.net.SocketFactory
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject

object RemoteControlManager {
  const val PREF_HOST_CODE = "pref_remote_control_host_code"
  const val PREF_HOST_SPEAK = "pref_remote_control_host_speak"
  const val PREF_KEEP_SCREEN_ON = "pref_remote_control_keep_screen_on"
  const val PREF_AUTO_SAME_ACCOUNT = "pref_remote_control_auto_same_account"
  private const val ECHO_GUARD_KEY = "meridian_remote_echo"
  private const val MAX_RECONNECT_ATTEMPTS = 5

  enum class Role {
    IDLE,
    HOST_WAITING,
    HOST_CONNECTED,
    CONTROLLER_CONNECTING,
    CONTROLLER_CONNECTED,
  }

  data class UiState(
    val role: Role = Role.IDLE,
    val paused: Boolean = false,
    val peerName: String = "",
    val hostCode: String = "",
    val statusText: String = "Chưa kết nối",
    val sessionMode: RemoteSessionMode = RemoteSessionMode.FULL,
  )

  private val mainHandler = Handler(Looper.getMainLooper())
  private val listeners = CopyOnWriteArrayList<(UiState) -> Unit>()

  private class NoDelaySocketFactory : SocketFactory() {
    private val delegate = getDefault()
    private fun configure(s: Socket): Socket {
      runCatching { s.tcpNoDelay = true }
      return s
    }
    override fun createSocket(): Socket = configure(delegate.createSocket())
    override fun createSocket(host: String?, port: Int): Socket = configure(delegate.createSocket(host, port))
    override fun createSocket(host: String?, port: Int, localHost: InetAddress?, localPort: Int): Socket =
      configure(delegate.createSocket(host, port, localHost, localPort))
    override fun createSocket(host: InetAddress?, port: Int): Socket = configure(delegate.createSocket(host, port))
    override fun createSocket(address: InetAddress?, port: Int, localAddress: InetAddress?, localPort: Int): Socket =
      configure(delegate.createSocket(address, port, localAddress, localPort))
  }

  private val wsClient: OkHttpClient by lazy {
    val builder = OkHttpClient.Builder()
      .followRedirects(false)
      .followSslRedirects(false)
      .socketFactory(NoDelaySocketFactory())
      .pingInterval(20, TimeUnit.SECONDS)
      .connectTimeout(10, TimeUnit.SECONDS)
      .readTimeout(0, TimeUnit.MILLISECONDS)
      .writeTimeout(10, TimeUnit.SECONDS)
    val factory = VpsTlsPinning.socketFactory()
    val tm = VpsTlsPinning.trustManager()
    if (factory != null && tm != null) {
      builder.sslSocketFactory(factory, tm)
    }
    builder.build()
  }

  @Volatile private var appContext: Context? = null
  @Volatile private var webSocket: WebSocket? = null
  @Volatile private var state: UiState = UiState()
  @Volatile private var wakeLock: PowerManager.WakeLock? = null
  @Volatile private var approvalDialog: AlertDialog? = null
  @Volatile private var autoApprovedTrustedPeer: Pair<String, RemoteSessionMode>? = null
  @Volatile private var fileTipDialog: AlertDialog? = null
  @Volatile internal var waitingFileTipDismiss: Boolean = false
  @Volatile internal var waitingActionConfirm: Boolean = false
  private var actionConfirmDialog: AlertDialog? = null
  private const val PREF_FILE_TIP_SHOWN_PEERS = "pref_remote_control_file_tip_peers"
  private const val MAX_FILE_TIP_PEERS = 3

  // Reconnect tracking
  @Volatile private var manualDisconnect = false
  @Volatile private var lastIsHost = false
  @Volatile private var lastCode = ""
  @Volatile private var reconnectAttempt = 0
  private var reconnectRunnable: Runnable? = null
  private val socketAttempt = java.util.concurrent.atomic.AtomicLong()

  // TTS deduplication
  @Volatile private var lastSpeechText = ""
  @Volatile private var lastSpeechAt = 0L

  // Host remote explore state (for lift-to-type on virtual keyboard)
  @Volatile private var lastExploredIsIme = false
  @Volatile private var lastExploredX = -1f
  @Volatile private var lastExploredY = -1f
  @Volatile private var lastExploredBounds: Rect? = null

  fun init(context: Context) {
    appContext = context.applicationContext
  }

  fun currentState(): UiState = state

  fun addListener(listener: (UiState) -> Unit) {
    listeners.add(listener)
    mainHandler.post { listener(state) }
  }

  fun removeListener(listener: (UiState) -> Unit) {
    listeners.remove(listener)
  }

  fun getSavedHostCode(context: Context): String =
    SharedPreferencesUtils.getSharedPreferences(context).getString(PREF_HOST_CODE, "")?.trim().orEmpty()

  fun saveHostCode(context: Context, code: String) {
    SharedPreferencesUtils.getSharedPreferences(context).edit().putString(PREF_HOST_CODE, code.trim()).apply()
  }

  fun isHostSpeakEnabled(context: Context): Boolean =
    SharedPreferencesUtils.getSharedPreferences(context).getBoolean(PREF_HOST_SPEAK, true)

  fun isKeepScreenOnEnabled(context: Context): Boolean =
    SharedPreferencesUtils.getSharedPreferences(context).getBoolean(PREF_KEEP_SCREEN_ON, true)

  fun isAutoSameAccountEnabled(context: Context): Boolean =
    SharedPreferencesUtils.getSharedPreferences(context).getBoolean(PREF_AUTO_SAME_ACCOUNT, false)

  @JvmStatic
  fun isActiveSession(): Boolean = state.role != Role.IDLE

  @JvmStatic
  fun isConnected(): Boolean =
    state.role == Role.CONTROLLER_CONNECTED || state.role == Role.HOST_CONNECTED

  @JvmStatic
  fun isControllingRemote(): Boolean = state.role == Role.CONTROLLER_CONNECTED && state.sessionMode.allowsControl

  fun isControlAllowed(): Boolean = isConnected() && state.sessionMode.allowsControl

  fun isFileTransferAllowed(): Boolean = isConnected() && state.sessionMode.allowsFileTransfer

  fun startHost(context: Context, rawCode: String) {
    val app = context.applicationContext
    appContext = app
    val code = rawCode.trim()
    if (!Regex("^\\d{6}$").matches(code)) {
      speakLocal("Mã kết nối phải gồm đúng 6 chữ số.", interrupt = true)
      return
    }
    saveHostCode(app, code)
    cancelReconnect()
    manualDisconnect = false
    lastIsHost = true
    lastCode = code
    reconnectAttempt = 0
    disconnectInternal(notifyPeer = true, announce = false, keepReconnectTarget = true)
    updateState(
      UiState(
        role = Role.HOST_WAITING,
        paused = false,
        hostCode = code,
        statusText = "Đang mở phòng với mã $code…",
      )
    )
    openSocket(app, isHost = true, code = code)
  }

  fun startController(context: Context, rawCode: String) {
    val app = context.applicationContext
    appContext = app
    val code = rawCode.trim()
    if (!Regex("^\\d{6}$").matches(code)) {
      speakLocal("Mã kết nối phải gồm đúng 6 chữ số.", interrupt = true)
      return
    }
    cancelReconnect()
    manualDisconnect = false
    lastIsHost = false
    lastCode = code
    reconnectAttempt = 0
    disconnectInternal(notifyPeer = true, announce = false, keepReconnectTarget = true)
    updateState(
      UiState(
        role = Role.CONTROLLER_CONNECTING,
        paused = false,
        hostCode = code,
        statusText = "Đang kết nối tới mã $code…",
      )
    )
    openSocket(app, isHost = false, code = code)
  }

  @JvmStatic
  fun disconnect(reason: String = "user") {
    manualDisconnect = true
    cancelReconnect()
    val wasActive = state.role != Role.IDLE
    disconnectInternal(notifyPeer = true, announce = wasActive && reason != "service_stopped")
  }

  /**
   * Called from TalkBackService.handleOnGestureByIdInternal (raw gestureId BEFORE local mapping).
   * Preserves the host phone's exact gesture configuration. Back-tap bypasses this method.
   */
  @JvmStatic
  fun onRawGesture(gestureId: Int): Boolean {
    val cur = state
    if (cur.role != Role.CONTROLLER_CONNECTED || cur.paused || !cur.sessionMode.allowsControl) return false
    return sendRawGesture(gestureId)
  }

  @Volatile internal var frameSenderOverrideForTest: ((String) -> Boolean)? = null
  @Volatile internal var binaryFrameSenderOverrideForTest: ((ByteArray) -> Boolean)? = null
  @Volatile internal var remoteSoundEnabled: Boolean = true
  @Volatile internal var remoteVibrationEnabled: Boolean = true
  @Volatile private var lastSentHostSound: Boolean? = null
  @Volatile private var lastSentHostVib: Boolean? = null
  @Volatile private var networkCallback: ConnectivityManager.NetworkCallback? = null
  @Volatile private var p2pRestartRunnable: Runnable? = null
  @Volatile internal var mirroredPlaybackListenerForTest: ((String, String) -> Unit)? = null

  internal class FileSession internal constructor(internal val socket: WebSocket?)

  private val fileSessionLock = Any()
  @Volatile private var fileSession: FileSession? = null

  internal class FileRoute(
    val usesP2p: Boolean,
    val send: (String) -> Boolean,
    val sendBinary: ((ByteArray) -> Boolean)? = null,
    val waitForBuffer: () -> Unit,
  )

  private fun invalidateFileSession() {
    synchronized(fileSessionLock) {
      fileSession = null
    }
  }

  private fun isCurrentFileSessionLocked(session: FileSession): Boolean =
    fileSession === session && isConnected() &&
      (session.socket?.let { webSocket === it } ?: (frameSenderOverrideForTest != null))

  internal fun captureFileSession(): FileSession? = synchronized(fileSessionLock) {
    fileSession?.takeIf { isCurrentFileSessionLocked(it) }
  }

  internal fun isCurrentFileSession(session: FileSession): Boolean =
    synchronized(fileSessionLock) { isCurrentFileSessionLocked(session) }

  internal fun openFileRoute(session: FileSession): FileRoute? = synchronized(fileSessionLock) {
    if (!isCurrentFileSessionLocked(session)) return@synchronized null
    val testSender = frameSenderOverrideForTest
    val testBinarySender = binaryFrameSenderOverrideForTest
    val p2p = if (testSender == null) RemoteP2PTransport.openFileLane(session) else null
    val socket = session.socket
    val sendPinned: (String) -> Boolean = when {
      testSender != null -> testSender
      p2p != null -> p2p.send
      socket != null -> { frame -> socket.send(frame) }
      else -> return@synchronized null
    }
    val sendBinaryPinned: ((ByteArray) -> Boolean)? = when {
      testBinarySender != null -> testBinarySender
      p2p != null -> p2p.sendBinary
      else -> null
    }
    FileRoute(
      usesP2p = p2p != null || testBinarySender != null,
      send = { frame ->
        synchronized(fileSessionLock) {
          isCurrentFileSessionLocked(session) && sendPinned(frame)
        }
      },
      sendBinary = sendBinaryPinned?.let { binSend ->
        { packet ->
          synchronized(fileSessionLock) {
            isCurrentFileSessionLocked(session) && binSend(packet)
          }
        }
      },
      waitForBuffer = p2p?.waitForBuffer ?: {},
    )
  }

  internal fun setStateForTest(next: UiState) {
    synchronized(fileSessionLock) {
      if (state.role != next.role || state.peerName != next.peerName || fileSession == null) {
        fileSession = if (next.role == Role.HOST_CONNECTED || next.role == Role.CONTROLLER_CONNECTED)
          FileSession(null) else null
      }
      state = next
    }
  }

  fun isDirectP2pActive(): Boolean = RemoteP2PTransport.isCtrlOpen()

  internal fun sendFastFrame(frame: String): Boolean {
    frameSenderOverrideForTest?.let { return it(frame) }
    if (RemoteP2PTransport.sendCtrl(frame)) return true
    return webSocket?.send(frame) == true
  }

  fun sendRawGesture(gestureId: Int): Boolean {
    val cur = state
    if (cur.role != Role.CONTROLLER_CONNECTED || cur.paused || !cur.sessionMode.allowsControl) return false
    return sendFastFrame("""{"t":"g","id":$gestureId}""")
  }

  fun sendActionFallback(action: String): Boolean {
    val cur = state
    if (cur.role != Role.CONTROLLER_CONNECTED || cur.paused || !cur.sessionMode.allowsControl) return false
    return sendFastFrame(JSONObject().put("t", "a").put("k", action).toString())
  }

  fun sendExplore(nx: Float, ny: Float): Boolean {
    val cur = state
    if (cur.role != Role.CONTROLLER_CONNECTED || cur.paused || !cur.sessionMode.allowsControl) return false
    val xStr = "%.4f".format(java.util.Locale.US, nx)
    val yStr = "%.4f".format(java.util.Locale.US, ny)
    return sendFastFrame("""{"t":"e","x":$xStr,"y":$yStr}""")
  }

  fun sendExploreUp(nx: Float, ny: Float): Boolean {
    val cur = state
    if (cur.role != Role.CONTROLLER_CONNECTED || cur.paused || !cur.sessionMode.allowsControl) return false
    val xStr = "%.4f".format(java.util.Locale.US, nx)
    val yStr = "%.4f".format(java.util.Locale.US, ny)
    return sendFastFrame("""{"t":"u","x":$xStr,"y":$yStr}""")
  }

  fun sendRawFrame(frame: String): Boolean = sendFastFrame(frame)

  @JvmStatic
  fun onKeyEvent(keyEvent: KeyEvent): Boolean {
    val cur = state
    if (cur.role == Role.IDLE) return false
    val code = keyEvent.keyCode

    // Volume Up: disconnect immediately (both host & controller)
    if (code == KeyEvent.KEYCODE_VOLUME_UP) {
      if (keyEvent.action == KeyEvent.ACTION_DOWN && keyEvent.repeatCount == 0) {
        playTone(ToneGenerator.TONE_PROP_NACK, 150)
        disconnect("volume_up")
      }
      return true
    }

    // Volume Down: pause / resume local control (both host & controller)
    if (code == KeyEvent.KEYCODE_VOLUME_DOWN) {
      if (keyEvent.action == KeyEvent.ACTION_DOWN && keyEvent.repeatCount == 0) {
        if (cur.role == Role.CONTROLLER_CONNECTED || cur.role == Role.HOST_CONNECTED) {
          val nextPaused = !cur.paused
          updateState(
            cur.copy(
              paused = nextPaused,
              statusText = buildConnectedStatus(cur.role, cur.peerName, nextPaused, cur.sessionMode),
            )
          )
          sendFastFrame("""{"t":"p","on":$nextPaused}""")
          playTone(if (nextPaused) ToneGenerator.TONE_PROP_BEEP else ToneGenerator.TONE_PROP_ACK, 110)
          val msg = when {
            cur.role == Role.CONTROLLER_CONNECTED && nextPaused ->
              "Đang điều khiển máy của bạn. Nhấn giảm âm lượng lần nữa để quay lại điều khiển thiết bị kia."
            cur.role == Role.CONTROLLER_CONNECTED ->
              "Đã quay lại điều khiển ${cur.peerName}."
            nextPaused ->
              "Đã tạm dừng điều khiển từ xa để bạn dùng máy của mình."
            else ->
              "Đã tiếp tục cho phép ${cur.peerName} điều khiển."
          }
          speakLocal(msg, interrupt = true)
        }
      }
      return true
    }

    // All other hardware / Bluetooth keyboard keys -> forward to host when actively controlling
    if (cur.role == Role.CONTROLLER_CONNECTED && !cur.paused && cur.sessionMode.allowsControl) {
      val payload = JSONObject()
        .put("t", "k")
        .put("a", keyEvent.action)
        .put("c", code)
        .put("m", keyEvent.metaState)
        .put("u", keyEvent.unicodeChar)
        .toString()
      sendFastFrame(payload)
      return true
    }
    return false
  }

  @JvmStatic
  fun onHostSpeech(text: CharSequence?, queueMode: Int, speechParams: Bundle?): Boolean {
    if (text.isNullOrBlank()) return false
    if (speechParams?.getBoolean(ECHO_GUARD_KEY, false) == true) return false
    val cur = state
    if (cur.role != Role.HOST_CONNECTED || cur.paused) return false
    val content = text.toString()
    val now = SystemClock.uptimeMillis()
    if (content == lastSpeechText && now - lastSpeechAt < 120L) {
      val ctx = appContext ?: return false
      return !isHostSpeakEnabled(ctx)
    }
    lastSpeechText = content
    lastSpeechAt = now
    val mode = if ((queueMode and SpeechController.QUEUE_MODE_BIT_INTERRUPT) != 0) "f" else "q"
    val payloadObj = JSONObject()
      .put("t", "s")
      .put("m", mode)
      .put("v", content)
    val langTag = resolveSpeechLanguageTag(text)
    if (!langTag.isNullOrBlank()) {
      payloadObj.put("l", langTag)
    }
    sendFastFrame(payloadObj.toString())
    val ctx = appContext ?: return false
    return !isHostSpeakEnabled(ctx)
  }

  @JvmStatic
  fun sendTextToControlledDevice(text: CharSequence?): Boolean = sendTextToPeer(text)

  @JvmStatic
  fun sendTextToPeer(text: CharSequence?): Boolean {
    val content = text?.toString() ?: return false
    if (content.isEmpty() || !isConnected()) return false
    val payload = JSONObject().put("t", "c").put("v", content).toString()
    return sendFastFrame(payload)
  }

  private fun openSocket(app: Context, isHost: Boolean, code: String) {
    val attempt = socketAttempt.incrementAndGet()
    fun fail(message: String) {
      mainHandler.post {
        if (socketAttempt.get() != attempt) return@post
        manualDisconnect = true
        disconnectInternal(notifyPeer = false, announce = false)
        speakLocal(message, interrupt = true)
      }
    }
    Thread {
      val origin = runCatching { VpsConnection.resolveOrigin(app) }.getOrNull()
      if (origin.isNullOrBlank()) {
        fail("Không thể kết nối máy chủ điều khiển từ xa.")
        return@Thread
      }
      val credential = try {
        AccountSession.remoteBearer(app)
      } catch (_: AccountSession.RemotePermissionDenied) {
        fail("Bạn cần đăng nhập tài khoản Meridian đã kích hoạt dùng thử hoặc bản quyền để dùng điều khiển từ xa.")
        return@Thread
      } catch (_: AccountSession.RemoteServerUnsupported) {
        fail("Máy chủ chưa hỗ trợ phiên điều khiển từ xa mới.")
        return@Thread
      } catch (_: Exception) {
        fail("Không xác minh được phiên điều khiển từ xa. Hãy thử lại.")
        return@Thread
      }
      if (socketAttempt.get() != attempt) return@Thread
      if (!credential.isCurrent(app)) {
        fail("Tài khoản đã thay đổi. Hãy kết nối lại.")
        return@Thread
      }
      val bearer = credential.token
      val wsUrl = origin.replaceFirst("^https://", "wss://").trimEnd('/') + "/api/v1/remote/ws"
      val action = try {
        VpsConnection.actionProof("WS", wsUrl, bearer, null, null)
      } catch (_: java.io.IOException) {
        fail("Không xác minh được thiết bị. Hãy đăng nhập lại.")
        return@Thread
      }
      val req = Request.Builder()
        .url(wsUrl)
        .header("X-Meridian-Action", action)
        .header("Authorization", "Bearer $bearer")
        .build()

      val deviceName = Build.MODEL?.takeIf { it.isNotBlank() } ?: "Thiết bị Meridian"
      val client = wsClient
      mainHandler.post connection@ {
        if (socketAttempt.get() != attempt) return@connection
        if (!credential.isCurrent(app)) {
          fail("Tài khoản đã thay đổi. Hãy kết nối lại.")
          return@connection
        }
        val ws = client.newWebSocket(req, object : WebSocketListener() {
        override fun onOpen(socket: WebSocket, response: Response) {
          if (socketAttempt.get() != attempt || !credential.isCurrent(app)) {
            socket.cancel()
            fail("Tài khoản đã thay đổi. Hãy kết nối lại.")
            return
          }
          if (webSocket !== socket) return
          reconnectAttempt = 0
          val hello = JSONObject().apply {
            put("t", if (isHost) "host" else "join")
            put("code", code)
            put("name", deviceName)
            if (isHost) put("auto_same", isAutoSameAccountEnabled(app))
          }
          socket.send(hello.toString())
        }

        override fun onMessage(socket: WebSocket, text: String) {
          if (webSocket !== socket) return
          handleIncoming(app, text, socket)
        }

        override fun onClosing(socket: WebSocket, code: Int, reason: String) {
          if (code != 1008 || webSocket !== socket) return
          mainHandler.post policy@ {
            if (socketAttempt.get() != attempt || webSocket !== socket) return@policy
            manualDisconnect = true
            cancelReconnect()
            disconnectInternal(notifyPeer = false, announce = false)
            speakLocal("Tài khoản hoặc thiết bị không còn quyền điều khiển từ xa.", interrupt = true)
          }
        }

        override fun onClosed(socket: WebSocket, code: Int, reason: String) {
          if (webSocket !== socket) return
          mainHandler.post closed@ {
            if (socketAttempt.get() != attempt || webSocket !== socket) return@closed
            val wasActive = state.role != Role.IDLE
            if (!manualDisconnect && wasActive && code != 1008 && scheduleReconnect(app)) {
              return@closed
            }
            disconnectInternal(notifyPeer = false, announce = false)
            if (wasActive) {
              playTone(ToneGenerator.TONE_PROP_NACK, 150)
              speakLocal("Đã ngắt kết nối điều khiển từ xa.", interrupt = true)
            }
          }
        }

        override fun onFailure(socket: WebSocket, t: Throwable, response: Response?) {
          if (webSocket !== socket) return
          val httpCode = response?.code() ?: 0
          mainHandler.post failed@ {
            if (socketAttempt.get() != attempt || webSocket !== socket) return@failed
            val wasActive = state.role != Role.IDLE
            if (!manualDisconnect && wasActive && httpCode != 401 && httpCode != 403 && httpCode != 429 && scheduleReconnect(app)) {
              return@failed
            }
            disconnectInternal(notifyPeer = false, announce = false)
            if (wasActive) {
              playTone(ToneGenerator.TONE_PROP_NACK, 160)
              val msg = when (httpCode) {
                401, 403 -> "Tài khoản chưa kích hoạt dùng thử hoặc bản quyền."
                429 -> "Máy chủ điều khiển từ xa đang quá tải, hãy thử lại sau."
                else -> "Mất kết nối điều khiển từ xa."
              }
              speakLocal(msg, interrupt = true)
            }
          }
        }
        })
        webSocket = ws
      }
    }.start()
  }

  private fun scheduleReconnect(app: Context): Boolean {
    if (lastCode.length != 6 || reconnectAttempt >= MAX_RECONNECT_ATTEMPTS) return false
    reconnectAttempt++
    val delayMs = (reconnectAttempt * 1500L).coerceAtMost(6000L)
    invalidateFileSession()
    RemoteFileTransfer.cancelAllIncoming()
    val prev = webSocket
    webSocket = null
    runCatching { prev?.cancel() }
    RemoteP2PTransport.close()
    RemoteTouchOverlay.sync(app, false)
    updateState(state.copy(statusText = "Đang tự động kết nối lại ($reconnectAttempt/$MAX_RECONNECT_ATTEMPTS)…"))
    if (reconnectAttempt == 1) {
      speakLocal("Mạng chập chờn, đang tự động kết nối lại…", interrupt = true)
    }
    cancelReconnect()
    val task = Runnable {
      if (!manualDisconnect && lastCode.length == 6) {
        openSocket(app, isHost = lastIsHost, code = lastCode)
      }
    }
    reconnectRunnable = task
    mainHandler.postDelayed(task, delayMs)
    return true
  }

  private fun cancelReconnect() {
    reconnectRunnable?.let { mainHandler.removeCallbacks(it) }
    reconnectRunnable = null
  }

  private fun handleIncoming(app: Context, raw: String, sourceSocket: WebSocket) {
    if (webSocket !== sourceSocket) return
    val data = runCatching { JSONObject(raw) }.getOrNull() ?: return
    val type = data.optString("t")
    when (type) {
      "hosted" -> {
        val code = data.optString("code")
        val spaced = code.toCharArray().joinToString(" ")
        mainHandler.post {
          updateState(
            UiState(
              role = Role.HOST_WAITING,
              paused = false,
              hostCode = code,
              statusText = "Đang chờ kết nối (Mã: $code)",
            )
          )
          playTone(ToneGenerator.TONE_PROP_BEEP, 100)
          speakLocal("Đang chờ kết nối với mã $spaced. Nhấn tăng âm lượng để hủy.", interrupt = true)
        }
      }
      "wait" -> {
        mainHandler.post {
          updateState(state.copy(statusText = "Đang chờ thiết bị kia chấp nhận…"))
          speakLocal("Đang chờ thiết bị kia chấp nhận kết nối.", interrupt = true)
        }
      }
      "req" -> {
        val peer = data.optString("peer", "Thiết bị khác")
        val peerId = data.optString("peer_id", "").trim()
        mainHandler.post {
          val trusted = if (peerId.isNotEmpty()) RemoteTrustedDevices.find(app, peerId) else null
          if (trusted != null) {
            RemoteTrustedDevices.upsert(app, peerId, peer, trusted.mode)
            autoApprovedTrustedPeer = peer to trusted.mode
            webSocket?.send(
              JSONObject()
                .put("t", "allow")
                .put("mode", trusted.mode.wireValue)
                .toString()
            )
          } else {
            autoApprovedTrustedPeer = null
            showApprovalDialog(app, peer, peerId)
          }
        }
      }
      "req_timeout" -> {
        mainHandler.post {
          dismissApprovalDialog()
      dismissFileTipDialog()
          speakLocal("Yêu cầu kết nối đã hết thời gian chờ.", interrupt = true)
        }
      }
      "ready" -> {
        val peer = data.optString("peer", "Thiết bị khác")
        val mode = RemoteSessionMode.fromWire(data.optString("mode", "full"))
        val iceSpecs = RemoteP2PTransport.parseIceServerSpecs(data.optJSONArray("ice"))
        RemoteP2PTransport.setExtraIceServers(iceSpecs)
        val isHost = state.role == Role.HOST_WAITING || state.role == Role.HOST_CONNECTED || lastIsHost
        val newRole = if (isHost) Role.HOST_CONNECTED else Role.CONTROLLER_CONNECTED
        mainHandler.post {
          val session = synchronized(fileSessionLock) {
            if (webSocket !== sourceSocket) return@post
            FileSession(sourceSocket).also { fileSession = it }
          }
          RemoteFileTransfer.cancelAllIncoming()
          dismissApprovalDialog()
          if (isKeepScreenOnEnabled(app)) acquireWakeLock(app)
          updateState(
            UiState(
              role = newRole,
              paused = false,
              peerName = peer,
              hostCode = state.hostCode.ifEmpty { lastCode },
              statusText = buildConnectedStatus(newRole, peer, false, mode),
              sessionMode = mode,
            )
          )
          playTone(ToneGenerator.TONE_PROP_ACK, 140)
          val trustedAuto = autoApprovedTrustedPeer
          autoApprovedTrustedPeer = null
          val msg = when {
            isHost && trustedAuto != null ->
              "Thiết bị tin cậy ${trustedAuto.first} đã tự động kết nối ở chế độ ${mode.labelVi}. Nhấn phím tăng âm lượng để ngắt ngay."
            mode == RemoteSessionMode.VIEW_ONLY && !isHost ->
              "Đã kết nối ở chế độ chỉ nghe và hướng dẫn. Bạn không thể điều khiển thiết bị kia. Nhấn phím tăng âm lượng để ngắt."
            mode == RemoteSessionMode.VIEW_ONLY && isHost ->
              "$peer đã kết nối ở chế độ chỉ nghe và hướng dẫn. Nhấn phím tăng âm lượng để ngắt."
            mode == RemoteSessionMode.CONTROL_ONLY ->
              "Đã kết nối ở chế độ chỉ điều khiển, không gửi tệp. Nhấn phím giảm âm lượng để tạm dừng, nhấn phím tăng âm lượng để dừng hẳn."
            else ->
              "Đã kết nối. Nhấn phím giảm âm lượng để tạm dừng, nhấn phím tăng âm lượng để dừng hẳn."
          }
          speakLocal(msg, interrupt = true)
          if (mode.allowsFileTransfer) {
            maybeShowFileTransferTipDialog(app, peer)
          }
          registerNetworkCallback(app, session, sourceSocket, isHost)
          if (isHost) {
            installHostFeedbackMirror()
          } else {
            startControllerP2p(app, session, sourceSocket)
          }
        }
      }
      "ro" -> {
        val sdp = data.optString("s")
        val isIceRestart = data.optBoolean("ice_re", false)
        val session = captureFileSession()
        if (sdp.isNotBlank() && session != null && session.socket === sourceSocket) {
          RemoteP2PTransport.handleOffer(
            context = app,
            owner = session,
            sdpText = sdp,
            isIceRestart = isIceRestart,
            sendSignal = { sig -> if (isCurrentFileSession(session)) sourceSocket.send(sig) },
            onFrame = { frame -> if (isCurrentFileSession(session)) handleIncoming(app, frame, sourceSocket) },
            onBinaryFrame = { bytes ->
              synchronized(fileSessionLock) {
                val s = fileSession
                if (s != null && s === session && isCurrentFileSessionLocked(s)) {
                  if (state.sessionMode.allowsFileTransfer) RemoteFileTransfer.handleIncomingBinary(app, bytes)
                }
              }
            },
            onP2pStateChanged = { direct -> if (isCurrentFileSession(session)) onP2pStateChanged(direct) },
          )
        }
      }
      "ra" -> {
        val sdp = data.optString("s")
        val session = captureFileSession()
        if (sdp.isNotBlank() && session != null && session.socket === sourceSocket) {
          RemoteP2PTransport.handleAnswer(session, sdp)
        }
      }
      "ri" -> {
        val cand = data.optString("c")
        val session = captureFileSession()
        if (cand.isNotBlank() && session != null && session.socket === sourceSocket) {
          RemoteP2PTransport.handleIceCandidate(
            session,
            data.optString("m"),
            data.optInt("i", 0),
            cand,
          )
        }
      }
      "g" -> {
        val gestureId = data.optInt("id", 0)
        if (gestureId != 0 && state.role == Role.HOST_CONNECTED && !isHostInputBlocked()) {
          mainHandler.post {
            val service = TalkBackService.getInstance() ?: return@post
            if (isHostInputBlocked()) return@post
            clearHostExploreState()
            if (
              RemoteActionGuard.isActivationGesture(service, gestureId) &&
              maybeGuardHostAction(
                app = app,
                service = service,
                isLongClick = RemoteActionGuard.isLongClickGesture(service, gestureId),
              ) {
                TalkBackService.getInstance()?.performRemoteGesture(gestureId)
              }
            ) {
              return@post
            }
            if (shouldUseDirectScrollDrag(app, service, gestureId)) {
              dispatchRemoteTwoFingerScroll(service, gestureId)
              return@post
            }
            service.performRemoteGesture(gestureId)
          }
        }
      }
      "a" -> {
        // Fallback named action
        val action = data.optString("k")
        if (action.isNotBlank() && state.role == Role.HOST_CONNECTED && !isHostInputBlocked()) {
          mainHandler.post {
            val service = TalkBackService.getInstance() ?: return@post
            if (isHostInputBlocked()) return@post
            clearHostExploreState()
            if (
              RemoteActionGuard.isActivationAction(app, action) &&
              maybeGuardHostAction(
                app = app,
                service = service,
                isLongClick = RemoteActionGuard.isLongClickAction(app, action),
              ) {
                TalkBackService.getInstance()?.performRemoteAction(action)
              }
            ) {
              return@post
            }
            service.performRemoteAction(action)
          }
        }
      }
      "e" -> {
        // Host remote Explore-by-Touch at normalized (x, y)
        if (state.role == Role.HOST_CONNECTED && !isHostInputBlocked()) {
          val nx = data.optDouble("x", -1.0).toFloat()
          val ny = data.optDouble("y", -1.0).toFloat()
          if (nx in 0f..1f && ny in 0f..1f) {
            mainHandler.post { handleRemoteExplore(app, nx, ny) }
          }
        }
      }
      "u" -> {
        // Host remote finger-up (lift-to-type on virtual keyboard)
        if (state.role == Role.HOST_CONNECTED && !isHostInputBlocked()) {
          val nx = data.optDouble("x", -1.0).toFloat()
          val ny = data.optDouble("y", -1.0).toFloat()
          if (nx in 0f..1f && ny in 0f..1f) {
            mainHandler.post { handleRemoteExploreUp(app, nx, ny) }
          }
        }
      }
      "k" -> {
        // Host remote hardware / Bluetooth keyboard event
        if (state.role == Role.HOST_CONNECTED && !isHostInputBlocked()) {
          val action = data.optInt("a", -1)
          val keyCode = data.optInt("c", 0)
          val meta = data.optInt("m", 0)
          val unicode = data.optInt("u", 0)
          if (action >= 0 && keyCode > 0) {
            mainHandler.post {
              val service = TalkBackService.getInstance() ?: return@post
              if (isHostInputBlocked()) return@post
              clearHostExploreState()
              val isEnterActivation = action == KeyEvent.ACTION_DOWN && (
                keyCode == KeyEvent.KEYCODE_ENTER ||
                  keyCode == KeyEvent.KEYCODE_DPAD_CENTER ||
                  keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER
                )
              if (
                isEnterActivation &&
                maybeGuardHostAction(
                  app = app,
                  service = service,
                  isLongClick = false,
                  skipIfEditable = true,
                ) {
                  TalkBackService.getInstance()?.performRemoteKeyEvent(action, keyCode, meta, unicode)
                }
              ) {
                return@post
              }
              service.performRemoteKeyEvent(action, keyCode, meta, unicode)
            }
          }
        }
      }
      "s" -> {
        val text = data.optString("v")
        if (text.isNotBlank() && state.role == Role.CONTROLLER_CONNECTED && !state.paused) {
          val interrupt = data.optString("m", "f") == "f"
          val langTag = data.optString("l").takeIf { it.isNotBlank() }
          mainHandler.post { speakLocal(text, interrupt = interrupt, languageTag = langTag) }
        }
      }
      "c" -> {
        // Peer receives clipboard text (including passwords)
        val text = data.optString("v")
        if (text.isNotEmpty() && isControlAllowed()) {
          mainHandler.post {
            val cm = app.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            cm?.setPrimaryClip(ClipData.newPlainText("Meridian", text))
            runCatching { ClipboardHistory.record(text) }
            webSocket?.send(
              JSONObject()
                .put("t", "s")
                .put("m", "f")
                .put("v", "Đã chép văn bản vào bảng nhớ tạm thiết bị kia, bạn có thể dán ngay.")
                .toString()
            )
          }
        }
      }
      "fb" -> {
        handleFeedbackPolicyFrame(data)
      }
      "fx" -> {
        handleFeedbackEventFrame(data)
      }
      "p2p_re" -> {
        val session = captureFileSession()
        if (session != null && session.socket === sourceSocket && state.role == Role.CONTROLLER_CONNECTED) {
          scheduleP2pRestart(app, session, sourceSocket, 300L)
        }
      }
      "f0", "f1", "f2", "f_cancel", "f_ack", "f_reset", "f_mkdir" -> {
        if (!state.sessionMode.allowsFileTransfer) {
          if (type == "f0") {
            val fid = data.optString("id")
            if (fid.isNotEmpty()) {
              sendFastFrame(JSONObject().put("t", "f_cancel").put("id", fid).toString())
            }
          }
          return
        }
        synchronized(fileSessionLock) {
          val session = fileSession
          if (session != null && session.socket === sourceSocket && isCurrentFileSessionLocked(session)) {
            RemoteFileTransfer.handleIncomingFrame(app, type, data)
          }
        }
      }
      "p" -> {
        val peerPaused = data.optBoolean("on", false)
        mainHandler.post {
          playTone(ToneGenerator.TONE_PROP_BEEP, 90)
          val msg = if (peerPaused) "Thiết bị kia đang tạm dừng điều khiển từ xa." else "Thiết bị kia đã tiếp tục điều khiển từ xa."
          speakLocal(msg, interrupt = true)
        }
      }
      "err" -> {
        val errCode = data.optString("c")
        val msg = when (errCode) {
          "code_in_use" -> "Mã 6 số này đang có thiết bị khác sử dụng, hãy đổi sang 6 số khác."
          "not_found" -> "Không tìm thấy thiết bị đang mở mã này."
          "room_busy" -> "Thiết bị này đang được người khác điều khiển."
          "denied" -> "Thiết bị kia đã từ chối yêu cầu kết nối."
          "timeout" -> "Thiết bị kia không phản hồi yêu cầu kết nối."
          "rate_limited" -> "Bạn thử sai mã quá nhiều lần, hãy đợi một lát."
          "invalid_code" -> "Mã kết nối phải gồm đúng 6 chữ số."
          else -> "Không thể kết nối điều khiển từ xa."
        }
        mainHandler.post {
          manualDisconnect = true
          cancelReconnect()
          disconnectInternal(notifyPeer = false, announce = false)
          playTone(ToneGenerator.TONE_PROP_NACK, 160)
          speakLocal(msg, interrupt = true)
        }
      }
      "bye" -> {
        mainHandler.post {
          manualDisconnect = true
          cancelReconnect()
          disconnectInternal(notifyPeer = false, announce = false)
          playTone(ToneGenerator.TONE_PROP_NACK, 150)
          speakLocal("Thiết bị kia đã ngắt phiên điều khiển từ xa.", interrupt = true)
        }
      }
    }
  }

  private fun getRealScreenSize(service: TalkBackService): Pair<Int, Int> {
    val wm = service.getSystemService(Context.WINDOW_SERVICE) as? android.view.WindowManager
    if (wm != null) {
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        val b = wm.currentWindowMetrics.bounds
        if (b.width() > 0 && b.height() > 0) return Pair(b.width(), b.height())
      } else {
        val dm = android.util.DisplayMetrics()
        @Suppress("DEPRECATION")
        wm.defaultDisplay?.getRealMetrics(dm)
        if (dm.widthPixels > 0 && dm.heightPixels > 0) return Pair(dm.widthPixels, dm.heightPixels)
      }
    }
    val dm = service.resources.displayMetrics
    return Pair(dm.widthPixels.coerceAtLeast(1), dm.heightPixels.coerceAtLeast(1))
  }

  private fun focusNodeOrAncestor(node: AccessibilityNodeInfo): Boolean {
    var cur: AccessibilityNodeInfo? = node
    var depth = 0
    while (cur != null && depth <= 3) {
      if (cur.isAccessibilityFocused) {
        cur.performAction(AccessibilityNodeInfo.ACTION_CLEAR_ACCESSIBILITY_FOCUS)
      }
      if (cur.performAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS)) {
        return true
      }
      cur = cur.parent
      depth++
    }
    return false
  }

  private fun handleRemoteExplore(app: Context, nx: Float, ny: Float) {
    val service = TalkBackService.getInstance() ?: return
    val (w, h) = getRealScreenSize(service)
    val hx = (nx * w).toInt().coerceIn(0, w - 1)
    val hy = (ny * h).toInt().coerceIn(0, h - 1)

    val windows = runCatching { service.windows }.getOrNull() ?: return
    val sorted = windows.sortedWith(
      compareByDescending<AccessibilityWindowInfo> { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }
        .thenByDescending { it.layer }
    )

    for (win in sorted) {
      val winBounds = Rect()
      win.getBoundsInScreen(winBounds)
      if (!winBounds.contains(hx, hy)) continue
      val root = win.root ?: continue
      val hit = findDeepestTargetAt(root, hx, hy)
      if (hit != null) {
        val b = Rect()
        hit.getBoundsInScreen(b)
        val isIme = win.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD
        val sameAsLast = lastExploredBounds == b && lastExploredIsIme == isIme
        lastExploredIsIme = isIme
        lastExploredX = hx.toFloat()
        lastExploredY = hy.toFloat()
        lastExploredBounds = b
        if (!sameAsLast) {
          focusNodeOrAncestor(hit)
        }
        return
      }
    }
  }

  private fun clearHostExploreState() {
    lastExploredIsIme = false
    lastExploredBounds = null
  }

  private fun shouldUseDirectScrollDrag(app: Context, service: TalkBackService, gestureId: Int): Boolean {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return false
    val isTwoFingerSwipe = gestureId == AccessibilityService.GESTURE_2_FINGER_SWIPE_LEFT ||
      gestureId == AccessibilityService.GESTURE_2_FINGER_SWIPE_RIGHT ||
      gestureId == AccessibilityService.GESTURE_2_FINGER_SWIPE_UP ||
      gestureId == AccessibilityService.GESTURE_2_FINGER_SWIPE_DOWN
    if (!isTwoFingerSwipe) return false
    val mapped = service.gestureShortcutMapping?.getActionKeyFromGestureId(gestureId)
    if (mapped.isNullOrBlank()) return true
    return mapped == app.getString(R.string.shortcut_value_unassigned) ||
      mapped == app.getString(R.string.shortcut_value_scroll_left) ||
      mapped == app.getString(R.string.shortcut_value_scroll_right) ||
      mapped == app.getString(R.string.shortcut_value_scroll_up) ||
      mapped == app.getString(R.string.shortcut_value_scroll_down) ||
      mapped == app.getString(R.string.shortcut_value_scroll_forward) ||
      mapped == app.getString(R.string.shortcut_value_scroll_back)
  }

  private fun dispatchRemoteTwoFingerScroll(service: TalkBackService, gestureId: Int) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return
    val (w, h) = getRealScreenSize(service)
    val wf = w.toFloat()
    val hf = h.toFloat()
    val (startX, startY, endX, endY) = when (gestureId) {
      AccessibilityService.GESTURE_2_FINGER_SWIPE_LEFT -> arrayOf(wf * 0.80f, hf * 0.50f, wf * 0.20f, hf * 0.50f)
      AccessibilityService.GESTURE_2_FINGER_SWIPE_RIGHT -> arrayOf(wf * 0.20f, hf * 0.50f, wf * 0.80f, hf * 0.50f)
      AccessibilityService.GESTURE_2_FINGER_SWIPE_UP -> arrayOf(wf * 0.50f, hf * 0.78f, wf * 0.50f, hf * 0.22f)
      AccessibilityService.GESTURE_2_FINGER_SWIPE_DOWN -> arrayOf(wf * 0.50f, hf * 0.22f, wf * 0.50f, hf * 0.78f)
      else -> return
    }
    val path = Path().apply {
      moveTo(startX, startY)
      lineTo(endX, endY)
    }
    val stroke = GestureDescription.StrokeDescription(path, 0L, 240L)
    service.dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null)
  }

  private fun isHostLiftToTypeEnabled(app: Context): Boolean {
    val prefs = SharedPreferencesUtils.getSharedPreferences(app)
    val typingMethod = SharedPreferencesUtils.getIntFromStringPref(
      prefs,
      app.resources,
      R.string.pref_typing_confirmation_key,
      R.string.pref_typing_confirmation_default,
    )
    return typingMethod != FocusProcessorForTapAndTouchExploration.DOUBLE_TAP
  }

  private fun handleRemoteExploreUp(app: Context, nx: Float, ny: Float) {
    val wasIme = lastExploredIsIme
    lastExploredIsIme = false
    lastExploredBounds = null
    if (!wasIme || !isHostLiftToTypeEnabled(app)) return
    val service = TalkBackService.getInstance() ?: return
    val (w, h) = getRealScreenSize(service)
    val hx = (nx * w).coerceIn(0f, (w - 1).toFloat())
    val hy = (ny * h).coerceIn(0f, (h - 1).toFloat())

    val focused = runCatching { service.findFocus(AccessibilityNodeInfo.FOCUS_ACCESSIBILITY) }.getOrNull()
    if (focused != null) {
      val clicked = focused.performAction(AccessibilityNodeInfo.ACTION_CLICK)
      if (clicked) return
    }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
      val path = Path().apply { moveTo(hx, hy) }
      val stroke = GestureDescription.StrokeDescription(path, 0L, 20L)
      service.dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null)
    }
  }

  private fun findDeepestTargetAt(node: AccessibilityNodeInfo, x: Int, y: Int): AccessibilityNodeInfo? {
    if (!node.isVisibleToUser) return null
    val bounds = Rect()
    node.getBoundsInScreen(bounds)
    if (!bounds.contains(x, y)) return null

    for (i in node.childCount - 1 downTo 0) {
      val child = node.getChild(i) ?: continue
      val deeper = findDeepestTargetAt(child, x, y)
      if (deeper != null) return deeper
    }

    val hasLabel = !node.text.isNullOrBlank() || !node.contentDescription.isNullOrBlank()
    val interactive = node.isClickable || node.isFocusable || node.isCheckable || node.isEditable || node.isLongClickable
    return if (hasLabel || interactive) node else null
  }

  private fun applyAccessibilityDialogWindowType(dialog: AlertDialog) {
    val win = dialog.window ?: return
    val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP_MR1) {
      WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
    } else {
      @Suppress("DEPRECATION")
      WindowManager.LayoutParams.TYPE_SYSTEM_ALERT
    }
    win.setType(type)
  }

  private fun showApprovalDialog(app: Context, peerName: String, peerId: String) {
    dismissApprovalDialog()
    playTone(ToneGenerator.TONE_PROP_BEEP2, 180)
    speakLocal("$peerName đang yêu cầu kết nối tới thiết bị của bạn. Chọn Kết nối hoặc Từ chối.", interrupt = true)
    try {
      val ctx = TalkBackService.getInstance() ?: app
      val pad = (20 * ctx.resources.displayMetrics.density).toInt()
      val container = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(pad, pad / 2, pad, pad / 4)
      }
      val msgView = TextView(ctx).apply {
        text = "Thiết bị muốn kết nối: $peerName"
        textSize = 16f
      }
      val trustCheck = CheckBox(ctx).apply {
        text = "Tự động kết nối lần sau"
        isChecked = false
      }
      container.addView(msgView)
      container.addView(trustCheck)

      val dialog = AlertDialog.Builder(ctx)
        .setTitle("Yêu cầu kết nối")
        .setView(container)
        .setCancelable(false)
        .setPositiveButton("Kết nối") { d, _ ->
          val trustNext = trustCheck.isChecked
          d.dismiss()
          approvalDialog = null
          showApprovalModeDialog(app, peerName, peerId, trustNext)
        }
        .setNegativeButton("Từ chối") { d, _ ->
          d.dismiss()
          approvalDialog = null
          webSocket?.send("""{"t":"deny"}""")
        }
        .create()
      applyAccessibilityDialogWindowType(dialog)
      approvalDialog = dialog
      dialog.show()
    } catch (_: Throwable) {
      webSocket?.send("""{"t":"deny"}""")
    }
  }

  private fun showApprovalModeDialog(
    app: Context,
    peerName: String,
    peerId: String,
    trustNextTime: Boolean,
  ) {
    dismissApprovalDialog()
    try {
      val ctx = TalkBackService.getInstance() ?: app
      val modes = RemoteSessionMode.values()
      val labels = modes.map { it.dialogOptionVi }.toTypedArray()
      val dialog = AlertDialog.Builder(ctx)
        .setTitle("Chọn chế độ kết nối cho $peerName")
        .setItems(labels) { d, which ->
          val chosen = modes.getOrNull(which) ?: RemoteSessionMode.FULL
          d.dismiss()
          approvalDialog = null
          if (trustNextTime && peerId.isNotEmpty()) {
            RemoteTrustedDevices.upsert(app, peerId, peerName, chosen)
          }
          webSocket?.send(
            JSONObject()
              .put("t", "allow")
              .put("mode", chosen.wireValue)
              .toString()
          )
        }
        .setNeutralButton("Quay lại") { d, _ ->
          d.dismiss()
          approvalDialog = null
          showApprovalDialog(app, peerName, peerId)
        }
        .setNegativeButton("Từ chối") { d, _ ->
          d.dismiss()
          approvalDialog = null
          webSocket?.send("""{"t":"deny"}""")
        }
        .setCancelable(false)
        .create()
      applyAccessibilityDialogWindowType(dialog)
      approvalDialog = dialog
      dialog.show()
    } catch (_: Throwable) {
      webSocket?.send("""{"t":"deny"}""")
    }
  }

  private fun dismissApprovalDialog() {
    runCatching { approvalDialog?.dismiss() }
    approvalDialog = null
  }

  private fun disconnectInternal(notifyPeer: Boolean, announce: Boolean, keepReconnectTarget: Boolean = false) {
    socketAttempt.incrementAndGet()
    invalidateFileSession()
    val ws = webSocket
    webSocket = null
    if (notifyPeer && ws != null) {
      runCatching { ws.send("""{"t":"bye"}""") }
    }
    runCatching { ws?.close(1000, "done") }
    if (!keepReconnectTarget) {
      lastCode = ""
      reconnectAttempt = 0
    }
    lastExploredIsIme = false
    lastExploredBounds = null
    FeedbackController.setRemoteFeedbackMirror(null)
    lastSentHostSound = null
    lastSentHostVib = null
    remoteSoundEnabled = true
    remoteVibrationEnabled = true
    cancelPendingP2pRestart()
    appContext?.let { unregisterNetworkCallback(it) }
    RemoteP2PTransport.close()
    RemoteFileTransfer.cancelAllIncoming()
    mainHandler.post {
      dismissApprovalDialog()
      dismissFileTipDialog()
      dismissActionConfirmDialog()
      releaseWakeLock()
      updateState(UiState())
      if (announce) {
        speakLocal("Đã ngắt điều khiển từ xa.", interrupt = true)
      }
    }
  }

  private fun updateState(next: UiState) {
    state = next
    val app = appContext
    if (app != null) {
      val overlayActive = next.role == Role.CONTROLLER_CONNECTED &&
        !next.paused &&
        !waitingFileTipDismiss &&
        next.sessionMode.allowsControl
      RemoteTouchOverlay.sync(app, overlayActive)
    }
    for (l in listeners) {
      mainHandler.post { l(next) }
    }
  }

  private fun onP2pStateChanged(direct: Boolean) {
    mainHandler.post {
      val cur = state
      if (cur.role == Role.CONTROLLER_CONNECTED || cur.role == Role.HOST_CONNECTED) {
        updateState(cur.copy(statusText = buildConnectedStatus(cur.role, cur.peerName, cur.paused, cur.sessionMode)))
      }
    }
  }

  private fun buildConnectedStatus(
    role: Role,
    peer: String,
    paused: Boolean,
    mode: RemoteSessionMode = RemoteSessionMode.FULL,
  ): String {
    val link = if (RemoteP2PTransport.isCtrlOpen()) " (P2P trực tiếp)" else " (qua máy chủ)"
    return when {
      mode == RemoteSessionMode.VIEW_ONLY && role == Role.CONTROLLER_CONNECTED ->
        "Đang nghe và hướng dẫn $peer$link"
      mode == RemoteSessionMode.VIEW_ONLY && role == Role.HOST_CONNECTED ->
        "$peer đang nghe màn hình để hướng dẫn$link"
      role == Role.CONTROLLER_CONNECTED && paused ->
        "Tạm dừng (đang dùng máy mình) — kết nối với $peer$link"
      role == Role.CONTROLLER_CONNECTED && mode == RemoteSessionMode.CONTROL_ONLY ->
        "Đang chỉ điều khiển $peer$link"
      role == Role.CONTROLLER_CONNECTED ->
        "Đang điều khiển $peer$link"
      role == Role.HOST_CONNECTED && paused ->
        "Tạm dừng — $peer đang chờ$link"
      role == Role.HOST_CONNECTED && mode == RemoteSessionMode.CONTROL_ONLY ->
        "$peer đang chỉ điều khiển thiết bị này$link"
      role == Role.HOST_CONNECTED ->
        "$peer đang điều khiển thiết bị này$link"
      else -> "Chưa kết nối"
    }
  }

  private fun acquireWakeLock(app: Context) {
    releaseWakeLock()
    runCatching {
      val pm = app.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
      @Suppress("DEPRECATION")
      val wl = pm.newWakeLock(
        PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP,
        "meridian:remote_control"
      )
      wl.setReferenceCounted(false)
      wl.acquire(3 * 60 * 60 * 1000L)
      wakeLock = wl
    }
  }

  private fun releaseWakeLock() {
    runCatching {
      wakeLock?.let { if (it.isHeld) it.release() }
    }
    wakeLock = null
  }

  private fun playTone(tone: Int, durationMs: Int) {
    runCatching {
      val tg = ToneGenerator(AudioManager.STREAM_ACCESSIBILITY, 75)
      tg.startTone(tone, durationMs)
      mainHandler.postDelayed({ runCatching { tg.release() } }, durationMs + 120L)
    }
  }

  internal fun resolveSpeechLanguageTag(text: CharSequence?): String? {
    if (text is Spanned) {
      val spans = text.getSpans(0, text.length, LocaleSpan::class.java)
      val spanLocale = spans.firstOrNull()?.locale
      if (spanLocale != null && spanLocale.language.isNotBlank() && spanLocale.language != "und") {
        return spanLocale.toLanguageTag()
      }
    }
    val preferred = runCatching { TalkBackService.getInstance()?.userPreferredLocale }.getOrNull()
    val locale = preferred ?: Locale.getDefault()
    return locale.takeIf { it.language.isNotBlank() && it.language != "und" }?.toLanguageTag()
  }

  internal fun wrapWithLanguageTag(text: String, languageTag: String?): CharSequence {
    if (languageTag.isNullOrBlank()) return text
    val locale = Locale.forLanguageTag(languageTag.trim())
    if (locale.language.isBlank() || locale.language == "und") return text
    return SpannableString(text).apply {
      setSpan(LocaleSpan(locale), 0, text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }
  }

  @JvmOverloads
  fun speakLocal(text: String, interrupt: Boolean, languageTag: String? = null) {
    if (Looper.myLooper() != Looper.getMainLooper()) {
      mainHandler.post { speakLocal(text, interrupt, languageTag) }
      return
    }
    val service = TalkBackService.getInstance() ?: return
    val sc = runCatching { service.speechController }.getOrNull() ?: return
    val opts = SpeechController.SpeakOptions.create()
      .setQueueMode(if (interrupt) SpeechController.QUEUE_MODE_INTERRUPT else SpeechController.QUEUE_MODE_QUEUE)
    val params = Bundle().apply { putBoolean(ECHO_GUARD_KEY, true) }
    opts.setSpeechParams(params)
    sc.speak(wrapWithLanguageTag(text, languageTag), Performance.EVENT_ID_UNTRACKED, opts)
  }

  internal fun handleFeedbackPolicyFrame(data: JSONObject) {
    remoteSoundEnabled = data.optBoolean("snd", true)
    remoteVibrationEnabled = data.optBoolean("vib", true)
  }

  internal fun handleFeedbackEventFrame(data: JSONObject) {
    if (state.role != Role.CONTROLLER_CONNECTED || state.paused) return
    val kind = data.optString("k")
    val name = data.optString("n")
    if (name.isBlank()) return
    when (kind) {
      "a" -> {
        if (!remoteSoundEnabled) return
        val rate = data.optDouble("r", 1.0).toFloat()
        val vol = data.optDouble("v", 1.0).toFloat()
        mirroredPlaybackListenerForTest?.invoke("a", name)
        mainHandler.post {
          runCatching {
            TalkBackService.getInstance()?.feedbackController?.playRemoteMirroredAuditory(name, rate, vol)
          }
        }
      }
      "h" -> {
        if (!remoteVibrationEnabled) return
        mirroredPlaybackListenerForTest?.invoke("h", name)
        mainHandler.post {
          runCatching {
            TalkBackService.getInstance()?.feedbackController?.playRemoteMirroredHaptic(name)
          }
        }
      }
    }
  }

  private fun sendHostFeedbackPolicy(force: Boolean = false) {
    val fc = runCatching { TalkBackService.getInstance()?.feedbackController }.getOrNull() ?: return
    val snd = fc.isAuditoryEnabled
    val vib = fc.isHapticEnabled
    if (!force && lastSentHostSound == snd && lastSentHostVib == vib) return
    lastSentHostSound = snd
    lastSentHostVib = vib
    sendFastFrame(JSONObject().put("t", "fb").put("snd", snd).put("vib", vib).toString())
  }

  private fun installHostFeedbackMirror() {
    sendHostFeedbackPolicy(force = true)
    FeedbackController.setRemoteFeedbackMirror(
      object : FeedbackController.RemoteFeedbackMirror {
        override fun onAuditoryPlayed(resourceName: String, rate: Float, volume: Float) {
          if (state.role != Role.HOST_CONNECTED || state.paused) return
          sendHostFeedbackPolicy(force = false)
          sendFastFrame(
            JSONObject()
              .put("t", "fx")
              .put("k", "a")
              .put("n", resourceName)
              .put("r", rate.toDouble())
              .put("v", volume.toDouble())
              .toString()
          )
        }

        override fun onHapticPlayed(resourceName: String) {
          if (state.role != Role.HOST_CONNECTED || state.paused) return
          sendHostFeedbackPolicy(force = false)
          sendFastFrame(
            JSONObject()
              .put("t", "fx")
              .put("k", "h")
              .put("n", resourceName)
              .toString()
          )
        }
      }
    )
  }

  private fun startControllerP2p(app: Context, session: FileSession, sourceSocket: WebSocket) {
    RemoteP2PTransport.startOffer(
      context = app,
      owner = session,
      sendSignal = { sig -> if (isCurrentFileSession(session)) sourceSocket.send(sig) },
      onFrame = { frame -> if (isCurrentFileSession(session)) handleIncoming(app, frame, sourceSocket) },
      onBinaryFrame = { bytes ->
        synchronized(fileSessionLock) {
          val s = fileSession
          if (s != null && s === session && isCurrentFileSessionLocked(s)) {
            if (state.sessionMode.allowsFileTransfer) RemoteFileTransfer.handleIncomingBinary(app, bytes)
          }
        }
      },
      onP2pStateChanged = { direct -> if (isCurrentFileSession(session)) onP2pStateChanged(direct) },
      onIceDisconnected = {
        if (isCurrentFileSession(session) && state.role == Role.CONTROLLER_CONNECTED) {
          scheduleP2pRestart(app, session, sourceSocket, 1500L)
        }
      },
    )
  }

  private fun restartControllerP2pInPlace(app: Context, session: FileSession, sourceSocket: WebSocket) {
    RemoteP2PTransport.restartIce(
      context = app,
      owner = session,
      sendSignal = { sig -> if (isCurrentFileSession(session)) sourceSocket.send(sig) },
      onFrame = { frame -> if (isCurrentFileSession(session)) handleIncoming(app, frame, sourceSocket) },
      onBinaryFrame = { bytes ->
        synchronized(fileSessionLock) {
          val s = fileSession
          if (s != null && s === session && isCurrentFileSessionLocked(s)) {
            if (state.sessionMode.allowsFileTransfer) RemoteFileTransfer.handleIncomingBinary(app, bytes)
          }
        }
      },
      onP2pStateChanged = { direct -> if (isCurrentFileSession(session)) onP2pStateChanged(direct) },
      onIceDisconnected = {
        if (isCurrentFileSession(session) && state.role == Role.CONTROLLER_CONNECTED) {
          scheduleP2pRestart(app, session, sourceSocket, 1500L)
        }
      },
    )
  }

  private fun scheduleP2pRestart(app: Context, session: FileSession, sourceSocket: WebSocket, delayMs: Long) {
    cancelPendingP2pRestart()
    val task = Runnable {
      if (isCurrentFileSession(session) && state.role == Role.CONTROLLER_CONNECTED) {
        restartControllerP2pInPlace(app, session, sourceSocket)
      }
    }
    p2pRestartRunnable = task
    mainHandler.postDelayed(task, delayMs)
  }

  private fun cancelPendingP2pRestart() {
    p2pRestartRunnable?.let { mainHandler.removeCallbacks(it) }
    p2pRestartRunnable = null
  }

  private fun registerNetworkCallback(app: Context, session: FileSession, sourceSocket: WebSocket, isHost: Boolean) {
    unregisterNetworkCallback(app)
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return
    runCatching {
      val cm = app.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
      var initialized = false
      val cb = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
          if (!initialized) {
            initialized = true
            return
          }
          if (!isCurrentFileSession(session)) return
          if (isHost) {
            mainHandler.postDelayed({
              if (isCurrentFileSession(session)) {
                runCatching { sourceSocket.send("""{"t":"p2p_re"}""") }
              }
            }, 1200L)
          } else {
            scheduleP2pRestart(app, session, sourceSocket, 1200L)
          }
        }
      }
      cm.registerDefaultNetworkCallback(cb)
      networkCallback = cb
    }
  }

  private fun unregisterNetworkCallback(app: Context) {
    val cb = networkCallback ?: return
    networkCallback = null
    runCatching {
      val cm = app.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
      cm.unregisterNetworkCallback(cb)
    }
  }

  internal fun shouldShowFileTransferTip(context: Context, peerName: String): Boolean {
    val key = peerName.trim().lowercase().ifEmpty { "default_peer" }
    val prefs = SharedPreferencesUtils.getSharedPreferences(context)
    val shown = prefs.getStringSet(PREF_FILE_TIP_SHOWN_PEERS, emptySet()) ?: emptySet()
    if (shown.size >= MAX_FILE_TIP_PEERS) return false
    return !shown.contains(key)
  }

  internal fun markFileTransferTipShown(context: Context, peerName: String) {
    val key = peerName.trim().lowercase().ifEmpty { "default_peer" }
    val prefs = SharedPreferencesUtils.getSharedPreferences(context)
    val updated = HashSet(prefs.getStringSet(PREF_FILE_TIP_SHOWN_PEERS, emptySet()) ?: emptySet())
    updated.add(key)
    prefs.edit().putStringSet(PREF_FILE_TIP_SHOWN_PEERS, updated).apply()
  }

  private fun maybeShowFileTransferTipDialog(app: Context, peerName: String) {
    if (!shouldShowFileTransferTip(app, peerName)) return
    val ctx = TalkBackService.getInstance() ?: return
    dismissFileTipDialog()
    waitingFileTipDismiss = true
    // Temporarily hide controller overlay so user can tap "Đồng ý" on their own screen
    RemoteTouchOverlay.sync(app, false)
    try {
      val builder = AlertDialog.Builder(ctx)
        .setTitle("Hướng dẫn gửi tệp không giới hạn")
        .setMessage(
          "Để chuyển tệp hoặc thư mục không giới hạn dung lượng giữa hai máy, hãy dùng ứng dụng Quản lý tệp Meridian.\n\n" +
            "Khi đứng tại một thư mục hoặc tệp bất kỳ, chỉ cần vuốt xuống là sẽ thấy thao tác gửi sang thiết bị đang kết nối. " +
            "Sau khi chuyển xong, tệp sẽ nằm trong thư mục Tải xuống (Downloads/MeridianRemote) của máy nhận.\n\n" +
            "Nhấn OK để bắt đầu kết nối."
        )
        .setCancelable(false)
        .setPositiveButton("OK") { d, _ ->
          d.dismiss()
          fileTipDialog = null
          markFileTransferTipShown(app, peerName)
          waitingFileTipDismiss = false
          val cur = state
          val overlayActive = cur.role == Role.CONTROLLER_CONNECTED && !cur.paused && cur.sessionMode.allowsControl
          RemoteTouchOverlay.sync(app, overlayActive)
        }
      val dialog = builder.create()
      val win = dialog.window
      if (win != null) {
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP_MR1) {
          WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
        } else {
          @Suppress("DEPRECATION")
          WindowManager.LayoutParams.TYPE_SYSTEM_ALERT
        }
        win.setType(type)
      }
      fileTipDialog = dialog
      dialog.show()
    } catch (_: Throwable) {
      waitingFileTipDismiss = false
      val cur = state
      RemoteTouchOverlay.sync(app, cur.role == Role.CONTROLLER_CONNECTED && !cur.paused)
    }
  }

  private fun dismissFileTipDialog() {
    waitingFileTipDismiss = false
    runCatching { fileTipDialog?.dismiss() }
    fileTipDialog = null
  }

  private fun isHostInputBlocked(): Boolean = !state.sessionMode.allowsControl || state.paused || waitingFileTipDismiss || waitingActionConfirm

  private fun maybeGuardHostAction(
    app: Context,
    service: TalkBackService,
    isLongClick: Boolean,
    skipIfEditable: Boolean = false,
    fallbackExecute: () -> Unit,
  ): Boolean {
    if (!RemoteActionGuard.isConfirmImportantEnabled(app)) return false
    val focused = runCatching { service.findFocus(AccessibilityNodeInfo.FOCUS_ACCESSIBILITY) }.getOrNull()
      ?: return false
    if (skipIfEditable && focused.isEditable) return false
    val win = runCatching { focused.window }.getOrNull()
    val isIme = win?.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD
    val screenContext = listOfNotNull(
      win?.title?.toString(),
      runCatching { service.rootInActiveWindow?.packageName?.toString() }.getOrNull(),
    ).joinToString(" ")
    val label = RemoteActionGuard.matchImportantNode(
      node = focused,
      screenContext = screenContext,
      isImeWindow = isIme,
    ) ?: return false

    val targetCopy = runCatching { AccessibilityNodeInfo.obtain(focused) }.getOrNull()
    showHostActionConfirmDialog(
      app = app,
      service = service,
      label = label,
      targetNode = targetCopy,
      isLongClick = isLongClick,
      fallbackExecute = fallbackExecute,
    )
    return true
  }

  private fun showHostActionConfirmDialog(
    app: Context,
    service: TalkBackService,
    label: String,
    targetNode: AccessibilityNodeInfo?,
    isLongClick: Boolean,
    fallbackExecute: () -> Unit,
  ) {
    dismissActionConfirmDialog()
    waitingActionConfirm = true
    playTone(ToneGenerator.TONE_PROP_BEEP2, 160)
    speakLocal("Cần xác nhận thao tác quan trọng: $label. Chọn Cho phép hoặc Từ chối.", interrupt = true)
    sendPeerSpeech("Đang chờ chủ máy xác nhận: $label")
    try {
      val builder = AlertDialog.Builder(service)
        .setTitle("Xác nhận thao tác quan trọng")
        .setMessage("Thiết bị điều khiển muốn nhấn vào \"$label\". Bạn có muốn cho phép thực hiện thao tác này không?")
        .setCancelable(false)
        .setPositiveButton("Cho phép") { d, _ ->
          d.dismiss()
          actionConfirmDialog = null
          waitingActionConfirm = false
          sendPeerSpeech("Chủ máy đã cho phép.")
          mainHandler.postDelayed({
            var executed = false
            if (targetNode != null) {
              executed = runCatching {
                targetNode.refresh()
                val actionId = if (isLongClick) {
                  AccessibilityNodeInfo.ACTION_LONG_CLICK
                } else {
                  AccessibilityNodeInfo.ACTION_CLICK
                }
                targetNode.performAction(actionId)
              }.getOrDefault(false)
              if (!executed) {
                runCatching { targetNode.performAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS) }
              }
              runCatching { @Suppress("DEPRECATION") targetNode.recycle() }
            }
            if (!executed && state.role == Role.HOST_CONNECTED && !isHostInputBlocked()) {
              fallbackExecute()
            }
          }, 180L)
        }
        .setNegativeButton("Từ chối") { d, _ ->
          d.dismiss()
          actionConfirmDialog = null
          waitingActionConfirm = false
          if (targetNode != null) {
            runCatching { @Suppress("DEPRECATION") targetNode.recycle() }
          }
          speakLocal("Đã từ chối thao tác.", interrupt = true)
          sendPeerSpeech("Chủ máy đã từ chối thao tác $label.")
        }
      val dialog = builder.create()
      val win = dialog.window
      if (win != null) {
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP_MR1) {
          WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
        } else {
          @Suppress("DEPRECATION")
          WindowManager.LayoutParams.TYPE_SYSTEM_ALERT
        }
        win.setType(type)
      }
      actionConfirmDialog = dialog
      dialog.show()
    } catch (_: Throwable) {
      waitingActionConfirm = false
      if (targetNode != null) {
        runCatching { @Suppress("DEPRECATION") targetNode.recycle() }
      }
      fallbackExecute()
    }
  }

  private fun sendPeerSpeech(text: String) {
    if (text.isBlank()) return
    sendFastFrame(
      JSONObject()
        .put("t", "s")
        .put("m", "f")
        .put("v", text)
        .toString()
    )
  }

  private fun dismissActionConfirmDialog() {
    waitingActionConfirm = false
    runCatching { actionConfirmDialog?.dismiss() }
    actionConfirmDialog = null
  }
}
