package com.google.android.accessibility.utils.output

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

internal object SpeechFlac {
  private const val BLOCK = 1024
  private const val MAGIC = 0x664c6143
  private val crc16 = IntArray(256) { byte ->
    var value = byte shl 8
    repeat(8) { value = ((value shl 1) xor if (value and 32768 != 0) 0x8005 else 0) and 65535 }
    value
  }

  private fun checksum(data: ByteArray, from: Int, end: Int, header: Boolean): Int {
    var value = 0
    for (i in from until end) {
      val byte = data[i].toInt() and 255
      if (header) {
        value = value xor byte
        repeat(8) { value = ((value shl 1) xor if (value and 128 != 0) 7 else 0) and 255 }
      } else value = ((value shl 8) and 65535) xor crc16[(value ushr 8) xor byte]
    }
    return value
  }

  private class Bits : ByteArrayOutputStream(4608) {
    var bits = 0
    var pending = 0

    fun put(value: Int, width: Int) {
      pending = (pending shl width) or (value and ((1 shl width) - 1))
      bits += width
      while (bits >= 8) {
        bits -= 8
        write(pending ushr bits)
      }
    }

    fun rice(value: Int, shift: Int) {
      var zeros = value ushr shift
      while (zeros >= 16) {
        put(0, 16)
        zeros -= 16
      }
      put(0, zeros)
      put(1, 1)
      put(value, shift)
    }

    fun crc(header: Boolean) = checksum(buf, 0, count, header)
  }

  private class Input(val data: ByteArray) {
    var bit = 42 * 8
    fun get(width: Int): Int {
      var n = width
      var value = 0
      while (n > 0) {
        val available = 8 - (bit and 7)
        val take = minOf(n, available)
        val section = data[bit ushr 3].toInt() ushr (available - take)
        value = (value shl take) or (section and ((1 shl take) - 1))
        bit += take
        n -= take
      }
      return value
    }

    fun rice(shift: Int): Int {
      var q = 0
      while (get(1) == 0) {
        q++
        require(q <= (1048575 ushr shift))
      }
      val folded = (q shl shift) or get(shift)
      return (folded ushr 1) xor -(folded and 1)
    }
  }

  private fun prediction(a: IntArray, i: Int, order: Int): Int = when (order) {
    0 -> 0
    1 -> a[i - 1]
    2 -> 2 * a[i - 1] - a[i - 2]
    3 -> 3 * (a[i - 1] - a[i - 2]) + a[i - 3]
    else -> 4 * (a[i - 1] + a[i - 3]) - 6 * a[i - 2] - a[i - 4]
  }

  private fun fold(sample: Int) = (sample shl 1) xor (sample shr 31)

  private fun channel(out: Bits, a: IntArray, n: Int) {
    if ((1 until n).all { a[it] == a[0] }) {
      out.put(0, 8)
      out.put(a[0], 16)
      return
    }
    var order = -1
    var shift = 0
    var best = n * 16
    for (p in 0..minOf(4, n - 1)) {
      var sum = 0L
      for (i in p until n) sum += fold(a[i] - prediction(a, i, p))
      val k = (31 - Integer.numberOfLeadingZeros((sum / (n - p)).toInt())).coerceIn(0, 14)
      var cost = 10 + 16 * p + (n - p) * (k + 1)
      for (i in p until n) {
        cost += fold(a[i] - prediction(a, i, p)) ushr k
        if (cost >= best) break
      }
      if (cost < best) {
        best = cost
        order = p
        shift = k
      }
    }
    if (order < 0) {
      out.put(2, 8)
      for (i in 0 until n) out.put(a[i], 16)
      return
    }
    out.put(16 + order * 2, 8)
    for (i in 0 until order) out.put(a[i], 16)
    out.put(shift, 10)
    for (i in order until n) out.rice(fold(a[i] - prediction(a, i, order)), shift)
  }

