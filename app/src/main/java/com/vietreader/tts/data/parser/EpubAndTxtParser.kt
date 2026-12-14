package com.vietreader.tts.data.parser

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import android.util.LruCache
import android.util.Xml
import com.vietreader.tts.domain.model.Book
import com.vietreader.tts.domain.model.BookChapter
import com.vietreader.tts.domain.model.BookFormat
import com.vietreader.tts.domain.model.ChapterStatus
import com.vietreader.tts.domain.model.CoverGradient
import com.vietreader.tts.domain.model.TranscriptSentence
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.URLDecoder
import java.util.Locale
import java.util.zip.ZipFile
import kotlin.math.roundToInt

/**
 * Universal high-performance EPUB & TXT book parser supporting:
 * 1. Huge web novels (2,000+ chapters like "Tiên Nghịch") via random-access [ZipFile] lazy loading
 * 2. Split-file & anchor-based commercial/PRC-converted EPUBs (like "Điệp Viên Hoàn Hảo X6")
 *    via TOC-driven spine-range merging and `#anchor` boundary slicing.
 */
object EpubAndTxtParser {

    private const val TAG = "EpubAndTxtParser"

    private val CHAPTER_PREFIX_REGEX = Regex(
        "^(?:chương|phần|hồi|quyển|chapter)\\s*(\\d+)\\s*[:.\\-–—]?\\s*(.*)$",
        RegexOption.IGNORE_CASE
    )
    private val CONTINUATION_CHAPTER_REGEX = Regex(
        "^.*\\(\\s*(?:tt|tiếp|tiếp theo)\\s*\\).*$",
        RegexOption.IGNORE_CASE
    )
    private val DURATION_LABEL_REGEX = Regex("^\\d+(?::\\d{2}){1,2}$")
    private const val MAX_EPUB_COVER_BYTES = 10L * 1024L * 1024L
    private const val MAX_EPUB_TEXT_ENTRY_BYTES = 5L * 1024L * 1024L

    internal class BoundedInputStream(
        private val delegate: InputStream,
        private val maxBytes: Long,
        private val entryName: String = "entry"
    ) : InputStream() {
        private var bytesRead: Long = 0L

        override fun read(): Int {
            val b = delegate.read()
            if (b != -1) {
                bytesRead++
                if (bytesRead > maxBytes) {
                    throw IOException("EPUB entry '$entryName' exceeds safety size limit ($maxBytes bytes)")
                }
            }
            return b
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val read = delegate.read(b, off, len)
            if (read > 0) {
                bytesRead += read.toLong()
                if (bytesRead > maxBytes) {
                    throw IOException("EPUB entry '$entryName' exceeds safety size limit ($maxBytes bytes)")
                }
            }
            return read
        }

        override fun close() {
            delegate.close()
        }
    }

    private data class TocEntry(
        val label: String,
        val zipHref: String,
        val anchorId: String?
    )

    data class ParsedOpfData(
        val title: String,
        val author: String,
        val description: String,
        val seriesGenre: String,
        val coverHref: String?,
        val chapters: List<BookChapter>
    )

    /**
     * Sanitizes external document file names to guard against Path Traversal
     * and invalid file system characters.
     */
    fun sanitizeFileName(rawName: String): String {
        val base = rawName.substringBeforeLast('.')
        val ext = rawName.substringAfterLast('.', "")
        val safeBase = base
            .replace(Regex("[/\\\\:*?\"<>|\\x00-\\x1F]"), "_")
            .replace(Regex("\\.{2,}"), "_")
            .trim()
            .take(100)
            .ifBlank { "book_${System.currentTimeMillis()}" }
        val safeExt = ext
            .replace(Regex("[^a-zA-Z0-9]"), "")
            .lowercase(Locale.ROOT)
            .take(10)
        return if (safeExt.isNotEmpty()) "$safeBase.$safeExt" else safeBase
    }

    /**
     * Imports a `.epub` or `.txt` document from a content [Uri] into app-private storage
     * and returns a fully populated [Book] with Chapter 1 loaded.
     */
    fun importBookFromUri(
        context: Context,
        uri: Uri,
        defaultVoiceName: String = "Giọng hệ thống 1",
        defaultVoiceRegion: String = "Ngoại tuyến"
    ): Result<Book> = runCatching {
        val rawDisplayName = resolveDisplayName(context, uri) ?: "Sach_moi.epub"
        val displayName = sanitizeFileName(rawDisplayName)
        val lower = displayName.lowercase(Locale.ROOT)
        val isTxt = lower.endsWith(".txt")
        val isPdf = lower.endsWith(".pdf")
        val bookId = "book_${System.currentTimeMillis()}"

        val booksDir = File(context.filesDir, "books").apply { mkdirs() }
        val extension = when {
            isPdf -> "pdf"
            isTxt -> "txt"
            else -> "epub"
        }
        val destFile = File(booksDir, "$bookId.$extension")

        context.contentResolver.openInputStream(uri)?.use { input ->
            FileOutputStream(destFile).use { output ->
                input.copyTo(output, bufferSize = 32 * 1024)
            }
        } ?: error("Không thể mở tệp sách từ bộ nhớ thiết bị")

        when {
            isPdf -> {
                PdfBookParser.parsePdfFile(
                    context = context,
                    bookId = bookId,
                    pdfFile = destFile,
                    originalFileName = displayName,
                    defaultVoiceName = defaultVoiceName,
                    defaultVoiceRegion = defaultVoiceRegion
                )
            }
            isTxt -> {
                TxtBookParser.parseTxtFile(
                    context = context,
                    bookId = bookId,
                    txtFile = destFile,
                    originalFileName = displayName,
                    defaultVoiceName = defaultVoiceName,
                    defaultVoiceRegion = defaultVoiceRegion
                )
            }
            else -> {
                parseLocalEpubFile(
                    context = context,
                    bookId = bookId,
                    epubFile = destFile,
                    originalFileName = displayName,
                    defaultVoiceName = defaultVoiceName,
                    defaultVoiceRegion = defaultVoiceRegion
                )
            }
        }
    }.onFailure { err ->
        if (err is kotlin.coroutines.cancellation.CancellationException) throw err
    }

