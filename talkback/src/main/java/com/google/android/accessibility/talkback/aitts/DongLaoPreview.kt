package com.google.android.accessibility.talkback.aitts

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.SystemClock
import com.google.android.accessibility.utils.output.InternalDongLaoTts
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

internal class DongLaoPreview {
  private val generation = AtomicInteger()
  private val worker = Executors.newSingleThreadExecutor()

  fun stop() {
    generation.incrementAndGet()
  }

  fun close() {
    stop()
    worker.shutdownNow()
  }

  fun play(context: Context, text: String, voice: String, done: (Boolean) -> Unit) {
    val token = generation.incrementAndGet()
    val app = context.applicationContext
    worker.execute {
      fun active() = generation.get() == token && !Thread.currentThread().isInterrupted
      var success = false
      try {
        if (!active() || !DongLaoEncoder.allowed(app)) return@execute
        val useAudioSr = InternalDongLaoTts.getActiveQuality(app) == InternalDongLaoTts.QUALITY_HIGH &&
          DongLaoAudioSrPack.isInstalled(app)
        val sampleRate = if (useAudioSr) DongLaoAudioSr.SAMPLE_RATE_OUT else 24000
        val track = AudioTrack.Builder()
          .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
          .setAudioFormat(AudioFormat.Builder().setSampleRate(sampleRate)
            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
          .setBufferSizeInBytes(maxOf(sampleRate / 2, AudioTrack.getMinBufferSize(sampleRate,
            AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)))
          .setTransferMode(AudioTrack.MODE_STREAM).build()
        val audioSr = if (useAudioSr) {
          runCatching { DongLaoAudioSr(DongLaoAudioSrPack.modelFile(app), 2) }.getOrNull()
        } else null
        try {
          var total = 0L
          fun writeSamples(samples: ShortArray) {
            if (!DongLaoEncoder.allowed(app)) throw InterruptedException()
            var offset = 0
            var last = SystemClock.elapsedRealtime()
            while (offset < samples.size) {
              if (!active()) throw InterruptedException()
              val n = track.write(samples, offset, samples.size - offset, AudioTrack.WRITE_NON_BLOCKING)
              check(n >= 0)
              if (n == 0) {
                check(SystemClock.elapsedRealtime() - last < 5000)
                Thread.sleep(6)
              } else {
                if (total == 0L) track.play()
                offset += n
                total += n
                last = SystemClock.elapsedRealtime()
              }
            }
          }
          val runtime = synchronized(DongLaoTeacherPack) {
            DongLaoTeacherRuntime(DongLaoTeacherPack.directory(app), 2, false)
          }
          runtime.use { model ->
            model.preparePrompt(app, voice)
            for (chunk in DongLaoTtsBeta.splitTextForPlayback(text)) {
              if (!active() || !DongLaoEncoder.allowed(app)) return@execute
              if (chunk.isBlank()) continue
              val output = DongLaoPcmOutput.forSpeech(sampleRate)
              if (audioSr != null) {
                val parts = ArrayList<ShortArray>()
                var count = 0
                model.synthesize(chunk, voice, { active() }) { raw ->
                  parts.add(raw)
                  count += raw.size
                }
                if (count > 0 && active()) {
                  val combined = ShortArray(count)
                  var pos = 0
                  for (part in parts) {
                    System.arraycopy(part, 0, combined, pos, part.size)
                    pos += part.size
                  }
                  val enhanced = runCatching { audioSr.enhance24kTo48k(combined, total == 0L) }
                    .getOrElse { output.process(combined, true) }
                  writeSamples(enhanced)
                }
              } else {
                model.synthesize(chunk, voice, { active() }) { raw ->
                  writeSamples(output.process(raw, false))
                }
                val tail = output.process(ShortArray(0), true)
                if (tail.isNotEmpty()) writeSamples(tail)
              }
            }
          }
          val until = SystemClock.elapsedRealtime() + 5000
          while (active() && track.playbackHeadPosition.toLong() < total && SystemClock.elapsedRealtime() < until) {
            Thread.sleep(10)
          }
          success = total > 0 && track.playbackHeadPosition.toLong() >= total
        } finally {
          audioSr?.close()
          runCatching { track.pause(); track.flush() }
          track.release()
        }
      } catch (_: Exception) {
      } catch (_: OutOfMemoryError) {
      } catch (_: LinkageError) {
      } finally {
        if (generation.get() == token) done(success)
      }
    }
  }
}
