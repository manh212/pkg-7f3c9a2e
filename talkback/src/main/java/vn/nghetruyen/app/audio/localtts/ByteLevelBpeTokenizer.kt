package vn.nghetruyen.app.audio.localtts

import org.json.JSONArray
import org.json.JSONObject
import java.io.Closeable
import java.io.File
import java.text.Normalizer
import java.util.concurrent.ConcurrentHashMap
import java.util.regex.Pattern
import java.util.regex.PatternSyntaxException

/**
 * Pure-Kotlin HuggingFace Byte-Level BPE tokenizer loader for `tokenizer.json`.
 * Replaces the 4 KiB-aligned native `libdjl_tokenizer.so` dependency with zero native binaries,
 * full 16 KiB Android page-size compliance, and bit-exact token IDs.
 */
internal class ByteLevelBpeTokenizer private constructor(
    private val vocab: Map<String, Long>,
    private val mergeRanks: Map<String, Int>,
    private val addedTokens: Map<String, Long>,
    private val addedTokenPattern: Pattern?,
    private val splitPattern: Pattern,
    private val useNfc: Boolean,
    private val addPrefixSpace: Boolean,
    private val unkId: Long?,
) : Closeable {

    private val bpeCache = ConcurrentHashMap<String, List<String>>()

    fun encode(text: String): LongArray {
        if (text.isEmpty()) return LongArray(0)
        val ids = ArrayList<Long>(text.length)
        if (addedTokenPattern == null) {
            encodeNormalSegment(text, ids)
        } else {
            val matcher = addedTokenPattern.matcher(text)
            var cursor = 0
            while (matcher.find()) {
                if (matcher.start() > cursor) {
                    encodeNormalSegment(text.substring(cursor, matcher.start()), ids)
                }
                val special = matcher.group()
                addedTokens[special]?.let(ids::add)
                cursor = matcher.end()
            }
            if (cursor < text.length) {
                encodeNormalSegment(text.substring(cursor), ids)
            }
        }
        return LongArray(ids.size) { ids[it] }
    }

    private fun encodeNormalSegment(segment: String, out: MutableList<Long>) {
        val normalized = if (useNfc) Normalizer.normalize(segment, Normalizer.Form.NFC) else segment
        val matcher = splitPattern.matcher(normalized)
        var cursor = 0
        var firstPiece = true
        while (matcher.find()) {
            if (matcher.start() > cursor) {
                encodePiece(normalized.substring(cursor, matcher.start()), firstPiece, out)
                firstPiece = false
            }
            encodePiece(matcher.group(), firstPiece, out)
            firstPiece = false
            cursor = matcher.end()
        }
        if (cursor < normalized.length) {
            encodePiece(normalized.substring(cursor), firstPiece, out)
        }
    }

    private fun encodePiece(piece: String, isFirst: Boolean, out: MutableList<Long>) {
        if (piece.isEmpty()) return
        val adjusted = if (addPrefixSpace && isFirst && !piece.startsWith(' ')) " $piece" else piece
        val byteEncoded = toByteLevel(adjusted)
        val tokens = bpeCache.getOrPut(byteEncoded) { applyBpe(byteEncoded) }
        for (token in tokens) {
            val id = vocab[token] ?: unkId
            if (id != null) out.add(id)
        }
    }

    private fun applyBpe(word: String): List<String> {
        if (word.length <= 1) return listOf(word)
        var symbols = ArrayList<String>(word.length)
        for (i in word.indices) {
            symbols.add(word[i].toString())
        }
        while (symbols.size > 1) {
            var bestRank = Int.MAX_VALUE
            var bestFirst = ""
            var bestSecond = ""
            for (i in 0 until symbols.size - 1) {
                val a = symbols[i]
                val b = symbols[i + 1]
                val rank = mergeRanks["$a\u0000$b"]
                if (rank != null && rank < bestRank) {
                    bestRank = rank
                    bestFirst = a
                    bestSecond = b
                }
            }
            if (bestRank == Int.MAX_VALUE) break
            val merged = ArrayList<String>(symbols.size)
            var i = 0
            while (i < symbols.size) {
                if (i + 1 < symbols.size && symbols[i] == bestFirst && symbols[i + 1] == bestSecond) {
                    merged.add(bestFirst + bestSecond)
                    i += 2
                } else {
                    merged.add(symbols[i])
                    i += 1
                }
            }
            symbols = merged
        }
        return symbols
    }

    override fun close() {
        bpeCache.clear()
    }

    companion object {
        private const val DEFAULT_SPLIT_REGEX =
            "(?i:'s|'t|'re|'ve|'m|'ll|'d)|[^\\r\\n\\p{L}\\p{N}]?\\p{L}+|\\p{N}| ?[^\\s\\p{L}\\p{N}]+[\\r\\n]*|\\s*[\\r\\n]+|\\s+(?!\\S)|\\s+"

        private val BYTE_TO_CHAR: CharArray = buildByteToUnicodeTable()

        private fun buildByteToUnicodeTable(): CharArray {
            val direct = BooleanArray(256)
            for (b in 33..126) direct[b] = true
            for (b in 161..172) direct[b] = true
            for (b in 174..255) direct[b] = true
            val table = CharArray(256)
            var extra = 256
            for (b in 0..255) {
                table[b] = if (direct[b]) b.toChar() else (extra++).toChar()
            }
            return table
        }

        private fun toByteLevel(input: String): String {
            val bytes = input.toByteArray(Charsets.UTF_8)
            val chars = CharArray(bytes.size)
            for (i in bytes.indices) {
                chars[i] = BYTE_TO_CHAR[bytes[i].toInt() and 0xFF]
            }
            return String(chars)
        }

        internal fun compileSplitPattern(regexStr: String): Pattern =
            try {
                Pattern.compile(regexStr, Pattern.UNICODE_CHARACTER_CLASS)
            } catch (e: IllegalArgumentException) {
                if (e is PatternSyntaxException) throw e
                // Android's ICU regex engine enables Unicode character classes by default
                // and rejects Pattern.UNICODE_CHARACTER_CLASS with IllegalArgumentException.
                Pattern.compile(regexStr)
            }

        fun load(file: File): ByteLevelBpeTokenizer = parse(file.readText(Charsets.UTF_8))

        fun parse(jsonText: String): ByteLevelBpeTokenizer {
            val root = JSONObject(jsonText)
            val model = root.getJSONObject("model")
            val vocabObj = model.getJSONObject("vocab")
            val vocab = HashMap<String, Long>(vocabObj.length() * 2)
            val keys = vocabObj.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                vocab[key] = vocabObj.getLong(key)
            }

            val mergesArr = model.optJSONArray("merges") ?: JSONArray()
            val mergeRanks = HashMap<String, Int>(mergesArr.length() * 2)
            for (i in 0 until mergesArr.length()) {
                val entry = mergesArr.get(i)
                val pairKey = when (entry) {
                    is JSONArray -> {
                        if (entry.length() >= 2) "${entry.getString(0)}\u0000${entry.getString(1)}" else null
                    }
                    is String -> {
                        val sp = entry.indexOf(' ')
                        if (sp > 0) "${entry.substring(0, sp)}\u0000${entry.substring(sp + 1)}" else null
                    }
                    else -> null
                }
                if (pairKey != null && !mergeRanks.containsKey(pairKey)) {
                    mergeRanks[pairKey] = i
                }
            }

            val addedArr = root.optJSONArray("added_tokens") ?: JSONArray()
            val addedTokens = HashMap<String, Long>(addedArr.length() * 2)
            for (i in 0 until addedArr.length()) {
                val item = addedArr.getJSONObject(i)
                val content = item.optString("content")
                if (content.isNotEmpty()) {
                    val id = item.getLong("id")
                    addedTokens[content] = id
                    vocab.putIfAbsent(content, id)
                }
            }
            val addedPattern = if (addedTokens.isEmpty()) {
                null
            } else {
                val sorted = addedTokens.keys.sortedByDescending { it.length }
                Pattern.compile(sorted.joinToString("|") { Pattern.quote(it) })
            }

            val normalizerType = root.optJSONObject("normalizer")?.optString("type").orEmpty()
            val useNfc = normalizerType.equals("NFC", ignoreCase = true)

            var regexStr = DEFAULT_SPLIT_REGEX
            var addPrefixSpace = false
            val preTok = root.optJSONObject("pre_tokenizer")
            if (preTok != null) {
                val list = if (preTok.optString("type") == "Sequence") {
                    preTok.optJSONArray("pretokenizers") ?: JSONArray()
                } else {
                    JSONArray().put(preTok)
                }
                for (i in 0 until list.length()) {
                    val step = list.optJSONObject(i) ?: continue
                    when (step.optString("type")) {
                        "Split" -> {
                            val r = step.optJSONObject("pattern")?.optString("Regex").orEmpty()
                            if (r.isNotEmpty()) regexStr = r
                        }
                        "ByteLevel" -> {
                            addPrefixSpace = step.optBoolean("add_prefix_space", false)
                        }
                    }
                }
            }

            val splitPattern = compileSplitPattern(regexStr)
            val unkToken = model.optString("unk_token").takeIf { it.isNotEmpty() }
            val unkId = unkToken?.let { vocab[it] }

            return ByteLevelBpeTokenizer(
                vocab = vocab,
                mergeRanks = mergeRanks,
                addedTokens = addedTokens,
                addedTokenPattern = addedPattern,
                splitPattern = splitPattern,
                useNfc = useNfc,
                addPrefixSpace = addPrefixSpace,
                unkId = unkId,
            )
        }
    }
}
