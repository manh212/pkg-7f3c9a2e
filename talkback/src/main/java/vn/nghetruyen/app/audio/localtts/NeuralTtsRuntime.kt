package vn.nghetruyen.app.audio.localtts

import ai.onnxruntime.OnnxJavaType
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import kotlinx.coroutines.ensureActive
import org.json.JSONArray
import org.json.JSONObject
import java.io.Closeable
import java.io.File
import java.io.DataInputStream
import java.io.FileInputStream
import java.nio.channels.FileChannel
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.IntBuffer
import java.nio.LongBuffer
import java.text.Normalizer
import java.util.Random
import java.util.zip.ZipFile
import kotlin.coroutines.coroutineContext
import kotlin.math.exp
import kotlin.math.roundToInt

internal abstract class NeuralTtsRuntime(
    protected val directory: File,
    protected val runtimeProfile: LocalTtsRuntimeProfile,
) : Closeable {
    protected val environment by lazy { OrtEnvironment.getEnvironment() }
    private val sessions = mutableListOf<OrtSession>()
    private val sessionLabels = java.util.IdentityHashMap<OrtSession, String>()
    internal var metrics: NeuralTtsMetrics? = null
    private val mobileMemory = true &&
        VieNeuRuntimeCapabilities.family(runtimeProfile) != VieNeuRuntimeCapabilities.Family.OTHER
    protected open val releaseTransientArena: Boolean get() = mobileMemory
    protected open val shareTransientAllocator: Boolean get() = mobileMemory
    protected fun floatView(tensor: OnnxTensor): FloatBuffer =
        if (mobileMemory) OnnxFloatTensorViews.read(tensor) else tensor.floatBuffer
    private var arenaShrinkOptions: OrtSession.RunOptions? = null
    private val arenaTrimmedOnce = java.util.IdentityHashMap<OrtSession, Boolean>()
    protected val random = Random()
    abstract val sampleRate: Int
    abstract suspend fun synthesize(text: String, voice: String): FloatArray
    open fun prepareText(text: String): String = text
    open suspend fun prepareVoice(voice: String) { }

    protected fun session(path: String): OrtSession = createSession(path) { options ->
        environment.createSession(File(directory, path).absolutePath, options).also { sessionLabels[it] = File(path).nameWithoutExtension }
    }
    protected fun session(bytes: ByteArray): OrtSession = createSession("projection") { options -> environment.createSession(bytes, options).also { sessionLabels[it] = "projection" } }
    private fun createSession(stage: String, create: (OrtSession.SessionOptions) -> OrtSession): OrtSession = OrtSession.SessionOptions().use { options ->
        val configuration = TurboSessionPolicy.resolve(runtimeProfile, stage)
        val threads = configuration.threads.coerceIn(1, LocalTtsRuntimeProfiles.maxThreads())
        options.setInterOpNumThreads(1)
        options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
        options.addConfigEntry("session.intra_op.allow_spinning", if (configuration.spinDurationUs > 0) "1" else "0")
        if (configuration.spinDurationUs > 0) {
            options.addConfigEntry("session.intra_op.spin_duration_us", configuration.spinDurationUs.toString())

            options.addConfigEntry("session.force_spinning_stop", "1")
        }
        options.setMemoryPatternOptimization(false)
        if (shareTransientAllocator) options.addConfigEntry("session.use_env_allocators", "1")
        when (configuration.backend) {
            LocalTtsRuntimeBackend.XNNPACK -> {

                val codecThreads = if (true &&
                    VieNeuRuntimeCapabilities.family(runtimeProfile) == VieNeuRuntimeCapabilities.Family.TURBO &&
                    VieNeuRuntimeCapabilities.stage(runtimeProfile, stage) == VieNeuRuntimeCapabilities.Stage.CODEC) minOf(threads, 2) else 1
                options.setIntraOpNumThreads(codecThreads)
                options.addXnnpack(mapOf("intra_op_num_threads" to threads.toString()))
            }
            LocalTtsRuntimeBackend.CPU -> options.setIntraOpNumThreads(threads)
            LocalTtsRuntimeBackend.HYBRID_CPU_XNNPACK -> error("Hybrid stage must resolve to CPU or XNNPACK")
            LocalTtsRuntimeBackend.CPU_R2_STAGED, LocalTtsRuntimeBackend.CPU_R2_ECO, LocalTtsRuntimeBackend.CPU_R2_ECO_SERIAL -> error("Staged CPU must resolve to its stage configuration")
        }
        create(options).also { sessions += it }
    }

    protected fun floats(data: FloatArray, vararg shape: Long) = OnnxTensor.createTensor(environment, FloatBuffer.wrap(data), shape)
    protected fun floats(data: FloatBuffer, vararg shape: Long) = OnnxTensor.createTensor(environment, data, shape)
    protected fun longs(data: LongArray, vararg shape: Long) = OnnxTensor.createTensor(environment, LongBuffer.wrap(data), shape)
    protected fun ints(data: IntArray, vararg shape: Long) = OnnxTensor.createTensor(environment, IntBuffer.wrap(data), shape)
    protected fun bools(data: BooleanArray, vararg shape: Long) = OnnxTensor.createTensor(
        environment, ByteBuffer.wrap(ByteArray(data.size) { if (data[it]) 1 else 0 }), shape, OnnxJavaType.BOOL,
    )
    protected fun outputFloats(value: OnnxTensor): FloatArray {
        val buffer = floatView(value)
        return FloatArray(buffer.remaining()).also { buffer.get(it) }
    }
    protected fun outputLongs(value: OnnxTensor): LongArray {
        val buffer = value.longBuffer
        return LongArray(buffer.remaining()).also { buffer.get(it) }
    }
    protected fun outputInts(value: OnnxTensor): IntArray {
        val buffer = value.intBuffer
        return IntArray(buffer.remaining()).also { buffer.get(it) }
    }
    protected fun <T> measure(name: String, block: () -> T): T {
        val collector = metrics
        return if (collector == null) block() else collector.measure(name, block)
    }
    protected fun infer(session: OrtSession, feeds: Map<String, OnnxTensor>, stageOverride: String? = null): OrtSession.Result {
        val label = stageOverride ?: sessionLabels[session] ?: "unknown"
        return measure("onnx_$label") {

            val trimFirstUse = releaseTransientArena && !arenaTrimmedOnce.containsKey(session) &&
                VieNeuRuntimeCapabilities.trimsFirstRun(runtimeProfile, label)
            if (releaseTransientArena && (trimFirstUse || VieNeuRuntimeCapabilities.trimsEveryRun(runtimeProfile, label))) {
                val options = arenaShrinkOptions ?: OrtSession.RunOptions().also {
                    it.addRunConfigEntry("memory.enable_memory_arena_shrinkage", "cpu:0")
                    arenaShrinkOptions = it
                }
                session.run(feeds, options).also { arenaTrimmedOnce[session] = true }
            } else session.run(feeds)
        }
    }

    protected fun infer(session: OrtSession, feeds: Map<String, OnnxTensor>,
        pinnedOutputs: Map<String, OnnxTensor>): OrtSession.Result =
        if (pinnedOutputs.isEmpty()) infer(session, feeds) else
            measure("onnx_${sessionLabels[session] ?: "unknown"}") {
                session.run(feeds, session.outputNames - pinnedOutputs.keys, pinnedOutputs)
            }
    protected fun run(session: OrtSession, feeds: Map<String, OnnxTensor>, block: (OrtSession.Result) -> FloatArray): FloatArray =
        try { infer(session, feeds).use(block) } finally { feeds.values.toSet().forEach { it.close() } }

    override fun close() {
        sessions.asReversed().forEach { runCatching { it.close() } }; sessions.clear()
        arenaShrinkOptions?.close(); arenaShrinkOptions = null
        arenaTrimmedOnce.clear()
    }
    protected fun JSONArray.flatFloats(): FloatArray {
        fun count(array: JSONArray): Int {
            var size = 0
            for (i in 0 until array.length()) {
                val value = array.get(i)
                size += if (value is JSONArray) count(value) else 1
            }
            return size
        }
        val values = FloatArray(count(this))
        var offset = 0
        fun append(array: JSONArray) {
            for (i in 0 until array.length()) {
                val value = array.get(i)
                if (value is JSONArray) append(value) else values[offset++] = (value as Number).toFloat()
            }
        }
        append(this)
        return values
    }
    protected fun numpyFloats(bytes: ByteArray): FloatArray {
        require(bytes.size > 10 && bytes.copyOfRange(1, 6).toString(Charsets.US_ASCII) == "NUMPY") { "Dữ liệu giọng không hợp lệ." }
        val version = bytes[6].toInt()
        val prefix = if (version == 1) 10 else 12
        val headerLength = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).let {
            if (version == 1) it.getShort(8).toInt() and 0xffff else it.getInt(8)
        }
        val header = bytes.copyOfRange(prefix, prefix + headerLength).toString(Charsets.US_ASCII)
        require("f4" in header && "True" !in header) { "Định dạng giọng không được hỗ trợ." }
        val buffer = ByteBuffer.wrap(bytes, prefix + headerLength, bytes.size - prefix - headerLength).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
        return FloatArray(buffer.remaining()).also { buffer.get(it) }
    }

    protected fun numpyFloatBuffer(file: File): FloatBuffer = FileInputStream(file).use { input ->
        val stream = DataInputStream(input)
        val prefix = ByteArray(8).also(stream::readFully)
        require(prefix.copyOfRange(1, 6).toString(Charsets.US_ASCII) == "NUMPY") { "Dữ liệu giọng không hợp lệ." }
        val lengthBytes = ByteArray(if (prefix[6].toInt() == 1) 2 else 4).also(stream::readFully)
        val length = ByteBuffer.wrap(lengthBytes).order(ByteOrder.LITTLE_ENDIAN).let {
            if (lengthBytes.size == 2) it.short.toInt() and 0xffff else it.int
        }
        val header = ByteArray(length).also(stream::readFully).toString(Charsets.US_ASCII)
        require("f4" in header && "True" !in header) { "Định dạng giọng không được hỗ trợ." }
        val offset = (prefix.size + lengthBytes.size + length).toLong()
        val dataBytes = file.length() - offset
        require(dataBytes in 0..Int.MAX_VALUE.toLong() && dataBytes % 4 == 0L) { "Kích thước bảng trọng số không hợp lệ." }
        input.channel.map(FileChannel.MapMode.READ_ONLY, offset, dataBytes)
            .order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
    }
}

