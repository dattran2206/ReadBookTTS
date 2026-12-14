package com.vietreader.tts.data.tts.vieneu

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class VieNeuEdgeTrimTest {

    @Test
    fun trimsLeadingAndTrailingDeadSilenceWithSmoothFades() {
        val sr = 48_000
        val leadSilence = (sr * 0.150f).toInt()  // 150ms
        val activeSpeech = (sr * 0.500f).toInt() // 500ms
        val tailSilence = (sr * 0.450f).toInt()  // 450ms
        val wav = FloatArray(leadSilence + activeSpeech + tailSilence)

        for (i in 0 until activeSpeech) {
            wav[leadSilence + i] = 0.5f * sin(2.0 * PI * 220.0 * i / sr).toFloat()
        }

        val trimmed = VieNeuV3TurboEngine.trimAndFadeEdgeSilence(wav, sampleRate = sr)

        // Expected ~500ms speech + 60ms lead + 80ms tail = ~640ms
        val expectedSamples = (sr * 0.640f).toInt()
        val tolerance = (sr * 0.030f).toInt()
        assertTrue(
            "Trimmed length ${trimmed.size} should be close to $expectedSamples (+/- $tolerance)",
            abs(trimmed.size - expectedSamples) <= tolerance
        )

        // Active core energy preserved and boundary faded cleanly near 0
        assertTrue(abs(trimmed.first()) < 0.01f)
        assertTrue(abs(trimmed.last()) < 0.01f)
        assertTrue("Active speech peak should remain intact", trimmed.maxOrNull()!! > 0.45f)
    }

    @Test
    fun handlesSilenceAndShortBuffersSafely() {
        val empty = VieNeuV3TurboEngine.trimAndFadeEdgeSilence(FloatArray(0))
        assertEquals(0, empty.size)

        val tiny = FloatArray(100) { 0.1f }
        val tinyOut = VieNeuV3TurboEngine.trimAndFadeEdgeSilence(tiny)
        assertEquals(100, tinyOut.size)

        val allSilent = FloatArray(48_000)
        val silentOut = VieNeuV3TurboEngine.trimAndFadeEdgeSilence(allSilent)
        assertEquals(48_000, silentOut.size)
    }

    @Test
    fun splitsSentencesFirstWithProperGapsAndPacksTinyFragments() {
        // Two normal sentences > 45 chars each -> stay separate with 0.22s sentence gap
        val twoLongSentences = "Đây là câu thứ nhất có độ dài trên bốn mươi lăm ký tự để tách riêng. Đây là câu thứ hai cũng đủ dài để không bị gộp lại."
        val sChunks = VieNeuV3TurboEngine.splitTextChunks(twoLongSentences, maxChars = 135)
        assertEquals(2, sChunks.size)
        assertEquals(0.22f, sChunks[0].second, 1e-4f)
        assertEquals(0.0f, sChunks[1].second, 1e-4f)

        // Short fragment < 45 chars packs with following sentence if <= maxChars
        val shortFirst = "Đúng vậy. Chúng ta sẽ thử nghiệm chức năng mới ngay hôm nay."
        val packedChunks = VieNeuV3TurboEngine.splitTextChunks(shortFirst, maxChars = 135)
        assertEquals(1, packedChunks.size)

        // Tiny trailing sentence < 45 chars packs backwards into previous sentence within +15 slack
        val shortLast = "Chúng ta sẽ thử nghiệm chức năng đọc sách mới ngay trên thiết bị này. Đúng vậy."
        val trailingPacked = VieNeuV3TurboEngine.splitTextChunks(shortLast, maxChars = 135)
        assertEquals(1, trailingPacked.size)

        // Very long single sentence > 135 chars splits on comma with 0.15s minor gap
        val longClauseSentence = "Hệ thống đọc sách ngoại tuyến hiện đại cần xử lý tốt tiếng Việt chuẩn xác, đồng thời phát âm tiếng Anh thật tự nhiên trong cùng một câu văn dài nhiều mệnh đề."
        val clauseChunks = VieNeuV3TurboEngine.splitTextChunks(longClauseSentence, maxChars = 135)
        assertTrue("Expected >1 chunk for >135-char sentence", clauseChunks.size >= 2)
        assertEquals(0.15f, clauseChunks[0].second, 1e-4f)
        assertEquals(0.0f, clauseChunks.last().second, 1e-4f)
    }
}
