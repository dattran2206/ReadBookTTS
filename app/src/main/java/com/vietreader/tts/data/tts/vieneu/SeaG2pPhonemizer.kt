package com.vietreader.tts.data.tts.vieneu

import java.text.Normalizer
import kotlin.math.min

/**
 * Pure-Kotlin Vietnamese–English G2P & pre-normalizer matching `pnnbao97/sea-g2p` (`src/g2p/mod.rs`).
 * Converts raw mixed Vietnamese/English text into IPA phoneme strings with stress marks and
 * Vietnamese tone digits (`1..6`) expected by VieNeu-TTS v3 Turbo.
 */
class SeaG2pPhonemizer(private val dict: SeaG2pDict) {

    companion object {
        private const val VI_ACCENTS =
            "àáảãạăằắẳẵặâầấẩẫậèéẻẽẹêềếểễệìíỉĩịòóỏõọôồốổỗộơờớởỡợùúủũụưừứửữựỳýỷỹỵđ"

        private const val VOWELS =
            "aeiouyàáảãạăằắẳẵặâầấẩẫậèéẻẽẹêềếểễệìíỉĩịòóỏõọôồốổỗộơờớởỡợùúủũụưừứửữựỳýỷỹỵ"

        private val RE_TOKEN = Regex(
            "(?i)(<en>.*?</en>)|([\\p{L}\\p{N}_]+(?:['’][\\p{L}\\p{N}_]+)*)|([^\\p{L}\\p{N}_\\s])"
        )
        private val RE_TAG_CONTENT = Regex(
            "([\\p{L}\\p{N}_]+(?:['’][\\p{L}\\p{N}_]+)*)|([^\\p{L}\\p{N}_\\s])"
        )
        private val RE_TAG_STRIP = Regex("(?i)</?en>")
        private val RE_WHITESPACE = Regex("\\s+")
        private val RE_ROMAN_CHAPTER = Regex(
            "(?i)\\b(chương|phần|mục|tập|quyển|bài|hồi|cấp|giai đoạn|thế kỷ|lần)\\s+(XX|XIX|XVIII|XVII|XVI|XV|XIV|XIII|XII|XI|X|IX|VIII|VII|VI|V|IV|III|II|I)\\b"
        )
        private val RE_CLAUSE_DASH = Regex("(?<=[\\p{L}\\p{N}])\\s+[—–-]\\s+(?=[\\p{L}\\p{N}])")
        private val RE_TIME = Regex("\\b([01]?\\d|2[0-3]):([0-5]\\d)(?::([0-5]\\d))?\\b")
        private val RE_PERCENT = Regex("(\\d+(?:[.,]\\d+)?)\\s*%")
        private val RE_DECIMAL = Regex("(?<!\\d)(\\d{1,9})[.,](\\d{1,4})(?!\\d)")
        private val RE_INT = Regex("(?<!\\d)(\\d{1,9})(?!\\d)")

        private val DIGITS_VI = arrayOf(
            "không", "một", "hai", "ba", "bốn", "năm", "sáu", "bảy", "tám", "chín"
        )

        private val ROMAN_VALUES = mapOf(
            "I" to 1, "II" to 2, "III" to 3, "IV" to 4, "V" to 5,
            "VI" to 6, "VII" to 7, "VIII" to 8, "IX" to 9, "X" to 10,
            "XI" to 11, "XII" to 12, "XIII" to 13, "XIV" to 14, "XV" to 15,
            "XVI" to 16, "XVII" to 17, "XVIII" to 18, "XIX" to 19, "XX" to 20
        )

        internal fun intToVietnamese(n: Long): String {
            if (n < 0L) return "âm " + intToVietnamese(-n)
            if (n == 0L) return "không"
            if (n < 10L) return DIGITS_VI[n.toInt()]

            val parts = ArrayList<String>()
            val billions = n / 1_000_000_000L
            val millions = (n % 1_000_000_000L) / 1_000_000L
            val thousands = (n % 1_000_000L) / 1_000L
            val remainder = (n % 1_000L).toInt()

            if (billions > 0L) {
                parts.add("${intToVietnamese(billions)} tỷ")
            }
            if (millions > 0L) {
                val str = if (parts.isEmpty()) readThreeDigits(millions.toInt(), full = false) else readThreeDigits(millions.toInt(), full = true)
                parts.add("$str triệu")
            }
            if (thousands > 0L) {
                val str = if (parts.isEmpty()) readThreeDigits(thousands.toInt(), full = false) else readThreeDigits(thousands.toInt(), full = true)
                parts.add("$str nghìn")
            }
            if (remainder > 0) {
                val str = if (parts.isEmpty()) readThreeDigits(remainder, full = false) else readThreeDigits(remainder, full = true)
                parts.add(str)
            }
            return parts.joinToString(" ")
        }

        private fun readThreeDigits(n: Int, full: Boolean): String {
            val h = n / 100
            val t = (n % 100) / 10
            val u = n % 10
            val sb = StringBuilder()

            if (h > 0 || full) {
                sb.append(DIGITS_VI[h]).append(" trăm")
            }
            if (t > 1) {
                if (sb.isNotEmpty()) sb.append(' ')
                sb.append(DIGITS_VI[t]).append(" mươi")
                if (u == 1) sb.append(" mốt")
                else if (u == 4) sb.append(" tư")
                else if (u == 5) sb.append(" lăm")
                else if (u > 0) sb.append(' ').append(DIGITS_VI[u])
            } else if (t == 1) {
                if (sb.isNotEmpty()) sb.append(' ')
                sb.append("mười")
                if (u == 5) sb.append(" lăm")
                else if (u > 0) sb.append(' ').append(DIGITS_VI[u])
            } else if (u > 0) {
                if (sb.isNotEmpty()) sb.append(" lẻ ")
                sb.append(DIGITS_VI[u])
            }
            return sb.toString()
        }

        internal fun normalizeForG2p(raw: String): String {
            var s = if (Normalizer.isNormalized(raw, Normalizer.Form.NFC)) {
                raw
            } else {
                Normalizer.normalize(raw, Normalizer.Form.NFC)
            }
            s = s.replace('\u2019', '\'').replace('\u2018', '\'')
            s = RE_WHITESPACE.replace(s, " ").trim()
            if (s.isEmpty()) return ""

            // Isolated clause dashes between words act as soft comma pauses in speech
            s = RE_CLAUSE_DASH.replace(s, ", ")

            // Roman numerals following Vietnamese section labels
            s = RE_ROMAN_CHAPTER.replace(s) { m ->
                val prefix = m.groupValues[1]
                val roman = m.groupValues[2].uppercase()
                val num = ROMAN_VALUES[roman]
                if (num != null) "$prefix ${intToVietnamese(num.toLong())}" else m.value
            }

            // Times HH:MM[:SS]
            s = RE_TIME.replace(s) { m ->
                val h = m.groupValues[1].toLongOrNull() ?: return@replace m.value
                val min = m.groupValues[2].toLongOrNull() ?: return@replace m.value
                val sec = m.groupValues[3].toLongOrNull()
                if (sec != null) {
                    "${intToVietnamese(h)} giờ ${intToVietnamese(min)} phút ${intToVietnamese(sec)} giây"
                } else {
                    "${intToVietnamese(h)} giờ ${intToVietnamese(min)} phút"
                }
            }

            // Percentages
            s = RE_PERCENT.replace(s) { m ->
                "${m.groupValues[1]} phần trăm"
            }

            // Decimals (3,5 or 3.5 -> ba phẩy năm)
            s = RE_DECIMAL.replace(s) { m ->
                val whole = m.groupValues[1].toLongOrNull() ?: return@replace m.value
                val fracRaw = m.groupValues[2]
                val sepWord = if (m.value.contains(',')) "phẩy" else "chấm"
                val fracWords = if (fracRaw.length >= 2 && fracRaw.startsWith('0')) {
                    fracRaw.map { ch -> DIGITS_VI[ch - '0'] }.joinToString(" ")
                } else {
                    fracRaw.toLongOrNull()?.let { intToVietnamese(it) } ?: fracRaw
                }
                "${intToVietnamese(whole)} $sepWord $fracWords"
            }

            // Plain integers (preserving leading zeros for multi-digit codes/phones >= 3 digits starting with 0)
            s = RE_INT.replace(s) { m ->
                val rawNum = m.groupValues[1]
                if (rawNum.length > 1 && rawNum.startsWith('0')) {
                    rawNum.map { ch -> DIGITS_VI[ch - '0'] }.joinToString(" ")
                } else {
                    rawNum.toLongOrNull()?.let { intToVietnamese(it) } ?: rawNum
                }
            }

            return puncNorm(s)
        }

        internal fun puncNorm(text: String): String {
            val trimmed = text.trim()
            if (trimmed.isEmpty()) return ""
            val wordCount = trimmed.split(RE_WHITESPACE).count { it.any { c -> c.isLetterOrDigit() } }
            val strippedClosing = trimmed.trimEnd('”', '"', '’', '\'', ')', ']', '}', '»', '›', '」', '』')
            val effectiveLast = strippedClosing.lastOrNull() ?: trimmed.last()
            return when {
                effectiveLast in ".!?…" -> trimmed
                effectiveLast in ",;:" -> {
                    if (wordCount < 5) {
                        val trailing = trimmed.substring(strippedClosing.length)
                        strippedClosing.dropLast(1).trimEnd() + "." + trailing
                    } else {
                        trimmed
                    }
                }
                else -> "$trimmed."
            }
        }

        private fun hasVowelAndConsonant(s: String): Boolean {
            var hasV = false
            var hasC = false
            for (c in s) {
                val lc = c.lowercaseChar()
                if (VOWELS.indexOf(lc) >= 0) {
                    hasV = true
                } else if (lc.isLetter()) {
                    hasC = true
                }
                if (hasV && hasC) return true
            }
            return false
        }

        private fun mapPunct(s: String): String? {
            if (s.length != 1) return null
            return when (s[0]) {
                ',' -> ","
                '.' -> "."
                '!' -> "!"
                '?' -> "?"
                ';', ':' -> ","
                '\u2026', '\u2025', '\u2024' -> "."
                else -> null
            }
        }

        private fun isStopPunct(t: Token): Boolean {
            if (t.content.length != 1) return false
            return t.content[0] in ".!?;:()[]{}"
        }
    }

