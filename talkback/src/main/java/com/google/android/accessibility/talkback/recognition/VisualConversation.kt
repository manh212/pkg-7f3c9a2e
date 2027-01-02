package com.google.android.accessibility.talkback.recognition

import android.content.Context
import com.google.android.accessibility.talkback.livescreencontrol.LiveFailure
import com.google.android.accessibility.talkback.livescreencontrol.LiveSessionKeys
import com.google.android.accessibility.utils.SharedPreferencesUtils
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Base64
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

internal object VisualWire {
  const val MODEL = "gemini-live-duplex-1"
  const val URL = "wss://generativelanguage.googleapis.com/v1beta/interactions/live"

  fun setup(screen: Boolean, settings: DescriptionSettings, microphone: Boolean = false): String {
    val instruction = GeminiLiveProtocol.narration("vi-VN", screen, settings, conversational = true) +
      if (microphone) " Micro đang bật. Có thể trả lời câu hỏi." else " Micro đang tắt. Chỉ mô tả hình ảnh."
    val generation = JSONObject().put("thinking_level", "medium")
    if (settings.gemini) generation.put("speech_config", JSONArray().put(JSONObject().put("voice", settings.voice)))
    return JSONObject().put("event_type", "interaction.create").put("model", MODEL)
      .put("store", false).put("system_instruction", instruction).put("generation_config", generation).toString()
  }

  fun video(jpeg: String): String = JSONObject().put("event_type", "input.video.append")
    .put("mime_type", "image/jpeg").put("data", jpeg).toString()

  fun audio(pcm: String): String = JSONObject().put("event_type", "input.audio.append").put("data", pcm).toString()
}

internal class ModelCaptions {
  private var id: String? = null
  private val text = StringBuilder()

  fun accept(event: JSONObject): String? {
    val key = event.optString("transcript_id")
    when (event.optString("event_type")) {
      "output.transcript.start" -> if (event.optString("source").equals("model", ignoreCase = true)) {
        id = key
        text.setLength(0)
      }
      "output.transcript.delta" -> if (key == id && !event.optString("transcription_type").equals("interim", ignoreCase = true)) {
        if (text.length < 4000) text.append(event.optString("text").take(4000 - text.length))
      }
      "output.transcript.stop" -> if (key == id) {
        id = null
        return text.toString().trim().takeIf { it.isNotEmpty() }
      }
    }
    return null
  }
}