    /**
     * Parses a local `.epub` file into a [Book], extracting cover image and chapter index cache.
     */
    fun parseLocalEpubFile(
        context: Context,
        bookId: String,
        epubFile: File,
        originalFileName: String,
        defaultVoiceName: String = "Giọng hệ thống 1",
        defaultVoiceRegion: String = "Ngoại tuyến"
    ): Book {
        val coversDir = File(context.filesDir, "covers").apply { mkdirs() }
        var coverFilePath: String? = null
        var coverGradient = CoverGradient(
            startColorHex = 0xFF5D2A0C,
            centerColorHex = 0xFF3E1B07,
            endColorHex = 0xFF210D03
        )

        val opfData = ZipFile(epubFile).use { zip ->
            val opfEntryPath = findOpfPath(zip) ?: "metadata.opf"
            val opfBaseDir = opfEntryPath.substringBeforeLast('/', "").let {
                if (it.isEmpty()) "" else "$it/"
            }

            val parsed = parseOpfAndToc(zip, opfEntryPath, opfBaseDir, originalFileName)

            val coverCandidatePath = parsed.coverHref?.let { resolveZipPath(opfBaseDir, it) }
                ?: findFallbackCoverEntry(zip)
            if (coverCandidatePath != null) {
                val coverEntry = findZipEntryCompat(zip, coverCandidatePath)
                if (coverEntry != null) {
                    val outCoverFile = File(coversDir, "$bookId.jpg")
                    BoundedInputStream(
                        delegate = zip.getInputStream(coverEntry),
                        maxBytes = MAX_EPUB_COVER_BYTES,
                        entryName = coverEntry.name
                    ).use { input ->
                        FileOutputStream(outCoverFile).use { output ->
                            input.copyTo(output)
                        }
                    }
                    if (outCoverFile.exists() && outCoverFile.length() > 0) {
                        coverFilePath = outCoverFile.absolutePath
                        extractGradientFromImage(outCoverFile)?.let { coverGradient = it }
                    }
                }
            }

            parsed
        }

        saveChaptersIndexCache(epubFile, opfData.chapters)

        val firstChapter = opfData.chapters.firstOrNull() ?: BookChapter(
            number = 1,
            title = "Mở đầu",
            durationLabel = "15:00",
            status = ChapterStatus.PLAYING,
            progressPercent = 0,
            remainingLabel = "Còn 15:00",
            entryHref = ""
        )

        val (firstSentences, firstDurationSec) = if (firstChapter.entryHref.isNotBlank()) {
            loadEpubChapterSentences(
                epubFilePath = epubFile.absolutePath,
                entryHref = firstChapter.entryHref,
                chapterTitle = firstChapter.title
            )
        } else {
            VietnameseSentenceTokenizer.tokenizePlainTextChapter(
                rawText = opfData.description.ifBlank { opfData.title },
                chapterTitleToStrip = firstChapter.title
            )
        }

        val totalChapters = opfData.chapters.size.coerceAtLeast(1)
        val estimatedTotalMinutes = (totalChapters * (firstDurationSec / 60f).coerceAtLeast(6f)).roundToInt()
        val totalDurationFormatted = if (estimatedTotalMinutes >= 60) {
            "${estimatedTotalMinutes / 60}g ${estimatedTotalMinutes % 60}p"
        } else {
            "${estimatedTotalMinutes}p"
        }

        val firstDurationLabel = VietnameseSentenceTokenizer.formatTimestamp(firstDurationSec)
        val updatedChapters = opfData.chapters.mapIndexed { idx, ch ->
            if (idx == 0) {
                ch.copy(
                    durationLabel = firstDurationLabel,
                    status = ChapterStatus.PLAYING,
                    progressPercent = 0,
                    remainingLabel = "Còn $firstDurationLabel"
                )
            } else {
                ch
            }
        }

        val now = System.currentTimeMillis()
        return Book(
            id = bookId,
            title = opfData.title,
            author = opfData.author,
            categoryBadge = if (opfData.seriesGenre.isNotBlank()) opfData.seriesGenre else "Sách EPUB",
            genreLabel = if (opfData.seriesGenre.isNotBlank()) opfData.seriesGenre else "Tiểu thuyết / Ký sự",
            totalDurationFormatted = totalDurationFormatted,
            totalChaptersCount = totalChapters,
            synopsis = opfData.description.ifBlank {
                "Tác phẩm ${opfData.title} của tác giả ${opfData.author}, gồm $totalChapters chương/phần."
            },
            currentChapterTitle = firstChapter.fullDisplayTitle,
            currentChapterShortLabel = "Chương ${firstChapter.number}",
            progressPercent = 0,
            remainingTimeLabel = "Còn $firstDurationLabel",
            voiceName = defaultVoiceName,
            voiceRegion = defaultVoiceRegion,
            format = BookFormat.EPUB,
            coverGradient = coverGradient,
            isNew = true,
            isImported = true,
            isCompleted = false,
            addedAtEpochMillis = now,
            lastReadEpochMillis = now,
            totalDurationSeconds = firstDurationSec,
            currentPositionSeconds = 0,
            sentences = firstSentences,
            chapters = updatedChapters,
            bookmarks = emptyList(),
            epubFilePath = epubFile.absolutePath,
            coverImagePath = coverFilePath,
            currentChapterNumber = firstChapter.number
        )
    }

