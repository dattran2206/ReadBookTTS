package com.vietreader.tts.data.local

import android.content.Context
import android.util.Log
import com.vietreader.tts.data.parser.EpubAndTxtParser
import com.vietreader.tts.domain.model.AmbientIconType
import com.vietreader.tts.domain.model.AmbientMusicSettings
import com.vietreader.tts.domain.model.AmbientTrack
import com.vietreader.tts.domain.model.AppSettings
import com.vietreader.tts.domain.model.Book
import com.vietreader.tts.domain.model.BookBookmark
import com.vietreader.tts.domain.model.BookFormat
import com.vietreader.tts.domain.model.CoverGradient
import com.vietreader.tts.domain.model.HighlightLevel
import com.vietreader.tts.domain.model.PronunciationRule
import com.vietreader.tts.domain.model.ReadingThemeMode
import com.vietreader.tts.domain.model.TranscriptSentence
import com.vietreader.tts.domain.model.VieNeuCacheRetentionPolicy
import com.vietreader.tts.domain.model.VoiceCatalog
import com.vietreader.tts.domain.model.VoiceInstallStatus
import com.vietreader.tts.domain.model.VoiceItem
import com.vietreader.tts.domain.model.VoiceTuningSettings
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.UUID

/**
 * Lightweight, fast local storage persisting imported books, reading progress, bookmarks,
 * voice management state, pronunciation dictionary, and appearance/audio settings across app restarts.
 */
class WordwaveLocalStorage(private val context: Context) {

    private val prefs = context.getSharedPreferences("wordwave_preferences", Context.MODE_PRIVATE)
    private val progressStore = PlaybackProgressStore(context)
    private val stateFile = File(context.filesDir, "wordwave_library_state.json")
    private val ioLock = Any()

