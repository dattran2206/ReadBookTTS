package com.vietreader.tts.data.tts.vieneu

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

class SeaG2pPhonemizerTest {

    @Test
    fun readsSeapV2DictionaryAndMatchesRustPropagationAndNormRules() {
        val dictFile = buildSyntheticSeapV2Dict(
            merged = listOf(
                "chào" to "tʃˈaː2w",
                "còng" to "kˈɔ2ŋ",
                "cộng" to "kˈo6ŋ",
                "giờ" to "zˈəː2",
                "hai" to "hˈaːj",
                "không" to "xˌoŋ",
                "lẻ" to "lˈɛ4",
                "máy" to "mˈaɜj",
                "mươi" to "mˈyəj",
                "một" to "mˈo6t̪",
                "nghìn" to "ŋˈi2n",
                "năm" to "nˈam",
                "ok" to "<en>oʊkˈeɪ",
                "phút" to "fˈuɜt̪",
                "sáu" to "sˈaɜw",
                "thôi" to "tˈoj",
                "trăm" to "tʃˈam",
                "tôi" to "t̪ˈoj",
                "tính" to "t̪ˈiɜɲ",
                "xin" to "sˈin"
            ),
            common = listOf(
                "a" to ("ˈaː" to "ˈeɪ"),
                "can" to ("kˈaːn" to "kˈæn"),
                "do" to ("zˈɔ" to "dˈuː"),
                "go" to ("ɣˈo" to "ɡˈoʊ"),
                "i" to ("ˈi" to "ˈaɪ"),
                "it" to ("ˈit̪" to "ˈɪt")
            )
        )

        SeaG2pDict(dictFile).use { dict ->
            val phonemizer = SeaG2pPhonemizer(dict)

            // 1. Tie-breaking between English and Vietnamese anchors: comma ignored in word distance
            assertEquals("oʊkˈeɪ, ɡˈoʊ tˈoj", phonemizer.phonemizeNormalized("OK, go thôi"))

            // 2. Single bare letter 'a' stays Vietnamese before Vietnamese anchor
            assertEquals("ˈaː kˈɔ2ŋ", phonemizer.phonemizeNormalized("a còng"))

            // 3. Sentence of only common words defaults to English, un-tagged 'a' -> 'ɐ'
            assertEquals("ˈaɪ kˈæn dˈuː ˈɪt", phonemizer.phonemizeNormalized("I can do it"))

            // 4. Explicit <en> tag forces English reading of 'a'
            assertEquals("ˈeɪ", phonemizer.phonemizeNormalized("<en>a</en>"))

            // 5. Vietnamese number & time normalization + punc_norm
            val yearPhones = phonemizer.normalizeAndPhonemize("2026")
            assertTrue("Expected normalized year phonemes ending with '.', got: $yearPhones", yearPhones.endsWith("."))
            assertTrue("Expected hai nghìn... sáu phonemes: $yearPhones", yearPhones.contains("hˈaːj ŋˈi2n"))

            // 6. Quoted terminal punctuation preserved without double dot, em-dash normalized to comma,
            // and >=5-word comma clause keeps trailing comma without appending ",."
            assertEquals("\"Anh đi đâu đấy?\"", SeaG2pPhonemizer.puncNorm("\"Anh đi đâu đấy?\""))
            assertEquals("(Thật sao!)", SeaG2pPhonemizer.puncNorm("(Thật sao!)"))
            assertEquals("Hệ thống đọc sách hiện đại,", SeaG2pPhonemizer.puncNorm("Hệ thống đọc sách hiện đại,"))
            assertEquals("Anh dừng lại, rồi bước tiếp.", SeaG2pPhonemizer.normalizeForG2p("Anh dừng lại — rồi bước tiếp."))
        }
    }

    private fun buildSyntheticSeapV2Dict(
        merged: List<Pair<String, String>>,
        common: List<Pair<String, Pair<String, String>>>
    ): File {
        val strings = LinkedHashMap<String, Int>()
        val pool = ByteArrayOutputStream()
        val offsets = ArrayList<Int>()

        fun intern(s: String): Int {
            return strings.getOrPut(s) {
                val id = offsets.size
                offsets.add(pool.size())
                pool.write(s.toByteArray(Charsets.UTF_8))
                pool.write(0)
                id
            }
        }

        val sortedMerged = merged
            .sortedWith { a, b -> compareUtf8Unsigned(a.first, b.first) }
            .map { (w, p) -> intern(w) to intern(p) }

        val sortedCommon = common
            .sortedWith { a, b -> compareUtf8Unsigned(a.first, b.first) }
            .map { (w, pair) -> Triple(intern(w), intern(pair.first), intern(pair.second)) }

        val poolBytes = pool.toByteArray()
        val headerSize = 48
        val stringOffsetsPos = headerSize + poolBytes.size
        val mergedPos = stringOffsetsPos + offsets.size * 4
        val commonPos = mergedPos + sortedMerged.size * 8

        val totalSize = commonPos + sortedCommon.size * 12
        val buf = ByteBuffer.allocate(totalSize).order(ByteOrder.LITTLE_ENDIAN)

        // Header (48 bytes)
        buf.put('S'.code.toByte())
        buf.put('E'.code.toByte())
        buf.put('A'.code.toByte())
        buf.put('P'.code.toByte())
        buf.putInt(2) // version
        buf.putInt(offsets.size)
        buf.putInt(sortedMerged.size)
        buf.putInt(sortedCommon.size)
        buf.putInt(stringOffsetsPos)
        buf.putInt(mergedPos)
        buf.putInt(commonPos)
        buf.putInt(0) // section_count
        buf.putInt(totalSize) // sections_pos
        buf.putInt(0)
        buf.putInt(0)

        buf.put(poolBytes)
        for (off in offsets) buf.putInt(off)
        for ((wId, pId) in sortedMerged) {
            buf.putInt(wId)
            buf.putInt(pId)
        }
        for ((wId, viId, enId) in sortedCommon) {
            buf.putInt(wId)
            buf.putInt(viId)
            buf.putInt(enId)
        }

        val outFile = File.createTempFile("test_sea_g2p", ".bin")
        outFile.deleteOnExit()
        outFile.writeBytes(buf.array())
        return outFile
    }

    private fun compareUtf8Unsigned(a: String, b: String): Int {
        val ba = a.toByteArray(Charsets.UTF_8)
        val bb = b.toByteArray(Charsets.UTF_8)
        val n = minOf(ba.size, bb.size)
        for (i in 0 until n) {
            val diff = (ba[i].toInt() and 0xFF) - (bb[i].toInt() and 0xFF)
            if (diff != 0) return diff
        }
        return ba.size - bb.size
    }
}
