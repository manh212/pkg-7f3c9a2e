package com.google.android.accessibility.talkback.dictation

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.io.File
import java.nio.LongBuffer
import java.util.Locale

/**
 * Offline Vietnamese automatic punctuation and capitalization using the quantized ONNX model
 * `welcomyou/vibert-capu-onnx` (GECToR tagging over cased `FPTAI/vibert-base-cased`).
 */
internal class VietnamesePunctuator(modelFile: File, vocabFile: File) : AutoCloseable {
  private val vocab: Map<String, Long> = loadVocab(vocabFile)
  private val clsId: Long = vocab["[CLS]"] ?: 2L
  private val sepId: Long = vocab["[SEP]"] ?: 3L
  private val unkId: Long = vocab["[UNK]"] ?: 1L
  private val environment: OrtEnvironment = OrtEnvironment.getEnvironment()
  private val session: OrtSession

  init {
    val options = OrtSession.SessionOptions().apply {
      setIntraOpNumThreads(minOf(2, Runtime.getRuntime().availableProcessors().coerceAtLeast(1)))
      setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
    }
    session = try {
      environment.createSession(modelFile.absolutePath, options)
    } finally {
      options.close()
    }
  }

  @Synchronized
  fun punctuate(text: String): String {
    val trimmed = text.trim()
    if (trimmed.isEmpty()) return trimmed
    var words = trimmed.split(WHITESPACE).filter { it.isNotEmpty() }
    if (words.isEmpty()) return trimmed

    repeat(MAX_PASSES) {
      val updated = runPass(words)
      if (updated == words) return@repeat
      words = updated
    }
    return applySentenceCase(words).joinToString(" ")
  }

  override fun close() {
    session.close()
  }

  private fun runPass(words: List<String>): List<String> {
    val result = ArrayList<String>(words.size)
    var index = 0
    while (index < words.size) {
      val chunkWords = ArrayList<String>()
      val inputIds = ArrayList<Long>()
      val inputOffsets = ArrayList<Long>()
      inputIds.add(clsId)

      while (index < words.size && chunkWords.size < MAX_CHUNK_WORDS) {
        val word = words[index]
        val wordTokens = encodeWord(word)
        if (chunkWords.isNotEmpty() && inputIds.size + wordTokens.size + 1 > MAX_SEQ_LEN) {
          break
        }
        val available = MAX_SEQ_LEN - 1 - inputIds.size
        if (available <= 0) break
        inputOffsets.add(inputIds.size.toLong())
        val limit = minOf(wordTokens.size, available)
        for (t in 0 until limit) inputIds.add(wordTokens[t])
        chunkWords.add(word)
        index++
      }
      inputIds.add(sepId)

      val labels = predictLabels(inputIds, inputOffsets)
      for (i in chunkWords.indices) {
        val label = if (i < labels.size) labels[i] else LABEL_KEEP
        result.add(applyLabel(chunkWords[i], label))
      }
    }
    return result
  }

  private fun predictLabels(inputIds: List<Long>, inputOffsets: List<Long>): IntArray {
    val seqLen = inputIds.size
    val numWords = inputOffsets.size
    val idsArray = LongArray(seqLen) { inputIds[it] }
    val maskArray = LongArray(seqLen) { 1L }
    val typeArray = LongArray(seqLen) { 0L }
    val offsetArray = LongArray(numWords) { inputOffsets[it] }

    OnnxTensor.createTensor(environment, LongBuffer.wrap(idsArray), longArrayOf(1L, seqLen.toLong())).use { ids ->
      OnnxTensor.createTensor(environment, LongBuffer.wrap(maskArray), longArrayOf(1L, seqLen.toLong())).use { mask ->
        OnnxTensor.createTensor(environment, LongBuffer.wrap(typeArray), longArrayOf(1L, seqLen.toLong())).use { types ->
          OnnxTensor.createTensor(environment, LongBuffer.wrap(offsetArray), longArrayOf(1L, numWords.toLong())).use { offsets ->
            val inputs = mapOf(
              "input_ids" to ids,
              "attention_mask" to mask,
              "token_type_ids" to types,
              "input_offsets" to offsets,
            )
            session.run(inputs).use { outputs ->
              @Suppress("UNCHECKED_CAST")
              val logits = (outputs[0].value as Array<Array<FloatArray>>)[0]
              return IntArray(logits.size) { wordIdx ->
                val scores = logits[wordIdx]
                var best = 0
                for (j in 1 until scores.size) {
                  if (scores[j] > scores[best]) best = j
                }
                best
              }
            }
          }
        }
      }
    }
  }

  internal fun encodeWord(word: String): List<Long> {
    val pieces = splitOnPunctuation(word)
    if (pieces.isEmpty()) return listOf(unkId)
    val tokens = ArrayList<Long>(pieces.size)
    for (piece in pieces) {
      wordPieceTokenize(piece, tokens)
    }
    return if (tokens.isEmpty()) listOf(unkId) else tokens
  }

