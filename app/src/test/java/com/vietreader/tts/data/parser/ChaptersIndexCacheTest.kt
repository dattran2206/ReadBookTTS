package com.vietreader.tts.data.parser

import com.vietreader.tts.domain.model.BookChapter
import com.vietreader.tts.domain.model.ChapterStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ChaptersIndexCacheTest {

    @Rule
    @JvmField
    val tempFolder = TemporaryFolder()

    @Test
    fun save_writesSanitizedTsvAndCleansTmpFile() {
        val bookFile = tempFolder.newFile("demo.epub")
        val chapters = listOf(
            BookChapter(
                number = 1,
                title = "Chương 1:\tMở\nđầu",
                durationLabel = "10:00",
                status = ChapterStatus.PLAYING,
                progressPercent = 0,
                remainingLabel = "Còn 10:00",
                entryHref = "text/ch1.xhtml\r\n"
            )
        )

        ChaptersIndexCache.save(bookFile, chapters)

        val cacheFile = ChaptersIndexCache.cacheFileFor(bookFile)
        val tmpFile = tempFolder.root.resolve("demo.chapters.v2.idx.tmp")
        assertTrue(cacheFile.exists())
        assertFalse(tmpFile.exists())

        val lines = cacheFile.readLines(Charsets.UTF_8)
        assertEquals(1, lines.size)
        assertEquals("1\ttext/ch1.xhtml  \tChương 1: Mở đầu\t10:00", lines[0])
    }
}
