package com.vietreader.tts.ui.voices

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.KeyboardArrowUp
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Translate
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.AlertDialog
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
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.vietreader.tts.domain.model.VoiceCategoryFilter
import com.vietreader.tts.domain.model.VoiceDownloadFilter
import com.vietreader.tts.domain.model.VoiceGenderFilter
import com.vietreader.tts.domain.model.VoiceGroup
import com.vietreader.tts.domain.model.VoiceInstallStatus
import com.vietreader.tts.domain.model.VoiceItem
import com.vietreader.tts.domain.model.VoiceRegionFilter
import com.vietreader.tts.domain.model.VoiceTuningSettings
import com.vietreader.tts.ui.components.AppBottomTab
import com.vietreader.tts.ui.components.AudioControllerBar
import com.vietreader.tts.ui.components.BottomNavBar
import com.vietreader.tts.ui.components.VoiceManagementTopBar
import com.vietreader.tts.ui.theme.Background
import com.vietreader.tts.ui.theme.ErrorColor
import com.vietreader.tts.ui.theme.OnPrimary
import com.vietreader.tts.ui.theme.OnSurface
import com.vietreader.tts.ui.theme.OnSurfaceVariant
import com.vietreader.tts.ui.theme.OutlineVariant
import com.vietreader.tts.ui.theme.Primary
import com.vietreader.tts.ui.theme.PrimaryContainer
import com.vietreader.tts.ui.theme.SurfaceContainer
import com.vietreader.tts.ui.theme.SurfaceContainerHigh
import com.vietreader.tts.ui.theme.SurfaceContainerLow
import com.vietreader.tts.ui.theme.SurfaceContainerLowest
import com.vietreader.tts.ui.theme.Tertiary
import com.vietreader.tts.ui.theme.VietReaderTheme
import kotlin.math.roundToInt

/**
 * Stateful Route for Voice Management Screen.
 */
