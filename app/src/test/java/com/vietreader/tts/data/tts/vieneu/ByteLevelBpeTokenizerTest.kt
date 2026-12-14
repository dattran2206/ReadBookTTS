package com.vietreader.tts.data.tts.vieneu

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ByteLevelBpeTokenizerTest {

    @Test
    fun encodesSpecialTokensAndBilingualIpaPhonemes() {
        val candidates = listOf(
            File("C:/Users/trant/.gemini/antigravity/brain/4ec71475-522e-48dd-80ed-80b121308286/scratch/vieneu_tokenizer.json"),
            File("../scratch/vieneu_tokenizer.json")
        )
        val tokenizerFile = candidates.firstOrNull { it.exists() }
            ?: error("Could not locate test tokenizer.json")

        val tokenizer = ByteLevelBpeTokenizer.fromFile(tokenizerFile)

        // Special emotion token preservation + bilingual IPA encoding
        val ids = tokenizer.encode("t̪ˈiɛɜŋ vˈiɛ6t̪, <|emotion_1|> ɡˈɪɡəbˌaɪt.")
        assertTrue("Expected non-empty token ids", ids.isNotEmpty())
        assertTrue("Expected emotion_1 token id 9 in ${ids.toList()}", ids.contains(9))
        assertTrue("Did not expect <|unk|> (43) for standard IPA/en-vi string: ${ids.toList()}", !ids.contains(43))
    }
}
