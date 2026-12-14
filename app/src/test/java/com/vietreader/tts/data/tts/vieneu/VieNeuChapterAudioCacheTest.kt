package com.vietreader.tts.data.tts.vieneu

import com.vietreader.tts.domain.model.VieNeuCacheRetentionPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class VieNeuChapterAudioCacheTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `downsample48kTo24kPcm16 halves length clamps and preserves DC or sine signal`() {
        val cache = VieNeuChapterAudioCache(tempFolder.newFolder("cache_ds"))
        assertEquals(0, cache.downsample48kTo24kPcm16(FloatArray(0)).size)

        // Constant +2.0f signal should clamp to Short.MAX_VALUE (~32767)
        val clipped = cache.downsample48kTo24kPcm16(FloatArray(10) { 2.0f })
        assertEquals(10, clipped.size) // 5 samples * 2 bytes
        val s0 = ((clipped[1].toInt() shl 8) or (clipped[0].toInt() and 0xFF)).toShort()
        assertEquals(Short.MAX_VALUE, s0)

        // 1 second @ 48kHz 440Hz sine -> 24,000 samples (48,000 bytes)
        val sine48k = FloatArray(48_000) { i ->
            (0.5 * sin(2.0 * PI * 440.0 * i / 48_000.0)).toFloat()
        }
        val pcmBytes = cache.downsample48kTo24kPcm16(sine48k)
        assertEquals(48_000, pcmBytes.size)
        var peakAbs = 0
        for (i in 0 until 24_000) {
            val lo = pcmBytes[i * 2].toInt() and 0xFF
            val hi = pcmBytes[i * 2 + 1].toInt()
            val sample = ((hi shl 8) or lo).toShort().toInt()
            if (abs(sample) > peakAbs) peakAbs = abs(sample)
        }
        assertTrue("Expected preserved 440Hz amplitude near 16383, got $peakAbs", peakAbs in 15_000..17_000)
    }

    @Test
    fun `write and read roundtrip counts cached sentences and duration accurately`() {
        val cache = VieNeuChapterAudioCache(tempFolder.newFolder("cache_rt"))
        val audio48k = FloatArray(48_000) { i ->
            if (i % 2 == 0) 0.25f else 0.25f
        }

        val ok = cache.writeSentenceFrom48kFloat(
            bookId = "book-1",
            chapterNumber = 2,
            voiceId = "vieneu_v3_hai_dang",
            sentenceIndex = 3,
            sanitizedText = "xin chào thế giới",
            pcm48k = audio48k
        )
        assertTrue(ok)
        assertTrue(cache.hasSentence("book-1", 2, "vieneu_v3_hai_dang", 3, "xin chào thế giới"))

        val dur = cache.getSentenceDurationSeconds("book-1", 2, "vieneu_v3_hai_dang", 3, "xin chào thế giới")
        assertEquals(1.0f, dur, 0.01f)

        val readBack = cache.readSentencePcm16("book-1", 2, "vieneu_v3_hai_dang", 3, "xin chào thế giới")
        assertNotNull(readBack)
        assertEquals(24_000, readBack!!.size)
        assertTrue(abs(readBack[100].toInt() - (0.25f * 32767f).toInt()) <= 2)

        val count = cache.countCachedSentences(
            bookId = "book-1",
            chapterNumber = 2,
            voiceId = "vieneu_v3_hai_dang",
            speakableEntries = listOf(0 to "câu khác", 3 to "xin chào thế giới")
        )
        assertEquals(1, count)
    }

    @Test
    fun `text change invalidates sentence cache automatically`() {
        val cache = VieNeuChapterAudioCache(tempFolder.newFolder("cache_inv"))
        val audio48k = FloatArray(4_800) { 0.1f }

        assertTrue(cache.writeSentenceFrom48kFloat("book-1", 1, "voice-a", 0, "bản cũ", audio48k))
        assertTrue(cache.hasSentence("book-1", 1, "voice-a", 0, "bản cũ"))
        assertFalse(cache.hasSentence("book-1", 1, "voice-a", 0, "bản mới"))
        assertNull(cache.readSentencePcm16("book-1", 1, "voice-a", 0, "bản mới"))
    }

    @Test
    fun `deleteBookCache removes only target book and preserves others`() {
        val cache = VieNeuChapterAudioCache(tempFolder.newFolder("cache_del"))
        val audio48k = FloatArray(4_800) { 0.1f }

        assertTrue(cache.writeSentenceFrom48kFloat("book-A", 1, "v1", 0, "hello", audio48k))
        assertTrue(cache.writeSentenceFrom48kFloat("book-B", 1, "v1", 0, "world", audio48k))

        cache.deleteBookCache("book-A")

        assertFalse(cache.hasSentence("book-A", 1, "v1", 0, "hello"))
        assertTrue(cache.hasSentence("book-B", 1, "v1", 0, "world"))
    }

    @Test
    fun `lru eviction removes oldest chapter while protecting current chapter`() {
        val root = tempFolder.newFolder("cache_lru")
        // Cap at ~20 KB so 3 chapters of ~12 KB each force eviction of oldest
        val cache = VieNeuChapterAudioCache(root, maxCacheBytes = 20_000L)
        val audio48k = FloatArray(12_000) { 0.2f } // 6,000 samples * 2 bytes = 12,000 bytes each

        assertTrue(cache.writeSentenceFrom48kFloat("book-1", 1, "v1", 0, "chap1", audio48k))
        Thread.sleep(25)
        assertTrue(cache.writeSentenceFrom48kFloat("book-1", 2, "v1", 0, "chap2", audio48k))
        Thread.sleep(25)
        assertTrue(cache.writeSentenceFrom48kFloat("book-1", 3, "v1", 0, "chap3", audio48k))

        // Chapter 1 (oldest) should be evicted while Chapter 3 (protected) must survive
        assertFalse(cache.hasSentence("book-1", 1, "v1", 0, "chap1"))
        assertTrue(cache.hasSentence("book-1", 3, "v1", 0, "chap3"))
    }

    @Test
    fun `adjacent chapter prewarm isolates and preserves chapter N and chapter N+1`() {
        val cache = VieNeuChapterAudioCache(tempFolder.newFolder("cache_adj"))
        val ch1Audio = FloatArray(24_000) { 0.3f }
        val ch2Audio = FloatArray(48_000) { 0.6f }

        assertTrue(cache.writeSentenceFrom48kFloat("book-1", 5, "vieneu", 0, "kết thúc chương 5", ch1Audio))
        assertTrue(cache.writeSentenceFrom48kFloat("book-1", 6, "vieneu", 0, "mở đầu chương 6", ch2Audio))

        assertEquals(
            1,
            cache.countCachedSentences("book-1", 5, "vieneu", listOf(0 to "kết thúc chương 5"))
        )
        assertEquals(
            1,
            cache.countCachedSentences("book-1", 6, "vieneu", listOf(0 to "mở đầu chương 6"))
        )
        assertEquals(0.5f, cache.getSentenceDurationSeconds("book-1", 5, "vieneu", 0, "kết thúc chương 5"), 0.01f)
        assertEquals(1.0f, cache.getSentenceDurationSeconds("book-1", 6, "vieneu", 0, "mở đầu chương 6"), 0.01f)
    }

    @Test
    fun `getTotalCacheSizeBytes and pruneChaptersForPolicy respect retention modes`() {
        val cache = VieNeuChapterAudioCache(tempFolder.newFolder("cache_policy"))
        assertEquals(0L, cache.getTotalCacheSizeBytes())

        val audio48k = FloatArray(4_800) { 0.2f } // 2,400 shorts = 4,800 bytes per chapter
        for (chap in 1..4) {
            assertTrue(cache.writeSentenceFrom48kFloat("book-p", chap, "vieneu", 0, "câu $chap", audio48k))
        }
        assertEquals(4L * 4_800L, cache.getTotalCacheSizeBytes())

        // 1. KEEP_LRU_250MB should keep all chapters untouched
        cache.pruneChaptersForPolicy("book-p", 3, "vieneu", VieNeuCacheRetentionPolicy.KEEP_LRU_250MB)
        assertTrue(cache.hasSentence("book-p", 1, "vieneu", 0, "câu 1"))
        assertTrue(cache.hasSentence("book-p", 4, "vieneu", 0, "câu 4"))

        // 2. KEEP_PREVIOUS_ONE at ch 3 keeps ch 2 (prev), ch 3 (current), ch 4 (next prewarm) & removes ch 1
        cache.pruneChaptersForPolicy("book-p", 3, "vieneu", VieNeuCacheRetentionPolicy.KEEP_PREVIOUS_ONE)
        assertFalse(cache.hasSentence("book-p", 1, "vieneu", 0, "câu 1"))
        assertTrue(cache.hasSentence("book-p", 2, "vieneu", 0, "câu 2"))
        assertTrue(cache.hasSentence("book-p", 3, "vieneu", 0, "câu 3"))
        assertTrue(cache.hasSentence("book-p", 4, "vieneu", 0, "câu 4"))

        // 3. DELETE_AFTER_CHAPTER at ch 3 deletes ch 2 too, keeping ch 3 & ch 4 (next prewarm)
        cache.pruneChaptersForPolicy("book-p", 3, "vieneu", VieNeuCacheRetentionPolicy.DELETE_AFTER_CHAPTER)
        assertFalse(cache.hasSentence("book-p", 2, "vieneu", 0, "câu 2"))
        assertTrue(cache.hasSentence("book-p", 3, "vieneu", 0, "câu 3"))
        assertTrue(cache.hasSentence("book-p", 4, "vieneu", 0, "câu 4"))
        assertEquals(2L * 4_800L, cache.getTotalCacheSizeBytes())
    }

    @Test
    fun `listCachedChapterNumbers returns only chapters with audio for book and voice`() {
        val cache = VieNeuChapterAudioCache(tempFolder.newFolder("cache_list"))
        val audio48k = FloatArray(2_400) { 0.1f }

        assertTrue(cache.writeSentenceFrom48kFloat("book-x", 2, "v1", 0, "a", audio48k))
        assertTrue(cache.writeSentenceFrom48kFloat("book-x", 5, "v1", 0, "b", audio48k))
        assertTrue(cache.writeSentenceFrom48kFloat("book-x", 7, "v2", 0, "c", audio48k))
        assertTrue(cache.writeSentenceFrom48kFloat("book-y", 3, "v1", 0, "d", audio48k))

        assertEquals(setOf(2, 5), cache.listCachedChapterNumbers("book-x", "v1"))
        assertEquals(setOf(7), cache.listCachedChapterNumbers("book-x", "v2"))
        assertEquals(setOf(3), cache.listCachedChapterNumbers("book-y", "v1"))
        assertEquals(emptySet<Int>(), cache.listCachedChapterNumbers("book-missing", "v1"))
    }

    @Test
    fun `exportChapterToWavStream writes valid RIFF WAVE header and exact PCM byte length`() {
        val cache = VieNeuChapterAudioCache(tempFolder.newFolder("cache_wav"))
        // Write 2 short sentences: 0.5s (12,000 samples @24kHz = 24,000 bytes) each
        val sAudio = FloatArray(24_000) { 0.25f }
        assertTrue(cache.writeSentenceFrom48kFloat("book-w", 1, "vieneu", 0, "câu một", sAudio))
        assertTrue(cache.writeSentenceFrom48kFloat("book-w", 1, "vieneu", 1, "câu hai", sAudio))

        val wavOut = ByteArrayOutputStream()
        val ok = cache.exportChapterToWavStream(
            bookId = "book-w",
            chapterNumber = 1,
            voiceId = "vieneu",
            speakableEntries = listOf(0 to "câu một", 1 to "câu hai"),
            sentencePauseMs = 500L, // 12,000 samples = 24,000 bytes silence between the 2 sentences
            outputStream = wavOut
        )
        assertTrue(ok)

        val wav = wavOut.toByteArray()
        val expectedDataBytes = 24_000 + 24_000 + 24_000 // s0 + 500ms gap + s1
        assertEquals(44 + expectedDataBytes, wav.size)
        assertEquals("RIFF", String(wav, 0, 4, Charsets.US_ASCII))
        assertEquals("WAVE", String(wav, 8, 4, Charsets.US_ASCII))
        assertEquals("fmt ", String(wav, 12, 4, Charsets.US_ASCII))
        assertEquals("data", String(wav, 36, 4, Charsets.US_ASCII))

        fun readLeInt(off: Int): Int =
            (wav[off].toInt() and 0xFF) or
                ((wav[off + 1].toInt() and 0xFF) shl 8) or
                ((wav[off + 2].toInt() and 0xFF) shl 16) or
                ((wav[off + 3].toInt() and 0xFF) shl 24)

        assertEquals(36 + expectedDataBytes, readLeInt(4))
        assertEquals(24_000, readLeInt(24))
        assertEquals(48_000, readLeInt(28))
        assertEquals(expectedDataBytes, readLeInt(40))
    }
}
