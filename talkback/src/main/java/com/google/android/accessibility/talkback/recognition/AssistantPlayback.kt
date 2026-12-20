package com.google.android.accessibility.talkback.recognition

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioTrack
import android.media.MediaRecorder
import android.os.SystemClock
import android.util.Log
import cn.enaium.webrtc.aec3.*
import com.google.android.accessibility.talkback.TalkBackService
import com.google.android.accessibility.talkback.taskassistant.SileroSpeechProbability
import com.google.android.accessibility.utils.output.FailoverTextToSpeech
import java.util.ArrayDeque
import kotlin.math.roundToInt
import kotlin.math.sqrt

internal class AssistantPlayback {
  @Volatile private var consumer: AssistantDuplex? = null
  private var lastTrack: AudioTrack? = null
  private var lastHead = 0L
  private var frames = 0L

  @Synchronized fun attach(next: AssistantDuplex) {
    consumer = next
  }

  @Synchronized fun detach(old: AssistantDuplex) {
    if (consumer === old) consumer = null
  }

  fun written(track: AudioTrack, bytes: ByteArray, offset: Int, length: Int) {
    if (lastTrack !== track) {
      lastTrack = track
      frames = 0
      lastHead = 0
    }
    runCatching {
      val head = track.playbackHeadPosition.toLong() and 0xffffffffL
      if (head < lastHead) frames = 0
      lastHead = head
      frames += length / 2
      val target = consumer ?: return
      val queued = (frames - head)
        .coerceIn(0L, track.bufferSizeInFrames.toLong())
      target.render(bytes, offset, length, 24000, (queued / 24).toInt(), track.routedDevice?.type)
    }
  }
}

internal class VoiceGate {
  private var consecutive = 0
  private var lastVoice = 0L
  var active = false
    private set

  fun update(probability: Float?, level: Float, loudspeaker: Boolean, now: Long) {
    val required = when {
      probability == null -> if (loudspeaker) 6 else 2
      loudspeaker -> 4
      else -> 2
    }
    val detected = when {
      probability == null -> level >= (if (loudspeaker) 900f else 180f)
      active -> probability >= 0.35f && (!loudspeaker || level >= 160f)
      loudspeaker -> probability >= 0.68f && level >= 300f
      else -> probability >= 0.45f
    }
    if (detected) {
      consecutive++
      if (active || consecutive >= required) {
        lastVoice = now
        active = true
      }
    } else {
      consecutive = 0
      if (now - lastVoice >= 500) active = false
    }
  }
}

private class EchoFilter : AutoCloseable {
  private val cleanup = ArrayDeque<() -> Unit>()
  private val control: Aec3EchoControl
  private val speaker: Aec3AudioBuffer
  private val microphone: Aec3AudioBuffer
  private val frame = FloatArray(160)
  private var position = 0
  private var phase = 0
  private var integral = 0f

  init {
    try {
      val config = createAec3Config()
      cleanup.push { config.close() }
      config.setDelayDefaultDelay(25)
      config.setFilterInitialStateSeconds(0.5f)
      config.setFilterConservativeInitialPhase(false)
      val env = createAec3Environment()
      cleanup.push { env.close() }
      val factory = createAec3FactoryWithConfig(config)
      cleanup.push { factory.close() }
      control = createAec3EchoControl(factory, env, 16000, 1, 1)
      cleanup.push { control.close() }
      speaker = createAec3AudioBuffer(16000, 1)
      cleanup.push { speaker.close() }
      microphone = createAec3AudioBuffer(16000, 1)
      cleanup.push { microphone.close() }
    } catch (error: Throwable) {
      close()
      throw error
    }
  }

  fun resetResampler() {
    phase = 0
    position = 0
    integral = 0f
  }

  fun render(data: ByteArray, offset: Int, length: Int, rate: Int, delay: Int) {
    control.setAudioBufferDelay(delay.coerceIn(0, 350))
    for (i in offset until offset + length - 1 step 2) {
      val sample = (data[i].toInt() and 255) or (data[i + 1].toInt() shl 8)
      var remaining = 16000
      while (remaining > 0) {
        val weight = minOf(remaining, rate - phase)
        integral += sample.toFloat() * weight
        remaining -= weight
        phase += weight
        if (phase == rate) {
          frame[position++] = integral / rate
          phase = 0
          integral = 0f
          if (position == frame.size) {
            position = 0
            speaker.writeChannel(0, frame)
            control.analyzeRender(speaker)
          }
        }
      }
    }
  }

  fun clean(frame: FloatArray): FloatArray {
    microphone.writeChannel(0, frame)
    control.analyzeCapture(microphone)
    control.processCapture(microphone, false)
    return microphone.readChannel(0)
  }

  override fun close() {
    while (cleanup.isNotEmpty()) runCatching { cleanup.pop().invoke() }
  }
}