@Composable
fun VoiceManagementRoute(
    viewModel: VoiceManagementViewModel = viewModel(),
    onNavigateToNowPlaying: () -> Unit = {},
    onNavigateToTab: (AppBottomTab) -> Unit = {}
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()

    DisposableEffect(Unit) {
        onDispose {
            viewModel.onStopPreview()
        }
    }

    VoiceManagementScreen(
        uiState = uiState,
        onSelectCategoryFilter = viewModel::onSelectCategoryFilter,
        onSelectDownloadFilter = viewModel::onSelectDownloadFilter,
        onSelectRegionFilter = viewModel::onSelectRegionFilter,
        onSelectGenderFilter = viewModel::onSelectGenderFilter,
        onSearchQueryChange = viewModel::onSearchQueryChange,
        onToggleGroupCollapsed = viewModel::onToggleGroupCollapsed,
        onClearAllFilters = viewModel::onClearAllFilters,
        onTogglePreviewVoice = viewModel::onTogglePreviewVoice,
        onUseVoiceNow = viewModel::onUseVoiceNow,
        onStartDownload = viewModel::onStartDownload,
        onTogglePauseDownload = viewModel::onTogglePauseDownload,
        onCancelDownload = viewModel::onCancelDownload,
        onRequestDeleteVoice = viewModel::onRequestDeleteVoice,
        onDismissDeleteDialog = viewModel::onDismissDeleteDialog,
        onConfirmDeleteVoice = viewModel::onConfirmDeleteVoice,
        onOpenTuningSheet = viewModel::onOpenTuningSheet,
        onDismissTuningSheet = viewModel::onDismissTuningSheet,
        onApplyTuningSettings = viewModel::onApplyTuningSettings,
        onPreviewTuningSettings = viewModel::onPreviewTuningSettings,
        onResetTuningSettings = viewModel::onResetTuningSettings,
        onTogglePlayPause = viewModel::onTogglePlayPause,
        onMiniPlayerClick = onNavigateToNowPlaying,
        onTabSelected = onNavigateToTab
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VoiceManagementScreen(
    uiState: VoiceManagementUiState,
    onSelectCategoryFilter: (VoiceCategoryFilter) -> Unit,
    onSelectDownloadFilter: (VoiceDownloadFilter) -> Unit,
    onSelectRegionFilter: (VoiceRegionFilter) -> Unit,
    onSelectGenderFilter: (VoiceGenderFilter) -> Unit,
    onSearchQueryChange: (String) -> Unit,
    onToggleGroupCollapsed: (VoiceGroup) -> Unit,
    onClearAllFilters: () -> Unit,
    onTogglePreviewVoice: (String) -> Unit,
    onUseVoiceNow: (String) -> Unit,
    onStartDownload: (String) -> Unit,
    onTogglePauseDownload: (String) -> Unit,
    onCancelDownload: (String) -> Unit,
    onRequestDeleteVoice: (VoiceItem) -> Unit,
    onDismissDeleteDialog: () -> Unit,
    onConfirmDeleteVoice: () -> Unit,
    onOpenTuningSheet: () -> Unit,
    onDismissTuningSheet: () -> Unit,
    onApplyTuningSettings: (VoiceTuningSettings) -> Unit,
    onResetTuningSettings: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onMiniPlayerClick: () -> Unit,
    onTabSelected: (AppBottomTab) -> Unit,
    modifier: Modifier = Modifier,
    onPreviewTuningSettings: (VoiceTuningSettings) -> Unit = {}
) {
    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = Background,
        topBar = {
            VoiceManagementTopBar(
                onOpenTuningSheet = onOpenTuningSheet
            )
        },
        bottomBar = {
            Column(modifier = Modifier.fillMaxWidth()) {
                if (uiState.playbackState != null && uiState.playbackState.bookId.isNotBlank()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp)
                            .padding(bottom = 10.dp)
                    ) {
                        AudioControllerBar(
                            playbackState = uiState.playbackState,
                            onTogglePlayPause = onTogglePlayPause,
                            onBarClick = onMiniPlayerClick
                        )
                    }
                }

                BottomNavBar(
                    selectedTab = AppBottomTab.VOICES,
                    onTabSelected = onTabSelected
                )
            }
        }
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = 10.dp,
                bottom = 28.dp
            ),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // 1. Pinned Active Voice & Tuning Hero Card
            item(key = "active_voice_hero") {
                ActiveVoiceHeroCard(
                    activeVoice = uiState.activeVoice,
                    tuningSettings = uiState.tuningSettings,
                    usedStorageMb = uiState.usedStorageMb,
                    statusSummary = uiState.freeStorageLabel,
                    isPreviewPlaying = uiState.activeVoice != null &&
                        uiState.previewingVoiceId == uiState.activeVoice.id,
                    onPreviewActive = {
                        uiState.activeVoice?.let { onTogglePreviewVoice(it.id) }
                    },
                    onOpenTuningSheet = onOpenTuningSheet
                )
            }

            // 2. Search Bar
            item(key = "voice_search") {
                VoiceSearchBar(
                    query = uiState.searchQuery,
                    onQueryChange = onSearchQueryChange
                )
            }

            // 3. Category Tabs (Tất cả | VieNeu Song ngữ | AI Tiêu chuẩn | Hệ thống)
            item(key = "category_tabs") {
                LazyRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(VoiceCategoryFilter.entries, key = { it.name }) { category ->
                        val selected = uiState.selectedCategoryFilter == category
                        Surface(
                            modifier = Modifier
                                .height(34.dp)
                                .clip(CircleShape)
                                .clickable { onSelectCategoryFilter(category) },
                            shape = CircleShape,
                            color = if (selected) Primary else SurfaceContainer,
                            border = if (selected) null else BorderStroke(
                                1.dp,
                                OutlineVariant.copy(alpha = 0.35f)
                            )
                        ) {
                            Box(
                                modifier = Modifier.padding(horizontal = 14.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = category.label,
                                    style = MaterialTheme.typography.labelMedium.copy(
                                        fontSize = 12.sp,
                                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium
                                    ),
                                    color = if (selected) OnPrimary else OnSurface
                                )
                            }
                        }
                    }
                }
            }

            // 4. Compact Attribute Quick Filters (Trạng thái • Vùng miền • Giọng)
            item(key = "attribute_filters") {
                LazyRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    item(key = "filter_downloaded") {
                        QuickToggleChip(
                            label = "Đã tải",
                            selected = uiState.selectedDownloadFilter == VoiceDownloadFilter.DOWNLOADED,
                            onClick = {
                                val next = if (uiState.selectedDownloadFilter == VoiceDownloadFilter.DOWNLOADED) {
                                    VoiceDownloadFilter.ALL
                                } else {
                                    VoiceDownloadFilter.DOWNLOADED
                                }
                                onSelectDownloadFilter(next)
                            }
                        )
                    }
                    item(key = "filter_not_downloaded") {
                        QuickToggleChip(
                            label = "Chưa tải",
                            selected = uiState.selectedDownloadFilter == VoiceDownloadFilter.NOT_DOWNLOADED,
                            onClick = {
                                val next = if (uiState.selectedDownloadFilter == VoiceDownloadFilter.NOT_DOWNLOADED) {
                                    VoiceDownloadFilter.ALL
                                } else {
                                    VoiceDownloadFilter.NOT_DOWNLOADED
                                }
                                onSelectDownloadFilter(next)
                            }
                        )
                    }
                    item(key = "filter_region_north") {
                        QuickToggleChip(
                            label = "Miền Bắc",
                            selected = uiState.selectedRegionFilter == VoiceRegionFilter.NORTH,
                            onClick = { onSelectRegionFilter(VoiceRegionFilter.NORTH) }
                        )
                    }
                    item(key = "filter_region_center") {
                        QuickToggleChip(
                            label = "Miền Trung",
                            selected = uiState.selectedRegionFilter == VoiceRegionFilter.CENTER,
                            onClick = { onSelectRegionFilter(VoiceRegionFilter.CENTER) }
                        )
                    }
                    item(key = "filter_region_south") {
                        QuickToggleChip(
                            label = "Miền Nam",
                            selected = uiState.selectedRegionFilter == VoiceRegionFilter.SOUTH,
                            onClick = { onSelectRegionFilter(VoiceRegionFilter.SOUTH) }
                        )
                    }
                    item(key = "filter_gender_female") {
                        QuickToggleChip(
                            label = "Giọng Nữ",
                            selected = uiState.selectedGenderFilter == VoiceGenderFilter.FEMALE,
                            onClick = { onSelectGenderFilter(VoiceGenderFilter.FEMALE) }
                        )
                    }
                    item(key = "filter_gender_male") {
                        QuickToggleChip(
                            label = "Giọng Nam",
                            selected = uiState.selectedGenderFilter == VoiceGenderFilter.MALE,
                            onClick = { onSelectGenderFilter(VoiceGenderFilter.MALE) }
                        )
                    }
                }
            }

            // 5. Grouped & Collapsible Voice List
            if (uiState.groupedVoices.isEmpty()) {
                item(key = "empty_voices") {
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 6.dp),
                        shape = RoundedCornerShape(16.dp),
                        color = SurfaceContainerLowest,
                        border = BorderStroke(1.dp, OutlineVariant.copy(alpha = 0.35f))
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(20.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = "Không tìm thấy giọng đọc phù hợp",
                                style = MaterialTheme.typography.titleMedium.copy(
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.SemiBold
                                ),
                                color = OnSurface
                            )
                            Text(
                                text = "Thử bỏ bớt bộ lọc vùng miền, giới tính hoặc từ khóa tìm kiếm.",
                                style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                                color = OnSurfaceVariant
                            )
                            Surface(
                                modifier = Modifier
                                    .padding(top = 4.dp)
                                    .height(34.dp)
                                    .clip(CircleShape)
                                    .clickable(onClick = onClearAllFilters),
                                shape = CircleShape,
                                color = PrimaryContainer.copy(alpha = 0.16f)
                            ) {
                                Box(
                                    modifier = Modifier.padding(horizontal = 16.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = "Xóa bộ lọc",
                                        style = MaterialTheme.typography.labelMedium.copy(
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.SemiBold
                                        ),
                                        color = Primary
                                    )
                                }
                            }
                        }
                    }
                }
            } else {
                uiState.groupedVoices.forEach { (group, voices) ->
                    val isCollapsed = group in uiState.collapsedGroups
                    val sharedRep = voices.firstOrNull { it.sharedPackageId != null }
                    val allSharedVoicesDownloaded = voices.isNotEmpty() &&
                        voices.any { it.sharedPackageId != null } &&
                        voices.filter { it.sharedPackageId != null }.all {
                            it.installStatus == VoiceInstallStatus.DOWNLOADED ||
                                it.installStatus == VoiceInstallStatus.ACTIVE_DEFAULT
                        }

                    item(key = "header_${group.name}") {
                        CollapsibleGroupHeader(
                            group = group,
                            count = voices.size,
                            isCollapsed = isCollapsed,
                            sharedPackageVoice = if (allSharedVoicesDownloaded) sharedRep else null,
                            onToggleExpand = { onToggleGroupCollapsed(group) },
                            onDeleteSharedPackage = {
                                if (sharedRep != null) onRequestDeleteVoice(sharedRep)
                            },
                            modifier = Modifier.padding(top = 6.dp)
                        )
                    }

                    if (!isCollapsed) {
                        // Show ONE unified download/progress banner for shared packages not yet installed
                        val sharedNeedsDownload = voices.firstOrNull {
                            it.sharedPackageId != null && (
                                it.installStatus == VoiceInstallStatus.NOT_DOWNLOADED ||
                                    it.installStatus == VoiceInstallStatus.DOWNLOADING
                                )
                        }
                        if (sharedNeedsDownload != null) {
                            item(key = "shared_pkg_${group.name}_${sharedNeedsDownload.sharedPackageId}") {
                                SharedPackageBannerCard(
                                    representative = sharedNeedsDownload,
                                    voiceCount = voices.count {
                                        it.sharedPackageId == sharedNeedsDownload.sharedPackageId
                                    },
                                    onStartDownload = { onStartDownload(sharedNeedsDownload.id) },
                                    onTogglePauseDownload = { onTogglePauseDownload(sharedNeedsDownload.id) },
                                    onCancelDownload = { onCancelDownload(sharedNeedsDownload.id) }
                                )
                            }
                        }

                        items(
                            items = voices,
                            key = { it.id }
                        ) { voice ->
                            CompactVoiceCard(
                                voice = voice,
                                isPreviewPlaying = uiState.previewingVoiceId == voice.id,
                                onTogglePreview = { onTogglePreviewVoice(voice.id) },
                                onUseNow = { onUseVoiceNow(voice.id) },
                                onStartDownload = { onStartDownload(voice.id) },
                                onTogglePauseDownload = { onTogglePauseDownload(voice.id) },
                                onCancelDownload = { onCancelDownload(voice.id) },
                                onDeleteVoice = { onRequestDeleteVoice(voice) }
                            )
                        }
                    }
                }
            }
        }
    }

    // Voice Tuning Modal Bottom Sheet
    if (uiState.isTuningSheetVisible) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = onDismissTuningSheet,
            sheetState = sheetState,
            containerColor = SurfaceContainerLowest,
            shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)
        ) {
            VoiceTuningSheetContent(
                initialSettings = uiState.tuningSettings,
                isPreviewPlaying = uiState.previewingVoiceId == "tuning_preview",
                onPreview = onPreviewTuningSettings,
                onApply = onApplyTuningSettings,
                onReset = onResetTuningSettings,
                onClose = onDismissTuningSheet
            )
        }
    }

    // Delete Confirmation Dialog
    val pendingDelete = uiState.voicePendingDelete
    if (pendingDelete != null) {
        AlertDialog(
            onDismissRequest = onDismissDeleteDialog,
            containerColor = SurfaceContainerLowest,
            title = {
                Text(
                    text = "Thu hồi bộ nhớ giọng đọc",
                    style = MaterialTheme.typography.headlineSmall.copy(
                        fontSize = 17.sp,
                        fontWeight = FontWeight.SemiBold
                    ),
                    color = OnSurface
                )
            },
            text = {
                Text(
                    text = if (pendingDelete.sharedPackageId != null) {
                        "Xóa gói dùng chung (${pendingDelete.sizeMb} MB) chứa giọng ${pendingDelete.name}? Bạn có thể tải lại bất cứ lúc nào."
                    } else {
                        "Xóa dữ liệu tải về (${pendingDelete.sizeMb} MB) cho giọng đọc ${pendingDelete.name}?"
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = OnSurfaceVariant
                )
            },
            confirmButton = {
                TextButton(onClick = onConfirmDeleteVoice) {
                    Text(
                        text = "Xóa tải về",
                        color = ErrorColor,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = onDismissDeleteDialog) {
                    Text(
                        text = "Hủy",
                        color = OnSurfaceVariant
                    )
                }
            }
        )
    }
}

@Composable
private fun ActiveVoiceHeroCard(
    activeVoice: VoiceItem?,
    tuningSettings: VoiceTuningSettings,
    usedStorageMb: Int,
    statusSummary: String,
    isPreviewPlaying: Boolean,
    onPreviewActive: () -> Unit,
    onOpenTuningSheet: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = SurfaceContainerLowest,
        border = BorderStroke(1.dp, Primary.copy(alpha = 0.28f)),
        shadowElevation = 1.dp
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(PrimaryContainer.copy(alpha = 0.18f)),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = activeVoice?.initials ?: "AI",
                        style = MaterialTheme.typography.titleSmall.copy(
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold
                        ),
                        color = Primary
                    )
                }

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "GIỌNG ĐỌC ĐANG DÙNG",
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 0.6.sp
                        ),
                        color = Primary
                    )
                    Text(
                        text = activeVoice?.name ?: "Chưa chọn giọng",
                        style = MaterialTheme.typography.titleMedium.copy(
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold
                        ),
                        color = OnSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (activeVoice != null) {
                        val subtitle = buildList {
                            if (activeVoice.region.isNotBlank()) add(activeVoice.region)
                            if (activeVoice.gender.isNotBlank()) add(activeVoice.gender)
                            add(if (activeVoice.isAiVoice) "AI Ngoại tuyến" else "Hệ thống")
                        }.joinToString(" • ")
                        Text(
                            text = subtitle,
                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                            color = OnSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                if (activeVoice != null) {
                    Surface(
                        modifier = Modifier
                            .height(34.dp)
                            .clip(CircleShape)
                            .clickable(onClick = onPreviewActive),
                        shape = CircleShape,
                        color = if (isPreviewPlaying) Primary else PrimaryContainer.copy(alpha = 0.16f)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                imageVector = if (isPreviewPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                                contentDescription = if (isPreviewPlaying) "Dừng nghe thử" else "Nghe thử",
                                tint = if (isPreviewPlaying) OnPrimary else Primary,
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                text = if (isPreviewPlaying) "Dừng" else "Nghe thử",
                                style = MaterialTheme.typography.labelMedium.copy(
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold
                                ),
                                color = if (isPreviewPlaying) OnPrimary else Primary
                            )
                        }
                    }
                }
            }

            HorizontalDivider(thickness = 1.dp, color = SurfaceContainer)

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    modifier = Modifier
                        .clip(CircleShape)
                        .clickable(onClick = onOpenTuningSheet),
                    shape = CircleShape,
                    color = SurfaceContainer
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Tune,
                            contentDescription = null,
                            tint = Primary,
                            modifier = Modifier.size(14.dp)
                        )
                        val pitchText = if (tuningSettings.pitch >= 0) "+${tuningSettings.pitch}" else "${tuningSettings.pitch}"
                        Text(
                            text = "${"%.2fx".format(tuningSettings.speed)} • Cao $pitchText • Nghỉ ${"%.1fs".format(tuningSettings.sentencePauseSeconds)}",
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium
                            ),
                            color = OnSurface
                        )
                    }
                }

                Text(
                    text = if (usedStorageMb > 0) "$usedStorageMb MB • $statusSummary" else statusSummary,
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                    color = Tertiary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun VoiceSearchBar(
    query: String,
    onQueryChange: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .height(42.dp),
        shape = RoundedCornerShape(12.dp),
        color = SurfaceContainerLow,
        border = BorderStroke(1.dp, OutlineVariant.copy(alpha = 0.35f))
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = Icons.Outlined.Search,
                contentDescription = null,
                tint = OnSurfaceVariant,
                modifier = Modifier.size(18.dp)
            )
            Box(
                modifier = Modifier.weight(1f),
                contentAlignment = Alignment.CenterStart
            ) {
                if (query.isEmpty()) {
                    Text(
                        text = "Tìm tên giọng (vd: Hải Đăng, Ngọc Huyền)...",
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp),
                        color = OnSurfaceVariant.copy(alpha = 0.7f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                BasicTextField(
                    value = query,
                    onValueChange = onQueryChange,
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodySmall.copy(
                        fontSize = 13.sp,
                        color = OnSurface
                    ),
                    cursorBrush = SolidColor(Primary),
                    modifier = Modifier.fillMaxWidth()
                )
            }
            if (query.isNotEmpty()) {
                Box(
                    modifier = Modifier
                        .size(26.dp)
                        .clip(CircleShape)
                        .clickable { onQueryChange("") },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Close,
                        contentDescription = "Xóa tìm kiếm",
                        tint = OnSurfaceVariant,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun QuickToggleChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier
            .height(30.dp)
            .clip(CircleShape)
            .clickable(onClick = onClick),
        shape = CircleShape,
        color = if (selected) PrimaryContainer.copy(alpha = 0.22f) else SurfaceContainerLowest,
        border = BorderStroke(
            1.dp,
            if (selected) Primary.copy(alpha = 0.65f) else OutlineVariant.copy(alpha = 0.45f)
        )
    ) {
        Box(
            modifier = Modifier.padding(horizontal = 11.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall.copy(
                    fontSize = 11.sp,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium
                ),
                color = if (selected) Primary else OnSurfaceVariant
            )
        }
    }
}

@Composable
private fun CollapsibleGroupHeader(
    group: VoiceGroup,
    count: Int,
    isCollapsed: Boolean,
    sharedPackageVoice: VoiceItem?,
    onToggleExpand: () -> Unit,
    onDeleteSharedPackage: () -> Unit,
    modifier: Modifier = Modifier
) {
    val groupIcon = when (group) {
        VoiceGroup.VIENEU_BILINGUAL -> Icons.Outlined.GraphicEq
        VoiceGroup.AI_HIGH_QUALITY -> Icons.Outlined.AutoAwesome
        VoiceGroup.ENGLISH_HELPER -> Icons.Outlined.Translate
        VoiceGroup.SYSTEM -> Icons.Outlined.Memory
    }
    val accentColor = when (group) {
        VoiceGroup.VIENEU_BILINGUAL, VoiceGroup.AI_HIGH_QUALITY -> Primary
        VoiceGroup.ENGLISH_HELPER -> Tertiary
        VoiceGroup.SYSTEM -> OnSurfaceVariant
    }

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onToggleExpand),
        shape = RoundedCornerShape(12.dp),
        color = SurfaceContainer.copy(alpha = 0.7f)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(28.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(accentColor.copy(alpha = 0.14f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = groupIcon,
                    contentDescription = null,
                    tint = accentColor,
                    modifier = Modifier.size(16.dp)
                )
            }

            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = group.title,
                        style = MaterialTheme.typography.titleSmall.copy(
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold
                        ),
                        color = OnSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "($count)",
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium
                        ),
                        color = OnSurfaceVariant
                    )
                }
                Text(
                    text = group.subtitle,
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                    color = OnSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            if (sharedPackageVoice != null) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(Tertiary.copy(alpha = 0.12f))
                            .padding(horizontal = 8.dp, vertical = 3.dp)
                    ) {
                        Text(
                            text = "${sharedPackageVoice.sizeMb} MB",
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontSize = 10.sp,
                                fontWeight = FontWeight.SemiBold
                            ),
                            color = Tertiary
                        )
                    }
                    Box(
                        modifier = Modifier
                            .size(28.dp)
                            .clip(CircleShape)
                            .clickable(onClick = onDeleteSharedPackage),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.DeleteOutline,
                            contentDescription = "Xóa gói giọng",
                            tint = OnSurfaceVariant,
                            modifier = Modifier.size(17.dp)
                        )
                    }
                }
            }

            Icon(
                imageVector = if (isCollapsed) {
                    Icons.Outlined.KeyboardArrowDown
                } else {
                    Icons.Outlined.KeyboardArrowUp
                },
                contentDescription = if (isCollapsed) "Mở rộng" else "Thu gọn",
                tint = OnSurfaceVariant,
                modifier = Modifier.size(20.dp)
            )
        }
    }
}

