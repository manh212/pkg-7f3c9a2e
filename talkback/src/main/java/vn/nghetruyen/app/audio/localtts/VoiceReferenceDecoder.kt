package vn.nghetruyen.app.audio.localtts

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import java.nio.ByteOrder

internal object VoiceReferenceDecoder {
    fun decode(context: Context, uri: Uri, range: VoiceReferenceRange, check: () -> Unit): VoiceReference {
        if (uri.scheme == "file") uri.path?.let { path -> VoiceReferencePcm.decodeWave(java.io.File(path), range, check)?.let { return it } }
        val startUs = range.startUs
        val endUs = range.endUs
        val seconds = range.durationSeconds
        val extractor = MediaExtractor()
        var decoder: MediaCodec? = null
        try {
            extractor.setDataSource(context, uri, null)
            val track = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: error("Tệp không có âm thanh.")
            extractor.selectTrack(track)
            extractor.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            val format = extractor.getTrackFormat(track)

            decoder = MediaCodec.createDecoderByType(requireNotNull(format.getString(MediaFormat.KEY_MIME)))
            format.setInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_FLOAT)
            decoder.configure(format, null, null, 0)
            decoder.start()
            var rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            require(rate in 8_000..384_000 && channels in 1..8) { "Thông số âm thanh mẫu không hợp lệ." }
            var encoding = AudioFormat.ENCODING_PCM_16BIT
            VoiceReferencePreparation.requireCapacity((rate * seconds).toLong(), channels)
            var samples = FloatArray((rate * seconds).toInt())
            var planes = List(channels) { FloatArray(samples.size) }
            var count = 0
            var inputDone = false
            var outputDone = false
            var idleSince = android.os.SystemClock.elapsedRealtime()
            val info = MediaCodec.BufferInfo()
            while (!outputDone) {
                check()
                require(android.os.SystemClock.elapsedRealtime() - idleSince < 30_000) { "Không giải mã được đoạn mẫu." }
                if (!inputDone) {
                    val index = decoder.dequeueInputBuffer(10_000)
                    if (index >= 0) {
                        val buffer = requireNotNull(decoder.getInputBuffer(index)).apply { clear() }
                        val time = extractor.sampleTime
                        val size = if (time < 0 || time >= endUs + 500_000) -1 else extractor.readSampleData(buffer, 0)
                        if (size < 0) {
                            decoder.queueInputBuffer(index, 0, 0, maxOf(0, time), MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            decoder.queueInputBuffer(index, 0, size, time, 0); extractor.advance()
                        }
                    }
                }
                when (val index = decoder.dequeueOutputBuffer(info, 10_000)) {
                    MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val output = decoder.outputFormat
                        val newRate = output.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        require(count == 0 || newRate == rate) { "Tần số đoạn mẫu thay đổi giữa tệp." }
                        val newChannels = output.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        require(count == 0 || newChannels == channels) { "Số kênh âm thanh mẫu thay đổi giữa tệp." }
                        rate = newRate; channels = newChannels
                        encoding = if (output.containsKey(MediaFormat.KEY_PCM_ENCODING)) output.getInteger(MediaFormat.KEY_PCM_ENCODING) else AudioFormat.ENCODING_PCM_16BIT
                        require(rate in 8_000..384_000 && channels in 1..8 && encoding in setOf(AudioFormat.ENCODING_PCM_8BIT,
                            AudioFormat.ENCODING_PCM_16BIT, AudioFormat.ENCODING_PCM_24BIT_PACKED, AudioFormat.ENCODING_PCM_32BIT,
                            AudioFormat.ENCODING_PCM_FLOAT)) { "Định dạng âm thanh mẫu chưa được hỗ trợ." }
                        if (count == 0) { VoiceReferencePreparation.requireCapacity((rate * seconds).toLong(), channels); samples = FloatArray((rate * seconds).toInt()); planes = List(channels) { FloatArray(samples.size) } }
                        idleSince = android.os.SystemClock.elapsedRealtime()
                    }
                    else -> if (index >= 0) {
                        try {
                            require(info.size >= 0) { "Tệp âm thanh bị thiếu dữ liệu." }
                            if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0 || info.size == 0) {
                                outputDone = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                            } else {
                                val buffer = requireNotNull(decoder.getOutputBuffer(index)).order(ByteOrder.LITTLE_ENDIAN)
                                require(info.offset >= 0 && info.offset <= buffer.capacity() && info.size <= buffer.capacity() - info.offset) { "Tệp âm thanh bị thiếu dữ liệu." }
                                buffer.clear(); buffer.position(info.offset); buffer.limit(info.offset + info.size)
                                val frameBytes = channels * when (encoding) {
                                    AudioFormat.ENCODING_PCM_8BIT -> 1
                                    AudioFormat.ENCODING_PCM_16BIT -> 2
                                    AudioFormat.ENCODING_PCM_24BIT_PACKED -> 3
                                    else -> 4
                                }
                                require(info.size % frameBytes == 0) { "Tệp âm thanh bị thiếu dữ liệu." }
                                val frames = info.size / frameBytes
                                for (frame in 0 until frames) {
                                    val time = info.presentationTimeUs + frame * 1_000_000L / rate
                                    var sum = 0.0
                                    repeat(channels) { channel -> val value = when (encoding) {
                                        AudioFormat.ENCODING_PCM_8BIT -> ((buffer.get().toInt() and 255) - 128) / 128.0
                                        AudioFormat.ENCODING_PCM_16BIT -> buffer.short / 32768.0
                                        AudioFormat.ENCODING_PCM_24BIT_PACKED -> {
                                            val low = buffer.get().toInt() and 255
                                            val middle = buffer.get().toInt() and 255
                                            val high = buffer.get().toInt()
                                            (low or (middle shl 8) or (high shl 16)) / 8388608.0
                                        }
                                        AudioFormat.ENCODING_PCM_32BIT -> buffer.int / 2147483648.0
                                        else -> buffer.float.toDouble()
                                    }
                                        require(value.isFinite()) { "Mẫu chứa giá trị âm thanh không hợp lệ." }
                                        if (time >= startUs && time < endUs && count < samples.size) planes[channel][count] = value.toFloat()
                                        sum += value
                                    }
                                    if (time >= startUs && time < endUs && count < samples.size) samples[count++] = (sum / channels).toFloat()
                                }
                                outputDone = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0 || info.presentationTimeUs + frames * 1_000_000L / rate >= endUs
                            }
                            idleSince = android.os.SystemClock.elapsedRealtime()
                        } finally { decoder.releaseOutputBuffer(index, false) }
                    }
                }
            }
            require(count >= rate * 3) { "Đoạn đã chọn có ít hơn 3 giây âm thanh. Hãy chọn lại vị trí bắt đầu." }
            return VoiceReference(samples.copyOf(count), rate, planes.map { it.copyOf(count) })
        } finally {
            runCatching { decoder?.stop() }; runCatching { decoder?.release() }; extractor.release()
        }
    }
}
