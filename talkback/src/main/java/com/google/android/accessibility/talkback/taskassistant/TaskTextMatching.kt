package com.google.android.accessibility.talkback.taskassistant

import java.text.Normalizer
import kotlin.math.ceil

internal object TaskTextMatching {
  private val wordRegex = Regex("[\\p{L}\\p{N}]+")
  fun normalizeAccented(text: String): String =
    Normalizer.normalize(text.lowercase(java.util.Locale.ROOT), Normalizer.Form.NFC)
      .replace(Regex("\\s+"), " ").trim()

  fun labelScore(wanted: String, candidate: String): Int {
    val accA = normalizeAccented(wanted)
    val accB = normalizeAccented(candidate)
    if (accA.isEmpty() || accB.isEmpty()) return 0
    if (accA == accB || AssistantLanguage.key(candidate) in AssistantLanguage.aliases(wanted)) return 1000
    if (startsWithWordBoundary(accB, accA)) return 900
    if (accB.startsWith(accA)) return 850
    if (containsWordBoundary(accB, accA)) return 800
    if (accB.contains(accA)) return 750
    val accWordsA = extractWords(accA)
    val accWordsB = extractWords(accB)
    if (accWordsA.size >= 2 && accWordsB.isNotEmpty() && accWordsA.all { it in accWordsB }) {
      return 700
    }
    val a = normalize(wanted)
    val b = normalize(candidate)
    if (a.isEmpty() || b.isEmpty()) return 0
    if (a == b) return 600
    if (startsWithWordBoundary(b, a)) return 520
    if (b.startsWith(a)) return 490
    if (containsWordBoundary(b, a)) return 460
    if (b.contains(a)) return 430
    val wordsA = extractWords(a)
    val wordsB = extractWords(b)
    if (wordsA.size >= 2 && wordsB.isNotEmpty()) {
      if (wordsA.all { it in wordsB }) return 400
      val matchedWords = wordsA.count { wa ->
        wordsB.any { wb ->
          wa == wb ||
            (wa.length >= 3 && wb.length >= 3 && (wb.startsWith(wa) || editDistance(wa, wb) <= 1))
        }
      }
      val needed = ceil(wordsA.size * 0.65).toInt().coerceAtLeast(2)
      if (matchedWords >= needed) {
        return 300 + (matchedWords * 50 / wordsA.size)
      }
    }
    if (b.length >= 4 && containsWordBoundary(a, b)) return 260
    val compactA = a.filter { it.isLetterOrDigit() }
    val compactB = b.filter { it.isLetterOrDigit() }
    if (compactA.length >= 3 && compactB.length >= 3) {
      if (compactA == compactB) return 450
      if (compactB.contains(compactA)) return 380
      if (compactA.length >= 4 && compactB.length >= 4) {
        val dist = editDistance(compactA, compactB)
        if (dist == 1) return 240
        if (dist == 2 && minOf(compactA.length, compactB.length) >= 5) return 180
      }
    }
    return 0
  }

  private fun extractWords(text: String): List<String> =
    wordRegex.findAll(text).map { it.value }.toList()

  private fun startsWithWordBoundary(text: String, prefix: String): Boolean {
    if (!text.startsWith(prefix)) return false
    if (text.length == prefix.length) return true
    return !text[prefix.length].isLetterOrDigit()
  }

  private fun containsWordBoundary(text: String, part: String): Boolean {
    var from = 0
    while (true) {
      val idx = text.indexOf(part, from)
      if (idx < 0) return false
      val beforeOk = idx == 0 || !text[idx - 1].isLetterOrDigit()
      val after = idx + part.length
      val afterOk = after == text.length || !text[after].isLetterOrDigit()
      if (beforeOk && afterOk) return true
      from = idx + 1
    }
  }

  fun <T> topScored(candidates: List<T>, score: (T) -> Int): List<T> {
    var best = 0
    val top = mutableListOf<T>()
    for (candidate in candidates) {
      val value = score(candidate)
      if (value == 0) continue
      if (value > best) {
        best = value
        top.clear()
        top += candidate
      } else if (value == best) top += candidate
    }
    if (best == 0) return emptyList()
    return candidates.filter { score(it) > 0 && best - score(it) < 80 }
  }

  private fun editDistance(a: String, b: String): Int {
    if (kotlin.math.abs(a.length - b.length) > 2) return Int.MAX_VALUE
    var prev = IntArray(b.length + 1) { it }
    var cur = IntArray(b.length + 1)
    for (i in 1..a.length) {
      cur[0] = i
      for (j in 1..b.length) {
        cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1,
          prev[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
      }
      val tmp = prev
      prev = cur
      cur = tmp
    }
    return prev[b.length]
  }

  fun normalize(text: String): String = Normalizer.normalize(text.lowercase(java.util.Locale.ROOT), Normalizer.Form.NFD)
    .replace(Regex("\\p{M}+"), "").replace('đ', 'd').replace(Regex("\\s+"), " ").trim()

  fun isCredentialRequest(text: String): Boolean =
    Regex("password|passcode|mat khau|mat ma|otp|ma xac thuc|ma xac minh|ma xac nhan|verification code|ma dang nhap|ma bao mat|\\bpin\\b|secret key|api key").containsMatchIn(normalize(text))

}
