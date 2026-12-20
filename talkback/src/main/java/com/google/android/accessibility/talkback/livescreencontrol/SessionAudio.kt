package com.google.android.accessibility.talkback.livescreencontrol

import android.annotation.TargetApi
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.media.projection.MediaProjection
import android.os.Process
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
    private val projection: MediaProjection,
    private val reference: AssistantPlayback,
    private val includePlayback: Boolean,
    private val onReady: () -> Unit,
    private val onSpeech: (Long) -> Unit,
    private val send: (ByteArray) -> Unit,
    private val failed: () -> Unit,
) : AutoCloseable {
    private val app = context.applicationContext
    private val manager = context.getSystemService(AudioManager::class.java)
    private val closed = AtomicBoolean()
    private val playback = PlaybackBuffer()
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
    private fun capturePlayback(format: AudioFormat, bufferBytes: Int): Boolean {
        var record: AudioRecord? = null
        try {
            if (closed.get()) return false
            val config = AudioPlaybackCaptureConfiguration.Builder(projection)
                .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                .addMatchingUsage(AudioAttributes.USAGE_GAME)
                .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                .excludeUid(Process.myUid()).build()
            val source = AudioRecord.Builder().setAudioFormat(format).setBufferSizeInBytes(bufferBytes)
                .setAudioPlaybackCaptureConfig(config).build()
            record = source
            check(source.state == AudioRecord.STATE_INITIALIZED)
            if (closed.get()) return false
            source.startRecording()
            check(source.recordingState == AudioRecord.RECORDSTATE_RECORDING)
            LiveControlTrace.event("audio optional_playback=started")
            val samples = ShortArray(320)
            var filled = 0
            var lastData = 0L
            while (!closed.get()) {
                val n = source.read(samples, filled, samples.size - filled, AudioRecord.READ_NON_BLOCKING)
                if (n < 0) {
                    LiveControlTrace.event("audio optional_playback=unavailable code=$n")
                    return n == AudioRecord.ERROR_DEAD_OBJECT
                }
                val now = SystemClock.elapsedRealtime()
                if (n == 0) {
                    if (now - lastData > 100L) filled = 0
                    Thread.sleep(10)
                    continue
                }
                lastData = now
                filled += n
                if (filled == samples.size) {
                    playback.offer(samples, now)
                    filled = 0
                }
            }
        } catch (error: Exception) {
            if (!closed.get()) LiveControlTrace.event("audio optional_playback=unavailable type=${error.javaClass.simpleName}")
            return false
        } finally {
            playback.clear()
            runCatching { record?.stop() }
            runCatching { record?.release() }
        }
        return false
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
            if (closed.get()) return
            val mic = AudioRecord.Builder().setAudioFormat(format).setBufferSizeInBytes(bufferBytes)
                .setAudioSource(duplex.source).build()
            input = mic
            check(mic.state == AudioRecord.STATE_INITIALIZED)
            if (!duplex.softwareEcho) echo = runCatching { AcousticEchoCanceler.create(mic.audioSessionId) }.getOrNull()
            noise = runCatching { NoiseSuppressor.create(mic.audioSessionId) }.getOrNull()
            runCatching { echo?.setEnabled(true) }
            runCatching { noise?.setEnabled(true) }
            LiveControlTrace.event("audio aec=${echo?.enabled == true} ns=${noise?.enabled == true}")
            if (closed.get()) return
            mic.startRecording()
            recordingStarted = SystemClock.elapsedRealtime()
            val samples = ShortArray(320)
            var filled = 0
            val packet = java.io.ByteArrayOutputStream(3200)
            var ready = false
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
                    if (includePlayback) runCatching {
                        Thread({
                            if (capturePlayback(format, bufferBytes) && !closed.get()) {
                                LiveControlTrace.event("audio optional_playback=restart")
                                capturePlayback(format, bufferBytes)
                            }
                        }, "MeridianOptionalPlayback").start()
                    }.onFailure { LiveControlTrace.event("audio optional_playback=unavailable") }
                }
                filled += count
                if (filled < samples.size) continue
                filled = 0
                val previous = duplex.speaking
                val pcm = duplex.process(samples, samples.size, now)
                if (duplex.speaking) onSpeech(now)
                val other = playback.take(now)
                if (other != null) {
                    val offset = pcm.size - samples.size * 2
                    for (i in other.indices) {
                        val index = offset + i * 2
                        val voice = (pcm[index].toInt() and 255) or (pcm[index + 1].toInt() shl 8)
                        val mixed = (voice + other[i] / (if (duplex.speaking) 8 else 2)).coerceIn(-32768, 32767)
                        pcm[index] = mixed.toByte()
                        pcm[index + 1] = (mixed shr 8).toByte()
                    }
                }
                packet.write(pcm)
                if (packet.size() >= 3200 || previous != duplex.speaking) {
                    if (!closed.get()) send(packet.toByteArray())
                    packet.reset()
                }
            }
        } catch (error: Exception) {
            if (!closed.get()) {
                LiveControlTrace.event("audio mic_capture_failed type=${error.javaClass.simpleName}")
                failed()
            }
        } finally {
            closed.set(true)
            pipeline?.close()
            runCatching { echo?.release() }
            runCatching { noise?.release() }
            runCatching { input?.stop() }
            runCatching { input?.release() }
            input = null
        }
    }

    override fun close() {
        closed.set(true)
        runCatching { input?.stop() }
    }
}
