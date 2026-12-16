package com.aistudio.mediatool.core.spatial.environment

import android.content.Context
import android.net.Uri
import com.aistudio.mediatool.core.SpatialStorageBudget
import com.aistudio.mediatool.core.media.OwnedFfmpeg
import com.arthenica.ffmpegkit.ReturnCode
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal class RoomQueuePcm(private val directory: File) {
    val file = File(directory, "queue-stereo.f32")
    private val ready = CompletableDeferred<Unit>()
    @Volatile var available = 0L
        private set
    @Volatile var complete = false
        private set
    @Volatile var durationFrames = 0L
        private set

    internal fun publish(bytes: Long, finished: Boolean, estimate: Long = 0L) {
        val frames = bytes / 8L
        require(frames >= available && (!finished || frames > 0L && bytes % 8L == 0L))
        durationFrames = if (finished) frames else maxOf(estimate, frames + 48000L)
        available = frames
        complete = finished
        if (!ready.isCompleted && (finished || frames >= 96000L)) ready.complete(Unit)
    }

    val prepared get() = ready.isCompleted && !ready.isCancelled

    fun canRead(frame: Long, count: Int) = complete || frame + count <= available

    suspend fun start(
        scope: CoroutineScope,
        context: Context,
        uri: Uri,
        onComplete: () -> Unit,
        onError: (String) -> Unit,
    ) {
        val direct = uri.path?.takeIf { uri.scheme == "file" && it.startsWith('/') &&
            it.none { c -> c == '"' || c == '\\' || c == '\'' || c.isISOControl() } }?.let { File(it) }?.takeIf { it.isFile }
        val source = direct ?: File(directory, "queue-input.tmp").also { temp ->
            SpatialStorageBudget.requireFree(directory, SpatialStorageBudget.uriBytes(context, uri) ?: 0L)
            context.contentResolver.openInputStream(uri)?.use { SpatialStorageBudget.copyChecked(it, temp) }
                ?: throw RoomSourceUnavailable("Không mở được bài nhạc.")
        }
        val duration = SpatialStorageBudget.durationMs(source) ?: 0L
        SpatialStorageBudget.requireFree(directory, SpatialStorageBudget.pcmBytes(duration, 2), "giải mã PCM")
        val worker = scope.launch {
            try {
                decode(source, duration * 48L)
                onComplete()
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                val failure = RoomSourceUnavailable("Không giải mã được bài cho Phòng ảo.", error)
                if (!ready.completeExceptionally(failure)) onError(failure.message.orEmpty())
            } catch (error: LinkageError) {
                val failure = RoomSourceUnavailable("Không tải được bộ giải mã âm thanh.", error)
                if (!ready.completeExceptionally(failure)) onError(failure.message.orEmpty())
            } finally {
                if (direct == null) source.delete()
            }
        }
        worker.invokeOnCompletion { cause -> if (cause != null) ready.completeExceptionally(cause) }
        ready.await()
    }

    private suspend fun decode(source: File, estimate: Long) = coroutineScope {
        val task = async {
            val command = "-y -i \"${source.absolutePath}\" -map 0:a:0 -vn -ac 2 -ar 48000 -f f32le \"${file.absolutePath}\""
            check(ReturnCode.isSuccess(OwnedFfmpeg.execute(command).returnCode))
        }
        var lastGrowth = System.nanoTime()
        var nextCheck = 8L * 1024 * 1024
        while (!task.isCompleted) {
            delay(40L)
            val size = file.length()
            if (size / 8L > available) lastGrowth = System.nanoTime()
            check(System.nanoTime() - lastGrowth < 22_000_000_000L)
            if (size >= nextCheck) {
                SpatialStorageBudget.requireFree(directory)
                nextCheck = size + 8L * 1024 * 1024
            }
            publish(size, false, estimate)
        }
        task.await()
        publish(file.length(), true)
    }
}

internal enum class RoomChannel { MONO, LEFT, RIGHT, MIX }

internal class BufferedPcmReader(
    private val raf: RandomAccessFile,
    private val channel: RoomChannel = RoomChannel.MONO,
) : java.io.Closeable {
    private val stride = if (channel == RoomChannel.MONO) 4 else 8
    private val buffer = ByteArray(65536)
    private val data = ByteBuffer.wrap(buffer).order(ByteOrder.LITTLE_ENDIAN).apply { limit(0) }

    fun seekFrame(frame: Long) {
        data.clear()
        data.limit(0)
        raf.seek(frame * stride)
    }

    fun readFrames(dst: FloatArray, dstOffset: Int, maxFrames: Int): Int {
        var read = 0
        while (read < maxFrames) {
            if (data.remaining() < stride) {
                data.compact()
                val n = raf.read(buffer, data.position(), data.remaining())
                if (n > 0) data.position(data.position() + n)
                data.flip()
                if (n <= 0) break
                continue
            }
            val left = data.float
            dst[dstOffset + read++] = if (channel == RoomChannel.MONO) left else {
                val right = data.float
                when (channel) {
                    RoomChannel.LEFT -> left
                    RoomChannel.RIGHT -> right
                    else -> (left + right) * 0.5f
                }
            }
        }
        return read
    }

    override fun close() = raf.close()
}
