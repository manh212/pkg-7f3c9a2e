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

internal class XnnpackSetupFailure(val stage: String, cause: Throwable) : Exception(cause)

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
        options.setInterOpNumThreads(1)
        options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
        options.addConfigEntry("session.intra_op.allow_spinning", if (configuration.spinDurationUs > 0) "1" else "0")
        if (configuration.spinDurationUs > 0) {
            options.addConfigEntry("session.intra_op.spin_duration_us", configuration.spinDurationUs.toString())

            options.addConfigEntry("session.force_spinning_stop", "1")
        }
        options.setMemoryPatternOptimization(false)
        if (shareTransientAllocator) options.addConfigEntry("session.use_env_allocators", "1")
        options.setIntraOpNumThreads(configuration.ortThreads)
        if (configuration.xnnpackThreads > 0) {
            try {
                options.addXnnpack(mapOf("intra_op_num_threads" to configuration.xnnpackThreads.toString()))
            } catch (error: RuntimeException) {
                throw XnnpackSetupFailure(stage, error)
            } catch (error: LinkageError) {
                throw XnnpackSetupFailure(stage, error)
            }
        }
        try {
            create(options).also { sessions += it }
        } catch (error: ai.onnxruntime.OrtException) {
            if (configuration.xnnpackThreads == 0) throw error
            throw XnnpackSetupFailure(stage, error)
        }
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
        val isF4 = "f4" in header
        val isF2 = !isF4 && "f2" in header
        require((isF4 || isF2) && "True" !in header) { "Định dạng giọng không được hỗ trợ." }
        val dataOffset = prefix + headerLength
        val dataLen = bytes.size - dataOffset
        if (isF2) {
            require(dataLen % 2 == 0) { "Kích thước bảng trọng số không hợp lệ." }
            val count = dataLen / 2
            val out = FloatArray(count)
            var idx = dataOffset
            for (i in 0 until count) {
                val lo = bytes[idx].toInt() and 0xff
                val hi = bytes[idx + 1].toInt() and 0xff
                out[i] = halfToFloat((hi shl 8) or lo)
                idx += 2
            }
            return out
        }
        val buffer = ByteBuffer.wrap(bytes, dataOffset, dataLen).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
        return FloatArray(buffer.remaining()).also { buffer.get(it) }
    }

    protected fun numpyByteBuffer(file: File): ByteBuffer = FileInputStream(file).use { input ->
        val stream = DataInputStream(input)
        val prefix = ByteArray(8).also(stream::readFully)
        require(prefix.copyOfRange(1, 6).toString(Charsets.US_ASCII) == "NUMPY") { "Dữ liệu giọng không hợp lệ." }
        val lengthBytes = ByteArray(if (prefix[6].toInt() == 1) 2 else 4).also(stream::readFully)
        val length = ByteBuffer.wrap(lengthBytes).order(ByteOrder.LITTLE_ENDIAN).let {
            if (lengthBytes.size == 2) it.short.toInt() and 0xffff else it.int
        }
        val header = ByteArray(length).also(stream::readFully).toString(Charsets.US_ASCII)
        val isF4 = "f4" in header
        val isF2 = !isF4 && "f2" in header
        require((isF4 || isF2) && "True" !in header) { "Định dạng giọng không được hỗ trợ." }
        val offset = (prefix.size + lengthBytes.size + length).toLong()
        val dataBytes = file.length() - offset
        if (isF2) {
            require(dataBytes in 0..(Int.MAX_VALUE.toLong() / 2) && dataBytes % 2 == 0L) { "Kích thước bảng trọng số không hợp lệ." }
            val f32Bytes = dataBytes * 2L
            val sidecar = File(file.parentFile, "${file.name}.f32")
            if (!sidecar.isFile || sidecar.length() != f32Bytes) {
                val tmp = File.createTempFile(file.name, ".f32.tmp", file.parentFile)
                try {
                    val inBuf = ByteArray(64 * 1024)
                    val outBuf = ByteArray(128 * 1024)
                    val outBb = ByteBuffer.wrap(outBuf).order(ByteOrder.LITTLE_ENDIAN)
                    tmp.outputStream().buffered(64 * 1024).use { out ->
                        var rem = dataBytes
                        while (rem > 0) {
                            val toRead = minOf(rem, inBuf.size.toLong()).toInt() and -2
                            var got = 0
                            while (got < toRead) {
                                val r = input.read(inBuf, got, toRead - got)
                                if (r < 0) break
                                got += r
                            }
                            require(got == toRead) { "Dữ liệu giọng bị thiếu." }
                            outBb.clear()
                            var p = 0
                            while (p < got) {
                                val bits = (inBuf[p].toInt() and 0xff) or ((inBuf[p + 1].toInt() and 0xff) shl 8)
                                outBb.putFloat(halfToFloat(bits))
                                p += 2
                            }
                            out.write(outBuf, 0, got * 2)
                            rem -= got
                        }
                    }
                    if (tmp.length() != f32Bytes || !tmp.renameTo(sidecar)) {
                        throw java.io.IOException("Không lưu được bảng trọng số FP32.")
                    }
                } finally {
                    tmp.delete()
                }
            }
            return FileInputStream(sidecar).use { f32In ->
                f32In.channel.map(FileChannel.MapMode.READ_ONLY, 0L, f32Bytes).order(ByteOrder.LITTLE_ENDIAN)
            }
        }
        require(dataBytes in 0..Int.MAX_VALUE.toLong() && dataBytes % 4 == 0L) { "Kích thước bảng trọng số không hợp lệ." }
        input.channel.map(FileChannel.MapMode.READ_ONLY, offset, dataBytes)
            .order(ByteOrder.LITTLE_ENDIAN)
    }

    internal companion object {
        internal fun halfToFloat(bits: Int): Float {
            val sign = (bits and 0x8000) shl 16
            val exp = (bits ushr 10) and 0x1f
            val mant = bits and 0x03ff
            val outBits = when (exp) {
                0 -> if (mant == 0) {
                    sign
                } else {
                    var m = mant
                    var e = 127 - 14
                    while ((m and 0x0400) == 0) {
                        m = m shl 1
                        e--
                    }
                    sign or (e shl 23) or ((m and 0x03ff) shl 13)
                }
                31 -> sign or 0x7f800000 or (mant shl 13)
                else -> sign or ((exp + 112) shl 23) or (mant shl 13)
            }
            return java.lang.Float.intBitsToFloat(outBits)
        }
    }

    protected fun numpyFloatBuffer(file: File): FloatBuffer = numpyByteBuffer(file).asFloatBuffer()
}

