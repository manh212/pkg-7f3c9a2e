package com.google.android.accessibility.talkback.recognition

import android.os.Looper
import android.util.Base64
import com.google.android.accessibility.talkback.actor.gemini.AiApiKeyPool
import com.google.android.accessibility.talkback.actor.gemini.AiProvider
import com.google.android.accessibility.talkback.actor.gemini.GeminiFailure
import com.google.android.accessibility.talkback.livescreencontrol.LiveControlTrace
import com.google.android.accessibility.talkback.livescreencontrol.LiveFailure
import com.google.android.accessibility.utils.SharedPreferencesUtils
import java.time.Duration
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class VisualConversationTest {
  private class Socket(private val request: Request) : WebSocket {
    val sent = mutableListOf<JSONObject>()
    var stopped = false
    override fun request() = request
    var queuedBytes = 0L
    override fun queueSize() = queuedBytes
    override fun send(text: String): Boolean { sent.add(JSONObject(text)); return true }
    override fun send(bytes: ByteString) = false
    override fun close(code: Int, reason: String?): Boolean { stopped = true; return true }
    override fun cancel() { stopped = true }
  }

  @Test fun bothAssistantsUseDuplexWithIndependentVisualPriorities() {
    val settings = DescriptionSettings(gemini = true, voice = "Puck")
    val camera = JSONObject(VisualWire.setup(false, settings))
    assertEquals("gemini-live-duplex-1", camera.getString("model"))
    assertEquals("interaction.create", camera.getString("event_type"))
    assertFalse(camera.getBoolean("store"))
    assertFalse(camera.has("input"))
    assertEquals("Puck", camera.getJSONObject("generation_config").getJSONArray("speech_config")
      .getJSONObject(0).getString("voice"))
    assertTrue(camera.getString("system_instruction").contains("Bỏ qua chữ trang trí hoặc chữ vụn ở hậu cảnh không liên quan"))
    val screen = JSONObject(VisualWire.setup(true, settings))
    assertEquals("gemini-live-duplex-1", screen.getString("model"))
    assertEquals("interaction.create", screen.getString("event_type"))
    assertFalse(screen.getBoolean("store"))
    val prompt = screen.getString("system_instruction")
    assertTrue(prompt.contains("bỏ qua thanh thời lượng"))
    assertTrue(prompt.contains("câu hỏi nối tiếp"))
    assertFalse(prompt.contains("Bạn chỉ nhận hình ảnh"))
    assertFalse(prompt.contains("hãy trả lời đúng một từ: NONE"))
    assertEquals("input.audio.append", JSONObject(VisualWire.audio("AAA=")).getString("event_type"))
    assertEquals("image/jpeg", JSONObject(VisualWire.video("AQI=")).getString("mime_type"))
  }

  @Test fun mutedCameraSendsSilenceAndAcceptsFramesWhileSpeakingThenStops() {
    verifyMutedSession(false, RecognitionMode.CAMERA_ASSISTANT)
  }

  @Test fun screenWithoutMicrophoneKeepsTheDuplexClockAndClosesTheSession() {
    verifyMutedSession(true, RecognitionMode.SCENES)
  }

  private fun verifyMutedSession(screen: Boolean, mode: RecognitionMode) {
    val context = RuntimeEnvironment.getApplication()
    val main = shadowOf(Looper.getMainLooper())
    lateinit var socket: Socket
    lateinit var listener: WebSocketListener
    val errors = mutableListOf<String>()
    val conversation = VisualConversation(context, "test-key", screen,
      DescriptionOutput(context, DescriptionSettings()), false, { true }, {}, {},
      { errors.add("microphone") }, errors::add) { request, callbacks ->
        listener = callbacks
        Socket(request).also { socket = it }
      }
    listener.onOpen(socket, Response.Builder().request(socket.request()).code(101)
      .protocol(Protocol.HTTP_1_1).message("Switching Protocols").build())
    main.idle()
    assertFalse(socket.request().url().toString().contains("test-key"))
    assertTrue(socket.request().url().toString().endsWith("/v1beta/interactions/live"))
    assertEquals("gemini-live-duplex-1", socket.sent.single().getString("model"))
    assertFalse(conversation.canRequest())
    listener.onMessage(socket, """{"event_type":"interaction.created","interaction_id":"abc"}""")
    main.idle()
    conversation.describe("abc", setOf(mode), false)
    listener.onMessage(socket, """{"event_type":"output.audio.start"}""")
    main.idleFor(Duration.ofMillis(1100))
    socket.queuedBytes = 128000L
    assertFalse(conversation.canRequest())
    val before = socket.sent.size
    main.idleFor(Duration.ofMillis(200))
    assertTrue(socket.sent.size > before)
    socket.queuedBytes = 0
    assertTrue(conversation.canRequest())
    conversation.describe("def", setOf(mode), false)
    assertEquals(2, socket.sent.count { it.optString("event_type") == "input.video.append" })
    val audio = socket.sent.filter { it.optString("event_type") == "input.audio.append" }
    assertTrue(audio.size >= 5)
    audio.forEach { assertArrayEquals(ByteArray(3200), Base64.decode(it.getString("data"), Base64.DEFAULT)) }
    conversation.close()
    val sent = socket.sent.size
    main.idleFor(Duration.ofSeconds(2))
    assertTrue(socket.stopped)
    assertEquals(sent, socket.sent.size)
    assertEquals("interaction.complete", socket.sent.last().getString("event_type"))
    assertTrue(errors.isEmpty())
  }

  @Test fun anExhaustedKeyDoesNotOpenAnEmptyOrRepeatedConnection() {
    val context = RuntimeEnvironment.getApplication()
    val prefs = SharedPreferencesUtils.getSharedPreferences(context)
    val errors = mutableListOf<String>()
    AiApiKeyPool.clearRuntimeState()
    try {
      AiApiKeyPool.reportFailure(prefs, AiProvider.GEMINI, "test-key", GeminiFailure.Kind.QUOTA)
      val conversation = VisualConversation(context, "test-key", false,
        DescriptionOutput(context, DescriptionSettings()), false, { true }, {}, {},
        {}, errors::add) { _, _ -> throw AssertionError("A cooling-down key must not reconnect.") }
      shadowOf(Looper.getMainLooper()).idle()
      assertEquals(listOf(LiveFailure.QUOTA.description), errors)
      conversation.close()
    } finally {
      AiApiKeyPool.clearRuntimeState()
      LiveControlTrace.clear()
    }
  }

  @Test fun overlappingUserWordsAreNeverReadAsModelReplies() {
    val captions = ModelCaptions()
    fun event(kind: String, id: String, text: String = "", type: String = "final") =
      captions.accept(JSONObject().put("event_type", "output.transcript.$kind")
        .put("transcript_id", id).put("source", id).put("text", text).put("transcription_type", type))
    event("start", "model")
    event("delta", "model", "wrong", "interim")
    event("delta", "model", "Bảng ")
    event("start", "user")
    event("delta", "user", "đọc lại")
    assertNull(event("stop", "user"))
    event("delta", "model", "giá")
    assertEquals("Bảng giá", event("stop", "model"))
    assertNull(event("stop", "model"))
  }
}
