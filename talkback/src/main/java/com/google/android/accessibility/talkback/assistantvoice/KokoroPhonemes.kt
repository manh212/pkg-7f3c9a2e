package com.google.android.accessibility.talkback.assistantvoice

import android.content.Context
import org.json.JSONObject
import vn.nghetruyen.app.audio.localtts.SeaPhonemizer
import vn.nghetruyen.app.audio.localtts.VietnameseSpeechNormalizer
import java.io.Closeable

internal class KokoroPhonemes private constructor(
  private val vocab: Map<Char, Int>,
  private var g2pHandle: Long,
) : Closeable {

  fun encodeSentence(sentence: String): LongArray {
    if (g2pHandle == 0L) return LongArray(0)
    val cleaned = sentence.trim().replace(WHITESPACE_REGEX, " ")
    if (cleaned.isEmpty()) return LongArray(0)
    val viText = VietnameseSpeechNormalizer.normalize(cleaned)
    val normalized =
      runCatching {
        SeaPhonemizer.normalize(g2pHandle, viText.toByteArray(Charsets.UTF_8))
          ?.toString(Charsets.UTF_8)
      }.getOrNull() ?: viText
    val rawPhonemes =
      runCatching {
        SeaPhonemizer.phonemize(g2pHandle, normalized.toByteArray(Charsets.UTF_8))
          ?.toString(Charsets.UTF_8)
      }.getOrNull() ?: ""
    val adapted = adaptToKokoroVocab(rawPhonemes, normalized)
    return tokenizePhonemes(adapted, vocab)
  }

  override fun close() {
    val handle = g2pHandle
    g2pHandle = 0L
    if (handle != 0L) {
      runCatching { SeaPhonemizer.close(handle) }
    }
  }

  companion object {
    const val MAX_PHONEME_TOKENS = 510
    private const val MAX_CHUNK_CHARS = 160
    private const val FAST_FIRST_CHUNK_MAX = 68
    private const val FAST_FIRST_CHUNK_MIN = 18
    private const val FAST_FOLLOW_CHUNK_MAX = 115
    private val WHITESPACE_REGEX = Regex("""\s+""")
    private val HORIZONTAL_WS_REGEX = Regex("""[ \t\u00A0\r]+""")
    private val NEWLINE_WS_REGEX = Regex(""" *\n+ *""")
    private val SENTENCE_END_REGEX = Regex("""[.!?…\n]+(?:["”’)]*)""")
    private val WORD_REGEX = Regex("""[\p{L}]+""")
    private val ENGLISH_S_CLUSTER = Regex("""^s[ptklmnwchq]""", RegexOption.IGNORE_CASE)

    fun open(context: Context, dictPath: String): KokoroPhonemes? {
      if (!SeaPhonemizer.ensureLoaded()) return null
      val vocab = loadVocab(context) ?: return null
      val handle =
        runCatching { SeaPhonemizer.open(dictPath.toByteArray(Charsets.UTF_8)) }.getOrDefault(0L)
      if (handle == 0L) return null
      return KokoroPhonemes(vocab, handle)
    }

    internal fun loadVocab(context: Context): Map<Char, Int>? =
      runCatching {
        val text =
          context.assets.open("assistant_voice/config.json").bufferedReader(Charsets.UTF_8).use {
            it.readText()
          }
        parseVocabJson(text)
      }.getOrNull()

    internal fun parseVocabJson(jsonText: String): Map<Char, Int> {
      val vocabObj = JSONObject(jsonText).getJSONObject("vocab")
      val map = HashMap<Char, Int>(vocabObj.length())
      val keys = vocabObj.keys()
      while (keys.hasNext()) {
        val k = keys.next()
        if (k.length == 1) {
          map[k[0]] = vocabObj.getInt(k)
        }
      }
      return map
    }

    internal fun adaptToKokoroVocab(rawPhonemes: String, sourceText: String = ""): String {
      if (rawPhonemes.isEmpty()) return ""
      var s = rawPhonemes
        .replace("...", "…")
        .replace("tʃ", "ʧ")
        .replace("e-", "æ")
        .replace("ɗ", "d")
        .replace("ɓ", "b")
        .replace("ʐ", "ʒ")
        .replace("đ", "d")
        .replace("–", "—")
        .replace("˥", "↗")
        .replace("˧˥", "↗")
        .replace("˨˩", "↘")
        .replace("˧˩˧", "↓")
        .replace("˧˨ʔ", "ʔ↓")
        .replace("˧ˀ˥", "ʔ↗")
        .replace("˧˧", "→")
        .replace("1", "→")
        .replace("7", "→")
        .replace("2", "↘")
        .replace("3", "↗")
        .replace("ɜ", "↗")
        .replace("4", "↓")
        .replace("5", "ʔ↗")
        .replace("6", "ʔ↓")
        .replace("/", " ")
        .replace("&", " ")

      if (sourceText.isNotEmpty()) {
        s = preserveVietnameseOnsets(s, sourceText)
      }

      val sb = StringBuilder(s.length)
      for (ch in s) {
        if (ch == '-' || ch == '\'' || ch == '’' || ch == '‘' || ch == '\u032A' || ch == '\u0329' || ch == '*') {
          continue
        }
        sb.append(ch)
      }
      return sb.toString().replace(WHITESPACE_REGEX, " ").trim()
    }

    private fun preserveVietnameseOnsets(phonemes: String, sourceText: String): String {
      val sourceWords = WORD_REGEX.findAll(sourceText).map { it.value.lowercase() }.toList()
      val phonemeTokens = phonemes.trim().split(WHITESPACE_REGEX)
      if (sourceWords.isEmpty() || sourceWords.size != phonemeTokens.size) {
        return phonemes
      }
      val out = ArrayList<String>(phonemeTokens.size)
      for (i in phonemeTokens.indices) {
        val word = sourceWords[i]
        var token = phonemeTokens[i]
        when {
          word.startsWith("th") && token.startsWith("tʰ") -> token = "θ" + token.substring(2)
          word.startsWith("th") && token.startsWith("t") && !token.startsWith("ʈ") ->
            token = "θ" + token.substring(1)
          word.startsWith("tr") && token.startsWith("c") -> token = "ʈʂ" + token.substring(1)
          word.startsWith("tr") && token.startsWith("ʧ") -> token = "ʈʂ" + token.substring(1)
          word.startsWith("ch") && token.startsWith("c") -> token = "ʧ" + token.substring(1)
          word.startsWith("gi") && token.startsWith("z") -> token = "ʝ" + token.substring(1)
          word.startsWith("s") && !ENGLISH_S_CLUSTER.containsMatchIn(word) && token.startsWith("s") ->
            token = "ʂ" + token.substring(1)
        }
        out.add(token)
      }
      return out.joinToString(" ")
    }

    internal fun tokenizePhonemes(phonemes: String, vocab: Map<Char, Int>): LongArray {
      if (phonemes.isEmpty()) return LongArray(0)
      val ids = ArrayList<Long>(phonemes.length.coerceAtMost(MAX_PHONEME_TOKENS))
      for (ch in phonemes) {
        val mapped = vocab[ch] ?: continue
        ids.add(mapped.toLong())
        if (ids.size >= MAX_PHONEME_TOKENS) break
      }
      if (ids.isEmpty()) return LongArray(0)
      val out = LongArray(ids.size + 2)
      out[0] = 0L
      for (i in ids.indices) {
        out[i + 1] = ids[i]
      }
      out[out.size - 1] = 0L
      return out
    }

    internal fun splitSentences(text: String): List<String> {
      val normalized =
        text.trim()
          .replace(HORIZONTAL_WS_REGEX, " ")
          .replace(NEWLINE_WS_REGEX, "\n")
      if (normalized.isEmpty()) return emptyList()
      val rawChunks = ArrayList<String>()
      var start = 0
      for (match in SENTENCE_END_REGEX.findAll(normalized)) {
        val end = match.range.last + 1
        if (end < normalized.length && !normalized[end].isWhitespace() && !match.value.contains('\n')) continue
        val chunk = normalized.substring(start, end).trim()
        if (chunk.isNotEmpty()) rawChunks.add(chunk)
        start = end
      }
      if (start < normalized.length) {
        val tail = normalized.substring(start).trim()
        if (tail.isNotEmpty()) rawChunks.add(tail)
      }
      val result = ArrayList<String>(rawChunks.size)
      for (chunk in rawChunks) {
        if (chunk.length <= MAX_CHUNK_CHARS) {
          result.add(chunk)
        } else {
          splitLongChunk(chunk, MAX_CHUNK_CHARS, result)
        }
      }
      return result
    }

    /**
     * Splits text for low time-to-first-audio: keeps the first spoken clause short (~18-68 chars)
     * so ONNX synthesis begins playback rapidly while remaining clauses synthesize in parallel.
     */
    internal fun splitForFastPlayback(text: String): List<String> {
      val sentences = splitSentences(text)
      if (sentences.isEmpty()) return emptyList()
      val out = ArrayList<String>(sentences.size + 1)
      sentences.forEachIndexed { idx, sentence ->
        if (idx == 0 && sentence.length > FAST_FIRST_CHUNK_MAX) {
          val window = sentence.substring(0, FAST_FIRST_CHUNK_MAX)
          val clauseCut =
            window.indexOfAny(charArrayOf(',', ';', ':', '—'), FAST_FIRST_CHUNK_MIN).takeIf { it >= FAST_FIRST_CHUNK_MIN }
              ?: window.lastIndexOf(' ').takeIf { it >= FAST_FIRST_CHUNK_MIN && sentence.length > 84 }
          if (clauseCut != null && clauseCut + 1 < sentence.length) {
            val first = sentence.substring(0, clauseCut + 1).trim()
            val rest = sentence.substring(clauseCut + 1).trim()
            if (first.isNotEmpty()) out.add(first)
            if (rest.isNotEmpty()) {
              if (rest.length <= FAST_FOLLOW_CHUNK_MAX) {
                out.add(rest)
              } else {
                splitLongChunk(rest, FAST_FOLLOW_CHUNK_MAX, out)
              }
            }
          } else {
            out.add(sentence)
          }
        } else if (sentence.length > FAST_FOLLOW_CHUNK_MAX) {
          splitLongChunk(sentence, FAST_FOLLOW_CHUNK_MAX, out)
        } else {
          out.add(sentence)
        }
      }
      return out
    }

    private fun splitLongChunk(chunk: String, maxChars: Int, out: MutableList<String>) {
      var remaining = chunk
      while (remaining.length > maxChars) {
        val window = remaining.substring(0, maxChars)
        val cut =
          window.lastIndexOfAny(charArrayOf(',', ';', ':', '—')).takeIf { it >= maxChars / 3 }
            ?: window.lastIndexOf(' ').takeIf { it >= maxChars / 3 }
            ?: maxChars
        val head = remaining.substring(0, cut + 1).trim()
        if (head.isNotEmpty()) out.add(head)
        remaining = remaining.substring((cut + 1).coerceAtMost(remaining.length)).trim()
      }
      if (remaining.isNotEmpty()) out.add(remaining)
    }
  }
}