    companion object {
        private const val TAG = "WordwaveLocalStorage"
        private val REMOVED_SAMPLE_IDS = setOf("demen", "sodo", "kieu", "tatden", "vangbong")
        const val CLOUD_BACKUP_NEWER_THRESHOLD_MS = 60_000L

        fun shouldSuggestRemoteBackup(
            remoteTimestampMillis: Long,
            localLastBackupMillis: Long,
            dismissedRemoteTimestampMillis: Long
        ): Boolean {
            if (remoteTimestampMillis <= 0L) return false
            if (remoteTimestampMillis == dismissedRemoteTimestampMillis) return false
            return remoteTimestampMillis > localLastBackupMillis + CLOUD_BACKUP_NEWER_THRESHOLD_MS
        }

        internal fun resolveStoredVoiceMetadata(
            rawVoiceName: String,
            fallbackRegion: String = "Miền Bắc"
        ): Pair<String, String> {
            val trimmed = rawVoiceName.trim()
            val exactMatch = VoiceCatalog.defaultVoiceItems.find {
                it.name.equals(trimmed, ignoreCase = true)
            }
            val systemMatch = if (exactMatch == null && trimmed.isNotBlank()) {
                VoiceCatalog.defaultVoiceItems.find { item ->
                    val sysName = item.systemVoiceName ?: return@find false
                    trimmed.equals(sysName, ignoreCase = true) ||
                        (trimmed.startsWith("vi-vn-", ignoreCase = true) &&
                            trimmed.contains(VoiceCatalog.extractVariantKey(sysName), ignoreCase = true))
                }
            } else {
                null
            }
            val matchedVoice = exactMatch ?: systemMatch
            val resolvedName = matchedVoice?.name
                ?: trimmed.takeIf { it.isNotBlank() }
                ?: VoiceCatalog.defaultSystemVoiceItems.first().name
            val resolvedRegion = if (matchedVoice != null) {
                if (matchedVoice.isAiVoice) "AI • ${matchedVoice.gender}" else matchedVoice.gender
            } else {
                fallbackRegion
            }
            return resolvedName to resolvedRegion
        }

        internal fun resolveEffectiveStreakDays(
            storedStreakDays: Int,
            lastRecordedDate: String,
            today: LocalDate = LocalDate.now()
        ): Int {
            if (storedStreakDays <= 0 || lastRecordedDate.isBlank()) return 0
            val lastDate = runCatching { LocalDate.parse(lastRecordedDate) }.getOrNull() ?: return 0
            val daysBetween = ChronoUnit.DAYS.between(lastDate, today)
            return if (daysBetween in 0L..1L) storedStreakDays else 0
        }

        internal fun computeUpdatedStreakDays(
            storedStreakDays: Int,
            lastRecordedDate: String,
            today: LocalDate = LocalDate.now()
        ): Int {
            if (lastRecordedDate.isBlank()) return 1
            val lastDate = runCatching { LocalDate.parse(lastRecordedDate) }.getOrNull() ?: return 1
            val daysBetween = ChronoUnit.DAYS.between(lastDate, today)
            return when {
                daysBetween == 0L -> storedStreakDays.coerceAtLeast(1)
                daysBetween == 1L -> storedStreakDays.coerceAtLeast(0) + 1
                else -> 1
            }
        }

        internal fun writeTextAtomically(dir: File, targetFile: File, content: String) {
            if (!dir.exists()) {
                dir.mkdirs()
            }
            val tmpFile = File(dir, "${targetFile.name}.${UUID.randomUUID()}.tmp")
            var moved = false
            try {
                FileOutputStream(tmpFile).use { fos ->
                    fos.write(content.toByteArray(Charsets.UTF_8))
                    fos.flush()
                    try {
                        fos.fd.sync()
                    } catch (_: Exception) {
                        // Some virtual filesystems do not support fsync; flush is still completed.
                    }
                }
                if (tmpFile.renameTo(targetFile)) {
                    moved = true
                } else {
                    val backupFile = if (targetFile.exists()) {
                        File(dir, "${targetFile.name}.${UUID.randomUUID()}.bak")
                    } else null
                    val backedUp = backupFile != null && targetFile.renameTo(backupFile)
                    try {
                        if (tmpFile.renameTo(targetFile)) {
                            moved = true
                            backupFile?.delete()
                        } else {
                            FileOutputStream(targetFile).use { fos ->
                                fos.write(content.toByteArray(Charsets.UTF_8))
                                fos.flush()
                            }
                            moved = true
                            backupFile?.delete()
                        }
                    } catch (e: Exception) {
                        if (backedUp && backupFile != null && !targetFile.exists()) {
                            backupFile.renameTo(targetFile)
                        }
                        throw e
                    }
                }
            } finally {
                if (!moved && tmpFile.exists()) {
                    tmpFile.delete()
                }
            }
        }

        internal fun quarantineCorruptFile(targetFile: File): File? {
            if (!targetFile.exists()) return null
            val dir = targetFile.parentFile ?: return null
            val corruptFile = File(dir, "${targetFile.name}.corrupt")
            return try {
                if (corruptFile.exists()) {
                    corruptFile.delete()
                }
                if (targetFile.renameTo(corruptFile)) {
                    corruptFile
                } else {
                    targetFile.copyTo(corruptFile, overwrite = true)
                    corruptFile
                }
            } catch (e: Exception) {
                Log.w(TAG, "Failed quarantining corrupt state file: ${e.message}")
                null
            }
        }
    }

    data class ReadingStatsSnapshot(
        val totalReadingSeconds: Long,
        val currentStreakDays: Int,
        val streakLastRecordedDate: String
    )