@Composable
private fun SharedPackageBannerCard(
    representative: VoiceItem,
    voiceCount: Int,
    onStartDownload: () -> Unit,
    onTogglePauseDownload: () -> Unit,
    onCancelDownload: () -> Unit,
    modifier: Modifier = Modifier
) {
    val isDownloading = representative.installStatus == VoiceInstallStatus.DOWNLOADING
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = PrimaryContainer.copy(alpha = 0.10f),
        border = BorderStroke(1.dp, Primary.copy(alpha = 0.30f))
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (isDownloading) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = if (representative.isDownloadPaused) {
                            "Tạm dừng tải gói ($voiceCount giọng)"
                        } else {
                            "Đang tải gói ($voiceCount giọng)..."
                        },
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold
                        ),
                        color = Primary
                    )
                    Text(
                        text = representative.downloadedMbFormatted,
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp
                        ),
                        color = Primary
                    )
                }

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(6.dp)
                        .clip(CircleShape)
                        .background(SurfaceContainerHigh)
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxHeight()
                            .fillMaxWidth((representative.downloadProgressPercent / 100f).coerceIn(0f, 1f))
                            .clip(CircleShape)
                            .background(Primary)
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    SmallPillButton(
                        icon = if (representative.isDownloadPaused) Icons.Outlined.PlayArrow else Icons.Outlined.Pause,
                        label = if (representative.isDownloadPaused) "Tiếp tục" else "Tạm dừng",
                        onClick = onTogglePauseDownload
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    SmallPillButton(
                        icon = Icons.Outlined.Close,
                        label = "Hủy",
                        onClick = onCancelDownload
                    )
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .padding(end = 10.dp)
                    ) {
                        Text(
                            text = "Tải 1 lần để mở khóa toàn bộ $voiceCount giọng",
                            style = MaterialTheme.typography.labelMedium.copy(
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold
                            ),
                            color = OnSurface
                        )
                        Text(
                            text = "Chạy 100% ngoại tuyến • Dung lượng ${representative.sizeMb} MB",
                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                            color = OnSurfaceVariant
                        )
                    }

                    Surface(
                        modifier = Modifier
                            .height(34.dp)
                            .clip(CircleShape)
                            .clickable(onClick = onStartDownload),
                        shape = CircleShape,
                        color = Primary
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Download,
                                contentDescription = null,
                                tint = OnPrimary,
                                modifier = Modifier.size(15.dp)
                            )
                            Text(
                                text = "Tải gói ${representative.sizeMb} MB",
                                style = MaterialTheme.typography.labelMedium.copy(
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold
                                ),
                                color = OnPrimary
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CompactVoiceCard(
    voice: VoiceItem,
    isPreviewPlaying: Boolean,
    onTogglePreview: () -> Unit,
    onUseNow: () -> Unit,
    onStartDownload: () -> Unit,
    onTogglePauseDownload: () -> Unit,
    onCancelDownload: () -> Unit,
    onDeleteVoice: () -> Unit,
    modifier: Modifier = Modifier
) {
    val isActiveDefault = voice.installStatus == VoiceInstallStatus.ACTIVE_DEFAULT
    val isDownloaded = voice.installStatus == VoiceInstallStatus.DOWNLOADED
    val isDownloading = voice.installStatus == VoiceInstallStatus.DOWNLOADING
    val isShared = voice.sharedPackageId != null
    val displayName = remember(voice.name) {
        voice.name.removeSuffix(" (VieNeu)")
    }
    val compactMeta = remember(voice) {
        buildList {
            if (voice.region.isNotBlank()) add(voice.region)
            if (voice.gender.isNotBlank()) add(voice.gender)
            when (voice.group) {
                VoiceGroup.VIENEU_BILINGUAL -> {
                    val style = voice.qualityLabel.substringAfterLast("•").trim()
                    if (style.isNotBlank()) add(style)
                }
                VoiceGroup.AI_HIGH_QUALITY -> {
                    if (voice.sharedPackageId != null) add("Piper v3") else add("${voice.sizeMb} MB")
                }
                VoiceGroup.ENGLISH_HELPER -> add("${voice.sizeMb} MB")
                VoiceGroup.SYSTEM -> add("Có sẵn")
            }
        }.joinToString(" • ")
    }

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .clickable(enabled = isDownloaded && voice.group != VoiceGroup.ENGLISH_HELPER) {
                onUseNow()
            },
        shape = RoundedCornerShape(14.dp),
        color = SurfaceContainerLowest,
        border = BorderStroke(
            width = if (isActiveDefault) 1.5.dp else 1.dp,
            color = if (isActiveDefault) Primary.copy(alpha = 0.55f) else OutlineVariant.copy(alpha = 0.32f)
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                // Monogram avatar
                Box(
                    modifier = Modifier
                        .size(38.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(
                            when {
                                isActiveDefault -> PrimaryContainer.copy(alpha = 0.20f)
                                isDownloaded -> SurfaceContainerHigh
                                else -> SurfaceContainer
                            }
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = voice.initials,
                        style = MaterialTheme.typography.labelLarge.copy(
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold
                        ),
                        color = if (isActiveDefault) Primary else OnSurfaceVariant
                    )
                }

                // Name + compact single-line metadata
                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = displayName,
                            style = MaterialTheme.typography.titleSmall.copy(
                                fontSize = 14.sp,
                                fontWeight = if (isActiveDefault) FontWeight.Bold else FontWeight.SemiBold
                            ),
                            color = OnSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        if (isActiveDefault) {
                            Box(
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .background(PrimaryContainer.copy(alpha = 0.18f))
                                    .padding(horizontal = 7.dp, vertical = 2.dp)
                            ) {
                                Text(
                                    text = "Đang dùng",
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.SemiBold
                                    ),
                                    color = Primary
                                )
                            }
                        }
                    }
                    Text(
                        text = compactMeta,
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.5.sp),
                        color = OnSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                // Right actions
                when (voice.installStatus) {
                    VoiceInstallStatus.ACTIVE_DEFAULT -> {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            CompactPreviewButton(
                                isPlaying = isPreviewPlaying,
                                onClick = onTogglePreview
                            )
                            Icon(
                                imageVector = Icons.Filled.CheckCircle,
                                contentDescription = "Đang dùng",
                                tint = Primary,
                                modifier = Modifier.size(22.dp)
                            )
                            if (!isShared && voice.group != VoiceGroup.SYSTEM) {
                                CompactDeleteButton(onClick = onDeleteVoice)
                            }
                        }
                    }

                    VoiceInstallStatus.DOWNLOADED -> {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            CompactPreviewButton(
                                isPlaying = isPreviewPlaying,
                                onClick = onTogglePreview
                            )
                            if (voice.group == VoiceGroup.ENGLISH_HELPER) {
                                Box(
                                    modifier = Modifier
                                        .clip(CircleShape)
                                        .background(Tertiary.copy(alpha = 0.12f))
                                        .padding(horizontal = 9.dp, vertical = 5.dp)
                                ) {
                                    Text(
                                        text = "Bổ trợ",
                                        style = MaterialTheme.typography.labelSmall.copy(
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.SemiBold
                                        ),
                                        color = Tertiary
                                    )
                                }
                            } else {
                                Surface(
                                    modifier = Modifier
                                        .height(30.dp)
                                        .clip(CircleShape)
                                        .clickable(onClick = onUseNow),
                                    shape = CircleShape,
                                    color = PrimaryContainer.copy(alpha = 0.16f)
                                ) {
                                    Box(
                                        modifier = Modifier.padding(horizontal = 11.dp),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            text = "Chọn",
                                            style = MaterialTheme.typography.labelMedium.copy(
                                                fontSize = 11.5.sp,
                                                fontWeight = FontWeight.SemiBold
                                            ),
                                            color = Primary
                                        )
                                    }
                                }
                            }
                            if (!isShared && voice.group != VoiceGroup.SYSTEM) {
                                CompactDeleteButton(onClick = onDeleteVoice)
                            }
                        }
                    }

                    VoiceInstallStatus.DOWNLOADING -> {
                        Text(
                            text = if (voice.isDownloadPaused) "Tạm dừng" else "${voice.downloadProgressPercent}%",
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontFamily = FontFamily.Monospace,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold
                            ),
                            color = Primary
                        )
                    }

                    VoiceInstallStatus.NOT_DOWNLOADED -> {
                        if (isShared) {
                            Box(
                                modifier = Modifier
                                    .size(32.dp)
                                    .clip(CircleShape)
                                    .background(SurfaceContainer)
                                    .clickable(onClick = onStartDownload),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Download,
                                    contentDescription = "Tải gói giọng",
                                    tint = Primary,
                                    modifier = Modifier.size(17.dp)
                                )
                            }
                        } else {
                            Surface(
                                modifier = Modifier
                                    .height(30.dp)
                                    .clip(CircleShape)
                                    .clickable(onClick = onStartDownload),
                                shape = CircleShape,
                                color = Primary
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.Download,
                                        contentDescription = null,
                                        tint = OnPrimary,
                                        modifier = Modifier.size(14.dp)
                                    )
                                    Text(
                                        text = "${voice.sizeMb} MB",
                                        style = MaterialTheme.typography.labelSmall.copy(
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.SemiBold
                                        ),
                                        color = OnPrimary
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Inline progress bar only for standalone (non-shared) downloading voices
            AnimatedVisibility(
                visible = isDownloading && !isShared,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut()
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(5.dp)
                            .clip(CircleShape)
                            .background(SurfaceContainer)
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxHeight()
                                .fillMaxWidth((voice.downloadProgressPercent / 100f).coerceIn(0f, 1f))
                                .clip(CircleShape)
                                .background(Primary)
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = voice.downloadedMbFormatted,
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontFamily = FontFamily.Monospace,
                                fontSize = 10.5.sp
                            ),
                            color = OnSurfaceVariant
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            SmallPillButton(
                                icon = if (voice.isDownloadPaused) Icons.Outlined.PlayArrow else Icons.Outlined.Pause,
                                label = if (voice.isDownloadPaused) "Tiếp tục" else "Tạm dừng",
                                onClick = onTogglePauseDownload
                            )
                            SmallPillButton(
                                icon = Icons.Outlined.Close,
                                label = "Hủy",
                                onClick = onCancelDownload
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CompactPreviewButton(
    isPlaying: Boolean,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .size(32.dp)
            .clip(CircleShape)
            .background(if (isPlaying) Primary else SurfaceContainer)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = if (isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
            contentDescription = if (isPlaying) "Dừng nghe thử" else "Nghe thử",
            tint = if (isPlaying) OnPrimary else Primary,
            modifier = Modifier.size(17.dp)
        )
    }
}

@Composable
private fun CompactDeleteButton(
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .size(30.dp)
            .clip(CircleShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = Icons.Outlined.DeleteOutline,
            contentDescription = "Xóa tải về",
            tint = OnSurfaceVariant,
            modifier = Modifier.size(17.dp)
        )
    }
}

@Composable
private fun SmallPillButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    onClick: () -> Unit
) {
    Surface(
        modifier = Modifier
            .height(26.dp)
            .clip(CircleShape)
            .clickable(onClick = onClick),
        shape = CircleShape,
        color = SurfaceContainerLowest,
        border = BorderStroke(1.dp, OutlineVariant.copy(alpha = 0.35f))
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = OnSurfaceVariant,
                modifier = Modifier.size(13.dp)
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.5.sp),
                color = OnSurfaceVariant
            )
        }
    }
}

