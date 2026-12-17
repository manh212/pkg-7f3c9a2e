package com.google.android.accessibility.talkback.recognition

import android.content.Context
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
  const val CAMERA_MODEL = "gemini-live-duplex-1"
  const val CAMERA_URL = "wss://generativelanguage.googleapis.com/v1beta/interactions/live"
  const val SCREEN_URL = "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"

  fun setup(screen: Boolean, settings: DescriptionSettings): String {
    val instruction = GeminiLiveProtocol.narration("vi-VN", screen, settings, conversational = true)
    if (screen) {
      val root = JSONObject(GeminiLiveProtocol.setup(GeminiLiveProtocol.MODEL, "vi-VN", true, settings))
      root.getJSONObject("setup")
        .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", instruction))))
        .put("proactivity", JSONObject().put("proactiveVideo", true).put("proactiveAudio", true))
      return root.toString()
    }
    val generation = JSONObject().put("thinking_level", "medium")
    if (settings.gemini) generation.put("speech_config", JSONArray().put(JSONObject().put("voice", settings.voice)))
    return JSONObject().put("event_type", "interaction.create").put("model", CAMERA_MODEL)
      .put("store", false).put("system_instruction", instruction).put("generation_config", generation).toString()
  }

  fun video(screen: Boolean, jpeg: String): String = if (screen) GeminiLiveProtocol.video(jpeg)
    else JSONObject().put("event_type", "input.video.append").put("mime_type", "image/jpeg").put("data", jpeg).toString()

  fun audio(screen: Boolean, pcm: String): String = if (screen) {
    JSONObject().put("realtimeInput", JSONObject().put("audio", JSONObject()
      .put("mimeType", "audio/pcm;rate=16000").put("data", pcm))).toString()
  } else JSONObject().put("event_type", "input.audio.append").put("data", pcm).toString()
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
  private val transcript = GeminiLiveResponse()
  private val request = Request.Builder().url(if (screen) VisualWire.SCREEN_URL else VisualWire.CAMERA_URL)
    .header("x-goog-api-key", key).build()
  private val silence = Base64.encodeToString(ByteArray(3200), Base64.NO_WRAP)
  private var input: DescriptionMicrophone? = null
  private var wantsMicrophone = microphone
  private var interaction = ""
  private var socket: WebSocket? = null
  @Volatile private var ready = false
  @Volatile private var closed = false
  @Volatile private var lastFrame = -1000L
  private val timeout = Runnable { fail("Trợ lý không phản hồi. Đã dừng mô tả.") }
  private var lastAudio = -1000L
  private val clock = object : Runnable {
    override fun run() {
      if (!ready || closed || screen) return
      val now = SystemClock.elapsedRealtime()
      if (now - lastAudio >= 150 || input == null) audio(silence)
      if (ready && !closed) main.postDelayed(this, 100)
    }
  }

  init { open() }

  private fun open() {
    main.postDelayed(timeout, 20000)
    socket = connect(request, object : WebSocketListener() {
      override fun onOpen(webSocket: WebSocket, response: Response) {
        main.post {
          if (closed || webSocket !== socket) return@post
          val setup = if (interaction.isEmpty()) VisualWire.setup(screen, output.settings)
            else JSONObject().put("event_type", "interaction.connect").put("id", interaction).toString()
          send(setup)
        }
      }
      override fun onMessage(webSocket: WebSocket, bytes: ByteString) = onMessage(webSocket, bytes.utf8())
      override fun onMessage(webSocket: WebSocket, text: String) {
        main.post {
          if (closed || webSocket !== socket) return@post
          if (!allowed()) { fail("Đã dừng trợ lý mô tả"); return@post }
          try {
            val event = JSONObject(text)
            when {
              event.has("error") || event.optString("event_type") == "error" -> fail("Dịch vụ AI từ chối yêu cầu. Hãy kiểm tra quyền truy cập và hạn mức.")
              screen -> screenEvent(event)
              else -> cameraEvent(event)
            }
          } catch (_: Exception) { fail("Không xử lý được phản hồi của trợ lý") }
        }
      }
      override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
        main.post { if (webSocket === socket) fail("Không kết nối được với trợ lý mô tả") }
      }
      override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
        webSocket.close(1000, null)
        main.post { if (webSocket === socket) fail("Phiên mô tả đã kết thúc") }
      }
      override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
        main.post { if (webSocket === socket) fail("Phiên mô tả đã kết thúc") }
      }
    })
  }

  private fun started() {
    if (ready) return
    if (!allowed()) { fail("Đã dừng trợ lý mô tả"); return }
    main.removeCallbacks(timeout)
    ready = true
    setMicrophone(wantsMicrophone)
    if (!screen) main.post(clock)
    onReady()
  }

  fun setMicrophone(enabled: Boolean) {
    wantsMicrophone = enabled
    if (!enabled) {
      input?.close()
      input = null
    } else if (!closed && ready && input == null) {
      input = DescriptionMicrophone(context, ::audio) {
        setMicrophone(false)
        onMicrophoneError()
      }.also { it.start() }
    }
  }

  private fun audio(data: String) {
    if (!ready || closed) return
    if (!allowed()) { fail("Đã dừng trợ lý mô tả"); return }
    lastAudio = SystemClock.elapsedRealtime()
    send(VisualWire.audio(screen, data))
  }

  private fun send(data: String) {
    val connection = socket ?: return
    if (!closed && (connection.queueSize() > 1024 * 1024L || !connection.send(data))) {
      fail("Kết nối không ổn định. Đã dừng mô tả.")
    }
  }

  override fun canRequest(): Boolean = ready && !closed && SystemClock.elapsedRealtime() - lastFrame >= 1000

  override fun describe(jpeg: String, modes: Set<RecognitionMode>, pointAbove: Boolean) {
    if (!canRequest() || !allowed()) return
    if (!screen && RecognitionMode.CAMERA_ASSISTANT !in modes) return
    lastFrame = SystemClock.elapsedRealtime()
    send(VisualWire.video(screen, jpeg))
  }

  private fun play(data: String) {
    if (!output.settings.gemini || data.isEmpty() || !ready) return
    require(data.length <= 2000000)
    output.stream(Base64.decode(data, Base64.DEFAULT))
  }

  private fun cameraEvent(event: JSONObject) {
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
      "output.audio.append" -> play(event.optString("data"))
      "output.transcript.start", "output.transcript.delta", "output.transcript.stop" ->
        captions.accept(event)?.let(onText)
    }
  }

  private fun screenEvent(event: JSONObject) {
    if (event.has("setupComplete")) { started(); return }
    if (event.has("goAway")) { fail("Phiên mô tả đã kết thúc"); return }
    val content = event.optJSONObject("serverContent") ?: return
    if (content.optBoolean("interrupted")) {
      transcript.clear()
      output.interrupt()
      return
    }
    val parts = content.optJSONObject("modelTurn")?.optJSONArray("parts")
    if (parts != null) for (index in 0 until parts.length()) {
      val part = parts.optJSONObject(index) ?: continue
      if (part.optBoolean("thought")) continue
      val blob = part.optJSONObject("inlineData") ?: continue
      if (blob.optString("mimeType").startsWith("audio/pcm")) play(blob.optString("data"))
    }
    transcript.accept(content)
    if (content.optBoolean("turnComplete")) transcript.take().takeIf { it.isNotBlank() }?.let(onText)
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
      if (!screen) it.send("""{"event_type":"interaction.complete"}""")
      if (!it.close(1000, null)) it.cancel()
    }
    socket = null
  }

  private companion object {
    val client by lazy { OkHttpClient.Builder().pingInterval(20, TimeUnit.SECONDS).build() }
  }
}