    private data class Token(
        var lang: String,
        val content: String,
        val phone: String?,
        val isExplicitEn: Boolean
    )

    private val lock = Any()
    private val mergedCache = object : LinkedHashMap<String, String>(2048, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean = size > 4096
    }
    private val commonCache = object : LinkedHashMap<String, Pair<String, String>>(1024, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Pair<String, String>>?): Boolean = size > 2048
    }
    private val missingMerged = HashSet<String>(1024)
    private val missingCommon = HashSet<String>(1024)
    private val segmentationCache = object : LinkedHashMap<String, String?>(512, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String?>?): Boolean = size > 2048
    }

    private fun cachedLookupMerged(word: String): String? {
        synchronized(lock) {
            mergedCache[word]?.let { return it }
            if (word in missingMerged) return null
        }
        val looked = dict.lookupMerged(word)
        synchronized(lock) {
            if (looked != null) {
                mergedCache[word] = looked
            } else if (missingMerged.size < 50_000) {
                missingMerged.add(word)
            }
        }
        return looked
    }

    private fun cachedLookupCommon(word: String): Pair<String, String>? {
        synchronized(lock) {
            commonCache[word]?.let { return it }
            if (word in missingCommon) return null
        }
        val looked = dict.lookupCommon(word)
        synchronized(lock) {
            if (looked != null) {
                commonCache[word] = looked
            } else if (missingCommon.size < 50_000) {
                missingCommon.add(word)
            }
        }
        return looked
    }

    fun normalizeAndPhonemize(rawText: String): String {
        val norm = normalizeForG2p(rawText)
        if (norm.isEmpty()) return ""
        return phonemizeNormalized(norm)
    }

    fun phonemizeNormalized(text: String): String {
        val cleanedText = if (text.contains('\u2019') || text.contains('\u2018')) {
            text.replace('\u2019', '\'').replace('\u2018', '\'')
        } else {
            text
        }
        val tokens = ArrayList<Token>()

        for (cap in RE_TOKEN.findAll(cleanedText)) {
            val enTag = cap.groups[1]
            val wordGroup = cap.groups[2]
            val punctGroup = cap.groups[3]

            if (enTag != null) {
                val content = RE_TAG_STRIP.replace(enTag.value, "").trim()
                for (scall in RE_TAG_CONTENT.findAll(content)) {
                    val sw = scall.groups[1]
                    val sp = scall.groups[2]
                    if (sw != null) {
                        val word = sw.value
                        val lw = word.lowercase()
                        var phoneVal: String? = null
                        val merged = cachedLookupMerged(lw)
                        if (merged != null) {
                            phoneVal = merged.replace("<en>", "").trim()
                        } else {
                            val common = cachedLookupCommon(lw)
                            if (common != null && common.second.isNotEmpty()) {
                                phoneVal = common.second.replace("<en>", "").trim()
                            }
                        }
                        tokens.add(Token(lang = "en", content = word, phone = phoneVal, isExplicitEn = true))
                    } else if (sp != null) {
                        tokens.add(Token(lang = "punct", content = sp.value, phone = sp.value, isExplicitEn = true))
                    }
                }
            } else if (wordGroup != null) {
                val rawWord = wordGroup.value
                val lw = rawWord.lowercase()
                val merged = cachedLookupMerged(lw)
                if (merged != null) {
                    val lang = if (merged.contains("<en>")) "en" else "vi"
                    tokens.add(
                        Token(
                            lang = lang,
                            content = rawWord,
                            phone = merged.replace("<en>", "").trim(),
                            isExplicitEn = false
                        )
                    )
                } else {
                    val common = cachedLookupCommon(lw)
                    if (common != null) {
                        val encodedPair = "\u001F${common.first.trim()}\u001F${common.second.replace("<en>", "").trim()}\u001F"
                        tokens.add(Token(lang = "common", content = rawWord, phone = encodedPair, isExplicitEn = false))
                    } else {
                        val hasViAccent = lw.any { VI_ACCENTS.indexOf(it) >= 0 }
                        tokens.add(
                            Token(
                                lang = if (hasViAccent) "vi" else "en",
                                content = rawWord,
                                phone = null,
                                isExplicitEn = false
                            )
                        )
                    }
                }
            } else if (punctGroup != null) {
                tokens.add(Token(lang = "punct", content = punctGroup.value, phone = punctGroup.value, isExplicitEn = false))
            }
        }

        propagateLanguage(tokens)

        val result = ArrayList<String>(tokens.size)
        for (t in tokens) {
            if (t.lang == "punct") {
                mapPunct(t.content)?.let { result.add(it) }
                continue
            }

            val p = t.phone
            val phone = if (p != null) {
                if (p.startsWith('\u001F') && p.endsWith('\u001F')) {
                    val inner = p.substring(1, p.length - 1)
                    val sep = inner.indexOf('\u001F').let { if (it >= 0) it else inner.length }
                    if (t.lang == "en") {
                        val enVal = if (sep + 1 <= inner.length) inner.substring(sep + 1) else ""
                        if (t.content.equals("a", ignoreCase = true) && !t.isExplicitEn) "ɐ" else enVal
                    } else {
                        inner.substring(0, sep)
                    }
                } else {
                    if (t.lang == "en" && t.content.equals("a", ignoreCase = true) && !t.isExplicitEn) "ɐ" else p
                }
            } else {
                val lw = t.content.lowercase()
                segmentOov(lw, t.lang) ?: charFallback(t.content, t.lang)
            }
            val trimmed = phone.trim()
            if (trimmed.isNotEmpty()) {
                result.add(trimmed)
            }
        }

        var joined = result.joinToString(" ")
            .replace(" .", ".")
            .replace(" ,", ",")
            .replace(" !", "!")
            .replace(" ?", "?")
            .replace(" ;", ";")
            .replace(" :", ":")
        while (joined.contains("..")) joined = joined.replace("..", ".")
        while (joined.contains(",,")) joined = joined.replace(",,", ",")
        return joined
    }

    private fun propagateLanguage(tokens: List<Token>) {
        val n = tokens.size
        val defaultLang = if (tokens.any { it.lang == "vi" }) "vi" else "en"
        var i = 0
        while (i < n) {
            if (tokens[i].lang == "common") {
                val start = i
                while (i < n && tokens[i].lang == "common") i++
                val end = i - 1

                var leftAnchor: String? = null
                var leftDist = 999
                var d = 0
                for (l in (start - 1) downTo 0) {
                    if (isStopPunct(tokens[l])) break
                    if (tokens[l].lang == "punct") continue
                    d++
                    if (tokens[l].lang == "vi" || tokens[l].lang == "en") {
                        leftAnchor = tokens[l].lang
                        leftDist = d
                        break
                    }
                }

                var rightAnchor: String? = null
                var rightDist = 999
                d = 0
                for (r in (end + 1) until n) {
                    if (isStopPunct(tokens[r])) break
                    if (tokens[r].lang == "punct") continue
                    d++
                    if (tokens[r].lang == "vi" || tokens[r].lang == "en") {
                        rightAnchor = tokens[r].lang
                        rightDist = d
                        break
                    }
                }

                val finalLang = when {
                    leftAnchor != null && rightAnchor != null -> when {
                        rightDist < leftDist -> rightAnchor
                        leftDist < rightDist -> leftAnchor
                        else -> {
                            val runIsBareLetters = (start..end).all { k -> tokens[k].content.length == 1 }
                            if (!runIsBareLetters && (leftAnchor == "en" || rightAnchor == "en")) {
                                "en"
                            } else {
                                rightAnchor
                            }
                        }
                    }
                    leftAnchor != null -> leftAnchor
                    rightAnchor != null -> rightAnchor
                    else -> defaultLang
                }

                for (idx in start..end) {
                    tokens[idx].lang = finalLang
                }
            } else {
                i++
            }
        }
    }

    private fun resolveSegmentPhone(segment: String, lang: String): String? {
        val lw = segment.lowercase()
        cachedLookupMerged(lw)?.let { return it.replace("<en>", "").trim() }
        cachedLookupCommon(lw)?.let { (vi, en) ->
            return if (lang == "en" && en.isNotEmpty()) {
                en.replace("<en>", "").trim()
            } else if (vi.isNotEmpty()) {
                vi.trim()
            } else {
                en.replace("<en>", "").trim()
            }
        }
        return null
    }

    private fun segmentOov(word: String, lang: String): String? {
        val cacheKey = "${word}_$lang"
        synchronized(lock) {
            if (segmentationCache.containsKey(cacheKey)) {
                return segmentationCache[cacheKey]
            }
        }

        val junkCost = 4
        val n = word.length
        val bestCost = IntArray(n + 1) { Int.MAX_VALUE }
        val prevIdx = IntArray(n + 1) { -1 }
        val bestSegLen = IntArray(n + 1)
        val bestPhone = arrayOfNulls<String>(n + 1)
        bestCost[0] = 0

        for (i in 0 until n) {
            val baseCost = bestCost[i]
            if (baseCost == Int.MAX_VALUE) continue
            for (j in (i + 1)..n) {
                val segment = word.substring(i, j)
                val segLen = j - i
                var phone: String? = null
                var cost = 1

                if (hasVowelAndConsonant(segment)) {
                    val p = resolveSegmentPhone(segment, lang)
                    if (p != null) {
                        val primary = p.count { it == 'ˈ' }
                        val total = primary + p.count { it == 'ˌ' }
                        if ((segLen <= 4 && total >= 2) || primary >= 2) {
                            cost = junkCost + segLen
                        }
                        phone = p
                    }
                }
                if (phone == null && segLen <= 3) {
                    val spelled = charFallback(segment, lang)
                    if (spelled.trim().isNotEmpty()) {
                        phone = spelled
                        cost = junkCost + segLen
                    }
                }
                if (phone == null) continue

                val candCost = baseCost + cost
                val existingCost = bestCost[j]
                // Ties break by strictly longer final segment length (O(1)): if equal, prefix i == prevIdx[j] is identical.
                if (candCost < existingCost || (candCost == existingCost && segLen > bestSegLen[j])) {
                    bestCost[j] = candCost
                    prevIdx[j] = i
                    bestSegLen[j] = segLen
                    bestPhone[j] = phone
                }
            }
        }

        val result = if (bestCost[n] == Int.MAX_VALUE) {
            null
        } else {
            val phonesRev = ArrayList<String>(n)
            var cur = n
            while (cur > 0) {
                val p = bestPhone[cur] ?: break
                phonesRev.add(p)
                cur = prevIdx[cur]
            }
            phonesRev.asReversed().joinToString(" ")
        }
        synchronized(lock) {
            segmentationCache[cacheKey] = result
        }
        return result
    }

    private fun charFallback(content: String, lang: String): String {
        val sb = StringBuilder()
        for (c in content) {
            val cl = c.lowercaseChar().toString()
            val merged = cachedLookupMerged(cl)
            val resolved = if (merged != null) {
                merged.replace("<en>", "").trim()
            } else {
                val common = cachedLookupCommon(cl)
                if (common != null) {
                    val chosen = if (lang == "en" && common.second.isNotEmpty()) {
                        common.second
                    } else if (common.first.isNotEmpty()) {
                        common.first
                    } else {
                        common.second
                    }
                    chosen.replace("<en>", "").trim()
                } else {
                    cl
                }
            }
            sb.append(resolved)
        }
        return sb.toString()
    }
}
