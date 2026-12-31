package vn.nghetruyen.app.audio.localtts

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.io.File
import java.nio.FloatBuffer
import java.nio.IntBuffer
import kotlin.math.*

internal data class EncodedVoice(val speaker: FloatArray, val codes: IntArray, val frames: Int, val referenceOffsetSamples: Int = 0, val referenceSamples: Int = 0, val referenceSampleRate: Int = 0, val preparationNotes: String = "", val selected: IntRange? = null)

internal data class ReferenceBlock(val start: Int, val end: Int, val keepStart: Int, val keepEnd: Int)

internal fun referenceBlocks(frames: Int, selected: IntRange?): List<ReferenceBlock> {
    require(frames in 1..375)
    val focus = selected ?: (0 until frames)
    require(!focus.isEmpty() && focus.first >= 0 && focus.last < frames && focus.count() <= 100)
    val blocks = mutableListOf(ReferenceBlock(focus.first, focus.last + 1, focus.first, focus.last + 1))
    fun addRegion(from: Int, until: Int) {
        var first = from
        while (first < until) {
            val last = minOf(until, first + 76)
            var start = maxOf(0, first - 12)
            var end = minOf(frames, last + 12)
            if (end - start < 38) {
                start = maxOf(0, end - 38)
                end = minOf(frames, start + 38)
            }
            blocks.add(ReferenceBlock(start, end, first, last))
            first = last
        }
    }
    addRegion(0, focus.first)
    addRegion(focus.last + 1, frames)
    return blocks
}

internal class VieNeuVoiceEncoder(private val directory: File, private val check: () -> Unit, private val codecGraph: File = File(directory, "codec/moss_audio_tokenizer_encode.onnx")) {
    private val environment = OrtEnvironment.getEnvironment()
    private fun floats(values: FloatArray, vararg shape: Long) = OnnxTensor.createTensor(environment, FloatBuffer.wrap(values), shape)
    private fun integers(values: IntArray, vararg shape: Long) = OnnxTensor.createTensor(environment, IntBuffer.wrap(values), shape)
    private fun <T> withGraph(name: String, action: (OrtSession) -> T): T {
        check()
        return OrtSession.SessionOptions().use { options ->
            options.setIntraOpNumThreads(
                Runtime.getRuntime().availableProcessors().coerceIn(2, 8)
            )
            options.setInterOpNumThreads(1)
            options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
            options.addConfigEntry("session.intra_op.allow_spinning", "0")
            options.setMemoryPatternOptimization(false)
            environment.createSession((if (name == "codec/moss_audio_tokenizer_encode.onnx") codecGraph else File(directory, name)).absolutePath, options).use { session ->
                action(session)
            }
        }
    }
    private fun <T> graph(name: String, feeds: () -> Map<String, OnnxTensor>, result: (OrtSession.Result) -> T): T =
        withGraph(name) { session ->
            val values = feeds()
            try { session.run(values).use { check(); result(it) } }
            finally { values.values.toSet().forEach { it.close() } }
        }

    private fun encodeBlocks(samples: FloatArray, frames: Int, selected: IntRange?): IntArray =
        withGraph("codec/moss_audio_tokenizer_encode.onnx") { session ->
            val result = IntArray(frames * 16)
            for (block in referenceBlocks(frames, selected)) {
                check()
                val offset = block.start * 3840
                val count = (block.end - block.start) * 3840
                val stereo = FloatArray(2 * count)
                samples.copyInto(stereo, 0, offset, minOf(offset + count, samples.size))
                stereo.copyInto(stereo, count, 0, count)
                floats(stereo, 1, 2, count.toLong()).use { wave ->
                    integers(intArrayOf(count), 1).use { lengths ->
                        session.run(mapOf("waveform" to wave, "input_lengths" to lengths)).use { output ->
                            val codes = (output[0] as OnnxTensor).intBuffer
                            require(codes.remaining() >= (block.end - block.start) * 16) {
                                "Bộ mã hóa mẫu trả thiếu dữ liệu."
                            }
                            codes.position((block.keepStart - block.start) * 16)
                            codes.get(result, block.keepStart * 16, (block.keepEnd - block.keepStart) * 16)
                        }
                    }
                }
            }
            check()
            result
        }

    private fun array(value: OnnxTensor): FloatArray = value.floatBuffer.let { buffer -> FloatArray(buffer.remaining()).also { buffer.get(it) } }

