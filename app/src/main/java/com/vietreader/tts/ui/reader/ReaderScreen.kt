package com.vietreader.tts.ui.reader

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.res.Configuration
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Switch
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.MenuBook
import androidx.compose.material.icons.filled.Forward10
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material.icons.outlined.AutoStories
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DirectionsCar
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.MoreHoriz
import androidx.compose.material.icons.outlined.RecordVoiceOver
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.SkipNext
import androidx.compose.material.icons.outlined.SkipPrevious
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material.icons.outlined.Timer
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.WbSunny
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.launch
import com.vietreader.tts.domain.model.ChapterAudioCacheState
import com.vietreader.tts.domain.model.HighlightLevel
import com.vietreader.tts.domain.model.PlaybackState
import com.vietreader.tts.domain.model.ReaderMode
import com.vietreader.tts.domain.model.ReadingThemeMode
import com.vietreader.tts.domain.model.TranscriptSentence
import com.vietreader.tts.ui.components.ExpandedAudioControllerBar
import com.vietreader.tts.ui.components.ReaderTopBar
import com.vietreader.tts.ui.components.VoicePickerSheetContent
import com.vietreader.tts.ui.components.SleepTimerSheetContent
import com.vietreader.tts.ui.theme.HeadlineSerifFamily
import com.vietreader.tts.ui.theme.HighlightBg
import com.vietreader.tts.ui.theme.HighlightBorder
import com.vietreader.tts.ui.theme.OnPrimary
import com.vietreader.tts.ui.theme.OnPrimaryContainer
import com.vietreader.tts.ui.theme.OnSurface
import com.vietreader.tts.ui.theme.OnSurfaceVariant
import com.vietreader.tts.ui.theme.OutlineVariant
import com.vietreader.tts.ui.theme.Primary
import com.vietreader.tts.ui.theme.PrimaryContainer
import com.vietreader.tts.ui.theme.PrimaryFixed
import com.vietreader.tts.ui.theme.ReadingInk
import com.vietreader.tts.ui.theme.SurfaceContainer
import com.vietreader.tts.ui.theme.SurfaceContainerHigh
import com.vietreader.tts.ui.theme.SurfaceContainerLow
import com.vietreader.tts.ui.theme.SurfaceContainerLowest
import com.vietreader.tts.ui.theme.VietReaderTheme

/**
 * Stateful Route for the Synchronized Reader & Audio Player Screen (`02-dang-nghe-doc-dong-bo.html`).
 */
