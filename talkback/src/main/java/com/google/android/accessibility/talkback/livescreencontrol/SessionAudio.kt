package com.google.android.accessibility.talkback.livescreencontrol

import android.annotation.TargetApi
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.media.projection.MediaProjection
import android.os.Process
import android.os.SystemClock
import java.util.concurrent.atomic.AtomicBoolean


@TargetApi(29)
internal class SessionAudio(
    context: Context,
    private val projection: MediaProjection,
    private val onReady: () -> Unit,
    private val send: (ByteArray) -> Unit,
    private val failed: () -> Unit,
) : AutoCloseable {
    private val manager = context.getSystemService(AudioManager::class.java)
    private val closed = AtomicBoolean()
    @Volatile private var input: AudioRecord? = null
    @Volatile private var media: AudioRecord? = null
    @Volatile private var lastRead = 0L
    @Volatile private var lastPlaybackRead = 0L
    private val created = SystemClock.elapsedRealtime()

    fun start() = Thread({ loop() }, "MeridianSessionAudio").start()

    fun healthy(now: Long = SystemClock.elapsedRealtime()): Boolean {
        val mic = input ?: return false
        return !closed.get() && manager?.isMicrophoneMute == false &&
            lastRead > 0 && now - lastRead < 900 && lastPlaybackRead > 0 && now - lastPlaybackRead < 1500 &&
            mic.recordingState == AudioRecord.RECORDSTATE_RECORDING &&
            media?.recordingState == AudioRecord.RECORDSTATE_RECORDING &&
            mic.activeRecordingConfiguration?.isClientSilenced != true
    }

    fun expired(now: Long) = now - created > 3000 && !runCatching { healthy(now) }.getOrDefault(false)

    @android.annotation.SuppressLint("MissingPermission")
    private fun loop() {
        var echo: AcousticEchoCanceler? = null
        var noise: NoiseSuppressor? = null
        try {
            if (closed.get()) return
            val format = AudioFormat.Builder().setSampleRate(16000)
                .setChannelMask(AudioFormat.CHANNEL_IN_MONO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build()
            val min = AudioRecord.getMinBufferSize(16000, format.channelMask, format.encoding)
            check(min > 0 && manager?.isMicrophoneMute == false)
            fun builder() = AudioRecord.Builder().setAudioFormat(format).setBufferSizeInBytes(maxOf(6400, min))
            val config = AudioPlaybackCaptureConfiguration.Builder(projection)
                .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                .addMatchingUsage(AudioAttributes.USAGE_GAME)
                .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                .excludeUid(Process.myUid()).build()
            val system = builder().setAudioPlaybackCaptureConfig(config).build()
            media = system
            val mic = builder().setAudioSource(MediaRecorder.AudioSource.VOICE_COMMUNICATION).build()
            input = mic
            check(mic.state == AudioRecord.STATE_INITIALIZED && system.state == AudioRecord.STATE_INITIALIZED)
            echo = runCatching { AcousticEchoCanceler.create(mic.audioSessionId) }.getOrNull()
            noise = runCatching { NoiseSuppressor.create(mic.audioSessionId) }.getOrNull()
            runCatching { echo?.setEnabled(true) }
            runCatching { noise?.setEnabled(true) }
            if (closed.get()) return
            system.startRecording()
            mic.startRecording()
            val a = ShortArray(800)
            val b = ShortArray(800)
            var ready = false
            var zeroSince = 0L
            while (!closed.get()) {
                val count = mic.read(a, 0, a.size, AudioRecord.READ_BLOCKING)
                if (closed.get()) break
                check(count > 0)
                val n = system.read(b, 0, count, AudioRecord.READ_NON_BLOCKING)
                check(n >= 0)
                val now = SystemClock.elapsedRealtime()
                lastRead = now
                if (n > 0) lastPlaybackRead = now
                if ((0 until count).all { a[it].toInt() == 0 }) {
                    if (zeroSince == 0L) zeroSince = now
                    if (now - zeroSince >= 3000) LiveControlTrace.event("audio failure=mic_zero_3s")
                    check(now - zeroSince < 3000)
                    continue
                }
                zeroSince = 0
                if (!ready && lastPlaybackRead == 0L) continue
                check(healthy(now))
                if (!ready) {
                    ready = true
                    onReady()
                }
                val audible = PcmMix.audible(a, count)
                if (!closed.get()) send(PcmMix.combine(a, count, b, n, audible))
            }
        } catch (_: Exception) {
            if (!closed.get()) {
                LiveControlTrace.event("audio capture_failed")
                failed()
            }
        } finally {
            runCatching { echo?.release() }
            runCatching { noise?.release() }
            for (record in listOfNotNull(input, media)) {
                runCatching { record.stop() }
                runCatching { record.release() }
            }
            input = null
            media = null
        }
    }

    override fun close() {
        closed.set(true)
        runCatching { input?.stop() }
        runCatching { media?.stop() }
    }
}
