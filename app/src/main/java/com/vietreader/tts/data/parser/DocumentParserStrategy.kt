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
    val fileExtension: String
    val mimeTypes: Set<String>

    fun matchesMagicBytes(header: ByteArray, bytesRead: Int): Boolean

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
    override val fileExtension: String = "epub"
    override val mimeTypes: Set<String> = setOf("application/epub+zip", "application/epub")

    override fun matchesMagicBytes(header: ByteArray, bytesRead: Int): Boolean {
        // ZIP local file header signature: 0x50 0x4B 0x03 0x04 ('PK\u0003\u0004')
        return bytesRead >= 4 &&
            header[0] == 0x50.toByte() &&
            header[1] == 0x4B.toByte() &&
            (header[2] == 0x03.toByte() || header[2] == 0x05.toByte())
    }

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
    override val fileExtension: String = "pdf"
    override val mimeTypes: Set<String> = setOf("application/pdf", "application/x-pdf")

    override fun matchesMagicBytes(header: ByteArray, bytesRead: Int): Boolean {
        // "%PDF-"
        return bytesRead >= 4 &&
            header[0] == 0x25.toByte() &&
            header[1] == 0x50.toByte() &&
            header[2] == 0x44.toByte() &&
            header[3] == 0x46.toByte()
    }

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
    override val fileExtension: String = "txt"
    override val mimeTypes: Set<String> = setOf("text/plain", "text/txt")

    override fun matchesMagicBytes(header: ByteArray, bytesRead: Int): Boolean {
        if (bytesRead <= 0) return false
        if (PdfParserStrategy.matchesMagicBytes(header, bytesRead) ||
            EpubParserStrategy.matchesMagicBytes(header, bytesRead)
        ) {
            return false
        }
        var nulCount = 0
        for (i in 0 until bytesRead) {
            if (header[i] == 0.toByte()) nulCount++
        }
        val hasUtf16Bom = bytesRead >= 2 &&
            ((header[0] == 0xFF.toByte() && header[1] == 0xFE.toByte()) ||
                (header[0] == 0xFE.toByte() && header[1] == 0xFF.toByte()))
        return hasUtf16Bom || nulCount == 0
    }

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
 * Central Factory/Registry resolving the appropriate [DocumentParserStrategy] by magic bytes,
 * extension, or MIME type.
 */
object DocumentParserRegistry {
    private val allStrategies: List<DocumentParserStrategy> = listOf(
        PdfParserStrategy,
        TxtParserStrategy,
        EpubParserStrategy
    )

    private val strategiesByFormat: Map<BookFormat, DocumentParserStrategy> =
        allStrategies.associateBy { it.format }

    fun get(format: BookFormat): DocumentParserStrategy =
        strategiesByFormat[format] ?: EpubParserStrategy

    fun resolveByExtension(extension: String): DocumentParserStrategy {
        val norm = extension.lowercase(Locale.ROOT).trimStart('.')
        return allStrategies.firstOrNull { it.fileExtension == norm } ?: EpubParserStrategy
    }

    fun resolveByFileName(fileName: String): DocumentParserStrategy {
        val ext = fileName.substringAfterLast('.', "")
        return resolveByExtension(ext)
    }

    fun resolveForImport(
        displayName: String?,
        mimeType: String?,
        headerBytes: ByteArray?,
        headerLength: Int
    ): DocumentParserStrategy {
        if (headerBytes != null && headerLength > 0) {
            if (PdfParserStrategy.matchesMagicBytes(headerBytes, headerLength)) {
                return PdfParserStrategy
            }
            if (EpubParserStrategy.matchesMagicBytes(headerBytes, headerLength)) {
                return EpubParserStrategy
            }
        }
        val ext = displayName.orEmpty().substringAfterLast('.', "").lowercase(Locale.ROOT)
        allStrategies.firstOrNull { it.fileExtension == ext }?.let { return it }

        val normMime = mimeType.orEmpty().substringBefore(';').trim().lowercase(Locale.ROOT)
        if (normMime.isNotEmpty()) {
            allStrategies.firstOrNull { normMime in it.mimeTypes }?.let { return it }
        }

        if (headerBytes != null && headerLength > 0 && TxtParserStrategy.matchesMagicBytes(headerBytes, headerLength)) {
            return TxtParserStrategy
        }
        return EpubParserStrategy
    }
}