@Composable
fun ReaderRoute(
    bookId: String? = null,
    initialMode: ReaderMode? = null,
    viewModel: ReaderViewModel = viewModel(),
    onBackClick: () -> Unit = {},
    onNavigateToVoiceManagement: () -> Unit = {},
    onNavigateToSettings: () -> Unit = {}
) {
    LaunchedEffect(bookId, initialMode) {
        if (!bookId.isNullOrBlank()) {
            viewModel.onSelectBook(bookId)
        }
        if (initialMode != null) {
            viewModel.onModeChange(initialMode)
        }
    }

    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var pendingExportChapter by remember { mutableStateOf<Int?>(null) }
    val exportWavLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("audio/wav")
    ) { uri ->
        val targetChap = pendingExportChapter
        pendingExportChapter = null
        if (uri != null) {
            viewModel.exportChapterAudioToUri(context, uri, targetChap) { result ->
                result.onSuccess { msg ->
                    Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                }.onFailure { err ->
                    Toast.makeText(context, err.message ?: "Lỗi xuất file âm thanh", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    ReaderScreen(
        uiState = uiState,
        onBackClick = onBackClick,
        onModeChange = viewModel::onModeChange,
        onSentenceClick = viewModel::onSentenceClick,
        onTogglePlayPause = viewModel::onTogglePlayPause,
        onPrevSentenceClick = viewModel::onPrevSentenceClick,
        onNextSentenceClick = viewModel::onNextSentenceClick,
        onRewind15Click = viewModel::onRewind15Click,
        onForward15Click = viewModel::onForward15Click,
        onSeekToSeconds = viewModel::onSeekToSeconds,
        onCycleSpeedClick = viewModel::onCycleSpeedClick,
        onSelectVoice = viewModel::onSelectVoice,
        onTocClick = viewModel::onOpenTocSheet,
        onOpenAppearanceSheet = viewModel::onOpenAppearanceSheet,
        onDismissTocSheet = viewModel::onDismissTocSheet,
        onDismissAppearanceSheet = viewModel::onDismissAppearanceSheet,
        onSelectChapter = viewModel::onSelectChapter,
        onUpdateTheme = { mode -> viewModel.onUpdateAppearance(mode, uiState.fontSizePx) },
        onUpdateFontSize = { sizePx -> viewModel.onUpdateAppearance(uiState.readingThemeMode, sizePx) },
        onBookmarkClick = viewModel::onToggleBookmark,
        onToggleControlsCollapsed = viewModel::onToggleControlsCollapsed,
        onToggleOverflowMenu = viewModel::onToggleOverflowMenu,
        onDismissOverflowMenu = viewModel::onDismissOverflowMenu,
        onCycleSleepTimer = viewModel::onCycleSleepTimer,
        onOpenSleepTimerSheet = viewModel::onOpenSleepTimerSheet,
        onDismissSleepTimerSheet = viewModel::onDismissSleepTimerSheet,
        onSelectSleepTimerMinutes = viewModel::onSelectSleepTimerMinutes,
        onToggleStopAtEndOfChapter = viewModel::onToggleStopAtEndOfChapter,
        onToggleAutoScroll = viewModel::onToggleAutoScroll,
        onHighlightLevelChange = viewModel::onHighlightLevelChange,
        onToggleKeepScreenOn = viewModel::onToggleKeepScreenOn,
        onNavigateToVoiceManagement = onNavigateToVoiceManagement,
        onNavigateToSettings = onNavigateToSettings,
        onPrevChapterClick = viewModel::onPreviousChapterClick,
        onNextChapterClick = viewModel::onNextChapterClick,
        onOpenVoiceSheet = viewModel::onOpenVoiceSheet,
        onDismissVoiceSheet = viewModel::onDismissVoiceSheet,
        onDecreaseDrivingFontSize = viewModel::onDecreaseDrivingFontSize,
        onIncreaseDrivingFontSize = viewModel::onIncreaseDrivingFontSize,
        onStartChapterPreRender = viewModel::onStartChapterPreRender,
        onStartBatchChapterPreRender = { viewModel.onStartBatchChapterPreRender(3) },
        onCancelChapterPreRender = viewModel::onCancelChapterPreRender,
        onExportChapterAudio = { chapterNumber ->
            pendingExportChapter = chapterNumber
            exportWavLauncher.launch(viewModel.buildExportAudioFileName(chapterNumber))
        }
    )
}

/**
 * Stateless Composable for Screen 2: "Đang nghe & Đọc đồng bộ - Văn Âm Mobile" (`02-dang-nghe-doc-dong-bo.html`).
 *
 * Uses GPU-accelerated `graphicsLayer` transitions for collapsing/expanding the bottom audio dock
 * so there is zero layout re-measurement or composition stutter.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReaderScreen(
    uiState: ReaderUiState,
    onBackClick: () -> Unit,
    onModeChange: (ReaderMode) -> Unit,
    onSentenceClick: (Int) -> Unit,
    onTogglePlayPause: () -> Unit,
    onPrevSentenceClick: () -> Unit,
    onNextSentenceClick: () -> Unit,
    onRewind15Click: () -> Unit,
    onForward15Click: () -> Unit,
    onSeekToSeconds: (Int) -> Unit,
    onCycleSpeedClick: () -> Unit,
    onSelectVoice: (String) -> Unit,
    onTocClick: () -> Unit,
    onBookmarkClick: () -> Unit,
    onToggleControlsCollapsed: () -> Unit,
    onToggleOverflowMenu: () -> Unit,
    onDismissOverflowMenu: () -> Unit,
    onCycleSleepTimer: () -> Unit,
    onToggleAutoScroll: () -> Unit,
    onHighlightLevelChange: (HighlightLevel) -> Unit,
    modifier: Modifier = Modifier,
    onToggleKeepScreenOn: () -> Unit = {},
    onOpenSleepTimerSheet: () -> Unit = {},
    onDismissSleepTimerSheet: () -> Unit = {},
    onSelectSleepTimerMinutes: (Int) -> Unit = {},
    onToggleStopAtEndOfChapter: (Boolean) -> Unit = {},
    onOpenAppearanceSheet: () -> Unit = {},
    onDismissTocSheet: () -> Unit = {},
    onDismissAppearanceSheet: () -> Unit = {},
    onSelectChapter: (Int) -> Unit = {},
    onUpdateTheme: (ReadingThemeMode) -> Unit = {},
    onUpdateFontSize: (Int) -> Unit = {},
    onNavigateToVoiceManagement: () -> Unit = {},
    onNavigateToSettings: () -> Unit = {},
    onPrevChapterClick: () -> Unit = {},
    onNextChapterClick: () -> Unit = {},
    onOpenVoiceSheet: () -> Unit = {},
    onDismissVoiceSheet: () -> Unit = {},
    onDecreaseDrivingFontSize: () -> Unit = {},
    onIncreaseDrivingFontSize: () -> Unit = {},
    onStartChapterPreRender: () -> Unit = {},
    onStartBatchChapterPreRender: () -> Unit = {},
    onCancelChapterPreRender: () -> Unit = {},
    onExportChapterAudio: (Int) -> Unit = {}
) {
    // Khởi tạo ngay vị trí câu đang đọc từ frame đầu tiên để không bị hiện đầu chương rồi mới giật nảy xuống câu
    val initialSentenceItemIndex = remember(uiState.playbackState.bookId, uiState.currentChapterNumber) {
        val activeIdx = uiState.playbackState.activeSentenceIndex
        if (activeIdx > 0) (activeIdx + 1).coerceAtLeast(0) else 0
    }
    val listState = rememberLazyListState(
        initialFirstVisibleItemIndex = initialSentenceItemIndex
    )
    val coroutineScope = rememberCoroutineScope()
    val lifecycleOwner = LocalLifecycleOwner.current
    val latestActiveSentenceIndex by rememberUpdatedState(uiState.playbackState.activeSentenceIndex)
    val latestAutoScrollEnabled by rememberUpdatedState(uiState.isAutoScrollEnabled)
    val latestReaderMode by rememberUpdatedState(uiState.readerMode)

    // Scroll tức thời tới đúng vị trí câu khi chuyển chương hoặc khi câu vừa nạp xong (0ms, không animation trôi)
    LaunchedEffect(uiState.currentChapterNumber, uiState.playbackState.bookId, uiState.sentences.size) {
        val targetSentence = latestActiveSentenceIndex
        val targetIndex = if (targetSentence > 0 && uiState.sentences.isNotEmpty()) (targetSentence + 1).coerceAtLeast(0) else 0
        listState.scrollToItem(targetIndex)
    }

    // Re-sync scroll position immediately when returning to the app from background / Lock Screen
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME &&
                latestAutoScrollEnabled &&
                latestReaderMode == ReaderMode.READ_ALONG
            ) {
                val targetIdx = (latestActiveSentenceIndex + 1).coerceAtLeast(0)
                coroutineScope.launch {
                    runCatching { listState.scrollToItem(targetIdx) }
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    val isLandscape = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE ||
        configuration.screenWidthDp > configuration.screenHeightDp
    val isLandscapeDriving = uiState.readerMode == ReaderMode.LISTEN && isLandscape

    // In Driving Mode or when Keep Screen On option is enabled, keep screen awake
    val shouldKeepScreenOn = uiState.readerMode == ReaderMode.LISTEN || uiState.isKeepScreenOn
    DisposableEffect(shouldKeepScreenOn) {
        val window = context.findActivity()?.window
        if (shouldKeepScreenOn) {
            window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        onDispose {
            window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    // 0f = Dock fully expanded, 1f = Dock fully collapsed into floating FAB
    val collapseProgress by animateFloatAsState(
        targetValue = if (uiState.isControlsCollapsed) 1f else 0f,
        animationSpec = tween(
            durationMillis = 240,
            easing = FastOutSlowInEasing
        ),
        label = "controls_collapse_progress"
    )

    // Auto-scroll to active sentence when audio is playing and auto-scroll is enabled
    LaunchedEffect(
        uiState.playbackState.activeSentenceIndex,
        uiState.isAutoScrollEnabled,
        uiState.readerMode,
        uiState.playbackState.isPlaying
    ) {
        if (uiState.playbackState.isPlaying &&
            uiState.isAutoScrollEnabled &&
            uiState.readerMode == ReaderMode.READ_ALONG &&
            !listState.isScrollInProgress
        ) {
            val targetItemIndex = (uiState.playbackState.activeSentenceIndex + 1)
                .coerceAtLeast(0)
            listState.animateScrollToItem(targetItemIndex)
        }
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = {
            if (!isLandscapeDriving) {
                ReaderTopBar(
                    bookTitle = uiState.playbackState.title,
                    readerMode = uiState.readerMode,
                    isOverflowMenuExpanded = uiState.isOverflowMenuExpanded,
                    sleepTimerMinutes = uiState.sleepTimerMinutes,
                    isAutoScrollEnabled = uiState.isAutoScrollEnabled,
                    highlightLevel = uiState.highlightLevel,
                    isKeepScreenOn = uiState.isKeepScreenOn,
                    onBackClick = onBackClick,
                    onModeChange = onModeChange,
                    onToggleOverflowMenu = onToggleOverflowMenu,
                    onDismissOverflowMenu = onDismissOverflowMenu,
                    onCycleSleepTimer = onCycleSleepTimer,
                    onOpenSleepTimerSheet = onOpenSleepTimerSheet,
                    onToggleAutoScroll = onToggleAutoScroll,
                    onHighlightLevelChange = onHighlightLevelChange,
                    onToggleKeepScreenOn = onToggleKeepScreenOn,
                    onOpenTocClick = onTocClick,
                    onOpenAppearanceClick = onOpenAppearanceSheet,
                    onNavigateToVoiceManagement = onNavigateToVoiceManagement,
                    onNavigateToSettings = onNavigateToSettings
                )
            }
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(top = innerPadding.calculateTopPadding())
        ) {
            when (uiState.readerMode) {
                ReaderMode.READ_ALONG -> {
                    ReadAlongCanvas(
                        chapterLabel = uiState.chapterHeaderLabel,
                        chapterTitle = uiState.chapterSubtitle,
                        sentences = uiState.sentences,
                        activeSentenceIndex = uiState.playbackState.activeSentenceIndex,
                        highlightLevel = uiState.highlightLevel,
                        activeWordStart = uiState.playbackState.activeWordStart,
                        activeWordEnd = uiState.playbackState.activeWordEnd,
                        readingThemeMode = uiState.readingThemeMode,
                        fontSizePx = uiState.fontSizePx,
                        currentChapterNumber = uiState.currentChapterNumber,
                        totalChaptersCount = uiState.totalChaptersCount,
                        onSentenceClick = onSentenceClick,
                        onPrevChapterClick = onPrevChapterClick,
                        onNextChapterClick = onNextChapterClick,
                        onTocClick = onTocClick,
                        listState = listState,
                        isLandscape = isLandscape
                    )

                    // Bottom Audio Dock: VieNeu Audiobook cache status pill + Audio Dock
                    Column(
                        modifier = Modifier.align(Alignment.BottomCenter),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        AnimatedVisibility(
                            visible = !uiState.isControlsCollapsed &&
                                uiState.chapterAudioCacheState.isVieNeuActive &&
                                uiState.sentences.isNotEmpty()
                        ) {
                            VieNeuChapterCacheBanner(
                                cacheState = uiState.chapterAudioCacheState,
                                onStartPreRender = onStartChapterPreRender,
                                onCancelPreRender = onCancelChapterPreRender,
                                onExportCurrentChapter = { onExportChapterAudio(uiState.currentChapterNumber) },
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
                            )
                        }
                        ExpandedAudioControllerBar(
                            playbackState = uiState.playbackState,
                            availableVoices = uiState.availableVoices,
                            collapseProgress = collapseProgress,
                            isCollapsed = uiState.isControlsCollapsed,
                            onToggleCollapseControls = onToggleControlsCollapsed,
                            onSeekToSeconds = onSeekToSeconds,
                            onPrevSentenceClick = onPrevChapterClick,
                            onRewind15Click = onRewind15Click,
                            onTogglePlayPause = onTogglePlayPause,
                            onForward15Click = onForward15Click,
                            onNextSentenceClick = onNextChapterClick,
                            onCycleSpeedClick = onCycleSpeedClick,
                            onSelectVoice = onSelectVoice,
                            onTocClick = onTocClick,
                            onBookmarkClick = onBookmarkClick,
                            isLandscape = isLandscape,
                            onOpenVoicePicker = onOpenVoiceSheet
                        )
                    }

                    // Floating Pure Reading Mode Un-hide Button (#btn-show-controls)
                    val fabProgress = ((collapseProgress - 0.15f) / 0.85f).coerceIn(0f, 1f)
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .navigationBarsPadding()
                            .padding(end = 20.dp, bottom = if (isLandscape) 48.dp else 96.dp)
                            .size(44.dp)
                            .graphicsLayer {
                                scaleX = fabProgress
                                scaleY = fabProgress
                                translationY = (1f - fabProgress) * 20.dp.toPx()
                                shape = CircleShape
                                clip = true
                                shadowElevation = 6.dp.toPx() * fabProgress
                            }
                            .background(Primary)
                            .clickable(
                                enabled = uiState.isControlsCollapsed,
                                onClick = onToggleControlsCollapsed
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Tune,
                            contentDescription = "Mở lại bảng điều khiển",
                            tint = OnPrimary,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                }

                ReaderMode.LISTEN -> {
                    DrivingModeCanvas(
                        playbackState = uiState.playbackState,
                        sentences = uiState.sentences,
                        sleepTimerMinutes = uiState.sleepTimerMinutes,
                        drivingFontSizeSp = uiState.drivingFontSizeSp,
                        chapterCacheState = uiState.chapterAudioCacheState,
                        onTogglePlayPause = onTogglePlayPause,
                        onPrevSentenceClick = onPrevSentenceClick,
                        onNextSentenceClick = onNextSentenceClick,
                        onRewind15Click = onRewind15Click,
                        onForward15Click = onForward15Click,
                        onSeekToSeconds = onSeekToSeconds,
                        onCycleSpeedClick = onCycleSpeedClick,
                        onOpenSleepTimerSheet = onOpenSleepTimerSheet,
                        onDecreaseDrivingFontSize = onDecreaseDrivingFontSize,
                        onIncreaseDrivingFontSize = onIncreaseDrivingFontSize,
                        onExitDrivingMode = { onModeChange(ReaderMode.READ_ALONG) },
                        isLandscape = isLandscape
                    )
                }
            }
        }

        if (uiState.isAppearanceSheetVisible) {
            val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
            ModalBottomSheet(
                onDismissRequest = onDismissAppearanceSheet,
                sheetState = sheetState,
                containerColor = SurfaceContainerLowest,
                shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)
            ) {
                ReaderAppearanceSheetContent(
                    currentTheme = uiState.readingThemeMode,
                    currentFontSizePx = uiState.fontSizePx,
                    isKeepScreenOn = uiState.isKeepScreenOn,
                    onUpdateTheme = onUpdateTheme,
                    onUpdateFontSize = onUpdateFontSize,
                    onToggleKeepScreenOn = onToggleKeepScreenOn,
                    onClose = onDismissAppearanceSheet
                )
            }
        }

        if (uiState.isTocSheetVisible) {
            val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
            ModalBottomSheet(
                onDismissRequest = onDismissTocSheet,
                sheetState = sheetState,
                containerColor = SurfaceContainerLowest,
                shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)
            ) {
                ReaderTocSheetContent(
                    chapters = uiState.chapters,
                    currentChapterNumber = uiState.currentChapterNumber,
                    cacheState = uiState.chapterAudioCacheState,
                    onSelectChapter = onSelectChapter,
                    onStartBatchPreRender = onStartBatchChapterPreRender,
                    onCancelPreRender = onCancelChapterPreRender,
                    onExportChapterAudio = onExportChapterAudio,
                    onClose = onDismissTocSheet
                )
            }
        }

        if (uiState.isSleepTimerSheetVisible) {
            val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
            ModalBottomSheet(
                onDismissRequest = onDismissSleepTimerSheet,
                sheetState = sheetState,
                containerColor = SurfaceContainerLowest,
                shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)
            ) {
                SleepTimerSheetContent(
                    title = "Hẹn giờ tắt audio",
                    subtitle = "Tự động dừng phát theo thời gian hoặc khi xong chương",
                    currentMinutes = uiState.sleepTimerMinutes,
                    remainingSeconds = uiState.sleepTimerRemainingSeconds,
                    showEndOfChapterOption = true,
                    stopAtEndOfChapter = uiState.stopAtEndOfChapter,
                    onToggleStopAtEndOfChapter = onToggleStopAtEndOfChapter,
                    onSelectMinutes = onSelectSleepTimerMinutes,
                    onClose = onDismissSleepTimerSheet
                )
            }
        }

        if (uiState.isVoiceSheetVisible) {
            val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
            ModalBottomSheet(
                onDismissRequest = onDismissVoiceSheet,
                sheetState = sheetState,
                containerColor = SurfaceContainerLowest,
                shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)
            ) {
                VoicePickerSheetContent(
                    voiceItems = uiState.availableVoiceItems,
                    selectedVoiceName = uiState.playbackState.voiceName,
                    onSelectVoice = { item -> onSelectVoice(item.name) },
                    onManageAllVoicesClick = {
                        onDismissVoiceSheet()
                        onNavigateToVoiceManagement()
                    },
                    onClose = onDismissVoiceSheet
                )
            }
        }
    }
}

@Composable
private fun ReadAlongCanvas(
    chapterLabel: String,
    chapterTitle: String,
    sentences: List<TranscriptSentence>,
    activeSentenceIndex: Int,
    highlightLevel: HighlightLevel,
    activeWordStart: Int,
    activeWordEnd: Int,
    readingThemeMode: ReadingThemeMode,
    fontSizePx: Int,
    currentChapterNumber: Int,
    totalChaptersCount: Int,
    onSentenceClick: (Int) -> Unit,
    onPrevChapterClick: () -> Unit,
    onNextChapterClick: () -> Unit,
    onTocClick: () -> Unit,
    listState: androidx.compose.foundation.lazy.LazyListState,
    modifier: Modifier = Modifier,
    isLandscape: Boolean = false
) {
    val canvasBgColor = Color(readingThemeMode.previewBgHex)
    val inkColor = Color(readingThemeMode.previewTextHex)
    val isDarkTheme = readingThemeMode == ReadingThemeMode.NIGHT

    LazyColumn(
        state = listState,
        modifier = modifier
            .fillMaxSize()
            .background(canvasBgColor),
        contentPadding = PaddingValues(
            start = if (isLandscape) 32.dp else 20.dp,
            end = if (isLandscape) 32.dp else 20.dp,
            top = if (isLandscape) 12.dp else 16.dp,
            bottom = if (isLandscape) 84.dp else 248.dp
        ),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Chapter Metadata Card (#readalong-view header)
        item(key = "chapter_header") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onTocClick)
                    .padding(bottom = 4.dp)
            ) {
                Text(
                    text = "$chapterLabel / $totalChaptersCount CHƯƠNG",
                    style = MaterialTheme.typography.labelMedium.copy(
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = 0.8.sp
                    ),
                    color = if (isDarkTheme) Color(0xFFFFB68B) else Primary
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = chapterTitle,
                    style = MaterialTheme.typography.headlineMedium.copy(
                        fontSize = 18.sp,
                        fontWeight = FontWeight.SemiBold
                    ),
                    color = inkColor
                )
                Spacer(modifier = Modifier.height(10.dp))
                HorizontalDivider(
                    thickness = 1.dp,
                    color = inkColor.copy(alpha = 0.15f)
                )
            }
        }

        // Loading indicator placeholder while chapter sentences are parsing
        if (sentences.isEmpty()) {
            item(key = "chapter_loading_placeholder") {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 48.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        androidx.compose.material3.CircularProgressIndicator(
                            modifier = Modifier.size(28.dp),
                            color = Primary,
                            strokeWidth = 2.5.dp
                        )
                        Text(
                            text = "Đang tải nội dung chương...",
                            style = MaterialTheme.typography.bodySmall,
                            color = inkColor.copy(alpha = 0.6f)
                        )
                    }
                }
            }
        }

        // Sync Reading Paragraphs (.sentence-item)
        itemsIndexed(
            items = sentences,
            key = { _, sentence -> sentence.id },
            contentType = { _, _ -> "sentence_item" }
        ) { index, sentence ->
            val isActive = index == activeSentenceIndex
            val itemClick = remember(index, onSentenceClick) { { onSentenceClick(index) } }
            SyncSentenceParagraphItem(
                sentence = sentence,
                isActive = isActive,
                highlightLevel = highlightLevel,
                activeWordStart = if (isActive) activeWordStart else -1,
                activeWordEnd = if (isActive) activeWordEnd else -1,
                fontSizePx = fontSizePx,
                inkColor = inkColor,
                isDarkTheme = isDarkTheme,
                onClick = itemClick
            )
        }

        // Chapter Navigation Footer ("← Chương trước" | "Mục lục" | "Chương tiếp →")
        item(key = "chapter_footer") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 16.dp, bottom = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                val hasPrev = currentChapterNumber > 1
                val hasNext = currentChapterNumber < totalChaptersCount

                Surface(
                    modifier = Modifier
                        .weight(1f)
                        .height(44.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .clickable(enabled = hasPrev, onClick = onPrevChapterClick),
                    shape = RoundedCornerShape(12.dp),
                    color = inkColor.copy(alpha = if (hasPrev) 0.08f else 0.03f)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Text(
                            text = "← Chương trước",
                            style = MaterialTheme.typography.labelLarge.copy(
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold
                            ),
                            color = inkColor.copy(alpha = if (hasPrev) 0.85f else 0.35f)
                        )
                    }
                }

                Surface(
                    modifier = Modifier
                        .weight(1f)
                        .height(44.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .clickable(enabled = hasNext, onClick = onNextChapterClick),
                    shape = RoundedCornerShape(12.dp),
                    color = if (hasNext) Primary else inkColor.copy(alpha = 0.03f)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Text(
                            text = "Chương tiếp →",
                            style = MaterialTheme.typography.labelLarge.copy(
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold
                            ),
                            color = if (hasNext) OnPrimary else inkColor.copy(alpha = 0.35f)
                        )
                    }
                }
            }
        }
    }
}

/**
 * Individual synchronized paragraph/sentence item matching `.sentence-item` in `stitch/02-dang-nghe-doc-dong-bo.html`.
 */
@Composable
private fun SyncSentenceParagraphItem(
    sentence: TranscriptSentence,
    isActive: Boolean,
    highlightLevel: HighlightLevel,
    activeWordStart: Int,
    activeWordEnd: Int,
    fontSizePx: Int,
    inkColor: Color,
    isDarkTheme: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val activeBgColor = if (isDarkTheme) {
        Color(0xFF422C1B).copy(alpha = 0.7f)
    } else {
        PrimaryFixed.copy(alpha = 0.35f)
    }
    val activeBorderColor = if (isDarkTheme) Color(0xFFFFB68B) else Primary

    // Vẫn highlight đoạn như đối với đoạn cho cả 3 chế độ (Đoạn / Câu / Từ)
    val containerBg = if (isActive) activeBgColor else Color.Transparent

    val highlightBgColor = HighlightBg
    val highlightWordBgColor = if (isDarkTheme) {
        Color(0xFF6B4518)
    } else {
        HighlightBorder.copy(alpha = 0.25f)
    }
    val primaryColor = Primary

    val rawText = sentence.text
    val effectiveText = rawText

    val sentenceSpans = remember(effectiveText, isActive) {
        if (isActive) VietnameseTextHighlighter.getSentenceSpans(effectiveText) else null
    }

    val styledText = remember(
        effectiveText,
        sentenceSpans,
        isActive,
        highlightLevel,
        activeWordStart,
        activeWordEnd,
        inkColor,
        highlightBgColor,
        highlightWordBgColor,
        primaryColor
    ) {
        VietnameseTextHighlighter.buildHighlightedParagraph(
            text = effectiveText,
            isActive = isActive,
            highlightLevel = highlightLevel,
            activeWordStart = activeWordStart,
            activeWordEnd = activeWordEnd,
            inkColor = inkColor,
            highlightBgColor = highlightBgColor,
            highlightWordBgColor = highlightWordBgColor,
            primaryColor = primaryColor,
            sentenceSpans = sentenceSpans
        )
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(containerBg)
            .drawBehind {
                if (isActive) {
                    val borderWidthPx = 3.dp.toPx()
                    drawRoundRect(
                        color = activeBorderColor,
                        topLeft = Offset.Zero,
                        size = Size(borderWidthPx, size.height),
                        cornerRadius = CornerRadius(borderWidthPx, borderWidthPx)
                    )
                }
            }
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp)
    ) {
        Text(
            text = styledText,
            style = MaterialTheme.typography.bodyLarge.copy(
                fontFamily = HeadlineSerifFamily,
                fontSize = fontSizePx.sp,
                lineHeight = (fontSizePx * 1.75f).sp
            )
        )
    }
}

/**
 * Driving Mode Canvas (`ReaderMode.LISTEN`):
 * Designed for in-car use, workouts, or chores where safety, high contrast, and oversized touch targets are critical.
 * Keeps screen awake (`FLAG_KEEP_SCREEN_ON`) and displays the active spoken sentence with large typography.
 */
@Composable
private fun DrivingModeCanvas(
    playbackState: PlaybackState,
    sentences: List<TranscriptSentence>,
    sleepTimerMinutes: Int,
    drivingFontSizeSp: Int,
    chapterCacheState: ChapterAudioCacheState,
    onTogglePlayPause: () -> Unit,
    onPrevSentenceClick: () -> Unit,
    onNextSentenceClick: () -> Unit,
    onRewind15Click: () -> Unit,
    onForward15Click: () -> Unit,
    onSeekToSeconds: (Int) -> Unit,
    onCycleSpeedClick: () -> Unit,
    onOpenSleepTimerSheet: () -> Unit,
    onDecreaseDrivingFontSize: () -> Unit,
    onIncreaseDrivingFontSize: () -> Unit,
    onExitDrivingMode: () -> Unit,
    modifier: Modifier = Modifier,
    isLandscape: Boolean = false
) {
    val activeParagraphText = sentences.getOrNull(playbackState.activeSentenceIndex)?.text
        ?: playbackState.title

    val screenWidthDp = LocalConfiguration.current.screenWidthDp
    val availableTextWidthDp = if (isLandscape) {
        (screenWidthDp - 160).coerceAtLeast(320)
    } else {
        (screenWidthDp - 80).coerceAtLeast(240)
    }
    val approxWordWidthDp = (drivingFontSizeSp * 2.7f).coerceAtLeast(52f)
    val approxWordsPerLine = (availableTextWidthDp / approxWordWidthDp).coerceIn(2.5f, 12f)
    val maxWordsPerPhrase = (approxWordsPerLine * 2.6f).toInt().coerceIn(7, 30)

    val phraseSpans = remember(activeParagraphText, maxWordsPerPhrase) {
        VietnameseTextHighlighter.getDrivingPhraseSpans(
            text = activeParagraphText,
            maxWordsPerPhrase = maxWordsPerPhrase
        )
    }

    val currentPhraseSpan = remember(phraseSpans, playbackState.activeWordStart) {
        if (phraseSpans.size <= 1) {
            phraseSpans.firstOrNull()
        } else if (playbackState.activeWordStart >= 0) {
            phraseSpans.find { span ->
                playbackState.activeWordStart in span.start..span.end
            } ?: phraseSpans.find { span ->
                playbackState.activeWordStart < span.end
            } ?: phraseSpans.lastOrNull()
        } else {
            phraseSpans.firstOrNull()
        }
    }

    val displaySentenceText = currentPhraseSpan?.text?.ifBlank { activeParagraphText } ?: activeParagraphText

    val sentenceBadgeText = remember(
        sentences.size,
        playbackState.activeSentenceIndex,
        phraseSpans.size,
        currentPhraseSpan?.index
    ) {
        if (sentences.isEmpty()) {
            null
        } else if (phraseSpans.size > 1 && currentPhraseSpan != null) {
            "${playbackState.activeSentenceIndex + 1}/${sentences.size} • Đoạn ${currentPhraseSpan.index + 1}/${phraseSpans.size}"
        } else {
            "${playbackState.activeSentenceIndex + 1}/${sentences.size}"
        }
    }

    if (isLandscape) {
        Row(
            modifier = modifier
                .fillMaxSize()
                .safeDrawingPadding()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // Left Pane (~85% width): Giant Subtitle Text Card + Compact Info Bar + Slim Inline Timeline
            Surface(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight(),
                shape = RoundedCornerShape(18.dp),
                color = SurfaceContainerLowest,
                border = BorderStroke(1.dp, OutlineVariant.copy(alpha = 0.35f)),
                shadowElevation = 2.dp
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.SpaceBetween
                ) {
                    // Top 1-line compact header: Chapter + Counter on left, Font Size [A- 36 A+] on right
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            modifier = Modifier.weight(1f),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = playbackState.chapterShortLabel.uppercase(),
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 11.sp,
                                    letterSpacing = 0.6.sp
                                ),
                                color = Primary,
                                maxLines = 1
                            )
                            Text(
                                text = "•",
                                style = MaterialTheme.typography.labelSmall,
                                color = OnSurfaceVariant
                            )
                            Text(
                                text = playbackState.chapterTitle.substringAfter(":", playbackState.chapterTitle).trim(),
                                style = MaterialTheme.typography.titleSmall.copy(
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 12.sp
                                ),
                                color = OnSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false)
                            )
                            if (sentenceBadgeText != null) {
                                SentenceCounterBadge(badgeText = sentenceBadgeText)
                            }
                            if (chapterCacheState.isVieNeuActive && chapterCacheState.isBuffering) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(14.dp),
                                    strokeWidth = 2.dp,
                                    color = Primary
                                )
                            }
                        }

                        Spacer(modifier = Modifier.width(8.dp))

                        DrivingFontSizeControl(
                            fontSizeSp = drivingFontSizeSp,
                            onDecrease = onDecreaseDrivingFontSize,
                            onIncrease = onIncreaseDrivingFontSize,
                            compact = true
                        )
                    }

                    // Center: Giant Active Phrase Display (Fixed User-Selected Font Size, No Auto-Shrink)
                    DrivingSentenceTextDisplay(
                        displaySentenceText = displaySentenceText,
                        fontSizeSp = drivingFontSizeSp,
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f)
                            .padding(vertical = 4.dp)
                    )

                    // Bottom: Slim 1-row Inline Timeline
                    DrivingInlineTimelineBar(
                        playbackState = playbackState,
                        onSeekToSeconds = onSeekToSeconds
                    )
                }
            }

            // Right Side Rail (~86dp, thumb-friendly Android Auto style)
            DrivingSideRail(
                isPlaying = playbackState.isPlaying,
                playbackSpeed = playbackState.playbackSpeed,
                sleepTimerMinutes = sleepTimerMinutes,
                onExitDrivingMode = onExitDrivingMode,
                onRewind15Click = onRewind15Click,
                onTogglePlayPause = onTogglePlayPause,
                onForward15Click = onForward15Click,
                onPrevChapterClick = onPrevSentenceClick,
                onNextChapterClick = onNextSentenceClick,
                onCycleSpeedClick = onCycleSpeedClick,
                onOpenSleepTimerSheet = onOpenSleepTimerSheet,
                modifier = Modifier
                    .width(86.dp)
                    .fillMaxHeight()
            )
        }
    } else {
        Column(
            modifier = modifier
                .fillMaxSize()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            // 1. Safety Mode Badge & Exit Button
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                DrivingSafetyBadge(compact = false)
                DrivingExitChip(onClick = onExitDrivingMode)
            }

            if (chapterCacheState.isVieNeuActive && chapterCacheState.isBuffering) {
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = SurfaceContainerLow,
                    border = BorderStroke(1.dp, OutlineVariant.copy(alpha = 0.4f))
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(14.dp),
                            strokeWidth = 2.dp,
                            color = Primary
                        )
                        Text(
                            text = "Đang đệm giọng VieNeu (${chapterCacheState.cachedSentences}/${chapterCacheState.totalSentences})...",
                            style = MaterialTheme.typography.labelMedium,
                            color = OnSurface
                        )
                    }
                }
            }

            // 2. Center Focus Card: Large Active Phrase Display
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .padding(vertical = 10.dp),
                shape = RoundedCornerShape(20.dp),
                color = SurfaceContainerLowest,
                border = BorderStroke(1.dp, OutlineVariant.copy(alpha = 0.4f)),
                shadowElevation = 2.dp
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(20.dp),
                    verticalArrangement = Arrangement.SpaceBetween
                ) {
                    // Chapter & Progress indicator
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = playbackState.chapterShortLabel.uppercase(),
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 11.sp,
                                    letterSpacing = 0.8.sp
                                ),
                                color = Primary
                            )
                            Text(
                                text = playbackState.chapterTitle.substringAfter(":", playbackState.chapterTitle).trim(),
                                style = MaterialTheme.typography.titleMedium.copy(
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 14.sp
                                ),
                                color = OnSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }

                        if (sentenceBadgeText != null) {
                            SentenceCounterBadge(badgeText = sentenceBadgeText)
                        }
                    }

                    // Giant Active Phrase Text (User-Adjustable Size, No Auto-Shrink)
                    DrivingSentenceTextDisplay(
                        displaySentenceText = displaySentenceText,
                        fontSizeSp = drivingFontSizeSp,
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f)
                            .padding(vertical = 12.dp)
                    )

                    // Footer: Voice Tag + Font Size Control
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        DrivingVoiceTag(
                            voiceName = playbackState.voiceName,
                            modifier = Modifier.weight(1f)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        DrivingFontSizeControl(
                            fontSizeSp = drivingFontSizeSp,
                            onDecrease = onDecreaseDrivingFontSize,
                            onIncrease = onIncreaseDrivingFontSize,
                            compact = false
                        )
                    }
                }
            }

            // 3. Large Timeline Bar
            DrivingTimelineBar(
                playbackState = playbackState,
                onSeekToSeconds = onSeekToSeconds,
                modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp)
            )

            Spacer(modifier = Modifier.height(4.dp))

            // 4. Oversized Driving Controller Buttons
            DrivingTransportControls(
                isPlaying = playbackState.isPlaying,
                skipButtonSize = 54.dp,
                seekButtonSize = 56.dp,
                playButtonSize = 84.dp,
                playIconSize = 44.dp,
                onPrevSentenceClick = onPrevSentenceClick,
                onRewind15Click = onRewind15Click,
                onTogglePlayPause = onTogglePlayPause,
                onForward15Click = onForward15Click,
                onNextSentenceClick = onNextSentenceClick
            )

            Spacer(modifier = Modifier.height(6.dp))

            // 5. Quick Utility Pills (Tốc độ, Hẹn giờ)
            DrivingUtilityPills(
                playbackSpeed = playbackState.playbackSpeed,
                sleepTimerMinutes = sleepTimerMinutes,
                onCycleSpeedClick = onCycleSpeedClick,
                onOpenSleepTimerSheet = onOpenSleepTimerSheet
            )
        }
    }
}