    private val chapterSentencesMemoryCache = LruCache<String, Pair<List<TranscriptSentence>, Int>>(50)

    /**
     * Retrieves cached parsed sentences for a chapter if previously loaded into RAM.
     */
    fun getCachedSentences(epubFilePath: String, entryHref: String): Pair<List<TranscriptSentence>, Int>? {
        val cacheKey = "$epubFilePath::$entryHref"
        return synchronized(chapterSentencesMemoryCache) {
            chapterSentencesMemoryCache.get(cacheKey)
        }
    }

    /**
     * Loads and tokenizes a single chapter on-demand from `.epub`, `.pdf`, or `.txt`.
     * Results are automatically cached in RAM to make reopening chapters instantaneous (0ms).
     */
    fun loadEpubChapterSentences(
        epubFilePath: String,
        entryHref: String,
        chapterTitle: String = ""
    ): Pair<List<TranscriptSentence>, Int> {
        val cacheKey = "$epubFilePath::$entryHref"
        synchronized(chapterSentencesMemoryCache) {
            val cached = chapterSentencesMemoryCache.get(cacheKey)
            if (cached != null) return cached
        }

        val file = File(epubFilePath)
        if (!file.exists()) {
            return VietnameseSentenceTokenizer.tokenizePlainTextChapter(
                "Không tìm thấy tệp sách gốc trên thiết bị.",
                chapterTitle
            )
        }

        var loadSucceeded = true
        val result = if (file.extension.equals("pdf", ignoreCase = true)) {
            PdfBookParser.loadPdfChapterSentences(file, entryHref, chapterTitle)
        } else if (file.extension.equals("txt", ignoreCase = true)) {
            TxtBookParser.loadTxtChapterSentences(file, entryHref, chapterTitle)
        } else {
            try {
                ZipFile(file).use { zip ->
                    val segmentSpecs = entryHref.split(';').filter { it.isNotBlank() }
                    val combinedHtml = StringBuilder()

                    for (spec in segmentSpecs) {
                        val filePart = spec.substringBefore('#')
                        val anchorPart = spec.substringAfter('#', "")
                        val startAnchor = anchorPart.substringBefore('~', "").takeIf { it.isNotBlank() }
                        val endAnchor = anchorPart.substringAfter('~', "").takeIf { it.isNotBlank() }

                        val entry = findZipEntryCompat(zip, filePart) ?: continue
                        val rawHtml = BoundedInputStream(
                            delegate = zip.getInputStream(entry),
                            maxBytes = MAX_EPUB_TEXT_ENTRY_BYTES,
                            entryName = entry.name
                        ).bufferedReader(Charsets.UTF_8).use { it.readText() }
                        val slicedHtml = sliceHtmlByAnchors(rawHtml, startAnchor, endAnchor)
                        combinedHtml.append(slicedHtml).append("\n")
                    }

                    if (combinedHtml.isEmpty()) {
                        error("Không tìm thấy nội dung chương $entryHref")
                    }

                    VietnameseSentenceTokenizer.tokenizeHtmlChapter(combinedHtml.toString(), chapterTitle)
                }
            } catch (e: Exception) {
                loadSucceeded = false
                VietnameseSentenceTokenizer.tokenizePlainTextChapter(
                    "Không thể đọc nội dung chương này (${e.message}).",
                    chapterTitle
                )
            }
        }

        if (loadSucceeded) {
            synchronized(chapterSentencesMemoryCache) {
                chapterSentencesMemoryCache.put(cacheKey, result)
            }
        }
        return result
    }