    fun loadBooks(): List<Book> = synchronized(ioLock) {
        if (!stateFile.exists()) return emptyList()

        return try {
            val root = JSONObject(stateFile.readText(Charsets.UTF_8))
            val booksArray = root.optJSONArray("books") ?: return emptyList()
            val loadedBooks = mutableListOf<Book>()
            var purgedLegacyEntries = false

            for (i in 0 until booksArray.length()) {
                val obj = booksArray.getJSONObject(i)
                val id = obj.optString("id")
                if (id.isBlank()) continue
                if (id in REMOVED_SAMPLE_IDS || id.startsWith("mybook_")) {
                    purgedLegacyEntries = true
                    continue
                }

                // User-imported EPUB / TXT book
                val epubFilePath = obj.optString("epubFilePath").takeIf { it.isNotBlank() }
                if (epubFilePath == null || !File(epubFilePath).exists()) {
                    purgedLegacyEntries = true
                    continue
                }

                val bookmarks = parseBookmarksJson(obj.optJSONArray("bookmarks")).orEmpty()
                val jsonChapterNum = obj.optInt("currentChapterNumber", 1)
                val jsonProgressPercent = obj.optInt("progressPercent", 0)
                val jsonSentenceIndex = obj.optInt("currentSentenceIndex", 0).coerceAtLeast(0)
                val jsonPositionSeconds = obj.optInt("currentPositionSeconds", 0)
                val jsonChapterTitle = obj.optString("currentChapterTitle", "Chương 1")
                val jsonChapterShort = obj.optString("currentChapterShortLabel", "Chương 1")
                val remainingLabel = obj.optString("remainingTimeLabel", "00:00")
                val hotVoice = progressStore.loadBookVoice(id)
                val rawVoiceName = hotVoice?.first ?: obj.optString("voiceName", "Giọng hệ thống 1")
                val (voiceName, voiceRegion) = resolveStoredVoiceMetadata(
                    rawVoiceName = rawVoiceName,
                    fallbackRegion = hotVoice?.second ?: obj.optString("voiceRegion", "Miền Bắc")
                )
                val isCompleted = obj.optBoolean("isCompleted", false)
                val isNew = obj.optBoolean("isNew", false)
                val jsonLastReadEpoch = obj.optLong("lastReadEpochMillis", 0L)
                val coverImagePath = obj.optString("coverImagePath").takeIf { it.isNotBlank() }
                val title = obj.optString("title", "Sách đã nhập")
                val author = obj.optString("author", "Tác giả chưa rõ")
                val categoryBadge = obj.optString("categoryBadge", "Sách EPUB cá nhân")
                val genreLabel = obj.optString("genreLabel", "Tiểu thuyết")
                val totalDurationFormatted = obj.optString("totalDurationFormatted", "00:00")
                val totalChaptersCount = obj.optInt("totalChaptersCount", 1)
                val jsonChapterProgressPercent = if (obj.has("currentChapterProgressPercent")) {
                    obj.optInt("currentChapterProgressPercent", 0).coerceIn(0, 100)
                } else if (totalChaptersCount <= 1) {
                    jsonProgressPercent.coerceIn(0, 100)
                } else {
                    0
                }
                val hot = progressStore.loadProgress(id)
                val useHot = hot != null && hot.lastReadEpochMillis > jsonLastReadEpoch
                val currentChapterNum = if (useHot) hot!!.currentChapterNumber else jsonChapterNum
                val progressPercent = if (useHot) hot!!.progressPercent else jsonProgressPercent
                val currentSentenceIndex = if (useHot) hot!!.currentSentenceIndex else jsonSentenceIndex
                val currentPositionSeconds = if (useHot) hot!!.currentPositionSeconds else jsonPositionSeconds
                val currentChapterProgressPercent = if (useHot) hot!!.currentChapterProgressPercent else jsonChapterProgressPercent
                val lastReadEpoch = if (useHot) hot!!.lastReadEpochMillis else jsonLastReadEpoch
                val currentChapterShort = if (useHot && hot!!.currentChapterNumber != jsonChapterNum) {
                    "Chương ${hot.currentChapterNumber}"
                } else {
                    jsonChapterShort
                }

                val synopsis = obj.optString("synopsis", "")
                val formatName = obj.optString("format", BookFormat.EPUB.name)
                val format = runCatching { BookFormat.valueOf(formatName) }.getOrDefault(BookFormat.EPUB)
                val gradient = CoverGradient(
                    startColorHex = obj.optLong("gradStart", 0xFF5D2A0C),
                    centerColorHex = obj.optLong("gradCenter", 0xFF3E1B07),
                    endColorHex = obj.optLong("gradEnd", 0xFF210D03)
                )

                val chapters = EpubAndTxtParser.loadCachedChapters(
                    epubFilePath = epubFilePath,
                    currentChapterNumber = currentChapterNum,
                    currentProgressPercent = currentChapterProgressPercent
                )
                val currentChapterTitle = if ((useHot && hot!!.currentChapterNumber != jsonChapterNum) ||
                    (jsonChapterTitle == "Mở đầu" && chapters.isNotEmpty())
                ) {
                    chapters.find { it.number == currentChapterNum }?.fullDisplayTitle
                        ?: chapters.firstOrNull()?.fullDisplayTitle
                        ?: "Chương $currentChapterNum"
                } else {
                    jsonChapterTitle
                }

                // Lazy load: sentences are loaded on-demand when entering Reader, not during initial library restore
                val sentences = emptyList<TranscriptSentence>()
                val totalDurationSec = obj.optInt("totalDurationSeconds", 0)

                loadedBooks.add(
                    Book(
                        id = id,
                        title = title,
                        author = author,
                        categoryBadge = categoryBadge,
                        genreLabel = genreLabel,
                        totalDurationFormatted = totalDurationFormatted,
                        totalChaptersCount = totalChaptersCount.coerceAtLeast(chapters.size),
                        synopsis = synopsis,
                        currentChapterTitle = currentChapterTitle,
                        currentChapterShortLabel = currentChapterShort,
                        progressPercent = progressPercent,
                        remainingTimeLabel = remainingLabel,
                        voiceName = voiceName,
                        voiceRegion = voiceRegion,
                        format = format,
                        coverGradient = gradient,
                        isNew = isNew,
                        isImported = true,
                        isCompleted = isCompleted,
                        addedAtEpochMillis = obj.optLong("addedAtEpochMillis", System.currentTimeMillis()),
                        lastReadEpochMillis = lastReadEpoch,
                        totalDurationSeconds = totalDurationSec,
                        currentPositionSeconds = currentPositionSeconds,
                        sentences = sentences,
                        chapters = chapters,
                        bookmarks = bookmarks,
                        epubFilePath = epubFilePath,
                        coverImagePath = coverImagePath,
                        currentChapterNumber = currentChapterNum,
                        currentSentenceIndex = currentSentenceIndex,
                        currentChapterProgressPercent = currentChapterProgressPercent
                    )
                )
            }

            if (purgedLegacyEntries) {
                saveBooks(loadedBooks)
            }
            loadedBooks
        } catch (e: Exception) {
            Log.e(TAG, "Failed loading library state JSON; quarantining corrupt file", e)
            quarantineCorruptFile(stateFile)
            emptyList()
        }
    }

