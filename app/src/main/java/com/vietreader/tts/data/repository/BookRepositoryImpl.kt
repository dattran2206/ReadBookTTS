package com.vietreader.tts.data.repository

import android.content.Context
import android.net.Uri
import android.util.Log
import com.vietreader.tts.data.cloud.CloudSyncCoordinator
import com.vietreader.tts.data.cloud.GoogleDriveSyncManager
import com.vietreader.tts.data.cloud.RestoredBackupData
import com.vietreader.tts.data.local.BookProgressSnapshot
import com.vietreader.tts.data.local.WordwaveLocalStorage
import com.vietreader.tts.data.parser.EnglishPhoneticNormalizer
import com.vietreader.tts.data.parser.EpubAndTxtParser
import com.vietreader.tts.data.parser.VietnameseSentenceTokenizer
import com.vietreader.tts.data.tts.AiVoiceModelManager
import com.vietreader.tts.data.tts.BackgroundMusicController
import com.vietreader.tts.data.tts.SherpaOnnxTtsController
import com.vietreader.tts.data.tts.SystemTtsController
import com.vietreader.tts.domain.model.AiVoiceEngineType
import com.vietreader.tts.domain.model.AmbientMusicSettings
import com.vietreader.tts.domain.model.AmbientTrack
import com.vietreader.tts.domain.model.AppSettings
import com.vietreader.tts.domain.model.Book
import com.vietreader.tts.domain.model.BookBookmark
import com.vietreader.tts.domain.model.BookChapter
import com.vietreader.tts.domain.model.ChapterAudioCacheState
import com.vietreader.tts.domain.model.ChapterStatus
import com.vietreader.tts.domain.model.CloudBackupSuggestion
import com.vietreader.tts.domain.model.HighlightLevel
import com.vietreader.tts.domain.model.PlaybackState
import com.vietreader.tts.domain.model.PronunciationRule
import com.vietreader.tts.domain.model.ReaderMode
import com.vietreader.tts.domain.model.ReadingThemeMode
import com.vietreader.tts.domain.model.VieNeuCacheRetentionPolicy
import com.vietreader.tts.domain.model.VoiceCatalog
import com.vietreader.tts.domain.model.VoiceGroup
import com.vietreader.tts.domain.model.VoiceInstallStatus
import com.vietreader.tts.domain.model.VoiceItem
import com.vietreader.tts.domain.model.VoiceTuningSettings
import com.vietreader.tts.domain.repository.BookRepository
import com.vietreader.tts.domain.text.VietnameseTextSegmenter
import com.vietreader.tts.service.PlaybackForegroundService
import com.vietreader.tts.service.ReadingReminderScheduler
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.roundToInt

class BookRepositoryImpl : BookRepository {

    companion object {
        private const val TAG = "BookRepositoryImpl"

        val instance: BookRepositoryImpl by lazy { BookRepositoryImpl() }
    }

    private val repoScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile
    private var appContext: Context? = null
    @Volatile
    private var localStorage: WordwaveLocalStorage? = null
    @Volatile
    private var isInitialized = false

    private val _books = MutableStateFlow<List<Book>>(emptyList())
    override val books: StateFlow<List<Book>> = _books.asStateFlow()

    private val _playbackState = MutableStateFlow<PlaybackState?>(null)
    override val playbackState: StateFlow<PlaybackState?> = _playbackState.asStateFlow()

    private val _selectedBookIdForDetail = MutableStateFlow("")
    override val selectedBookIdForDetail: StateFlow<String> = _selectedBookIdForDetail.asStateFlow()

    private val _readerMode = MutableStateFlow(ReaderMode.READ_ALONG)
    override val readerMode: StateFlow<ReaderMode> = _readerMode.asStateFlow()

    private val _voiceItems = MutableStateFlow(VoiceCatalog.defaultVoiceItems)
    override val voiceItems: StateFlow<List<VoiceItem>> = _voiceItems.asStateFlow()

    private val _voiceTuningSettings = MutableStateFlow(VoiceTuningSettings())
    override val voiceTuningSettings: StateFlow<VoiceTuningSettings> = _voiceTuningSettings.asStateFlow()

    private val _pronunciationRules = MutableStateFlow<List<PronunciationRule>>(emptyList())
    override val pronunciationRules: StateFlow<List<PronunciationRule>> = _pronunciationRules.asStateFlow()

    private val _previewingVoiceId = MutableStateFlow<String?>(null)
    override val previewingVoiceId: StateFlow<String?> = _previewingVoiceId.asStateFlow()

    private val _appSettings = MutableStateFlow(AppSettings())
    override val appSettings: StateFlow<AppSettings> = _appSettings.asStateFlow()

    private val sleepTimerCoordinator = SleepTimerCoordinator(
        scope = repoScope,
        isPlayingProvider = { _playbackState.value?.isPlaying == true },
        onSleepTimerExpired = { handleSleepTimerExpired() }
    )
    override val sleepTimerMinutes: StateFlow<Int> = sleepTimerCoordinator.sleepTimerMinutes
    override val sleepTimerRemainingSeconds: StateFlow<Int> = sleepTimerCoordinator.sleepTimerRemainingSeconds

    private val _ambientTracks = MutableStateFlow<List<AmbientTrack>>(emptyList())
    override val ambientTracks: StateFlow<List<AmbientTrack>> = _ambientTracks.asStateFlow()

    private val _ambientMusicSettings = MutableStateFlow(AmbientMusicSettings())
    override val ambientMusicSettings: StateFlow<AmbientMusicSettings> = _ambientMusicSettings.asStateFlow()

    private val _previewingAmbientTrackId = MutableStateFlow<String?>(null)
    override val previewingAmbientTrackId: StateFlow<String?> = _previewingAmbientTrackId.asStateFlow()

    private val _showOnboarding = MutableStateFlow(false)
    override val showOnboarding: StateFlow<Boolean> = _showOnboarding.asStateFlow()

    private val _chapterAudioCacheState = MutableStateFlow(ChapterAudioCacheState())
    override val chapterAudioCacheState: StateFlow<ChapterAudioCacheState> = _chapterAudioCacheState.asStateFlow()

    private val _newCloudBackupSuggestion = MutableStateFlow<CloudBackupSuggestion?>(null)
    override val newCloudBackupSuggestion: StateFlow<CloudBackupSuggestion?> = _newCloudBackupSuggestion.asStateFlow()

    private var ttsController: SystemTtsController? = null
    private var aiVoiceModelManager: AiVoiceModelManager? = null
    private var sherpaController: SherpaOnnxTtsController? = null
    private var backgroundMusicController: BackgroundMusicController? = null
    private var googleDriveSyncManager: GoogleDriveSyncManager? = null
    private var cloudSyncCoordinator: CloudSyncCoordinator? = null
    private var sentenceDelayJob: Job? = null
    private var wordPacingJob: Job? = null
    private var speechWatchdogJob: Job? = null
    private var speechWatchdogRetries: Int = 0
    private var playbackTickerJob: Job? = null
    private var persistJob: Job? = null
    private var chapterLoadingJob: Job? = null
    private val chapterLoadGenCounter = java.util.concurrent.atomic.AtomicLong(0L)
    private val voiceDownloadJobs = ConcurrentHashMap<String, Job>()
    private val voiceDiskMutex = Mutex()
    private val persistMutex = Mutex()
    @Volatile
    private var hasNativeWordRange = false

    override fun initialize(context: Context) {
        if (isInitialized) return
        synchronized(this) {
            if (isInitialized) return
            val applicationCtx = context.applicationContext
            appContext = applicationCtx
            val storage = WordwaveLocalStorage(applicationCtx)
            localStorage = storage

            val loadedRules = storage.loadPronunciationRules()
            _pronunciationRules.value = loadedRules
            _voiceTuningSettings.value = storage.loadVoiceTuningSettings()

            val loadedSettings = storage.loadAppSettings(
                booksCount = 0,
                dictionaryWordCount = loadedRules.size
            )
            _appSettings.value = loadedSettings
            sleepTimerCoordinator.initializeDefaultMinutes(loadedSettings.defaultSleepTimerMinutes)

            _showOnboarding.value = !storage.hasCompletedOnboarding()

            val tts = SystemTtsController(applicationCtx)
            tts.setPronunciationRules(loadedRules)

            val modelMgr = AiVoiceModelManager(applicationCtx)
            aiVoiceModelManager = modelMgr
            val bgMusicCtrl = BackgroundMusicController(applicationCtx)
            backgroundMusicController = bgMusicCtrl
            val builtInTracks = bgMusicCtrl.getBuiltInTracks()
            _ambientTracks.value = builtInTracks
            val driveManager = GoogleDriveSyncManager(applicationCtx)
            googleDriveSyncManager = driveManager
            cloudSyncCoordinator = CloudSyncCoordinator(applicationCtx, driveManager)

            val initialAmbientSettings = storage.loadAmbientMusicSettings()
            _ambientMusicSettings.value = initialAmbientSettings

            repoScope.launch {
                ReadingReminderScheduler.scheduleReminder(
                    context = applicationCtx,
                    enabled = loadedSettings.reminderEnabled,
                    hour = loadedSettings.reminderHour,
                    minute = loadedSettings.reminderMinute,
                    days = loadedSettings.reminderDays
                )

                val installedAiIds = runCatching { modelMgr.getInstalledAiVoiceIds() }
                    .onFailure { e ->
                        if (e is CancellationException) throw e
                        Log.w(TAG, "Failed querying installed AI voice IDs", e)
                    }
                    .getOrDefault(emptySet())
                val defaultVoiceId = storage.loadDefaultVoiceId()
                _voiceItems.update { current ->
                    VoiceCatalog.buildCombinedVoiceItems(
                        discoveredVoices = emptyList(),
                        installedAiVoiceIds = installedAiIds,
                        activeDefaultId = defaultVoiceId,
                        existingItems = current
                    )
                }
                refreshVieNeuChapterCacheBanner()

                val customTracks = storage.loadCustomAmbientTracks()
                val allAmbientTracks = builtInTracks + customTracks
                _ambientTracks.value = allAmbientTracks
                var resolvedAmbientSettings = storage.loadAmbientMusicSettings()
                if (allAmbientTracks.isNotEmpty() && allAmbientTracks.none { it.id == resolvedAmbientSettings.selectedTrackId }) {
                    resolvedAmbientSettings = resolvedAmbientSettings.copy(selectedTrackId = allAmbientTracks.first().id)
                    storage.saveAmbientMusicSettings(resolvedAmbientSettings)
                }
                _ambientMusicSettings.value = resolvedAmbientSettings

                runCatching { EnglishPhoneticNormalizer.ensureLoaded(applicationCtx) }
                    .onFailure { e ->
                        if (e is CancellationException) throw e
                        Log.w(TAG, "Failed pre-loading CMUdict: ${e.message}", e)
                    }
                runCatching { bgMusicCtrl.ensureBuiltInTracksGenerated() }
                    .onFailure { e ->
                        if (e is CancellationException) throw e
                        Log.w(TAG, "Failed generating built-in ambient tracks", e)
                    }
                runCatching { modelMgr.ensureSharedAssetsReady() }
                    .onFailure { e ->
                        if (e is CancellationException) throw e
                        Log.w(TAG, "Failed pre-extracting shared AI TTS assets: ${e.message}", e)
                    }
                checkForNewerCloudBackup()
            }

            val sherpa = SherpaOnnxTtsController(
                modelManager = modelMgr,
                textSanitizer = { raw, applyEnglishFallback ->
                    tts.prepareTextForSpeech(raw, applyEnglishFallback)
                },
                getSentencePauseMs = {
                    (_voiceTuningSettings.value.sentencePauseSeconds * 1000f).toLong().coerceIn(0L, 2500L)
                },
                shouldPrewarmNextChapter = { !_appSettings.value.stopAtEndOfChapter },
                loadNextChapterSentences = { bookId, nextChapterNumber ->
                    loadChapterRawTextsForPrewarm(bookId, nextChapterNumber)
                }
            )
            sherpaController = sherpa
            repoScope.launch {
                sherpa.vieNeuCacheState.collect { state ->
                    _chapterAudioCacheState.value = state
                }
            }

            tts.onVoicesDiscovered = { discoveredVoices ->
                val defaultVoiceId = storage.loadDefaultVoiceId()
                val installedAiIds = modelMgr.getInstalledAiVoiceIds()
                val combinedItems = VoiceCatalog.buildCombinedVoiceItems(
                    discoveredVoices = discoveredVoices,
                    installedAiVoiceIds = installedAiIds,
                    activeDefaultId = defaultVoiceId,
                    existingItems = _voiceItems.value
                )
                _voiceItems.value = combinedItems
                val activeVoice = combinedItems.firstOrNull { it.isDefault } ?: combinedItems.firstOrNull()
                if (activeVoice != null && !activeVoice.isAiVoice) {
                    tts.setVoiceByName(activeVoice.name)
                }
            }
            ttsController = tts

            val handleSentenceStartCallback: (Int) -> Unit = { sentenceIndex ->
                repoScope.launch(Dispatchers.Main) {
                    if (sentenceIndex < 0) return@launch
                    speechWatchdogJob?.cancel()
                    speechWatchdogJob = null
                    speechWatchdogRetries = 0
                    val currentSnapshot = _playbackState.value ?: return@launch
                    if (currentSnapshot.activeSentenceIndex != sentenceIndex) {
                        val book = _books.value.find { it.id == currentSnapshot.bookId } ?: return@launch
                        val sentence = book.sentences.getOrNull(sentenceIndex) ?: return@launch
                        var updatedSec = 0
                        var updatedProgress = 0
                        var didUpdate = false
                        _playbackState.update { current ->
                            if (current == null || current.bookId != book.id || current.activeSentenceIndex == sentenceIndex) {
                                return@update current
                            }
                            val totalSec = current.totalSeconds.coerceAtLeast(1)
                            val newSec = sentence.timestampSeconds.coerceIn(0, totalSec)
                            val newProgress = ((newSec.toFloat() / totalSec) * 100f)
                                .roundToInt().coerceIn(0, 100)
                            updatedSec = newSec
                            updatedProgress = newProgress
                            didUpdate = true
                            val isBookmarkedNow = book.bookmarks.any {
                                it.chapterNumber == book.currentChapterNumber && it.sentenceIndex == sentenceIndex
                            }
                            current.copy(
                                activeSentenceIndex = sentenceIndex,
                                currentTime = formatSeconds(newSec),
                                currentSeconds = newSec,
                                progressPercent = newProgress,
                                isBookmarked = isBookmarkedNow,
                                activeWordStart = -1,
                                activeWordEnd = -1
                            )
                        }
                        if (didUpdate) {
                            updateBookProgress(book.id, updatedProgress, updatedSec, sentenceIndex)
                        }
                    }
                }
            }

            val handleSentenceDoneCallback: (Int) -> Unit = { sentenceIndex ->
                repoScope.launch(Dispatchers.Main) {
                    if (sentenceIndex < 0) {
                        _previewingVoiceId.value = null
                        restoreActiveBookVoice()
                    } else {
                        speechWatchdogJob?.cancel()
                        speechWatchdogJob = null
                        sentenceDelayJob?.cancel()
                        sentenceDelayJob = launch {
                            handleSentenceCompleted(sentenceIndex)
                        }
                    }
                }
            }

            val handleErrorCallback: (Int, String) -> Unit = { sentenceIndex, errorMsg ->
                Log.e(TAG, "TTS error at sentence $sentenceIndex: $errorMsg")
                repoScope.launch(Dispatchers.Main) {
                    if (sentenceIndex < 0) {
                        _previewingVoiceId.value = null
                        restoreActiveBookVoice()
                    } else {
                        speechWatchdogJob?.cancel()
                        speechWatchdogJob = null
                        sentenceDelayJob?.cancel()
                        sentenceDelayJob = launch {
                            handleSentenceCompleted(sentenceIndex)
                        }
                    }
                }
            }

            val handleWordRangeCallback: (Int, Int, Int) -> Unit = { sentenceIndex, start, end ->
                hasNativeWordRange = true
                wordPacingJob?.cancel()
                wordPacingJob = null
                _playbackState.update { current ->
                    if (current != null &&
                        current.activeSentenceIndex == sentenceIndex &&
                        end > start &&
                        start >= current.activeWordStart
                    ) {
                        current.copy(
                            activeWordStart = start,
                            activeWordEnd = end
                        )
                    } else current
                }
            }

            tts.onSentenceStart = handleSentenceStartCallback
            tts.onSentenceDone = handleSentenceDoneCallback
            tts.onWordRange = { sentenceIndex, start, end ->
                if (sentenceIndex >= 0 && !tts.isCurrentUtteranceLengthModified) {
                    handleWordRangeCallback(sentenceIndex, start, end)
                }
            }
            tts.onError = handleErrorCallback

            sherpa.onSentenceStart = handleSentenceStartCallback
            sherpa.onSentenceDone = handleSentenceDoneCallback
            sherpa.onVieNeuSentenceActive = handleSentenceStartCallback
            sherpa.onVieNeuChapterCompleted = {
                repoScope.launch(Dispatchers.Main) {
                    handleChapterCompleted()
                }
            }
            sherpa.onWordRange = { sentenceIndex, start, end ->
                if (sentenceIndex >= 0) {
                    handleWordRangeCallback(sentenceIndex, start, end)
                }
            }
            sherpa.onError = handleErrorCallback
            sherpa.onReadyForPrefetchNext = { currentSentenceIndex, voiceId, speed ->
                val current = _playbackState.value
                if (current != null && current.isPlaying && currentSentenceIndex >= 0) {
                    val book = _books.value.find { it.id == current.bookId }
                    val sentences = book?.sentences
                    if (sentences != null) {
                        val targets = (1..2).mapNotNull { offset ->
                            val idx = currentSentenceIndex + offset
                            sentences.getOrNull(idx)?.let { sent ->
                                SherpaOnnxTtsController.PrefetchTarget(idx, sent.text)
                            }
                        }
                        if (targets.isNotEmpty()) {
                            sherpa.prefetchSentences(
                                targets = targets,
                                voiceId = voiceId,
                                speed = speed
                            )
                        }
                    }
                }
            }

            repoScope.launch {
                val restoredBooks = storage.loadBooks()
                _books.value = restoredBooks
                _appSettings.value = storage.loadAppSettings(
                    booksCount = restoredBooks.size,
                    dictionaryWordCount = _pronunciationRules.value.size
                )
                val lastId = storage.loadLastSelectedBookId(restoredBooks.firstOrNull()?.id ?: "")
                val activeBook = restoredBooks.find { it.id == lastId } ?: restoredBooks.firstOrNull()
                if (activeBook != null) {
                    _selectedBookIdForDetail.value = activeBook.id
                    selectBookForPlayback(activeBook.id)
                } else {
                    _selectedBookIdForDetail.value = ""
                    _playbackState.value = null
                }
            }
            isInitialized = true
        }
    }