    fun encode(reference: VoiceReference, denoise: Boolean, stage: (String) -> Unit): EncodedVoice {
        stage("Đang xử lý mẫu")
        val prepared = VoiceReferencePreparation.prepare(reference, check)
        val wave = if (denoise) {
            stage("Đang lọc nhiễu")
            VoiceReference(clean(VoiceCloneDsp.resample(prepared.reference.samples, prepared.reference.sampleRate, 44_100, check)), 44_100)
        } else prepared.reference
        check()
        val notes = prepared.notes
        stage("Đang nhận diện giọng")
        val input16 = VoiceCloneDsp.resample(wave.samples, wave.sampleRate, 16_000, check)
        val speaker = identify(input16)
        check()
        stage("Đang mã hóa âm thanh mẫu")
        val input48 = VoiceCloneDsp.resample(wave.samples, wave.sampleRate, 48_000, check)
        val frames = (input48.size + 3839) / 3840
        require(frames in 1..375)
        val selected = if (frames > VieNeuTurboRuntime.CUSTOM_REFERENCE_FRAME_LIMIT) VoiceReferenceQuality.selectFrameRange(
            wave = input48, sampleRate = 48000, frameSamples = 3840, totalFrames = frames,
            maxSeconds = 12.0, maxFrames = VieNeuTurboRuntime.CUSTOM_REFERENCE_FRAME_LIMIT, check = check,
        ) else null
        val codes = encodeBlocks(input48, frames, selected)
        return EncodedVoice(speaker, codes, frames, 0, wave.samples.size, wave.sampleRate, notes, selected)
    }

    fun identify(input16: FloatArray): FloatArray {
        val features = VoiceCloneDsp.fbank(input16, check)
        val speaker = graph("speaker_encoder.onnx", { mapOf("input" to floats(features, 1, (features.size / 80).toLong(), 80)) }) {
            array(it[0] as OnnxTensor)
        }
        require(speaker.size == 192 && speaker.all { it.isFinite() }) { "Không nhận diện được giọng từ mẫu." }
        return speaker
    }

    internal fun clean(input: FloatArray): FloatArray {
        val originalPeak = max(1e-7, input.maxOf { abs(it.toDouble()) })
        val padded = DoubleArray(input.size + 441) { if (it < input.size) input[it] / originalPeak else 0.0 }
        val normalizedPeak = padded.maxOf { abs(it) } + 1e-7
        for (i in padded.indices) padded[i] /= normalizedPeak
        val size = 1680
        val hop = 420
        val pad = size / 2
        val frames = padded.size / hop
        val bins = size / 2 + 1
        val magnitude = FloatArray(frames * bins)
        val cosine = FloatArray(frames * bins)
        val sine = FloatArray(frames * bins)
        val window = DoubleArray(size) { 0.5 - 0.5 * cos(2 * Math.PI * it / size) }
        val real = DoubleArray(size)
        val imaginary = DoubleArray(size)
        val fft = VoiceCloneDsp.Fourier(size)
        fun reflect(index: Int): Int = when {
            index < 0 -> -index
            index >= padded.size -> padded.size * 2 - index - 2
            else -> index
        }
        for (frame in 0 until frames) {
            check()
            imaginary.fill(0.0)
            for (i in 0 until size) real[i] = padded[reflect(frame * hop + i - pad)] * window[i]
            fft.transform(real, imaginary)
            for (bin in 0 until bins) {
                val offset = bin * frames + frame
                val mag = hypot(real[bin], imaginary[bin])
                magnitude[offset] = mag.toFloat()
                val phase = if (mag == 0.0) 0.0 else atan2(imaginary[bin], real[bin])
                cosine[offset] = cos(phase).toFloat(); sine[offset] = sin(phase).toFloat()
            }
        }
        val separated = graph("denoiser.onnx", { mapOf(
            "mag" to floats(magnitude, 1, bins.toLong(), frames.toLong()),
            "cos" to floats(cosine, 1, bins.toLong(), frames.toLong()),
            "sin" to floats(sine, 1, bins.toLong(), frames.toLong()),
        ) }) { outputs -> Array(3) { array(outputs[it] as OnnxTensor) } }
        val output = DoubleArray(size + hop * frames)
        val weight = DoubleArray(output.size)
        for (frame in 0..frames) {
            check()
            real.fill(0.0); imaginary.fill(0.0)
            for (bin in 0 until bins) {
                val offset = bin * frames + min(frame, frames - 1)
                real[bin] = separated[0][offset].toDouble() * separated[1][offset]
                imaginary[bin] = separated[0][offset].toDouble() * separated[2][offset]
                if (bin in 1 until bins - 1) { real[size - bin] = real[bin]; imaginary[size - bin] = -imaginary[bin] }
            }
            fft.transform(real, imaginary, true)
            for (i in 0 until size) {
                output[frame * hop + i] += real[i] * window[i]
                weight[frame * hop + i] += window[i] * window[i]
            }
        }
        val available = output.size - 2 * pad
        return FloatArray(input.size) { i ->
            if (i < available) (output[i + pad] / max(weight[i + pad], 1e-11) * originalPeak).toFloat() else 0f
        }
    }
}
