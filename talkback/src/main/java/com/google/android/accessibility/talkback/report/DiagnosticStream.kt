package com.google.android.accessibility.talkback.report

import com.google.android.libraries.accessibility.utils.log.DiagnosticCredentials
import java.io.Closeable
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

internal class DiagnosticStream(files: List<File>) : Closeable {
  private data class Part(val input: FileInputStream, val size: Long)
  private val parts = mutableListOf<Part>()

  init {
    try {
      for (file in files) {
        if (!file.isFile) continue
        val input = FileInputStream(file)
        parts += Part(input, input.channel.size())
      }
    } catch (e: IOException) {
      close()
      throw e
    }
  }

  override fun close() {
    parts.forEach { it.input.close() }
  }

  private fun lines(limit: Int, accept: (String) -> Unit) {
    var skip = (parts.sumOf { it.size } - limit).coerceAtLeast(0L)
    for ((input, size) in parts) {
      if (skip >= size) {
        skip -= size
        continue
      }
      val start = (skip - 1).coerceAtLeast(0L)
      input.channel.position(start)
      val bounded = object : InputStream() {
        var remaining = size - start
        override fun read(): Int {
          if (remaining <= 0) return -1
          remaining--
          return input.read()
        }
        override fun read(b: ByteArray, off: Int, len: Int): Int {
          if (remaining <= 0) return -1
          val n = input.read(b, off, minOf(remaining, len.toLong()).toInt())
          if (n > 0) remaining -= n
          return n
        }
      }
      bounded.reader(Charsets.UTF_8).buffered(65536).use { reader ->
        if (skip > 0) reader.readLine()
        while (true) accept(reader.readLine() ?: break)
      }
      skip = 0L
    }
  }

  fun copyTail(limit: Int): String? {
    if (parts.isEmpty()) return null
    return buildString { lines(limit) { appendLine(it) } }
  }

  fun write(destination: OutputStream, limit: Int, header: String, system: String?) {
    val mask = DiagnosticCredentials.ExportMask()
    header.lineSequence().forEach(mask::remember)
    system?.lineSequence()?.forEach(mask::remember)
    lines(limit, mask::remember)
    val output = destination.buffered(65536)
    fun sanitized(value: String) = value.lineSequence().joinToString("\n", transform = mask::line)
    val prefix = sanitized(header).toByteArray()
    val suffix = if (system.isNullOrEmpty()) ByteArray(0) else
      ("\n== System & native logcat (process) ==\n" + sanitized(system)).toByteArray()
    var remaining = limit - prefix.size - suffix.size
    if (remaining < 0) throw IOException("Diagnostic sections exceed output limit")
    output.write(prefix)
    lines(remaining) { line ->
      val safe = mask.line(line)
      val bytes = if (safe.length > line.length) safe.replace(DiagnosticCredentials.MASK, "*").toByteArray()
        else safe.toByteArray()
      if (bytes.size < remaining) {
        output.write(bytes)
        output.write(10)
        remaining -= bytes.size + 1
      }
    }
    output.write(suffix)
    output.flush()
  }
}
