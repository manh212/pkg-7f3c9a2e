package com.google.android.accessibility.talkback.livescreencontrol

import android.annotation.TargetApi
import android.content.Context
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.os.SystemClock
import com.google.android.accessibility.talkback.dictation.AudioSpeechDetector
import com.google.android.accessibility.talkback.recognition.AssistantDuplex
import com.google.android.accessibility.talkback.recognition.AssistantPlayback
import com.google.android.accessibility.talkback.taskassistant.AssistantVoiceActivity
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.sqrt

internal class SpeechInactivity(private val limitMs: Long = LIMIT_MS) {
    private var lastActivity: Long? = null

    @Synchronized fun screenReady(now: Long) {
        if (lastActivity == null) lastActivity = now
    }

    @Synchronized fun heard(now: Long) {
        val last = lastActivity ?: return
        if (now >= last && now - last < limitMs) lastActivity = now
    }

    @Synchronized fun active(now: Long) {
        val last = lastActivity ?: return
        if (now >= last && now - last < limitMs) lastActivity = now
    }

    @Synchronized fun remaining(now: Long): Long {
        val last = lastActivity ?: return limitMs
        return (limitMs - (now - last)).coerceIn(0L, limitMs)
    }

    companion object {
        const val LIMIT_MS = 300_000L
    }
}

internal class MicSpeechDetector(private var voice: AssistantVoiceActivity?) : AutoCloseable {
    private val fallback = AudioSpeechDetector()
    private val pcm = ByteArray(1600)

    fun heard(mic: ShortArray, count: Int): Boolean {
        if (count <= 0) return false
        val detector = voice
        if (detector != null) {
            for (i in 0 until count) {
                pcm[2 * i] = mic[i].toByte()
                pcm[2 * i + 1] = (mic[i].toInt() shr 8).toByte()
            }
            val detected = runCatching { detector.accept(pcm, count * 2) }.getOrNull()
            if (detected != null) return detected
            close()
        }
        var power = 0.0
        for (i in 0 until count) power += mic[i].toDouble() * mic[i]
        return fallback.isSpeechLevel(sqrt(power / count))
    }

    override fun close() {
        val detector = voice
        voice = null
        runCatching { detector?.close() }
    }
}

internal class PlaybackBuffer {
    private class Block(val data: ShortArray, val time: Long)
    private val queue = ArrayBlockingQueue<Block>(3)

    fun offer(data: ShortArray, now: Long) {
        val block = Block(data.copyOf(), now)
        if (!queue.offer(block)) {
            queue.poll()
            queue.offer(block)
        }
    }

    fun take(now: Long): ShortArray? {
        while (true) {
            val block = queue.poll() ?: return null
            if (now - block.time <= 150L) return block.data
        }
    }

    fun clear() = queue.clear()
}

@TargetApi(29)
internal class SessionAudio(
    context: Context,
    private val reference: AssistantPlayback,
    private val onReady: () -> Unit,
    private val onSpeech: (Long) -> Unit,
    private val send: (ByteArray) -> Unit,
    private val failed: () -> Unit,
) : AutoCloseable {
    private val app = context.applicationContext
    private val manager = context.getSystemService(AudioManager::class.java)
    private val closed = AtomicBoolean()
    @Volatile private var input: AudioRecord? = null
    @Volatile private var lastRead = 0L
    @Volatile private var recordingStarted: Long? = null

    fun start() = Thread({ loop() }, "MeridianSessionAudio").start()

    fun healthy(now: Long = SystemClock.elapsedRealtime()): Boolean {
        val mic = input ?: return false
        return !closed.get() && manager?.isMicrophoneMute == false &&
            lastRead > 0 && now - lastRead < 900 &&
            mic.recordingState == AudioRecord.RECORDSTATE_RECORDING &&
            mic.activeRecordingConfiguration?.isClientSilenced != true
    }

    fun expired(now: Long): Boolean {
        val started = recordingStarted ?: return false
        if (lastRead == 0L) return now - started >= 3000L
        return !runCatching { healthy(now) }.getOrDefault(false)
    }

    @android.annotation.SuppressLint("MissingPermission")
    private fun loop() {
        var echo: AcousticEchoCanceler? = null
        var noise: NoiseSuppressor? = null
        var pipeline: AssistantDuplex? = null
        try {
            if (closed.get()) return
            val format = AudioFormat.Builder().setSampleRate(16000)
                .setChannelMask(AudioFormat.CHANNEL_IN_MONO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build()
            val min = AudioRecord.getMinBufferSize(16000, format.channelMask, format.encoding)
            check(min > 0 && manager?.isMicrophoneMute == false)
            val bufferBytes = maxOf(6400, min)
            val duplex = AssistantDuplex(app, reference)
            pipeline = duplex
            synchronized(this) {
                if (closed.get()) return
                duplex.attach()
            }
            val mic = AudioRecord.Builder().setAudioFormat(format).setBufferSizeInBytes(bufferBytes)
                .setAudioSource(duplex.source).build()
            input = mic
            check(mic.state == AudioRecord.STATE_INITIALIZED)
            if (!duplex.softwareEcho) {
                echo = runCatching { AcousticEchoCanceler.create(mic.audioSessionId) }.getOrNull()
                noise = runCatching { NoiseSuppressor.create(mic.audioSessionId) }.getOrNull()
                runCatching { echo?.setEnabled(true) }
                runCatching { noise?.setEnabled(true) }
            }
            LiveControlTrace.event(
                "audio hwAec=${echo?.enabled == true} hwNs=${noise?.enabled == true} " +
                    "aec3=${duplex.softwareEcho} silero=${duplex.hasSilero} headset=${duplex.isHeadset} source=${duplex.source}"
            )
            if (closed.get()) return
            mic.startRecording()
            recordingStarted = SystemClock.elapsedRealtime()
            val samples = ShortArray(320)
            var filled = 0
            val packet = java.io.ByteArrayOutputStream(3200)
            var ready = false
            var lastDiag = SystemClock.elapsedRealtime()
            while (!closed.get()) {
                val count = mic.read(samples, filled, samples.size - filled, AudioRecord.READ_BLOCKING)
                if (closed.get()) break
                check(count > 0)
                val now = SystemClock.elapsedRealtime()
                lastRead = now
                check(healthy(now))
                if (!ready) {
                    ready = true
                    onReady()
                }
                filled += count
                if (filled < samples.size) continue
                filled = 0
                val previous = duplex.speaking
                val pcm = duplex.process(samples, samples.size, now)
                if (duplex.speaking) onSpeech(now)
                packet.write(pcm)
                if (packet.size() >= 3200 || previous != duplex.speaking) {
                    if (!closed.get()) send(packet.toByteArray())
                    packet.reset()
                }
                if (now - lastDiag >= 15_000L) {
                    lastDiag = now
                    LiveControlTrace.event("audio duplex_stats ${duplex.summary()}")
                }
            }
        } catch (error: Exception) {
            if (!closed.get()) {
                LiveControlTrace.event("audio mic_capture_failed type=${error.javaClass.simpleName}")
                failed()
            }
        } finally {
            closed.set(true)
            pipeline?.let { LiveControlTrace.event("audio duplex_end ${it.summary()}") }
            pipeline?.close()
            runCatching { echo?.release() }
            runCatching { noise?.release() }
            runCatching { input?.stop() }
            runCatching { input?.release() }
            input = null
        }
    }

    @Synchronized override fun close() {
        closed.set(true)
        runCatching { input?.stop() }
    }
}