    override suspend fun importBookFromUri(context: Context, uri: Uri): Result<Book> = withContext(Dispatchers.IO) {
        val defaultVoice = _voiceItems.value.firstOrNull {
            it.isDefault || it.installStatus == VoiceInstallStatus.ACTIVE_DEFAULT
        } ?: _voiceItems.value.firstOrNull() ?: VoiceCatalog.defaultSystemVoiceItems.first()
        val defaultRegion = if (defaultVoice.isAiVoice) "AI • ${defaultVoice.gender}" else defaultVoice.gender

        val result = EpubAndTxtParser.importBookFromUri(
            context = context.applicationContext,
            uri = uri,
            defaultVoiceName = defaultVoice.name,
            defaultVoiceRegion = defaultRegion
        )
        result.onSuccess { importedBook ->
            _books.update { currentList ->
                val withoutDuplicate = currentList.filterNot {
                    it.isImported && it.title.equals(importedBook.title, ignoreCase = true) &&
                        it.author.equals(importedBook.author, ignoreCase = true)
                }
                listOf(importedBook) + withoutDuplicate
            }
            _selectedBookIdForDetail.value = importedBook.id
            localStorage?.saveLastSelectedBookId(importedBook.id)
            if (_playbackState.value == null) {
                selectBookForPlayback(importedBook.id)
            }
            refreshStats(_books.value.size)
            persistBooksImmediate()
        }
        result
    }

    override fun selectBookForDetail(bookId: String) {
        if (_books.value.any { it.id == bookId }) {
            _selectedBookIdForDetail.value = bookId
            localStorage?.saveLastSelectedBookId(bookId)
        }
    }

    override fun setReaderMode(mode: ReaderMode) {
        _readerMode.value = mode
    }

    override fun selectBookForPlayback(bookId: String) {
        _selectedBookIdForDetail.value = bookId
        localStorage?.saveLastSelectedBookId(bookId)
        val currentPlayback = _playbackState.value
        val selected = _books.value.find { it.id == bookId } ?: return

        // If already playing this exact book, don't interrupt active playback
        if (currentPlayback?.bookId == bookId && currentPlayback.isPlaying && selected.sentences.isNotEmpty()) return

        // Always ensure chapter sentences are freshly loaded & sanitized for real imported books
        if (!selected.epubFilePath.isNullOrBlank()) {
            selectChapterForPlaybackInternal(selected.id, selected.currentChapterNumber)
            return
        }

        if (currentPlayback?.bookId == bookId && selected.sentences.isNotEmpty()) return

        val chapterShort = selected.currentChapterShortLabel.ifBlank {
            selected.currentChapterTitle.substringBefore(":").trim()
        }
        val initialIndex = if (selected.sentences.isNotEmpty() && selected.currentSentenceIndex > 0) {
            selected.currentSentenceIndex.coerceIn(0, selected.sentences.lastIndex)
        } else if (selected.sentences.size > 1 && selected.progressPercent > 0) {
            ((selected.progressPercent / 100f) * selected.sentences.lastIndex).roundToInt()
                .coerceIn(0, selected.sentences.lastIndex)
        } else {
            0
        }
        val activeSentence = selected.sentences.getOrNull(initialIndex)
        val currentSec = activeSentence?.timestampSeconds ?: selected.currentPositionSeconds
        val isBookmarked = selected.bookmarks.any {
            it.chapterNumber == selected.currentChapterNumber && it.sentenceIndex == initialIndex
        }

        _playbackState.value = PlaybackState(
            bookId = selected.id,
            title = selected.title,
            author = selected.author,
            chapterTitle = selected.currentChapterTitle,
            chapterShortLabel = chapterShort,
            progressPercent = selected.progressPercent,
            currentTime = formatSeconds(currentSec),
            totalTime = formatSeconds(selected.totalDurationSeconds),
            currentSeconds = currentSec,
            totalSeconds = selected.totalDurationSeconds,
            remainingLabel = selected.remainingTimeLabel,
            voiceName = selected.voiceName,
            isPlaying = false,
            playbackSpeed = currentPlayback?.playbackSpeed ?: _appSettings.value.defaultSpeed,
            activeSentenceIndex = initialIndex,
            isBookmarked = isBookmarked,
            activeWordStart = -1,
            activeWordEnd = -1,
            coverGradient = selected.coverGradient,
            coverImagePath = selected.coverImagePath
        )
        refreshVieNeuChapterCacheBanner()
    }

    override fun selectChapterForPlayback(bookId: String, chapterNumber: Int, initialSentenceIndex: Int?) {
        selectChapterForPlaybackInternal(bookId, chapterNumber, initialSentenceIndex)
    }

