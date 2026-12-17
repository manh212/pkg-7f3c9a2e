package com.google.android.accessibility.talkback.subtitles

import android.media.AudioAttributes
import android.os.Handler
import android.os.Looper
import android.util.Base64
import com.google.android.accessibility.talkback.recognition.GeminiLiveProtocol
import com.oai.geminilivetranslate.audio.StreamingPcmPlayer
import com.oai.geminilivetranslate.network.GeminiLiveClient
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONArray
import org.json.JSONObject

internal class VoicePreview {
  private val handler = Handler(Looper.getMainLooper())
  private val client by lazy { OkHttpClient() }
  private var socket: WebSocket? = null
  private var player: StreamingPcmPlayer? = null
  private var generation = 0

  fun stop() {
    generation++
    handler.removeCallbacksAndMessages(null)
    socket?.cancel()
    socket = null
    player?.stop()
    player = null
  }

  fun play(
    key: String,
    voice: String,
    usage: Int = AudioAttributes.USAGE_MEDIA,
    volume: Int = 100,
    sample: String = "Xin chào, đây là giọng đọc bản dịch của Meridian.",
    failure: () -> Unit,
  ) {
    stop()
    val token = generation
    var received = 0L
    var ended = false
    fun finish() {
      if (generation != token || ended) return
      ended = true
      if (received == 0L) {
        stop()
        failure()
      } else {
        handler.postDelayed({ if (generation == token) stop() }, received * 1000 / 48000 + 400)
      }
    }
    val config = JSONObject().put("responseModalities", JSONArray().put("AUDIO"))
      .put("speechConfig", GeminiLiveClient.speechConfig(voice))
    val setup = JSONObject().put("setup", JSONObject()
      .put("model", "models/" + GeminiLiveProtocol.MODEL)
      .put("generationConfig", config))
    val prompt = JSONObject().put("realtimeInput", JSONObject()
      .put("text", "Đọc đúng một lần câu sau bằng tiếng Việt. $sample"))
    val request = Request.Builder()
      .url("wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent")
      .header("x-goog-api-key", key).build()
    handler.postDelayed({ if (generation == token && !ended) finish() }, 15000)
    socket = client.newWebSocket(request, object : WebSocketListener() {
      override fun onOpen(webSocket: WebSocket, response: Response) {
        webSocket.send(setup.toString())
      }

      override fun onMessage(webSocket: WebSocket, bytes: ByteString) = onMessage(webSocket, bytes.utf8())

      override fun onMessage(webSocket: WebSocket, text: String) {
        try {
          val root = JSONObject(text)
          if (root.has("error")) { handler.post { finish() }; return }
          if (root.has("setupComplete")) webSocket.send(prompt.toString())
          val content = root.optJSONObject("serverContent") ?: return
          val parts = content.optJSONObject("modelTurn")?.optJSONArray("parts")
          for (i in 0 until (parts?.length() ?: 0)) {
            val blob = parts?.optJSONObject(i)?.optJSONObject("inlineData") ?: continue
            if (!blob.optString("mimeType").startsWith("audio/pcm")) continue
            val data = Base64.decode(blob.getString("data"), Base64.DEFAULT)
            handler.post {
              if (token != generation || ended || data.isEmpty()) return@post
              try {
                if (player == null) {
                  player = StreamingPcmPlayer(24000, 48000, 80, usage = usage)
                  player?.setVolume(volume)
                  player?.start()
                }
                if (received + data.size > 480000) { finish(); return@post }
                player?.enqueue(data)
                received += data.size
              } catch (_: RuntimeException) { stop(); failure() }
            }
          }
          if (content.optBoolean("generationComplete") || content.optBoolean("turnComplete")) {
            webSocket.close(1000, null)
            handler.post { finish() }
          }
        } catch (_: Exception) { handler.post { finish() } }
      }

      override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
        handler.post { finish() }
      }

      override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
        handler.post { finish() }
      }
    })
  }
}