@Composable
private fun VoiceTuningSheetContent(
    initialSettings: VoiceTuningSettings,
    isPreviewPlaying: Boolean,
    onPreview: (VoiceTuningSettings) -> Unit,
    onApply: (VoiceTuningSettings) -> Unit,
    onReset: () -> Unit,
    onClose: () -> Unit
) {
    var speed by remember(initialSettings) { mutableFloatStateOf(initialSettings.speed) }
    var pitch by remember(initialSettings) { mutableIntStateOf(initialSettings.pitch) }
    var pauseSec by remember(initialSettings) { mutableFloatStateOf(initialSettings.sentencePauseSeconds) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp)
            .padding(bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column {
                Text(
                    text = "Tinh chỉnh giọng đọc",
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold
                    ),
                    color = OnSurface
                )
                Text(
                    text = "Áp dụng cho giọng đang phát",
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                    color = OnSurfaceVariant
                )
            }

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

        HorizontalDivider(color = SurfaceContainer)

        // 1. Speed Slider (0.75x - 2.0x)
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Tốc độ đọc (Speed)",
                    style = MaterialTheme.typography.labelLarge.copy(
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium
                    ),
                    color = OnSurface
                )
                Text(
                    text = "%.2fx".format(speed),
                    style = MaterialTheme.typography.labelLarge.copy(
                        fontFamily = FontFamily.Monospace,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold
                    ),
                    color = Primary
                )
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "0.75x",
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                    color = OnSurfaceVariant
                )
                Slider(
                    value = speed,
                    onValueChange = { raw ->
                        speed = ((raw * 20f).roundToInt() / 20f).coerceIn(0.75f, 2.0f)
                    },
                    valueRange = 0.75f..2.0f,
                    colors = SliderDefaults.colors(
                        thumbColor = Primary,
                        activeTrackColor = Primary,
                        inactiveTrackColor = SurfaceContainerHigh
                    ),
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = "2.0x",
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                    color = OnSurfaceVariant
                )
            }
        }

        // 2. Pitch Slider (-4 to +4)
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            val pitchLabel = when {
                pitch == 0 -> "+0 (Tự nhiên)"
                pitch > 0 -> "+$pitch"
                else -> "$pitch"
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Cao độ (Pitch)",
                    style = MaterialTheme.typography.labelLarge.copy(
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium
                    ),
                    color = OnSurface
                )
                Text(
                    text = pitchLabel,
                    style = MaterialTheme.typography.labelLarge.copy(
                        fontFamily = FontFamily.Monospace,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold
                    ),
                    color = Primary
                )
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "Trầm",
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                    color = OnSurfaceVariant
                )
                Slider(
                    value = pitch.toFloat(),
                    onValueChange = { pitch = it.roundToInt().coerceIn(-4, 4) },
                    valueRange = -4f..4f,
                    steps = 7,
                    colors = SliderDefaults.colors(
                        thumbColor = Primary,
                        activeTrackColor = Primary,
                        inactiveTrackColor = SurfaceContainerHigh
                    ),
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = "Bổng",
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                    color = OnSurfaceVariant
                )
            }
        }

        // 3. Sentence Pause Slider (0.1s - 1.0s)
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Ngắt nghỉ chuyển đoạn",
                    style = MaterialTheme.typography.labelLarge.copy(
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium
                    ),
                    color = OnSurface
                )
                Text(
                    text = "%.2fs".format(pauseSec),
                    style = MaterialTheme.typography.labelLarge.copy(
                        fontFamily = FontFamily.Monospace,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold
                    ),
                    color = Primary
                )
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "0.1s",
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                    color = OnSurfaceVariant
                )
                Slider(
                    value = pauseSec,
                    onValueChange = { raw ->
                        pauseSec = ((raw * 20f).roundToInt() / 20f).coerceIn(0.1f, 1.0f)
                    },
                    valueRange = 0.1f..1.0f,
                    colors = SliderDefaults.colors(
                        thumbColor = Primary,
                        activeTrackColor = Primary,
                        inactiveTrackColor = SurfaceContainerHigh
                    ),
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = "1.0s",
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                    color = OnSurfaceVariant
                )
            }
        }

        // Live Preview Button
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .height(38.dp)
                .clip(CircleShape)
                .clickable {
                    onPreview(
                        VoiceTuningSettings(
                            speed = speed,
                            pitch = pitch,
                            sentencePauseSeconds = pauseSec
                        )
                    )
                },
            shape = CircleShape,
            color = if (isPreviewPlaying) PrimaryContainer.copy(alpha = 0.18f) else SurfaceContainer,
            border = BorderStroke(1.dp, if (isPreviewPlaying) Primary else OutlineVariant.copy(alpha = 0.35f))
        ) {
            Row(
                modifier = Modifier.fillMaxSize(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center
            ) {
                Icon(
                    imageVector = if (isPreviewPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                    contentDescription = null,
                    tint = Primary,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = if (isPreviewPlaying) "Đang phát mẫu thử..." else "Nghe thử cấu hình hiện tại",
                    style = MaterialTheme.typography.labelLarge.copy(
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold
                    ),
                    color = Primary
                )
            }
        }

        // Action Buttons (Mặc định | Áp dụng)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Surface(
                modifier = Modifier
                    .weight(1f)
                    .height(44.dp)
                    .clip(CircleShape)
                    .clickable(onClick = onReset),
                shape = CircleShape,
                color = SurfaceContainer
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Text(
                        text = "Mặc định",
                        style = MaterialTheme.typography.labelLarge.copy(
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium
                        ),
                        color = OnSurface
                    )
                }
            }

            Surface(
                modifier = Modifier
                    .weight(1f)
                    .height(44.dp)
                    .clip(CircleShape)
                    .clickable {
                        onApply(
                            VoiceTuningSettings(
                                speed = speed,
                                pitch = pitch,
                                sentencePauseSeconds = pauseSec
                            )
                        )
                    },
                shape = CircleShape,
                color = Primary,
                shadowElevation = 1.dp
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Text(
                        text = "Áp dụng",
                        style = MaterialTheme.typography.labelLarge.copy(
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium
                        ),
                        color = OnPrimary
                    )
                }
            }
        }
    }
}

@Preview(showBackground = true, widthDp = 390, heightDp = 844)
@Composable
private fun VoiceManagementScreenPreview() {
    VietReaderTheme {
        VoiceManagementScreen(
            uiState = VoiceManagementUiState(),
            onSelectCategoryFilter = {},
            onSelectDownloadFilter = {},
            onSelectRegionFilter = {},
            onSelectGenderFilter = {},
            onSearchQueryChange = {},
            onToggleGroupCollapsed = {},
            onClearAllFilters = {},
            onTogglePreviewVoice = {},
            onUseVoiceNow = {},
            onStartDownload = {},
            onTogglePauseDownload = {},
            onCancelDownload = {},
            onRequestDeleteVoice = {},
            onDismissDeleteDialog = {},
            onConfirmDeleteVoice = {},
            onOpenTuningSheet = {},
            onDismissTuningSheet = {},
            onApplyTuningSettings = {},
            onResetTuningSettings = {},
            onTogglePlayPause = {},
            onMiniPlayerClick = {},
            onTabSelected = {}
        )
    }
}