    private fun selectChapterForPlaybackInternal(
        bookId: String,
        chapterNumber: Int,
        initialSentenceIndex: Int? = null
    ) {
        val wasPlaying = _playbackState.value?.isPlaying == true
        sentenceDelayJob?.cancel()
        speechWatchdogJob?.cancel()
        speechWatchdogJob = null
        speechWatchdogRetries = 0
        _previewingVoiceId.value = null
        ttsController?.stop()
        sherpaController?.stop()
        sherpaController?.clearPrefetchCache()

        _selectedBookIdForDetail.value = bookId
        localStorage?.saveLastSelectedBookId(bookId)
        val selectedBook = _books.value.find { it.id == bookId } ?: return
        val targetChapter = selectedBook.chapters.find { it.number == chapterNumber }
            ?: selectedBook.chapters.firstOrNull()
            ?: BookChapter(
                number = chapterNumber.coerceAtLeast(1),
                title = selectedBook.currentChapterTitle.ifBlank { "Mở đầu" },
                durationLabel = "10:00",
                status = ChapterStatus.PLAYING,
                progressPercent = 0,
                remainingLabel = "Còn 10:00",
                entryHref = ""
            )

        val targetTitle = targetChapter.fullDisplayTitle
        val targetShort = "Chương ${targetChapter.number}"
        val isSameChapter = selectedBook.currentChapterNumber == chapterNumber
        val targetProgress = if (initialSentenceIndex != null) {
            0
        } else if (isSameChapter) {
            selectedBook.currentChapterProgressPercent.takeIf { it > 0 } ?: targetChapter.progressPercent
        } else {
            0
        }
        val targetSavedSentenceIdx = initialSentenceIndex?.coerceAtLeast(0)
            ?: if (isSameChapter) selectedBook.currentSentenceIndex.coerceAtLeast(0) else 0
        val targetSavedPosSec = if (initialSentenceIndex == null && isSameChapter) {
            selectedBook.currentPositionSeconds.coerceAtLeast(0)
        } else {
            0
        }

        val isDifferentChapter = !isSameChapter
        val cachedChapter = if (!selectedBook.epubFilePath.isNullOrBlank() && targetChapter.entryHref.isNotBlank()) {
            EpubAndTxtParser.getCachedSentences(selectedBook.epubFilePath, targetChapter.entryHref)
        } else null

        val initialSentences = if (cachedChapter != null) {
            cachedChapter.first
        } else if (isDifferentChapter) {
            emptyList()
        } else {
            selectedBook.sentences
        }
        val initialDurationSec = cachedChapter?.second ?: selectedBook.totalDurationSeconds
        val resolvedInitialSentenceIndex = if (initialSentences.isNotEmpty() && targetSavedSentenceIdx > 0) {
            targetSavedSentenceIdx.coerceIn(0, initialSentences.lastIndex)
        } else if (targetProgress > 0 && initialSentences.size > 1) {
            ((targetProgress / 100f) * initialSentences.lastIndex).roundToInt()
                .coerceIn(0, initialSentences.lastIndex)
        } else {
            0
        }
        val initialSec = if (isSameChapter && targetSavedPosSec > 0) {
            targetSavedPosSec.coerceIn(0, initialDurationSec.coerceAtLeast(1))
        } else {
            0
        }

        // 1. Immediately update PlaybackState with chapter metadata for 0ms instantaneous UI transition
        val currentPlayback = _playbackState.value
        _playbackState.value = PlaybackState(
            bookId = selectedBook.id,
            title = selectedBook.title,
            author = selectedBook.author,
            chapterTitle = targetTitle,
            chapterShortLabel = targetShort,
            progressPercent = targetProgress,
            currentTime = formatSeconds(initialSec),
            totalTime = targetChapter.durationLabel.ifBlank { "10:00" },
            currentSeconds = initialSec,
            totalSeconds = initialDurationSec,
            remainingLabel = "Còn ${targetChapter.durationLabel.ifBlank { "10:00" }}",
            voiceName = selectedBook.voiceName,
            isPlaying = wasPlaying,
            playbackSpeed = currentPlayback?.playbackSpeed ?: _appSettings.value.defaultSpeed,
            activeSentenceIndex = resolvedInitialSentenceIndex,
            isBookmarked = false,
            coverGradient = selectedBook.coverGradient,
            coverImagePath = selectedBook.coverImagePath
        )

        // 1b. Immediately update _books metadata (currentChapterNumber & chapters status) at 0ms
        val totalChaps = selectedBook.totalChaptersCount.coerceAtLeast(selectedBook.chapters.size).coerceAtLeast(1)
        val initialOverallProgress = calculateOverallBookProgress(
            currentChapterNumber = chapterNumber,
            totalChapters = totalChaps,
            currentChapterProgressPercent = targetProgress
        )
        _books.update { list ->
            list.map { book ->
                if (book.id == bookId) {
                    val updatedChapters = book.chapters.map { ch ->
                        when {
                            ch.number < chapterNumber -> ch.copy(
                                status = ChapterStatus.COMPLETED,
                                progressPercent = 100,
                                remainingLabel = ""
                            )
                            ch.number == chapterNumber -> ch.copy(
                                status = ChapterStatus.PLAYING,
                                progressPercent = targetProgress,
                                remainingLabel = "Còn ${targetChapter.durationLabel.ifBlank { "10:00" }}"
                            )
                            else -> ch.copy(
                                status = ChapterStatus.UNPLAYED,
                                progressPercent = 0,
                                remainingLabel = ""
                            )
                        }
                    }
                    book.copy(
                        currentChapterTitle = targetTitle,
                        currentChapterShortLabel = targetShort,
                        currentChapterNumber = chapterNumber,
                        currentSentenceIndex = targetSavedSentenceIdx,
                        currentChapterProgressPercent = targetProgress,
                        progressPercent = initialOverallProgress,
                        totalDurationSeconds = initialDurationSec,
                        sentences = initialSentences,
                        chapters = updatedChapters
                    )
                } else {
                    book
                }
            }
        }

        // 2. Offload PDF text stripping & parsing to background IO thread
        val currentGen = chapterLoadGenCounter.incrementAndGet()
        chapterLoadingJob?.cancel()
        chapterLoadingJob = repoScope.launch(Dispatchers.IO) {
            var effectiveChapter = targetChapter
            val (rawSentences, chapterDurationSec) = if (!selectedBook.epubFilePath.isNullOrBlank()) {
                var hrefToLoad = effectiveChapter.entryHref
                var titleToLoad = effectiveChapter.title
                if (hrefToLoad.isBlank()) {
                    val healedChapters = EpubAndTxtParser.loadCachedChapters(
                        epubFilePath = selectedBook.epubFilePath,
                        currentChapterNumber = chapterNumber,
                        currentProgressPercent = targetProgress
                    )
                    val healedTarget = healedChapters.find { it.number == chapterNumber } ?: healedChapters.firstOrNull()
                    if (healedTarget != null && healedTarget.entryHref.isNotBlank()) {
                        effectiveChapter = healedTarget
                        hrefToLoad = healedTarget.entryHref
                        titleToLoad = healedTarget.title
                        _books.update { list ->
                            list.map { b ->
                                if (b.id == bookId) {
                                    b.copy(
                                        chapters = healedChapters,
                                        totalChaptersCount = healedChapters.size.coerceAtLeast(1)
                                    )
                                } else b
                            }
                        }
                    }
                }
                if (hrefToLoad.isNotBlank()) {
                    EpubAndTxtParser.loadEpubChapterSentences(
                        epubFilePath = selectedBook.epubFilePath,
                        entryHref = hrefToLoad,
                        chapterTitle = titleToLoad
                    )
                } else {
                    selectedBook.sentences to selectedBook.totalDurationSeconds
                }
            } else {
                selectedBook.sentences to selectedBook.totalDurationSeconds
            }

            // Guard against race conditions from rapid chapter switching
            if (chapterLoadGenCounter.get() != currentGen) {
                return@launch
            }

            val chapterSentences = if (rawSentences.isNotEmpty()) {
                val first = rawSentences[0]
                val cleanedFirstText = VietnameseSentenceTokenizer.cleanLeadingHeadingFromSentence(
                    text = first.text,
                    chapterTitle = effectiveChapter.title
                )
                if (cleanedFirstText != first.text) {
                    rawSentences.toMutableList().apply {
                        this[0] = first.copy(text = cleanedFirstText)
                    }
                } else {
                    rawSentences
                }
            } else {
                rawSentences
            }

            val durationFormatted = formatSeconds(chapterDurationSec)
            val newChapterFullTitle = effectiveChapter.fullDisplayTitle
            val newChapterShort = "Chương ${effectiveChapter.number}"
            val initialIndex = if (chapterSentences.isNotEmpty() && targetSavedSentenceIdx > 0) {
                targetSavedSentenceIdx.coerceIn(0, chapterSentences.lastIndex)
            } else if (targetProgress > 0 && chapterSentences.size > 1) {
                ((targetProgress / 100f) * chapterSentences.lastIndex).roundToInt()
                    .coerceIn(0, chapterSentences.lastIndex)
            } else {
                0
            }
            val activeSentence = chapterSentences.getOrNull(initialIndex)
            val currentSec = if (isSameChapter && initialIndex > 0) {
                (activeSentence?.timestampSeconds ?: targetSavedPosSec).coerceIn(0, chapterDurationSec.coerceAtLeast(1))
            } else if (isSameChapter && targetSavedPosSec > 0) {
                targetSavedPosSec.coerceIn(0, chapterDurationSec.coerceAtLeast(1))
            } else {
                0
            }
            val resolvedChapterProgress = when {
                targetProgress > 0 -> targetProgress
                initialIndex > 0 && chapterSentences.size > 1 ->
                    ((initialIndex.toFloat() / chapterSentences.lastIndex) * 100f).roundToInt().coerceIn(0, 100)
                else -> 0
            }
            val newRemaining = "Còn $durationFormatted"

            if (chapterLoadGenCounter.get() != currentGen) {
                return@launch
            }

            _books.update { list ->
                list.map { book ->
                    if (book.id == bookId) {
                        val updatedChapters = book.chapters.map { ch ->
                            when {
                                ch.number < chapterNumber -> ch.copy(
                                    status = ChapterStatus.COMPLETED,
                                    progressPercent = 100,
                                    remainingLabel = ""
                                )
                                ch.number == chapterNumber -> ch.copy(
                                    durationLabel = durationFormatted,
                                    status = ChapterStatus.PLAYING,
                                    progressPercent = resolvedChapterProgress,
                                    remainingLabel = newRemaining
                                )
                                else -> ch.copy(
                                    status = ChapterStatus.UNPLAYED,
                                    progressPercent = 0,
                                    remainingLabel = ""
                                )
                            }
                        }
                        val bookTotalChaps = book.totalChaptersCount.coerceAtLeast(book.chapters.size).coerceAtLeast(1)
                        val overallProgress = calculateOverallBookProgress(
                            currentChapterNumber = chapterNumber,
                            totalChapters = bookTotalChaps,
                            currentChapterProgressPercent = resolvedChapterProgress
                        )
                        book.copy(
                            currentChapterTitle = newChapterFullTitle,
                            currentChapterShortLabel = newChapterShort,
                            currentChapterNumber = chapterNumber,
                            currentSentenceIndex = initialIndex,
                            currentChapterProgressPercent = resolvedChapterProgress,
                            progressPercent = overallProgress,
                            remainingTimeLabel = newRemaining,
                            totalDurationSeconds = chapterDurationSec,
                            currentPositionSeconds = currentSec,
                            lastReadEpochMillis = System.currentTimeMillis(),
                            sentences = chapterSentences,
                            chapters = updatedChapters
                        )
                    } else {
                        book
                    }
                }
            }

            val isBookmarked = selectedBook.bookmarks.any {
                it.chapterNumber == chapterNumber && it.sentenceIndex == initialIndex
            }

            if (chapterLoadGenCounter.get() != currentGen) {
                return@launch
            }

            _playbackState.update { current ->
                if (chapterLoadGenCounter.get() != currentGen) return@update current
                current?.copy(
                    progressPercent = resolvedChapterProgress,
                    currentTime = formatSeconds(currentSec),
                    totalTime = durationFormatted,
                    currentSeconds = currentSec,
                    totalSeconds = chapterDurationSec,
                    remainingLabel = newRemaining,
                    activeSentenceIndex = initialIndex,
                    isBookmarked = isBookmarked
                )
            }

            persistBooksAsync()
            refreshVieNeuChapterCacheBanner()
            resolveActiveVieNeuVoiceItem()?.let { vieNeuVoice ->
                sherpaController?.pruneVieNeuCacheForPolicy(
                    bookId = bookId,
                    currentChapterNumber = chapterNumber,
                    voiceId = vieNeuVoice.id,
                    policy = _appSettings.value.vieNeuCachePolicy
                )
            }

            if (wasPlaying && chapterLoadGenCounter.get() == currentGen) {
                playCurrentSentence()
            }
        }
    }

    override fun togglePlayPause() {
        val current = _playbackState.value ?: run {
            val fallbackId = _selectedBookIdForDetail.value.ifBlank { _books.value.firstOrNull()?.id ?: "" }
            if (fallbackId.isNotBlank()) {
                selectBookForPlayback(fallbackId)
                _playbackState.value
            } else null
        } ?: return

        if (current.isPlaying) {
            pausePlayback()
        } else {
            resumePlayback()
        }
    }

    override fun resumePlayback() {
        _previewingVoiceId.value = null
        val current = _playbackState.value ?: run {
            val fallbackId = _selectedBookIdForDetail.value.ifBlank { _books.value.firstOrNull()?.id ?: "" }
            if (fallbackId.isNotBlank()) {
                selectBookForPlayback(fallbackId)
                _playbackState.value
            } else null
        } ?: return

        if (current.bookId.isBlank()) return
        _previewingAmbientTrackId.value = null
        _playbackState.update { it?.copy(isPlaying = true) }
        appContext?.let { PlaybackForegroundService.startOrUpdate(it) }
        syncBackgroundMusicPlayback()
        sleepTimerCoordinator.startIfConfigured()
        sleepTimerCoordinator.startReadingTimeTracker(::recordReadingTime)
        startPlaybackTicker()
        playCurrentSentence()
    }

    override fun pausePlayback() {
        sentenceDelayJob?.cancel()
        speechWatchdogJob?.cancel()
        speechWatchdogJob = null
        speechWatchdogRetries = 0
        wordPacingJob?.cancel()
        wordPacingJob = null
        sleepTimerCoordinator.cancelCountdown()
        stopPlaybackTicker()
        _playbackState.update { it?.copy(isPlaying = false) }
        ttsController?.stop()
        sherpaController?.stop()
        syncBackgroundMusicPlayback()
        sleepTimerCoordinator.stopReadingTimeTracker()
    }

    override fun stopPlayback() {
        chapterLoadGenCounter.incrementAndGet()
        chapterLoadingJob?.cancel()
        chapterLoadingJob = null
        sentenceDelayJob?.cancel()
        speechWatchdogJob?.cancel()
        speechWatchdogJob = null
        speechWatchdogRetries = 0
        wordPacingJob?.cancel()
        wordPacingJob = null
        sleepTimerCoordinator.cancelCountdown()
        stopPlaybackTicker()
        _playbackState.update { it?.copy(isPlaying = false, activeWordStart = -1, activeWordEnd = -1) }
        ttsController?.stop()
        sherpaController?.stop()
        sherpaController?.clearPrefetchCache()
        sherpaController?.releaseModel()
        _previewingAmbientTrackId.value = null
        backgroundMusicController?.release()
        sleepTimerCoordinator.stopReadingTimeTracker()
    }

    override fun selectSentence(sentenceIndex: Int) {
        selectSentenceInternal(sentenceIndex, shouldTriggerSpeak = true, isAutoAdvance = false)
    }

    private fun selectSentenceInternal(
        sentenceIndex: Int,
        shouldTriggerSpeak: Boolean,
        isAutoAdvance: Boolean = false
    ) {
        sentenceDelayJob?.cancel()
        speechWatchdogJob?.cancel()
        speechWatchdogJob = null
        if (!isAutoAdvance) {
            speechWatchdogRetries = 0
        }
        wordPacingJob?.cancel()
        wordPacingJob = null
        if (!isAutoAdvance) {
            sherpaController?.clearPrefetchCache()
        }
        val current = _playbackState.value ?: return
        val book = _books.value.find { it.id == current.bookId } ?: return
        val sentence = book.sentences.getOrNull(sentenceIndex) ?: return

        val isBookmarked = book.bookmarks.any {
            it.chapterNumber == book.currentChapterNumber && it.sentenceIndex == sentenceIndex
        }

        var updatedSec = 0
        var updatedProgress = 0
        var wasPlaying = false
        _playbackState.update { cur ->
            if (cur == null) return@update null
            wasPlaying = cur.isPlaying
            val (sec, label, prog) = if (isAutoAdvance) {
                Triple(cur.currentSeconds, cur.currentTime, cur.progressPercent)
            } else {
                val seekSec = sentence.timestampSeconds.coerceIn(0, cur.totalSeconds.coerceAtLeast(1))
                val seekProg = ((seekSec.toFloat() / cur.totalSeconds.coerceAtLeast(1)) * 100f)
                    .roundToInt().coerceIn(0, 100)
                Triple(seekSec, formatSeconds(seekSec), seekProg)
            }
            updatedSec = sec
            updatedProgress = prog
            cur.copy(
                activeSentenceIndex = sentenceIndex,
                currentTime = label,
                currentSeconds = sec,
                progressPercent = prog,
                isBookmarked = isBookmarked,
                activeWordStart = -1,
                activeWordEnd = -1
            )
        }
        updateBookProgress(book.id, updatedProgress, updatedSec, sentenceIndex)

        if (shouldTriggerSpeak && wasPlaying) {
            playCurrentSentence()
        }
    }

