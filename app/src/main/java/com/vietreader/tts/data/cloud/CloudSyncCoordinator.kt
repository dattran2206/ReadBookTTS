package com.vietreader.tts.data.cloud

import android.content.Context
import android.util.Log
import com.vietreader.tts.data.local.WordwaveLocalStorage
import com.vietreader.tts.data.parser.DocumentParserRegistry
import com.vietreader.tts.data.parser.EpubAndTxtParser
import com.vietreader.tts.domain.model.AmbientMusicSettings
import com.vietreader.tts.domain.model.AppSettings
import com.vietreader.tts.domain.model.Book
import com.vietreader.tts.domain.model.BookBookmark
import com.vietreader.tts.domain.model.BookChapter
import com.vietreader.tts.domain.model.BookFormat
import com.vietreader.tts.domain.model.ChapterStatus
import com.vietreader.tts.domain.model.HighlightLevel
import com.vietreader.tts.domain.model.PronunciationRule
import com.vietreader.tts.domain.model.ReadingThemeMode
import com.vietreader.tts.domain.model.VoiceTuningSettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest

data class CloudBookSyncRef(
    val contentHash: String,
    val driveFileId: String,
    val driveFileName: String,
    val fileExtension: String,
    val originalFileName: String
)

data class CloudBackupOutcome(
    val timestamp: Long,
    val accountEmail: String,
    val totalBooks: Int,
    val uploadedBookFiles: Int,
    val skippedLargeBooks: Int
)

data class RestoredBackupData(
    val updatedSettings: AppSettings,
    val readingStats: WordwaveLocalStorage.ReadingStatsSnapshot?,
    val voiceTuning: VoiceTuningSettings?,
    val defaultVoiceId: String?,
    val pronunciationRules: List<PronunciationRule>?,
    val ambientSettings: AmbientMusicSettings?,
    val updatedBooks: List<Book>,
    val restoredBooksCount: Int,
    val downloadedBooksCount: Int,
    val missingBookFilesCount: Int,
    val restoredRulesCount: Int
)

/**
 * Coordinates cross-device Google Drive synchronization (metadata + streaming book binaries)
 * and local JSON backup/restore while strictly keeping I/O off the Main thread and bounded in memory.
 */