    fun saveBookProgressHot(bookId: String, snapshot: BookProgressSnapshot) {
        progressStore.saveProgress(bookId, snapshot)
    }

    fun removeBookProgressHot(bookId: String) {
        progressStore.removeProgress(bookId)
    }

    fun clearAllBookProgressHot() {
        progressStore.clearAll()
    }

    fun saveBookVoiceHot(bookId: String, voiceName: String, voiceRegion: String) {
        progressStore.saveBookVoice(bookId, voiceName, voiceRegion)
    }

    fun saveAllBookVoicesHot(bookIds: Collection<String>, voiceName: String, voiceRegion: String) {
        progressStore.saveAllBookVoices(bookIds, voiceName, voiceRegion)
    }

    fun removeBookVoiceHot(bookId: String) {
        progressStore.removeBookVoice(bookId)
    }

    fun saveBooks(books: List<Book>) = synchronized(ioLock) {
        try {
            val booksArray = JSONArray()
            for (book in books) {
                val obj = JSONObject().apply {
                    put("id", book.id)
                    put("title", book.title)
                    put("author", book.author)
                    put("categoryBadge", book.categoryBadge)
                    put("genreLabel", book.genreLabel)
                    put("totalDurationFormatted", book.totalDurationFormatted)
                    put("totalChaptersCount", book.totalChaptersCount)
                    put("synopsis", book.synopsis)
                    put("currentChapterTitle", book.currentChapterTitle)
                    put("currentChapterShortLabel", book.currentChapterShortLabel)
                    put("currentChapterNumber", book.currentChapterNumber)
                    put("currentSentenceIndex", book.currentSentenceIndex)
                    put("currentChapterProgressPercent", book.currentChapterProgressPercent)
                    put("progressPercent", book.progressPercent)
                    put("currentPositionSeconds", book.currentPositionSeconds)
                    put("totalDurationSeconds", book.totalDurationSeconds)
                    put("remainingTimeLabel", book.remainingTimeLabel)
                    put("voiceName", book.voiceName)
                    put("voiceRegion", book.voiceRegion)
                    put("format", book.format.name)
                    put("gradStart", book.coverGradient.startColorHex)
                    put("gradCenter", book.coverGradient.centerColorHex)
                    put("gradEnd", book.coverGradient.endColorHex)
                    put("isNew", book.isNew)
                    put("isImported", book.isImported)
                    put("isCompleted", book.isCompleted)
                    put("addedAtEpochMillis", book.addedAtEpochMillis)
                    put("lastReadEpochMillis", book.lastReadEpochMillis)
                    if (book.epubFilePath != null) put("epubFilePath", book.epubFilePath)
                    if (book.coverImagePath != null) put("coverImagePath", book.coverImagePath)

                    val bmArray = JSONArray()
                    for (bm in book.bookmarks) {
                        bmArray.put(
                            JSONObject().apply {
                                put("id", bm.id)
                                put("chapterTitle", bm.chapterTitle)
                                put("quoteText", bm.quoteText)
                                put("timestampLabel", bm.timestampLabel)
                                put("chapterNumber", bm.chapterNumber)
                                put("sentenceIndex", bm.sentenceIndex)
                            }
                        )
                    }
                    put("bookmarks", bmArray)
                }
                booksArray.put(obj)
            }
            val root = JSONObject().apply {
                put("books", booksArray)
            }
            writeTextAtomically(context.filesDir, stateFile, root.toString())
        } catch (err: Exception) {
            Log.w(TAG, "Failed saving books state", err)
        }
    }

