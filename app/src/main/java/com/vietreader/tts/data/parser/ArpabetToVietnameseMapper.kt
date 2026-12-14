package com.vietreader.tts.data.parser

/**
 * Pure-Kotlin ARPAbet-to-Vietnamese syllabic phonetic mapper.
 *
 * Converts CMUdict ARPAbet phoneme sequences (e.g. `"K AH0 M P Y UW1 T ER0"`)
 * into clean, pronounceable Vietnamese syllables (`"cơm piu tơ"`) so Vietnamese
 * VITS/Piper TTS models pronounce unseen English words smoothly without
 * dropping characters or reverting to letter-by-letter spelling.
 */
object ArpabetToVietnameseMapper {

    private data class ParsedPhoneme(
        val code: String,
        val stress: Int,
        val isVowel: Boolean
    )

    private val vowelCodes = setOf(
        "AA", "AE", "AH", "AO", "AW", "AY",
        "EH", "ER", "EY", "IH", "IY",
        "OW", "OY", "UH", "UW"
    )

    private val validTwoConsonantOnsets = setOf(
        "BL", "BR", "CH", "CL", "CR", "DH", "DR",
        "FL", "FR", "GL", "GR", "JH", "KL", "KR",
        "KW", "NG", "PL", "PR", "SH", "SK", "SL",
        "SM", "SN", "SP", "ST", "SW", "TH", "TR",
        "TW", "ZH"
    )

    private val validThreeConsonantOnsets = setOf(
        "SKR", "SKW", "SPL", "SPR", "STR", "THR"
    )

    private val whitespaceRegex = Regex("\\s+")
    private val trailingExtraCodaSet = setOf("S", "Z", "CH", "JH", "SH")
    private val absorbableCodaSet = setOf(
        "M", "N", "NG", "P", "B", "T", "D", "K", "G",
        "L", "R", "S", "Z", "F", "V", "CH", "SH", "JH", "TH", "DH"
    )
    private val frontVowelChars = setOf(
        'i', 'í', 'ì', 'ỉ', 'ĩ', 'ị',
        'y', 'ý', 'ỳ',
        'e', 'é', 'è', 'ẻ', 'ẽ', 'ẹ',
        'ê', 'ế', 'ề', 'ể', 'ễ', 'ệ'
    )

    /**
     * Converts a space-separated ARPAbet string into Vietnamese phonetic syllables.
     */
    fun convert(arpabet: String): String {
        val rawTokens = arpabet.trim().split(whitespaceRegex).filter { it.isNotEmpty() }
        if (rawTokens.isEmpty()) return ""

        val phonemes = rawTokens.map { tok ->
            val last = tok.last()
            if (last in '0'..'2') {
                val base = tok.substring(0, tok.length - 1)
                ParsedPhoneme(base, last - '0', base in vowelCodes)
            } else {
                ParsedPhoneme(tok, -1, tok in vowelCodes)
            }
        }

        val vowelIndices = phonemes.indices.filter { phonemes[it].isVowel }
        if (vowelIndices.isEmpty()) {
            return mapFallbackConsonants(phonemes)
        }

        val syllables = mutableListOf<String>()

        var cursor = 0
        for (vPosIdx in vowelIndices.indices) {
            val vIdx = vowelIndices[vPosIdx]
            val onset = phonemes.subList(cursor, vIdx)
            val vowel = phonemes[vIdx]

            val nextVIdx = vowelIndices.getOrNull(vPosIdx + 1)
            val codaEnd: Int
            if (nextVIdx == null) {
                codaEnd = phonemes.size
            } else {
                val interCount = nextVIdx - (vIdx + 1)
                val splitOffset = chooseOnsetSplit(phonemes, vIdx + 1, nextVIdx)
                codaEnd = vIdx + 1 + (interCount - splitOffset).coerceAtLeast(0)
            }

            val coda = phonemes.subList(vIdx + 1, codaEnd)
            cursor = codaEnd

            appendMappedSyllable(
                onset = onset,
                vowel = vowel,
                coda = coda,
                isLastSyllable = (nextVIdx == null),
                out = syllables
            )
        }

        return syllables
            .filter { it.isNotBlank() }
            .joinToString(" ")
            .replace(whitespaceRegex, " ")
            .trim()
    }

