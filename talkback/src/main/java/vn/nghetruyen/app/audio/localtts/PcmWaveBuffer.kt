package vn.nghetruyen.app.audio.localtts

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

internal class PcmWaveBuffer(private val sampleRate: Int) : ByteArrayOutputStream(64 * 1024) {
    private val block = ByteArray(64 * 1024)
    val dataBytes: Int get() = size() - 44

    init { write(ByteArray(44)) }

    fun writeSamples(samples: FloatArray) {
        var offset = 0
        while (offset < samples.size) {
            val length = minOf(block.size / 2, samples.size - offset)
            for (index in 0 until length) {
                val value = (samples[offset + index].coerceIn(-1f, 1f) * 32767f).toInt().toShort().toInt()
                block[index * 2] = value.toByte()
                block[index * 2 + 1] = (value ushr 8).toByte()
            }
            write(block, 0, length * 2)
            offset += length
        }
    }

    fun writeSilence(samples: Int) {
        block.fill(0)
        var remaining = samples * 2
        while (remaining > 0) {
            val length = minOf(block.size, remaining)
            write(block, 0, length)
            remaining -= length
        }
    }

    fun finish(): ByteArray {
        ByteBuffer.wrap(buf, 0, 44).order(ByteOrder.LITTLE_ENDIAN)
            .put("RIFF".toByteArray(Charsets.US_ASCII)).putInt(36 + dataBytes)
            .put("WAVEfmt ".toByteArray(Charsets.US_ASCII)).putInt(16)
            .putShort(1).putShort(1).putInt(sampleRate).putInt(sampleRate * 2)
            .putShort(2).putShort(16).put("data".toByteArray(Charsets.US_ASCII)).putInt(dataBytes)
        return if (count == buf.size) buf else buf.copyOf(count)
    }
}
