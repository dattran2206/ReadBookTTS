package com.vietreader.tts.data.tts.vieneu

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ByteLevelBpeTokenizerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun encodesSpecialTokensAndBilingualIpaPhonemes() {
        val tokenizerFile = tempFolder.newFile("vieneu_tokenizer.json")
        tokenizerFile.writeText(buildSelfContainedTokenizerJson(), Charsets.UTF_8)

        val tokenizer = ByteLevelBpeTokenizer.fromFile(tokenizerFile)

        // Special emotion token preservation + bilingual IPA encoding + BPE merges
        val ids = tokenizer.encode("t̪ˈiɛɜŋ vˈiɛ6t̪, <|emotion_1|> ɡˈɪɡəbˌaɪt.")
        assertTrue("Expected non-empty token ids", ids.isNotEmpty())
        assertTrue("Expected emotion_1 token id 9 in ${ids.toList()}", ids.contains(9))
        assertTrue("Expected merged IPA token id 356 in ${ids.toList()}", ids.contains(356))
        assertFalse("Did not expect <|unk|> (43) for standard IPA/en-vi string: ${ids.toList()}", ids.contains(43))
    }

    private fun buildSelfContainedTokenizerJson(): String {
        val byteToUnicode = buildByteToUnicodeTable()
        val vocab = JSONObject()
        // Populate all 256 ByteLevel base tokens starting at ID 100
        for (b in 0..255) {
            vocab.put(byteToUnicode[b].toString(), 100 + b)
        }
        // Add merged BPE tokens on multi-byte UTF-8 IPA letter 'ɛ' (stays inside \p{L}+ pre-token)
        val epsBytes = "ɛ".toByteArray(Charsets.UTF_8)
        val epsSym0 = byteToUnicode[epsBytes[0].toInt() and 0xFF].toString()
        val epsSym1 = byteToUnicode[epsBytes[1].toInt() and 0xFF].toString()
        vocab.put(epsSym0 + epsSym1, 356)

        val merges = JSONArray().apply {
            put("$epsSym0 $epsSym1")
        }

        val addedTokens = JSONArray().apply {
            put(JSONObject().put("id", 9).put("content", "<|emotion_1|>"))
            put(JSONObject().put("id", 43).put("content", "<|unk|>"))
        }

        val model = JSONObject()
            .put("type", "BPE")
            .put("vocab", vocab)
            .put("merges", merges)

        return JSONObject()
            .put("added_tokens", addedTokens)
            .put("model", model)
            .toString()
    }

    private fun buildByteToUnicodeTable(): CharArray {
        val isDirect = BooleanArray(256)
        for (b in 33..126) isDirect[b] = true
        for (b in 161..172) isDirect[b] = true
        for (b in 174..255) isDirect[b] = true
        val table = CharArray(256)
        var nextExtra = 256
        for (b in 0..255) {
            table[b] = if (isDirect[b]) b.toChar() else (nextExtra++).toChar()
        }
        return table
    }
}