    private fun playCurrentSentence() {
        sentenceDelayJob?.cancel()
        speechWatchdogJob?.cancel()
        speechWatchdogJob = null
        val current = _playbackState.value ?: return
        if (!current.isPlaying) return
        startPlaybackTicker()
        syncBackgroundMusicPlayback()

        val book = _books.value.find { it.id == current.bookId } ?: return

        // If book sentences are empty, trigger async chapter load and let its completion callback call playCurrentSentence()
        if (book.sentences.isEmpty() && !book.epubFilePath.isNullOrBlank()) {
            selectChapterForPlaybackInternal(book.id, book.currentChapterNumber)
            return
        }

        if (book.sentences.isEmpty()) {
            Log.w(TAG, "Cannot play: no sentences in chapter")
            _playbackState.update { it?.copy(isPlaying = false) }
            return
        }

        val sentenceIdx = current.activeSentenceIndex.coerceIn(0, book.sentences.lastIndex)
        val sentence = book.sentences.getOrNull(sentenceIdx) ?: return

        val speed = current.playbackSpeed
        val pitchVal = _voiceTuningSettings.value.pitch
        val pitch = 1.0f + (pitchVal * 0.05f).coerceIn(-0.4f, 0.4f)

        wordPacingJob?.cancel()
        hasNativeWordRange = false
        _playbackState.update { it?.copy(activeWordStart = -1, activeWordEnd = -1) }

        appContext?.let { PlaybackForegroundService.startOrUpdate(it) }

        val activeVoiceItem = _voiceItems.value.find { it.name == current.voiceName }
            ?: _voiceItems.value.firstOrNull { it.isDefault }
        val useAiSherpa = activeVoiceItem != null &&
            activeVoiceItem.isAiVoice &&
            aiVoiceModelManager?.isModelInstalled(activeVoiceItem.id) == true

        val useVieNeuContinuous = useAiSherpa &&
            activeVoiceItem?.engineType == AiVoiceEngineType.VIENEU_V3_TURBO

        if (useAiSherpa && activeVoiceItem != null) {
            ttsController?.stop()
            if (useVieNeuContinuous) {
                sherpaController?.startVieNeuChapterPlayback(
                    bookId = book.id,
                    chapterNumber = book.currentChapterNumber,
                    voiceId = activeVoiceItem.id,
                    rawSentences = book.sentences.map { it.text },
                    startSentenceIndex = sentenceIdx,
                    speed = speed,
                    pitch = pitch
                )
            } else {
                sherpaController?.speakSentence(
                    sentenceIndex = sentenceIdx,
                    rawText = sentence.text,
                    voiceId = activeVoiceItem.id,
                    speed = speed,
                    pitch = pitch
                )
            }
        } else {
            sherpaController?.stop()
            sherpaController?.releaseModel()
            ttsController?.setVoiceByName(current.voiceName)
            ttsController?.speakSentence(
                sentenceIndex = sentenceIdx,
                text = sentence.text,
                speed = speed,
                pitch = pitch
            )

            // Watchdog: recover if Android System TTS drops an utterance without calling onStart/onDone/onError
            speechWatchdogJob = repoScope.launch(Dispatchers.Main) {
                delay(8_000L)
                val stateNow = _playbackState.value ?: return@launch
                if (stateNow.isPlaying &&
                    stateNow.activeSentenceIndex == sentenceIdx &&
                    ttsController?.isSpeaking?.value != true
                ) {
                    if (speechWatchdogRetries < 1) {
                        speechWatchdogRetries++
                        Log.w(TAG, "System TTS watchdog triggered at sentence $sentenceIdx -> retrying")
                        playCurrentSentence()
                    } else {
                        speechWatchdogRetries = 0
                        Log.w(TAG, "System TTS watchdog triggered twice at sentence $sentenceIdx -> advancing")
                        handleSentenceCompleted(sentenceIdx)
                    }
                }
            }
        }

        // Fallback word tracker in case active engine doesn't emit onRangeStart
        if (!useVieNeuContinuous) {
            wordPacingJob = repoScope.launch(Dispatchers.Default) {
                delay(280)
                if (hasNativeWordRange) return@launch
                val words = VietnameseTextSegmenter.getWordSpans(sentence.text)
                if (words.isEmpty()) return@launch
                val msPerChar = (45f / speed).toLong().coerceIn(25L, 75L)
                for (w in words) {
                    if (hasNativeWordRange) break
                    val state = _playbackState.value ?: break
                    if (!state.isPlaying || state.activeSentenceIndex != sentenceIdx) break
                    _playbackState.update { it?.copy(activeWordStart = w.start, activeWordEnd = w.end) }
                    val wordDuration = (w.word.length * msPerChar).coerceIn(120L, 450L)
                    delay(wordDuration)
                }
            }
        }
    }

    private suspend fun handleSentenceCompleted(sentenceIndex: Int) {
        wordPacingJob?.cancel()
        wordPacingJob = null

        val current = _playbackState.value ?: return
        if (!current.isPlaying) return
        if (current.activeSentenceIndex != sentenceIndex) return

        val activeVoiceItem = _voiceItems.value.find { it.name == current.voiceName }
            ?: _voiceItems.value.firstOrNull { it.isDefault }
        val isAiVoiceActive = activeVoiceItem != null &&
            activeVoiceItem.isAiVoice &&
            aiVoiceModelManager?.isModelInstalled(activeVoiceItem.id) == true

        val pauseSec = _voiceTuningSettings.value.sentencePauseSeconds
        val requestedPauseMs = (pauseSec * 1000f).toLong()
        val effectivePauseMs = if (isAiVoiceActive) {
            // AudioTrack reuse reduces end-of-sentence drain overhead to ~95ms.
            (requestedPauseMs - 95L).coerceAtLeast(0L)
        } else {
            requestedPauseMs
        }
        if (effectivePauseMs > 30L) {
            delay(effectivePauseMs)
        }

        val stateAfterDelay = _playbackState.value ?: return
        if (!stateAfterDelay.isPlaying || stateAfterDelay.activeSentenceIndex != sentenceIndex) return

        val book = _books.value.find { it.id == current.bookId } ?: return
        val nextIndex = sentenceIndex + 1

        if (nextIndex < book.sentences.size) {
            selectSentenceInternal(nextIndex, shouldTriggerSpeak = true, isAutoAdvance = true)
        } else {
            handleChapterCompleted()
        }
    }

    private fun handleChapterCompleted() {
        val current = _playbackState.value ?: return
        if (!current.isPlaying) return
        val book = _books.value.find { it.id == current.bookId } ?: return
        val stopAtEndOfChapter = _appSettings.value.stopAtEndOfChapter
        if (stopAtEndOfChapter) {
            _playbackState.update { it?.copy(isPlaying = false) }
            stopPlaybackTicker()
            ttsController?.stop()
            sherpaController?.stop()
            syncBackgroundMusicPlayback()
            sleepTimerCoordinator.stopReadingTimeTracker()
        } else {
            val nextChapterNum = book.currentChapterNumber + 1
            val nextChapterExists = book.chapters.any { it.number == nextChapterNum }
            if (nextChapterExists) {
                selectChapterForPlaybackInternal(book.id, nextChapterNum)
            } else {
                // Reached end of the entire book!
                _playbackState.update { it?.copy(isPlaying = false) }
                stopPlaybackTicker()
                ttsController?.stop()
                sherpaController?.stop()
                syncBackgroundMusicPlayback()
                sleepTimerCoordinator.stopReadingTimeTracker()
            }
        }
    }

    override fun skipToPreviousSentence() {
        val current = _playbackState.value ?: return
        val book = _books.value.find { it.id == current.bookId } ?: return
        if (current.activeSentenceIndex > 0) {
            selectSentence(current.activeSentenceIndex - 1)
        } else if (book.currentChapterNumber > 1) {
            val prevChapterNum = book.currentChapterNumber - 1
            if (book.chapters.any { it.number == prevChapterNum }) {
                selectChapterForPlaybackInternal(book.id, prevChapterNum)
            }
        }
    }

    override fun skipToNextSentence() {
        val current = _playbackState.value ?: return
        val book = _books.value.find { it.id == current.bookId } ?: return
        if (current.activeSentenceIndex < book.sentences.lastIndex) {
            selectSentence(current.activeSentenceIndex + 1)
        } else {
            val nextChapterNum = book.currentChapterNumber + 1
            if (book.chapters.any { it.number == nextChapterNum }) {
                selectChapterForPlaybackInternal(book.id, nextChapterNum)
            }
        }
    }

    override fun skipToPreviousChapter() {
        val current = _playbackState.value ?: return
        val book = _books.value.find { it.id == current.bookId } ?: return
        val prevChapterNum = (book.currentChapterNumber - 1).coerceAtLeast(1)
        if (prevChapterNum != book.currentChapterNumber && book.chapters.any { it.number == prevChapterNum }) {
            selectChapterForPlaybackInternal(book.id, prevChapterNum)
        }
    }

    override fun skipToNextChapter() {
        val current = _playbackState.value ?: return
        val book = _books.value.find { it.id == current.bookId } ?: return
        val nextChapterNum = (book.currentChapterNumber + 1).coerceAtMost(book.totalChaptersCount.coerceAtLeast(book.chapters.size))
        if (nextChapterNum != book.currentChapterNumber && book.chapters.any { it.number == nextChapterNum }) {
            selectChapterForPlaybackInternal(book.id, nextChapterNum)
        }
    }

    override fun seekToSeconds(seconds: Int) {
        sentenceDelayJob?.cancel()
        val current = _playbackState.value ?: return
        val clampedSeconds = seconds.coerceIn(0, current.totalSeconds.coerceAtLeast(1))
        val progress = ((clampedSeconds.toFloat() / current.totalSeconds.coerceAtLeast(1)) * 100f)
            .roundToInt()
            .coerceIn(0, 100)

        val book = _books.value.find { it.id == current.bookId }
        val matchingSentenceIdx = book?.sentences
            ?.indexOfLast { it.timestampSeconds <= clampedSeconds }
            ?.takeIf { it >= 0 }
            ?: current.activeSentenceIndex

        val isBookmarked = book?.bookmarks?.any {
            it.chapterNumber == (book.currentChapterNumber) && it.sentenceIndex == matchingSentenceIdx
        } ?: false

        val wasPlaying = current.isPlaying
        _playbackState.update { cur ->
            cur?.copy(
                currentSeconds = clampedSeconds,
                currentTime = formatSeconds(clampedSeconds),
                progressPercent = progress,
                activeSentenceIndex = matchingSentenceIdx,
                isBookmarked = isBookmarked
            )
        }
        updateBookProgress(current.bookId, progress, clampedSeconds, matchingSentenceIdx)
        sherpaController?.clearPrefetchCache()

        if (wasPlaying) {
            ttsController?.stop()
            sherpaController?.stop()
            playCurrentSentence()
        }
    }

    override fun seekByDeltaSeconds(deltaSeconds: Int) {
        val current = _playbackState.value ?: return
        seekToSeconds(current.currentSeconds + deltaSeconds)
    }

    private suspend fun loadChapterRawTextsForPrewarm(
        bookId: String,
        nextChapterNumber: Int
    ): List<String>? = withContext(Dispatchers.IO) {
        val book = _books.value.find { it.id == bookId } ?: return@withContext null
        val targetChapter = book.chapters.find { it.number == nextChapterNumber } ?: return@withContext null
        if (book.epubFilePath.isNullOrBlank() || targetChapter.entryHref.isBlank()) {
            return@withContext null
        }
        val (rawSentences, _) = EpubAndTxtParser.loadEpubChapterSentences(
            epubFilePath = book.epubFilePath,
            entryHref = targetChapter.entryHref,
            chapterTitle = targetChapter.title
        )
        if (rawSentences.isEmpty()) return@withContext null
        val cleanedFirst = VietnameseSentenceTokenizer.cleanLeadingHeadingFromSentence(
            text = rawSentences[0].text,
            chapterTitle = targetChapter.title
        )
        List(rawSentences.size) { idx ->
            if (idx == 0) cleanedFirst else rawSentences[idx].text
        }
    }

    private fun resolveActiveVieNeuVoiceItem(voiceName: String? = _playbackState.value?.voiceName): VoiceItem? {
        val candidate = if (!voiceName.isNullOrBlank()) {
            _voiceItems.value.find { it.name == voiceName }
        } else {
            _voiceItems.value.firstOrNull { it.isDefault }
        } ?: _voiceItems.value.firstOrNull { it.isDefault } ?: return null
        val isVieNeu = candidate.isAiVoice &&
            candidate.engineType == AiVoiceEngineType.VIENEU_V3_TURBO &&
            aiVoiceModelManager?.isModelInstalled(candidate.id) == true
        return if (isVieNeu) candidate else null
    }

    private fun refreshVieNeuChapterCacheBanner() {
        val current = _playbackState.value
        val bookId = current?.bookId ?: _selectedBookIdForDetail.value
        val book = _books.value.find { it.id == bookId }
        val voiceName = current?.voiceName ?: book?.voiceName
        val vieNeuVoice = resolveActiveVieNeuVoiceItem(voiceName)
        sherpaController?.refreshVieNeuCacheState(
            isVieNeuActive = vieNeuVoice != null && book != null,
            bookId = book?.id.orEmpty(),
            chapterNumber = book?.currentChapterNumber ?: 1,
            voiceId = vieNeuVoice?.id.orEmpty(),
            rawSentences = book?.sentences?.map { it.text }.orEmpty()
        )
    }

    override fun startChapterPreRender() {
        val current = _playbackState.value
        val bookId = current?.bookId ?: _selectedBookIdForDetail.value
        val book = _books.value.find { it.id == bookId } ?: return
        val voiceName = current?.voiceName ?: book.voiceName
        val vieNeuVoice = resolveActiveVieNeuVoiceItem(voiceName) ?: return
        if (book.sentences.isEmpty()) return
        val startIdx = (current?.activeSentenceIndex ?: book.currentSentenceIndex).coerceIn(0, book.sentences.lastIndex)
        sherpaController?.startVieNeuPreRender(
            bookId = book.id,
            chapterNumber = book.currentChapterNumber,
            voiceId = vieNeuVoice.id,
            rawSentences = book.sentences.map { it.text },
            priorityStartIndex = startIdx
        )
    }

    override fun startBatchChapterPreRender(chapterCount: Int) {
        val current = _playbackState.value
        val bookId = current?.bookId ?: _selectedBookIdForDetail.value
        val book = _books.value.find { it.id == bookId } ?: return
        val voiceName = current?.voiceName ?: book.voiceName
        val vieNeuVoice = resolveActiveVieNeuVoiceItem(voiceName) ?: return
        if (book.sentences.isEmpty()) return
        val startIdx = (current?.activeSentenceIndex ?: book.currentSentenceIndex).coerceIn(0, book.sentences.lastIndex)
        sherpaController?.startVieNeuBatchPreRender(
            bookId = book.id,
            startChapterNumber = book.currentChapterNumber,
            chapterCount = chapterCount,
            voiceId = vieNeuVoice.id,
            firstChapterRawSentences = book.sentences.map { it.text },
            priorityStartIndex = startIdx
        )
    }

