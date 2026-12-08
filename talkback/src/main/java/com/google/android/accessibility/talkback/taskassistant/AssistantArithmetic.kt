package com.google.android.accessibility.talkback.taskassistant

import java.math.BigDecimal
import java.math.BigInteger
import java.math.MathContext

internal object AssistantArithmetic {
  data class Value(val numerator: BigInteger, val denominator: BigInteger) {
    fun decimal(): Pair<String, Boolean> {
      val top = BigDecimal(numerator)
      val bottom = BigDecimal(denominator)
      return try { top.divide(bottom).stripTrailingZeros().toPlainString() to true }
      catch (_: ArithmeticException) { top.divide(bottom, MathContext(13)).stripTrailingZeros().toPlainString() to false }
    }
    operator fun plus(other: Value) = value(numerator * other.denominator + other.numerator * denominator, denominator * other.denominator)
    operator fun minus(other: Value) = value(numerator * other.denominator - other.numerator * denominator, denominator * other.denominator)
    operator fun times(other: Value) = value(numerator * other.numerator, denominator * other.denominator)
    operator fun div(other: Value): Value {
      require(other.numerator.signum() != 0) { "Không thể chia cho không" }
      return value(numerator * other.denominator, denominator * other.numerator)
    }
  }

  fun supports(expression: String): Boolean = expression.length in 1..600 &&
    Regex("[0-9.(),+*/%\\s-]+|(?s)(?=.*\\bans\\b)[0-9.(),+*/%\\sa-z-]+").matches(expression) &&
    Regex("[a-z]+").findAll(expression).all { it.value == "ans" }

  fun fromDecimal(number: BigDecimal): Value = if (number.scale() >= 0) value(number.unscaledValue(), BigInteger.TEN.pow(number.scale()))
    else value(number.unscaledValue() * BigInteger.TEN.pow(-number.scale()), BigInteger.ONE)

  fun value(numerator: BigInteger, denominator: BigInteger): Value {
    require(denominator.signum() != 0) { "Không thể chia cho không" }
    val divisor = numerator.gcd(denominator)
    val sign = BigInteger.valueOf(denominator.signum().toLong())
    val top = numerator / divisor * sign
    val bottom = denominator / divisor * sign
    require(top.bitLength() <= 16384 && bottom.bitLength() <= 16384) { "Phép tính vượt giới hạn xử lý chính xác" }
    return Value(top, bottom)
  }

  fun evaluate(expression: String, previous: Value? = null): Value {
    require(supports(expression)) { "Biểu thức cơ bản chưa hợp lệ" }
    val parser = Parser(expression.replace(',', '.'), previous)
    val result = parser.sum()
    parser.space()
    require(parser.position == parser.source.length) { "Thiếu phép tính hoặc dấu ngoặc" }
    return result
  }

  private class Parser(val source: String, val previous: Value?) {
    var position = 0
    private var depth = 0
    fun space() { while (position < source.length && source[position].isWhitespace()) position++ }
    private fun take(character: Char): Boolean {
      space()
      return if (position < source.length && source[position] == character) { position++; true } else false
    }
    fun sum(): Value {
      var result = product()
      while (true) result = when { take('+') -> result + product(); take('-') -> result - product(); else -> return result }
    }
    private fun product(): Value {
      var result = atom()
      while (true) result = when { take('*') -> result * atom(); take('/') -> result / atom(); else -> { space(); if (position < source.length && source[position] == '(' || source.startsWith("ans", position)) result * atom() else return result } }
    }
    private fun atom(): Value {
      require(++depth <= 80) { "Biểu thức lồng quá nhiều dấu hoặc ngoặc" }
      try {
        if (take('+')) return atom()
        if (take('-')) { val result = atom(); return Value(-result.numerator, result.denominator) }
        var result = if (take('(')) {
          val inside = sum()
          require(take(')')) { "Thiếu dấu đóng ngoặc" }
          inside
        } else {
          space()
          if (source.startsWith("ans", position)) {
            position += 3
            previous ?: throw IllegalArgumentException("Chưa có kết quả trước. Hãy cho biết số bắt đầu")
          } else {
            val start = position
            while (position < source.length && (source[position].isDigit() || source[position] == '.')) position++
            require(position > start) { "Thiếu số trong phép tính" }
            val number = source.substring(start, position).toBigDecimalOrNull() ?: throw IllegalArgumentException("Số thập phân chưa hợp lệ")
            require(number.precision() <= 120) { "Mỗi số có tối đa 120 chữ số" }
            fromDecimal(number)
          }
        }
        while (take('%')) result /= Value(BigInteger.valueOf(100), BigInteger.ONE)
        return result
      } finally { depth-- }
    }
  }
}