    /**
     * Slices an HTML document string between optional `id="<startAnchor>"` and `id="<endAnchor>"` markers.
     */
    private fun sliceHtmlByAnchors(
        rawHtml: String,
        startAnchor: String?,
        endAnchor: String?
    ): String {
        val bodyStartIdx = rawHtml.indexOf("<body", ignoreCase = true).let { idx ->
            if (idx >= 0) rawHtml.indexOf('>', idx).takeIf { it >= 0 }?.plus(1) ?: 0 else 0
        }
        val bodyEndIdx = rawHtml.lastIndexOf("</body>", ignoreCase = true).takeIf { it > bodyStartIdx }
            ?: rawHtml.length

        var sliceStart = bodyStartIdx
        var sliceEnd = bodyEndIdx

        if (!startAnchor.isNullOrBlank()) {
            val anchorPos = findAnchorPosition(rawHtml, startAnchor, bodyStartIdx)
            if (anchorPos in bodyStartIdx until bodyEndIdx) {
                sliceStart = anchorPos
            }
        }

        if (!endAnchor.isNullOrBlank()) {
            val anchorPos = findAnchorPosition(rawHtml, endAnchor, sliceStart)
            if (anchorPos in sliceStart..bodyEndIdx) {
                sliceEnd = anchorPos
            }
        }

        return if (sliceStart < sliceEnd) {
            rawHtml.substring(sliceStart, sliceEnd)
        } else {
            rawHtml
        }
    }

    private fun findAnchorPosition(html: String, anchorId: String, startFrom: Int): Int {
        val pattern = Regex("""id\s*=\s*["']${Regex.escape(anchorId)}["']""", RegexOption.IGNORE_CASE)
        val match = pattern.find(html, startFrom) ?: return -1
        // Walk backwards to the opening `<` of the element carrying this id
        val tagStart = html.lastIndexOf('<', match.range.first)
        return if (tagStart >= 0) tagStart else match.range.first
    }

    /**
     * Reloads the cached [BookChapter] list for an imported EPUB/TXT book in a few milliseconds.
     */
    fun loadCachedChapters(
        epubFilePath: String,
        currentChapterNumber: Int,
        currentProgressPercent: Int
    ): List<BookChapter> {
        val bookFile = File(epubFilePath)
        val cacheFile = File(bookFile.parentFile, "${bookFile.nameWithoutExtension}.chapters.v2.idx")
        val existingChapters = if (cacheFile.exists()) {
            readChaptersCacheFile(cacheFile, currentChapterNumber, currentProgressPercent)
        } else {
            emptyList()
        }
        if (existingChapters.isNotEmpty() || !bookFile.exists()) {
            return existingChapters
        }

        // Self-heal missing or corrupted/empty cache from original book file
        rebuildChaptersIndexCache(bookFile)
        if (!cacheFile.exists()) return emptyList()
        return readChaptersCacheFile(cacheFile, currentChapterNumber, currentProgressPercent)
    }

    private fun rebuildChaptersIndexCache(bookFile: File) {
        when {
            bookFile.extension.equals("epub", true) -> {
                runCatching {
                    ZipFile(bookFile).use { zip ->
                        val opfEntryPath = findOpfPath(zip) ?: "metadata.opf"
                        val opfBaseDir = opfEntryPath.substringBeforeLast('/', "").let {
                            if (it.isEmpty()) "" else "$it/"
                        }
                        val parsed = parseOpfAndToc(zip, opfEntryPath, opfBaseDir, bookFile.name)
                        saveChaptersIndexCache(bookFile, parsed.chapters)
                    }
                }.onFailure { e ->
                    Log.w(TAG, "Failed rebuilding EPUB chapters index cache for ${bookFile.name}", e)
                }
            }
            bookFile.extension.equals("pdf", true) -> {
                runCatching {
                    val chapters = PdfBookParser.extractPdfChapters(bookFile)
                    saveChaptersIndexCache(bookFile, chapters)
                }.onFailure { e ->
                    Log.w(TAG, "Failed rebuilding PDF chapters index cache for ${bookFile.name}", e)
                }
            }
            bookFile.extension.equals("txt", true) -> {
                runCatching {
                    val chapters = TxtBookParser.extractTxtChapters(bookFile)
                    saveChaptersIndexCache(bookFile, chapters)
                }.onFailure { e ->
                    Log.w(TAG, "Failed rebuilding TXT chapters index cache for ${bookFile.name}", e)
                }
            }
        }
    }

    private fun readChaptersCacheFile(
        cacheFile: File,
        currentChapterNumber: Int,
        currentProgressPercent: Int
    ): List<BookChapter> {
        return runCatching {
            cacheFile.useLines(Charsets.UTF_8) { lines ->
                parseCachedChaptersLines(lines, currentChapterNumber, currentProgressPercent)
            }
        }.getOrDefault(emptyList())
    }

    internal fun parseCachedChaptersLines(
        lines: Sequence<String>,
        currentChapterNumber: Int,
        currentProgressPercent: Int
    ): List<BookChapter> {
        return lines.mapNotNull { line ->
            val parts = line.split('\t')
            if (parts.size < 4) return@mapNotNull null
            val num = parts[0].toIntOrNull() ?: return@mapNotNull null

            val col3IsDuration = DURATION_LABEL_REGEX.matches(parts[3].trim())
            val col2IsDuration = DURATION_LABEL_REGEX.matches(parts[2].trim())
            val isV2Layout = when {
                col3IsDuration -> true
                col2IsDuration -> false
                else -> {
                    val p1 = parts[1].lowercase(Locale.ROOT)
                    p1.contains('#') || p1.contains(';') ||
                        p1.endsWith(".xhtml") || p1.endsWith(".html") ||
                        p1.endsWith(".htm") || p1.endsWith(".xml") ||
                        p1.all { it.isDigit() || it == ':' }
                }
            }
            val href = if (isV2Layout) parts[1] else parts[3]
            val title = if (isV2Layout) parts[2] else parts[1]
            val durationLabel = if (isV2Layout) parts[3] else parts[2]
            if (href.isBlank()) return@mapNotNull null

            val status = when {
                num < currentChapterNumber -> ChapterStatus.COMPLETED
                num == currentChapterNumber -> ChapterStatus.PLAYING
                else -> ChapterStatus.UNPLAYED
            }
            val progress = when {
                num < currentChapterNumber -> 100
                num == currentChapterNumber -> currentProgressPercent
                else -> 0
            }
            val remaining = if (num == currentChapterNumber) "Còn $durationLabel" else ""

            BookChapter(
                number = num,
                title = title,
                durationLabel = durationLabel,
                status = status,
                progressPercent = progress,
                remainingLabel = remaining,
                entryHref = href
            )
        }.toList()
    }

