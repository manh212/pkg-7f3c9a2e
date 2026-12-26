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

  fun hasContent(): Boolean = parts.any { it.size > 0L }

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

  /**
   * Fast raw-byte scan for legacy preference lines containing "(String)" so Pass 1 does not
   * allocate hundreds of thousands of UTF-8 String objects across a 50 MB log file.
   */
  private fun scanLegacyPrefs(limit: Int, mask: DiagnosticCredentials.ExportMask) {
    var skip = (parts.sumOf { it.size } - limit).coerceAtLeast(0L)
    val buf = ByteArray(65536)
    val lineBuf = java.io.ByteArrayOutputStream(512)
    val needle = "(String)".toByteArray(Charsets.US_ASCII)
    fun processLine(bytes: ByteArray, off: Int, len: Int) {
      if (len < needle.size + 3) return
      val maxStart = off + len - needle.size
      var found = false
      var i = off
      while (i <= maxStart) {
        if (bytes[i] == needle[0]) {
          var ok = true
          for (j in 1 until needle.size) {
            if (bytes[i + j] != needle[j]) { ok = false; break }
          }
          if (ok) { found = true; break }
        }
        i++
      }
      if (found) {
        mask.remember(String(bytes, off, len, Charsets.UTF_8))
      }
    }
    for ((input, size) in parts) {
      if (skip >= size) {
        skip -= size
        continue
      }
      val start = (skip - 1).coerceAtLeast(0L)
      input.channel.position(start)
      var remaining = size - start
      var dropFirstLine = skip > 0
      lineBuf.reset()
      while (remaining > 0) {
        val toRead = minOf(remaining, buf.size.toLong()).toInt()
        val n = input.read(buf, 0, toRead)
        if (n <= 0) break
        remaining -= n
        var segStart = 0
        for (idx in 0 until n) {
          if (buf[idx] == 10.toByte()) {
            if (dropFirstLine) {
              dropFirstLine = false
              lineBuf.reset()
            } else if (lineBuf.size() == 0) {
              processLine(buf, segStart, idx - segStart)
            } else {
              lineBuf.write(buf, segStart, idx - segStart)
              val arr = lineBuf.toByteArray()
              processLine(arr, 0, arr.size)
              lineBuf.reset()
            }
            segStart = idx + 1
          }
        }
        if (segStart < n && !dropFirstLine) {
          if (lineBuf.size() + (n - segStart) <= 8192) {
            lineBuf.write(buf, segStart, n - segStart)
          }
        }
      }
      if (!dropFirstLine && lineBuf.size() > 0) {
        val arr = lineBuf.toByteArray()
        processLine(arr, 0, arr.size)
        lineBuf.reset()
      }
      skip = 0L
    }
  }

  fun write(destination: OutputStream, limit: Int, header: String, system: String?) {
    val mask = DiagnosticCredentials.ExportMask()
    header.lineSequence().forEach(mask::remember)
    system?.lineSequence()?.forEach(mask::remember)
    scanLegacyPrefs(limit, mask)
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
