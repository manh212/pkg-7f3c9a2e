package com.aistudio.mediatool.ui.screens

import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.Locale
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * Music ≤1.2.4 stored four interleaved float32-LE stereo PCM streams at 48 kHz.
 * Preserve the source files and all samples. Only wrap temporary copies in RIFF
 * headers so the original MediaTool loadStems decoder can open them normally.
 */
internal class LegacyStemSet private constructor(
    val source: String,
    private val files: List<File>,
    val bytesPerTrack: Long,
) {
    companion object {
        private val names = listOf("vocals", "drums", "bass", "other")

        fun find(filesDir: File, source: String): LegacyStemSet? {
            val key = when {
                source.startsWith("content://") -> source
                else -> {
                    val song = File(source)
                    if (!song.isAbsolute || !song.isFile || !song.canRead()) return null
                    "${song.absolutePath}|${song.length()}|${song.lastModified()}"
                }
            }
            val id = MessageDigest.getInstance("SHA-1").digest(key.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(Locale.US, it.toInt() and 255) }
            val dir = File(filesDir, "meridian_music_stems/$id")
            if (!File(dir, ".ready").isFile) return null
            val files = names.map { File(dir, "$it.pcm") }
            val size = files.first().length()
            if (size !in 8L..(0xffffffffL - 36L) || size % 8L != 0L) return null
            if (files.any { !it.isFile || !it.canRead() || it.length() != size }) return null
            return LegacyStemSet(source, files, size)
        }
    }

    suspend fun wrapCopies(work: File): List<File> {
        check(work.mkdir()) { "Không tạo được thư mục nghe tạm." }
        val ctx = currentCoroutineContext()
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray())
            putInt((bytesPerTrack + 36).toInt())
            put("WAVEfmt ".toByteArray())
            putInt(16)
            putShort(3) // WAVE_FORMAT_IEEE_FLOAT
            putShort(2)
            putInt(48_000)
            putInt(48_000 * 8)
            putShort(8)
            putShort(32)
            put("data".toByteArray())
            putInt(bytesPerTrack.toInt())
        }.array()
        val buffer = ByteArray(128 * 1024)
        return files.mapIndexed { index, input ->
            ctx.ensureActive()
            val output = File(work, "${names[index]}.wav")
            output.outputStream().use { dst ->
                dst.write(header)
                input.inputStream().use { src ->
                    var remaining = bytesPerTrack
                    while (remaining > 0) {
                        ctx.ensureActive()
                        val count = src.read(buffer, 0, minOf(remaining, buffer.size.toLong()).toInt())
                        if (count <= 0) throw IOException("Bản tách không còn đủ dữ liệu.")
                        dst.write(buffer, 0, count)
                        remaining -= count
                    }
                    if (src.read() != -1) throw IOException("Bản tách đã thay đổi.")
                }
            }
            output
        }
    }
}
