package com.vietreader.tts.data.parser

/**
 * Context-aware detector that distinguishes genuine English words/phrases from
 * unaccented (ngang-tone) Vietnamese words in mixed Vietnamese–English text.
 */
object EnglishSegmentDetector {

    data class TextToken(
        val text: String,
        val start: Int,
        val end: Int,
        val isWord: Boolean
    )

    data class SpeechSegment(
        val text: String,
        val isEnglish: Boolean
    )

    private val asciiWordRegex = Regex("^[A-Za-z][A-Za-z']*$")
    private val englishStartClusterRegex = Regex(
        "^(bl|br|cl|cr|dr|fl|fr|gl|gr|pl|pr|sc|sh|sk|sl|sm|sn|sp|st|sw|tw|wh|wr).*"
    )
    private val englishBridgeWords = setOf(
        "the", "to", "in", "on", "of", "for", "and", "or", "with",
        "is", "are", "be", "at", "by", "as", "from", "a", "an",
        "no", "so", "go", "do", "up", "my", "we", "me", "us", "he", "it"
    )
    private val vietnameseNgangSyllableRegex = Regex(
        "^(?:ngh|ng|nh|ch|gh|gi|kh|ph|qu|th|tr|[bcdghklmnpqrstvx])?" +
            "(?:ieu|oai|uoi|uya|uye|ai|ao|au|ay|eo|ia|ie|oa|oe|oi|oo|ua|ue|ui|uo|uy|ye|[aeiouy])" +
            "(?:ch|ng|nh|[cmnpt])?$"
    )
    private val vowelEndsWithGlideRegex = Regex(".*(?:ai|ao|au|ay|eo|oi|ui|uy|ia|ua)$")

    /**
     * Tokenizes [text] into alternating word (`[\\p{L}\\p{N}']+`) and separator chunks
     * preserving exact indices for lossless reconstruction.
     */
    fun tokenize(text: String): List<TextToken> {
        if (text.isEmpty()) return emptyList()
        val result = mutableListOf<TextToken>()
        var i = 0
        while (i < text.length) {
            val isWordStart = isWordChar(text[i])
            val start = i
            i++
            while (i < text.length && isWordChar(text[i]) == isWordStart) {
                i++
            }
            result.add(
                TextToken(
                    text = text.substring(start, i),
                    start = start,
                    end = i,
                    isWord = isWordStart
                )
            )
        }
        return result
    }

    private fun isWordChar(c: Char): Boolean {
        return c.isLetterOrDigit() || c == '\''
    }

    /**
     * Returns true if [lower] conforms to a plausible unaccented (ngang-tone) Vietnamese
     * syllable so isolated occurrences like `"can"`, `"to"`, `"in"`, `"the"`, `"nam"`, `"me"`
     * are NOT mistakenly treated as English inside a Vietnamese sentence.
     */
    fun isLikelyVietnameseNgangWord(lower: String): Boolean {
        if (lower.isEmpty() || lower.length > 7) return false
        for (c in lower) {
            if (c !in 'a'..'z') return false
            if (c == 'f' || c == 'j' || c == 'w' || c == 'z') return false
        }
        if (englishStartClusterRegex.matches(lower)) return false
        if (!vietnameseNgangSyllableRegex.matches(lower)) return false

        // Reject phonotactically impossible coda after open-glide nuclei (e.g. "wait", "out", "boycott")
        val hasStopOrNasalCoda = lower.endsWith("c") ||
            lower.endsWith("ch") ||
            lower.endsWith("p") ||
            lower.endsWith("t") ||
            lower.endsWith("m") ||
            lower.endsWith("n") ||
            lower.endsWith("ng") ||
            lower.endsWith("nh")

        if (hasStopOrNasalCoda) {
            val stripped = when {
                lower.endsWith("ch") || lower.endsWith("ng") || lower.endsWith("nh") -> lower.dropLast(2)
                else -> lower.dropLast(1)
            }
            if (vowelEndsWithGlideRegex.matches(stripped)) return false
        }
        return true
    }