    private fun saveChaptersIndexCache(bookFile: File, chapters: List<BookChapter>) {
        val cacheFile = File(bookFile.parentFile, "${bookFile.nameWithoutExtension}.chapters.v2.idx")
        val tmpFile = File(bookFile.parentFile, "${bookFile.nameWithoutExtension}.chapters.v2.idx.tmp")
        var moved = false
        try {
            tmpFile.bufferedWriter(Charsets.UTF_8).use { writer ->
                for (ch in chapters) {
                    val safeTitle = ch.title.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ')
                    val safeHref = ch.entryHref.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ')
                    writer.write("${ch.number}\t$safeHref\t$safeTitle\t${ch.durationLabel}\n")
                }
            }
            if (tmpFile.renameTo(cacheFile)) {
                moved = true
            } else {
                tmpFile.copyTo(cacheFile, overwrite = true)
                moved = true
            }
        } catch (_: Exception) {
        } finally {
            if (!moved && tmpFile.exists()) {
                tmpFile.delete()
            } else if (tmpFile.exists()) {
                tmpFile.delete()
            }
        }
    }

    private fun parseOpfAndToc(
        zip: ZipFile,
        opfEntryPath: String,
        opfBaseDir: String,
        fallbackFileName: String
    ): ParsedOpfData {
        var title = ""
        var author = ""
        var description = ""
        var seriesGenre = ""
        var coverMetaId: String? = null
        var tocItemId: String? = null

        val manifestHrefById = LinkedHashMap<String, String>()
        val spineIds = ArrayList<String>(2200)

        val opfEntry = findZipEntryCompat(zip, opfEntryPath)
        if (opfEntry != null) {
            BoundedInputStream(
                delegate = zip.getInputStream(opfEntry),
                maxBytes = MAX_EPUB_TEXT_ENTRY_BYTES,
                entryName = opfEntry.name
            ).use { stream ->
                val parser = Xml.newPullParser()
                parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
                parser.setInput(stream, "UTF-8")

                var event = parser.eventType
                while (event != XmlPullParser.END_DOCUMENT) {
                    if (event == XmlPullParser.START_TAG) {
                        val tagName = parser.name.lowercase()
                        when {
                            tagName == "dc:title" || tagName.endsWith(":title") -> {
                                val text = parser.nextText().trim()
                                if (title.isBlank() && text.isNotBlank()) title = text
                            }
                            tagName == "dc:creator" || tagName.endsWith(":creator") -> {
                                val text = parser.nextText().trim()
                                if (author.isBlank() && text.isNotBlank()) author = text
                            }
                            tagName == "dc:description" || tagName.endsWith(":description") -> {
                                val rawDesc = parser.nextText().trim()
                                if (description.isBlank() && rawDesc.isNotBlank()) {
                                    description = cleanBookDescription(rawDesc)
                                }
                            }
                            tagName == "meta" -> {
                                val metaName = parser.getAttributeValue(null, "name")?.lowercase()
                                val metaContent = parser.getAttributeValue(null, "content")?.trim()
                                if (metaName == "cover" && !metaContent.isNullOrBlank()) {
                                    coverMetaId = metaContent
                                } else if (metaName == "calibre:series" && !metaContent.isNullOrBlank()) {
                                    seriesGenre = metaContent
                                }
                            }
                            tagName == "item" -> {
                                val id = parser.getAttributeValue(null, "id")
                                val href = parser.getAttributeValue(null, "href")
                                val properties = parser.getAttributeValue(null, "properties") ?: ""
                                if (!id.isNullOrBlank() && !href.isNullOrBlank()) {
                                    manifestHrefById[id] = decodeHref(href)
                                    if (properties.contains("cover-image") && coverMetaId == null) {
                                        coverMetaId = id
                                    }
                                }
                            }
                            tagName == "spine" -> {
                                tocItemId = parser.getAttributeValue(null, "toc")
                            }
                            tagName == "itemref" -> {
                                val idref = parser.getAttributeValue(null, "idref")
                                if (!idref.isNullOrBlank()) {
                                    spineIds.add(idref)
                                }
                            }
                        }
                    }
                    event = parser.next()
                }
            }
        }

        val orderedSpineHrefs = if (spineIds.isNotEmpty()) {
            spineIds.mapNotNull { id ->
                manifestHrefById[id]?.substringBefore('#')?.let { resolveZipPath(opfBaseDir, it) }
            }
        } else {
            manifestHrefById.values
                .filter { it.endsWith(".html", true) || it.endsWith(".xhtml", true) || it.endsWith(".htm", true) }
                .map { resolveZipPath(opfBaseDir, it.substringBefore('#')) }
        }

        val tocHref = tocItemId?.let { manifestHrefById[it] } ?: "toc.ncx"
        val tocEntries = parseTocNcxEntries(zip, resolveZipPath(opfBaseDir, tocHref), opfBaseDir)

        val chapters = buildUniversalChapters(orderedSpineHrefs, tocEntries)

        val coverHref = coverMetaId?.let { idOrHref ->
            manifestHrefById[idOrHref] ?: idOrHref
        } ?: manifestHrefById.entries.firstOrNull { (id, href) ->
            id.contains("cover", ignoreCase = true) &&
                (href.endsWith(".jpg", true) || href.endsWith(".jpeg", true) || href.endsWith(".png", true))
        }?.value

        val fallbackCleanTitle = fallbackFileName
            .substringBeforeLast('.')
            .split(" - ")
            .firstOrNull()
            ?.trim()
            .orEmpty()
            .ifBlank { "Sách EPUB" }

        val fallbackAuthor = fallbackFileName
            .substringBeforeLast('.')
            .split(" - ")
            .getOrNull(1)
            ?.trim()
            .orEmpty()
            .ifBlank { "Tác giả chưa rõ" }

        return ParsedOpfData(
            title = title.ifBlank { fallbackCleanTitle },
            author = author.ifBlank { fallbackAuthor },
            description = description,
            seriesGenre = seriesGenre,
            coverHref = coverHref,
            chapters = chapters
        )
    }