class CloudSyncCoordinator(
    private val context: Context,
    private val driveManager: GoogleDriveSyncManager
) {
    companion object {
        private const val TAG = "CloudSyncCoordinator"
        private const val BACKUP_VERSION = 2
        private const val MAX_CLOUD_BOOK_BYTES = 80L * 1024L * 1024L
        private const val STREAM_BUFFER_SIZE = 64 * 1024
        private val ALLOWED_EXTENSIONS = setOf("epub", "pdf", "txt")

        internal fun parseRestoredSettings(
            sObj: JSONObject,
            currentSettings: AppSettings,
            backupTimestamp: Long,
            fallbackEmail: String
        ): AppSettings {
            val themeName = sObj.optString("themeMode", ReadingThemeMode.IVORY.name)
            val theme = runCatching { ReadingThemeMode.valueOf(themeName) }.getOrDefault(ReadingThemeMode.IVORY)
            val highlightName = sObj.optString("highlightLevel", HighlightLevel.SENTENCE.name)
            val highlight = runCatching { HighlightLevel.valueOf(highlightName) }.getOrDefault(HighlightLevel.SENTENCE)
            val reminderDaysArray = sObj.optJSONArray("reminderDays")
            val rawDays = if (reminderDaysArray != null && reminderDaysArray.length() > 0) {
                (0 until reminderDaysArray.length()).mapNotNull { idx ->
                    runCatching { reminderDaysArray.getInt(idx) }.getOrNull()
                }.filter { it in 1..7 }.toSet()
            } else {
                emptySet()
            }
            val daysSet = rawDays.ifEmpty { setOf(1, 2, 3, 4, 5, 6, 7) }
            val email = sObj.optString("backupAccountEmail", fallbackEmail)
            val rawSpeed = sObj.optDouble("defaultSpeed", currentSettings.defaultSpeed.toDouble()).toFloat()
            val safeSpeed = if (rawSpeed.isFinite()) rawSpeed.coerceIn(0.75f, 2.0f) else currentSettings.defaultSpeed

            return currentSettings.copy(
                userName = sObj.optString("userName", currentSettings.userName).trim().ifBlank { currentSettings.userName },
                userRoleBadge = sObj.optString("userRoleBadge", currentSettings.userRoleBadge).trim().ifBlank { currentSettings.userRoleBadge },
                themeMode = theme,
                fontSizePx = sObj.optInt("fontSizePx", currentSettings.fontSizePx).coerceIn(14, 24),
                drivingFontSizeSp = sObj.optInt("drivingFontSizeSp", currentSettings.drivingFontSizeSp).coerceIn(24, 52),
                autoScrollEnabled = sObj.optBoolean("autoScrollEnabled", currentSettings.autoScrollEnabled),
                keepScreenOn = sObj.optBoolean("keepScreenOn", currentSettings.keepScreenOn),
                stopAtEndOfChapter = sObj.optBoolean("stopAtEndOfChapter", currentSettings.stopAtEndOfChapter),
                defaultSpeed = safeSpeed,
                reminderEnabled = sObj.optBoolean("reminderEnabled", currentSettings.reminderEnabled),
                reminderHour = sObj.optInt("reminderHour", currentSettings.reminderHour).coerceIn(0, 23),
                reminderMinute = sObj.optInt("reminderMinute", currentSettings.reminderMinute).coerceIn(0, 59),
                reminderDays = daysSet,
                defaultSleepTimerMinutes = sObj.optInt("defaultSleepTimerMinutes", currentSettings.defaultSleepTimerMinutes).coerceIn(0, 480),
                highlightLevel = highlight,
                backupAccountEmail = email.ifBlank { currentSettings.backupAccountEmail },
                lastBackupTimestamp = if (backupTimestamp > 0L) backupTimestamp else currentSettings.lastBackupTimestamp
            )
        }
    }

    fun computeFileSha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(STREAM_BUFFER_SIZE)
        FileInputStream(file).use { input ->
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    fun buildBackupJson(
        settings: AppSettings,
        readingStats: WordwaveLocalStorage.ReadingStatsSnapshot?,
        voiceTuning: VoiceTuningSettings,
        defaultVoiceId: String,
        pronunciationRules: List<PronunciationRule>,
        ambientSettings: AmbientMusicSettings,
        books: List<Book>,
        cloudRefsByBookId: Map<String, CloudBookSyncRef> = emptyMap(),
        backupTimestamp: Long = System.currentTimeMillis()
    ): String {
        val root = JSONObject()
        root.put("appName", "Wordwave")
        root.put("version", BACKUP_VERSION)
        root.put("backupTimestamp", backupTimestamp)
        root.put("backupAccountEmail", settings.backupAccountEmail)

        val settingsObj = JSONObject().apply {
            put("userName", settings.userName)
            put("userRoleBadge", settings.userRoleBadge)
            put("themeMode", settings.themeMode.name)
            put("fontSizePx", settings.fontSizePx)
            put("drivingFontSizeSp", settings.drivingFontSizeSp)
            put("autoScrollEnabled", settings.autoScrollEnabled)
            put("keepScreenOn", settings.keepScreenOn)
            put("stopAtEndOfChapter", settings.stopAtEndOfChapter)
            put("defaultSpeed", settings.defaultSpeed.toDouble())
            put("reminderEnabled", settings.reminderEnabled)
            put("reminderHour", settings.reminderHour)
            put("reminderMinute", settings.reminderMinute)
            val daysArr = JSONArray()
            settings.reminderDays.forEach { daysArr.put(it) }
            put("reminderDays", daysArr)
            put("defaultSleepTimerMinutes", settings.defaultSleepTimerMinutes)
            put("highlightLevel", settings.highlightLevel.name)
            put("backupAccountEmail", settings.backupAccountEmail)
        }
        root.put("appSettings", settingsObj)

        if (readingStats != null) {
            val statsObj = JSONObject().apply {
                put("totalReadingSeconds", readingStats.totalReadingSeconds)
                put("currentStreakDays", readingStats.currentStreakDays)
                put("streakLastRecordedDate", readingStats.streakLastRecordedDate)
            }
            root.put("readingStats", statsObj)
        }

        val tuningObj = JSONObject().apply {
            put("speed", voiceTuning.speed.toDouble())
            put("pitch", voiceTuning.pitch)
            put("sentencePauseSeconds", voiceTuning.sentencePauseSeconds.toDouble())
            put("defaultVoiceId", defaultVoiceId)
        }
        root.put("voiceTuning", tuningObj)

        val rulesArray = JSONArray()
        for (r in pronunciationRules) {
            rulesArray.put(
                JSONObject().apply {
                    put("id", r.id)
                    put("originalWord", r.originalWord)
                    put("spokenReplacement", r.spokenReplacement)
                }
            )
        }
        root.put("pronunciationRules", rulesArray)

        val ambientObj = JSONObject().apply {
            put("isEnabledWhenReading", ambientSettings.isEnabledWhenReading)
            put("selectedTrackId", ambientSettings.selectedTrackId)
            put("volumePercent", ambientSettings.volumePercent)
        }
        root.put("ambientSettings", ambientObj)

        val booksArray = JSONArray()
        for (b in books) {
            val ref = cloudRefsByBookId[b.id]
            val ext = ref?.fileExtension ?: resolveExtensionFromBook(b)
            val bObj = JSONObject().apply {
                put("id", b.id)
                put("title", b.title)
                put("author", b.author)
                put("epubFilePath", b.epubFilePath.orEmpty())
                put("coverImagePath", b.coverImagePath.orEmpty())
                put("currentChapterNumber", b.currentChapterNumber)
                put("currentSentenceIndex", b.currentSentenceIndex)
                put("currentChapterProgressPercent", b.currentChapterProgressPercent)
                put("currentChapterTitle", b.currentChapterTitle)
                put("currentChapterShortLabel", b.currentChapterShortLabel)
                put("progressPercent", b.progressPercent)
                put("currentPositionSeconds", b.currentPositionSeconds)
                put("totalDurationSeconds", b.totalDurationSeconds)
                put("remainingTimeLabel", b.remainingTimeLabel)
                put("voiceName", b.voiceName)
                put("voiceRegion", b.voiceRegion)
                put("isCompleted", b.isCompleted)
                put("isNew", b.isNew)
                put("addedAtEpochMillis", b.addedAtEpochMillis)
                put("lastReadEpochMillis", b.lastReadEpochMillis)
                put("categoryBadge", b.categoryBadge)
                put("genreLabel", b.genreLabel)
                put("totalDurationFormatted", b.totalDurationFormatted)
                put("totalChaptersCount", b.totalChaptersCount)
                put("synopsis", b.synopsis)
                put("format", b.format.name)
                put("gradStart", b.coverGradient.startColorHex)
                put("gradCenter", b.coverGradient.centerColorHex)
                put("gradEnd", b.coverGradient.endColorHex)

                if (ref != null) {
                    put("contentHash", ref.contentHash)
                    put("driveFileId", ref.driveFileId)
                    put("driveFileName", ref.driveFileName)
                    put("fileExtension", ref.fileExtension)
                    put("originalFileName", ref.originalFileName)
                } else {
                    put("fileExtension", ext)
                }

                val bmArray = JSONArray()
                for (bm in b.bookmarks) {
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
            booksArray.put(bObj)
        }
        root.put("books", booksArray)

        return root.toString(2)
    }

    suspend fun backupToCloud(
        settings: AppSettings,
        readingStats: WordwaveLocalStorage.ReadingStatsSnapshot?,
        voiceTuning: VoiceTuningSettings,
        defaultVoiceId: String,
        pronunciationRules: List<PronunciationRule>,
        ambientSettings: AmbientMusicSettings,
        books: List<Book>,
        onProgress: (String) -> Unit = {}
    ): Result<CloudBackupOutcome> = withContext(Dispatchers.IO) {
        driveManager.withDriveToken { token ->
            onProgress("Đang kiểm tra dữ liệu trên Google Drive...")
            val appDataFiles = driveManager.listAppDataFiles(token)
            val existingByName = appDataFiles.associateBy { it.name }

            val cloudRefs = mutableMapOf<String, CloudBookSyncRef>()
            var uploadedCount = 0
            var skippedLargeCount = 0

            books.forEachIndexed { idx, book ->
                val localPath = book.epubFilePath
                if (!localPath.isNullOrBlank()) {
                    val file = File(localPath)
                    if (file.exists() && file.isFile) {
                        val sha256 = computeFileSha256(file)
                        val ext = resolveExtensionFromBook(book, file)
                        val driveFileName = "book_${sha256}.$ext"
                        val originalName = "${EpubAndTxtParser.sanitizeFileName(book.title)}.$ext"

                        if (file.length() > MAX_CLOUD_BOOK_BYTES) {
                            skippedLargeCount++
                            Log.w(TAG, "Skipping cloud upload for oversized book '${book.title}' (${file.length()} bytes)")
                            cloudRefs[book.id] = CloudBookSyncRef(
                                contentHash = sha256,
                                driveFileId = "",
                                driveFileName = driveFileName,
                                fileExtension = ext,
                                originalFileName = originalName
                            )
                        } else {
                            val existing = existingByName[driveFileName]
                            val driveFileId = if (existing != null && existing.size > 0L) {
                                existing.id
                            } else {
                                onProgress("Đang tải sách ${idx + 1}/${books.size}: ${book.title}...")
                                val mime = mimeTypeForExtension(ext)
                                val uploadedId = driveManager.uploadBinaryFileToAppData(
                                    token = token,
                                    fileName = driveFileName,
                                    mimeType = mime,
                                    sourceFile = file,
                                    existingFileId = existing?.id
                                )
                                uploadedCount++
                                uploadedId
                            }
                            cloudRefs[book.id] = CloudBookSyncRef(
                                contentHash = sha256,
                                driveFileId = driveFileId,
                                driveFileName = driveFileName,
                                fileExtension = ext,
                                originalFileName = originalName
                            )
                        }
                    }
                }
            }

            onProgress("Đang lưu thông tin đồng bộ lên Google Drive...")
            val now = System.currentTimeMillis()
            val accountEmail = driveManager.getSignedInAccount()?.email.orEmpty()
                .ifBlank { settings.backupAccountEmail }
            val effectiveSettings = settings.copy(
                backupAccountEmail = accountEmail,
                lastBackupTimestamp = now
            )

            val backupJson = buildBackupJson(
                settings = effectiveSettings,
                readingStats = readingStats,
                voiceTuning = voiceTuning,
                defaultVoiceId = defaultVoiceId,
                pronunciationRules = pronunciationRules,
                ambientSettings = ambientSettings,
                books = books,
                cloudRefsByBookId = cloudRefs,
                backupTimestamp = now
            )

            val backupFiles = driveManager.findBackupFiles(token)
            driveManager.uploadJsonToAppData(
                token = token,
                fileName = GoogleDriveSyncManager.BACKUP_FILENAME,
                json = backupJson,
                existingFileId = backupFiles.firstOrNull()?.id
            )
            if (backupFiles.size > 1) {
                backupFiles.drop(1).forEach { stale ->
                    driveManager.deleteFileBestEffort(token, stale.id)
                }
            }

            CloudBackupOutcome(
                timestamp = now,
                accountEmail = accountEmail,
                totalBooks = books.size,
                uploadedBookFiles = uploadedCount,
                skippedLargeBooks = skippedLargeCount
            )
        }
    }

    suspend fun restoreFromCloud(
        currentSettings: AppSettings,
        currentBooks: List<Book>,
        onProgress: (String) -> Unit = {}
    ): Result<RestoredBackupData> = withContext(Dispatchers.IO) {
        driveManager.withDriveToken { token ->
            onProgress("Đang tìm bản sao lưu trên Google Drive...")
            val backupFiles = driveManager.findBackupFiles(token)
            val latestBackup = backupFiles.firstOrNull()
                ?: throw IllegalStateException("Không tìm thấy bản sao lưu nào trên Google Drive của tài khoản này.")

            onProgress("Đang tải dữ liệu sao lưu...")
            val backupJson = driveManager.downloadTextFile(token, latestBackup.id)

            val driveFiles = driveManager.listAppDataFiles(token)
            val driveFilesById = driveFiles.associateBy { it.id }
            val driveFilesByName = driveFiles.associateBy { it.name }

            val activeAccountEmail = driveManager.getSignedInAccount()?.email.orEmpty()
            val effectiveSettings = if (activeAccountEmail.isNotBlank()) {
                currentSettings.copy(backupAccountEmail = activeAccountEmail)
            } else {
                currentSettings
            }

            parseAndRestorePayload(
                jsonString = backupJson,
                currentSettings = effectiveSettings,
                currentBooks = currentBooks,
                downloadBookFromDrive = { ref, totalBooksInBackup, idx, title ->
                    val resolvedId = ref.driveFileId.takeIf { it.isNotBlank() && it in driveFilesById }
                        ?: driveFilesByName[ref.driveFileName]?.id
                    if (resolvedId.isNullOrBlank()) {
                        null
                    } else {
                        onProgress("Đang tải sách ${idx + 1}/$totalBooksInBackup: $title...")
                        resolvedId
                    }
                },
                performDownload = { driveFileId, destFile ->
                    driveManager.downloadBinaryFileToDisk(token, driveFileId, destFile)
                }
            )
        }
    }

    fun restoreFromLocalJson(
        jsonString: String,
        currentSettings: AppSettings,
        currentBooks: List<Book>
    ): Result<RestoredBackupData> {
        return try {
            val payload = parseAndRestorePayload(
                jsonString = jsonString,
                currentSettings = currentSettings,
                currentBooks = currentBooks,
                downloadBookFromDrive = null,
                performDownload = null
            )
            Result.success(payload)
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            Log.w(TAG, "Failed restoring local JSON backup", e)
            Result.failure(e)
        }
    }

    private fun parseAndRestorePayload(
        jsonString: String,
        currentSettings: AppSettings,
        currentBooks: List<Book>,
        downloadBookFromDrive: ((CloudBookSyncRef, Int, Int, String) -> String?)?,
        performDownload: ((String, File) -> Unit)?
    ): RestoredBackupData {
        val root = JSONObject(jsonString)
        val appName = root.optString("appName")
        if (appName != "Wordwave" && !root.has("books") && !root.has("appSettings")) {
            throw IllegalArgumentException("Tệp tin không đúng định dạng sao lưu của Wordwave")
        }

        val backupTimestamp = root.optLong("backupTimestamp", 0L)

        // 1. Restore AppSettings
        var updatedSettings = currentSettings
        root.optJSONObject("appSettings")?.let { sObj ->
            updatedSettings = parseRestoredSettings(sObj, currentSettings, backupTimestamp, root.optString("backupAccountEmail", ""))
        }

        // 2. Restore Reading Stats
        val restoredStats = root.optJSONObject("readingStats")?.let { stObj ->
            WordwaveLocalStorage.ReadingStatsSnapshot(
                totalReadingSeconds = stObj.optLong("totalReadingSeconds", 0L).coerceAtLeast(0L),
                currentStreakDays = stObj.optInt("currentStreakDays", 0).coerceAtLeast(0),
                streakLastRecordedDate = stObj.optString("streakLastRecordedDate", "")
            )
        }

        // 3. Restore Voice Tuning & Default Voice
        var restoredTuning: VoiceTuningSettings? = null
        var restoredDefaultVoiceId: String? = null
        root.optJSONObject("voiceTuning")?.let { tObj ->
            val rawSpeed = tObj.optDouble("speed", 1.15).toFloat()
            val safeSpeed = if (rawSpeed.isFinite()) rawSpeed.coerceIn(0.5f, 2.5f) else 1.15f
            val rawPause = tObj.optDouble("sentencePauseSeconds", 0.4).toFloat()
            val safePause = if (rawPause.isFinite()) rawPause.coerceIn(0.0f, 3.0f) else 0.4f
            restoredTuning = VoiceTuningSettings(
                speed = safeSpeed,
                pitch = tObj.optInt("pitch", 0).coerceIn(-8, 8),
                sentencePauseSeconds = safePause
            )
            restoredDefaultVoiceId = tObj.optString("defaultVoiceId").takeIf { it.isNotBlank() }
        }

        // 4. Restore Pronunciation Rules
        var restoredRules: List<PronunciationRule>? = null
        var restoredRulesCount = 0
        root.optJSONArray("pronunciationRules")?.let { rArray ->
            val list = mutableListOf<PronunciationRule>()
            for (i in 0 until rArray.length()) {
                val rObj = rArray.getJSONObject(i)
                val orig = rObj.optString("originalWord").trim()
                val repl = rObj.optString("spokenReplacement").trim()
                if (orig.isNotBlank() && repl.isNotBlank()) {
                    list.add(
                        PronunciationRule(
                            id = rObj.optString("id", "rule_$i"),
                            originalWord = orig,
                            spokenReplacement = repl
                        )
                    )
                }
            }
            restoredRules = list
            restoredRulesCount = list.size
        }

        // 5. Restore Ambient Settings
        val restoredAmbient = root.optJSONObject("ambientSettings")?.let { aObj ->
            AmbientMusicSettings(
                isEnabledWhenReading = aObj.optBoolean("isEnabledWhenReading", false),
                selectedTrackId = aObj.optString("selectedTrackId", "builtin_piano"),
                volumePercent = aObj.optInt("volumePercent", 25).coerceIn(0, 100)
            )
        }

        // 6. Restore Books (match existing OR download binary from Drive & parse)
        val workingBooks = currentBooks.toMutableList()
        var restoredBooksCount = 0
        var downloadedBooksCount = 0
        var missingBookFilesCount = 0

        val bArray = root.optJSONArray("books")
        val matchedLocalIndices = HashSet<Int>()
        if (bArray != null && bArray.length() > 0) {
            val booksDir = File(context.filesDir, "books").apply { mkdirs() }
            val booksDirCanonical = booksDir.canonicalPath
            val usedBookIds = HashSet<String>(workingBooks.size * 2)
            val indexById = HashMap<String, Int>(workingBooks.size * 2)
            val indexByNormKey = HashMap<Triple<BookFormat, String, String>, Int>(workingBooks.size * 2)
            for (idx in workingBooks.indices) {
                val b = workingBooks[idx]
                usedBookIds.add(b.id)
                indexById.putIfAbsent(b.id, idx)
                indexByNormKey.putIfAbsent(
                    Triple(b.format, b.title.trim().lowercase(), b.author.trim().lowercase()),
                    idx
                )
            }

            // Compute local SHA-256 hashes only when the backup payload actually contains contentHash entries.
            var needsHashLookup = false
            for (i in 0 until bArray.length()) {
                if (bArray.getJSONObject(i).optString("contentHash", "").isNotBlank()) {
                    needsHashLookup = true
                    break
                }
            }
            val indexByHash: HashMap<String, Int>? = if (needsHashLookup && workingBooks.isNotEmpty()) {
                HashMap<String, Int>(workingBooks.size * 2).also { map ->
                    for (idx in workingBooks.indices) {
                        val book = workingBooks[idx]
                        val path = book.epubFilePath
                        if (!path.isNullOrBlank()) {
                            val f = File(path)
                            if (f.exists() && f.isFile) {
                                runCatching { computeFileSha256(f) }
                                    .onSuccess { hash -> map.putIfAbsent(hash, idx) }
                                    .onFailure { Log.w(TAG, "Hash failed for ${book.title}: ${it.message}") }
                            }
                        }
                    }
                }
            } else null

            for (i in 0 until bArray.length()) {
                val bObj = bArray.getJSONObject(i)
                val backedUpId = bObj.optString("id").trim()
                val title = bObj.optString("title", "Sách đã khôi phục").ifBlank { "Sách đã khôi phục" }
                val author = bObj.optString("author", "Tác giả chưa rõ").ifBlank { "Tác giả chưa rõ" }
                val formatName = bObj.optString("format", BookFormat.EPUB.name)
                val format = runCatching { BookFormat.valueOf(formatName) }.getOrDefault(BookFormat.EPUB)
                val contentHash = bObj.optString("contentHash", "").trim()
                val rawExt = bObj.optString("fileExtension", "")
                val safeExt = resolveAllowedExtension(rawExt, format)
                val driveFileId = bObj.optString("driveFileId", "").trim()
                val driveFileName = bObj.optString("driveFileName", "").trim()
                    .ifBlank { if (contentHash.isNotBlank()) "book_${contentHash}.$safeExt" else "" }
                val originalFileName = bObj.optString("originalFileName", "")
                    .ifBlank { "${EpubAndTxtParser.sanitizeFileName(title)}.$safeExt" }

                val restoredBookmarks = parseBookmarksArray(bObj.optJSONArray("bookmarks"))
                val matchedIdx = findMatchingBookIndex(
                    indexByHash = indexByHash,
                    indexById = indexById,
                    indexByNormKey = indexByNormKey,
                    contentHash = contentHash,
                    backedUpId = backedUpId,
                    title = title,
                    author = author,
                    format = format
                )

                if (matchedIdx >= 0) {
                    matchedLocalIndices.add(matchedIdx)
                    val existing = workingBooks[matchedIdx]
                    workingBooks[matchedIdx] = applyBackedUpProgressToBook(
                        book = existing,
                        bObj = bObj,
                        restoredBookmarks = restoredBookmarks
                    )
                    restoredBooksCount++
                } else if (downloadBookFromDrive != null && performDownload != null) {
                    val syncRef = CloudBookSyncRef(
                        contentHash = contentHash,
                        driveFileId = driveFileId,
                        driveFileName = driveFileName,
                        fileExtension = safeExt,
                        originalFileName = originalFileName
                    )
                    val resolvedDriveId = downloadBookFromDrive(syncRef, bArray.length(), i, title)
                    if (resolvedDriveId.isNullOrBlank()) {
                        missingBookFilesCount++
                        continue
                    }

                    val safeBookId = allocateSafeBookId(
                        rawId = backedUpId,
                        ext = safeExt,
                        booksDir = booksDir,
                        usedIds = usedBookIds
                    )
                    val destFile = File(booksDir, "$safeBookId.$safeExt")
                    if (!destFile.canonicalPath.startsWith(booksDirCanonical + File.separator)) {
                        throw SecurityException("Invalid destination book path: ${destFile.canonicalPath}")
                    }

                    var createdCoverPath: String? = null
                    try {
                        performDownload(resolvedDriveId, destFile)
                        val (resolvedVoiceName, resolvedVoiceRegion) = resolveVoiceMetadata(
                            bObj.optString("voiceName", "Giọng hệ thống 1")
                        )
                        val parsedBook = DocumentParserRegistry
                            .resolveByExtension(safeExt)
                            .parseLocalFile(
                                context = context,
                                bookId = safeBookId,
                                file = destFile,
                                originalFileName = originalFileName,
                                defaultVoiceName = resolvedVoiceName,
                                defaultVoiceRegion = resolvedVoiceRegion
                            )
                        createdCoverPath = parsedBook.coverImagePath
                        val restoredBook = applyBackedUpProgressToBook(
                            book = parsedBook.copy(
                                title = bObj.optString("title", parsedBook.title).ifBlank { parsedBook.title },
                                author = bObj.optString("author", parsedBook.author).ifBlank { parsedBook.author },
                                addedAtEpochMillis = bObj.optLong("addedAtEpochMillis", parsedBook.addedAtEpochMillis)
                            ),
                            bObj = bObj,
                            restoredBookmarks = restoredBookmarks
                        )
                        usedBookIds.add(safeBookId)
                        workingBooks.add(restoredBook)
                        val addedIdx = workingBooks.lastIndex
                        indexById.putIfAbsent(safeBookId, addedIdx)
                        indexByNormKey.putIfAbsent(
                            Triple(restoredBook.format, restoredBook.title.trim().lowercase(), restoredBook.author.trim().lowercase()),
                            addedIdx
                        )
                        if (contentHash.isNotBlank()) {
                            indexByHash?.putIfAbsent(contentHash, addedIdx)
                        }
                        downloadedBooksCount++
                        restoredBooksCount++
                    } catch (ce: CancellationException) {
                        cleanupPartialRestoredBookFiles(destFile, createdCoverPath)
                        throw ce
                    } catch (e: Exception) {
                        Log.w(TAG, "Failed downloading/parsing restored book '$title': ${e.message}", e)
                        cleanupPartialRestoredBookFiles(destFile, createdCoverPath)
                        missingBookFilesCount++
                    }
                } else {
                    missingBookFilesCount++
                }
            }
        }

        val finalBooks = if (bArray != null) {
            val originalCount = currentBooks.size
            val filesDirCanonical = context.filesDir.canonicalPath
            val removedBooks = ArrayList<Book>()
            val keptBooks = ArrayList<Book>(workingBooks.size)
            for (idx in workingBooks.indices) {
                val book = workingBooks[idx]
                if (idx < originalCount && idx !in matchedLocalIndices) {
                    removedBooks.add(book)
                } else {
                    keptBooks.add(book)
                }
            }
            removedBooks.forEach { removed ->
                cleanupRemovedLocalBookFiles(removed, filesDirCanonical)
            }
            keptBooks
        } else {
            workingBooks
        }

        return RestoredBackupData(
            updatedSettings = updatedSettings,
            readingStats = restoredStats,
            voiceTuning = restoredTuning,
            defaultVoiceId = restoredDefaultVoiceId,
            pronunciationRules = restoredRules,
            ambientSettings = restoredAmbient,
            updatedBooks = finalBooks,
            restoredBooksCount = restoredBooksCount,
            downloadedBooksCount = downloadedBooksCount,
            missingBookFilesCount = missingBookFilesCount,
            restoredRulesCount = restoredRulesCount
        )
    }

    private fun cleanupRemovedLocalBookFiles(book: Book, filesDirCanonical: String) {
        val paths = listOfNotNull(
            book.epubFilePath?.takeIf { it.isNotBlank() },
            book.coverImagePath?.takeIf { it.isNotBlank() },
            book.epubFilePath?.takeIf { it.isNotBlank() }?.let { "$it.chapters.v2.idx" }
        )
        for (rawPath in paths) {
            runCatching {
                val file = File(rawPath)
                if (file.exists() && file.canonicalPath.startsWith(filesDirCanonical)) {
                    file.delete()
                }
            }.onFailure { e ->
                Log.w(TAG, "Failed deleting removed book file $rawPath: ${e.message}")
            }
        }
    }

    private fun findMatchingBookIndex(
        indexByHash: Map<String, Int>?,
        indexById: Map<String, Int>,
        indexByNormKey: Map<Triple<BookFormat, String, String>, Int>,
        contentHash: String,
        backedUpId: String,
        title: String,
        author: String,
        format: BookFormat
    ): Int {
        if (contentHash.isNotBlank() && indexByHash != null) {
            indexByHash[contentHash]?.let { return it }
        }
        if (backedUpId.isNotBlank()) {
            indexById[backedUpId]?.let { return it }
        }
        val key = Triple(format, title.trim().lowercase(), author.trim().lowercase())
        return indexByNormKey[key] ?: -1
    }

    private fun applyBackedUpProgressToBook(
        book: Book,
        bObj: JSONObject,
        restoredBookmarks: List<BookBookmark>
    ): Book {
        val maxChapter = book.totalChaptersCount.coerceAtLeast(book.chapters.size).coerceAtLeast(1)
        val targetChapterNum = bObj.optInt("currentChapterNumber", book.currentChapterNumber)
            .coerceIn(1, maxChapter)
        val targetChapterObj = book.chapters.find { it.number == targetChapterNum }
        val targetChapterTitle = bObj.optString("currentChapterTitle", "").ifBlank {
            targetChapterObj?.fullDisplayTitle ?: book.currentChapterTitle
        }
        val targetChapterShort = bObj.optString("currentChapterShortLabel", "").ifBlank {
            "Chương $targetChapterNum"
        }
        val targetPosSec = bObj.optInt("currentPositionSeconds", book.currentPositionSeconds).coerceAtLeast(0)
        val targetProgress = bObj.optInt("progressPercent", book.progressPercent).coerceIn(0, 100)
        val targetSentenceIndex = bObj.optInt("currentSentenceIndex", book.currentSentenceIndex).coerceAtLeast(0)
        val targetChapterProgress = if (bObj.has("currentChapterProgressPercent")) {
            bObj.optInt("currentChapterProgressPercent", 0).coerceIn(0, 100)
        } else if (maxChapter <= 1) {
            targetProgress
        } else {
            book.currentChapterProgressPercent
        }
        val targetRemaining = bObj.optString("remainingTimeLabel", book.remainingTimeLabel)
        val rawVoiceName = bObj.optString("voiceName", book.voiceName)
        val (resolvedVoiceName, resolvedVoiceRegion) = resolveVoiceMetadata(rawVoiceName)
        val targetCompleted = bObj.optBoolean("isCompleted", book.isCompleted)
        val targetIsNew = bObj.optBoolean("isNew", book.isNew)
        val targetLastRead = bObj.optLong("lastReadEpochMillis", book.lastReadEpochMillis)

        val updatedChapters: List<BookChapter> = book.chapters.map { ch ->
            when {
                ch.number < targetChapterNum -> ch.copy(
                    status = ChapterStatus.COMPLETED,
                    progressPercent = 100,
                    remainingLabel = ""
                )
                ch.number == targetChapterNum -> ch.copy(
                    status = ChapterStatus.PLAYING,
                    progressPercent = targetChapterProgress
                )
                else -> ch.copy(
                    status = ChapterStatus.UNPLAYED,
                    progressPercent = 0,
                    remainingLabel = ""
                )
            }
        }

        val mergedBookmarks = mergeBookmarks(book.bookmarks, restoredBookmarks)

        return book.copy(
            currentChapterNumber = targetChapterNum,
            currentSentenceIndex = targetSentenceIndex,
            currentChapterProgressPercent = targetChapterProgress,
            currentChapterTitle = targetChapterTitle,
            currentChapterShortLabel = targetChapterShort,
            currentPositionSeconds = targetPosSec,
            progressPercent = targetProgress,
            remainingTimeLabel = targetRemaining,
            voiceName = resolvedVoiceName,
            voiceRegion = resolvedVoiceRegion,
            isCompleted = targetCompleted,
            isNew = targetIsNew,
            lastReadEpochMillis = maxOf(book.lastReadEpochMillis, targetLastRead),
            chapters = updatedChapters,
            bookmarks = mergedBookmarks
        )
    }

    private fun mergeBookmarks(
        existing: List<BookBookmark>,
        incoming: List<BookBookmark>
    ): List<BookBookmark> {
        if (incoming.isEmpty()) return existing
        if (existing.isEmpty()) return incoming
        val seenKeys = HashSet<String>(existing.size + incoming.size)
        val result = ArrayList<BookBookmark>(existing.size + incoming.size)
        fun bookmarkKey(bm: BookBookmark): String =
            "${bm.chapterNumber}|${bm.sentenceIndex}|${bm.quoteText.trim()}"
        for (bm in existing) {
            if (seenKeys.add(bookmarkKey(bm))) {
                result.add(bm)
            }
        }
        for (bm in incoming) {
            if (seenKeys.add(bookmarkKey(bm))) {
                result.add(bm)
            }
        }
        return result
    }

    private fun parseBookmarksArray(bmArray: JSONArray?): List<BookBookmark> {
        if (bmArray == null) return emptyList()
        val list = mutableListOf<BookBookmark>()
        for (j in 0 until bmArray.length()) {
            val bmObj = bmArray.getJSONObject(j)
            list.add(
                BookBookmark(
                    id = bmObj.optString("id", "bm_$j"),
                    chapterTitle = bmObj.optString("chapterTitle", "Chương 1"),
                    quoteText = bmObj.optString("quoteText", ""),
                    timestampLabel = bmObj.optString("timestampLabel", "00:00"),
                    chapterNumber = bmObj.optInt("chapterNumber", 1),
                    sentenceIndex = bmObj.optInt("sentenceIndex", 0)
                )
            )
        }
        return list
    }

    private fun resolveVoiceMetadata(rawVoiceName: String): Pair<String, String> =
        com.vietreader.tts.data.local.WordwaveLocalStorage.resolveStoredVoiceMetadata(rawVoiceName)

    private fun resolveExtensionFromBook(book: Book, file: File? = null): String {
        val fileExt = file?.extension?.lowercase()?.trim().orEmpty()
        if (fileExt in ALLOWED_EXTENSIONS) return fileExt
        return when (book.format) {
            BookFormat.PDF -> "pdf"
            BookFormat.TXT -> "txt"
            BookFormat.EPUB -> "epub"
        }
    }

    private fun resolveAllowedExtension(rawExt: String, format: BookFormat): String {
        val cleaned = rawExt.lowercase().trim().removePrefix(".")
        if (cleaned in ALLOWED_EXTENSIONS) return cleaned
        return when (format) {
            BookFormat.PDF -> "pdf"
            BookFormat.TXT -> "txt"
            BookFormat.EPUB -> "epub"
        }
    }

    private fun mimeTypeForExtension(ext: String): String {
        return when (ext) {
            "pdf" -> "application/pdf"
            "txt" -> "text/plain"
            else -> "application/epub+zip"
        }
    }

    private fun allocateSafeBookId(
        rawId: String,
        ext: String,
        booksDir: File,
        usedIds: Set<String>
    ): String {
        val fallback = "book_${System.currentTimeMillis()}"
        val sanitized = EpubAndTxtParser.sanitizeFileName(rawId.ifBlank { fallback })
            .substringBeforeLast('.')
            .replace(Regex("[^a-zA-Z0-9_-]"), "_")
            .take(80)
            .ifBlank { fallback }

        var candidate = sanitized
        var suffix = 1
        while (candidate in usedIds || File(booksDir, "$candidate.$ext").exists()) {
            candidate = "${sanitized}_$suffix"
            suffix++
        }
        return candidate
    }

    private fun cleanupPartialRestoredBookFiles(destFile: File, coverPath: String?) {
        runCatching {
            if (destFile.exists()) destFile.delete()
            val idx1 = File(destFile.parentFile, "${destFile.nameWithoutExtension}.chapters.v2.idx")
            if (idx1.exists()) idx1.delete()
            val idx2 = File("${destFile.absolutePath}.chapters.v2.idx")
            if (idx2.exists()) idx2.delete()
            if (!coverPath.isNullOrBlank()) {
                val coverFile = File(coverPath)
                if (coverFile.exists()) coverFile.delete()
            }
        }
    }
}
