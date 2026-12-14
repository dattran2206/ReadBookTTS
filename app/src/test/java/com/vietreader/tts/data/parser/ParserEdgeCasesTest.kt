package com.vietreader.tts.data.parser

import com.vietreader.tts.domain.model.ChapterStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.IOException
import java.nio.charset.StandardCharsets

class ParserEdgeCasesTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `TxtBookParser readCharSlice reads complete range past 8KB BufferedReader boundary`() {
        val file = tempFolder.newFile("large_slice.txt")
        val prefix = "A".repeat(12_000)
        val target = "B".repeat(11_000)
        val suffix = "C".repeat(5_000)
        file.writeText(prefix + target + suffix, StandardCharsets.UTF_8)

        val actual = TxtBookParser.readCharSlice(file, startChar = 12_000L, charCount = 11_000)
        assertEquals(11_000, actual.length)
        assertEquals(target, actual)
    }

    @Test
    fun `CharsetDetector openReader skips UTF-16LE and UTF-16BE BOM bytes cleanly`() {
        val leFile = tempFolder.newFile("utf16le.txt")
        val content = "Chương 1: Mở đầu\nXin chào."
        val leBom = byteArrayOf(0xFF.toByte(), 0xFE.toByte())
        leFile.writeBytes(leBom + content.toByteArray(StandardCharsets.UTF_16LE))

        val readLe = CharsetDetector.openReader(leFile).use { it.readText() }
        assertFalse("UTF-16LE reader must strip BOM", readLe.startsWith("\uFEFF"))
        assertEquals(content, readLe)

        val beFile = tempFolder.newFile("utf16be.txt")
        val beBom = byteArrayOf(0xFE.toByte(), 0xFF.toByte())
        beFile.writeBytes(beBom + content.toByteArray(StandardCharsets.UTF_16BE))

        val readBe = CharsetDetector.openReader(beFile).use { it.readText() }
        assertFalse("UTF-16BE reader must strip BOM", readBe.startsWith("\uFEFF"))
        assertEquals(content, readBe)
    }

    @Test(expected = IOException::class)
    fun `BoundedInputStream aborts when stream exceeds size limit`() {
        val payload = ByteArray(1024) { 0x41 }
        EpubAndTxtParser.BoundedInputStream(
            delegate = ByteArrayInputStream(payload),
            maxBytes = 512L,
            entryName = "bomb.xhtml"
        ).use { it.readBytes() }
    }

    @Test
    fun `parseCachedChaptersLines distinguishes v2 htm entries and titles containing colons`() {
        val lines = sequenceOf(
            "1\tText/ch01.htm\tChương 1: Khởi đầu\t12:34",
            "2\tChương 2: Legacy Title\t08:20\tOEBPS/ch02.xhtml"
        )
        val parsed = EpubAndTxtParser.parseCachedChaptersLines(
            lines = lines,
            currentChapterNumber = 1,
            currentProgressPercent = 25
        )
        assertEquals(2, parsed.size)
        assertEquals("Text/ch01.htm", parsed[0].entryHref)
        assertEquals("Chương 1: Khởi đầu", parsed[0].title)
        assertEquals("12:34", parsed[0].durationLabel)
        assertEquals(ChapterStatus.PLAYING, parsed[0].status)

        assertEquals("OEBPS/ch02.xhtml", parsed[1].entryHref)
        assertEquals("Chương 2: Legacy Title", parsed[1].title)
        assertEquals("08:20", parsed[1].durationLabel)
        assertEquals(ChapterStatus.UNPLAYED, parsed[1].status)
    }

    @Test
    fun `resolveZipPath normalizes dot-dot relative references`() {
        assertEquals("Text/ch1.html", EpubAndTxtParser.resolveZipPath("OEBPS/", "../Text/ch1.html"))
        assertEquals("OEBPS/sub/ch2.html", EpubAndTxtParser.resolveZipPath("OEBPS/", "./sub/ch2.html"))
    }

    @Test
    fun `VietnameseSentenceTokenizer preserves mixed p and div paragraphs and strips punctuated title`() {
        val html = "<p>Đoạn một từ thẻ p.</p><div>Đoạn hai từ thẻ div.</div>"
        val (sentences, _) = VietnameseSentenceTokenizer.tokenizeHtmlChapter(html)
        assertEquals(2, sentences.size)
        assertEquals("Đoạn một từ thẻ p.", sentences[0].text)
        assertEquals("Đoạn hai từ thẻ div.", sentences[1].text)

        val stripped = VietnameseSentenceTokenizer.cleanLeadingHeadingFromSentence(
            text = "CHƯƠNG 1. GIỚI—THIỆU: Từ rất lâu đời có một ngôi làng.",
            chapterTitle = "Chương 1: Giới thiệu"
        )
        assertEquals("Từ rất lâu đời có một ngôi làng.", stripped)
    }
}