@Composable
private fun DrivingSafetyBadge(compact: Boolean) {
    Surface(
        shape = CircleShape,
        color = PrimaryContainer.copy(alpha = 0.15f),
        border = BorderStroke(1.dp, Primary.copy(alpha = 0.3f))
    ) {
        Row(
            modifier = Modifier.padding(
                horizontal = if (compact) 10.dp else 12.dp,
                vertical = if (compact) 4.dp else 6.dp
            ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Icon(
                imageVector = Icons.Outlined.DirectionsCar,
                contentDescription = null,
                tint = Primary,
                modifier = Modifier.size(if (compact) 14.dp else 16.dp)
            )
            Text(
                text = "CHẾ ĐỘ LÁI XE",
                style = MaterialTheme.typography.labelMedium.copy(
                    fontWeight = FontWeight.Bold,
                    fontSize = if (compact) 10.sp else 11.sp,
                    letterSpacing = 0.5.sp
                ),
                color = Primary
            )
            Spacer(modifier = Modifier.width(1.dp))
            Icon(
                imageVector = Icons.Outlined.WbSunny,
                contentDescription = null,
                tint = Primary,
                modifier = Modifier.size(if (compact) 12.dp else 14.dp)
            )
            Text(
                text = "Giữ sáng",
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                color = Primary
            )
        }
    }
}

@Composable
private fun DrivingExitChip(onClick: () -> Unit) {
    Surface(
        modifier = Modifier
            .clip(CircleShape)
            .clickable(onClick = onClick),
        shape = CircleShape,
        color = SurfaceContainerHigh
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Outlined.MenuBook,
                contentDescription = null,
                tint = OnSurface,
                modifier = Modifier.size(14.dp)
            )
            Text(
                text = "Về đọc sách",
                style = MaterialTheme.typography.labelMedium.copy(
                    fontWeight = FontWeight.Medium,
                    fontSize = 11.sp
                ),
                color = OnSurface
            )
        }
    }
}