    override fun cancelChapterPreRender() {
        sherpaController?.cancelVieNeuPreRender()
    }

    override fun cyclePlaybackSpeed() {
        val nextSpeed = when {
            (_playbackState.value?.playbackSpeed ?: 1.0f) < 1.1f -> 1.2f
            (_playbackState.value?.playbackSpeed ?: 1.0f) < 1.3f -> 1.5f
            else -> 1.0f
        }
        val current = _playbackState.value
        val vieNeuActive = resolveActiveVieNeuVoiceItem(current?.voiceName) != null
        val pitchMultiplier = 1.0f + (_voiceTuningSettings.value.pitch * 0.05f).coerceIn(-0.4f, 0.4f)

        if (vieNeuActive) {
            _playbackState.update { cur -> cur?.copy(playbackSpeed = nextSpeed) }
            sherpaController?.updateVieNeuSpeedAndPitch(nextSpeed, pitchMultiplier)
            return
        }

        val book = _books.value.find { it.id == current?.bookId }
        val activeSentence = book?.sentences?.getOrNull(current?.activeSentenceIndex ?: 0)

        _playbackState.update { cur ->
            if (cur == null) return@update null
            if (activeSentence != null) {
                val startSec = activeSentence.timestampSeconds.coerceIn(0, cur.totalSeconds.coerceAtLeast(1))
                val startProg = ((startSec.toFloat() / cur.totalSeconds.coerceAtLeast(1)) * 100f).roundToInt().coerceIn(0, 100)
                cur.copy(
                    playbackSpeed = nextSpeed,
                    currentSeconds = startSec,
                    currentTime = formatSeconds(startSec),
                    progressPercent = startProg,
                    activeWordStart = -1,
                    activeWordEnd = -1
                )
            } else {
                cur.copy(playbackSpeed = nextSpeed)
            }
        }
        ttsController?.setSpeechRate(nextSpeed)
        sherpaController?.clearPrefetchCache()
        if (_playbackState.value?.isPlaying == true) {
            playCurrentSentence()
        }
    }

    override fun selectVoice(voiceName: String) {
        val current = _playbackState.value ?: return
        val matchedItem = _voiceItems.value.find { it.name == voiceName }
        if (matchedItem != null && !matchedItem.isSelectablePrimaryVoice) return
        _playbackState.update { it?.copy(voiceName = voiceName) }
        val resolvedRegion = matchedItem?.let {
            if (it.isAiVoice) "AI • ${it.gender}" else it.gender
        }
        var savedRegion: String? = null
        _books.update { list ->
            list.map {
                if (it.id == current.bookId) {
                    val nextRegion = resolvedRegion ?: it.voiceRegion
                    savedRegion = nextRegion
                    it.copy(
                        voiceName = voiceName,
                        voiceRegion = nextRegion
                    )
                } else {
                    it
                }
            }
        }
        savedRegion?.let { region ->
            localStorage?.saveBookVoiceHot(current.bookId, voiceName, region)
        }
        sherpaController?.clearPrefetchCache()
        if (matchedItem == null || !matchedItem.isAiVoice) {
            sherpaController?.releaseModel()
        }
        if (matchedItem == null || !matchedItem.isAiVoice) {
            ttsController?.setVoiceByName(voiceName)
        }
        if (matchedItem != null) {
            syncDefaultVoiceSelection(matchedItem.id)
        }
        refreshVieNeuChapterCacheBanner()
        if (current.isPlaying) {
            playCurrentSentence()
        }
        persistBooksImmediate()
    }

    override fun selectVoiceForBook(bookId: String, voiceName: String, voiceRegion: String) {
        val matchedItem = _voiceItems.value.find { it.name == voiceName }
        if (matchedItem != null && !matchedItem.isSelectablePrimaryVoice) return
        _books.update { list ->
            list.map {
                if (it.id == bookId) {
                    it.copy(voiceName = voiceName, voiceRegion = voiceRegion)
                } else {
                    it
                }
            }
        }
        localStorage?.saveBookVoiceHot(bookId, voiceName, voiceRegion)
        _playbackState.update { current ->
            if (current?.bookId == bookId) {
                current.copy(voiceName = voiceName)
            } else {
                current
            }
        }
        if (matchedItem != null) {
            syncDefaultVoiceSelection(matchedItem.id)
        }
        if (_playbackState.value?.bookId == bookId) {
            sherpaController?.clearPrefetchCache()
            if (matchedItem == null || !matchedItem.isAiVoice) {
                sherpaController?.releaseModel()
            }
            refreshVieNeuChapterCacheBanner()
            if (_playbackState.value?.isPlaying == true) {
                if (matchedItem == null || !matchedItem.isAiVoice) {
                    ttsController?.setVoiceByName(voiceName)
                }
                playCurrentSentence()
            }
        }
        persistBooksImmediate()
    }

    private fun syncDefaultVoiceSelection(voiceId: String) {
        var savedVoiceItems: List<VoiceItem>? = null
        _voiceItems.update { list ->
            val updated = list.map { item ->
                when {
                    item.id == voiceId -> item.copy(
                        isDefault = true,
                        installStatus = VoiceInstallStatus.ACTIVE_DEFAULT,
                        downloadProgressPercent = 100
                    )
                    item.installStatus == VoiceInstallStatus.ACTIVE_DEFAULT -> item.copy(
                        isDefault = false,
                        installStatus = VoiceInstallStatus.DOWNLOADED
                    )
                    else -> item.copy(isDefault = false)
                }
            }
            savedVoiceItems = updated
            updated
        }
        savedVoiceItems?.let { localStorage?.saveVoiceItems(it) }
        localStorage?.saveDefaultVoiceId(voiceId)
    }

    override fun setDefaultVoice(voiceId: String) {
        val selectedVoice = _voiceItems.value.find { it.id == voiceId } ?: return
        if (!selectedVoice.isSelectablePrimaryVoice) return
        val wasAlreadyDefault = selectedVoice.isDefault && selectedVoice.installStatus == VoiceInstallStatus.ACTIVE_DEFAULT
        if (!wasAlreadyDefault) {
            syncDefaultVoiceSelection(selectedVoice.id)
        } else {
            localStorage?.saveDefaultVoiceId(selectedVoice.id)
        }

        _playbackState.update { current ->
            current?.copy(voiceName = selectedVoice.name)
        }
        sherpaController?.clearPrefetchCache()
        if (!selectedVoice.isAiVoice) {
            sherpaController?.releaseModel()
            ttsController?.setVoiceByName(selectedVoice.name)
        }
        val newRegion = if (selectedVoice.isAiVoice) "AI • ${selectedVoice.gender}" else selectedVoice.gender
        var updatedIds: List<String> = emptyList()
        _books.update { list ->
            updatedIds = list.map { it.id }
            list.map {
                it.copy(
                    voiceName = selectedVoice.name,
                    voiceRegion = newRegion
                )
            }
        }
        if (updatedIds.isNotEmpty()) {
            localStorage?.saveAllBookVoicesHot(updatedIds, selectedVoice.name, newRegion)
        }
        persistBooksImmediate()
        refreshVieNeuChapterCacheBanner()
        if (_playbackState.value?.isPlaying == true) {
            playCurrentSentence()
        }
    }

    override fun startVoiceDownload(voiceId: String) {
        val targetVoice = _voiceItems.value.find { it.id == voiceId } ?: return
        val targetKey = targetVoice.storageKey
        voiceDownloadJobs[targetKey]?.cancel()
        val modelMgr = aiVoiceModelManager ?: return

        _voiceItems.update { list ->
            list.map { item ->
                if (item.storageKey == targetKey) {
                    item.copy(
                        installStatus = VoiceInstallStatus.DOWNLOADING,
                        downloadProgressPercent = 1,
                        isDownloadPaused = false
                    )
                } else {
                    item
                }
            }
        }

        val job = repoScope.launch {
            val currentJob = coroutineContext.job
            try {
                voiceDiskMutex.withLock {
                    // Ensure any prior deletion finishes before writing .part files.
                }
                val result = modelMgr.downloadVoiceModel(
                    voice = targetVoice,
                    isPausedProvider = {
                        _voiceItems.value.any { it.storageKey == targetKey && it.isDownloadPaused }
                    },
                    onProgress = { progress ->
                        _voiceItems.update { list ->
                            list.map { item ->
                                if (item.storageKey == targetKey && item.installStatus == VoiceInstallStatus.DOWNLOADING) {
                                    item.copy(downloadProgressPercent = progress.coerceIn(1, 99))
                                } else {
                                    item
                                }
                            }
                        }
                    }
                )

                result.onSuccess {
                    if (targetVoice.engineType == AiVoiceEngineType.KITTEN_EN) {
                        sherpaController?.clearPrefetchCache()
                    }
                    var savedVoices: List<VoiceItem>? = null
                    _voiceItems.update { list ->
                        val nextList = list.map { item ->
                            if (item.storageKey == targetKey) {
                                item.copy(
                                    installStatus = VoiceInstallStatus.DOWNLOADED,
                                    downloadProgressPercent = 100,
                                    isDownloadPaused = false
                                )
                            } else {
                                item
                            }
                        }
                        savedVoices = nextList
                        nextList
                    }
                    savedVoices?.let { localStorage?.saveVoiceItems(it) }
                }.onFailure { err ->
                    if (err is CancellationException) throw err
                    Log.e(TAG, "AI voice download failed for $voiceId ($targetKey): ${err.message}")
                    var savedVoices: List<VoiceItem>? = null
                    _voiceItems.update { list ->
                        val nextList = list.map { item ->
                            if (item.storageKey == targetKey) {
                                item.copy(
                                    installStatus = VoiceInstallStatus.NOT_DOWNLOADED,
                                    downloadProgressPercent = 0,
                                    isDownloadPaused = false
                                )
                            } else {
                                item
                            }
                        }
                        savedVoices = nextList
                        nextList
                    }
                    savedVoices?.let { localStorage?.saveVoiceItems(it) }
                }
            } finally {
                voiceDownloadJobs.remove(targetKey, currentJob)
            }
        }
        voiceDownloadJobs[targetKey] = job
    }

    override fun togglePauseVoiceDownload(voiceId: String) {
        val targetKey = _voiceItems.value.find { it.id == voiceId }?.storageKey ?: voiceId
        _voiceItems.update { list ->
            val currentPaused = list.firstOrNull { it.storageKey == targetKey }?.isDownloadPaused ?: false
            list.map { item ->
                if (item.storageKey == targetKey && item.installStatus == VoiceInstallStatus.DOWNLOADING) {
                    item.copy(isDownloadPaused = !currentPaused)
                } else {
                    item
                }
            }
        }
    }

    override fun cancelVoiceDownload(voiceId: String) {
        val targetKey = _voiceItems.value.find { it.id == voiceId }?.storageKey ?: voiceId
        voiceDownloadJobs.remove(targetKey)?.cancel()
        repoScope.launch(Dispatchers.IO) {
            voiceDiskMutex.withLock {
                aiVoiceModelManager?.deleteVoiceModel(voiceId)
            }
        }
        var savedVoices: List<VoiceItem>? = null
        _voiceItems.update { list ->
            val updated = list.map { item ->
                if (item.storageKey == targetKey) {
                    item.copy(
                        installStatus = VoiceInstallStatus.NOT_DOWNLOADED,
                        downloadProgressPercent = 0,
                        isDownloadPaused = false
                    )
                } else {
                    item
                }
            }
            savedVoices = updated
            updated
        }
        savedVoices?.let { localStorage?.saveVoiceItems(it) }
    }

    override fun deleteDownloadedVoice(voiceId: String) {
        val targetVoice = _voiceItems.value.find { it.id == voiceId }
        val targetKey = targetVoice?.storageKey ?: voiceId
        voiceDownloadJobs.remove(targetKey)?.cancel()
        if (targetVoice?.group == VoiceGroup.ENGLISH_HELPER) {
            sherpaController?.releaseEnglishHelper()
        } else {
            sherpaController?.stop()
            sherpaController?.releaseModel()
        }
        repoScope.launch(Dispatchers.IO) {
            voiceDiskMutex.withLock {
                aiVoiceModelManager?.deleteVoiceModel(voiceId)
            }
        }
        var savedVoices: List<VoiceItem>? = null
        _voiceItems.update { list ->
            val target = list.find { it.id == voiceId } ?: return@update list
            if (target.group == VoiceGroup.SYSTEM) return@update list

            val wasDefault = list.any { it.storageKey == targetKey && it.isDefault }
            val updated = list.map { item ->
                if (item.storageKey == targetKey) {
                    item.copy(
                        installStatus = VoiceInstallStatus.NOT_DOWNLOADED,
                        downloadProgressPercent = 0,
                        isDefault = false
                    )
                } else {
                    item
                }
            }

            val finalVoices = if (wasDefault) {
                val fallbackId = updated.firstOrNull {
                    it.isSelectablePrimaryVoice && it.installStatus == VoiceInstallStatus.DOWNLOADED
                }?.id
                updated.map { item ->
                    if (item.id == fallbackId) {
                        item.copy(
                            isDefault = true,
                            installStatus = VoiceInstallStatus.ACTIVE_DEFAULT
                        )
                    } else {
                        item
                    }
                }
            } else {
                updated
            }
            savedVoices = finalVoices
            finalVoices
        }
        savedVoices?.let { localStorage?.saveVoiceItems(it) }
    }

