package com.vietreader.tts.data.parser

import android.content.Context
import com.vietreader.tts.domain.model.Book
import com.vietreader.tts.domain.model.BookChapter
import com.vietreader.tts.domain.model.BookFormat
import com.vietreader.tts.domain.model.TranscriptSentence
import java.io.File
import java.util.Locale

/**
 * Unified Strategy contract for parsing local ebook formats ([BookFormat.EPUB], [BookFormat.PDF], [BookFormat.TXT]).
 */
interface DocumentParserStrategy {
    val format: BookFormat

    fun parseLocalFile(
        context: Context,
        bookId: String,
        file: File,
        originalFileName: String,
        defaultVoiceName: String = "Giọng hệ thống 1",
        defaultVoiceRegion: String = "Ngoại tuyến"
    ): Book

    fun extractChapters(file: File): List<BookChapter>

    fun loadChapterSentences(
        file: File,
        entryHref: String,
        chapterTitle: String = ""
    ): Pair<List<TranscriptSentence>, Int>
}

object EpubParserStrategy : DocumentParserStrategy {
    override val format: BookFormat = BookFormat.EPUB

    override fun parseLocalFile(
        context: Context,
        bookId: String,
        file: File,
        originalFileName: String,
        defaultVoiceName: String,
        defaultVoiceRegion: String
    ): Book = EpubAndTxtParser.parseLocalEpubFile(
        context = context,
        bookId = bookId,
        epubFile = file,
        originalFileName = originalFileName,
        defaultVoiceName = defaultVoiceName,
        defaultVoiceRegion = defaultVoiceRegion
    )

    override fun extractChapters(file: File): List<BookChapter> =
        EpubAndTxtParser.extractEpubChapters(file)

    override fun loadChapterSentences(
        file: File,
        entryHref: String,
        chapterTitle: String
    ): Pair<List<TranscriptSentence>, Int> =
        EpubAndTxtParser.loadEpubOnlyChapterSentences(file, entryHref, chapterTitle)
}

object PdfParserStrategy : DocumentParserStrategy {
    override val format: BookFormat = BookFormat.PDF

    override fun parseLocalFile(
        context: Context,
        bookId: String,
        file: File,
        originalFileName: String,
        defaultVoiceName: String,
        defaultVoiceRegion: String
    ): Book = PdfBookParser.parsePdfFile(
        context = context,
        bookId = bookId,
        pdfFile = file,
        originalFileName = originalFileName,
        defaultVoiceName = defaultVoiceName,
        defaultVoiceRegion = defaultVoiceRegion
    )

    override fun extractChapters(file: File): List<BookChapter> =
        PdfBookParser.extractPdfChapters(file)

    override fun loadChapterSentences(
        file: File,
        entryHref: String,
        chapterTitle: String
    ): Pair<List<TranscriptSentence>, Int> =
        PdfBookParser.loadPdfChapterSentences(file, entryHref, chapterTitle)
}

object TxtParserStrategy : DocumentParserStrategy {
    override val format: BookFormat = BookFormat.TXT

    override fun parseLocalFile(
        context: Context,
        bookId: String,
        file: File,
        originalFileName: String,
        defaultVoiceName: String,
        defaultVoiceRegion: String
    ): Book = TxtBookParser.parseTxtFile(
        context = context,
        bookId = bookId,
        txtFile = file,
        originalFileName = originalFileName,
        defaultVoiceName = defaultVoiceName,
        defaultVoiceRegion = defaultVoiceRegion
    )

    override fun extractChapters(file: File): List<BookChapter> =
        TxtBookParser.extractTxtChapters(file)

    override fun loadChapterSentences(
        file: File,
        entryHref: String,
        chapterTitle: String
    ): Pair<List<TranscriptSentence>, Int> =
        TxtBookParser.loadTxtChapterSentences(file, entryHref, chapterTitle)
}

/**
 * Central registry resolving the appropriate [DocumentParserStrategy] by [BookFormat] or file extension.
 */
object DocumentParserRegistry {
    private val strategies: Map<BookFormat, DocumentParserStrategy> = mapOf(
        BookFormat.EPUB to EpubParserStrategy,
        BookFormat.PDF to PdfParserStrategy,
        BookFormat.TXT to TxtParserStrategy
    )

    fun get(format: BookFormat): DocumentParserStrategy =
        strategies[format] ?: EpubParserStrategy

    fun resolveByExtension(extension: String): DocumentParserStrategy = when (extension.lowercase(Locale.ROOT).trimStart('.')) {
        "pdf" -> PdfParserStrategy
        "txt" -> TxtParserStrategy
        else -> EpubParserStrategy
    }

    fun resolveByFileName(fileName: String): DocumentParserStrategy {
        val ext = fileName.substringAfterLast('.', "")
        return resolveByExtension(ext)
    }
}