    /**
     * Universal Chapter Builder:
     * - When `toc.ncx` defines structured chapters (even when split across `index_split_XXX.html` files
     *   or anchored via `#filepos...`), builds chapters from `toc.ncx` and assigns every intermediate
     *   `<spine>` file and anchor boundary to the owning chapter, while automatically merging `(tt)` continuations!
     * - When `toc.ncx` is absent, falls back to 1 chapter per `<spine>` HTML item.
     */
    private fun buildUniversalChapters(
        orderedSpineHrefs: List<String>,
        rawTocEntries: List<TocEntry>
    ): List<BookChapter> {
        val spineIndexByHref = HashMap<String, Int>(orderedSpineHrefs.size * 2)
        orderedSpineHrefs.forEachIndexed { idx, href ->
            spineIndexByHref[href] = idx
        }

        // Filter TOC entries that actually exist in spine and merge "(tt)" continuation entries
        val validToc = rawTocEntries.filter { spineIndexByHref.containsKey(it.zipHref) }
        val mergedToc = ArrayList<TocEntry>(validToc.size)
        for (entry in validToc) {
            if (mergedToc.isNotEmpty() && CONTINUATION_CHAPTER_REGEX.matches(entry.label.trim())) {
                // Continuation of previous chapter (e.g. "Chương 1 (tt)") -> merge into previous chapter's range!
                continue
            }
            mergedToc.add(entry)
        }

        if (mergedToc.size >= 2) {
            val result = ArrayList<BookChapter>(mergedToc.size)
            for (i in mergedToc.indices) {
                val current = mergedToc[i]
                val next = mergedToc.getOrNull(i + 1)

                val startSpineIdx = spineIndexByHref[current.zipHref] ?: continue
                val endSpineIdx = if (next != null) {
                    val nextIdx = spineIndexByHref[next.zipHref] ?: orderedSpineHrefs.lastIndex
                    // If next chapter starts at an anchor inside `nextIdx`, `nextIdx` is shared!
                    if (!next.anchorId.isNullOrBlank()) {
                        nextIdx.coerceAtLeast(startSpineIdx)
                    } else {
                        (nextIdx - 1).coerceAtLeast(startSpineIdx)
                    }
                } else {
                    orderedSpineHrefs.lastIndex
                }

                val segmentSpecs = mutableListOf<String>()
                for (sIdx in startSpineIdx..endSpineIdx) {
                    val fileHref = orderedSpineHrefs[sIdx]
                    val startAnchor = if (sIdx == startSpineIdx) current.anchorId else null
                    val endAnchor = if (next != null && sIdx == spineIndexByHref[next.zipHref] && !next.anchorId.isNullOrBlank()) {
                        next.anchorId
                    } else {
                        null
                    }

                    if (startAnchor != null || endAnchor != null) {
                        segmentSpecs.add("$fileHref#${startAnchor.orEmpty()}~${endAnchor.orEmpty()}")
                    } else {
                        segmentSpecs.add(fileHref)
                    }
                }

                val chapterNum = i + 1
                val cleanTitle = cleanChapterTitle(current.label, chapterNum)
                result.add(
                    BookChapter(
                        number = chapterNum,
                        title = cleanTitle,
                        durationLabel = "15:00",
                        status = if (chapterNum == 1) ChapterStatus.PLAYING else ChapterStatus.UNPLAYED,
                        progressPercent = 0,
                        remainingLabel = if (chapterNum == 1) "Còn 15:00" else "",
                        entryHref = segmentSpecs.joinToString(";")
                    )
                )
            }
            if (result.isNotEmpty()) return result
        }

        // Fallback: 1 chapter per spine HTML entry
        val chapters = ArrayList<BookChapter>(orderedSpineHrefs.size)
        var chapterCounter = 1
        for (fullZipHref in orderedSpineHrefs) {
            val baseFileName = fullZipHref.substringAfterLast('/').substringBeforeLast('.')
            if (orderedSpineHrefs.size > 1 &&
                (baseFileName.equals("cover", true) || baseFileName.equals("titlepage", true) || baseFileName.equals("nav", true))
            ) {
                continue
            }
            val cleanTitle = cleanChapterTitle(baseFileName, chapterCounter)
            chapters.add(
                BookChapter(
                    number = chapterCounter,
                    title = cleanTitle,
                    durationLabel = "14:30",
                    status = if (chapterCounter == 1) ChapterStatus.PLAYING else ChapterStatus.UNPLAYED,
                    progressPercent = 0,
                    remainingLabel = if (chapterCounter == 1) "Còn 14:30" else "",
                    entryHref = fullZipHref
                )
            )
            chapterCounter++
        }
        return chapters
    }