internal class AssistantDuplex(context: Context, private val playback: AssistantPlayback) : AutoCloseable {
  private var filter = runCatching { EchoFilter() }.getOrNull()
  private var vad = runCatching {
    context.assets.open("online-assistant/silero_vad.onnx").use { SileroSpeechProbability(it.readBytes()) }
  }.getOrNull()
  private val gate = VoiceGate()
  val softwareEcho get() = filter != null
  val source get() = if (softwareEcho) MediaRecorder.AudioSource.VOICE_RECOGNITION else MediaRecorder.AudioSource.VOICE_COMMUNICATION
  val speaking get() = gate.active
  private val frame = FloatArray(160)
  private val window = FloatArray(512)
  private var filled = 0
  private var power = 0.0
  private val history = ArrayDeque<ByteArray>()
  private var historyBytes = 0
  private var tail = 0L
  private var bypass = false
  private var lastRate = 0
  private var closed = false
  private var passed = 0L
  private var suppressed = 0L
  private val tts = FailoverTextToSpeech.PcmObserver { rate, bytes ->
    render(bytes, 0, bytes.size, rate, 100, null)
  }

  init {
    playback.attach(this)
    FailoverTextToSpeech.assistantPcm.set(tts)
    Log.i("MeridianDuplex", "aec3=$softwareEcho silero=${vad != null}")
  }

  @Synchronized fun render(data: ByteArray, start: Int, length: Int, rate: Int, delay: Int, route: Int?) {
    if (closed || rate !in 8000..96000 || length < 2) return
    if (route != null) {
      bypass = route in headsetTypes
    }
    if ((start + 1 until start + length step 4).any { data[it].toInt() !in -1..0 }) {
      tail = SystemClock.elapsedRealtime() + delay + 380L
    }
    if (bypass) return
    runCatching {
      if (lastRate != 0 && lastRate != rate) filter?.resetResampler()
      lastRate = rate
      filter?.render(data, start, length, rate, delay)
    }.onFailure { dropFilter() }
  }

  private fun dropFilter() {
    filter?.close()
    filter = null
    Log.w("MeridianDuplex", "AEC3 disabled for this session")
  }

  @Synchronized fun process(input: ShortArray, count: Int, now: Long): ByteArray {
    require(count in 160..input.size && count % 160 == 0)
    if (closed) return ByteArray(count * 2)
    if (TalkBackService.getInstance()?.speechController?.isSpeaking == true) tail = now + 380
    val strict = !bypass && now < tail
    val bytes = ByteArray(count * 2)
    val previous = speaking
    for (start in 0 until count step 160) {
      for (i in frame.indices) frame[i] = input[start + i].toFloat()
      val data = if (bypass) frame else runCatching { filter?.clean(frame) ?: frame }
        .getOrElse { dropFilter(); frame }
      var energy = 0.0
      for (i in frame.indices) {
        val value = data[i].roundToInt().coerceIn(-32768, 32767)
        bytes[(start + i) * 2] = value.toByte()
        bytes[(start + i) * 2 + 1] = (value shr 8).toByte()
        energy += value.toDouble() * value
        val model = vad ?: continue
        power += value.toDouble() * value
        window[filled++] = value / 32768f
        if (filled == window.size) {
          filled = 0
          val probability = runCatching { model.predict(window) }.getOrElse {
            runCatching { model.close() }
            vad = null
            null
          }
          if (probability != null) gate.update(probability, sqrt(power / window.size).toFloat(), strict, now)
          power = 0.0
        }
      }
      if (vad == null) gate.update(null, sqrt(energy / 160).toFloat(), strict, now)
    }
    if (!speaking) {
      suppressed++
      history.addLast(bytes)
      historyBytes += bytes.size
      while (historyBytes > 8000) {
        val head = history.removeFirst()
        val excess = historyBytes - 8000
        historyBytes -= minOf(excess, head.size)
        if (excess < head.size) history.addFirst(head.copyOfRange(excess, head.size))
      }
      return ByteArray(bytes.size)
    }
    passed++
    if (previous || historyBytes == 0) return bytes
    val result = ByteArray(historyBytes + bytes.size)
    var offset = 0
    while (history.isNotEmpty()) {
      val chunk = history.removeFirst()
      chunk.copyInto(result, offset)
      offset += chunk.size
    }
    bytes.copyInto(result, offset)
    historyBytes = 0
    return result
  }

  @Synchronized override fun close() {
    closed = true
    FailoverTextToSpeech.assistantPcm.compareAndSet(tts, null)
    playback.detach(this)
    filter?.close()
    runCatching { vad?.close() }
    history.clear()
    Log.i("MeridianDuplex", "passed=$passed suppressed=$suppressed headset=$bypass")
  }

  private companion object {
    @android.annotation.SuppressLint("InlinedApi")
    val headsetTypes = setOf(AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
      AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_USB_HEADSET,
      AudioDeviceInfo.TYPE_HEARING_AID, AudioDeviceInfo.TYPE_BLE_HEADSET)
  }
}