    fun loadReadingStatsSnapshot(): ReadingStatsSnapshot {
        val lastRecorded = prefs.getString("streakLastRecordedDate", "") ?: ""
        val storedStreak = prefs.getInt("currentStreakDays", 0)
        return ReadingStatsSnapshot(
            totalReadingSeconds = prefs.getLong("totalReadingSeconds", 0L),
            currentStreakDays = resolveEffectiveStreakDays(storedStreak, lastRecorded),
            streakLastRecordedDate = lastRecorded
        )
    }

    fun saveReadingStatsSnapshot(snapshot: ReadingStatsSnapshot) {
        prefs.edit()
            .putLong("totalReadingSeconds", snapshot.totalReadingSeconds.coerceAtLeast(0L))
            .putInt("currentStreakDays", snapshot.currentStreakDays.coerceAtLeast(0))
            .putString("streakLastRecordedDate", snapshot.streakLastRecordedDate)
            .apply()
    }

    fun recordReadingSession(durationSeconds: Long) {
        if (durationSeconds <= 0) return
        val currentTotal = prefs.getLong("totalReadingSeconds", 0L)
        val newTotal = currentTotal + durationSeconds

        val todayDate = LocalDate.now()
        val today = todayDate.toString()
        val lastRecorded = prefs.getString("streakLastRecordedDate", "") ?: ""
        val storedStreak = prefs.getInt("currentStreakDays", 0)
        val streak = computeUpdatedStreakDays(storedStreak, lastRecorded, todayDate)

        prefs.edit()
            .putLong("totalReadingSeconds", newTotal)
            .putString("streakLastRecordedDate", today)
            .putInt("currentStreakDays", streak)
            .apply()
    }

    fun getReadingStats(booksCount: Int = 0): Triple<Int, String, Int> {
        val totalSeconds = prefs.getLong("totalReadingSeconds", 0L)
        val lastRecorded = prefs.getString("streakLastRecordedDate", "") ?: ""
        val storedStreak = prefs.getInt("currentStreakDays", 0)
        val streak = resolveEffectiveStreakDays(storedStreak, lastRecorded)
        val hours = totalSeconds / 3600
        val minutes = (totalSeconds % 3600) / 60
        val timeLabel = when {
            hours > 0 -> "${hours}g ${minutes}p"
            minutes > 0 -> "${minutes} phút"
            totalSeconds > 0 -> "${totalSeconds} giây"
            else -> "0 phút"
        }
        return Triple(streak, timeLabel, booksCount)
    }

