package com.vietreader.tts.data.tts.vieneu

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.Normalizer

/**
 * Pure-Kotlin Hugging Face ByteLevel BPE tokenizer loader (`tokenizer.json`)
 * tailored for VieNeu-TTS v3 Turbo (`vocab` 419 entries, 119 merges, 44 added special tokens).
 */
class ByteLevelBpeTokenizer private constructor(
    private val vocab: Map<String, Int>,
    private val merges: Map<Pair<String, String>, Int>,
    private val addedTokens: Map<String, Int>,
    private val unkId: Int
) {

    companion object {
        private val PRE_TOKENIZE_REGEX = Regex(
            "(?i:'s|'t|'re|'ve|'m|'ll|'d)|[^\\r\\n\\p{L}\\p{N}]?\\p{L}+|\\p{N}| ?[^\\s\\p{L}\\p{N}]+[\\r\\n]*|\\s*[\\r\\n]+|\\s+(?!\\S)|\\s+"
        )

        private val BYTE_TO_UNICODE: CharArray = buildByteToUnicodeTable()

        private fun buildByteToUnicodeTable(): CharArray {
            val isDirect = BooleanArray(256)
            for (b in 33..126) isDirect[b] = true
            for (b in 161..172) isDirect[b] = true
            for (b in 174..255) isDirect[b] = true

            val table = CharArray(256)
            var nextExtra = 256
            for (b in 0..255) {
                table[b] = if (isDirect[b]) {
                    b.toChar()
                } else {
                    (nextExtra++).toChar()
                }
            }
            return table
        }

        fun fromFile(file: File, unkTokenId: Int = 43): ByteLevelBpeTokenizer {
            return fromJson(file.readText(Charsets.UTF_8), unkTokenId)
        }

        fun fromJson(jsonText: String, unkTokenId: Int = 43): ByteLevelBpeTokenizer {
            val root = JSONObject(jsonText)

            val addedMap = LinkedHashMap<String, Int>()
            val addedArray = root.optJSONArray("added_tokens")
            if (addedArray != null) {
                for (i in 0 until addedArray.length()) {
                    val obj = addedArray.getJSONObject(i)
                    val content = obj.getString("content")
                    val id = obj.getInt("id")
                    addedMap[content] = id
                }
            }

            val model = root.getJSONObject("model")
            val vocabObj = model.getJSONObject("vocab")
            val vocabMap = HashMap<String, Int>(vocabObj.length() * 2)
            val keys = vocabObj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                vocabMap[k] = vocabObj.getInt(k)
            }
            for ((k, id) in addedMap) {
                vocabMap[k] = id
            }

            val mergesArray = model.getJSONArray("merges")
            val mergeMap = HashMap<Pair<String, String>, Int>(mergesArray.length() * 2)
            for (rank in 0 until mergesArray.length()) {
                val entry = mergesArray.get(rank)
                val pair = when (entry) {
                    is JSONArray -> entry.getString(0) to entry.getString(1)
                    is String -> {
                        val sp = entry.indexOf(' ')
                        if (sp > 0) entry.substring(0, sp) to entry.substring(sp + 1) else continue
                    }
                    else -> continue
                }
                mergeMap[pair] = rank
            }

            val resolvedUnk = vocabMap["<|unk|>"] ?: addedMap["<|unk|>"] ?: unkTokenId
            return ByteLevelBpeTokenizer(
                vocab = vocabMap,
                merges = mergeMap,
                addedTokens = addedMap,
                unkId = resolvedUnk
            )
        }
    }

    private val specialTokenRegex: Regex? = if (addedTokens.isEmpty()) {
        null
    } else {
        addedTokens.keys
            .sortedByDescending { it.length }
            .joinToString("|") { Regex.escape(it) }
            .let { Regex(it) }
    }

    private val bpeCache = HashMap<String, List<String>>(512)

    fun encode(text: String): IntArray {
        if (text.isEmpty()) return IntArray(0)
        val out = ArrayList<Int>(text.length)

        val regex = specialTokenRegex
        if (regex == null) {
            encodePlainSpan(text, out)
            return out.toIntArray()
        }

        var cursor = 0
        for (match in regex.findAll(text)) {
            if (match.range.first > cursor) {
                encodePlainSpan(text.substring(cursor, match.range.first), out)
            }
            val specialId = addedTokens[match.value]
            if (specialId != null) {
                out.add(specialId)
            } else {
                encodePlainSpan(match.value, out)
            }
            cursor = match.range.last + 1
        }
        if (cursor < text.length) {
            encodePlainSpan(text.substring(cursor), out)
        }
        return out.toIntArray()
    }

    private fun encodePlainSpan(span: String, out: MutableList<Int>) {
        if (span.isEmpty()) return
        val normalized = if (Normalizer.isNormalized(span, Normalizer.Form.NFC)) {
            span
        } else {
            Normalizer.normalize(span, Normalizer.Form.NFC)
        }

        for (match in PRE_TOKENIZE_REGEX.findAll(normalized)) {
            val piece = match.value
            val utf8 = piece.toByteArray(Charsets.UTF_8)
            val byteLevelBuilder = StringBuilder(utf8.size)
            for (b in utf8) {
                byteLevelBuilder.append(BYTE_TO_UNICODE[b.toInt() and 0xFF])
            }
            val byteToken = byteLevelBuilder.toString()
            val bpeTokens = applyBpe(byteToken)
            for (tok in bpeTokens) {
                out.add(vocab[tok] ?: unkId)
            }
        }
    }

    private fun applyBpe(token: String): List<String> {
        bpeCache[token]?.let { return it }
        if (token.length <= 1) return listOf(token)

        var symbols = token.map { it.toString() }.toMutableList()
        while (symbols.size >= 2) {
            var bestRank = Int.MAX_VALUE
            var bestPair: Pair<String, String>? = null
            for (i in 0 until symbols.size - 1) {
                val pair = symbols[i] to symbols[i + 1]
                val rank = merges[pair]
                if (rank != null && rank < bestRank) {
                    bestRank = rank
                    bestPair = pair
                }
            }
            val winner = bestPair ?: break
            val next = ArrayList<String>(symbols.size)
            var i = 0
            while (i < symbols.size) {
                if (i + 1 < symbols.size &&
                    symbols[i] == winner.first &&
                    symbols[i + 1] == winner.second
                ) {
                    next.add(winner.first + winner.second)
                    i += 2
                } else {
                    next.add(symbols[i])
                    i += 1
                }
            }
            symbols = next
        }

        if (bpeCache.size < 2048) {
            bpeCache[token] = symbols
        }
        return symbols
    }
}
