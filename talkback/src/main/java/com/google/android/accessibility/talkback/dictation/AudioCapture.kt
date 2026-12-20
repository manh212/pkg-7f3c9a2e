/*
 * Copyright 2026 Meridian contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License"); you may not
 * use this file except in compliance with the License. You may obtain a copy of
 * the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS, WITHOUT
 * WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied. See the
 * License for the specific language governing permissions and limitations under
 * the License.
 */

package com.google.android.accessibility.talkback.dictation

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import com.google.android.libraries.accessibility.utils.log.LogUtils
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sqrt

/**
 * Records the microphone as 16 kHz mono 16-bit audio, the format the on-device recognizers and
 * Gemini 3.5 Transcribe take, from [start] until [stop]. Recording ends by itself after [MAX_SECONDS] or when the
 * microphone fails, and then [onLimit] runs on the recording thread, as does [onChunk], with each
 * tenth of a second recorded.
 */
class AudioCapture(
  private val onLimit: () -> Unit,
  private val onChunk: ((ByteArray) -> Unit)? = null,

  private val onSpeech: (() -> Unit)? = null,
  private val speechThresholdDbfs: Int = -48,
  private val speechClassifier: ((ByteArray, Int) -> Boolean)? = null,
) {

  private val speechDetector = AudioSpeechDetector(speechThresholdDbfs.toDouble())
  private val audio = ByteArrayOutputStream()
  private val stateLock = Any()
  @Volatile private var recording = false
  private var completedAudio: ByteArray? = null
  private var stopCallback: ((ByteArray) -> Unit)? = null

  /** Starts recording. Returns false when the microphone can't be used. */
  @SuppressLint("MissingPermission") // Dictation checks the permission before it starts.
  fun start(): Boolean {
    val minBuffer =
      AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
    if (minBuffer <= 0) return false
    val record =
      try {
        AudioRecord(
          MediaRecorder.AudioSource.VOICE_RECOGNITION,
          SAMPLE_RATE,
          AudioFormat.CHANNEL_IN_MONO,
          AudioFormat.ENCODING_PCM_16BIT,
          maxOf(minBuffer, SAMPLE_RATE * 2 / 5),
        )
      } catch (e: RuntimeException) {
        LogUtils.e(TAG, "No microphone: %s", e)
        return false
      }
    if (record.state != AudioRecord.STATE_INITIALIZED) {
      record.release()
      return false
    }
    try {
      record.startRecording()
    } catch (e: IllegalStateException) {
      record.release()
      return false
    }
    if (record.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
      record.release()
      return false
    }
    synchronized(audio) { audio.reset() }
    synchronized(stateLock) {
      completedAudio = null
      stopCallback = null
    }
    recording = true
    Thread({ readUntilStopped(record) }, "dictation-recording").apply {
      isDaemon = true
      start()
    }
    return true
  }

  private fun readUntilStopped(record: AudioRecord) {
    val buffer = ByteArray(SAMPLE_RATE / 10 * 2)
    try {
      while (recording) {
        val read = record.read(buffer, 0, buffer.size)
        if (read < 0) {
          // Such as after the audio server restarted. Dictation stops and uses what was recorded.
          LogUtils.e(TAG, "Recording failed: %d", read)
          recording = false
          onLimit()
          break
        }
        synchronized(audio) { audio.write(buffer, 0, read) }
        onChunk?.invoke(buffer.copyOf(read))
        if (onSpeech != null && (speechClassifier?.invoke(buffer, read) ?: isSpeech(buffer, read))) onSpeech.invoke()
        if (audio.size() >= MAX_BYTES) {
          recording = false
          onLimit()
        }
      }
    } catch (error: Exception) {
      LogUtils.e(TAG, "Capture processing failed (%s)", error.javaClass.simpleName)
      recording = false
      onLimit()
    } finally {
      try {
        record.stop()
      } catch (e: IllegalStateException) {
        LogUtils.w(TAG, "Recorder was already stopped: %s", e)
      } finally {
        try {
          record.release()
        } finally {
          complete()
        }
      }
    }
  }

  fun keepSustainedSpeech() { speechDetector.preserveSustainedSpeech = true }

  private fun isSpeech(buffer: ByteArray, read: Int): Boolean {
    var sum = 0.0
    var count = 0
    var i = 0
    while (i + 1 < read) {
      val sample = ((buffer[i + 1].toInt() shl 8) or (buffer[i].toInt() and 0xff)).toShort().toDouble()
      sum += sample * sample
      count++
      i += 2
    }
    if (count == 0) return false
    return speechDetector.isSpeechLevel(sqrt(sum / count))
  }

  fun stop(onStopped: (ByteArray) -> Unit) {
    recording = false
    val completed =
      synchronized(stateLock) {
        completedAudio ?: run {
          if (stopCallback == null) stopCallback = onStopped
          null
        }
      }
    if (completed != null) onStopped(completed)
  }

  fun cancel() {
    recording = false
    synchronized(stateLock) { stopCallback = null }
  }

  private fun complete() {
    val pcm = synchronized(audio) { audio.toByteArray().also { audio.reset() } }
    val callback =
      synchronized(stateLock) {
        completedAudio = pcm
        stopCallback.also { stopCallback = null }
      }
    callback?.invoke(pcm)
  }

  companion object {

    private const val TAG = "AudioCapture"
    const val SAMPLE_RATE = 16_000
    /** Fifteen minutes. Gemini 3.5 Transcribe takes up to an hour; longer would be slow to send. */
    const val MAX_SECONDS = 15 * 60
    private const val MAX_BYTES = MAX_SECONDS * SAMPLE_RATE * 2

    /** Whether [pcm] is long enough to hold a word: a quarter of a second. */
    fun hasSpeechLength(pcm: ByteArray) = pcm.size >= SAMPLE_RATE / 2

    /** [pcm] as samples from -1 to 1, as the on-device recognizers take them. */
    fun toFloats(pcm: ByteArray): FloatArray {
      val shorts = ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
      return FloatArray(shorts.remaining()) { shorts.get(it) / 32768f }
    }

    /** [pcm] in a WAV file. */
    fun toWav(pcm: ByteArray): ByteArray {
      val header = ByteBuffer.allocate(WAV_HEADER_BYTES).order(ByteOrder.LITTLE_ENDIAN)
      header.put("RIFF".toByteArray(Charsets.US_ASCII))
      header.putInt(36 + pcm.size)
      header.put("WAVEfmt ".toByteArray(Charsets.US_ASCII))
      header.putInt(16)
      header.putShort(1) // PCM
      header.putShort(1) // Mono
      header.putInt(SAMPLE_RATE)
      header.putInt(SAMPLE_RATE * 2)
      header.putShort(2)
      header.putShort(16)
      header.put("data".toByteArray(Charsets.US_ASCII))
      header.putInt(pcm.size)
      return header.array() + pcm
    }

    private const val WAV_HEADER_BYTES = 44
  }
}

