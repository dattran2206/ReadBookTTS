package com.vietreader.tts.data.parser

import android.util.Log
import com.vietreader.tts.domain.model.BookChapter
import java.io.File

/**
 * Shared atomic TSV writer for `.chapters.v2.idx` chapter-index caches across EPUB, PDF, and TXT parsers.
 */
object ChaptersIndexCache {

    private const val TAG = "ChaptersIndexCache"

    fun cacheFileFor(bookFile: File): File =
        File(bookFile.parentFile, "${bookFile.nameWithoutExtension}.chapters.v2.idx")

    fun save(bookFile: File, chapters: List<BookChapter>) {
        val parent = bookFile.parentFile ?: return
        val cacheFile = cacheFileFor(bookFile)
        val tmpFile = File(parent, "${bookFile.nameWithoutExtension}.chapters.v2.idx.tmp")
        try {
            tmpFile.bufferedWriter(Charsets.UTF_8).use { writer ->
                for (ch in chapters) {
                    val cleanTitle = ch.title.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ')
                    val cleanHref = ch.entryHref.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ')
                    writer.write("${ch.number}\t$cleanHref\t$cleanTitle\t${ch.durationLabel}\n")
                }
            }
            if (!tmpFile.renameTo(cacheFile)) {
                tmpFile.copyTo(cacheFile, overwrite = true)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed writing chapters index cache for ${bookFile.name}: ${e.message}", e)
        } finally {
            if (tmpFile.exists()) {
                runCatching { tmpFile.delete() }
            }
        }
    }
}