  private fun wordPieceTokenize(token: String, out: MutableList<Long>) {
    if (token.isEmpty()) return
    if (token.length > MAX_WORD_CHARS) {
      out.add(unkId)
      return
    }
    var start = 0
    val subTokens = ArrayList<Long>()
    while (start < token.length) {
      var end = token.length
      var matchId: Long? = null
      while (start < end) {
        val candidate = if (start > 0) "##${token.substring(start, end)}" else token.substring(start, end)
        val id = vocab[candidate]
        if (id != null) {
          matchId = id
          break
        }
        end--
      }
      if (matchId == null) {
        out.add(unkId)
        return
      }
      subTokens.add(matchId)
      start = end
    }
    out.addAll(subTokens)
  }

  companion object {
    private const val MAX_PASSES = 2
    private const val MAX_SEQ_LEN = 512
    private const val MAX_CHUNK_WORDS = 150
    private const val MAX_WORD_CHARS = 100

    private const val LABEL_KEEP = 0
    private const val LABEL_CAPITAL = 1
    private const val LABEL_APPEND_COMMA = 2
    private const val LABEL_APPEND_PERIOD = 3
    private const val LABEL_UPPER = 5
    private const val LABEL_APPEND_COLON = 6
    private const val LABEL_APPEND_QUESTION = 7
    private const val LABEL_LOWER = 9

    private val WHITESPACE = Regex("\\s+")
    private val VI_LOCALE = Locale.forLanguageTag("vi-VN")

    private fun loadVocab(file: File): Map<String, Long> {
      val map = HashMap<String, Long>(65536)
      file.bufferedReader(Charsets.UTF_8).useLines { lines ->
        var index = 0L
        for (line in lines) {
          map[line] = index++
        }
      }
      return map
    }

    internal fun splitOnPunctuation(text: String): List<String> {
      val result = ArrayList<String>()
      val current = StringBuilder()
      for (ch in text) {
        if (isBertPunctuation(ch)) {
          if (current.isNotEmpty()) {
            result.add(current.toString())
            current.setLength(0)
          }
          result.add(ch.toString())
        } else {
          current.append(ch)
        }
      }
      if (current.isNotEmpty()) result.add(current.toString())
      return result
    }

    private fun isBertPunctuation(ch: Char): Boolean {
      val cp = ch.code
      if ((cp in 33..47) || (cp in 58..64) || (cp in 91..96) || (cp in 123..126)) return true
      return when (Character.getType(ch)) {
        Character.CONNECTOR_PUNCTUATION.toInt(),
        Character.DASH_PUNCTUATION.toInt(),
        Character.START_PUNCTUATION.toInt(),
        Character.END_PUNCTUATION.toInt(),
        Character.INITIAL_QUOTE_PUNCTUATION.toInt(),
        Character.FINAL_QUOTE_PUNCTUATION.toInt(),
        Character.OTHER_PUNCTUATION.toInt() -> true
        else -> false
      }
    }

    internal fun applyLabel(word: String, label: Int): String =
      when (label) {
        LABEL_CAPITAL -> capitalizeFirstLetter(word)
        LABEL_UPPER -> word.uppercase(VI_LOCALE)
        LABEL_LOWER -> word.lowercase(VI_LOCALE)
        LABEL_APPEND_COMMA -> appendPunctuation(word, ',')
        LABEL_APPEND_PERIOD -> appendPunctuation(word, '.')
        LABEL_APPEND_COLON -> appendPunctuation(word, ':')
        LABEL_APPEND_QUESTION -> appendPunctuation(word, '?')
        else -> word
      }

    private fun appendPunctuation(word: String, mark: Char): String {
      if (word.isEmpty()) return word
      val last = word.last()
      if (last == '.' || last == ',' || last == ':' || last == '?' || last == '!' || last == ';' || last == '…') {
        return word
      }
      return word + mark
    }

    internal fun applySentenceCase(words: List<String>): List<String> {
      if (words.isEmpty()) return words
      val out = ArrayList<String>(words.size)
      var sentenceStart = true
      for (word in words) {
        val adjusted = if (sentenceStart) capitalizeFirstLetter(word) else word
        out.add(adjusted)
        val last = adjusted.lastOrNull()
        sentenceStart = last == '.' || last == '?' || last == '!' || last == '…'
      }
      return out
    }

    private fun capitalizeFirstLetter(word: String): String {
      if (word.isEmpty()) return word
      val idx = word.indexOfFirst { it.isLetter() }
      if (idx < 0) return word
      val head = word.substring(0, idx)
      val first = word.substring(idx, idx + 1).uppercase(VI_LOCALE)
      val tail = word.substring(idx + 1)
      return head + first + tail
    }
  }
}
