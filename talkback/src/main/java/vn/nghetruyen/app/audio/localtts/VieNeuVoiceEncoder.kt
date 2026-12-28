package vn.nghetruyen.app.audio.localtts

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.io.File
import java.nio.FloatBuffer
import java.nio.IntBuffer
import kotlin.math.*

internal data class EncodedVoice(val speaker: FloatArray, val codes: IntArray, val frames: Int, val referenceOffsetSamples: Int = 0, val referenceSamples: Int = 0, val referenceSampleRate: Int = 0, val preparationNotes: String = "")

internal class VieNeuVoiceEncoder(private val directory: File, private val check: () -> Unit, private val codecGraph: File = File(directory, "codec/moss_audio_tokenizer_encode.onnx")) {
    private val environment = OrtEnvironment.getEnvironment()
    private fun floats(values: FloatArray, vararg shape: Long) = OnnxTensor.createTensor(environment, FloatBuffer.wrap(values), shape)
    private fun integers(values: IntArray, vararg shape: Long) = OnnxTensor.createTensor(environment, IntBuffer.wrap(values), shape)
    private fun <T> graph(name: String, feeds: () -> Map<String, OnnxTensor>, result: (OrtSession.Result) -> T): T {
        check()
        return OrtSession.SessionOptions().use { options ->
            options.setIntraOpNumThreads(
                (Runtime.getRuntime().availableProcessors() / 2).coerceAtLeast(1)
            )
            options.setInterOpNumThreads(1)
            options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
            options.addConfigEntry("session.intra_op.allow_spinning", "0")
            options.setMemoryPatternOptimization(false)
            environment.createSession((if (name == "codec/moss_audio_tokenizer_encode.onnx") codecGraph else File(directory, name)).absolutePath, options).use { session ->
                val values = feeds()
                try { session.run(values).use { check(); result(it) } }
                finally { values.values.toSet().forEach { it.close() } }
            }
        }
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
        stage("Đang chọn đoạn giọng sạch nhất")
        val speakerSelection = VoiceReferenceQuality.selectForSpeaker(wave.samples, wave.sampleRate, check)
        val codecSelection = VoiceReferenceQuality.selectForCodec(wave.samples, wave.sampleRate, check = check)
        val notes = buildList {
            if (prepared.notes.isNotBlank()) add(prepared.notes)
            if (codecSelection.trimmed) {
                val startSec = codecSelection.startSample / wave.sampleRate.toDouble()
                val endSec = codecSelection.endSample / wave.sampleRate.toDouble()
                add(String.format(java.util.Locale.getDefault(), "Đã tự chọn đoạn sạch nhất (%.1f–%.1f giây)", startSec, endSec))
            }
        }.joinToString(" · ")
        stage("Đang nhận diện giọng")
        val input16 = VoiceCloneDsp.resample(speakerSelection.samples, wave.sampleRate, 16_000, check)
        val features = VoiceCloneDsp.fbank(input16, check)
        val speaker = graph("speaker_encoder.onnx", { mapOf("input" to floats(features, 1, (features.size / 80).toLong(), 80)) }) {
            array(it[0] as OnnxTensor)
        }
        require(speaker.size == 192 && speaker.all { it.isFinite() }) { "Không nhận diện được giọng từ mẫu." }
        check()
        stage("Đang mã hóa âm thanh mẫu")
        val input48 = VoiceCloneDsp.resample(codecSelection.samples, wave.sampleRate, 48_000, check)
        val count = ((input48.size + 3839) / 3840) * 3840
        val stereo = FloatArray(count * 2)
        input48.copyInto(stereo); input48.copyInto(stereo, count)
        val codes = graph("codec/moss_audio_tokenizer_encode.onnx", {
            mapOf("waveform" to floats(stereo, 1, 2, count.toLong()), "input_lengths" to integers(intArrayOf(count), 1))
        }) { outputs ->
            val tensor = outputs[0] as OnnxTensor
            val buffer = tensor.intBuffer
            val frames = count / 3840
            require(buffer.remaining() >= frames * 16) { "Bộ mã hóa mẫu trả thiếu dữ liệu." }
            IntArray(frames * 16).also { buffer.get(it) }
        }
        return EncodedVoice(speaker, codes, count / 3840, prepared.offsetSamples, prepared.reference.samples.size, prepared.reference.sampleRate, notes)
    }

    private fun clean(input: FloatArray): FloatArray {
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