@Composable
private fun SentenceCounterBadge(badgeText: String) {
    Surface(
        shape = CircleShape,
        color = SurfaceContainer
    ) {
        Text(
            text = badgeText,
            style = MaterialTheme.typography.labelSmall.copy(
                fontWeight = FontWeight.SemiBold,
                fontSize = 11.sp
            ),
            color = OnSurfaceVariant,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
        )
    }
}

@Composable
private fun DrivingSentenceTextDisplay(
    displaySentenceText: String,
    fontSizeSp: Int,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier,
        contentAlignment = Alignment.Center
    ) {
        AnimatedContent(
            targetState = displaySentenceText,
            transitionSpec = {
                fadeIn(animationSpec = tween(150)) togetherWith fadeOut(animationSpec = tween(120))
            },
            label = "driving_sentence_paging"
        ) { text ->
            val scrollState = rememberScrollState()
            val clampedSize = fontSizeSp.coerceIn(24, 52)
            val fontSize = clampedSize.sp
            val lineHeight = (clampedSize * 1.35f).sp

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(scrollState),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = text,
                    style = MaterialTheme.typography.headlineMedium.copy(
                        fontFamily = HeadlineSerifFamily,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = fontSize,
                        lineHeight = lineHeight
                    ),
                    color = OnSurface,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
    }
}