    private fun parseTocNcxEntries(
        zip: ZipFile,
        tocZipPath: String,
        opfBaseDir: String
    ): List<TocEntry> {
        val tocEntry = findZipEntryCompat(zip, tocZipPath) ?: return emptyList()
        val result = ArrayList<TocEntry>(2200)

        runCatching {
            BoundedInputStream(
                delegate = zip.getInputStream(tocEntry),
                maxBytes = MAX_EPUB_TEXT_ENTRY_BYTES,
                entryName = tocEntry.name
            ).use { stream ->
                val parser = Xml.newPullParser()
                parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
                parser.setInput(stream, "UTF-8")

                var currentLabel = ""
                var insideNavLabel = false
                var event = parser.eventType

                while (event != XmlPullParser.END_DOCUMENT) {
                    when (event) {
                        XmlPullParser.START_TAG -> {
                            when (parser.name.lowercase()) {
                                "navlabel" -> insideNavLabel = true
                                "text" -> if (insideNavLabel) {
                                    currentLabel = parser.nextText().trim()
                                }
                                "content" -> {
                                    val src = parser.getAttributeValue(null, "src")
                                    if (!src.isNullOrBlank() && currentLabel.isNotBlank()) {
                                        val decodedSrc = decodeHref(src)
                                        val filePart = decodedSrc.substringBefore('#')
                                        val anchorPart = decodedSrc.substringAfter('#', "").takeIf { it.isNotBlank() }
                                        result.add(
                                            TocEntry(
                                                label = currentLabel,
                                                zipHref = resolveZipPath(opfBaseDir, filePart),
                                                anchorId = anchorPart
                                            )
                                        )
                                        currentLabel = ""
                                    }
                                }
                            }
                        }
                        XmlPullParser.END_TAG -> {
                            if (parser.name.equals("navLabel", ignoreCase = true)) {
                                insideNavLabel = false
                            }
                        }
                    }
                    event = parser.next()
                }
            }
        }.onFailure { e ->
            Log.w(TAG, "Failed parsing EPUB TOC XML $tocZipPath", e)
        }
        return result
    }

    /**
     * Normalizes chapter titles across both web-novels ("Chương 1 Xa Nhà") and commercial books
     * ("Lời Nhà xuất bản", "Chương mở đầu: ...", "CHƯƠNG KẾT: MỘT CUỘC ĐỜI HAI MẶT PHI THƯỜNG").
     */
    fun cleanChapterTitle(rawTitle: String, chapterNumber: Int): String {
        val trimmed = rawTitle.trim().replace(Regex("\\s+"), " ")
        val match = CHAPTER_PREFIX_REGEX.matchEntire(trimmed)
        if (match != null) {
            val rest = match.groupValues[2].trim()
            return normalizeAllCapsTitle(rest.ifBlank { "Phần $chapterNumber" })
        }
        return normalizeAllCapsTitle(trimmed.ifBlank { "Phần $chapterNumber" })
    }

    /**
     * Converts shouty ALL-CAPS Vietnamese titles (e.g. "MỘT CUỘC ĐỜI HAI MẶT PHI THƯỜNG")
     * into readable sentence/title case while keeping short acronyms (like "X6", "CIA") intact.
     */
    private fun normalizeAllCapsTitle(text: String): String {
        val letters = text.filter { it.isLetter() }
        if (letters.length > 6 && letters.all { it.isUpperCase() }) {
            val lower = text.lowercase(Locale("vi", "VN"))
            return lower.replaceFirstChar { it.titlecase(Locale("vi", "VN")) }
        }
        return text
    }