    fun loadAppSettings(booksCount: Int = 0, dictionaryWordCount: Int? = null): AppSettings {
        val themeName = prefs.getString("themeMode", ReadingThemeMode.IVORY.name) ?: ReadingThemeMode.IVORY.name
        val theme = runCatching { ReadingThemeMode.valueOf(themeName) }.getOrDefault(ReadingThemeMode.IVORY)
        val (streak, timeLabel, totalBooks) = getReadingStats(booksCount)
        val highlightName = prefs.getString("highlightLevel", HighlightLevel.SENTENCE.name)
            ?: HighlightLevel.SENTENCE.name
        val highlightLevel = runCatching { HighlightLevel.valueOf(highlightName) }
            .getOrDefault(HighlightLevel.SENTENCE)
        val dictCount = dictionaryWordCount ?: loadPronunciationRules().size

        val daysString = prefs.getString("reminderDays", "1,2,3,4,5,6,7") ?: "1,2,3,4,5,6,7"
        val daysSet = daysString.split(",").mapNotNull { it.trim().toIntOrNull() }.toSet().ifEmpty { setOf(1, 2, 3, 4, 5, 6, 7) }
        val reminderEnabled = prefs.getBoolean("reminderEnabled", true)
        val reminderHour = prefs.getInt("reminderHour", 21)
        val reminderMinute = prefs.getInt("reminderMinute", 0)
        val userName = prefs.getString("userName", "Độc giả") ?: "Độc giả"
        val userRoleBadge = prefs.getString("userRoleBadge", "Độc giả") ?: "Độc giả"
        val backupAccountEmail = prefs.getString("backupAccountEmail", "") ?: ""
        val lastBackupTimestamp = prefs.getLong("lastBackupTimestamp", 0L)
        val vieNeuCachePolicy = VieNeuCacheRetentionPolicy.fromId(
            prefs.getString("vieNeuCachePolicy", null)
        )
        val sleepTimerExplicit = prefs.getBoolean("sleepTimerDefaultExplicitlySet", false)
        val defaultSleepTimerMinutes = if (sleepTimerExplicit) {
            prefs.getInt("defaultSleepTimerMinutes", 0).coerceIn(0, 480)
        } else {
            0
        }

        return AppSettings(
            userName = userName,
            userRoleBadge = userRoleBadge,
            streakDays = streak,
            totalListeningTimeLabel = timeLabel,
            totalBooksRead = totalBooks,
            themeMode = theme,
            fontSizePx = prefs.getInt("fontSizePx", 17),
            drivingFontSizeSp = prefs.getInt("drivingFontSizeSp", 36).coerceIn(24, 52),
            autoScrollEnabled = prefs.getBoolean("autoScrollEnabled", true),
            keepScreenOn = prefs.getBoolean("keepScreenOn", false),
            stopAtEndOfChapter = prefs.getBoolean("stopAtEndOfChapter", false),
            defaultSpeed = prefs.getFloat("defaultSpeed", 1.15f),
            dictionaryWordCount = dictCount,
            cloudSyncEnabled = prefs.getBoolean("cloudSyncEnabled", true),
            reminderEnabled = reminderEnabled,
            reminderHour = reminderHour,
            reminderMinute = reminderMinute,
            reminderDays = daysSet,
            reminderTimeLabel = prefs.getString("reminderTimeLabel", "Nhắc đọc 21:00 (Hàng ngày)") ?: "Nhắc đọc 21:00 (Hàng ngày)",
            defaultSleepTimerMinutes = defaultSleepTimerMinutes,
            highlightLevel = highlightLevel,
            backupAccountEmail = backupAccountEmail,
            lastBackupTimestamp = lastBackupTimestamp,
            vieNeuCachePolicy = vieNeuCachePolicy
        )
    }

    fun markDefaultSleepTimerExplicitlySet() {
        prefs.edit().putBoolean("sleepTimerDefaultExplicitlySet", true).apply()
    }

    fun loadDismissedRemoteBackupTimestamp(): Long =
        prefs.getLong("dismissedRemoteBackupTimestamp", 0L)

    fun saveDismissedRemoteBackupTimestamp(timestampMillis: Long) {
        prefs.edit().putLong("dismissedRemoteBackupTimestamp", timestampMillis).apply()
    }