    override fun updateVoiceTuning(settings: VoiceTuningSettings) {
        _voiceTuningSettings.value = settings
        localStorage?.saveVoiceTuningSettings(settings)
        val current = _playbackState.value
        val pitchMultiplier = 1.0f + (settings.pitch * 0.05f).coerceIn(-0.4f, 0.4f)
        if (resolveActiveVieNeuVoiceItem(current?.voiceName) != null) {
            _playbackState.update { cur -> cur?.copy(playbackSpeed = settings.speed) }
            sherpaController?.updateVieNeuSpeedAndPitch(settings.speed, pitchMultiplier)
            return
        }

        val book = _books.value.find { it.id == current?.bookId }
        val activeSentence = book?.sentences?.getOrNull(current?.activeSentenceIndex ?: 0)

        _playbackState.update { cur ->
            if (cur == null) return@update null
            if (cur.isPlaying && activeSentence != null) {
                val startSec = activeSentence.timestampSeconds.coerceIn(0, cur.totalSeconds.coerceAtLeast(1))
                val startProg = ((startSec.toFloat() / cur.totalSeconds.coerceAtLeast(1)) * 100f).roundToInt().coerceIn(0, 100)
                cur.copy(
                    playbackSpeed = settings.speed,
                    currentSeconds = startSec,
                    currentTime = formatSeconds(startSec),
                    progressPercent = startProg,
                    activeWordStart = -1,
                    activeWordEnd = -1
                )
            } else {
                cur.copy(playbackSpeed = settings.speed)
            }
        }
        ttsController?.setSpeechRate(settings.speed)
        ttsController?.setPitch(pitchMultiplier)
        sherpaController?.clearPrefetchCache()
        if (_playbackState.value?.isPlaying == true) {
            playCurrentSentence()
        }
    }

    override fun resetVoiceTuning() {
        val defaults = VoiceTuningSettings()
        updateVoiceTuning(defaults)
    }

    override fun addPronunciationRule(originalWord: String, spokenReplacement: String) {
        val word = originalWord.trim()
        val replacement = spokenReplacement.trim()
        if (word.isEmpty() || replacement.isEmpty()) return

        var updatedRules: List<PronunciationRule> = emptyList()
        _pronunciationRules.update { current ->
            val withoutExisting = current.filterNot { it.originalWord.equals(word, ignoreCase = true) }
            val newRule = PronunciationRule(
                id = "rule_${System.currentTimeMillis()}",
                originalWord = word,
                spokenReplacement = replacement
            )
            (listOf(newRule) + withoutExisting).also { updatedRules = it }
        }
        ttsController?.setPronunciationRules(updatedRules)
        sherpaController?.clearPrefetchCache()
        refreshVieNeuChapterCacheBanner()
        _appSettings.update { it.copy(dictionaryWordCount = updatedRules.size) }
        repoScope.launch(Dispatchers.IO) {
            localStorage?.savePronunciationRules(updatedRules)
        }
    }

    override fun deletePronunciationRule(ruleId: String) {
        var updatedRules: List<PronunciationRule> = emptyList()
        _pronunciationRules.update { current ->
            current.filterNot { it.id == ruleId }.also { updatedRules = it }
        }
        ttsController?.setPronunciationRules(updatedRules)
        sherpaController?.clearPrefetchCache()
        refreshVieNeuChapterCacheBanner()
        _appSettings.update { it.copy(dictionaryWordCount = updatedRules.size) }
        repoScope.launch(Dispatchers.IO) {
            localStorage?.savePronunciationRules(updatedRules)
        }
    }

    private inline fun updateAndPersistAppSettings(crossinline transform: (AppSettings) -> AppSettings) {
        var latest: AppSettings? = null
        _appSettings.update { current ->
            val next = transform(current)
            latest = next
            next
        }
        latest?.let { localStorage?.saveAppSettings(it) }
    }

    override fun updateAppearanceSettings(themeMode: ReadingThemeMode, fontSizePx: Int) {
        updateAndPersistAppSettings { current ->
            current.copy(
                themeMode = themeMode,
                fontSizePx = fontSizePx.coerceIn(14, 24)
            )
        }
    }

    override fun updateDrivingFontSize(fontSizeSp: Int) {
        updateAndPersistAppSettings { current ->
            current.copy(drivingFontSizeSp = fontSizeSp.coerceIn(24, 52))
        }
    }

    override fun setKeepScreenOn(enabled: Boolean) {
        updateAndPersistAppSettings { current ->
            current.copy(keepScreenOn = enabled)
        }
    }

    override fun updateHighlightLevel(level: HighlightLevel) {
        updateAndPersistAppSettings { current ->
            current.copy(highlightLevel = level)
        }
    }

    override fun updateAudioPlaybackSettings(autoScrollEnabled: Boolean, stopAtEndOfChapter: Boolean) {
        updateAndPersistAppSettings { current ->
            current.copy(
                autoScrollEnabled = autoScrollEnabled,
                stopAtEndOfChapter = stopAtEndOfChapter
            )
        }
    }

    override fun updateVieNeuCachePolicy(policy: VieNeuCacheRetentionPolicy) {
        updateAndPersistAppSettings { current ->
            current.copy(vieNeuCachePolicy = policy)
        }
        val bookId = _playbackState.value?.bookId ?: _selectedBookIdForDetail.value
        val book = _books.value.find { it.id == bookId } ?: return
        val vieNeuVoice = resolveActiveVieNeuVoiceItem(_playbackState.value?.voiceName ?: book.voiceName) ?: return
        sherpaController?.pruneVieNeuCacheForPolicy(
            bookId = book.id,
            currentChapterNumber = book.currentChapterNumber,
            voiceId = vieNeuVoice.id,
            policy = policy
        )
    }

    override suspend fun getVieNeuAudioCacheSizeBytes(): Long {
        return sherpaController?.getVieNeuCacheSizeBytes() ?: 0L
    }

    override suspend fun clearVieNeuAudioCache() {
        val wasPlayingVieNeu = _playbackState.value?.isPlaying == true && resolveActiveVieNeuVoiceItem() != null
        if (wasPlayingVieNeu) {
            pausePlayback()
        }
        sherpaController?.clearVieNeuAudioCache()
        refreshVieNeuChapterCacheBanner()
    }