@Composable
private fun DrivingFontSizeControl(
    fontSizeSp: Int,
    onDecrease: () -> Unit,
    onIncrease: () -> Unit,
    compact: Boolean = false
) {
    val canDecrease = fontSizeSp > 24
    val canIncrease = fontSizeSp < 52
    val pillHeight = if (compact) 28.dp else 32.dp
    val btnWidth = if (compact) 30.dp else 34.dp

    Surface(
        shape = CircleShape,
        color = SurfaceContainer,
        border = BorderStroke(1.dp, OutlineVariant.copy(alpha = 0.35f))
    ) {
        Row(
            modifier = Modifier.height(pillHeight),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .width(btnWidth)
                    .fillMaxHeight()
                    .clip(CircleShape)
                    .clickable(enabled = canDecrease, onClick = onDecrease),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "A-",
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontWeight = FontWeight.Bold,
                        fontSize = if (compact) 11.sp else 12.sp
                    ),
                    color = if (canDecrease) Primary else OnSurfaceVariant.copy(alpha = 0.35f)
                )
            }
            Text(
                text = "$fontSizeSp",
                style = MaterialTheme.typography.labelSmall.copy(
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = if (compact) 11.sp else 12.sp
                ),
                color = OnSurface,
                modifier = Modifier.padding(horizontal = 4.dp)
            )
            Box(
                modifier = Modifier
                    .width(btnWidth)
                    .fillMaxHeight()
                    .clip(CircleShape)
                    .clickable(enabled = canIncrease, onClick = onIncrease),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "A+",
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontWeight = FontWeight.Bold,
                        fontSize = if (compact) 11.sp else 12.sp
                    ),
                    color = if (canIncrease) Primary else OnSurfaceVariant.copy(alpha = 0.35f)
                )
            }
        }
    }
}

