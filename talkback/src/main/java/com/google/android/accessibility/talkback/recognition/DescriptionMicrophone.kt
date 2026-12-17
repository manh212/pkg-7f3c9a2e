package com.google.android.accessibility.talkback.recognition

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.os.Handler
import android.os.Looper
import android.util.Base64
import java.util.concurrent.atomic.AtomicInteger

internal class DescriptionMicrophone(
  private val context: Context,
  private val send: (String) -> Unit,
  private val failed: () -> Unit,
) : AutoCloseable {
  private val main = Handler(Looper.getMainLooper())
  private val queued = AtomicInteger()
  @Volatile private var closed = false
  @Volatile private var recorder: AudioRecord? = null

  fun start() {
    Thread({ record() }, "DescriptionMicrophone").start()
  }

  private fun record() {
    var source: AudioRecord? = null
    var echo: AcousticEchoCanceler? = null
    var noise: NoiseSuppressor? = null
    try {
      if (closed) return
      if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
        throw SecurityException()
      }
      val format = AudioFormat.CHANNEL_IN_MONO
      val encoding = AudioFormat.ENCODING_PCM_16BIT
      val min = AudioRecord.getMinBufferSize(16000, format, encoding)
      check(min > 0)
      val input = AudioRecord(MediaRecorder.AudioSource.VOICE_COMMUNICATION, 16000, format, encoding, maxOf(12800, min))
      source = input
      check(input.state == AudioRecord.STATE_INITIALIZED)
      echo = runCatching { AcousticEchoCanceler.create(input.audioSessionId) }.getOrNull()
      noise = runCatching { NoiseSuppressor.create(input.audioSessionId) }.getOrNull()
      runCatching { echo?.setEnabled(true) }
      runCatching { noise?.setEnabled(true) }
      val buffer = ByteArray(3200)
      synchronized(this) {
        if (closed) return
        recorder = input
        input.startRecording()
      }
      check(input.recordingState == AudioRecord.RECORDSTATE_RECORDING)
      while (!closed) {
        val count = input.read(buffer, 0, buffer.size, AudioRecord.READ_BLOCKING)
        if (closed) break
        check(count > 0)
        if (queued.get() >= 3) continue
        val data = Base64.encodeToString(buffer, 0, count, Base64.NO_WRAP)
        queued.incrementAndGet()
        main.post {
          queued.decrementAndGet()
          if (!closed) send(data)
        }
      }
    } catch (_: RuntimeException) {
      main.post { if (!closed) failed() }
    } finally {
      synchronized(this) {
        recorder = null
        if (!closed) runCatching { source?.stop() }
      }
      runCatching { echo?.release() }
      runCatching { noise?.release() }
      runCatching { source?.release() }
    }
  }

  @Synchronized override fun close() {
    closed = true
    main.removeCallbacksAndMessages(null)
    runCatching { recorder?.stop() }
  }
}