    override suspend fun exportCurrentChapterAudioToUri(
        context: Context,
        uri: Uri,
        chapterNumber: Int?
    ): Result<String> = withContext(Dispatchers.IO) {
        try {
            val current = _playbackState.value
            val bookId = current?.bookId ?: _selectedBookIdForDetail.value
            val book = _books.value.find { it.id == bookId }
                ?: return@withContext Result.failure(IllegalStateException("Chưa chọn sách để xuất âm thanh"))
            val targetChapNum = chapterNumber ?: book.currentChapterNumber
            val voiceName = current?.voiceName ?: book.voiceName
            val vieNeuVoice = resolveActiveVieNeuVoiceItem(voiceName)
                ?: return@withContext Result.failure(IllegalStateException("Chỉ hỗ trợ xuất âm thanh khi dùng giọng VieNeu"))

            val rawSentences = if (targetChapNum == book.currentChapterNumber && book.sentences.isNotEmpty()) {
                book.sentences.map { it.text }
            } else {
                loadChapterRawTextsForPrewarm(book.id, targetChapNum).orEmpty()
            }
            if (rawSentences.isEmpty()) {
                return@withContext Result.failure(IllegalStateException("Không thể tải nội dung Chương $targetChapNum"))
            }

            val sherpa = sherpaController
                ?: return@withContext Result.failure(IllegalStateException("Bộ tổng hợp VieNeu chưa sẵn sàng"))
            val out = context.contentResolver.openOutputStream(uri)
                ?: return@withContext Result.failure(IllegalStateException("Không thể mở tệp đích để ghi"))
            val exported = out.use { stream ->
                sherpa.exportVieNeuChapterToWav(
                    bookId = book.id,
                    chapterNumber = targetChapNum,
                    voiceId = vieNeuVoice.id,
                    rawSentences = rawSentences,
                    outputStream = stream
                )
            }
            if (exported) {
                Result.success("Đã xuất âm thanh Chương $targetChapNum (.wav)")
            } else {
                Result.failure(IllegalStateException("Chương $targetChapNum chưa có dữ liệu âm thanh VieNeu để xuất"))
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            Log.e(TAG, "Failed exporting chapter audio", e)
            Result.failure(IllegalStateException(e.message ?: "Lỗi xuất file âm thanh"))
        }
    }

    override fun updateDefaultReadingSpeed(speed: Float) {
        val clamped = ((speed * 20f).roundToInt() / 20f).coerceIn(0.75f, 2.0f)
        updateAndPersistAppSettings { current ->
            current.copy(defaultSpeed = clamped)
        }
        var savedTuning: VoiceTuningSettings? = null
        _voiceTuningSettings.update { current ->
            val next = current.copy(speed = clamped)
            savedTuning = next
            next
        }
        savedTuning?.let { localStorage?.saveVoiceTuningSettings(it) }
        val current = _playbackState.value
        val book = _books.value.find { it.id == current?.bookId }
        val activeSentence = book?.sentences?.getOrNull(current?.activeSentenceIndex ?: 0)

        _playbackState.update { cur ->
            if (cur == null) return@update null
            if (cur.isPlaying && activeSentence != null) {
                val startSec = activeSentence.timestampSeconds.coerceIn(0, cur.totalSeconds.coerceAtLeast(1))
                val startProg = ((startSec.toFloat() / cur.totalSeconds.coerceAtLeast(1)) * 100f).roundToInt().coerceIn(0, 100)
                cur.copy(
                    playbackSpeed = clamped,
                    currentSeconds = startSec,
                    currentTime = formatSeconds(startSec),
                    progressPercent = startProg,
                    activeWordStart = -1,
                    activeWordEnd = -1
                )
            } else {
                cur.copy(playbackSpeed = clamped)
            }
        }
        ttsController?.setSpeechRate(clamped)
        sherpaController?.clearPrefetchCache()
        if (_playbackState.value?.isPlaying == true) {
            playCurrentSentence()
        }
    }

    override fun updateReadingReminder(
        enabled: Boolean,
        hour: Int,
        minute: Int,
        days: Set<Int>
    ) {
        val clampedHour = hour.coerceIn(0, 23)
        val clampedMinute = minute.coerceIn(0, 59)
        updateAndPersistAppSettings { current ->
            current.copy(
                reminderEnabled = enabled,
                reminderHour = clampedHour,
                reminderMinute = clampedMinute,
                reminderDays = days
            )
        }
        appContext?.let { ctx ->
            ReadingReminderScheduler.scheduleReminder(
                context = ctx,
                enabled = enabled,
                hour = clampedHour,
                minute = clampedMinute,
                days = days
            )
        }
    }

    override fun updateReaderProfile(userName: String, userRoleBadge: String) {
        val trimmedName = userName.trim().ifBlank { "Độc giả" }
        val trimmedRole = userRoleBadge.trim().ifBlank { "Độc giả" }
        updateAndPersistAppSettings { current ->
            current.copy(
                userName = trimmedName,
                userRoleBadge = trimmedRole
            )
        }
    }

    override fun completeOnboarding(userName: String, userRoleBadge: String) {
        updateReaderProfile(userName, userRoleBadge)
        localStorage?.setCompletedOnboarding(true)
        _showOnboarding.value = false
    }

    override fun updateDefaultSleepTimer(minutes: Int) {
        val clamped = minutes.coerceIn(0, 480)
        localStorage?.markDefaultSleepTimerExplicitlySet()
        updateAndPersistAppSettings { current ->
            current.copy(defaultSleepTimerMinutes = clamped)
        }
    }

    override fun toggleBookmark() {
        val current = _playbackState.value ?: return
        val book = _books.value.find { it.id == current.bookId } ?: return
        val sentenceIdx = current.activeSentenceIndex
        val sentence = book.sentences.getOrNull(sentenceIdx) ?: return
        val nextBookmarked = !current.isBookmarked

        _playbackState.update { it?.copy(isBookmarked = nextBookmarked) }
        _books.update { list ->
            list.map { item ->
                if (item.id == book.id) {
                    val updatedBookmarks = if (nextBookmarked) {
                        val newBm = BookBookmark(
                            id = "bm_${System.currentTimeMillis()}",
                            chapterTitle = current.chapterTitle,
                            quoteText = "\"${sentence.text}\"",
                            timestampLabel = sentence.timestampLabel,
                            chapterNumber = item.currentChapterNumber,
                            sentenceIndex = sentenceIdx
                        )
                        listOf(newBm) + item.bookmarks
                    } else {
                        item.bookmarks.filterNot {
                            it.chapterNumber == item.currentChapterNumber && it.sentenceIndex == sentenceIdx
                        }
                    }
                    item.copy(bookmarks = updatedBookmarks)
                } else {
                    item
                }
            }
        }
        persistBooksAsync()
    }

    override fun deleteBookmark(bookId: String, bookmarkId: String) {
        _books.update { list ->
            list.map { book ->
                if (book.id == bookId) {
                    book.copy(bookmarks = book.bookmarks.filterNot { it.id == bookmarkId })
                } else {
                    book
                }
            }
        }
        val currentPlayback = _playbackState.value
        if (currentPlayback?.bookId == bookId) {
            val currentBook = _books.value.find { it.id == bookId }
            val stillBookmarked = currentBook?.bookmarks?.any {
                it.chapterNumber == currentBook.currentChapterNumber && it.sentenceIndex == currentPlayback.activeSentenceIndex
            } ?: false
            _playbackState.update { cur ->
                if (cur?.bookId == bookId && cur.isBookmarked != stillBookmarked) {
                    cur.copy(isBookmarked = stillBookmarked)
                } else cur
            }
        }
        persistBooksAsync()
    }

    override fun deleteBook(bookId: String) {
        val targetBook = _books.value.find { it.id == bookId } ?: return

        if (_playbackState.value?.bookId == bookId) {
            chapterLoadGenCounter.incrementAndGet()
            chapterLoadingJob?.cancel()
            chapterLoadingJob = null
            sentenceDelayJob?.cancel()
            speechWatchdogJob?.cancel()
            speechWatchdogJob = null
            wordPacingJob?.cancel()
            wordPacingJob = null
            sleepTimerCoordinator.cancelCountdown()
            ttsController?.stop()
            sherpaController?.stop()
            sherpaController?.clearPrefetchCache()
            sleepTimerCoordinator.stopReadingTimeTracker()
            stopPlaybackTicker()
        }
        sherpaController?.deleteBookAudioCache(bookId)

        // Offload physical file deletions off the caller (Main) thread
        val epubFilePathToDelete = targetBook.epubFilePath
        val coverPathToDelete = targetBook.coverImagePath
        repoScope.launch(Dispatchers.IO) {
            epubFilePathToDelete?.let { path ->
                runCatching {
                    val file = File(path)
                    if (file.exists()) file.delete()
                    val idxFile1 = File(file.parentFile, "${file.nameWithoutExtension}.chapters.v2.idx")
                    if (idxFile1.exists()) idxFile1.delete()
                    val idxFile2 = File("$path.chapters.v2.idx")
                    if (idxFile2.exists()) idxFile2.delete()
                }.onFailure { e ->
                    if (e is CancellationException) throw e
                    Log.w(TAG, "Failed deleting book file or index at $path", e)
                }
            }
            coverPathToDelete?.let { path ->
                runCatching {
                    val file = File(path)
                    if (file.exists()) file.delete()
                }.onFailure { e ->
                    if (e is CancellationException) throw e
                    Log.w(TAG, "Failed deleting cover file at $path", e)
                }
            }
        }

        val remainingBooks = _books.value.filterNot { it.id == bookId }
        _books.value = remainingBooks
        localStorage?.removeBookProgressHot(bookId)
        localStorage?.removeBookVoiceHot(bookId)

        if (_selectedBookIdForDetail.value == bookId) {
            val nextBook = remainingBooks.firstOrNull()
            if (nextBook != null) {
                _selectedBookIdForDetail.value = nextBook.id
                localStorage?.saveLastSelectedBookId(nextBook.id)
                if (_playbackState.value?.bookId == bookId) {
                    selectBookForPlayback(nextBook.id)
                }
            } else {
                _selectedBookIdForDetail.value = ""
                localStorage?.saveLastSelectedBookId("")
                _playbackState.value = null
            }
        } else if (_playbackState.value?.bookId == bookId) {
            val nextBook = remainingBooks.firstOrNull()
            if (nextBook != null) {
                selectBookForPlayback(nextBook.id)
            } else {
                _playbackState.value = null
            }
        }

        refreshStats(remainingBooks.size)
        persistBooksAsync()
    }

    override fun recordReadingTime(seconds: Long) {
        if (seconds <= 0) return
        localStorage?.recordReadingSession(seconds)
        refreshStats(_books.value.size)
    }

    private fun refreshStats(booksCount: Int) {
        val storage = localStorage ?: return
        val (streak, timeLabel, totalBooks) = storage.getReadingStats(booksCount)
        _appSettings.update {
            it.copy(
                streakDays = streak,
                totalListeningTimeLabel = timeLabel,
                totalBooksRead = totalBooks
            )
        }
    }

    private fun calculateOverallBookProgress(
        currentChapterNumber: Int,
        totalChapters: Int,
        currentChapterProgressPercent: Int
    ): Int {
        if (totalChapters <= 1) return currentChapterProgressPercent.coerceIn(0, 100)
        val completedChapters = (currentChapterNumber - 1).coerceAtLeast(0)
        val overall = ((completedChapters.toFloat() + (currentChapterProgressPercent.coerceIn(0, 100) / 100f)) / totalChapters.toFloat()) * 100f
        return overall.roundToInt().coerceIn(0, 100)
    }

    private fun updateBookProgress(
        bookId: String,
        progressPercent: Int,
        currentSeconds: Int,
        sentenceIndex: Int? = null
    ) {
        val clampedChapProgress = progressPercent.coerceIn(0, 100)
        val now = System.currentTimeMillis()
        var hotSnapshot: BookProgressSnapshot? = null
        _books.update { list ->
            list.map { book ->
                if (book.id == bookId) {
                    val activeChapIdx = book.chapters.indexOfFirst { it.number == book.currentChapterNumber }
                    val updatedChapters = if (activeChapIdx >= 0) {
                        val activeChap = book.chapters[activeChapIdx]
                        if (activeChap.status == ChapterStatus.PLAYING &&
                            activeChap.progressPercent == clampedChapProgress
                        ) {
                            book.chapters
                        } else {
                            ArrayList(book.chapters).apply {
                                this[activeChapIdx] = activeChap.copy(
                                    status = ChapterStatus.PLAYING,
                                    progressPercent = clampedChapProgress
                                )
                            }
                        }
                    } else {
                        book.chapters
                    }
                    val totalChaps = book.totalChaptersCount.coerceAtLeast(book.chapters.size).coerceAtLeast(1)
                    val overallProgress = calculateOverallBookProgress(
                        currentChapterNumber = book.currentChapterNumber,
                        totalChapters = totalChaps,
                        currentChapterProgressPercent = clampedChapProgress
                    )
                    val nextSentenceIdx = sentenceIndex?.coerceAtLeast(0) ?: book.currentSentenceIndex
                    hotSnapshot = BookProgressSnapshot(
                        currentChapterNumber = book.currentChapterNumber,
                        currentSentenceIndex = nextSentenceIdx,
                        currentChapterProgressPercent = clampedChapProgress,
                        progressPercent = overallProgress,
                        currentPositionSeconds = currentSeconds,
                        lastReadEpochMillis = now
                    )
                    book.copy(
                        progressPercent = overallProgress,
                        currentChapterProgressPercent = clampedChapProgress,
                        currentSentenceIndex = nextSentenceIdx,
                        currentPositionSeconds = currentSeconds,
                        lastReadEpochMillis = now,
                        chapters = updatedChapters
                    )
                } else {
                    book
                }
            }
        }
        hotSnapshot?.let { snapshot ->
            localStorage?.saveBookProgressHot(bookId, snapshot)
        }
    }

    private fun persistBooksImmediate() {
        persistJob?.cancel()
        persistJob = repoScope.launch {
            val snapshot = _books.value
            persistMutex.withLock {
                localStorage?.saveBooks(snapshot)
            }
        }
    }

    private fun persistBooksAsync() {
        persistJob?.cancel()
        persistJob = repoScope.launch {
            delay(150L)
            val snapshot = _books.value
            persistMutex.withLock {
                localStorage?.saveBooks(snapshot)
            }
        }
    }

    override fun setSleepTimer(minutes: Int) {
        sleepTimerCoordinator.setSleepTimer(minutes, _playbackState.value?.isPlaying == true)
    }

    private fun handleSleepTimerExpired() {
        _playbackState.update { it?.copy(isPlaying = false) }
        sentenceDelayJob?.cancel()
        stopPlaybackTicker()
        ttsController?.stop()
        sherpaController?.stop()
        sherpaController?.releaseModel()
        _previewingAmbientTrackId.value = null
        backgroundMusicController?.release()
    }

    private fun startPlaybackTicker() {
        playbackTickerJob?.cancel()
        playbackTickerJob = repoScope.launch {
            while (isActive) {
                val state = _playbackState.value ?: break
                if (!state.isPlaying) break

                val speed = state.playbackSpeed.coerceIn(0.5f, 2.5f)
                val delayInterval = (1000f / speed).toLong().coerceIn(200L, 2000L)
                delay(delayInterval)

                val cacheSnap = _chapterAudioCacheState.value
                if (cacheSnap.isVieNeuActive && cacheSnap.isBuffering) {
                    continue
                }

                _playbackState.update { cur ->
                    if (cur == null || !cur.isPlaying) return@update cur
                    val nextSec = (cur.currentSeconds + 1).coerceAtMost(cur.totalSeconds)
                    val progress = ((nextSec.toFloat() / cur.totalSeconds.coerceAtLeast(1)) * 100f)
                        .roundToInt()
                        .coerceIn(0, 100)
                    cur.copy(
                        currentSeconds = nextSec,
                        currentTime = formatSeconds(nextSec),
                        progressPercent = progress
                    )
                }
            }
        }
    }

    private fun stopPlaybackTicker() {
        playbackTickerJob?.cancel()
        playbackTickerJob = null
    }

    override fun playVoicePreview(
        sampleQuote: String,
        voiceName: String,
        speed: Float,
        pitch: Int,
        voiceId: String?
    ) {
        sentenceDelayJob?.cancel()
        wordPacingJob?.cancel()
        wordPacingJob = null
        _playbackState.update { it?.copy(isPlaying = false, activeWordStart = -1, activeWordEnd = -1) }
        stopPlaybackTicker()
        sleepTimerCoordinator.stopReadingTimeTracker()
        ttsController?.stop()
        sherpaController?.stop()
        _previewingVoiceId.value = voiceId

        val targetItem = if (voiceId != null) {
            _voiceItems.value.find { it.id == voiceId }
        } else {
            _voiceItems.value.find { it.name == voiceName }
        }
        val pitchMultiplier = 1.0f + (pitch * 0.05f).coerceIn(-0.4f, 0.4f)

        if (targetItem != null && targetItem.isAiVoice && aiVoiceModelManager?.isModelInstalled(targetItem.id) == true) {
            sherpaController?.speakSentence(
                sentenceIndex = -1,
                rawText = sampleQuote,
                voiceId = targetItem.id,
                speed = speed,
                pitch = pitchMultiplier
            )
        } else {
            ttsController?.setVoiceByName(voiceName)
            ttsController?.speakSentence(
                sentenceIndex = -1,
                text = sampleQuote,
                speed = speed,
                pitch = pitchMultiplier
            )
        }
    }

    override fun stopVoicePreview() {
        _previewingVoiceId.value = null
        ttsController?.stop()
        sherpaController?.stop()
        restoreActiveBookVoice()
    }

    private fun restoreActiveBookVoice() {
        val activeBookVoice = _playbackState.value?.voiceName
            ?: _voiceItems.value.firstOrNull { it.isDefault }?.name
            ?: "Giọng hệ thống 1"
        val voiceItem = _voiceItems.value.find { it.name == activeBookVoice }
        if (voiceItem == null || !voiceItem.isAiVoice) {
            sherpaController?.releaseModel()
            ttsController?.setVoiceByName(activeBookVoice)
        } else if (sherpaController?.currentLoadedVoiceId != null &&
            sherpaController?.currentLoadedVoiceId != voiceItem.id
        ) {
            sherpaController?.releaseModel()
        }
    }

    override fun releaseAiVoiceEngine() {
        sherpaController?.releaseModel()
        _previewingAmbientTrackId.value = null
        backgroundMusicController?.release()
    }

    override fun setAmbientMusicEnabled(enabled: Boolean) {
        var savedAmbient: AmbientMusicSettings? = null
        _ambientMusicSettings.update { current ->
            val next = current.copy(isEnabledWhenReading = enabled)
            savedAmbient = next
            next
        }
        savedAmbient?.let { localStorage?.saveAmbientMusicSettings(it) }
        syncBackgroundMusicPlayback()
    }

    private var ambientVolumePersistJob: Job? = null

    override fun setAmbientMusicVolume(volumePercent: Int) {
        val clamped = volumePercent.coerceIn(0, 100)
        _ambientMusicSettings.update { current ->
            current.copy(volumePercent = clamped)
        }
        backgroundMusicController?.updateVolume(clamped)

        // Debounce writing volume changes to persistent storage to avoid high-frequency disk I/O while dragging slider
        ambientVolumePersistJob?.cancel()
        ambientVolumePersistJob = repoScope.launch {
            delay(300L)
            localStorage?.saveAmbientMusicSettings(_ambientMusicSettings.value)
        }
    }

    override fun setAmbientMusicDucked(ducked: Boolean) {
        backgroundMusicController?.setDucked(ducked)
    }

    override fun selectAmbientTrack(trackId: String) {
        val exists = _ambientTracks.value.any { it.id == trackId }
        if (!exists) return
        if (_ambientMusicSettings.value.selectedTrackId == trackId) {
            // Already selected, avoid redundant persistence
            return
        }
        var savedAmbient: AmbientMusicSettings? = null
        _ambientMusicSettings.update { current ->
            val next = current.copy(selectedTrackId = trackId)
            savedAmbient = next
            next
        }
        savedAmbient?.let { localStorage?.saveAmbientMusicSettings(it) }
        if (_previewingAmbientTrackId.value != null && _previewingAmbientTrackId.value != trackId) {
            _previewingAmbientTrackId.value = null
        }
        syncBackgroundMusicPlayback()
    }

    override fun togglePreviewAmbientTrack(trackId: String) {
        val currentPreview = _previewingAmbientTrackId.value
        if (currentPreview == trackId) {
            _previewingAmbientTrackId.value = null
            syncBackgroundMusicPlayback()
        } else {
            _previewingAmbientTrackId.value = trackId
            syncBackgroundMusicPlayback()
        }
    }

    override fun stopAmbientPreview() {
        if (_previewingAmbientTrackId.value != null) {
            _previewingAmbientTrackId.value = null
            syncBackgroundMusicPlayback()
        }
    }

    override suspend fun importAmbientTrackFromUri(context: Context, uri: Uri): Result<AmbientTrack> {
        val bgCtrl = backgroundMusicController ?: BackgroundMusicController(context.applicationContext).also {
            backgroundMusicController = it
        }
        val result = bgCtrl.importCustomTrack(uri)
        result.onSuccess { newTrack ->
            var savedCustoms: List<AmbientTrack>? = null
            _ambientTracks.update { list ->
                val builtIns = list.filter { it.isBuiltIn }
                val customs = listOf(newTrack) + list.filterNot { it.isBuiltIn }
                savedCustoms = customs
                builtIns + customs
            }
            savedCustoms?.let { localStorage?.saveCustomAmbientTracks(it) }
            selectAmbientTrack(newTrack.id)
        }
        return result
    }

    override fun deleteAmbientTrack(trackId: String) {
        val target = _ambientTracks.value.find { it.id == trackId } ?: return
        if (target.isBuiltIn) return
        if (_previewingAmbientTrackId.value == trackId) {
            _previewingAmbientTrackId.value = null
        }
        backgroundMusicController?.deleteCustomTrackFile(target)
        var savedCustoms: List<AmbientTrack>? = null
        _ambientTracks.update { list ->
            val updated = list.filterNot { it.id == trackId }
            savedCustoms = updated.filterNot { it.isBuiltIn }
            updated
        }
        savedCustoms?.let { localStorage?.saveCustomAmbientTracks(it) }
        if (_ambientMusicSettings.value.selectedTrackId == trackId) {
            val fallbackId = _ambientTracks.value.firstOrNull()?.id ?: "builtin_piano"
            var savedAmbient: AmbientMusicSettings? = null
            _ambientMusicSettings.update { current ->
                val next = current.copy(selectedTrackId = fallbackId)
                savedAmbient = next
                next
            }
            savedAmbient?.let { localStorage?.saveAmbientMusicSettings(it) }
        }
        syncBackgroundMusicPlayback()
    }

    private fun syncBackgroundMusicPlayback() {
        val bgCtrl = backgroundMusicController ?: return
        val settings = _ambientMusicSettings.value
        val previewId = _previewingAmbientTrackId.value
        val isBookPlaying = _playbackState.value?.isPlaying == true

        if (previewId != null) {
            val previewTrack = _ambientTracks.value.find { it.id == previewId }
            bgCtrl.syncPlaybackState(
                shouldPlay = previewTrack != null,
                track = previewTrack,
                volumePercent = settings.volumePercent
            )
            return
        }

        val activeTrack = _ambientTracks.value.find { it.id == settings.selectedTrackId }
            ?: _ambientTracks.value.firstOrNull()
        val shouldPlayWithBook = isBookPlaying && settings.isEnabledWhenReading && activeTrack != null
        bgCtrl.syncPlaybackState(
            shouldPlay = shouldPlayWithBook,
            track = activeTrack,
            volumePercent = settings.volumePercent
        )
    }

    private fun formatSeconds(totalSec: Int): String {
        val mins = totalSec / 60
        val secs = totalSec % 60
        return "%02d:%02d".format(mins, secs)
    }

    override fun updateBackupAccountEmail(email: String) {
        val trimmed = email.trim()
        updateAndPersistAppSettings { current ->
            current.copy(backupAccountEmail = trimmed)
        }
    }

    private fun buildBooksSnapshotForBackup(): List<Book> {
        val currentPb = _playbackState.value
        val booksSnapshot = _books.value
        if (currentPb == null || currentPb.bookId.isBlank()) {
            return booksSnapshot
        }
        return booksSnapshot.map { book ->
            if (book.id == currentPb.bookId) {
                val chapProgress = currentPb.progressPercent.coerceIn(0, 100)
                val totalChaps = book.totalChaptersCount.coerceAtLeast(book.chapters.size).coerceAtLeast(1)
                val overallProgress = calculateOverallBookProgress(
                    currentChapterNumber = book.currentChapterNumber,
                    totalChapters = totalChaps,
                    currentChapterProgressPercent = chapProgress
                )
                book.copy(
                    currentSentenceIndex = currentPb.activeSentenceIndex.coerceAtLeast(0),
                    currentChapterProgressPercent = chapProgress,
                    currentPositionSeconds = currentPb.currentSeconds.coerceAtLeast(0),
                    progressPercent = overallProgress
                )
            } else {
                book
            }
        }
    }

    override fun exportBackupJson(): String {
        val now = System.currentTimeMillis()
        val settings = _appSettings.value
        val coordinator = cloudSyncCoordinator
        val resolvedDefaultVoiceId = _voiceItems.value
            .firstOrNull { it.isDefault || it.installStatus == VoiceInstallStatus.ACTIVE_DEFAULT }
            ?.id
            ?: localStorage?.loadDefaultVoiceId().orEmpty()
        val json = if (coordinator != null) {
            coordinator.buildBackupJson(
                settings = settings,
                readingStats = localStorage?.loadReadingStatsSnapshot(),
                voiceTuning = _voiceTuningSettings.value,
                defaultVoiceId = resolvedDefaultVoiceId,
                pronunciationRules = _pronunciationRules.value,
                ambientSettings = _ambientMusicSettings.value,
                books = buildBooksSnapshotForBackup(),
                backupTimestamp = now
            )
        } else {
            "{}"
        }

        val updatedSettings = settings.copy(lastBackupTimestamp = now)
        _appSettings.value = updatedSettings
        localStorage?.saveAppSettings(updatedSettings)
        return json
    }

    override fun restoreBackupFromJson(jsonString: String): Result<String> {
        val coordinator = cloudSyncCoordinator
            ?: return Result.failure(IllegalStateException("Dịch vụ đồng bộ chưa sẵn sàng"))
        val snapshotBooks = _books.value
        val snapshotBookIds = snapshotBooks.map { it.id }.toSet()
        return coordinator.restoreFromLocalJson(
            jsonString = jsonString,
            currentSettings = _appSettings.value,
            currentBooks = snapshotBooks
        ).map { payload ->
            applyRestoredPayloadState(payload, snapshotBookIds)
            persistBooksAsync()
            buildRestoreSuccessMessage(payload)
        }
    }

    private fun applyRestoredPayloadState(
        payload: RestoredBackupData,
        preRestoreBookIds: Set<String> = emptySet()
    ): List<Book> {
        _appSettings.value = payload.updatedSettings
        localStorage?.saveAppSettings(payload.updatedSettings)

        appContext?.let { ctx ->
            ReadingReminderScheduler.scheduleReminder(
                context = ctx,
                enabled = payload.updatedSettings.reminderEnabled,
                hour = payload.updatedSettings.reminderHour,
                minute = payload.updatedSettings.reminderMinute,
                days = payload.updatedSettings.reminderDays
            )
        }

        payload.readingStats?.let { stats ->
            localStorage?.saveReadingStatsSnapshot(stats)
        }

        payload.voiceTuning?.let { tuning ->
            _voiceTuningSettings.value = tuning
            localStorage?.saveVoiceTuningSettings(tuning)
        }

        payload.pronunciationRules?.let { rules ->
            _pronunciationRules.value = rules
            localStorage?.savePronunciationRules(rules)
            ttsController?.setPronunciationRules(rules)
        }

        payload.ambientSettings?.let { ambient ->
            _ambientMusicSettings.value = ambient
            localStorage?.saveAmbientMusicSettings(ambient)
            syncBackgroundMusicPlayback()
        }

        val restoredById = payload.updatedBooks.associateBy { it.id }
        var mergedBooks: List<Book> = payload.updatedBooks
        localStorage?.clearAllBookProgressHot()
        _books.update { latestBooks ->
            val addedDuringRestore = if (preRestoreBookIds.isEmpty()) {
                emptyList()
            } else {
                latestBooks.filter { it.id !in preRestoreBookIds && it.id !in restoredById }
            }
            (addedDuringRestore + payload.updatedBooks).also { mergedBooks = it }
        }

        payload.defaultVoiceId?.takeIf { it.isNotBlank() }?.let { defVoiceId ->
            localStorage?.saveDefaultVoiceId(defVoiceId)
            if (_voiceItems.value.any { it.id == defVoiceId }) {
                setDefaultVoice(defVoiceId)
            }
        }

        refreshStats(mergedBooks.size)
        _appSettings.update { cur ->
            cur.copy(dictionaryWordCount = _pronunciationRules.value.size)
        }

        val currentPlayback = _playbackState.value
        if (currentPlayback == null && mergedBooks.isNotEmpty()) {
            val target = mergedBooks.maxByOrNull { it.lastReadEpochMillis }
                ?: mergedBooks.first()
            _selectedBookIdForDetail.value = target.id
            localStorage?.saveLastSelectedBookId(target.id)
            selectBookForPlayback(target.id)
        } else if (currentPlayback != null && !currentPlayback.isPlaying) {
            val matched = mergedBooks.find { it.id == currentPlayback.bookId }
            if (matched != null) {
                selectChapterForPlaybackInternal(matched.id, matched.currentChapterNumber)
            }
        }
        return mergedBooks
    }

    private suspend fun applyRestoredPayload(
        payload: RestoredBackupData,
        preRestoreBookIds: Set<String> = emptySet()
    ) {
        val mergedBooks = applyRestoredPayloadState(payload, preRestoreBookIds)
        persistMutex.withLock {
            localStorage?.saveBooks(mergedBooks)
        }
    }

    private fun buildRestoreSuccessMessage(payload: RestoredBackupData): String {
        val base = buildString {
            append("Khôi phục thành công! Đã đồng bộ ")
            append("${payload.restoredBooksCount} sách")
            if (payload.downloadedBooksCount > 0) {
                append(" (tải mới ${payload.downloadedBooksCount} sách)")
            }
            append(", ${payload.restoredRulesCount} từ điển và toàn bộ cài đặt.")
            if (payload.missingBookFilesCount > 0) {
                append(" (${payload.missingBookFilesCount} sách từ bản sao lưu cũ chưa có tệp đính kèm).")
            }
        }
        return base
    }

    override fun getGoogleDriveSyncManager(): GoogleDriveSyncManager? = googleDriveSyncManager

    override suspend fun checkForNewerCloudBackup() = withContext(Dispatchers.IO) {
        val driveMgr = googleDriveSyncManager ?: return@withContext
        val storage = localStorage ?: return@withContext
        if (driveMgr.getSignedInAccount() == null) {
            Log.d(TAG, "Cloud backup check skipped: not signed in to Google Drive")
            _newCloudBackupSuggestion.value = null
            return@withContext
        }
        val result = try {
            driveMgr.fetchLatestBackupModifiedTimeMillis()
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            Log.d(TAG, "Silent cloud backup check failed: ${e.message}")
            return@withContext
        }
        val remoteMillis = result.getOrElse { err ->
            Log.d(TAG, "Silent cloud backup check returned failure: ${err.message}")
            return@withContext
        }
        if (remoteMillis == null) {
            Log.d(TAG, "Cloud backup check: no remote backup found on Drive")
            _newCloudBackupSuggestion.value = null
            return@withContext
        }
        val localMillis = _appSettings.value.lastBackupTimestamp
        val dismissedMillis = storage.loadDismissedRemoteBackupTimestamp()
        val shouldSuggest = WordwaveLocalStorage.shouldSuggestRemoteBackup(
            remoteTimestampMillis = remoteMillis,
            localLastBackupMillis = localMillis,
            dismissedRemoteTimestampMillis = dismissedMillis
        )
        Log.d(
            TAG,
            "Cloud backup check: remote=$remoteMillis local=$localMillis dismissed=$dismissedMillis shouldSuggest=$shouldSuggest"
        )
        if (shouldSuggest) {
            val zone = java.time.ZoneId.systemDefault()
            val remoteDateTime = java.time.Instant.ofEpochMilli(remoteMillis).atZone(zone)
            val today = java.time.LocalDate.now(zone)
            val pattern = if (remoteDateTime.toLocalDate() == today) "HH:mm" else "HH:mm dd/MM"
            val formattedLabel = remoteDateTime.format(java.time.format.DateTimeFormatter.ofPattern(pattern))
            _newCloudBackupSuggestion.value = CloudBackupSuggestion(
                remoteTimestampMillis = remoteMillis,
                formattedTimeLabel = formattedLabel
            )
        } else {
            _newCloudBackupSuggestion.value = null
        }
    }

    override fun dismissCloudBackupSuggestion() {
        val suggestion = _newCloudBackupSuggestion.value ?: return
        localStorage?.saveDismissedRemoteBackupTimestamp(suggestion.remoteTimestampMillis)
        _newCloudBackupSuggestion.value = null
    }

    override suspend fun syncBackupToGoogleDrive(onProgress: (String) -> Unit): Result<String> {
        val coordinator = cloudSyncCoordinator
            ?: return Result.failure(IllegalStateException("Dịch vụ Google Drive chưa sẵn sàng"))

        val resolvedDefaultVoiceId = _voiceItems.value
            .firstOrNull { it.isDefault || it.installStatus == VoiceInstallStatus.ACTIVE_DEFAULT }
            ?.id
            ?: localStorage?.loadDefaultVoiceId().orEmpty()
        val result = coordinator.backupToCloud(
            settings = _appSettings.value,
            readingStats = localStorage?.loadReadingStatsSnapshot(),
            voiceTuning = _voiceTuningSettings.value,
            defaultVoiceId = resolvedDefaultVoiceId,
            pronunciationRules = _pronunciationRules.value,
            ambientSettings = _ambientMusicSettings.value,
            books = buildBooksSnapshotForBackup(),
            onProgress = onProgress
        )

        return result.map { outcome ->
            updateAndPersistAppSettings { cur ->
                cur.copy(
                    lastBackupTimestamp = outcome.timestamp,
                    backupAccountEmail = outcome.accountEmail.ifBlank { cur.backupAccountEmail }
                )
            }
            _newCloudBackupSuggestion.value = null
            val timeStr = "%02d:%02d".format(
                java.time.LocalTime.now().hour,
                java.time.LocalTime.now().minute
            )
            buildString {
                append("Đã sao lưu ${outcome.totalBooks} sách lên Google Drive lúc $timeStr")
                if (outcome.uploadedBookFiles > 0) {
                    append(" (đã tải lên ${outcome.uploadedBookFiles} tệp sách)")
                }
                if (outcome.skippedLargeBooks > 0) {
                    append(". ${outcome.skippedLargeBooks} tệp >80MB chỉ lưu tiến độ.")
                }
            }
        }
    }

    override suspend fun restoreBackupFromGoogleDrive(onProgress: (String) -> Unit): Result<String> {
        val coordinator = cloudSyncCoordinator
            ?: return Result.failure(IllegalStateException("Dịch vụ Google Drive chưa sẵn sàng"))

        val snapshotBooks = _books.value
        val snapshotBookIds = snapshotBooks.map { it.id }.toSet()
        val restoreResult = coordinator.restoreFromCloud(
            currentSettings = _appSettings.value,
            currentBooks = snapshotBooks,
            onProgress = onProgress
        )
        return restoreResult.fold(
            onSuccess = { payload ->
                applyRestoredPayload(payload, snapshotBookIds)
                updateAndPersistAppSettings { cur ->
                    cur.copy(lastBackupTimestamp = maxOf(cur.lastBackupTimestamp, System.currentTimeMillis()))
                }
                _newCloudBackupSuggestion.value = null
                Result.success(buildRestoreSuccessMessage(payload))
            },
            onFailure = { err ->
                Result.failure(err)
            }
        )
    }
}
