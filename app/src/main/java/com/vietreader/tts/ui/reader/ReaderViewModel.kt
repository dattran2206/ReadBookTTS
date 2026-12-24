package com.vietreader.tts.ui.reader

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.launch
import com.vietreader.tts.data.repository.BookRepositoryImpl
import com.vietreader.tts.domain.model.AppSettings
import com.vietreader.tts.domain.model.Book
import com.vietreader.tts.domain.model.ChapterAudioCacheState
import com.vietreader.tts.domain.model.HighlightLevel
import com.vietreader.tts.domain.model.PlaybackState
import com.vietreader.tts.domain.model.ReaderMode
import com.vietreader.tts.domain.model.ReadingThemeMode
import com.vietreader.tts.domain.model.VoiceCatalog
import com.vietreader.tts.domain.model.VoiceInstallStatus
import com.vietreader.tts.domain.model.VoiceItem
import com.vietreader.tts.domain.repository.BookRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update

class ReaderViewModel(
    private val repository: BookRepository = BookRepositoryImpl.instance
) : ViewModel() {

    private data class ReaderViewControls(
        val isControlsCollapsed: Boolean = false,
        val isOverflowMenuExpanded: Boolean = false,
        val isAppearanceSheetVisible: Boolean = false,
        val isTocSheetVisible: Boolean = false,
        val isSleepTimerSheetVisible: Boolean = false,
        val isVoiceSheetVisible: Boolean = false
    )

    private val viewControls = MutableStateFlow(ReaderViewControls())

    private val activeBookIdFlow = repository.playbackState
        .map { it?.bookId }
        .distinctUntilChanged()

    private val currentBookFlow = combine(
        repository.books,
        activeBookIdFlow
    ) { books, bookId ->
        if (bookId.isNullOrBlank()) null else books.find { it.id == bookId }
    }.distinctUntilChanged()

    private val readyVoicesFlow = repository.voiceItems
        .map { voiceItems ->
            val readyItems = voiceItems
                .filter {
                    it.isSelectablePrimaryVoice && (
                        it.installStatus == VoiceInstallStatus.ACTIVE_DEFAULT ||
                            it.installStatus == VoiceInstallStatus.DOWNLOADED
                        )
                }
                .ifEmpty { VoiceCatalog.defaultSystemVoiceItems }
            val names = readyItems
                .map { it.name }
                .ifEmpty { VoiceCatalog.defaultAvailableVoiceNames }
            readyItems to names
        }

    val uiState: StateFlow<ReaderUiState> = combine(
        currentBookFlow,
        repository.playbackState,
        repository.appSettings,
        repository.sleepTimerMinutes,
        repository.sleepTimerRemainingSeconds,
        repository.readerMode,
        readyVoicesFlow,
        viewControls,
        repository.chapterAudioCacheState
    ) { flows ->
        val currentBook = flows[0] as Book?
        val playbackState = flows[1] as PlaybackState?
        val appSettings = flows[2] as AppSettings
        val sleepTimerMinutes = flows[3] as Int
        val sleepTimerRemainingSeconds = flows[4] as Int
        val readerMode = flows[5] as ReaderMode
        @Suppress("UNCHECKED_CAST")
        val voicesPair = flows[6] as Pair<List<VoiceItem>, List<String>>
        val controls = flows[7] as ReaderViewControls
        val chapterAudioCacheState = flows[8] as ChapterAudioCacheState

        val activePlayback = playbackState ?: PlaybackState.EMPTY
        val sentences = currentBook?.sentences.orEmpty()
        val (readyVoiceItems, availableVoices) = voicesPair

        ReaderUiState(
            playbackState = activePlayback,
            sentences = sentences,
            availableVoices = availableVoices,
            availableVoiceItems = readyVoiceItems,
            readerMode = readerMode,
            isControlsCollapsed = controls.isControlsCollapsed,
            isOverflowMenuExpanded = controls.isOverflowMenuExpanded,
            sleepTimerMinutes = sleepTimerMinutes,
            sleepTimerRemainingSeconds = sleepTimerRemainingSeconds,
            isAutoScrollEnabled = appSettings.autoScrollEnabled,
            isKeepScreenOn = appSettings.keepScreenOn,
            stopAtEndOfChapter = appSettings.stopAtEndOfChapter,
            highlightLevel = appSettings.highlightLevel,
            readingThemeMode = appSettings.themeMode,
            fontSizePx = appSettings.fontSizePx,
            drivingFontSizeSp = appSettings.drivingFontSizeSp,
            currentChapterNumber = currentBook?.currentChapterNumber ?: 1,
            totalChaptersCount = currentBook?.totalChaptersCount ?: (currentBook?.chapters?.size ?: 1),
            chapters = currentBook?.chapters.orEmpty(),
            isAppearanceSheetVisible = controls.isAppearanceSheetVisible,
            isTocSheetVisible = controls.isTocSheetVisible,
            isSleepTimerSheetVisible = controls.isSleepTimerSheetVisible,
            isVoiceSheetVisible = controls.isVoiceSheetVisible,
            chapterAudioCacheState = chapterAudioCacheState
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = run {
            val activePlayback = repository.playbackState.value ?: PlaybackState.EMPTY
            val currentBook = repository.books.value.find { it.id == activePlayback.bookId }
            val sentences = currentBook?.sentences.orEmpty()
            val settings = repository.appSettings.value
            ReaderUiState(
                playbackState = activePlayback,
                sentences = sentences,
                availableVoices = VoiceCatalog.defaultAvailableVoiceNames,
                readerMode = repository.readerMode.value,
                sleepTimerMinutes = repository.sleepTimerMinutes.value,
                sleepTimerRemainingSeconds = repository.sleepTimerRemainingSeconds.value,
                isAutoScrollEnabled = settings.autoScrollEnabled,
                isKeepScreenOn = settings.keepScreenOn,
                stopAtEndOfChapter = settings.stopAtEndOfChapter,
                highlightLevel = settings.highlightLevel,
                readingThemeMode = settings.themeMode,
                fontSizePx = settings.fontSizePx,
                drivingFontSizeSp = settings.drivingFontSizeSp,
                currentChapterNumber = currentBook?.currentChapterNumber ?: 1,
                totalChaptersCount = currentBook?.totalChaptersCount ?: (currentBook?.chapters?.size ?: 1),
                chapters = currentBook?.chapters.orEmpty()
            )
        }
    )

    fun onPreviousChapterClick() {
        val currentBookId = uiState.value.playbackState.bookId
        val prevChap = (uiState.value.currentChapterNumber - 1).coerceAtLeast(1)
        if (prevChap != uiState.value.currentChapterNumber) {
            repository.selectChapterForPlayback(currentBookId, prevChap)
        }
    }

    fun onNextChapterClick() {
        val currentBookId = uiState.value.playbackState.bookId
        val nextChap = (uiState.value.currentChapterNumber + 1).coerceAtMost(uiState.value.totalChaptersCount)
        if (nextChap != uiState.value.currentChapterNumber) {
            repository.selectChapterForPlayback(currentBookId, nextChap)
        }
    }

    fun onSelectBook(bookId: String) {
        val currentPlayback = repository.playbackState.value
        // Only trigger initial book selection if entering Reader for a different book
        if (currentPlayback?.bookId != bookId) {
            repository.selectBookForPlayback(bookId)
        }
    }

    fun onModeChange(mode: ReaderMode) {
        repository.setReaderMode(mode)
    }

    fun onTogglePlayPause() {
        repository.togglePlayPause()
    }

    fun onSentenceClick(index: Int) {
        repository.selectSentence(index)
    }

    fun onPrevSentenceClick() {
        repository.skipToPreviousChapter()
    }

    fun onNextSentenceClick() {
        repository.skipToNextChapter()
    }

    fun onRewind15Click() {
        repository.seekByDeltaSeconds(-15)
    }

    fun onForward15Click() {
        repository.seekByDeltaSeconds(15)
    }

    fun onSeekToSeconds(seconds: Int) {
        repository.seekToSeconds(seconds)
    }

    fun onCycleSpeedClick() {
        repository.cyclePlaybackSpeed()
    }

    fun onSelectVoice(voiceName: String) {
        repository.selectVoice(voiceName)
        viewControls.update { it.copy(isVoiceSheetVisible = false) }
    }

    fun onOpenVoiceSheet() {
        viewControls.update { it.copy(isVoiceSheetVisible = true) }
    }

    fun onDismissVoiceSheet() {
        viewControls.update { it.copy(isVoiceSheetVisible = false) }
    }

    fun onToggleBookmark() {
        repository.toggleBookmark()
    }

    fun onToggleControlsCollapsed() {
        viewControls.update { it.copy(isControlsCollapsed = !it.isControlsCollapsed) }
    }

    fun onToggleOverflowMenu() {
        viewControls.update { it.copy(isOverflowMenuExpanded = !it.isOverflowMenuExpanded) }
    }

    fun onDismissOverflowMenu() {
        viewControls.update { it.copy(isOverflowMenuExpanded = false) }
    }

    fun onOpenSleepTimerSheet() {
        viewControls.update { it.copy(isSleepTimerSheetVisible = true, isOverflowMenuExpanded = false) }
    }

    fun onDismissSleepTimerSheet() {
        viewControls.update { it.copy(isSleepTimerSheetVisible = false) }
    }

    fun onSelectSleepTimerMinutes(minutes: Int) {
        repository.setSleepTimer(minutes)
        viewControls.update { it.copy(isSleepTimerSheetVisible = false) }
    }

    fun onToggleStopAtEndOfChapter(stop: Boolean) {
        val currentSettings = repository.appSettings.value
        repository.updateAudioPlaybackSettings(
            autoScrollEnabled = currentSettings.autoScrollEnabled,
            stopAtEndOfChapter = stop
        )
    }

    fun onToggleAutoScroll() {
        val currentSettings = repository.appSettings.value
        repository.updateAudioPlaybackSettings(
            autoScrollEnabled = !currentSettings.autoScrollEnabled,
            stopAtEndOfChapter = currentSettings.stopAtEndOfChapter
        )
    }

    fun onToggleKeepScreenOn() {
        val current = repository.appSettings.value.keepScreenOn
        repository.setKeepScreenOn(!current)
    }

    fun onHighlightLevelChange(level: HighlightLevel) {
        repository.updateHighlightLevel(level)
    }

    fun onOpenAppearanceSheet() {
        viewControls.update { it.copy(isAppearanceSheetVisible = true, isOverflowMenuExpanded = false) }
    }

    fun onDismissAppearanceSheet() {
        viewControls.update { it.copy(isAppearanceSheetVisible = false) }
    }

    fun onOpenTocSheet() {
        viewControls.update { it.copy(isTocSheetVisible = true, isOverflowMenuExpanded = false) }
    }

    fun onDismissTocSheet() {
        viewControls.update { it.copy(isTocSheetVisible = false) }
    }

    fun onSelectChapter(chapterNumber: Int) {
        val currentBookId = uiState.value.playbackState.bookId
        repository.selectChapterForPlayback(currentBookId, chapterNumber)
        viewControls.update { it.copy(isTocSheetVisible = false) }
    }

    fun onUpdateAppearance(themeMode: ReadingThemeMode, fontSizePx: Int) {
        repository.updateAppearanceSettings(themeMode, fontSizePx)
    }

    fun onDecreaseDrivingFontSize() {
        val current = repository.appSettings.value.drivingFontSizeSp
        repository.updateDrivingFontSize((current - 4).coerceAtLeast(24))
    }

    fun onIncreaseDrivingFontSize() {
        val current = repository.appSettings.value.drivingFontSizeSp
        repository.updateDrivingFontSize((current + 4).coerceAtMost(52))
    }

    fun onStartChapterPreRender() {
        repository.startChapterPreRender()
    }

    fun onStartBatchChapterPreRender(chapterCount: Int = 3) {
        repository.startBatchChapterPreRender(chapterCount)
    }

    fun onCancelChapterPreRender() {
        repository.cancelChapterPreRender()
    }

    fun buildExportAudioFileName(chapterNumber: Int? = null): String {
        val state = uiState.value
        val chapNum = chapterNumber ?: state.currentChapterNumber
        val rawTitle = state.playbackState.title.ifBlank { "Wordwave" }
        val safeTitle = rawTitle
            .replace(Regex("[\\\\/:*?\"<>|\\s]+"), "_")
            .trim('_')
            .take(40)
            .ifBlank { "Wordwave" }
        return "${safeTitle}_Chuong_${chapNum}.wav"
    }

    fun exportChapterAudioToUri(
        context: Context,
        uri: Uri,
        chapterNumber: Int? = null,
        onResult: (Result<String>) -> Unit
    ) {
        viewModelScope.launch {
            val result = repository.exportCurrentChapterAudioToUri(
                context = context.applicationContext,
                uri = uri,
                chapterNumber = chapterNumber
            )
            onResult(result)
        }
    }
}
