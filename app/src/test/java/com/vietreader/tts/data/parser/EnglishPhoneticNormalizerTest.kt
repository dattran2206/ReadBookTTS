package com.vietreader.tts.data.parser

import com.vietreader.tts.data.tts.AiVoiceModelManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import java.io.BufferedReader
import java.io.File
import java.io.FileInputStream
import java.io.InputStreamReader
import java.util.zip.GZIPInputStream

class EnglishPhoneticNormalizerTest {

    companion object {
        @JvmStatic
        @BeforeClass
        fun loadRealCmuDictFromAssets() {
            val candidates = listOf(
                File("src/main/assets/cmudict_en.gzbin"),
                File("app/src/main/assets/cmudict_en.gzbin")
            )
            val dictFile = candidates.firstOrNull { it.exists() }
                ?: error("Could not find cmudict_en.gzbin in ${candidates.map { it.absolutePath }}")

            val map = HashMap<String, String>(130_000)
            FileInputStream(dictFile).use { fis ->
                GZIPInputStream(fis).use { gz ->
                    BufferedReader(InputStreamReader(gz, Charsets.UTF_8)).use { reader ->
                        var line = reader.readLine()
                        while (line != null) {
                            val tabIdx = line.indexOf('\t')
                            if (tabIdx > 0 && tabIdx < line.length - 1) {
                                map[line.substring(0, tabIdx)] = line.substring(tabIdx + 1)
                            }
                            line = reader.readLine()
                        }
                    }
                }
            }
            assertTrue("Expected > 115,000 CMUdict entries, got ${map.size}", map.size > 115_000)
            EnglishPhoneticNormalizer.installTestDictionary(map)
        }
    }

    @Test
    fun vietnameseNgangSentencesArePreserved() {
        val s1 = "Con mèo đang nằm trên bàn ăn cơm."
        assertEquals(s1, EnglishPhoneticNormalizer.normalize(s1))

        val s2 = "Tôi hay đi làm vào buổi sáng và tối về nhà."
        assertEquals(s2, EnglishPhoneticNormalizer.normalize(s2))

        val s3 = "Bạn có thể in ra bản vẽ cho anh Nam xem không?"
        assertEquals(s3, EnglishPhoneticNormalizer.normalize(s3))
    }

    @Test
    fun unknownEnglishWordsAndPhrasesAreNormalized() {
        val mixed = "Hệ thống sử dụng Kubernetes cluster và synchronization."
        val out = EnglishPhoneticNormalizer.normalize(mixed)
        assertFalse("Kubernetes should be normalized: $out", out.contains("Kubernetes"))
        assertFalse("cluster should be normalized: $out", out.contains("cluster"))
        assertFalse("synchronization should be normalized: $out", out.contains("synchronization"))
        assertTrue("Vietnamese parts must stay intact: $out", out.startsWith("Hệ thống sử dụng "))
    }

    @Test
    fun ambiguousEnglishWordsPromoteOnlyInEnglishContext() {
        val viSentence = "Anh ấy in tài liệu trong can nhựa."
        assertEquals(viSentence, EnglishPhoneticNormalizer.normalize(viSentence))

        val mixedWithEnglishContext = "Chạy container to the distributed cluster."
        val out = EnglishPhoneticNormalizer.normalize(mixedWithEnglishContext)
        assertFalse("'to' in English phrase should be normalized: $out", out.contains(" to "))
        assertFalse("'the' in English phrase should be normalized: $out", out.contains(" the "))
    }

    @Test
    fun vietnameseNgangWordsAdjacentToEnglishNamesStayVietnamese() {
        val s1 = "Tôi đưa cho Larry tài liệu hay Google gửi hôm qua."
        val out1 = EnglishPhoneticNormalizer.normalize(s1)
        assertTrue("'cho' must stay Vietnamese: $out1", out1.contains("cho "))
        assertTrue("'hay' must stay Vietnamese: $out1", out1.contains("hay "))
        assertFalse("Larry should be normalized: $out1", out1.contains("Larry"))
        assertFalse("Google should be normalized: $out1", out1.contains("Google"))

        val s2 = "Người dùng tien phong trong linh vuc nay."
        val out2 = EnglishPhoneticNormalizer.normalize(s2)
        assertEquals(s2, out2)
    }

    @Test
    fun dualEngineSplitterRoutesLongEnglishQuotesOnly() {
        val shortMixed = "Tôi dùng Kubernetes cluster để deploy app."
        val shortSegments = EnglishSegmentDetector.splitForDualEngine(
            text = shortMixed,
            dictionaryLookup = EnglishPhoneticNormalizer::hasDictionaryWord
        )
        assertTrue("Short 2-3 word English phrases must remain in Vietnamese stream", shortSegments.none { it.isEnglish })

        val longQuote = "Tác giả viết: \"We must build distributed systems that scale reliably\" rất hay."
        val segments = EnglishSegmentDetector.splitForDualEngine(
            text = longQuote,
            dictionaryLookup = EnglishPhoneticNormalizer::hasDictionaryWord
        )
        assertTrue("Expected an English segment for >= 4 word quote", segments.any { it.isEnglish })
        val enSegment = segments.first { it.isEnglish }
        assertTrue(enSegment.text.contains("distributed systems"))
    }

    @Test
    fun sherpaMetadataProtobufStartsWithField14Tag() {
        val bytes = AiVoiceModelManager.buildSherpaMetadataBytes(
            listOf(
                "model_type" to "vits",
                "comment" to "piper",
                "n_speakers" to "5"
            )
        )
        assertTrue(bytes.isNotEmpty())
        assertEquals(0x72, bytes[0].toInt() and 0xFF)
        val ascii = String(bytes, Charsets.UTF_8)
        assertTrue(ascii.contains("model_type"))
        assertTrue(ascii.contains("piper"))
        assertTrue(ascii.contains("n_speakers"))
    }

    @Test
    fun longestMultiWordPhraseMatchesBeforeShorterSubPhrase() {
        val normalized = EnglishPhoneticNormalizer.normalize("Mô hình artificial neural network và convolutional neural network.")
        assertTrue(normalized.contains("a ti phi sồ niu rờn nét uốc"))
        assertTrue(normalized.contains("con vô lu sừn niu rờn nét uốc"))
        assertFalse(normalized.contains("artificial"))
        assertFalse(normalized.contains("convolutional"))
    }
}