    fun saveAppSettings(settings: AppSettings) {
        prefs.edit()
            .putString("userName", settings.userName)
            .putString("userRoleBadge", settings.userRoleBadge)
            .putString("themeMode", settings.themeMode.name)
            .putInt("fontSizePx", settings.fontSizePx)
            .putInt("drivingFontSizeSp", settings.drivingFontSizeSp.coerceIn(24, 52))
            .putBoolean("autoScrollEnabled", settings.autoScrollEnabled)
            .putBoolean("keepScreenOn", settings.keepScreenOn)
            .putBoolean("stopAtEndOfChapter", settings.stopAtEndOfChapter)
            .putFloat("defaultSpeed", settings.defaultSpeed)
            .putBoolean("cloudSyncEnabled", settings.cloudSyncEnabled)
            .putBoolean("reminderEnabled", settings.reminderEnabled)
            .putInt("reminderHour", settings.reminderHour)
            .putInt("reminderMinute", settings.reminderMinute)
            .putString("reminderDays", settings.reminderDays.joinToString(","))
            .putString("reminderTimeLabel", settings.reminderSummary)
            .putInt("defaultSleepTimerMinutes", settings.defaultSleepTimerMinutes)
            .putString("highlightLevel", settings.highlightLevel.name)
            .putString("backupAccountEmail", settings.backupAccountEmail)
            .putLong("lastBackupTimestamp", settings.lastBackupTimestamp)
            .putString("vieNeuCachePolicy", settings.vieNeuCachePolicy.id)
            .apply()
    }

    fun hasCompletedOnboarding(): Boolean = prefs.getBoolean("has_completed_onboarding", false)

    fun setCompletedOnboarding(completed: Boolean) {
        prefs.edit().putBoolean("has_completed_onboarding", completed).apply()
    }

    fun loadVoiceTuningSettings(): VoiceTuningSettings {
        return VoiceTuningSettings(
            speed = prefs.getFloat("tuning_speed", 1.15f),
            pitch = prefs.getInt("tuning_pitch", 0),
            sentencePauseSeconds = prefs.getFloat("tuning_pause", 0.4f)
        )
    }

    fun saveVoiceTuningSettings(settings: VoiceTuningSettings) {
        prefs.edit()
            .putFloat("tuning_speed", settings.speed)
            .putInt("tuning_pitch", settings.pitch)
            .putFloat("tuning_pause", settings.sentencePauseSeconds)
            .apply()
    }

    fun loadDefaultVoiceId(): String? {
        return prefs.getString("default_system_voice_id", null)
    }

    fun saveDefaultVoiceId(voiceId: String) {
        prefs.edit().putString("default_system_voice_id", voiceId).commit()
    }

    fun saveVoiceItems(voices: List<VoiceItem>) {
        val defaultVoice = voices.firstOrNull { it.isDefault || it.installStatus == VoiceInstallStatus.ACTIVE_DEFAULT }
        if (defaultVoice != null) {
            saveDefaultVoiceId(defaultVoice.id)
        }
    }

    fun loadPronunciationRules(): List<PronunciationRule> {
        val rawJson = prefs.getString("pronunciation_rules_v1", null) ?: return emptyList()
        return try {
            val array = JSONArray(rawJson)
            val list = mutableListOf<PronunciationRule>()
            for (i in 0 until array.length()) {
                val obj = array.getJSONObject(i)
                val word = obj.optString("originalWord").trim()
                val replacement = obj.optString("spokenReplacement").trim()
                if (word.isNotBlank() && replacement.isNotBlank()) {
                    list.add(
                        PronunciationRule(
                            id = obj.optString("id", "rule_$i"),
                            originalWord = word,
                            spokenReplacement = replacement
                        )
                    )
                }
            }
            list
        } catch (e: Exception) {
            Log.w(TAG, "Failed parsing pronunciation rules JSON", e)
            emptyList()
        }
    }