internal class VisualConversation(
  private val context: Context,
  key: String,
  private val screen: Boolean,
  private val output: DescriptionOutput,
  microphone: Boolean,
  private val allowed: () -> Boolean,
  private val onReady: () -> Unit,
  private val onText: (String) -> Unit,
  private val onMicrophoneError: () -> Unit,
  private val onError: (String) -> Unit,
  private val connect: (Request, WebSocketListener) -> WebSocket = { request, listener ->
    client.newWebSocket(request, listener)
  },
) : FrameDescriber {
  private val main = Handler(Looper.getMainLooper())
  private val captions = ModelCaptions()
  private val keys = LiveSessionKeys(SharedPreferencesUtils.getSharedPreferences(context), key)
  private val silence = List(4) { VisualWire.audio(Base64.encodeToString(ByteArray(3200 * (it + 1)), Base64.NO_WRAP)) }
  private var input: DescriptionMicrophone? = null
  private var wantsMicrophone = microphone
  private var interaction = ""
  @Volatile private var socket: WebSocket? = null
  @Volatile private var ready = false
  @Volatile private var closed = false
  @Volatile private var lastFrame = -1000L
  private val timeout = Runnable { fail("Trợ lý không phản hồi. Đã dừng mô tả.") }
  private var lastAudio = 0L
  private var deadline = 0L
  private val clock = object : Runnable {
    override fun run() {
      if (!ready || closed) return
      val now = SystemClock.uptimeMillis()
      val blocks = ((now - deadline).coerceAtLeast(0) / 100 + 1).coerceAtMost(4).toInt()
      if (input == null || now - lastAudio >= 250L) {
        if (!allowed()) { fail("Đã dừng trợ lý mô tả"); return }
        send(silence[blocks - 1])
      }
      deadline += blocks * 100L
      if (deadline <= now) deadline = now + 100L
      if (ready && !closed) main.postAtTime(this, deadline)
    }
  }

  init { open() }

  private fun failure(code: Int, reason: String, network: Boolean = false) {
    if (closed) return
    val cause = LiveFailure.classify(code, reason, network)
    val delay = keys.retryDelay(cause, code)
    if (delay == null) {
      fail(cause.description)
      return
    }
    val old = socket
    socket = null
    old?.cancel()
    main.postDelayed({
      if (!closed && allowed()) open(retrying = true) else fail("Đã dừng trợ lý mô tả")
    }, delay)
  }

  private fun open(retrying: Boolean = false) {
    if (keys.key.isBlank()) {
      val cause = keys.initialFailure
      if (cause != null) keys.retryDelay(cause, 0)
      main.post { fail(cause?.description ?: "Chưa thiết lập khóa Gemini API.") }
      return
    }
    if (!retrying) main.postDelayed(timeout, 20000)
    val request = Request.Builder().url(VisualWire.URL)
      .header("x-goog-api-key", keys.key).build()
    socket = connect(request, object : WebSocketListener() {
      override fun onOpen(webSocket: WebSocket, response: Response) {
        main.post {
          if (closed || webSocket !== socket) return@post
          val setup = if (interaction.isEmpty()) VisualWire.setup(screen, output.settings, wantsMicrophone)
            else JSONObject().put("event_type", "interaction.connect").put("id", interaction).toString()
          send(setup)
        }
      }
      override fun onMessage(webSocket: WebSocket, bytes: ByteString) = onMessage(webSocket, bytes.utf8())
      override fun onMessage(webSocket: WebSocket, text: String) {
        if (closed) return
        try {
          val event = JSONObject(text)
          val kind = event.optString("event_type")
          val pcm = if (kind == "output.audio.append") {
            if (!output.settings.gemini || output.settings.volume == 0) return
            val encoded = event.optString("data")
            if (encoded.isEmpty()) return
            require(encoded.length <= 2000000)
            Base64.decode(encoded, Base64.DEFAULT)
          } else null
          main.post {
            if (closed || webSocket !== socket) return@post
            if (!allowed()) { fail("Đã dừng trợ lý mô tả"); return@post }
            when {
              event.has("error") || kind == "error" -> {
                val error = event.optJSONObject("error") ?: event
                failure(error.optInt("code"), error.toString())
              }
              pcm != null -> if (ready) output.stream(pcm) { fail("Không phát được âm thanh của trợ lý") }
              else -> handleEvent(event)
            }
          }
        } catch (_: Exception) {
          main.post { if (webSocket === socket) fail("Không xử lý được phản hồi của trợ lý") }
        }
      }
      override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
        main.post { if (webSocket === socket) failure(response?.code() ?: 0, t.message.orEmpty(), response == null) }
      }
      override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
        webSocket.close(1000, null)
        main.post { if (webSocket === socket) failure(code, reason) }
      }
      override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
        main.post { if (webSocket === socket) failure(code, reason) }
      }
    })
  }

  private fun started() {
    if (ready) return
    if (!allowed()) { fail("Đã dừng trợ lý mô tả"); return }
    main.removeCallbacks(timeout)
    keys.ready()
    ready = true
    setMicrophone(wantsMicrophone)
    deadline = SystemClock.uptimeMillis()
    lastAudio = deadline
    main.post(clock)
    onReady()
  }

  fun setMicrophone(enabled: Boolean) {
    if (wantsMicrophone != enabled && ready && !closed) {
      send(JSONObject().put("event_type", "input.text.append")
        .put("text", if (enabled) "Micro đang bật. Có thể trả lời câu hỏi." else "Micro đang tắt. Chỉ mô tả hình ảnh.").toString())
    }
    wantsMicrophone = enabled
    if (!enabled) {
      input?.close()
      input = null
    } else if (!closed && ready && input == null) {
      input = DescriptionMicrophone(context, output.reference, ::audio) {
        setMicrophone(false)
        onMicrophoneError()
      }.also { it.start() }
    }
  }

  private fun audio(data: String) {
    if (!ready || closed) return
    if (!allowed()) { fail("Đã dừng trợ lý mô tả"); return }
    lastAudio = SystemClock.uptimeMillis()
    send(VisualWire.audio(data))
  }

  private fun send(data: String) {
    val connection = socket ?: return
    if (!closed && (connection.queueSize() > 1024 * 1024L || !connection.send(data))) {
      fail("Kết nối không ổn định. Đã dừng mô tả.")
    }
  }

  override fun canRequest(): Boolean = ready && !closed &&
    SystemClock.elapsedRealtime() - lastFrame >= 1000 && (socket?.queueSize() ?: Long.MAX_VALUE) < 64000L

  override fun describe(jpeg: String, modes: Set<RecognitionMode>, pointAbove: Boolean) {
    if (!canRequest() || !allowed()) return
    if (!screen && RecognitionMode.CAMERA_ASSISTANT !in modes) return
    lastFrame = SystemClock.elapsedRealtime()
    send(VisualWire.video(jpeg))
  }

  private fun handleEvent(event: JSONObject) {
    when (event.optString("event_type")) {
      "interaction.created", "interaction.connected" -> {
        interaction = event.optString("interaction_id").ifBlank { event.optString("id", interaction) }
        started()
      }
      "interaction.requires_reconnection" -> {
        if (interaction.isBlank()) { fail("Kết nối đã kết thúc"); return }
        ready = false
        main.removeCallbacks(clock)
        input?.close()
        input = null
        socket?.close(1000, null)
        open()
      }
      "interaction.completed", "interaction.cancelled", "interaction.canceled" -> fail("Phiên mô tả đã kết thúc")
      "interaction.status_update" -> if (event.optString("status") in listOf("failed", "cancelled", "completed")) {
        fail("Phiên mô tả đã kết thúc")
      }
      "output.transcript.start", "output.transcript.delta", "output.transcript.stop" ->
        captions.accept(event)?.let(onText)
    }
  }

  private fun fail(message: String) {
    if (closed) return
    close()
    onError(message)
  }

  override fun close() {
    if (closed) return
    closed = true
    ready = false
    input?.close()
    input = null
    main.removeCallbacksAndMessages(null)
    output.close()
    socket?.let {
      if (it.queueSize() > 0) {
        it.cancel()
        return@let
      }
      it.send("""{"event_type":"interaction.complete"}""")
      if (!it.close(1000, null)) it.cancel()
    }
    socket = null
  }

  private companion object {
    val client by lazy {
      OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
        .pingInterval(20, TimeUnit.SECONDS).build()
    }
  }
}