    /**
     * Classifies which word tokens in [tokens] are English using dictionary membership
     * and bidirectional neighbor propagation for ambiguous homographs (`"in"`, `"the"`, `"on"`, `"can"`).
     */
    fun classifyTokens(
        tokens: List<TextToken>,
        dictionaryLookup: (String) -> Boolean
    ): BooleanArray {
        val n = tokens.size
        val isEnglish = BooleanArray(n)
        val isAmbiguous = BooleanArray(n)
        val lowerWords = arrayOfNulls<String>(n)
        val queue = ArrayDeque<Int>()

        for (i in tokens.indices) {
            val tok = tokens[i]
            if (!tok.isWord) continue
            if (!asciiWordRegex.matches(tok.text)) continue

            val lower = tok.text.lowercase()
            if (lower.length < 2) continue
            lowerWords[i] = lower

            val inDict = dictionaryLookup(lower)
            if (!inDict) continue

            if (isLikelyVietnameseNgangWord(lower)) {
                isAmbiguous[i] = true
            } else {
                isEnglish[i] = true
                queue.addLast(i)
            }
        }

        if (queue.isEmpty()) return isEnglish

        // Precompute immediate previous and next word indices in O(T) respecting sentence-break punctuation.
        val prevWordIdx = IntArray(n) { -1 }
        val nextWordIdx = IntArray(n) { -1 }
        var lastWord = -1
        for (i in 0 until n) {
            val tok = tokens[i]
            if (tok.isWord) {
                prevWordIdx[i] = lastWord
                lastWord = i
            } else if (isSentenceBreakToken(tok.text)) {
                lastWord = -1
            }
        }
        var nextWord = -1
        for (i in n - 1 downTo 0) {
            val tok = tokens[i]
            if (tok.isWord) {
                nextWordIdx[i] = nextWord
                nextWord = i
            } else if (isSentenceBreakToken(tok.text)) {
                nextWord = -1
            }
        }

        // O(T) BFS propagation: promote only sandwiched ambiguous tokens or true English bridge words
        // so Vietnamese ngang words like "cho", "hay", "ong", "nam" adjacent to an English name stay Vietnamese.
        fun tryPromote(candIdx: Int) {
            if (candIdx < 0 || !isAmbiguous[candIdx] || isEnglish[candIdx]) return
            val prevIdx = prevWordIdx[candIdx]
            val nextIdx = nextWordIdx[candIdx]
            val prevIsEn = prevIdx >= 0 && isEnglish[prevIdx]
            val nextIsEn = nextIdx >= 0 && isEnglish[nextIdx]
            val lower = lowerWords[candIdx] ?: return
            val shouldPromote = (prevIsEn && nextIsEn) ||
                ((prevIsEn || nextIsEn) && lower in englishBridgeWords)
            if (shouldPromote) {
                isEnglish[candIdx] = true
                queue.addLast(candIdx)
            }
        }

        while (queue.isNotEmpty()) {
            val idx = queue.removeFirst()
            tryPromote(prevWordIdx[idx])
            tryPromote(nextWordIdx[idx])
        }

        return isEnglish
    }

    private fun isSentenceBreakToken(text: String): Boolean {
        for (ch in text) {
            if (ch == '.' || ch == '!' || ch == '?' || ch == '\n') return true
        }
        return false
    }

    /**
     * Splits [text] into segments for Dual-Engine Routing:
     * - Long contiguous English runs (`>= minEnglishWords` words AND `>= 2` unambiguous English words)
     *   are tagged `isEnglish = true` so KittenTTS can read them in native English.
     * - Everything else stays `isEnglish = false` so the primary Vietnamese voice reads it smoothly.
     */
    fun splitForDualEngine(
        text: String,
        dictionaryLookup: (String) -> Boolean,
        minEnglishWords: Int = 4
    ): List<SpeechSegment> {
        if (text.isBlank()) return emptyList()
        val tokens = tokenize(text)
        if (tokens.isEmpty()) return listOf(SpeechSegment(text, isEnglish = false))

        val isEn = classifyTokens(tokens, dictionaryLookup)

        // Identify candidate contiguous English token ranges
        val englishSpanFlags = BooleanArray(tokens.size)
        var i = 0
        while (i < tokens.size) {
            if (!tokens[i].isWord || !isEn[i]) {
                i++
                continue
            }
            val spanStart = i
            var spanEnd = i
            var wordCount = 0
            var unambiguousCount = 0

            var j = i
            while (j < tokens.size) {
                val tok = tokens[j]
                if (tok.isWord) {
                    if (isEn[j]) {
                        wordCount++
                        if (!isLikelyVietnameseNgangWord(tok.text.lowercase())) {
                            unambiguousCount++
                        }
                        spanEnd = j
                        j++
                    } else {
                        break
                    }
                } else {
                    // Allow light inline separators within an English clause
                    if (tok.text.any { it == '.' || it == '!' || it == '?' || it == '\n' }) {
                        break
                    }
                    j++
                }
            }

            if (wordCount >= minEnglishWords && unambiguousCount >= 2) {
                for (k in spanStart..spanEnd) {
                    englishSpanFlags[k] = true
                }
            }
            i = spanEnd + 1
        }

        // Merge consecutive tokens sharing the same isEnglish flag
        val segments = mutableListOf<SpeechSegment>()
        val sb = StringBuilder()
        var currentFlag = englishSpanFlags[0]
        for (idx in tokens.indices) {
            val tok = tokens[idx]
            val flag = if (tok.isWord) englishSpanFlags[idx] else currentFlag
            if (flag != currentFlag && sb.isNotEmpty()) {
                val segText = sb.toString().trim()
                if (segText.isNotEmpty()) {
                    segments.add(SpeechSegment(segText, currentFlag))
                }
                sb.clear()
                currentFlag = flag
            }
            sb.append(tok.text)
        }
        val tail = sb.toString().trim()
        if (tail.isNotEmpty()) {
            segments.add(SpeechSegment(tail, currentFlag))
        }

        return segments
    }
}
