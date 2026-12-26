package com.google.android.accessibility.talkback.recognition

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.AudioTrack
import android.media.MediaRecorder
import android.os.SystemClock
import android.util.Log
import cn.enaium.webrtc.aec3.*
import com.google.android.accessibility.talkback.TalkBackService
import com.google.android.accessibility.talkback.taskassistant.SileroSpeechProbability
import com.google.android.accessibility.utils.output.FailoverTextToSpeech
import java.util.ArrayDeque
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

internal fun computeResidualDelayMs(trackQueuedMs: Int, renderQueueMs: Int): Int =
  ((trackQueuedMs - renderQueueMs).coerceAtLeast(0) + 80).coerceIn(40, 250)

internal class AssistantPlayback {
  @Volatile var meridianVoice = false
  @Volatile private var consumer: AssistantDuplex? = null
  @Synchronized fun attach(next: AssistantDuplex) {
    consumer = next
  }

  @Synchronized fun detach(old: AssistantDuplex) {
    if (consumer === old) consumer = null
  }

  fun written(track: AudioTrack, bytes: ByteArray, offset: Int, length: Int) {
    val delay = runCatching { delayMs(track.bufferSizeInFrames) }.getOrDefault(100)
    written(track, bytes, offset, length, delay)
  }

  fun written(track: AudioTrack, bytes: ByteArray, offset: Int, length: Int, queuedMs: Int) {
    val target = consumer ?: return
    target.render(bytes, offset, length, 24000, queuedMs)
  }

  fun flushed() {
    val target = consumer ?: return
    target.clearRender()
  }

  internal fun delayMs(frames: Int): Int =
    if (frames <= 0) 100 else (frames / 24).coerceIn(20, 350)
}

internal class RenderConverter(private val output: (FloatArray) -> Unit) {
  private val frame = FloatArray(160)
  private var index = 0
  private var rate = 0
  private var phase = 0
  private var first = 0f
  private var sum = 0f
  private var prev = 0f
  private var curr = 0f
  private var hasPrev = false

  fun reset() {
    index = 0
    phase = 0
    first = 0f
    sum = 0f
    prev = 0f
    curr = 0f
    hasPrev = false
  }

  private fun emit(sample: Float) {
    frame[index++] = sample
    if (index == frame.size) {
      index = 0
      output(frame)
    }
  }

  fun append(bytes: ByteArray, start: Int, length: Int, sampleRate: Int) {
    if (sampleRate != rate) {
      rate = sampleRate
      reset()
    }
    for (i in start until start + length - 1 step 2) {
      val sample = ((bytes[i].toInt() and 255) or (bytes[i + 1].toInt() shl 8)).toFloat()
      if (rate == 24000) {
        val filtered = if (!hasPrev) {
          hasPrev = true
          prev = sample
          curr = sample
          sample
        } else {
          val out = 0.25f * prev + 0.5f * curr + 0.25f * sample
          prev = curr
          curr = sample
          out
        }
        when (phase) {
          0 -> first = filtered
          1 -> sum = filtered
          2 -> {
            emit(first)
            emit((sum + filtered) * 0.5f)
          }
        }
        phase = (phase + 1) % 3
      } else {
        var units = 16000
        while (units > 0) {
          val amount = minOf(rate - phase, units)
          sum += amount * sample
          units -= amount
          phase += amount
          if (phase == rate) {
            emit(sum / rate)
            sum = 0f
            phase = 0
          }
        }
      }
    }
  }
}

internal class RenderQueue(private val maxFrames: Int = 45) {
  private val frames = ArrayDeque<FloatArray>()
  private val silence = FloatArray(160)
  val queuedFrames: Int get() = frames.size
  val queuedMs: Int get() = frames.size * 10

  fun enqueue(samples: FloatArray) {
    frames.addLast(samples.copyOf())
    while (frames.size > maxFrames) frames.removeFirst()
  }

  fun pollOrSilence(): FloatArray = if (frames.isEmpty()) silence else frames.removeFirst()

  fun clear() = frames.clear()

  fun hasAudio(frame: FloatArray): Boolean {
    for (sample in frame) {
      if (abs(sample) >= 16f) return true
    }
    return false
  }
}

internal class SpeechPreRoll {
  private val history = ArrayDeque<ByteArray>()
  private var historyBytes = 0

  fun clear() {
    history.clear()
    historyBytes = 0
  }