    private fun chooseOnsetSplit(
        phonemes: List<ParsedPhoneme>,
        start: Int,
        end: Int
    ): Int {
        val len = end - start
        if (len <= 0) return 0
        if (len == 1) return 1
        if (len >= 3) {
            val tri = "${phonemes[end - 3].code}${phonemes[end - 2].code}${phonemes[end - 1].code}"
            if (tri in validThreeConsonantOnsets) return 3
        }
        val di = "${phonemes[end - 2].code}${phonemes[end - 1].code}"
        if (di in validTwoConsonantOnsets) return 2
        return 1
    }

    private fun appendMappedSyllable(
        onset: List<ParsedPhoneme>,
        vowel: ParsedPhoneme,
        coda: List<ParsedPhoneme>,
        isLastSyllable: Boolean,
        out: MutableList<String>
    ) {
        val workingOnset = onset.toMutableList()

        // Split leading S + consonant(s) into "xì" + remaining onset (e.g. ST -> "xì t...", SKR -> "xì cờ r...")
        if (workingOnset.size >= 2 && workingOnset[0].code == "S") {
            out.add("xì")
            workingOnset.removeAt(0)
        }

        // Handle "Y" glide into UW ("iu") or liquid/labial cluster before vowel
        var hasYGlide = false
        if (workingOnset.isNotEmpty() && workingOnset.last().code == "Y" && vowel.code == "UW") {
            hasYGlide = true
            workingOnset.removeAt(workingOnset.lastIndex)
        }

        var wGlide = false
        if (workingOnset.isNotEmpty() && workingOnset.last().code == "W") {
            wGlide = true
            workingOnset.removeAt(workingOnset.lastIndex)
        }

        // Split C + L/R (except TR which Vietnamese natively supports) into Cờ + L/R
        if (workingOnset.size >= 2) {
            val c0 = workingOnset[0].code
            val c1 = workingOnset[1].code
            if ((c1 == "L" || c1 == "R") && !(c0 == "T" && c1 == "R")) {
                out.add(mapStandaloneConsonant(c0))
                workingOnset.removeAt(0)
            } else if (workingOnset.size >= 3) {
                while (workingOnset.size > 1) {
                    out.add(mapStandaloneConsonant(workingOnset.removeAt(0).code))
                }
            }
        }

        // Check trailing coda consonants that cannot form a single Vietnamese coda
        val extraTrailing = mutableListOf<String>()
        var mainCodaCode: String? = null
        if (coda.isNotEmpty()) {
            val firstCoda = coda[0].code
            if (coda.size == 1) {
                if (isVietnameseCodaOrAbsorbable(firstCoda)) {
                    mainCodaCode = firstCoda
                } else if (isLastSyllable) {
                    extraTrailing.add(mapStandaloneConsonant(firstCoda))
                }
            } else {
                // Multi-consonant coda: keep first if it's a valid nasal/liquid/stop, drop/emit trailing
                if (isVietnameseCodaOrAbsorbable(firstCoda)) {
                    mainCodaCode = firstCoda
                    val second = coda[1].code
                    if (isLastSyllable && second in trailingExtraCodaSet) {
                        extraTrailing.add(mapStandaloneConsonant(second))
                    }
                } else if (isLastSyllable) {
                    extraTrailing.add(mapStandaloneConsonant(firstCoda))
                }
            }
        }

        val rime = mapRime(
            vowel = vowel,
            codaCode = mainCodaCode,
            hasYGlide = hasYGlide,
            hasWGlide = wGlide
        )

        val onsetStr = mapOnsetForRime(workingOnset, rime)
        val syllable = "$onsetStr$rime"
        if (syllable.isNotBlank()) {
            out.add(syllable)
        }
        out.addAll(extraTrailing)
    }

