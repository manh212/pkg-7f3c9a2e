package vn.nghetruyen.app.audio.localtts

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtSession
import kotlinx.coroutines.ensureActive
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.nio.FloatBuffer
import java.nio.DoubleBuffer
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Random
import java.util.ArrayDeque
import java.util.concurrent.Callable
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.zip.ZipFile
import kotlin.coroutines.coroutineContext
import kotlin.math.exp
import kotlin.math.sqrt

internal class VieNeuTurboRuntime(
    directory: File,
    projectionGraph: ByteArray,
    private val presetVoice: (String) -> JSONObject,
    private val customVoice: (String) -> JSONObject? = { null },
    profile: LocalTtsRuntimeProfile,
    private val persistBestRange: (String, Int, Int) -> Unit = { _, _, _ -> },
) : NeuralTtsRuntime(directory, profile) {
    override val sampleRate = 48_000
    private val config = JSONObject(File(directory, "config.json").readText())
    private val hidden = config.getInt("hidden_size")
    private val layers = config.getInt("num_hidden_layers")
    private val localLayers = config.getInt("local_num_hidden_layers")
    private val localHeads = config.getInt("local_num_attention_heads")
    private val codebooks = config.getInt("n_vq")
    private val audioVocabulary = config.getInt("audio_vocab_size")
    private val textVocabulary = config.getInt("text_vocab_size")
    private val speechStart = config.getInt("speech_generation_start_token_id")
    private val speechEnd = config.getInt("speech_generation_end_token_id")
    private val audioPad = config.getInt("audio_pad_token_id")
    private val usesFrameGraph = profile.modelId == TurboInt8Variants.INT4_ID
    private val generatedCodebooks = if (usesFrameGraph) config.getInt("generated_codebooks") else codebooks
    private val referenceFrameLimit = if (usesFrameGraph) config.getInt("reference_frame_limit") else Int.MAX_VALUE
    private val shareBackboneSession = config.optBoolean("share_backbone_session", false)
    private val prefill: OrtSession by lazy { session("vieneu_prefill.onnx") }
    private val decode: OrtSession by lazy { if (shareBackboneSession) prefill else session("vieneu_decode_step.onnx") }
    private val fixedFrame: OrtSession by lazy { session("vieneu_frame.onnx") }
    private var codec: OrtSession? = null
    private val projection: OrtSession by lazy { session(projectionGraph) }
    private val projectionBuffer = ByteBuffer.allocateDirect(hidden * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
    private lateinit var projectionInput: OnnxTensor
    private val decodeEmbedArray = FloatArray(hidden)
    private val decodeTokenBuffer = ByteBuffer.allocateDirect(hidden * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
    private lateinit var decodeTokenTensor: OnnxTensor
    private val decodePosBuffer = ByteBuffer.allocateDirect(8).order(ByteOrder.nativeOrder()).asLongBuffer()
    private lateinit var decodePosTensor: OnnxTensor
    private val hiddenScratch = FloatArray(hidden)
    private val acousticStartArray = FloatArray(hidden * 2)
    private val acousticStartBuffer = ByteBuffer.allocateDirect(hidden * 8).order(ByteOrder.nativeOrder()).asFloatBuffer()
    private lateinit var acousticStartTensor: OnnxTensor
    private val acousticTokenBuffer = ByteBuffer.allocateDirect(hidden * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
    private lateinit var acousticTokenTensor: OnnxTensor
    private val speechStartEmb = FloatArray(hidden)
    private val slotScratch = FloatArray(hidden)
    private lateinit var acousticPositions: List<OnnxTensor>
    private lateinit var emptyAcousticPast: Map<String, OnnxTensor>
    private var prefillExtraFeeds: Map<String, OnnxTensor> = emptyMap()
    private var textEmbeddingBytes: ByteBuffer? = null
    private var audioEmbeddingBytes: ByteBuffer? = null
    private var textEmbedding: FloatBuffer = FloatBuffer.allocate(0)
    private var audioEmbedding: FloatBuffer = FloatBuffer.allocate(0)
    private var headBankHandle = 0L
    private var acousticEngineHandle = 0L
    private var backboneEngineHandle = 0L
    private var codecEngineHandle = 0L
    private var codecExecutor: ExecutorService? = null
    internal val hasInt8Acoustic: Boolean
        get() = acousticEngineHandle != 0L && VieNeuNativeOps.acousticEngineMode(acousticEngineHandle) == "int8_sdot"
    internal var hasFp32Codec: Boolean = false
        private set
    private lateinit var speakerWeight: FloatArray
    private lateinit var speakerBias: FloatArray
    private lateinit var speakerNormWeight: FloatArray
    private lateinit var speakerNormBias: FloatArray
    private var normEpsilon = 0f
    private val weights = mutableListOf<OnnxTensor>()
    private lateinit var textHead: OnnxTensor
    private lateinit var audioHeads: List<OnnxTensor>
    private var tokenizer: ByteLevelBpeTokenizer? = null
    private var phonemizer = 0L
    private var vietnameseVowelPhones: Map<Char, String>? = null
    private val speakerAnchors = mutableMapOf<String, FloatArray>()
    private val conditioning = mutableMapOf<String, TurboVoiceConditioning.Profile>()
    private val refPromptCache = mutableMapOf<String, FloatArray>()
    private data class GeneratedAudio(val samples: FloatArray, val frames: Int, val ended: Boolean)
    private data class AsyncCodecChunk(val samples: FloatArray?, val elapsedNs: Long)

    private val acoustic: OrtSession by lazy {
        val graph = session(LocalTtsRemoteModels.INT8_ACOUSTIC_FILENAME)
        textHead = floats(textEmbedding, textVocabulary.toLong(), hidden.toLong()).also { weights += it }
        audioHeads = List(codebooks) { channel ->
            val size = audioVocabulary * hidden
            val matrix = audioEmbedding.duplicate().apply { position(channel * size); limit((channel + 1) * size) }.slice()
            OnnxTensor.createTensor(environment, matrix,
                longArrayOf(audioVocabulary.toLong(), hidden.toLong())).also { weights += it }
        }
        projectionInput = floats(projectionBuffer, hidden.toLong()).also { weights += it }
        acousticStartTensor = floats(acousticStartBuffer, 1, 2, hidden.toLong()).also { weights += it }
        acousticTokenTensor = floats(acousticTokenBuffer, 1, 1, hidden.toLong()).also { weights += it }
        acousticPositions = List(codebooks) { channel ->
            (if (channel == 0) longs(longArrayOf(0, 1), 1, 2)
                else longs(longArrayOf((channel + 1).toLong()), 1, 1)).also { weights += it }
        }
        emptyAcousticPast = buildMap {
            for (i in 0 until localLayers) {
                put("past_k_$i", floats(FloatArray(0), 1, localHeads.toLong(), 0,
                    (hidden / localHeads).toLong()).also { weights += it })
                put("past_v_$i", floats(FloatArray(0), 1, localHeads.toLong(), 0,
                    (hidden / localHeads).toLong()).also { weights += it })
            }
        }
        graph
    }

    private fun readFloats(tensor: OnnxTensor): FloatArray {
        val buffer = floatView(tensor)
        return FloatArray(buffer.remaining()).also { buffer.get(it) }
    }

    init {
        try {
            if (usesFrameGraph) {
                TurboFrameState.validatePolicy(generatedCodebooks, referenceFrameLimit)
                require(config.getString("frame_graph") == "vieneu_frame.onnx" &&
                    codebooks == 16 && audioPad == 1024 && hidden == 768)
            }
            ZipFile(File(directory, "vieneu_v3_heads.npz")).use { zip ->
                fun load(name: String) = numpyFloats(zip.getInputStream(zip.getEntry("$name.npy")).use { it.readBytes() })
                fun loadBuffer(name: String): Pair<ByteBuffer?, FloatBuffer> {
                    val entry = zip.getEntry("$name.npy")
                    val cache = File(directory, ".runtime-weights/$name.npy")
                    return try {
                        if (!cache.isFile || cache.length() != entry.size) {
                            cache.parentFile?.mkdirs()
                            val temporary = File.createTempFile(name, ".tmp", cache.parentFile)
                            try {
                                zip.getInputStream(entry).use { input ->
                                    temporary.outputStream().buffered(64 * 1024).use { output -> input.copyTo(output, 64 * 1024) }
                                }
                                if (temporary.length() != entry.size || !temporary.renameTo(cache)) {
                                    throw IOException("Không lưu được bảng trọng số.")
                                }
                            } finally { temporary.delete() }
                        }
                        val bytes = numpyByteBuffer(cache)
                        bytes to bytes.asFloatBuffer()
                    } catch (diagnosticCaughtError: IOException) {
                        null to FloatBuffer.wrap(load(name))
                    }
                }
                val (textBytes, textFloats) = loadBuffer("text_emb")
                val (audioBytes, audioFloats) = loadBuffer("audio_emb")
                textEmbeddingBytes = textBytes
                audioEmbeddingBytes = audioBytes
                textEmbedding = textFloats
                audioEmbedding = audioFloats
                for (c in 0 until hidden) speechStartEmb[c] = textEmbedding[speechStart * hidden + c]
                speakerWeight = load("xvec_w")
                speakerBias = load("xvec_b")
                speakerNormWeight = load("xvec_ln_w")
                speakerNormBias = load("xvec_ln_b")
                normEpsilon = load("xvec_ln_eps")[0]
            }
            check(SeaPhonemizer.ensureLoaded()) { "Không thể nạp thư viện phiên âm." }
            phonemizer = SeaPhonemizer.open(File(directory, "sea_g2p.bin").absolutePath.toByteArray())
            require(phonemizer != 0L) { "Không khởi tạo được bộ âm vị tiếng Việt." }
            tokenizer = ByteLevelBpeTokenizer.load(File(directory, "tokenizer.json"))
            if (shareBackboneSession) {
                prefillExtraFeeds = buildMap {
                    put("position_ids", longs(longArrayOf(0), 1, 1).also { weights += it })
                    for (i in 0 until layers) {
                        for (kind in listOf("k", "v")) {
                            put("past_${kind}_$i", floats(FloatArray(0), 1,
                                config.getLong("num_key_value_heads"), 0,
                                config.getLong("head_dim")).also { weights += it })
                        }
                    }
                }
            }
            val fp32CodecAvailable = LocalTtsRemoteModels.hasLocalFp32Codec(directory)
            val codecRelPath = if (fp32CodecAvailable) LocalTtsRemoteModels.FP32_CODEC_ONNX_PATH else "codec/moss_audio_tokenizer_decode_full.onnx"
            val codecFile = File(directory, codecRelPath)
            if (VieNeuNativeOps.isLoaded && codecFile.isFile) {
                codecEngineHandle = VieNeuNativeOps.createCodecEngine(codecFile.absolutePath)
                if (codecEngineHandle != 0L) {
                    hasFp32Codec = fp32CodecAvailable
                    if (VieNeuNativeOps.hasIndependentCodecPool()) {
                        codecExecutor = Executors.newSingleThreadExecutor { runnable ->
                            Thread(runnable, "meridian-codec-worker").apply {
                                isDaemon = true
                                priority = Thread.NORM_PRIORITY - 1
                            }
                        }
                    }
                }
            }
            if (codecEngineHandle == 0L) {
                codec = session("codec/moss_audio_tokenizer_decode_full.onnx")
                hasFp32Codec = false
            }
            decodeTokenTensor = floats(decodeTokenBuffer, 1, 1, hidden.toLong()).also { weights += it }
            decodePosTensor = OnnxTensor.createTensor(environment, decodePosBuffer, longArrayOf(1, 1)).also { weights += it }
            if (VieNeuNativeOps.isLoaded) {
                headBankHandle = VieNeuNativeOps.createHeadBank(
                    textEmbeddingBytes, audioEmbeddingBytes, textVocabulary, audioVocabulary, codebooks, hidden,
                )
                for (acFile in resolveNativeAcousticCandidates(directory, usesFrameGraph)) {
                    val handle = VieNeuNativeOps.createAcousticEngine(acFile.absolutePath)
                    if (handle != 0L) {
                        if (VieNeuNativeOps.acousticMaxCodebooks(handle) >= generatedCodebooks) {
                            acousticEngineHandle = handle
                            break
                        } else {
                            VieNeuNativeOps.destroyAcousticEngine(handle)
                        }
                    }
                }
                val prefillFile = File(directory, "vieneu_prefill.onnx")
                val decFile = File(directory, "vieneu_decode_step.onnx")
                val sharedFile = File(directory, "vieneu_backbone_shared.data")
                val sharedPath = if (sharedFile.isFile) sharedFile.absolutePath else ""
                if (usesFrameGraph) {
                    if (prefillFile.isFile && sharedFile.isFile) {
                        backboneEngineHandle = VieNeuNativeOps.createBackboneEngine(prefillFile.absolutePath, sharedPath)
                    }
                    if (backboneEngineHandle == 0L && decFile.isFile) {
                        backboneEngineHandle = VieNeuNativeOps.createBackboneEngine(decFile.absolutePath, sharedPath)
                    }
                } else if (sharedFile.isFile) {
                    if (prefillFile.isFile) {
                        backboneEngineHandle = VieNeuNativeOps.createBackboneEngine(prefillFile.absolutePath, sharedPath)
                    }
                    if (backboneEngineHandle == 0L && decFile.isFile) {
                        backboneEngineHandle = VieNeuNativeOps.createBackboneEngine(decFile.absolutePath, sharedPath)
                    }
                }
            }
        } catch (error: Throwable) {
 close(); throw error }
    }

    internal fun forgetVoice(voice: String) {
        speakerAnchors.remove(voice)
        conditioning.remove(voice)
        refPromptCache.remove(voice)
    }

    override suspend fun prepareVoice(voice: String) {
        val profile = resolveProfile(voice)
        val anchor = speakerAnchors.getOrPut(voice) { speakerAnchor(profile.speaker) }
        if (profile.tuning?.normal?.useReference == false && profile.tuning.short?.useReference != true) return
        val references = selectReferences(profile)
        refPromptCache.getOrPut(voice) { buildRefPrompt(references, anchor) }
    }

    private fun resolveProfile(voice: String): TurboVoiceConditioning.Profile =
        conditioning.getOrPut(voice) {
            val custom = customVoice(voice)
            val base = TurboVoiceConditioning.resolve(custom ?: presetVoice(voice), custom != null || voice.startsWith("preset_"))
            if (base.isCustom && !base.hasBestRange && base.codes.size > CUSTOM_REFERENCE_FRAME_LIMIT) {
                val best = detectBestCustomRange(base.codes)
                if (best != null) {
                    val start = best.first
                    val end = best.last + 1
                    if (custom != null) runCatching { persistBestRange(voice, start, end) }
                    base.copy(bestStart = start, bestEnd = end, hasBestRange = true)
                } else {
                    base
                }
            } else {
                base
            }
        }

    private fun detectBestCustomRange(codes: List<IntArray>): IntRange? {
        val savedMetrics = metrics
        metrics = null
        return try {
            runCatching {
                val wave = decodeFrames(codes, 0)
                if (wave.size < sampleRate * 3) return@runCatching null
                VoiceReferenceQuality.selectFrameRange(
                    wave = wave,
                    sampleRate = sampleRate,
                    frameSamples = 3840,
                    totalFrames = codes.size,
                    minSeconds = 3.0,
                    maxSeconds = 12.0,
                    maxFrames = CUSTOM_REFERENCE_FRAME_LIMIT,
                )
            }.getOrNull()
        } finally {
            metrics = savedMetrics
        }
    }

    private fun selectReferences(profile: TurboVoiceConditioning.Profile): List<IntArray> =
        if (profile.isCustom) {
            if (profile.hasBestRange) {
                TurboVoiceConditioning.selectReferenceFrames(
                    profile.codes.subList(profile.bestStart, profile.bestEnd),
                    Int.MAX_VALUE,
                )
            } else {
                TurboVoiceConditioning.selectReferenceFrames(profile.codes, CUSTOM_REFERENCE_FRAME_LIMIT)
            }
        } else {
            TurboVoiceConditioning.selectReferenceFrames(profile.codes, referenceFrameLimit)
        }

    private fun buildRefPrompt(references: List<IntArray>, anchor: FloatArray): FloatArray {
        val out = FloatArray(references.size * hidden)
        val refSlot = config.getInt("audio_ref_slot_token_id")
        for (i in references.indices) {
            embedInto(refSlot, references[i], anchor, out, i * hidden)
        }
        return out
    }

    private fun resolveVietnameseVowelPhones(): Map<Char, String> {
        vietnameseVowelPhones?.let { return it }
        if (phonemizer == 0L) return emptyMap()
        return VietnameseSpeechNormalizer.extractVietnameseVowelPhones { word ->
            SeaPhonemizer.phonemize(phonemizer, word.toByteArray())?.toString(Charsets.UTF_8) ?: ""
        }.also { vietnameseVowelPhones = it }
    }

    override fun prepareText(text: String): String =
        normalizeLinesPreservingBoundaries(text) { line ->
            TurboCueFrontend.transform(line) {
                val vi = VietnameseSpeechNormalizer.normalize(it)
                val normalized = VietnameseSpeechNormalizer.transformPreservingStandaloneVowels(
                    input = vi,
                    transformChunk = { chunk ->
                        SeaPhonemizer.normalize(phonemizer, chunk.toByteArray())?.toString(Charsets.UTF_8)?.trim()
                            ?.takeIf { s -> s.isNotEmpty() } ?: chunk.trim()
                    },
                    transformVowel = { ch -> ch.toString() },
                )
                normalized.ifEmpty { vi }
            }
        }

    private fun speakerAnchor(speaker: FloatArray): FloatArray {
        val vector = FloatArray(hidden) { row ->
            var sum = speakerBias[row]
            for (column in speaker.indices) sum += speaker[column] * speakerWeight[row * speaker.size + column]
            sum
        }
        val mean = vector.sum() / hidden
        var variance = 0f
        for (value in vector) variance += (value - mean) * (value - mean)
        val scale = sqrt(variance / hidden + normEpsilon)
        return FloatArray(hidden) { (vector[it] - mean) / scale * speakerNormWeight[it] + speakerNormBias[it] }
    }

    private fun embedInto(text: Int, codes: IntArray?, anchor: FloatArray, out: FloatArray, outOffset: Int = 0) {
        if (useWindowedCodec && VieNeuNativeOps.embedInto(
                textEmbeddingBytes, audioEmbeddingBytes, text, codes, audioPad, audioVocabulary, hidden, anchor, out, outOffset,
            )
        ) {
            return
        }
        val textBase = text * hidden
        for (column in 0 until hidden) {
            var sum = textEmbedding[textBase + column] + anchor[column]
            if (codes != null) {
                for (channel in codes.indices) {
                    val code = codes[channel]
                    if (code != audioPad) sum += audioEmbedding[(channel * audioVocabulary + code) * hidden + column]
                }
            }
            out[outOffset + column] = sum
        }
    }

    private fun logits(vector: FloatArray, matrix: OnnxTensor): FloatArray {
        projectionBuffer.clear()
        projectionBuffer.put(vector)
        projectionBuffer.flip()
        return infer(projection, mapOf("matrix" to matrix, "vector" to projectionInput)).use { readFloats(it[0] as OnnxTensor) }
    }

    private fun sample(logits: FloatArray, history: IntArray, random: Double, params: VoiceSampling): Int {
        if (useWindowedCodec && VieNeuNativeOps.isLoaded) {
            VieNeuNativeOps.sampleTopKP(logits, history, random, params.penalty, params.temperature, params.topK, params.topP)?.let { return it }
        }
        for (i in logits.indices) if (history[i] > 0) logits[i] = if (logits[i] < 0) logits[i] * params.penalty else logits[i] / params.penalty
        val candidates = IntArray(minOf(params.topK, logits.size))
        var candidateCount = 0
        for (index in logits.indices) {

            if (candidateCount == candidates.size &&
                logits[index].compareTo(logits[candidates[candidates.lastIndex]]) <= 0) continue
            var slot = candidateCount
            while (slot > 0 && logits[index].compareTo(logits[candidates[slot - 1]]) > 0) slot--
            if (slot < candidates.size) {
                for (position in minOf(candidateCount, candidates.lastIndex) downTo slot + 1) {
                    candidates[position] = candidates[position - 1]
                }
                candidates[slot] = index
                if (candidateCount < candidates.size) candidateCount++
            }
        }
        val maximum = logits[candidates[0]] / params.temperature
        val probabilities = DoubleArray(candidates.size) { exp((logits[candidates[it]] / params.temperature - maximum).toDouble()) }
        val total = probabilities.sum()
        var cumulative = 0.0
        var count = 0
        while (count < probabilities.size && cumulative < params.topP) {
            cumulative += probabilities[count] / total
            count++
        }
        var draw = random * (0 until count).sumOf { probabilities[it] }
        for (i in 0 until count) { draw -= probabilities[i]; if (draw <= 0) return candidates[i] }
        return candidates[count - 1]
    }

    private fun lastHiddenInto(result: OrtSession.Result, out: FloatArray): FloatArray {
        val buffer = floatView(result[0] as OnnxTensor)
        buffer.position(buffer.limit() - hidden)
        buffer.get(out, 0, hidden)
        return out
    }

    private fun pastFeeds(result: OrtSession.Result, count: Int): Map<String, OnnxTensor> = buildMap {
        for (i in 0 until count) {
            put("past_k_$i", result[1 + i] as OnnxTensor)
            put("past_v_$i", result[1 + count + i] as OnnxTensor)
        }
    }

    private suspend fun frame(globalHidden: FloatArray, histories: Array<IntArray>, queues: Array<ArrayDeque<Int>>, draws: DoubleArray, params: VoiceSampling, tuned: Boolean): Pair<IntArray, Boolean> {
        if (TurboFrameState.useFixedFrame(usesFrameGraph, tuned)) {
            coroutineContext.ensureActive()
            val tensors = mutableListOf<OnnxTensor>()
            fun own(tensor: OnnxTensor) = tensor.also { tensors += it }
            try {
                val history = IntArray(codebooks * audioVocabulary) { histories[it / audioVocabulary][it % audioVocabulary] }
                val feeds = mapOf(
                    "global_hidden" to own(floats(globalHidden, 1, 1, hidden.toLong())),
                    "histories" to own(ints(history, codebooks.toLong(), audioVocabulary.toLong())),
                    "random_draws" to own(OnnxTensor.createTensor(environment, DoubleBuffer.wrap(draws), longArrayOf(codebooks.toLong()))),
                )
                return infer(fixedFrame, feeds).use { output ->
                    val codes = outputLongs(output[0] as OnnxTensor).map { it.toInt() }.toIntArray()
                    val finished = ((output[1] as OnnxTensor).value as BooleanArray).single()
                    TurboFrameState.update(codes, histories, queues, audioPad, generatedCodebooks)
                    coroutineContext.ensureActive()
                    codes to finished
                }
            } finally { tensors.forEach { it.close() } }
        }
        var state: OrtSession.Result? = null
        val decoder = acoustic
        val useNativeHeads = useWindowedCodec && headBankHandle != 0L
        try {
            if (useWindowedCodec) {
                acousticStartBuffer.clear()
                acousticStartBuffer.put(globalHidden)
                acousticStartBuffer.put(speechStartEmb)
                acousticStartBuffer.flip()
                val feeds = emptyAcousticPast + mapOf("token_emb" to acousticStartTensor, "position_ids" to acousticPositions[0])
                state = infer(decoder, feeds)
            } else {
                val created = mutableListOf<OnnxTensor>()
                fun own(tensor: OnnxTensor) = tensor.also { created += it }
                System.arraycopy(globalHidden, 0, acousticStartArray, 0, hidden)
                System.arraycopy(speechStartEmb, 0, acousticStartArray, hidden, hidden)
                val feeds = emptyAcousticPast + mapOf("token_emb" to own(floats(acousticStartArray, 1, 2, hidden.toLong())),
                    "position_ids" to acousticPositions[0])
                state = try { infer(decoder, feeds) } finally { created.forEach { it.close() } }
            }
            floatView(state[0] as OnnxTensor).get(slotScratch, 0, hidden)
            val slot = slotScratch
            val codes = IntArray(codebooks) { audioPad }
            for (channel in 0 until generatedCodebooks) {
                checkCurrent()
                coroutineContext.ensureActive()
                if (channel > 0) {
                    val offset = ((channel - 1) * audioVocabulary + codes[channel - 1]) * hidden
                    val position = acousticPositions[channel]
                    val next = if (useWindowedCodec) {
                        val srcSlice = audioEmbedding.duplicate()
                        srcSlice.position(offset)
                        srcSlice.limit(offset + hidden)
                        acousticTokenBuffer.clear()
                        acousticTokenBuffer.put(srcSlice)
                        acousticTokenBuffer.flip()
                        infer(decoder, pastFeeds(state!!, localLayers) + mapOf("token_emb" to acousticTokenTensor, "position_ids" to position))
                    } else {
                        val token = floats(audioEmbedding.duplicate().apply { position(offset); limit(offset + hidden) }.slice(), 1, 1, hidden.toLong())
                        try { infer(decoder, pastFeeds(state!!, localLayers) + mapOf("token_emb" to token, "position_ids" to position)) }
                            finally { token.close() }
                    }
                    state!!.close()
                    state = next
                }
                val stepHidden = lastHiddenInto(state!!, hiddenScratch)
                val draw = draws[channel]
                val nativeToken = if (useNativeHeads) {
                    measure("native_projection") {
                        VieNeuNativeOps.projectAndSampleAudio(headBankHandle, channel, stepHidden, histories[channel], draw, params.penalty, params.temperature, params.topK, params.topP)
                    }
                } else null
                codes[channel] = nativeToken ?: sample(logits(stepHidden, audioHeads[channel]), histories[channel], draw, params)
                histories[channel][codes[channel]]++
                queues[channel].addLast(codes[channel])
                if (queues[channel].size > 64) histories[channel][queues[channel].removeFirst()]--
            }
            val ended = if (useNativeHeads) {
                measure("native_projection") {
                    VieNeuNativeOps.isSpeechEnd(headBankHandle, slot, textEmbeddingBytes, speechEnd)
                }
            } else null
            if (ended != null) return codes to ended
            val control = logits(slot, textHead)
            return codes to (control.indices.maxBy { control[it] } == speechEnd)
        } finally { state?.close() }
    }

    internal var stream: FrameWindow? = null
    internal var isCurrent: (() -> Boolean)? = null
    internal var useWindowedCodec: Boolean = true

    private fun checkCurrent() {
        if (isCurrent?.invoke() == false) throw kotlinx.coroutines.CancellationException("Speech interrupted")
    }

    private fun decodeFrameRange(frames: List<IntArray>, startFrame: Int, endFrame: Int): FloatArray {
        val count = endFrame - startFrame
        if (count <= 0) return FloatArray(0)
        val flat = IntArray(count * codebooks)
        var pos = 0
        for (f in startFrame until endFrame) {
            val row = frames[f]
            System.arraycopy(row, 0, flat, pos, codebooks)
            pos += codebooks
        }
        return measure("codec_decode") {
            if (useWindowedCodec && codecEngineHandle != 0L) {
                val nativeOut = FloatArray(count * 3840)
                if (VieNeuNativeOps.codecDecode(codecEngineHandle, flat, count, codebooks, nativeOut)) {
                    return@measure nativeOut
                }
            }
            val session = codec ?: session("codec/moss_audio_tokenizer_decode_full.onnx").also { codec = it }
            run(session, mapOf("audio_codes" to ints(flat, 1, count.toLong(), codebooks.toLong()),
                "audio_code_lengths" to ints(intArrayOf(count), 1))) { output ->
                val tensor = output[0] as OnnxTensor
                val samples = floatView(tensor)
                val length = outputInts(output[1] as OnnxTensor)[0]
                val stride = tensor.info.shape.last().toInt()
                val channels = tensor.info.shape[1].toInt()
                val out = FloatArray(length)
                val usedNative = useWindowedCodec && VieNeuNativeOps.isLoaded &&
                    VieNeuNativeOps.planarToMonoBytes(tensor.byteBuffer, channels, stride, length, out)
                if (!usedNative) {
                    if (channels == 1) {
                        samples.get(out, 0, length)
                    } else {
                        val inv = 1f / channels
                        for (i in 0 until length) {
                            var sum = 0f
                            var c = 0
                            while (c < channels) {
                                sum += samples.get(c * stride + i)
                                c++
                            }
                            out[i] = sum * inv
                        }
                    }
                }
                out
            }
        }
    }

    private fun decodeStreamRange(frames: List<IntArray>, startFrame: Int, endFrame: Int): FloatArray? {
        val count = endFrame - startFrame
        if (count <= 0) return FloatArray(0)
        if (!useWindowedCodec || codecEngineHandle == 0L) return null
        val flat = IntArray(count * codebooks)
        var pos = 0
        for (f in startFrame until endFrame) {
            val row = frames[f]
            System.arraycopy(row, 0, flat, pos, codebooks)
            pos += codebooks
        }
        return measure("codec_decode") {
            val nativeOut = FloatArray(count * 3840)
            if (VieNeuNativeOps.codecDecodeStream(codecEngineHandle, flat, count, codebooks, nativeOut, useFastPool = true)) {
                nativeOut
            } else {
                null
            }
        }
    }

    private fun decodeFrames(frames: List<IntArray>, startFrame: Int = 0): FloatArray {
        val count = frames.size - startFrame
        if (count <= 0) return FloatArray(0)
        if (!useWindowedCodec || count <= CodecWindowPlanner.MAX_SINGLE_FRAMES) {
            return decodeFrameRange(frames, startFrame, frames.size)
        }
        return CodecWindowPlanner.decodeOverlapAdd(startFrame, frames.size) { winStart, winEnd ->
            decodeFrameRange(frames, winStart, winEnd)
        }
    }

    override suspend fun synthesize(text: String, voice: String): FloatArray {
        checkCurrent()
        coroutineContext.ensureActive()
        val spokenPhones = measure("phonemize") {
            val vowelPhones = resolveVietnameseVowelPhones()
            TurboCueFrontend.transform(text) {
                val vi = VietnameseSpeechNormalizer.normalize(it)
                VietnameseSpeechNormalizer.transformPreservingStandaloneVowels(
                    input = vi,
                    transformChunk = { chunk ->
                        SeaPhonemizer.phonemize(phonemizer, chunk.toByteArray())?.toString(Charsets.UTF_8) ?: ""
                    },
                    transformVowel = { ch ->
                        vowelPhones[ch]
                            ?: SeaPhonemizer.phonemize(phonemizer, ch.toString().toByteArray())?.toString(Charsets.UTF_8)
                            ?: ""
                    },
                )
            }
        }
        val profile = resolveProfile(voice)
        val phones = TurboAudioQuality.completePrompt(voice, spokenPhones, text, profile.tuning?.vowels.orEmpty())
        val guarded = TurboAudioQuality.guardShort(voice, phones)
        val variantMask = if (guarded) profile.tuning?.variantMask(phones) ?: 0L else 0L
        if (guarded) stream = null
        val phoneIds = measure("tokenize") {
            tokenizer!!.encode(phones)
        }
        metrics?.value("textTokens", phoneIds.size)
        val tuned = profile.tuning != null
        val params = profile.tuning?.sampling(text) ?: VoiceSampling(style = config.getInt("default_style_token_id"))
        val references = if (params.useReference) selectReferences(profile) else emptyList()
        metrics?.value("style", params.style)
        metrics?.value("sampling", if (TurboFrameState.useFixedFrame(usesFrameGraph, tuned) && !(useWindowedCodec && acousticEngineHandle != 0L && headBankHandle != 0L)) "model" else "k${params.topK}/${params.temperature}")
        val anchor = measure("speakerAnchor") {
            speakerAnchors.getOrPut(voice) { speakerAnchor(profile.speaker) }
        }
        val textIds = longArrayOf(params.style.toLong(), config.getLong("text_prompt_start_token_id")) +
            phoneIds + longArrayOf(config.getLong("text_prompt_end_token_id"))
        val promptLength = textIds.size + references.size
        val prompt = FloatArray(promptLength * hidden)
        for (i in textIds.indices) embedInto(textIds[i].toInt(), null, anchor, prompt, i * hidden)
        if (references.isNotEmpty()) {
            val refPrompt = refPromptCache.getOrPut(voice) { buildRefPrompt(references, anchor) }
            System.arraycopy(refPrompt, 0, prompt, textIds.size * hidden, refPrompt.size)
        }
        val limit = TurboAudioQuality.frameLimit(phones)
        suspend fun generate(attempt: Int): GeneratedAudio {
            val samplingRandom = Random(TurboVoiceStability.seed(profile.identity, phoneIds, attempt) xor variantMask)
            var state: OrtSession.Result? = null
            try {
                checkCurrent()
                val nativeBackboneActive = useWindowedCodec && backboneEngineHandle != 0L &&
                    promptLength + limit <= 1024 &&
                    measure("native_prefill") {
                        VieNeuNativeOps.backbonePrefill(backboneEngineHandle, prompt, promptLength, hiddenScratch)
                    }
                if (!nativeBackboneActive) {
                    val input = floats(prompt, 1, promptLength.toLong(), hidden.toLong())
                    state = try {
                        measure("prefill") { infer(prefill, prefillExtraFeeds + mapOf("inputs_embeds" to input)) }
                    } finally { input.close() }
                }
                stream?.markDecodeStart()
                val frames = mutableListOf<IntArray>()
                var ended = false
                var useNativeAcoustic = useWindowedCodec && acousticEngineHandle != 0L && headBankHandle != 0L
                val histories = Array(codebooks) { IntArray(audioVocabulary) }
                val queues = Array(codebooks) { ArrayDeque<Int>() }
                val historiesFlat = if (useNativeAcoustic) IntArray(codebooks * audioVocabulary) else IntArray(0)
                val ringBufFlat = if (useNativeAcoustic) IntArray(codebooks * 64) else IntArray(0)
                val ringPos = if (useNativeAcoustic) IntArray(codebooks) else IntArray(0)
                val ringSize = if (useNativeAcoustic) IntArray(codebooks) else IntArray(0)
                val draws = DoubleArray(codebooks)
                val causalCodec = useWindowedCodec && codecEngineHandle != 0L
                val asyncExecutor = if (causalCodec) codecExecutor else null
                val useCausalPipeline = causalCodec && (stream != null || asyncExecutor != null)
                val decodedChunks = ArrayList<FloatArray>()
                var causalSubmittedFrames = 0
                var causalDecodedFrames = 0
                var pendingCodec: Future<AsyncCodecChunk>? = null
                var pendingCodecCount = 0
                var causalFailed = false
                if (useCausalPipeline) {
                    VieNeuNativeOps.codecResetStream(codecEngineHandle)
                    stream?.enableCausal(fastNative = nativeBackboneActive && useNativeAcoustic)
                }
                fun collectPendingCodec(wait: Boolean) {
                    val fut = pendingCodec ?: return
                    if (!wait && !fut.isDone) return
                    pendingCodec = null
                    val count = pendingCodecCount
                    pendingCodecCount = 0
                    val result = try {
                        fut.get()
                    } catch (_: Throwable) {
                        AsyncCodecChunk(null, 0L)
                    }
                    if (result.elapsedNs > 0L) {
                        metrics?.record("codec_decode", result.elapsedNs)
                    }
                    val partial = result.samples
                    if (partial != null) {
                        causalDecodedFrames += count
                        val w = stream
                        if (w != null && w.causal) {
                            w.offerCausal(partial)
                        } else {
                            decodedChunks.add(partial)
                        }
                    } else {
                        causalFailed = true
                        stream = null
                    }
                }
                fun submitCausalCodecChunk(startFrame: Int, endFrame: Int) {
                    collectPendingCodec(wait = true)
                    if (causalFailed || endFrame <= startFrame) return
                    val count = endFrame - startFrame
                    val flat = IntArray(count * codebooks)
                    var pos = 0
                    for (f in startFrame until endFrame) {
                        System.arraycopy(frames[f], 0, flat, pos, codebooks)
                        pos += codebooks
                    }
                    causalSubmittedFrames = endFrame
                    val exec = asyncExecutor
                    if (exec != null) {
                        val handle = codecEngineHandle
                        val cb = codebooks
                        pendingCodecCount = count
                        pendingCodec = exec.submit(Callable {
                            val t0 = System.nanoTime()
                            val nativeOut = FloatArray(count * 3840)
                            val ok = VieNeuNativeOps.codecDecodeStream(handle, flat, count, cb, nativeOut, useFastPool = false)
                            AsyncCodecChunk(if (ok) nativeOut else null, System.nanoTime() - t0)
                        })
                    } else {
                        val partial = measure("codec_decode") {
                            val nativeOut = FloatArray(count * 3840)
                            if (VieNeuNativeOps.codecDecodeStream(codecEngineHandle, flat, count, codebooks, nativeOut, useFastPool = true)) {
                                nativeOut
                            } else {
                                null
                            }
                        }
                        if (partial != null) {
                            causalDecodedFrames += count
                            val w = stream
                            if (w != null && w.causal) {
                                w.offerCausal(partial)
                            } else {
                                decodedChunks.add(partial)
                            }
                        } else {
                            causalFailed = true
                            stream = null
                        }
                    }
                }
                try {
                    for (index in 0 until limit) {
                        checkCurrent()
                        coroutineContext.ensureActive()
                        val frameStart = System.nanoTime()
                        val globalHidden = if (nativeBackboneActive) hiddenScratch else lastHiddenInto(state!!, hiddenScratch)
                        for (ch in draws.indices) draws[ch] = samplingRandom.nextDouble()
                        val (codes, finished) = if (useNativeAcoustic) {
                            val frameCodes = IntArray(codebooks)
                            val endedFlag = measure("native_acoustic_frame") {
                                VieNeuNativeOps.generateFrame(
                                    acousticEngineHandle,
                                    headBankHandle,
                                    globalHidden,
                                    speechStartEmb,
                                    audioEmbeddingBytes,
                                    textEmbeddingBytes,
                                    speechEnd,
                                    audioVocabulary,
                                    generatedCodebooks,
                                    draws,
                                    historiesFlat,
                                    ringBufFlat,
                                    ringPos,
                                    ringSize,
                                    frameCodes,
                                    params.penalty, params.temperature, params.topK, params.topP, tuned,
                                )
                            }
                            if (endedFlag != null) {
                                for (ch in generatedCodebooks until codebooks) frameCodes[ch] = audioPad
                                frameCodes to endedFlag
                            }
                            else {
                                useNativeAcoustic = false
                                for (previous in frames.takeLast(64)) {
                                    TurboFrameState.update(previous, histories, queues, audioPad, generatedCodebooks)
                                }
                                frame(globalHidden, histories, queues, draws, params, tuned)
                            }
                        } else {
                            frame(globalHidden, histories, queues, draws, params, tuned)
                        }
                        metrics?.record("frame_step", System.nanoTime() - frameStart)
                        checkCurrent()
                        frames += codes
                        if (finished) { ended = true; break }
                        if (useCausalPipeline && !causalFailed) {
                            collectPendingCodec(wait = false)
                            checkCurrent()
                            val window = stream
                            if (window != null && window.causal) {
                                val bgReady = asyncExecutor != null && window.sent > 0 && frames.size - causalSubmittedFrames >= 6
                                if (pendingCodec == null && frames.size > causalSubmittedFrames && (window.dueAtLeast(frames.size) || bgReady)) {
                                    val batchEnd = if (window.sent > 0 && causalSubmittedFrames <= 12) {
                                        minOf(frames.size, causalSubmittedFrames + 6)
                                    } else {
                                        frames.size
                                    }
                                    submitCausalCodecChunk(causalSubmittedFrames, batchEnd)
                                    checkCurrent()
                                }
                            } else if (asyncExecutor != null) {
                                if (pendingCodec == null && frames.size - causalSubmittedFrames >= 6) {
                                    submitCausalCodecChunk(causalSubmittedFrames, frames.size)
                                }
                            }
                        } else {
                            val window = stream
                            if (window != null && window.due(frames.size)) {
                                val sliceStart = if (!useWindowedCodec || window.sent == 0) 0 else maxOf(0, window.sent / 3840 - FrameWindow.CONTEXT_FRAMES)
                                val partial = try {
                                    decodeFrames(frames, sliceStart)
                                } catch (_: ai.onnxruntime.OrtException) {
                                    stream = null
                                    null
                                }
                                checkCurrent()
                                if (partial != null) {
                                    if (useWindowedCodec) window.offerWindow(partial, sliceStart * 3840)
                                    else window.offer(partial)
                                }
                                checkCurrent()
                            }
                        }
                        embedInto(speechStart, codes, anchor, decodeEmbedArray, 0)
                        if (nativeBackboneActive) {
                            val stepOk = measure("native_decode_step") {
                                VieNeuNativeOps.backboneDecodeStep(backboneEngineHandle, decodeEmbedArray, promptLength + index, hiddenScratch)
                            }
                            if (!stepOk) break
                        } else {
                            val next = if (useWindowedCodec) {
                                decodeTokenBuffer.clear()
                                decodeTokenBuffer.put(decodeEmbedArray)
                                decodeTokenBuffer.flip()
                                decodePosBuffer.put(0, (promptLength + index).toLong())
                                measure("decode_step") {
                                    infer(decode, pastFeeds(state!!, layers) + mapOf("inputs_embeds" to decodeTokenTensor, "position_ids" to decodePosTensor), "vieneu_decode_step")
                                }
                            } else {
                                val token = floats(decodeEmbedArray, 1, 1, hidden.toLong())
                                val position = longs(longArrayOf((promptLength + index).toLong()), 1, 1)
                                try {
                                    measure("decode_step") {
                                        infer(decode, pastFeeds(state!!, layers) + mapOf("inputs_embeds" to token, "position_ids" to position), "vieneu_decode_step")
                                    }
                                } finally { token.close(); position.close() }
                            }
                            state!!.close()
                            state = next
                        }
                    }
                    state?.close()
                    state = null
                    checkCurrent()
                    collectPendingCodec(wait = true)
                    checkCurrent()
                    val activeWindow = stream
                    val samples = if (useCausalPipeline && !causalFailed && causalDecodedFrames > 0) {
                        val prefixSamples = causalDecodedFrames * 3840
                        val tail = if (causalDecodedFrames < frames.size) {
                            decodeStreamRange(frames, causalDecodedFrames, frames.size)
                        } else {
                            FloatArray(0)
                        }
                        if (tail != null) {
                            val full = FloatArray(prefixSamples + tail.size)
                            if (activeWindow != null && activeWindow.causal) {
                                activeWindow.copyPrefixInto(full, prefixSamples)
                            } else {
                                var offset = 0
                                for (chunk in decodedChunks) {
                                    val copyLen = minOf(chunk.size, prefixSamples - offset)
                                    if (copyLen > 0) {
                                        chunk.copyInto(full, offset, 0, copyLen)
                                        offset += copyLen
                                    }
                                }
                            }
                            if (tail.isNotEmpty()) tail.copyInto(full, prefixSamples)
                            full
                        } else {
                            decodeFrames(frames, 0)
                        }
                    } else if (useCausalPipeline && !causalFailed && frames.isNotEmpty()) {
                        decodeStreamRange(frames, 0, frames.size) ?: decodeFrames(frames, 0)
                    } else if (useWindowedCodec && activeWindow != null && activeWindow.sent > 0) {
                        val sliceStart = maxOf(0, activeWindow.sent / 3840 - FrameWindow.CONTEXT_FRAMES)
                        val tail = decodeFrames(frames, sliceStart)
                        val outOffset = sliceStart * 3840
                        val full = FloatArray(outOffset + tail.size)
                        activeWindow.copyPrefixInto(full, outOffset)
                        tail.copyInto(full, outOffset)
                        full
                    } else {
                        decodeFrames(frames, 0)
                    }
                    return GeneratedAudio(samples, frames.size, ended)
                } finally {
                    val inflight = pendingCodec
                    if (inflight != null) {
                        pendingCodec = null
                        try {
                            inflight.get()
                        } catch (_: Throwable) {
                        }
                    }
                }
            } finally { state?.close() }
        }
        var selected = generate(0)
        var attempt = 0
        if (guarded) {
            while (TurboAudioQuality.needsRetry(selected.samples, phones, limit, selected.frames, selected.ended)) {
                if (++attempt > 2) throw UnusableSpeech()
                checkCurrent()
                coroutineContext.ensureActive()
                selected = generate(attempt)
            }
        }
        metrics?.value("frames", selected.frames)
        metrics?.value("codebooks", generatedCodebooks)
        metrics?.value("promptTokens", promptLength)
        metrics?.value("referenceFrames", references.size)
        metrics?.value("originalReferenceFrames", profile.originalFrames)
        metrics?.value("frameLimit", limit)
        metrics?.value("stopReason", if (selected.ended) "EOS" else "FRAME_LIMIT")
        metrics?.value("qualityCheck", if (guarded) "short:$attempt" else "off")
        metrics?.value(if (usesFrameGraph) "lowMode" else "mediumMode", if (useWindowedCodec) "phase0" else "legacy")
        metrics?.value("nativeAccel", if (useWindowedCodec && VieNeuNativeOps.isLoaded) "on" else "off")
        metrics?.value("headBank", if (useWindowedCodec && headBankHandle != 0L) "int8_sdot" else "onnx")
        metrics?.value("acousticEngine", if (useWindowedCodec && acousticEngineHandle != 0L && headBankHandle != 0L) VieNeuNativeOps.acousticEngineMode(acousticEngineHandle) else "onnx")
        metrics?.value("backboneEngine", if (useWindowedCodec && backboneEngineHandle != 0L) VieNeuNativeOps.backboneEngineMode(backboneEngineHandle) else "onnx")
        metrics?.value("codecEngine", if (useWindowedCodec && codecEngineHandle != 0L) VieNeuNativeOps.codecEngineMode(codecEngineHandle) else "onnx")
        metrics?.value("codecPipeline", if (useWindowedCodec && codecEngineHandle != 0L && codecExecutor != null) "async_pool" else "sync")
        metrics?.value("nativeCaps", VieNeuNativeOps.cpuCaps())
        return selected.samples
    }

    override fun close() {
        val exec = codecExecutor
        codecExecutor = null
        if (exec != null) {
            exec.shutdown()
            try {
                if (!exec.awaitTermination(2, TimeUnit.SECONDS)) {
                    exec.shutdownNow()
                }
            } catch (_: InterruptedException) {
                exec.shutdownNow()
            }
        }
        if (codecEngineHandle != 0L) { VieNeuNativeOps.destroyCodecEngine(codecEngineHandle); codecEngineHandle = 0L }
        if (backboneEngineHandle != 0L) { VieNeuNativeOps.destroyBackboneEngine(backboneEngineHandle); backboneEngineHandle = 0L }
        if (acousticEngineHandle != 0L) { VieNeuNativeOps.destroyAcousticEngine(acousticEngineHandle); acousticEngineHandle = 0L }
        if (headBankHandle != 0L) { VieNeuNativeOps.destroyHeadBank(headBankHandle); headBankHandle = 0L }
        tokenizer?.close(); tokenizer = null
        if (phonemizer != 0L) { SeaPhonemizer.close(phonemizer); phonemizer = 0L }
        vietnameseVowelPhones = null
        weights.forEach { it.close() }; weights.clear()
        textEmbeddingBytes = null
        audioEmbeddingBytes = null
        textEmbedding = FloatBuffer.allocate(0)
        audioEmbedding = FloatBuffer.allocate(0)
        speakerAnchors.clear()
        conditioning.clear()
        refPromptCache.clear()
        super.close()
    }
    companion object {
        internal const val CUSTOM_REFERENCE_FRAME_LIMIT = 150

        internal fun resolveNativeAcousticCandidates(directory: File, usesFrameGraph: Boolean): List<File> {
            val cachedAcFile = File(directory, LocalTtsRemoteModels.INT8_ACOUSTIC_FILENAME)
            val frameAcFile = File(directory, "vieneu_frame.onnx")
            val ordered = listOfNotNull(
                cachedAcFile.takeIf { it.isFile },
                frameAcFile.takeIf { it.isFile },
            )
            return ordered.distinctBy { it.absolutePath }
        }
    }
}

internal class FrameWindow(
    private val rate: Float,
    private val clock: () -> Long = { System.nanoTime() / 1_000_000L },
    private val deliver: (FloatArray) -> Unit,
) {
    companion object {
        const val CONTEXT_FRAMES = 6
    }
    private var started = clock()
    private var previousOffset = 0
    private val prefixChunks = ArrayList<FloatArray>()
    private val framesBeforeStart = minOf(8, maxOf(6, kotlin.math.ceil(4.0 * rate.coerceAtLeast(1f)).toInt()))
    private var causalFirstFrames = framesBeforeStart
    private var next = framesBeforeStart + 2
    private var previous: FloatArray? = null
    private var lastDelivery = started
    private var leadMs = 0L
    var causal = false
        private set
    var sent = 0
        private set

    fun markDecodeStart() {
        if (sent == 0 && prefixChunks.isEmpty()) {
            val now = clock()
            started = now
            lastDelivery = now
        }
    }

    fun enableCausal(fastNative: Boolean = false) {
        if (!causal && sent == 0 && prefixChunks.isEmpty()) {
            causal = true
            val fastTarget = kotlin.math.ceil(2.5 * rate.coerceAtLeast(1f)).toInt().coerceIn(4, 6)
            causalFirstFrames = if (fastNative) minOf(fastTarget, framesBeforeStart) else framesBeforeStart
            next = causalFirstFrames
        }
    }

    fun offerCausal(samples: FloatArray) {
        if (samples.isEmpty()) return
        val now = clock()
        prefixChunks.add(samples)
        val totalDecoded = prefixChunks.sumOf { it.size }
        if (sent == 0 && now - started > totalDecoded / 48.0 / rate * 0.85) {
            next = Int.MAX_VALUE
            return
        }
        if (sent == 0 && !samples.containsSpeech(samples.size)) {
            next = maxOf(next, totalDecoded / 3840) + causalFirstFrames
            return
        }
        val chunk = if (sent == 0 && prefixChunks.size > 1) {
            val combined = FloatArray(totalDecoded)
            copyPrefixInto(combined, totalDecoded)
            combined
        } else {
            samples
        }
        val duration = (chunk.size / 48.0 / rate).toLong()
        deliver(chunk)
        sent = totalDecoded
        leadMs = (leadMs - (now - lastDelivery)).coerceAtLeast(0L) + duration
        lastDelivery = now
        val anchorFrame = maxOf(next, totalDecoded / 3840)
        val maxGroup = if (causalFirstFrames <= 6) 8 else anchorFrame
        val group = minOf(maxGroup, minOf(anchorFrame, maxOf(causalFirstFrames, (leadMs * rate / 80f).toInt())))
        next = if (causalFirstFrames > 6 && anchorFrame >= 110) Int.MAX_VALUE else anchorFrame + group
    }

    fun due(frames: Int): Boolean {
        if (frames != next) return false
        if (sent == 0 && clock() - started > (causalFirstFrames * 80L * 0.85 / rate).toLong()) {
            next = Int.MAX_VALUE
            return false
        }
        return true
    }

    fun dueAtLeast(frames: Int): Boolean {
        if (frames < next) return false
        if (sent == 0 && clock() - started > (causalFirstFrames * 80L * 0.85 / rate).toLong()) {
            next = Int.MAX_VALUE
            return false
        }
        return true
    }

    private fun join(samples: FloatArray, offset: Int = 0) {
        val before = previous ?: return
        val curStart = sent - offset
        val prevStart = sent - previousOffset
        if (curStart < 0 || prevStart < 0) return
        val overlap = minOf(480, samples.size - curStart, before.size - prevStart)
        for (i in 0 until overlap) {
            val mix = CodecWindowPlanner.cosineFade(i, overlap)
            samples[curStart + i] = before[prevStart + i] * (1f - mix) + samples[curStart + i] * mix
        }
    }

    fun offer(samples: FloatArray) = offerWindow(samples, 0)

    fun offerWindow(samples: FloatArray, offset: Int) {
        val now = clock()
        val end = offset + samples.size - 2 * 3840
        if (end <= sent || (sent == 0 && now - started > end / 48.0 / rate * 0.85)) {
            next = Int.MAX_VALUE
            return
        }
        val localStart = sent - offset
        val localEnd = end - offset
        if (localStart < 0 || localEnd > samples.size || localEnd <= localStart) {
            next = Int.MAX_VALUE
            return
        }
        val duration = ((end - sent) / 48.0 / rate).toLong()
        if (sent == 0 && !samples.containsSpeech(localEnd)) {
            next += framesBeforeStart
            return
        }
        join(samples, offset)
        val chunk = samples.copyOfRange(localStart, localEnd)
        prefixChunks.add(chunk)
        deliver(chunk)
        previous = samples
        previousOffset = offset
        sent = end
        leadMs = (leadMs - (now - lastDelivery)).coerceAtLeast(0L) + duration
        lastDelivery = now
        val group = minOf(next - 2, maxOf(framesBeforeStart, (leadMs * rate / 80f).toInt()))
        next = if (next >= 110) Int.MAX_VALUE else next + group
    }

    private fun FloatArray.containsSpeech(end: Int): Boolean {
        for (i in 0 until end) if (kotlin.math.abs(this[i]) > 0.005f) return true
        return false
    }

    fun copyPrefixInto(dest: FloatArray, limit: Int) {
        var pos = 0
        for (chunk in prefixChunks) {
            if (pos >= limit) break
            val count = minOf(chunk.size, limit - pos)
            chunk.copyInto(dest, pos, 0, count)
            pos += count
        }
    }

    fun finish(samples: FloatArray) {
        join(samples, 0)
        previous = null
        prefixChunks.clear()
    }
}

internal fun normalizeLinesPreservingBoundaries(text: String, transform: (String) -> String): String {
    if (!text.contains('\n') && !text.contains('\r')) {
        return transform(text)
    }
    val lines = text.split(Regex("\\r?\\n"))
    val out = ArrayList<String>(lines.size)
    for (rawLine in lines) {
        val trimmed = rawLine.trim()
        if (trimmed.isEmpty()) continue
        val normalized = transform(trimmed).trim()
        if (normalized.isNotEmpty()) {
            out.add(normalized)
        } else {
            out.add(trimmed)
        }
    }
    return out.joinToString("\n")
}

internal object CodecWindowPlanner {
    const val SAMPLES_PER_FRAME = 3840
    const val MAX_SINGLE_FRAMES = 40
    const val STEP_FRAMES = 28
    const val LEFT_CONTEXT_FRAMES = 6
    const val RIGHT_CONTEXT_FRAMES = 2
    const val CROSSFADE_SAMPLES = 480
    private val COSINE_480 = FloatArray(CROSSFADE_SAMPLES) { i ->
        (0.5 * (1.0 - kotlin.math.cos(Math.PI * i / CROSSFADE_SAMPLES))).toFloat()
    }

    internal fun cosineFade(index: Int, length: Int): Float =
        if (length == CROSSFADE_SAMPLES) COSINE_480[index]
        else (0.5 * (1.0 - kotlin.math.cos(Math.PI * index / length))).toFloat()

    fun decodeOverlapAdd(
        startFrame: Int,
        endFrame: Int,
        decodeRange: (Int, Int) -> FloatArray,
    ): FloatArray {
        val totalFrames = endFrame - startFrame
        if (totalFrames <= 0) return FloatArray(0)
        if (totalFrames <= MAX_SINGLE_FRAMES) return decodeRange(startFrame, endFrame)

        val chunks = ArrayList<FloatArray>()
        var totalSamples = 0
        var emitFrame = startFrame
        var prevTail: FloatArray? = null

        while (emitFrame < endFrame) {
            val isFirst = emitFrame == startFrame
            val winStart = if (isFirst) startFrame else maxOf(startFrame, emitFrame - LEFT_CONTEXT_FRAMES)
            val remaining = endFrame - emitFrame
            val isLast = remaining <= STEP_FRAMES + 8
            val nextEmit = if (isLast) endFrame else emitFrame + STEP_FRAMES
            val winEnd = if (isLast) endFrame else minOf(endFrame, nextEmit + RIGHT_CONTEXT_FRAMES)

            val winAudio = decodeRange(winStart, winEnd)
            val expectedMin = (nextEmit - winStart) * SAMPLES_PER_FRAME
            if (winAudio.size < expectedMin) {
                return decodeRange(startFrame, endFrame)
            }
            val localStart = (emitFrame - winStart) * SAMPLES_PER_FRAME
            val localEnd = if (isLast) winAudio.size else (nextEmit - winStart) * SAMPLES_PER_FRAME
            val segLen = localEnd - localStart
            if (segLen <= 0) return decodeRange(startFrame, endFrame)

            val segment = winAudio.copyOfRange(localStart, localEnd)
            val tail = prevTail
            if (tail != null) {
                val overlap = minOf(CROSSFADE_SAMPLES, tail.size, segment.size)
                for (i in 0 until overlap) {
                    val mix = cosineFade(i, overlap)
                    segment[i] = tail[i] * (1f - mix) + segment[i] * mix
                }
            }
            chunks.add(segment)
            totalSamples += segment.size
            prevTail = if (!isLast && localEnd < winAudio.size) {
                val tailLen = minOf(CROSSFADE_SAMPLES, winAudio.size - localEnd)
                winAudio.copyOfRange(localEnd, localEnd + tailLen)
            } else null
            emitFrame = nextEmit
        }

        val combined = FloatArray(totalSamples)
        var offset = 0
        for (c in chunks) {
            c.copyInto(combined, offset)
            offset += c.size
        }
        return combined
    }
}
