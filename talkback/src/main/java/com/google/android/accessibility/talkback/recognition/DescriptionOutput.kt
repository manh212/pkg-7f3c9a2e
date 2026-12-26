package com.google.android.accessibility.talkback.recognition

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Base64
import com.google.android.accessibility.talkback.liveaudio.TranslationDucking
import com.oai.geminilivetranslate.audio.StreamingPcmPlayer
import java.io.ByteArrayOutputStream
import org.json.JSONObject

internal class DescriptionAudio {
  private val buffer = ByteArrayOutputStream()
  private var invalid = false

  fun collect(content: JSONObject) {
    if (content.optBoolean("interrupted")) {
      clear()
      return
    }
    val parts = content.optJSONObject("modelTurn")?.optJSONArray("parts") ?: return
    for (index in 0 until parts.length()) {
      val part = parts.optJSONObject(index) ?: continue
      if (part.optBoolean("thought")) continue
      val blob = part.optJSONObject("inlineData") ?: continue
      val mime = blob.optString("mimeType").lowercase().replace(" ", "")
      if (invalid || !mime.startsWith("audio/pcm")) continue
      val encoded = blob.optString("data")
      if (encoded.length > MAX_BYTES * 2 || ("rate=" in mime && "rate=24000" !in mime)) {
        invalid = true
        return
      }
      val pcm = try {
        Base64.decode(encoded, Base64.DEFAULT)
      } catch (_: IllegalArgumentException) {
        invalid = true
        return
      }
      if (buffer.size() + pcm.size > MAX_BYTES) {
        invalid = true
        return
      }
      buffer.write(pcm, 0, pcm.size)
    }
  }

  fun take(): ByteArray? {
    val data = if (invalid || buffer.size() == 0 || buffer.size() % 2 != 0) null else buffer.toByteArray()
    clear()
    return data
  }

  fun clear() {
    buffer.reset()
    invalid = false
  }

  private companion object {
    const val MAX_BYTES = 48000 * 30
  }
}

internal class DescriptionOutput(
  context: Context,
  val settings: DescriptionSettings,
  val reference: AssistantPlayback = AssistantPlayback(),
) {
  init { reference.meridianVoice = !settings.gemini }
  val audio = if (settings.gemini) DescriptionAudio() else null
  private val ducking = if (settings.duck) TranslationDucking(context) else null
  private val handler = Handler(Looper.getMainLooper())
  private var player: StreamingPcmPlayer? = null
  private var pending: Pair<String, ByteArray>? = null
  @Volatile private var closed = false
  @Volatile private var duplex: DuplexPlayback? = null
  @Volatile private var speechUntil = 0L
  val playing: Boolean get() = player != null || (duplex != null && android.os.SystemClock.elapsedRealtime() < speechUntil)

  private var volume = settings.volume

  @Synchronized fun setVolume(percent: Int) {
    volume = percent
    duplex?.setVolume(percent)
  }

  @Synchronized fun stream(data: ByteArray, failure: () -> Unit) {
    if (closed || !settings.gemini || volume == 0 || data.isEmpty()) return
    val output = duplex ?: createPlayback(failure)
    if (!output.append(data)) failure()
  }

  private fun createPlayback(failure: () -> Unit): DuplexPlayback {
    lateinit var playback: DuplexPlayback
    playback = DuplexPlayback(
      settings.copy(volume = volume),
      onWritten = reference::written,
      onFlushed = reference::flushed,
      speech = { bytes ->
        speechUntil = android.os.SystemClock.elapsedRealtime() + 320
        ducking?.pcm(bytes)
      },
      failure = {
        handler.post { if (!closed && duplex === playback) failure() }
      },
    )
    duplex = playback
    playback.start()
    return playback
  }

  fun complete(text: String) {
    pending = audio?.take()?.let { text to it }
  }

  fun speak(text: String) {
    if (closed) return
    val data = pending?.takeIf { it.first == text }?.second
    pending = null
    if (settings.gemini && settings.volume == 0) return
    if (data != null) {
      try {
        val output = StreamingPcmPlayer(24000, 12000, 4, usage = settings.usage, onWritten = reference::written)
        player = output
        output.setVolume(settings.volume)
        output.start()
        val token = Any()
        ducking?.begin(token)
        output.enqueue(data)
        handler.postDelayed({
          if (player === output) {
            player = null
            output.stop()
            ducking?.end(token)
          }
        }, data.size * 1000L / 48000 + 350L)
        return
      } catch (_: RuntimeException) {
        interrupt()
      }
    }
    LiveRecognition.speak(text, false, ducking)
  }

  @Synchronized fun interrupt() {
    handler.removeCallbacksAndMessages(null)
    player?.stop()
    player = null
    duplex?.close()
    duplex = null
    reference.flushed()
    speechUntil = 0L
    ducking?.reset()
  }

  @Synchronized fun close() {
    closed = true
    interrupt()
    pending = null
    audio?.clear()
    ducking?.close()
  }
}