    private fun isVietnameseCodaOrAbsorbable(code: String): Boolean {
        return code in absorbableCodaSet
    }

    private fun mapStandaloneConsonant(code: String): String {
        return when (code) {
            "P" -> "pờ"
            "B" -> "bờ"
            "T" -> "tờ"
            "D" -> "đờ"
            "K" -> "cờ"
            "G" -> "gờ"
            "F" -> "phờ"
            "V" -> "vờ"
            "S" -> "xì"
            "Z" -> "dờ"
            "SH" -> "sờ"
            "ZH" -> "giờ"
            "CH" -> "chờ"
            "JH" -> "giờ"
            "TH" -> "thờ"
            "DH" -> "đờ"
            "M" -> "mờ"
            "N" -> "nờ"
            "NG" -> "ngờ"
            "L" -> "lờ"
            "R" -> "rờ"
            "HH" -> "hờ"
            else -> ""
        }
    }

    private fun mapOnsetForRime(onset: List<ParsedPhoneme>, rime: String): String {
        if (onset.isEmpty()) return ""
        if (onset.size >= 2) {
            val pair = "${onset[0].code}${onset[1].code}"
            when (pair) {
                "TR" -> return "tr"
                "KW" -> return "qu"
            }
        }
        val c = onset.last().code
        val firstRimeChar = rime.firstOrNull() ?: 'a'
        val isFrontVowel = firstRimeChar in frontVowelChars
        return when (c) {
            "P" -> "p"
            "B" -> "b"
            "T" -> "t"
            "D" -> "đ"
            "K" -> if (isFrontVowel) "k" else "c"
            "G" -> if (isFrontVowel) "gh" else "g"
            "F" -> "ph"
            "V" -> "v"
            "TH" -> "th"
            "DH" -> "đ"
            "S" -> "x"
            "SH" -> "s"
            "Z" -> "d"
            "ZH" -> "gi"
            "CH" -> "ch"
            "JH" -> "gi"
            "HH" -> "h"
            "M" -> "m"
            "N" -> "n"
            "NG" -> if (isFrontVowel) "ngh" else "ng"
            "L" -> "l"
            "R" -> "r"
            "Y" -> "d"
            else -> ""
        }
    }

    private fun mapRime(
        vowel: ParsedPhoneme,
        codaCode: String?,
        hasYGlide: Boolean,
        hasWGlide: Boolean
    ): String {
        if (hasYGlide && vowel.code == "UW") {
            return when (codaCode) {
                "T", "D" -> "iút"
                "K", "G" -> "iúc"
                "P", "B" -> "iúp"
                "M" -> "ium"
                "N" -> "iun"
                else -> "iu"
            }
        }

        val baseRime = mapCoreVowelAndCoda(vowel.code, vowel.stress, codaCode)
        if (!hasWGlide) return baseRime

        // Prepend labial W glide safely according to Vietnamese orthography
        return when {
            baseRime.startsWith("i") || baseRime.startsWith("í") || baseRime.startsWith("ì") ->
                "uy" + baseRime.drop(1)
            baseRime.startsWith("e") || baseRime.startsWith("é") || baseRime.startsWith("ế") ->
                "o" + baseRime
            baseRime.startsWith("a") || baseRime.startsWith("á") || baseRime.startsWith("ă") || baseRime.startsWith("ắ") ->
                "oa" + baseRime.drop(1)
            baseRime.startsWith("ơ") || baseRime.startsWith("ớ") || baseRime.startsWith("ờ") ->
                "uơ" + baseRime.drop(1)
            else -> "u$baseRime"
        }
    }