    fun savePronunciationRules(rules: List<PronunciationRule>) {
        runCatching {
            val array = JSONArray()
            for (rule in rules) {
                array.put(
                    JSONObject().apply {
                        put("id", rule.id)
                        put("originalWord", rule.originalWord)
                        put("spokenReplacement", rule.spokenReplacement)
                    }
                )
            }
            prefs.edit().putString("pronunciation_rules_v1", array.toString()).apply()
        }.onFailure { e ->
            Log.w(TAG, "Failed saving pronunciation rules", e)
        }
    }

    fun loadLastSelectedBookId(defaultId: String = ""): String {
        val stored = prefs.getString("lastSelectedBookId", defaultId) ?: defaultId
        if (stored in REMOVED_SAMPLE_IDS) {
            saveLastSelectedBookId(defaultId)
            return defaultId
        }
        return stored
    }

    fun saveLastSelectedBookId(bookId: String) {
        prefs.edit().putString("lastSelectedBookId", bookId).apply()
    }

    fun loadAmbientMusicSettings(): AmbientMusicSettings {
        return AmbientMusicSettings(
            isEnabledWhenReading = prefs.getBoolean("ambient_enabled_when_reading", false),
            selectedTrackId = prefs.getString("ambient_selected_track_id", "builtin_piano") ?: "builtin_piano",
            volumePercent = prefs.getInt("ambient_volume_percent", 25).coerceIn(0, 100)
        )
    }

    fun saveAmbientMusicSettings(settings: AmbientMusicSettings) {
        prefs.edit()
            .putBoolean("ambient_enabled_when_reading", settings.isEnabledWhenReading)
            .putString("ambient_selected_track_id", settings.selectedTrackId)
            .putInt("ambient_volume_percent", settings.volumePercent.coerceIn(0, 100))
            .apply()
    }

    fun loadCustomAmbientTracks(): List<AmbientTrack> {
        val rawJson = prefs.getString("custom_ambient_tracks_v1", null) ?: return emptyList()
        return try {
            val array = JSONArray(rawJson)
            val list = mutableListOf<AmbientTrack>()
            for (i in 0 until array.length()) {
                val obj = array.getJSONObject(i)
                val filePath = obj.optString("filePath")
                if (filePath.isBlank() || !File(filePath).exists()) continue
                list.add(
                    AmbientTrack(
                        id = obj.optString("id", "custom_$i"),
                        title = obj.optString("title", "Bản nhạc nền"),
                        subtitle = obj.optString("subtitle", "Nhạc từ thiết bị"),
                        category = obj.optString("category", "Nhạc của bạn"),
                        durationLabel = obj.optString("durationLabel", "Lặp vô tận"),
                        filePath = filePath,
                        isBuiltIn = false,
                        iconType = AmbientIconType.CUSTOM
                    )
                )
            }
            list
        } catch (e: Exception) {
            Log.w(TAG, "Failed parsing custom ambient tracks JSON", e)
            emptyList()
        }
    }

    fun saveCustomAmbientTracks(tracks: List<AmbientTrack>) {
        runCatching {
            val array = JSONArray()
            for (t in tracks.filterNot { it.isBuiltIn }) {
                array.put(
                    JSONObject().apply {
                        put("id", t.id)
                        put("title", t.title)
                        put("subtitle", t.subtitle)
                        put("category", t.category)
                        put("durationLabel", t.durationLabel)
                        put("filePath", t.filePath)
                    }
                )
            }
            prefs.edit().putString("custom_ambient_tracks_v1", array.toString()).apply()
        }.onFailure { e ->
            Log.w(TAG, "Failed saving custom ambient tracks", e)
        }
    }

    private fun parseBookmarksJson(array: JSONArray?): List<BookBookmark>? {
        if (array == null) return null
        val list = mutableListOf<BookBookmark>()
        for (i in 0 until array.length()) {
            val item = array.getJSONObject(i)
            list.add(
                BookBookmark(
                    id = item.optString("id", "bm_$i"),
                    chapterTitle = item.optString("chapterTitle", "Chương 1"),
                    quoteText = item.optString("quoteText", ""),
                    timestampLabel = item.optString("timestampLabel", "00:00"),
                    chapterNumber = item.optInt("chapterNumber", 1),
                    sentenceIndex = item.optInt("sentenceIndex", 0)
                )
            )
        }
        return list
    }
}
