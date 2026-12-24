package com.vietreader.tts.data.local

import android.content.Context
import androidx.compose.runtime.Immutable

/**
 * Snapshot of a book's hot reading/playback progress persisted in O(1) per update,
 * avoiding full-library JSON serialization on every sentence or playback tick.
 */
@Immutable
data class BookProgressSnapshot(
    val currentChapterNumber: Int,
    val currentSentenceIndex: Int,
    val currentChapterProgressPercent: Int,
    val progressPercent: Int,
    val currentPositionSeconds: Int,
    val lastReadEpochMillis: Long
)

/**
 * Dedicated O(1) key-value store for per-book playback progress backed by SharedPreferences.
 */
class PlaybackProgressStore(context: Context) {

    companion object {
        private const val PREFS_NAME = "wordwave_playback_progress"
        private const val KEY_PREFIX = "prog_"
        private const val VOICE_KEY_PREFIX = "voice_"
        private const val FORMAT_VERSION = "v1"
        private const val FIELD_SEPARATOR = '|'

        internal fun encode(snapshot: BookProgressSnapshot): String {
            return buildString(64) {
                append(FORMAT_VERSION)
                append(FIELD_SEPARATOR)
                append(snapshot.currentChapterNumber.coerceAtLeast(1))
                append(FIELD_SEPARATOR)
                append(snapshot.currentSentenceIndex.coerceAtLeast(0))
                append(FIELD_SEPARATOR)
                append(snapshot.currentChapterProgressPercent.coerceIn(0, 100))
                append(FIELD_SEPARATOR)
                append(snapshot.progressPercent.coerceIn(0, 100))
                append(FIELD_SEPARATOR)
                append(snapshot.currentPositionSeconds.coerceAtLeast(0))
                append(FIELD_SEPARATOR)
                append(snapshot.lastReadEpochMillis.coerceAtLeast(0L))
            }
        }

        internal fun decode(raw: String?): BookProgressSnapshot? {
            if (raw.isNullOrBlank()) return null
            val parts = raw.split(FIELD_SEPARATOR)
            if (parts.size != 7 || parts[0] != FORMAT_VERSION) return null
            val chapter = parts[1].toIntOrNull()?.coerceAtLeast(1) ?: return null
            val sentence = parts[2].toIntOrNull()?.coerceAtLeast(0) ?: return null
            val chapPct = parts[3].toIntOrNull()?.coerceIn(0, 100) ?: return null
            val overallPct = parts[4].toIntOrNull()?.coerceIn(0, 100) ?: return null
            val posSec = parts[5].toIntOrNull()?.coerceAtLeast(0) ?: return null
            val lastRead = parts[6].toLongOrNull()?.coerceAtLeast(0L) ?: return null
            return BookProgressSnapshot(
                currentChapterNumber = chapter,
                currentSentenceIndex = sentence,
                currentChapterProgressPercent = chapPct,
                progressPercent = overallPct,
                currentPositionSeconds = posSec,
                lastReadEpochMillis = lastRead
            )
        }
    }

    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun saveProgress(bookId: String, snapshot: BookProgressSnapshot) {
        if (bookId.isBlank()) return
        prefs.edit().putString("$KEY_PREFIX$bookId", encode(snapshot)).apply()
    }

    fun loadProgress(bookId: String): BookProgressSnapshot? {
        if (bookId.isBlank()) return null
        return decode(prefs.getString("$KEY_PREFIX$bookId", null))
    }

    fun removeProgress(bookId: String) {
        if (bookId.isBlank()) return
        prefs.edit().remove("$KEY_PREFIX$bookId").apply()
    }

    fun clearAll() {
        prefs.edit().clear().apply()
    }

    fun saveBookVoice(bookId: String, voiceName: String, voiceRegion: String) {
        if (bookId.isBlank() || voiceName.isBlank()) return
        val payload = "${voiceName.replace(FIELD_SEPARATOR, ' ')}$FIELD_SEPARATOR${voiceRegion.replace(FIELD_SEPARATOR, ' ')}"
        prefs.edit().putString("$VOICE_KEY_PREFIX$bookId", payload).commit()
    }

    fun saveAllBookVoices(bookIds: Collection<String>, voiceName: String, voiceRegion: String) {
        if (bookIds.isEmpty() || voiceName.isBlank()) return
        val payload = "${voiceName.replace(FIELD_SEPARATOR, ' ')}$FIELD_SEPARATOR${voiceRegion.replace(FIELD_SEPARATOR, ' ')}"
        val editor = prefs.edit()
        var hasEntry = false
        for (bookId in bookIds) {
            if (bookId.isNotBlank()) {
                editor.putString("$VOICE_KEY_PREFIX$bookId", payload)
                hasEntry = true
            }
        }
        if (hasEntry) {
            editor.commit()
        }
    }

    fun loadBookVoice(bookId: String): Pair<String, String>? {
        if (bookId.isBlank()) return null
        val raw = prefs.getString("$VOICE_KEY_PREFIX$bookId", null) ?: return null
        val sepIdx = raw.indexOf(FIELD_SEPARATOR)
        if (sepIdx <= 0) return null
        val name = raw.substring(0, sepIdx).trim()
        val region = raw.substring(sepIdx + 1).trim()
        return if (name.isNotBlank()) name to region else null
    }

    fun removeBookVoice(bookId: String) {
        if (bookId.isBlank()) return
        prefs.edit().remove("$VOICE_KEY_PREFIX$bookId").commit()
    }
}