    /**
     * Cleans `<dc:description>` HTML, removing Vinabook / store boilerplate lines if present.
     */
    private fun cleanBookDescription(rawDescHtml: String): String {
        val withLineBreaks = rawDescHtml
            .replace(Regex("<(br|p|div)[^>]*>", RegexOption.IGNORE_CASE), "\n")
        val plain = VietnameseSentenceTokenizer.cleanHtmlFragment(withLineBreaks)
        val lines = plain.lines()
            .map { it.trim() }
            .filter { line ->
                line.isNotBlank() &&
                    !line.startsWith("Tác giả:", ignoreCase = true) &&
                    !line.startsWith("Người dịch:", ignoreCase = true) &&
                    !line.startsWith("Nhà xuất bản:", ignoreCase = true) &&
                    !line.startsWith("Nhà phát hành:", ignoreCase = true) &&
                    !line.startsWith("Khổ sách:", ignoreCase = true) &&
                    !line.startsWith("Số trang:", ignoreCase = true)
            }
        return lines.joinToString("\n\n").ifBlank { plain }
    }

    private fun findOpfPath(zip: ZipFile): String? {
        val containerEntry = zip.getEntry("META-INF/container.xml") ?: return null
        return runCatching {
            BoundedInputStream(
                delegate = zip.getInputStream(containerEntry),
                maxBytes = MAX_EPUB_TEXT_ENTRY_BYTES,
                entryName = containerEntry.name
            ).use { stream ->
                val parser = Xml.newPullParser()
                parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
                parser.setInput(stream, "UTF-8")
                var event = parser.eventType
                while (event != XmlPullParser.END_DOCUMENT) {
                    if (event == XmlPullParser.START_TAG && parser.name.endsWith("rootfile")) {
                        val fullPath = parser.getAttributeValue(null, "full-path")
                        if (!fullPath.isNullOrBlank()) return@use fullPath
                    }
                    event = parser.next()
                }
                null
            }
        }.getOrNull()
    }

    private fun findZipEntryCompat(zip: ZipFile, candidatePath: String) =
        zip.getEntry(candidatePath)
            ?: zip.getEntry(decodeHref(candidatePath))
            ?: zip.getEntry(candidatePath.removePrefix("/"))

    private fun findFallbackCoverEntry(zip: ZipFile): String? {
        val entries = zip.entries()
        while (entries.hasMoreElements()) {
            val entry = entries.nextElement()
            val lower = entry.name.lowercase()
            if (lower.contains("cover") && (lower.endsWith(".jpg") || lower.endsWith(".jpeg") || lower.endsWith(".png"))) {
                return entry.name
            }
        }
        return null
    }

    private fun extractGradientFromImage(imageFile: File): CoverGradient? = runCatching {
        val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(imageFile.absolutePath, boundsOpts)
        var sampleSize = 1
        while (boundsOpts.outWidth / (sampleSize * 2) >= 128 && boundsOpts.outHeight / (sampleSize * 2) >= 128) {
            sampleSize *= 2
        }
        val opts = BitmapFactory.Options().apply { inSampleSize = sampleSize.coerceAtLeast(1) }
        val bmp = BitmapFactory.decodeFile(imageFile.absolutePath, opts) ?: return null
        try {
            val w = bmp.width.coerceAtLeast(1)
            val h = bmp.height.coerceAtLeast(1)

            val topPixel = darkenColor(bmp.getPixel(w / 2, h / 5), 0.72f)
            val midPixel = darkenColor(bmp.getPixel(w / 2, h / 2), 0.55f)
            val botPixel = darkenColor(bmp.getPixel(w / 2, (h * 4) / 5), 0.35f)

            CoverGradient(
                startColorHex = topPixel,
                centerColorHex = midPixel,
                endColorHex = botPixel
            )
        } finally {
            bmp.recycle()
        }
    }.onFailure { e ->
        Log.w(TAG, "Failed extracting gradient from cover image ${imageFile.name}", e)
    }.getOrNull()

    private fun darkenColor(argb: Int, factor: Float): Long {
        val r = (((argb shr 16) and 0xFF) * factor).roundToInt().coerceIn(18, 220)
        val g = (((argb shr 8) and 0xFF) * factor).roundToInt().coerceIn(12, 200)
        val b = ((argb and 0xFF) * factor).roundToInt().coerceIn(10, 200)
        return (0xFF000000L) or (r.toLong() shl 16) or (g.toLong() shl 8) or b.toLong()
    }

    internal fun resolveZipPath(baseDir: String, relativeHref: String): String {
        val cleaned = relativeHref.replace('\\', '/').trim()
        val combined = if (baseDir.isEmpty() || cleaned.startsWith("/") || cleaned.startsWith(baseDir)) {
            cleaned.removePrefix("/")
        } else {
            "${baseDir.removePrefix("/")}$cleaned"
        }
        val segments = ArrayDeque<String>()
        for (part in combined.split('/')) {
            when (part) {
                "", "." -> Unit
                ".." -> if (segments.isNotEmpty()) segments.removeLast()
                else -> segments.addLast(part)
            }
        }
        return segments.joinToString("/")
    }

    private fun decodeHref(raw: String): String = try {
        URLDecoder.decode(raw, "UTF-8")
    } catch (e: IllegalArgumentException) {
        Log.w(TAG, "Failed to URL-decode href: $raw", e)
        raw
    }

    private fun resolveDisplayName(context: Context, uri: Uri): String? = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0) return@use cursor.getString(idx)
            }
            null
        } ?: uri.lastPathSegment?.substringAfterLast('/')
    }.onFailure { e ->
        Log.w(TAG, "Failed resolving display name for uri=$uri", e)
    }.getOrNull()
}
