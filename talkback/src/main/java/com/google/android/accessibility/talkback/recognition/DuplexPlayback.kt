package com.google.android.accessibility.talkback.recognition

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Process
import android.os.SystemClock

internal class NarrationBuffer {
  private val pcm = ByteArray(8 * 48000)
  private var head = 0
  private var startedAt = 0L
  private var priming = true
  private var finished = false
  private var lastArrival = 0L
  var size = 0
    private set

  fun offerLatest(data: ByteArray, now: Long): Boolean {
    if (offer(data, now)) return false
    if (data.size >= pcm.size) {
      head = 0
      size = 0
      check(offer(data.copyOfRange(data.size - pcm.size, data.size), now))
    } else {
      val excess = data.size - (pcm.size - size)
      val skip = minOf(size, excess + excess % 2)
      head = (head + skip) % pcm.size
      size -= skip
      check(offer(data, now))
    }
    return true
  }

  fun offer(data: ByteArray, now: Long): Boolean {
    if (data.size > pcm.size - size) return false
    if (data.isEmpty()) return true
    if (size == 0 && (finished || now - lastArrival >= 250)) priming = true
    if (size == 0) startedAt = now
    lastArrival = now
    finished = false
    val tail = (head + size) % pcm.size
    val count = minOf(data.size, pcm.size - tail)
    data.copyInto(pcm, tail, 0, count)
    data.copyInto(pcm, 0, count)
    size += data.size
    return true
  }

  fun finish() {
    finished = true
    size -= size % 2
  }

  fun delayMs(now: Long): Long {
    if (size < 2) return Long.MAX_VALUE
    if (finished || !priming || size >= 11520) return 0
    return (startedAt + 240 - now).coerceAtLeast(0)
  }

  fun read(dest: ByteArray, now: Long): Int {
    if (delayMs(now) != 0L) return 0
    priming = false
    val bytes = minOf(size, dest.size) and -2
    val count = minOf(bytes, pcm.size - head)
    pcm.copyInto(dest, 0, head, head + count)
    pcm.copyInto(dest, count, 0, bytes - count)
    head = (head + bytes) % pcm.size
    size -= bytes
    return bytes
  }
}

internal class DuplexPlayback(
  private val settings: DescriptionSettings,
  private val speech: (Int) -> Unit,
  private val failure: () -> Unit,
  private val onWritten: (AudioTrack, ByteArray, Int, Int, Int) -> Unit = { _, _, _, _, _ -> },
  private val onFlushed: () -> Unit = {},
) : AutoCloseable {
  private val lock = Object()
  private val queue = NarrationBuffer()
  @Volatile private var closed = false
  private var track: AudioTrack? = null
  private var drops = 0L
  private var framesWritten = 0L
  private var volume = settings.volume.coerceIn(0, 100) / 100f
  private val worker = Thread({ play() }, "MeridianNarration")

  fun start() = worker.start()

  fun setVolume(percent: Int) = synchronized(lock) {
    volume = percent.coerceIn(0, 100) / 100f
    track?.setVolume(volume)
  }

  fun append(data: ByteArray): Boolean = synchronized(lock) {
    if (closed) return@synchronized false
    if (queue.offerLatest(data, SystemClock.elapsedRealtime())) {
      drops++
      if (drops == 1L || drops % 25L == 0L) android.util.Log.w("MeridianDuplex", "playback drops=$drops")
    }
    lock.notifyAll()
    true
  }

  fun finish() = synchronized(lock) {
    queue.finish()
    lock.notifyAll()
  }

  private fun next(block: ByteArray, drainAt: Long): Int {
    synchronized(lock) {
      while (!closed) {
        val now = SystemClock.elapsedRealtime()
        val delay = queue.delayMs(now)
        if (delay == 0L) return queue.read(block, now)
        if (delay == Long.MAX_VALUE && drainAt != 0L) {
          if (now >= drainAt) return 0
          lock.wait(drainAt - now)
        } else lock.wait(if (delay == Long.MAX_VALUE) 0L else delay)
      }
    }
    return -1
  }

  private fun play() {
    var device: AudioTrack? = null
    try {
      Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
      val mono = AudioFormat.CHANNEL_OUT_MONO
      val pcm = AudioFormat.ENCODING_PCM_16BIT
      val minimum = AudioTrack.getMinBufferSize(24000, mono, pcm)
      check(minimum > 0)
      val builder = AudioTrack.Builder()
        .setAudioAttributes(AudioAttributes.Builder().setUsage(settings.usage)
          .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
        .setAudioFormat(AudioFormat.Builder().setEncoding(pcm).setSampleRate(24000).setChannelMask(mono).build())
        .setTransferMode(AudioTrack.MODE_STREAM)
        .setBufferSizeInBytes(maxOf(4800, minimum * 2))
      if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
        builder.setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
      }
      val output = builder.build()
      framesWritten = 0L
      device = output
      check(output.state == AudioTrack.STATE_INITIALIZED)
      synchronized(lock) {
        if (closed) return
        output.setVolume(volume)
        track = output
        output.play()
      }
      val block = ByteArray(960)
      val tail = ByteArray((output.bufferSizeInFrames * 2).coerceIn(960, 32768))
      var drainAt = 0L
      while (!closed) {
        val count = next(block, drainAt)
        if (count < 0) break
        if (count == 0) {
          write(output, tail, tail.size)
          drainAt = 0L
        } else {
          if ((1 until count step 2).any { block[it].toInt() !in -1..0 }) speech(count)
          write(output, block, count)
          drainAt = SystemClock.elapsedRealtime() + 250
        }
      }
    } catch (_: RuntimeException) {
      if (!closed) failure()
    } catch (_: InterruptedException) {
      if (!closed) failure()
    } finally {
      synchronized(lock) { track = null }
      runCatching { device?.pause() }
      runCatching { device?.flush() }
      runCatching { device?.release() }
    }
  }

  private fun write(output: AudioTrack, block: ByteArray, size: Int) {
    var offset = 0
    while (!closed && offset < size) {
      val written = output.write(block, offset, size - offset, AudioTrack.WRITE_BLOCKING)
      if (closed) return
      check(written > 0)
      framesWritten += written / 2L
      val head = output.playbackHeadPosition.toLong() and 0xFFFFFFFFL
      val queuedMs = ((framesWritten - head).coerceAtLeast(0L) / 24L).toInt().coerceIn(20, 250)
      onWritten(output, block, offset, written, queuedMs)
      offset += written
    }
  }

  override fun close() {
    synchronized(lock) {
      closed = true
      runCatching { track?.pause() }
      runCatching { track?.flush() }
      lock.notifyAll()
    }
    onFlushed()
  }
}