  fun encode(pcm: ByteArray, rate: Int, channels: Int): ByteArray {
    require(channels in 1..2 && rate in 8000..192000 && pcm.size % (channels * 2) == 0)
    val count = pcm.size / (channels * 2)
    require(count in 1..1_000_000)
    val samples = ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
    val result = ByteArrayOutputStream()
    val out = DataOutputStream(result)
    out.writeInt(MAGIC)
    out.writeInt(0x80000022.toInt())
    out.writeShort(BLOCK)
    out.writeShort(BLOCK)
    out.write(ByteArray(6))
    out.writeLong((rate.toLong() shl 44) or ((channels - 1L) shl 41) or (15L shl 36) or count.toLong())
    out.write(ByteArray(16))
    val a = IntArray(BLOCK)
    val frame = Bits()
    for (offset in 0 until count step BLOCK) {
      val n = minOf(BLOCK, count - offset)
      val index = offset / BLOCK
      frame.reset()
      frame.put(0xfff8, 16)
      frame.put(0x70, 8)
      frame.put((channels - 1) * 16 + 8, 8)
      if (index < 128) frame.put(index, 8) else {
        frame.put(192 or (index ushr 6), 8)
        frame.put(128 or (index and 63), 8)
      }
      frame.put(n - 1, 16)
      frame.put(frame.crc(true), 8)
      for (ch in 0 until channels) {
        for (i in 0 until n) a[i] = samples[(offset + i) * channels + ch].toInt()
        channel(frame, a, n)
      }
      frame.put(0, (8 - frame.bits) and 7)
      frame.put(frame.crc(false), 16)
      frame.writeTo(result)
    }
    return result.toByteArray()
  }

  fun decode(data: ByteArray, rate: Int, channels: Int, size: Int): ByteArray {
    require(channels in 1..2 && size in 2..2_000_000 && size % (channels * 2) == 0)
    val header = ByteBuffer.wrap(data)
    require(header.int == MAGIC && header.int == 0x80000022.toInt())
    require(header.short.toInt() == BLOCK && header.short.toInt() == BLOCK)
    val info = header.getLong(18)
    val count = size / (channels * 2)
    require(info == ((rate.toLong() shl 44) or ((channels - 1L) shl 41) or (15L shl 36) or count.toLong()))
    val input = Input(data)
    val pcm = ByteArray(size)
    val samples = ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
    val a = IntArray(BLOCK)
    for (offset in 0 until count step BLOCK) {
      val start = input.bit / 8
      require(input.get(16) == 0xfff8 && input.get(8) == 0x70 && input.get(8) == (channels - 1) * 16 + 8)
      val index = offset / BLOCK
      if (index < 128) require(input.get(8) == index) else {
        require(input.get(8) == (192 or (index ushr 6)) && input.get(8) == (128 or (index and 63)))
      }
      val n = input.get(16) + 1
      require(n == minOf(BLOCK, count - offset))
      require(checksum(data, start, input.bit / 8, true) == input.get(8))
      for (ch in 0 until channels) {
        when (val type = input.get(8)) {
          0 -> a.fill(input.get(16).toShort().toInt(), 0, n)
          2 -> for (i in 0 until n) a[i] = input.get(16).toShort().toInt()
          16, 18, 20, 22, 24 -> {
            val order = (type - 16) / 2
            require(order < n)
            for (i in 0 until order) a[i] = input.get(16).toShort().toInt()
            val shift = input.get(10)
            require(shift <= 14)
            for (i in order until n) {
              a[i] = prediction(a, i, order) + input.rice(shift)
              require(a[i] in -32768..32767)
            }
          }
          else -> error("Unsupported speech subframe")
        }
        for (i in 0 until n) samples.put((offset + i) * channels + ch, a[i].toShort())
      }
      input.bit = (input.bit + 7) and -8
      require(checksum(data, start, input.bit / 8, false) == input.get(16))
    }
    require(input.bit == data.size * 8)
    return pcm
  }
}