@Composable
private fun DrivingInlineTimelineBar(
    playbackState: PlaybackState,
    onSeekToSeconds: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    val totalSec = playbackState.totalSeconds.coerceAtLeast(1)
    val currentSec = playbackState.currentSeconds.coerceIn(0, totalSec)
    val progress = currentSec.toFloat() / totalSec.toFloat()

    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            text = playbackState.currentTime,
            style = MaterialTheme.typography.labelSmall.copy(
                fontFamily = FontFamily.Monospace,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold
            ),
            color = OnSurfaceVariant
        )
        Slider(
            value = progress,
            onValueChange = { frac ->
                onSeekToSeconds((frac * totalSec.toFloat()).toInt())
            },
            colors = SliderDefaults.colors(
                thumbColor = Primary,
                activeTrackColor = Primary,
                inactiveTrackColor = SurfaceContainerHigh
            ),
            modifier = Modifier
                .weight(1f)
                .height(22.dp)
        )
        Text(
            text = playbackState.totalTime,
            style = MaterialTheme.typography.labelSmall.copy(
                fontFamily = FontFamily.Monospace,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold
            ),
            color = OnSurfaceVariant
        )
    }
}

@Composable
private fun DrivingSideRail(
    isPlaying: Boolean,
    playbackSpeed: Float,
    sleepTimerMinutes: Int,
    onExitDrivingMode: () -> Unit,
    onRewind15Click: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onForward15Click: () -> Unit,
    onPrevChapterClick: () -> Unit,
    onNextChapterClick: () -> Unit,
    onCycleSpeedClick: () -> Unit,
    onOpenSleepTimerSheet: () -> Unit,
    modifier: Modifier = Modifier
) {
    var moreMenuExpanded by remember { mutableStateOf(false) }

    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(18.dp),
        color = SurfaceContainerLow,
        border = BorderStroke(1.dp, OutlineVariant.copy(alpha = 0.35f)),
        shadowElevation = 2.dp
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(vertical = 8.dp, horizontal = 6.dp),
            verticalArrangement = Arrangement.SpaceBetween,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // 1. Compact Exit Driving Mode Pill
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(34.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .clickable(onClick = onExitDrivingMode),
                shape = RoundedCornerShape(12.dp),
                color = SurfaceContainerHigh
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Outlined.MenuBook,
                        contentDescription = "Về đọc sách",
                        tint = OnSurface,
                        modifier = Modifier.size(15.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = "Đọc",
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 11.sp
                        ),
                        color = OnSurface
                    )
                }
            }

            // 2. Rewind 15s
            DrivingSeekCircleButton(
                icon = Icons.Filled.Replay10,
                contentDescription = "Lùi 15 giây",
                size = 46.dp,
                iconSize = 18.dp,
                onClick = onRewind15Click
            )

            // 3. Play / Pause Hero Circle
            Surface(
                modifier = Modifier
                    .size(62.dp)
                    .clip(CircleShape)
                    .clickable(onClick = onTogglePlayPause),
                shape = CircleShape,
                color = Primary,
                shadowElevation = 4.dp
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = if (isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                        contentDescription = if (isPlaying) "Tạm dừng" else "Phát",
                        tint = OnPrimary,
                        modifier = Modifier.size(34.dp)
                    )
                }
            }

            // 4. Forward 15s
            DrivingSeekCircleButton(
                icon = Icons.Filled.Forward10,
                contentDescription = "Tua 15 giây",
                size = 46.dp,
                iconSize = 18.dp,
                onClick = onForward15Click
            )

            // 5. More Options Menu (Prev/Next Chapter, Speed, Sleep Timer)
            Box {
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(36.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .clickable { moreMenuExpanded = true },
                    shape = RoundedCornerShape(12.dp),
                    color = SurfaceContainerHigh
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Outlined.MoreHoriz,
                            contentDescription = "Tùy chọn khác",
                            tint = OnSurface,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }

                DropdownMenu(
                    expanded = moreMenuExpanded,
                    onDismissRequest = { moreMenuExpanded = false }
                ) {
                    DropdownMenuItem(
                        text = { Text("Chương trước") },
                        leadingIcon = {
                            Icon(Icons.Outlined.SkipPrevious, contentDescription = null)
                        },
                        onClick = {
                            moreMenuExpanded = false
                            onPrevChapterClick()
                        }
                    )
                    DropdownMenuItem(
                        text = { Text("Chương tiếp theo") },
                        leadingIcon = {
                            Icon(Icons.Outlined.SkipNext, contentDescription = null)
                        },
                        onClick = {
                            moreMenuExpanded = false
                            onNextChapterClick()
                        }
                    )
                    val speedStr = "%.2f".format(playbackSpeed).trimEnd('0').trimEnd('.')
                    DropdownMenuItem(
                        text = { Text("Tốc độ: ${speedStr}x") },
                        leadingIcon = {
                            Icon(Icons.Outlined.Speed, contentDescription = null)
                        },
                        onClick = {
                            moreMenuExpanded = false
                            onCycleSpeedClick()
                        }
                    )
                    val timerStr = if (sleepTimerMinutes > 0) "${sleepTimerMinutes} phút" else "Đang tắt"
                    DropdownMenuItem(
                        text = { Text("Hẹn giờ: $timerStr") },
                        leadingIcon = {
                            Icon(Icons.Outlined.Timer, contentDescription = null)
                        },
                        onClick = {
                            moreMenuExpanded = false
                            onOpenSleepTimerSheet()
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun DrivingVoiceTag(
    voiceName: String,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.Start,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = Icons.Outlined.RecordVoiceOver,
            contentDescription = null,
            tint = Primary,
            modifier = Modifier.size(14.dp)
        )
        Spacer(modifier = Modifier.width(6.dp))
        Text(
            text = voiceName,
            style = MaterialTheme.typography.labelSmall.copy(
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium
            ),
            color = OnSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun DrivingTimelineBar(
    playbackState: PlaybackState,
    onSeekToSeconds: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        val totalSec = playbackState.totalSeconds.coerceAtLeast(1)
        val currentSec = playbackState.currentSeconds.coerceIn(0, totalSec)
        val progress = currentSec.toFloat() / totalSec.toFloat()

        Slider(
            value = progress,
            onValueChange = { frac ->
                val targetSec = (frac * totalSec.toFloat()).toInt()
                onSeekToSeconds(targetSec)
            },
            colors = SliderDefaults.colors(
                thumbColor = Primary,
                activeTrackColor = Primary,
                inactiveTrackColor = SurfaceContainerHigh
            ),
            modifier = Modifier
                .fillMaxWidth()
                .height(28.dp)
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = playbackState.currentTime,
                style = MaterialTheme.typography.labelMedium.copy(
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold
                ),
                color = OnSurfaceVariant
            )
            Text(
                text = playbackState.remainingLabel,
                style = MaterialTheme.typography.labelMedium.copy(
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold
                ),
                color = OnSurfaceVariant
            )
        }
    }
}

@Composable
private fun DrivingTransportControls(
    isPlaying: Boolean,
    skipButtonSize: Dp,
    seekButtonSize: Dp,
    playButtonSize: Dp,
    playIconSize: Dp,
    onPrevSentenceClick: () -> Unit,
    onRewind15Click: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onForward15Click: () -> Unit,
    onNextSentenceClick: () -> Unit
) {
    val skipIconSize = if (skipButtonSize >= 52.dp) 28.dp else 24.dp
    val seekIconSize = if (seekButtonSize >= 54.dp) 22.dp else 20.dp

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Surface(
            modifier = Modifier
                .size(skipButtonSize)
                .clip(CircleShape)
                .clickable(onClick = onPrevSentenceClick),
            shape = CircleShape,
            color = SurfaceContainerHigh,
            border = BorderStroke(1.dp, OutlineVariant.copy(alpha = 0.35f))
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = Icons.Outlined.SkipPrevious,
                    contentDescription = "Chương trước",
                    tint = OnSurface,
                    modifier = Modifier.size(skipIconSize)
                )
            }
        }

        DrivingSeekCircleButton(
            icon = Icons.Filled.Replay10,
            contentDescription = "Lùi 15 giây",
            size = seekButtonSize,
            iconSize = seekIconSize,
            onClick = onRewind15Click
        )

        Surface(
            modifier = Modifier
                .size(playButtonSize)
                .clip(CircleShape)
                .clickable(onClick = onTogglePlayPause),
            shape = CircleShape,
            color = Primary,
            shadowElevation = 6.dp
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = if (isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                    contentDescription = if (isPlaying) "Tạm dừng" else "Phát",
                    tint = OnPrimary,
                    modifier = Modifier.size(playIconSize)
                )
            }
        }

        DrivingSeekCircleButton(
            icon = Icons.Filled.Forward10,
            contentDescription = "Tua 15 giây",
            size = seekButtonSize,
            iconSize = seekIconSize,
            onClick = onForward15Click
        )

        Surface(
            modifier = Modifier
                .size(skipButtonSize)
                .clip(CircleShape)
                .clickable(onClick = onNextSentenceClick),
            shape = CircleShape,
            color = SurfaceContainerHigh,
            border = BorderStroke(1.dp, OutlineVariant.copy(alpha = 0.35f))
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = Icons.Outlined.SkipNext,
                    contentDescription = "Chương tiếp theo",
                    tint = OnSurface,
                    modifier = Modifier.size(skipIconSize)
                )
            }
        }
    }
}