  fun accept(bytes: ByteArray, speaking: Boolean): ByteArray {
    if (!speaking) {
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
    if (historyBytes == 0) return bytes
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
}

internal class VoiceGate {
  private var consecutive = 0
  private var lastVoice = 0L
  var active = false
    private set

  fun update(probability: Float?, level: Float, loudspeaker: Boolean, now: Long, echoProtected: Boolean = true) {
    val guarded = loudspeaker && !echoProtected
    val required = when {
      probability == null -> if (guarded) 8 else if (loudspeaker) 6 else 2
      guarded -> 5
      loudspeaker -> 4
      else -> 2
    }
    val detected = when {
      probability == null -> level >= (if (guarded) 1400f else if (loudspeaker) 900f else 180f)
      active -> probability >= (if (guarded) 0.45f else 0.35f) && (!loudspeaker || level >= (if (guarded) 350f else 160f))
      guarded -> probability >= 0.80f && level >= 950f
      loudspeaker -> probability >= 0.68f && level >= 300f
      else -> probability >= 0.45f
    }
    if (detected) {
      consecutive++
      if ((active && probability != null) || consecutive >= required) {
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
  private val queue = RenderQueue()
  private val converter: RenderConverter
  private var rendered = 0L
  private var captured = 0L
  private var lastTrackQueuedMs = 0
  private var appliedDelayMs = -1
  private var lastMetrics: Aec3Metrics? = null
  var lastRenderActive = false
    private set
  val converged: Boolean
    get() {
      val metrics = lastMetrics ?: return false
      return metrics.delayMs > 0 && metrics.echoReturnLossEnhancement >= 3.0
    }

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
      converter = RenderConverter { samples -> queue.enqueue(samples) }
    } catch (error: Throwable) {
      close()
      throw error
    }
  }

  fun render(data: ByteArray, offset: Int, length: Int, rate: Int, delay: Int) {
    lastTrackQueuedMs = delay.coerceIn(0, 350)
    converter.append(data, offset, length, rate)
  }

  fun clearRender() {
    queue.clear()
    converter.reset()
    lastRenderActive = false
  }

  fun stats(): String {
    val metrics = runCatching { control.getMetrics() }.getOrNull() ?: lastMetrics
    return "renderFrames=$rendered captureFrames=$captured renderQueue=${queue.queuedFrames} " +
      "appliedDelayMs=$appliedDelayMs erl=${metrics?.echoReturnLoss} " +
      "erle=${metrics?.echoReturnLossEnhancement} delayMs=${metrics?.delayMs}"
  }

  fun clean(frame: FloatArray): FloatArray {
    val renderFrame = queue.pollOrSilence()
    lastRenderActive = queue.hasAudio(renderFrame)
    if (appliedDelayMs < 0) {
      appliedDelayMs = 80
      control.setAudioBufferDelay(appliedDelayMs)
    } else if (lastRenderActive || queue.queuedFrames > 0) {
      val targetDelay = computeResidualDelayMs(lastTrackQueuedMs, queue.queuedMs)
      if (abs(targetDelay - appliedDelayMs) >= 10) {
        control.setAudioBufferDelay(targetDelay)
        appliedDelayMs = targetDelay
      }
    }
    speaker.writeChannel(0, renderFrame)
    control.analyzeRender(speaker)
    rendered++
    microphone.writeChannel(0, frame)
    control.analyzeCapture(microphone)
    control.processCapture(microphone, false)
    captured++
    if (captured % 25L == 0L) {
      lastMetrics = runCatching { control.getMetrics() }.getOrNull()
    }
    return microphone.readChannel(0)
  }

  override fun close() {
    while (cleanup.isNotEmpty()) runCatching { cleanup.pop().invoke() }
  }
}

internal class AssistantDuplex(context: Context, private val playback: AssistantPlayback) : AutoCloseable {
  private var filter = runCatching { EchoFilter() }.getOrNull()
  private var vad = runCatching {
    (runCatching {
      com.google.android.accessibility.talkback.licensing.ServerAssetVault.openAsset(
        context, "models", "silero_vad.onnx", "assistant"
      )
    }.getOrElse {
      context.assets.open("online-assistant/silero_vad.onnx")
    }).use { SileroSpeechProbability(it.readBytes()) }
  }.getOrNull()
  private val gate = VoiceGate()
  val softwareEcho get() = filter != null
  val hasSilero get() = vad != null
  val isHeadset get() = bypass
  val source get() = when {
    !softwareEcho -> MediaRecorder.AudioSource.VOICE_COMMUNICATION
    manager?.getProperty(AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED) == "true" ->
      MediaRecorder.AudioSource.UNPROCESSED
    else -> MediaRecorder.AudioSource.VOICE_RECOGNITION
  }
  val speaking get() = gate.active
  private val frame = FloatArray(160)
  private val window = FloatArray(512)
  private var filled = 0
  private val preRoll = SpeechPreRoll()
  private var tail = 0L
  private val manager = context.applicationContext.getSystemService(AudioManager::class.java)
  private var checkedAt = SystemClock.elapsedRealtime()
  private var bypass = headsetConnected()
  private var ttsObserved = false
  private var lastModelRender = 0L
  private var lastDelayMs = 0
  private var closed = false
  private var passed = 0L
  private var suppressed = 0L
  private val tts = FailoverTextToSpeech.PcmObserver { rate, bytes ->
    render(bytes, 0, bytes.size, rate, 100, true)
  }

  fun attach() {
    playback.attach(this)
    FailoverTextToSpeech.assistantPcm.set(tts)
    Log.i("MeridianDuplex", "aec3=$softwareEcho silero=${vad != null} headset=$bypass")
  }

  private fun headsetConnected(): Boolean = runCatching {
    manager?.getDevices(AudioManager.GET_DEVICES_OUTPUTS)?.any { it.type in headsetTypes } == true
  }.getOrDefault(false)

  private fun updateRoute(now: Long) {
    if (now - checkedAt >= 1500L) {
      checkedAt = now
      val nextBypass = headsetConnected()
      if (nextBypass && !bypass) filter?.clearRender()
      bypass = nextBypass
    }
  }

  @Synchronized fun clearRender() {
    if (closed) return
    filter?.clearRender()
  }

  @Synchronized fun render(data: ByteArray, start: Int, length: Int, rate: Int, delay: Int, fromTts: Boolean = false) {
    if (closed || rate !in 8000..96000 || length < 2) return
    val now = SystemClock.elapsedRealtime()
    if (fromTts && !playback.meridianVoice && now - lastModelRender < 400L) return
    if (!fromTts) lastModelRender = now
    lastDelayMs = delay
    updateRoute(now)
    ttsObserved = fromTts
    if ((start + 1 until start + length step 4).any { data[it].toInt() !in -1..0 }) {
      tail = maxOf(tail, now + delay.toLong() + 280L)
    }
    if (bypass) return
    runCatching {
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
    updateRoute(now)
    if ((ttsObserved || playback.meridianVoice) && TalkBackService.getInstance()?.speechController?.isSpeaking == true) tail = now + 380
    val bytes = ByteArray(count * 2)
    for (start in 0 until count step 160) {
      for (i in frame.indices) frame[i] = input[start + i].toFloat()
      val data = if (bypass) frame else runCatching { filter?.clean(frame) ?: frame }
        .getOrElse { dropFilter(); frame }
      if (!bypass && filter?.lastRenderActive == true) {
        tail = maxOf(tail, now + 350L)
      }
      val strict = !bypass && now <= tail
      val echoProtected = filter?.converged == true
      var energy = 0.0
      for (i in frame.indices) {
        val value = data[i].roundToInt().coerceIn(-32768, 32767)
        bytes[(start + i) * 2] = value.toByte()
        bytes[(start + i) * 2 + 1] = (value shr 8).toByte()
        energy += data[i].toDouble() * data[i]
      }
      val rms = sqrt(energy / frame.size).toFloat()
      val model = vad
      if (model == null) {
        gate.update(null, rms, strict, now, echoProtected)
        continue
      }
      for (sample in data) {
        window[filled++] = (sample / 32768f).coerceIn(-1f, 1f)
        if (filled == window.size) {
          filled = 0
          var windowEnergy = 0.0
          for (item in window) {
            val scaled = item * 32768.0
            windowEnergy += scaled * scaled
          }
          val windowRms = sqrt(windowEnergy / window.size).toFloat()
          val probability = runCatching { model.predict(window) }.getOrDefault(0f)
          gate.update(probability, windowRms, strict, now, echoProtected)
        }
      }
    }
    val strict = !bypass && now <= tail
    if (strict && !speaking) preRoll.clear()
    if (speaking) passed++ else suppressed++
    return preRoll.accept(bytes, speaking)
  }

  @Synchronized fun summary(): String =
    "passed=$passed suppressed=$suppressed headset=$bypass aec3=${filter != null} queuedMs=$lastDelayMs ${filter?.stats() ?: "none"}"

  @Synchronized override fun close() {
    if (closed) return
    closed = true
    Log.i("MeridianDuplex", summary())
    FailoverTextToSpeech.assistantPcm.compareAndSet(tts, null)
    playback.detach(this)
    filter?.close()
    runCatching { vad?.close() }
    preRoll.clear()
  }

  private companion object {
    @android.annotation.SuppressLint("InlinedApi")
    val headsetTypes = setOf(AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
      AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_USB_HEADSET,
      AudioDeviceInfo.TYPE_HEARING_AID, AudioDeviceInfo.TYPE_BLE_HEADSET)
  }
}