internal class AudioSpeechDetector(private val thresholdDbfs: Double = -48.0) {
  var preserveSustainedSpeech = false
  private var noiseFloor = 0.0
  private var previousLevel = 0.0
  private var loudFrames = 0
  private var steadyFrames = 0

  fun isSpeechLevel(level: Double): Boolean {
    if (!level.isFinite() || level <= 0.0) {
      loudFrames = 0
      steadyFrames = 0
      return false
    }
    if (noiseFloor == 0.0) {
      noiseFloor = if (preserveSustainedSpeech) minOf(maxOf(level, 1.0), 100.0) else maxOf(level, 1.0)
      previousLevel = level
      if (!preserveSustainedSpeech) return false
    }
    val dbfs = 20.0 * log10(level / 32768.0)
    val minimumLevel = if (preserveSustainedSpeech) maxOf(noiseFloor * 2.0, 80.0) else maxOf(noiseFloor * 3.0, 300.0)
    val loud = dbfs >= thresholdDbfs && level > minimumLevel
    val steady = abs(level - previousLevel) < maxOf(80.0, previousLevel * 0.12)
    loudFrames = if (loud) loudFrames + 1 else 0
    steadyFrames = if (loud && steady) steadyFrames + 1 else 0
    val adaptation = if (preserveSustainedSpeech && loud) 0.0 else if (!loud || steadyFrames >= 4) 0.2 else 0.01
    noiseFloor += (level - noiseFloor) * adaptation
    previousLevel = level
    val requiredFrames = if (preserveSustainedSpeech) 2 else 3
    return loudFrames >= requiredFrames && (preserveSustainedSpeech || steadyFrames < 4)
  }
}