@Composable
private fun DrivingSeekCircleButton(
    icon: ImageVector,
    contentDescription: String,
    size: Dp,
    iconSize: Dp,
    onClick: () -> Unit
) {
    Surface(
        modifier = Modifier
            .size(size)
            .clip(CircleShape)
            .clickable(onClick = onClick),
        shape = CircleShape,
        color = SurfaceContainerHigh,
        border = BorderStroke(1.dp, OutlineVariant.copy(alpha = 0.35f))
    ) {
        Column(
            modifier = Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                tint = OnSurface,
                modifier = Modifier.size(iconSize)
            )
            Text(
                text = "15s",
                style = MaterialTheme.typography.labelSmall.copy(
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold
                ),
                color = OnSurfaceVariant
            )
        }
    }
}

@Composable
private fun DrivingUtilityPills(
    playbackSpeed: Float,
    sleepTimerMinutes: Int,
    onCycleSpeedClick: () -> Unit,
    onOpenSleepTimerSheet: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Surface(
            modifier = Modifier
                .weight(1f)
                .height(44.dp)
                .clip(RoundedCornerShape(12.dp))
                .clickable(onClick = onCycleSpeedClick),
            shape = RoundedCornerShape(12.dp),
            color = SurfaceContainerHigh,
            border = BorderStroke(1.dp, OutlineVariant.copy(alpha = 0.3f))
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center
            ) {
                Icon(
                    imageVector = Icons.Outlined.Speed,
                    contentDescription = null,
                    tint = Primary,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = "${"%.2f".format(playbackSpeed).trimEnd('0').trimEnd('.')}x",
                    style = MaterialTheme.typography.labelMedium.copy(
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 13.sp
                    ),
                    color = OnSurface
                )
            }
        }

        Surface(
            modifier = Modifier
                .weight(1f)
                .height(44.dp)
                .clip(RoundedCornerShape(12.dp))
                .clickable(onClick = onOpenSleepTimerSheet),
            shape = RoundedCornerShape(12.dp),
            color = if (sleepTimerMinutes > 0) PrimaryContainer.copy(alpha = 0.2f) else SurfaceContainerHigh,
            border = BorderStroke(
                1.dp,
                if (sleepTimerMinutes > 0) Primary.copy(alpha = 0.4f) else OutlineVariant.copy(alpha = 0.3f)
            )
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center
            ) {
                Icon(
                    imageVector = Icons.Outlined.Timer,
                    contentDescription = null,
                    tint = if (sleepTimerMinutes > 0) Primary else OnSurfaceVariant,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = if (sleepTimerMinutes > 0) "${sleepTimerMinutes}p" else "Hẹn giờ",
                    style = MaterialTheme.typography.labelMedium.copy(
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 13.sp
                    ),
                    color = if (sleepTimerMinutes > 0) Primary else OnSurface
                )
            }
        }
    }
}

