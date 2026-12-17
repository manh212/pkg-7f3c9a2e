package vn.nghetruyen.app.audio.localtts

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

internal data class VoiceReference(val samples: FloatArray, val sampleRate: Int, val channels: List<FloatArray> = listOf(samples))

internal object VoiceReferencePcm {
    fun decodeWave(file: File, range: VoiceReferenceRange, check: () -> Unit): VoiceReference? {
        RandomAccessFile(file, "r").use { input ->
            if (input.length() < 12) return null
            val header = ByteArray(12).also(input::readFully)
            if (String(header, 0, 4, Charsets.US_ASCII) != "RIFF" || String(header, 8, 4, Charsets.US_ASCII) != "WAVE") return null
            var format: ByteArray? = null
            var dataAt = -1L; var dataBytes = 0L
            while (input.filePointer + 8 <= input.length()) {
                check()
                val chunk = ByteArray(8).also(input::readFully)
                val size = ByteBuffer.wrap(chunk).order(ByteOrder.LITTLE_ENDIAN).getInt(4).toLong() and 0xffffffffL
                val end = input.filePointer + size
                require(end <= input.length()) { "Tệp WAV bị thiếu dữ liệu." }
                when (String(chunk, 0, 4, Charsets.US_ASCII)) {
                    "fmt " -> { require(size in 16..65536); format = ByteArray(size.toInt()).also(input::readFully) }
                    "data" -> { dataAt = input.filePointer; dataBytes = size }
                }
                input.seek(end + (size and 1))
                if (format != null && dataAt >= 0) break
            }
            val fmt = format ?: return null
            if (dataAt < 0) return null
            val buffer = ByteBuffer.wrap(fmt).order(ByteOrder.LITTLE_ENDIAN)
            var kind = buffer.getShort(0).toInt() and 65535
            if (kind == 65534 && fmt.size >= 40) kind = buffer.getShort(24).toInt() and 65535
            val channels = buffer.getShort(2).toInt() and 65535
            val rate = buffer.getInt(4)
            val align = buffer.getShort(12).toInt() and 65535
            val bits = buffer.getShort(14).toInt() and 65535
            if (!(kind == 1 && bits in setOf(8, 16, 24, 32) || kind == 3 && bits in setOf(32, 64))) return null
            require(channels in 1..8 && rate in 8000..384000 && align == channels * (bits / 8)) { "Thông số WAV không hợp lệ." }
            fun sampleAt(us: Long) = us / 1_000_000 * rate + (us % 1_000_000 * rate + 999999) / 1_000_000
            val first = sampleAt(range.startUs)
            val end = minOf(dataBytes / align, sampleAt(range.endUs))
            val count = (end - first).coerceAtLeast(0).toInt()
            require(count >= rate * 3) { "Đoạn đã chọn có ít hơn 3 giây âm thanh. Hãy chọn lại vị trí bắt đầu." }
            VoiceReferencePreparation.requireCapacity(count.toLong(), channels)
            val planes = List(channels) { FloatArray(count) }; val mono = FloatArray(count)
            val frame = ByteArray(align); val pcm = ByteBuffer.wrap(frame).order(ByteOrder.LITTLE_ENDIAN)
            val reader = java.io.BufferedInputStream(java.io.FileInputStream(file).also { it.channel.position(dataAt + first * align) }, 65536)
            reader.use {
            repeat(count) { i ->
                if (i % 4096 == 0) check()
                var read = 0
                while (read < frame.size) { val n = reader.read(frame, read, frame.size - read); require(n > 0) { "Tệp WAV bị thiếu dữ liệu." }; read += n }
                pcm.clear(); var sum = 0.0
                repeat(channels) { c ->
                    val value = if (kind == 3) { if (bits == 32) pcm.float.toDouble() else pcm.double } else when (bits) {
                        8 -> ((pcm.get().toInt() and 255) - 128) / 128.0
                        16 -> pcm.short / 32768.0
                        24 -> { val lo = pcm.get().toInt() and 255; val mid = pcm.get().toInt() and 255; val hi = pcm.get().toInt(); (lo or (mid shl 8) or (hi shl 16)) / 8388608.0 }
                        else -> pcm.int / 2147483648.0
                    }
                    require(value.isFinite()) { "Mẫu chứa giá trị âm thanh không hợp lệ." }
                    planes[c][i] = value.toFloat(); sum += value
                }
                mono[i] = (sum / channels).toFloat()
            }
            }
            return VoiceReference(mono, rate, planes)
        }
    }
}
