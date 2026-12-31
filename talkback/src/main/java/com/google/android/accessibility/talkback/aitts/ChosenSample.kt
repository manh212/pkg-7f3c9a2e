package com.google.android.accessibility.talkback.aitts

import android.media.MediaDataSource
import java.nio.ByteBuffer
import java.nio.ByteOrder
import vn.nghetruyen.app.audio.localtts.CleanSpeech

internal class ChosenSample(audio: FloatArray) : MediaDataSource() {
  private val wave = ByteBuffer.allocate(44 + audio.size * 2).order(ByteOrder.LITTLE_ENDIAN).apply {
    put("RIFF".toByteArray())
    putInt(capacity() - 8)
    put("WAVEfmt ".toByteArray())
    putInt(16)
    putShort(1)
    putShort(1)
    putInt(CleanSpeech.RATE)
    putInt(CleanSpeech.RATE * 2)
    putShort(2)
    putShort(16)
    put("data".toByteArray())
    putInt(audio.size * 2)
    for (value in audio) putShort((value.coerceIn(-1f, 1f) * 32767f).toInt().toShort())
  }.array()

  override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
    if (size == 0) return 0
    if (position < 0L || position >= wave.size) return -1
    val start = position.toInt()
    val count = minOf(size, wave.size - start)
    wave.copyInto(buffer, offset, start, start + count)
    return count
  }

  override fun getSize() = wave.size.toLong()
  override fun close() {}
}
