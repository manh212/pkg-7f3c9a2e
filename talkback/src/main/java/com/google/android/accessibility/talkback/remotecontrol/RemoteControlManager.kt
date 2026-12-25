package com.google.android.accessibility.talkback.remotecontrol

import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.view.KeyEvent
import android.view.WindowManager
import com.google.android.accessibility.talkback.TalkBackService
import com.google.android.accessibility.talkback.licensing.AccountSession
import io.meridian.licensing.VpsConnection
import io.meridian.licensing.VpsTlsPinning
import com.google.android.accessibility.talkback.clipboard.ClipboardHistory
import com.google.android.accessibility.utils.Performance
import com.google.android.accessibility.utils.SharedPreferencesUtils
import com.google.android.accessibility.utils.output.SpeechController
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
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
  )

  private val mainHandler = Handler(Looper.getMainLooper())
  private val listeners = CopyOnWriteArrayList<(UiState) -> Unit>()
  private val wsClient: OkHttpClient by lazy {
    val builder = OkHttpClient.Builder()
      .pingInterval(20, TimeUnit.SECONDS)
      .connectTimeout(12, TimeUnit.SECONDS)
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
  fun isControllingRemote(): Boolean = state.role == Role.CONTROLLER_CONNECTED

  fun startHost(context: Context, rawCode: String) {
    val app = context.applicationContext
    appContext = app
    val code = rawCode.trim()
    if (!Regex("^\\d{6}$").matches(code)) {
      speakLocal("Mã kết nối phải gồm đúng 6 chữ số.", interrupt = true)
      return
    }
    saveHostCode(app, code)
    disconnectInternal(notifyPeer = true, announce = false)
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
    disconnectInternal(notifyPeer = true, announce = false)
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
    val wasActive = state.role != Role.IDLE
    disconnectInternal(notifyPeer = true, announce = wasActive && reason != "service_stopped")
  }

  @JvmStatic
  fun onGesture(action: String?): Boolean {
    if (action.isNullOrBlank()) return false
    val cur = state
    if (cur.role != Role.CONTROLLER_CONNECTED || cur.paused) return false
    val payload = JSONObject().put("t", "a").put("k", action).toString()
    return webSocket?.send(payload) == true
  }

  @JvmStatic
  fun onKeyEvent(keyEvent: KeyEvent): Boolean {
    val cur = state
    if (cur.role == Role.IDLE) return false
    val code = keyEvent.keyCode
    if (code != KeyEvent.KEYCODE_VOLUME_DOWN && code != KeyEvent.KEYCODE_VOLUME_UP) {
      return false
    }
    if (keyEvent.action == KeyEvent.ACTION_UP) {
      return true
    }
    if (keyEvent.action != KeyEvent.ACTION_DOWN || keyEvent.repeatCount > 0) {
      return true
    }
    if (code == KeyEvent.KEYCODE_VOLUME_UP) {
      playTone(ToneGenerator.TONE_PROP_NACK, 160)
      disconnect("volume_up")
      return true
    }
    // KEYCODE_VOLUME_DOWN toggles local control (pause/resume)
    if (cur.role == Role.CONTROLLER_CONNECTED || cur.role == Role.HOST_CONNECTED) {
      val nextPaused = !cur.paused
      updateState(
        cur.copy(
          paused = nextPaused,
          statusText = buildConnectedStatus(cur.role, cur.peerName, nextPaused),
        )
      )
      webSocket?.send(JSONObject().put("t", "p").put("on", nextPaused).toString())
      playTone(if (nextPaused) ToneGenerator.TONE_PROP_BEEP else ToneGenerator.TONE_PROP_ACK, 120)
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
    return true
  }

  @JvmStatic
  fun onHostSpeech(text: CharSequence?, queueMode: Int, speechParams: Bundle?): Boolean {
    if (text.isNullOrBlank()) return false
    if (speechParams?.getBoolean(ECHO_GUARD_KEY, false) == true) return false
    val cur = state
    if (cur.role != Role.HOST_CONNECTED || cur.paused) return false
    val mode = if ((queueMode and SpeechController.QUEUE_MODE_BIT_INTERRUPT) != 0) "f" else "q"
    val payload = JSONObject()
      .put("t", "s")
      .put("m", mode)
      .put("v", text.toString())
      .toString()
    webSocket?.send(payload)
    val ctx = appContext ?: return false
    return !isHostSpeakEnabled(ctx)
  }

  @JvmStatic
  fun sendTextToControlledDevice(text: CharSequence?): Boolean {
    val content = text?.toString() ?: return false
    if (content.isEmpty() || state.role != Role.CONTROLLER_CONNECTED) return false
    val payload = JSONObject().put("t", "c").put("v", content).toString()
    return webSocket?.send(payload) == true
  }

  private fun openSocket(app: Context, isHost: Boolean, code: String) {
    Thread {
      val origin: String? = runCatching { VpsConnection.resolveOrigin(app) }.getOrNull()
      val bearer: String? = runCatching { AccountSession.distributionBearer(app) }.getOrNull()
      if (origin.isNullOrBlank() || bearer.isNullOrBlank()) {
        mainHandler.post {
          disconnectInternal(notifyPeer = false, announce = false)
          speakLocal("Bạn cần đăng nhập tài khoản Meridian đã kích hoạt dùng thử hoặc bản quyền để dùng điều khiển từ xa.", interrupt = true)
        }
        return@Thread
      }
      val wsUrl = origin.replaceFirst("^https://", "wss://").trimEnd('/') + "/api/v1/remote/ws"
      val req = Request.Builder()
        .url(wsUrl)
        .header("Authorization", "Bearer $bearer")
        .build()

      val deviceName = Build.MODEL?.takeIf { it.isNotBlank() } ?: "Thiết bị Meridian"
      val ws = wsClient.newWebSocket(req, object : WebSocketListener() {
        override fun onOpen(socket: WebSocket, response: Response) {
          if (webSocket !== socket) return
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
          handleIncoming(app, text)
        }

        override fun onClosed(socket: WebSocket, code: Int, reason: String) {
          if (webSocket !== socket) return
          mainHandler.post {
            val wasActive = state.role != Role.IDLE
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
          mainHandler.post {
            val wasActive = state.role != Role.IDLE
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
    }.start()
  }

  private fun handleIncoming(app: Context, raw: String) {
    val data = runCatching { JSONObject(raw) }.getOrNull() ?: return
    when (data.optString("t")) {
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
        mainHandler.post { showApprovalDialog(app, peer) }
      }
      "req_timeout" -> {
        mainHandler.post {
          dismissApprovalDialog()
          speakLocal("Yêu cầu kết nối đã hết thời gian chờ.", interrupt = true)
        }
      }
      "ready" -> {
        val peer = data.optString("peer", "Thiết bị khác")
        val isHost = state.role == Role.HOST_WAITING || state.role == Role.HOST_CONNECTED
        val newRole = if (isHost) Role.HOST_CONNECTED else Role.CONTROLLER_CONNECTED
        mainHandler.post {
          dismissApprovalDialog()
          if (isKeepScreenOnEnabled(app)) acquireWakeLock(app)
          updateState(
            UiState(
              role = newRole,
              paused = false,
              peerName = peer,
              hostCode = state.hostCode,
              statusText = buildConnectedStatus(newRole, peer, false),
            )
          )
          playTone(ToneGenerator.TONE_PROP_ACK, 150)
          val msg = if (isHost) {
            "Đã kết nối cho phép $peer điều khiển thiết bị này. Nhấn giảm âm lượng để tạm dừng, tăng âm lượng để ngắt."
          } else {
            "Đã kết nối điều khiển $peer. Nhấn giảm âm lượng để điều khiển máy mình, tăng âm lượng để ngắt."
          }
          speakLocal(msg, interrupt = true)
        }
      }
      "a" -> {
        // Host executes remote action natively
        val action = data.optString("k")
        if (action.isNotBlank() && state.role == Role.HOST_CONNECTED && !state.paused) {
          mainHandler.post {
            TalkBackService.getInstance()?.performRemoteAction(action)
          }
        }
      }
      "s" -> {
        // Controller speaks host's TTS immediately
        val text = data.optString("v")
        if (text.isNotBlank() && state.role == Role.CONTROLLER_CONNECTED && !state.paused) {
          val interrupt = data.optString("m", "f") == "f"
          mainHandler.post { speakLocal(text, interrupt = interrupt) }
        }
      }
      "c" -> {
        // Host receives clipboard text from controller (including passwords)
        val text = data.optString("v")
        if (text.isNotEmpty() && state.role == Role.HOST_CONNECTED) {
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
          "rate_limited" -> "Bạn nhập sai mã quá nhiều lần, hãy thử lại sau ít phút."
          else -> "Không thể kết nối điều khiển từ xa."
        }
        mainHandler.post {
          disconnectInternal(notifyPeer = false, announce = false)
          playTone(ToneGenerator.TONE_PROP_NACK, 150)
          speakLocal(msg, interrupt = true)
        }
      }
      "bye" -> {
        mainHandler.post {
          val wasActive = state.role != Role.IDLE
          disconnectInternal(notifyPeer = false, announce = false)
          if (wasActive) {
            playTone(ToneGenerator.TONE_PROP_NACK, 150)
            speakLocal("Thiết bị kia đã ngắt kết nối điều khiển từ xa.", interrupt = true)
          }
        }
      }
    }
  }

  private fun showApprovalDialog(app: Context, peerName: String) {
    dismissApprovalDialog()
    val service = TalkBackService.getInstance()
    val dialogCtx: Context = service ?: app
    speakLocal("$peerName muốn điều khiển thiết bị này. Chọn Cho phép hoặc Từ chối.", interrupt = true)
    runCatching {
      val dlg = AlertDialog.Builder(dialogCtx, android.R.style.Theme_DeviceDefault_Dialog_Alert)
        .setTitle("Yêu cầu điều khiển từ xa")
        .setMessage("$peerName muốn điều khiển thiết bị này.")
        .setCancelable(false)
        .setPositiveButton("Cho phép") { _, _ ->
          webSocket?.send(JSONObject().put("t", "allow").toString())
        }
        .setNegativeButton("Từ chối") { _, _ ->
          webSocket?.send(JSONObject().put("t", "deny").toString())
        }
        .create()
      if (service != null) {
        dlg.window?.setType(WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY)
      }
      approvalDialog = dlg
      dlg.show()
    }
  }

  private fun dismissApprovalDialog() {
    runCatching { approvalDialog?.dismiss() }
    approvalDialog = null
  }

  private fun disconnectInternal(notifyPeer: Boolean, announce: Boolean) {
    dismissApprovalDialog()
    val ws = webSocket
    webSocket = null
    if (ws != null) {
      if (notifyPeer) runCatching { ws.send("""{"t":"bye"}""") }
      runCatching { ws.close(1000, "bye") }
    }
    releaseWakeLock()
    updateState(UiState(role = Role.IDLE, paused = false, peerName = "", hostCode = "", statusText = "Chưa kết nối"))
    if (announce) {
      speakLocal("Đã ngắt kết nối điều khiển từ xa.", interrupt = true)
    }
  }

  private fun buildConnectedStatus(role: Role, peer: String, paused: Boolean): String = when {
    role == Role.CONTROLLER_CONNECTED && paused -> "Đang tạm dừng (điều khiển máy của bạn) — kết nối với $peer"
    role == Role.CONTROLLER_CONNECTED -> "Đang điều khiển $peer"
    role == Role.HOST_CONNECTED && paused -> "Đang tạm dừng — $peer đang kết nối"
    else -> "Đang cho phép $peer điều khiển"
  }

  private fun updateState(next: UiState) {
    state = next
    mainHandler.post {
      for (l in listeners) l(next)
    }
  }

  private fun speakLocal(text: String, interrupt: Boolean) {
    val svc = TalkBackService.getInstance() ?: return
    val sc = svc.speechController ?: return
    val params = Bundle().apply { putBoolean(ECHO_GUARD_KEY, true) }
    val opts = SpeechController.SpeakOptions.create()
      .setQueueMode(if (interrupt) SpeechController.QUEUE_MODE_INTERRUPT else SpeechController.QUEUE_MODE_QUEUE)
      .setSpeechParams(params)
    sc.speak(text, Performance.EVENT_ID_UNTRACKED, opts)
  }

  private fun playTone(tone: Int, durationMs: Int) {
    runCatching {
      val tg = ToneGenerator(AudioManager.STREAM_ACCESSIBILITY, 80)
      tg.startTone(tone, durationMs)
      mainHandler.postDelayed({ runCatching { tg.release() } }, (durationMs + 80).toLong())
    }
  }

  @Suppress("DEPRECATION")
  private fun acquireWakeLock(app: Context) {
    releaseWakeLock()
    runCatching {
      val pm = app.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
      val wl = pm.newWakeLock(
        PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP,
        "Meridian:RemoteControl"
      )
      wl.acquire(30 * 60 * 1000L)
      wakeLock = wl
    }
  }

  private fun releaseWakeLock() {
    runCatching {
      val wl = wakeLock
      wakeLock = null
      if (wl != null && wl.isHeld) wl.release()
    }
  }
}

// Dedicated /api/v1/remote/ws client (trial/paid accounts only)