    private fun mapCoreVowelAndCoda(code: String, stress: Int, coda: String?): String {
        val isStressed = stress != 0

        return when (code) {
            "AA" -> when (coda) {
                "P", "B" -> "óp"
                "T", "D" -> "ót"
                "K", "G" -> "óc"
                "M" -> "om"
                "N" -> "on"
                "NG" -> "ong"
                "L" -> "on"
                else -> "o"
            }
            "AO" -> when (coda) {
                "P", "B" -> "óp"
                "T", "D" -> "ót"
                "K", "G" -> "óc"
                "M" -> "om"
                "N" -> "on"
                "NG" -> "ong"
                "L" -> "ôn"
                else -> "o"
            }
            "AE" -> when (coda) {
                "P", "B" -> "ắp"
                "T", "D" -> "ắt"
                "K", "G", "CH" -> "ắc"
                "M" -> "am"
                "N" -> "an"
                "NG" -> "ang"
                "L" -> "eo"
                else -> "a"
            }
            "AH" -> {
                if (!isStressed) {
                    when (coda) {
                        "P", "B" -> "ợp"
                        "T", "D" -> "ợt"
                        "K", "G" -> "ớc"
                        "M" -> "ơm"
                        "N" -> "ừn"
                        "NG" -> "ưng"
                        "L" -> "ồ"
                        else -> "ơ"
                    }
                } else {
                    when (coda) {
                        "P", "B" -> "ắp"
                        "T", "D" -> "ắt"
                        "K", "G", "CH" -> "ắc"
                        "M" -> "ăm"
                        "N" -> "ăn"
                        "NG" -> "ăng"
                        "L" -> "ân"
                        else -> "ơ"
                    }
                }
            }
            "ER" -> when (coda) {
                "P", "B" -> "ớp"
                "T", "D" -> "ớt"
                "K", "G" -> "ớc"
                "M" -> "ơm"
                "N" -> "ơn"
                "NG" -> "ơng"
                "L" -> "ơn"
                else -> "ơ"
            }
            "EH" -> when (coda) {
                "P", "B" -> "ép"
                "T", "D" -> "ét"
                "K", "G", "CH" -> "ếch"
                "M" -> "em"
                "N" -> "en"
                "NG" -> "eng"
                "L" -> "eo"
                else -> "e"
            }
            "EY" -> when (coda) {
                "P", "B" -> "ếp"
                "T", "D" -> "ết"
                "K", "G", "CH" -> "ếch"
                "M" -> "êm"
                "N" -> "ên"
                "NG" -> "ênh"
                "L" -> "êu"
                else -> "ây"
            }
            "IH" -> when (coda) {
                "P", "B" -> "íp"
                "T", "D" -> "ít"
                "K", "G", "CH" -> "ích"
                "M" -> "im"
                "N" -> "in"
                "NG" -> "inh"
                "L" -> "iu"
                else -> "i"
            }
            "IY" -> when (coda) {
                "P", "B" -> "íp"
                "T", "D" -> "ít"
                "K", "G", "CH" -> "ích"
                "M" -> "im"
                "N" -> "in"
                "NG" -> "inh"
                "L" -> "iu"
                else -> "i"
            }
            "OW" -> when (coda) {
                "P", "B" -> "ốp"
                "T", "D" -> "ốt"
                "K", "G" -> "ốc"
                "M" -> "ôm"
                "N" -> "ôn"
                "NG" -> "ông"
                "L" -> "ô"
                else -> "âu"
            }
            "UH" -> when (coda) {
                "P", "B" -> "úp"
                "T", "D" -> "út"
                "K", "G" -> "úc"
                "M" -> "um"
                "N" -> "un"
                "NG" -> "ung"
                "L" -> "un"
                else -> "u"
            }
            "UW" -> when (coda) {
                "P", "B" -> "úp"
                "T", "D" -> "út"
                "K", "G" -> "úc"
                "M" -> "um"
                "N" -> "un"
                "NG" -> "ung"
                "L" -> "un"
                else -> "u"
            }
            "AY" -> "ai"
            "AW" -> "ao"
            "OY" -> "oi"
            else -> "ơ"
        }
    }

    private fun mapFallbackConsonants(phonemes: List<ParsedPhoneme>): String {
        return phonemes.joinToString(" ") { mapStandaloneConsonant(it.code) }.trim()
    }
}
