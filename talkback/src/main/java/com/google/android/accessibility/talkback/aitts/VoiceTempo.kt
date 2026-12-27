package com.google.android.accessibility.talkback.aitts

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.SonicAudioProcessor
import java.nio.ByteBuffer
import java.nio.ByteOrder

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class VoiceTempo @JvmOverloads constructor(speed: Float, pitch: Float, sampleRate: Int = AiTtsSynthesizer.SAMPLE_RATE) {
  private val sonic = if (speed == 1f && pitch == 1f) null else SonicAudioProcessor().apply {
    setSpeed(speed)
    setPitch(pitch)
    configure(AudioProcessor.AudioFormat(sampleRate, 1, C.ENCODING_PCM_16BIT))
    flush(AudioProcessor.StreamMetadata.DEFAULT)
  }.takeIf { it.isActive }

  fun process(samples: ShortArray, last: Boolean): ShortArray {
    val processor = sonic ?: return samples
    val input = ByteBuffer.allocateDirect(samples.size * 2).order(ByteOrder.nativeOrder())
    input.asShortBuffer().put(samples)
    processor.queueInput(input)
    if (last) processor.queueEndOfStream()
    fun drain(): ShortArray {
      val buffer = processor.output.order(ByteOrder.nativeOrder()).asShortBuffer()
      return ShortArray(buffer.remaining()).also { buffer.get(it) }
    }
    var result = drain()
    if (last) {
      while (!processor.isEnded) {
        val remaining = drain()
        if (remaining.isEmpty()) break
        result += remaining
      }
      processor.reset()
    }
    return result
  }
}