@Composable
private fun ReaderAppearanceSheetContent(
    currentTheme: ReadingThemeMode,
    currentFontSizePx: Int,
    isKeepScreenOn: Boolean = false,
    onUpdateTheme: (ReadingThemeMode) -> Unit,
    onUpdateFontSize: (Int) -> Unit,
    onToggleKeepScreenOn: () -> Unit = {},
    onClose: () -> Unit
) {
    val fontSizes = listOf(14, 16, 17, 19, 21, 24)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp)
            .padding(bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Giao diện & Cỡ chữ",
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                color = OnSurface
            )
            Box(
                modifier = Modifier
                    .size(32.dp)
                    .clip(CircleShape)
                    .clickable(onClick = onClose),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Outlined.Close,
                    contentDescription = "Đóng",
                    tint = OnSurfaceVariant,
                    modifier = Modifier.size(20.dp)
                )
            }
        }

        // 1. Theme Swatches
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = "Màu nền trang sách",
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                color = OnSurfaceVariant
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                ReadingThemeMode.entries.forEach { mode ->
                    val isSelected = mode == currentTheme
                    Surface(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(12.dp))
                            .clickable { onUpdateTheme(mode) },
                        shape = RoundedCornerShape(12.dp),
                        color = Color(mode.previewBgHex),
                        border = BorderStroke(
                            width = if (isSelected) 2.dp else 1.dp,
                            color = if (isSelected) Primary else OutlineVariant.copy(alpha = 0.5f)
                        )
                    ) {
                        Column(
                            modifier = Modifier.padding(vertical = 12.dp, horizontal = 8.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                text = "Aa",
                                style = MaterialTheme.typography.headlineSmall.copy(
                                    fontFamily = HeadlineSerifFamily,
                                    fontSize = 18.sp,
                                    fontWeight = FontWeight.SemiBold
                                ),
                                color = Color(mode.previewTextHex)
                            )
                            Text(
                                text = mode.label,
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontSize = 11.sp,
                                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium
                                ),
                                color = Color(mode.previewTextHex),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }

        // 3. Keep Screen On
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .clickable { onToggleKeepScreenOn() },
            shape = RoundedCornerShape(12.dp),
            color = SurfaceContainer
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.WbSunny,
                        contentDescription = null,
                        tint = if (isKeepScreenOn) Primary else OnSurfaceVariant,
                        modifier = Modifier.size(22.dp)
                    )
                    Column {
                        Text(
                            text = "Giữ sáng màn hình khi đọc",
                            style = MaterialTheme.typography.bodyMedium.copy(
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 14.sp
                            ),
                            color = OnSurface
                        )
                        Text(
                            text = "Màn hình không tự tắt để vừa nghe vừa đọc sách",
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontSize = 11.sp
                            ),
                            color = OnSurfaceVariant
                        )
                    }
                }
                Switch(
                    checked = isKeepScreenOn,
                    onCheckedChange = { onToggleKeepScreenOn() }
                )
            }
        }

        // 2. Font Size Selection
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Cỡ chữ đọc",
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = OnSurfaceVariant
                )
                Text(
                    text = "${currentFontSizePx}px",
                    style = MaterialTheme.typography.labelLarge.copy(
                        fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                        fontWeight = FontWeight.Bold
                    ),
                    color = Primary
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                fontSizes.forEach { sizePx ->
                    val isSelected = sizePx == currentFontSizePx
                    Surface(
                        modifier = Modifier
                            .weight(1f)
                            .height(38.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { onUpdateFontSize(sizePx) },
                        shape = RoundedCornerShape(8.dp),
                        color = if (isSelected) PrimaryContainer else SurfaceContainer
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Text(
                                text = "${sizePx}px",
                                style = MaterialTheme.typography.labelMedium.copy(
                                    fontSize = 12.sp,
                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium
                                ),
                                color = if (isSelected) OnPrimaryContainer else OnSurface
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ReaderTocSheetContent(
    chapters: List<com.vietreader.tts.domain.model.BookChapter>,
    currentChapterNumber: Int,
    cacheState: ChapterAudioCacheState,
    onSelectChapter: (Int) -> Unit,
    onStartBatchPreRender: () -> Unit,
    onCancelPreRender: () -> Unit,
    onExportChapterAudio: (Int) -> Unit,
    onClose: () -> Unit
) {
    var searchQuery by remember { mutableStateOf("") }
    val filteredChapters = remember(chapters, searchQuery) {
        if (searchQuery.isBlank()) {
            chapters
        } else {
            val q = searchQuery.trim()
            val numQuery = q.toIntOrNull()
            chapters.filter { ch ->
                (numQuery != null && ch.number == numQuery) ||
                    ch.title.contains(q, ignoreCase = true) ||
                    ch.fullDisplayTitle.contains(q, ignoreCase = true)
            }
        }
    }
    val initialTargetIndex = remember(chapters, currentChapterNumber) {
        val idx = chapters.indexOfFirst { it.number == currentChapterNumber }
        if (idx >= 0) (idx - 2).coerceAtLeast(0) else 0
    }
    val tocListState = rememberLazyListState(
        initialFirstVisibleItemIndex = initialTargetIndex
    )

    LaunchedEffect(currentChapterNumber, searchQuery, chapters.size) {
        if (searchQuery.isBlank()) {
            val idx = chapters.indexOfFirst { it.number == currentChapterNumber }
            if (idx >= 0) {
                tocListState.scrollToItem(index = (idx - 2).coerceAtLeast(0))
            }
        } else if (filteredChapters.isNotEmpty()) {
            tocListState.scrollToItem(0)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .fillMaxHeight(0.78f)
            .padding(horizontal = 20.dp)
            .padding(bottom = 24.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Mục lục (${chapters.size} chương)",
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                color = OnSurface
            )
            Box(
                modifier = Modifier
                    .size(32.dp)
                    .clip(CircleShape)
                    .clickable(onClick = onClose),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Outlined.Close,
                    contentDescription = "Đóng",
                    tint = OnSurfaceVariant,
                    modifier = Modifier.size(20.dp)
                )
            }
        }

        if (chapters.size > 8) {
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = SurfaceContainer,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 12.dp)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Search,
                        contentDescription = null,
                        tint = OnSurfaceVariant,
                        modifier = Modifier.size(18.dp)
                    )
                    BasicTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        modifier = Modifier.weight(1f),
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodyMedium.copy(color = OnSurface),
                        decorationBox = { innerTextField ->
                            if (searchQuery.isEmpty()) {
                                Text(
                                    text = "Tìm theo số chương hoặc tiêu đề...",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = OnSurfaceVariant.copy(alpha = 0.7f)
                                )
                            }
                            innerTextField()
                        }
                    )
                }
            }
        }

        if (cacheState.isVieNeuActive && chapters.isNotEmpty()) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 10.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .then(
                        if (!cacheState.isPreRendering) {
                            Modifier.clickable(onClick = onStartBatchPreRender)
                        } else {
                            Modifier
                        }
                    ),
                shape = RoundedCornerShape(10.dp),
                color = SurfaceContainerHigh,
                border = BorderStroke(1.dp, OutlineVariant.copy(alpha = 0.5f))
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    if (cacheState.isPreRendering) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(14.dp),
                                strokeWidth = 2.dp,
                                color = Primary
                            )
                            val label = if (cacheState.batchPreRenderTargetCount > 1) {
                                "Đang chuẩn bị (${cacheState.batchPreRenderCompletedCount + 1}/${cacheState.batchPreRenderTargetCount}): ${cacheState.cachedSentences}/${cacheState.totalSentences}"
                            } else {
                                "Đang chuẩn bị chương: ${cacheState.cachedSentences}/${cacheState.totalSentences}"
                            }
                            Text(
                                text = label,
                                style = MaterialTheme.typography.labelMedium.copy(
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium
                                ),
                                color = OnSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Text(
                            text = "Dừng",
                            style = MaterialTheme.typography.labelMedium.copy(
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold
                            ),
                            color = Primary,
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .clickable(onClick = onCancelPreRender)
                                .padding(horizontal = 8.dp, vertical = 2.dp)
                        )
                    } else {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.GraphicEq,
                                contentDescription = null,
                                tint = OnSurfaceVariant,
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                text = "Chuẩn bị 3 chương tiếp theo (VieNeu)",
                                style = MaterialTheme.typography.labelMedium.copy(
                                    fontSize = 12.5.sp,
                                    fontWeight = FontWeight.SemiBold
                                ),
                                color = OnSurface
                            )
                        }
                        Text(
                            text = "${cacheState.cachedChapterNumbers.size} đã đệm",
                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                            color = OnSurfaceVariant
                        )
                    }
                }
            }
            HorizontalDivider(
                thickness = 1.dp,
                color = OutlineVariant.copy(alpha = 0.35f),
                modifier = Modifier.padding(bottom = 10.dp)
            )
        }

        LazyColumn(
            state = tocListState,
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            items(
                items = filteredChapters,
                key = { it.number }
            ) { chapter ->
                val isCurrent = chapter.number == currentChapterNumber
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .clickable { onSelectChapter(chapter.number) },
                    shape = RoundedCornerShape(10.dp),
                    color = if (isCurrent) PrimaryContainer.copy(alpha = 0.45f) else SurfaceContainerLow,
                    border = if (isCurrent) BorderStroke(1.dp, Primary.copy(alpha = 0.4f)) else null
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            text = "%02d".format(chapter.number),
                            style = MaterialTheme.typography.labelMedium.copy(
                                fontWeight = FontWeight.Bold,
                                fontSize = 12.sp
                            ),
                            color = if (isCurrent) Primary else OnSurfaceVariant
                        )
                        Text(
                            text = chapter.fullDisplayTitle,
                            style = MaterialTheme.typography.bodyMedium.copy(
                                fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Normal,
                                fontSize = 14.sp
                            ),
                            color = if (isCurrent) Primary else OnSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        if (cacheState.isVieNeuActive && chapter.number in cacheState.cachedChapterNumbers) {
                            Icon(
                                imageVector = Icons.Outlined.CheckCircle,
                                contentDescription = "Đã chuẩn bị sẵn",
                                tint = Primary,
                                modifier = Modifier.size(16.dp)
                            )
                            Box(
                                modifier = Modifier
                                    .size(28.dp)
                                    .clip(CircleShape)
                                    .clickable { onExportChapterAudio(chapter.number) },
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Download,
                                    contentDescription = "Xuất âm thanh chương (.wav)",
                                    tint = Primary,
                                    modifier = Modifier.size(17.dp)
                                )
                            }
                        }
                        if (isCurrent) {
                            Icon(
                                imageVector = Icons.Filled.PlayArrow,
                                contentDescription = "Chương đang đọc",
                                tint = Primary,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun VieNeuChapterCacheBanner(
    cacheState: ChapterAudioCacheState,
    onStartPreRender: () -> Unit,
    onCancelPreRender: () -> Unit,
    onExportCurrentChapter: () -> Unit,
    modifier: Modifier = Modifier
) {
    val isActionable = !cacheState.isBuffering && !cacheState.isPreRendering && !cacheState.isFullyCached
    val containerColor = when {
        cacheState.isFullyCached -> SurfaceContainerLowest.copy(alpha = 0.96f)
        cacheState.isBuffering || cacheState.isPreRendering -> SurfaceContainerLow.copy(alpha = 0.96f)
        else -> SurfaceContainerLowest.copy(alpha = 0.96f)
    }

    Surface(
        modifier = modifier
            .clip(RoundedCornerShape(999.dp))
            .then(
                if (isActionable) {
                    Modifier.clickable(onClick = onStartPreRender)
                } else {
                    Modifier
                }
            ),
        shape = RoundedCornerShape(999.dp),
        color = containerColor,
        border = BorderStroke(1.dp, OutlineVariant.copy(alpha = 0.55f)),
        shadowElevation = 2.dp
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            when {
                cacheState.isBuffering -> {
                    CircularProgressIndicator(
                        modifier = Modifier.size(14.dp),
                        strokeWidth = 2.dp,
                        color = Primary
                    )
                    Text(
                        text = "Đang đệm giọng VieNeu (${cacheState.cachedSentences}/${cacheState.totalSentences})...",
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Medium
                        ),
                        color = OnSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                cacheState.isPreRendering -> {
                    CircularProgressIndicator(
                        modifier = Modifier.size(14.dp),
                        strokeWidth = 2.dp,
                        color = Primary
                    )
                    val preRenderLabel = if (cacheState.batchPreRenderTargetCount > 1) {
                        "Đang chuẩn bị (${cacheState.batchPreRenderCompletedCount + 1}/${cacheState.batchPreRenderTargetCount}): ${cacheState.cachedSentences}/${cacheState.totalSentences}"
                    } else {
                        "Đang chuẩn bị chương: ${cacheState.cachedSentences}/${cacheState.totalSentences} (${cacheState.progressPercent}%)"
                    }
                    Text(
                        text = preRenderLabel,
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Medium
                        ),
                        color = OnSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "Dừng",
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Bold
                        ),
                        color = Primary,
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .clickable(onClick = onCancelPreRender)
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }

                cacheState.isFullyCached -> {
                    Icon(
                        imageVector = Icons.Outlined.CheckCircle,
                        contentDescription = null,
                        tint = Primary,
                        modifier = Modifier.size(15.dp)
                    )
                    Text(
                        text = "Chương đã sẵn sàng • 100%",
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Medium
                        ),
                        color = OnSurfaceVariant,
                        maxLines = 1
                    )
                    Text(
                        text = "Xuất .wav",
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Bold
                        ),
                        color = Primary,
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .clickable(onClick = onExportCurrentChapter)
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }

                else -> {
                    Icon(
                        imageVector = Icons.Outlined.GraphicEq,
                        contentDescription = null,
                        tint = Primary,
                        modifier = Modifier.size(15.dp)
                    )
                    val label = if (cacheState.cachedSentences > 0) {
                        "Đã đệm ${cacheState.cachedSentences}/${cacheState.totalSentences} câu • Tạo tiếp"
                    } else {
                        "Chuẩn bị trước chương này"
                    }
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold
                        ),
                        color = Primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@Preview(showBackground = true, widthDp = 390, heightDp = 844)
@Composable
private fun ReaderScreenPreview() {
    VietReaderTheme {
        ReaderScreen(
            uiState = ReaderUiState(),
            onBackClick = {},
            onModeChange = {},
            onSentenceClick = {},
            onTogglePlayPause = {},
            onPrevSentenceClick = {},
            onNextSentenceClick = {},
            onRewind15Click = {},
            onForward15Click = {},
            onSeekToSeconds = {},
            onCycleSpeedClick = {},
            onSelectVoice = {},
            onTocClick = {},
            onBookmarkClick = {},
            onToggleControlsCollapsed = {},
            onToggleOverflowMenu = {},
            onDismissOverflowMenu = {},
            onCycleSleepTimer = {},
            onToggleAutoScroll = {},
            onHighlightLevelChange = {}
        )
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
