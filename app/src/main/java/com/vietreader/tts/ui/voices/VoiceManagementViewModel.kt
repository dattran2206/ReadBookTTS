package com.vietreader.tts.ui.voices

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.vietreader.tts.data.repository.BookRepositoryImpl
import com.vietreader.tts.domain.model.AiVoiceEngineType
import com.vietreader.tts.domain.model.PlaybackState
import com.vietreader.tts.domain.model.VoiceCategoryFilter
import com.vietreader.tts.domain.model.VoiceDownloadFilter
import com.vietreader.tts.domain.model.VoiceGenderFilter
import com.vietreader.tts.domain.model.VoiceGroup
import com.vietreader.tts.domain.model.VoiceInstallStatus
import com.vietreader.tts.domain.model.VoiceItem
import com.vietreader.tts.domain.model.VoiceRegionFilter
import com.vietreader.tts.domain.model.VoiceTuningSettings
import com.vietreader.tts.domain.model.distinctForMiniPlayer
import com.vietreader.tts.domain.repository.BookRepository
import com.vietreader.tts.domain.text.foldForSearch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update

class VoiceManagementViewModel(
    private val repository: BookRepository = BookRepositoryImpl.instance
) : ViewModel() {

    private data class VoiceScreenControls(
        val selectedCategoryFilter: VoiceCategoryFilter = VoiceCategoryFilter.ALL,
        val selectedDownloadFilter: VoiceDownloadFilter = VoiceDownloadFilter.ALL,
        val selectedRegionFilter: VoiceRegionFilter = VoiceRegionFilter.ALL,
        val selectedGenderFilter: VoiceGenderFilter = VoiceGenderFilter.ALL,
        val searchQuery: String = "",
        val userToggledCollapsed: Map<VoiceGroup, Boolean> = emptyMap(),
        val isTuningSheetVisible: Boolean = false,
        val voicePendingDelete: VoiceItem? = null
    )

    private val controls = MutableStateFlow(VoiceScreenControls())

    val uiState: StateFlow<VoiceManagementUiState> = combine(
        repository.voiceItems,
        repository.voiceTuningSettings,
        repository.playbackState.distinctForMiniPlayer(),
        repository.previewingVoiceId,
        controls
    ) { flows ->
        @Suppress("UNCHECKED_CAST")
        val voices = flows[0] as List<VoiceItem>
        val tuningSettings = flows[1] as VoiceTuningSettings
        val playbackState = flows[2] as PlaybackState?
        val previewingVoiceId = flows[3] as String?
        val ctrl = flows[4] as VoiceScreenControls

        val activeVoice = voices.firstOrNull { it.installStatus == VoiceInstallStatus.ACTIVE_DEFAULT }
            ?: voices.firstOrNull { it.isDefault }

        val normalizedQuery = ctrl.searchQuery.trim().foldForSearch()
        val hasActiveFilter = normalizedQuery.isNotEmpty() ||
            ctrl.selectedCategoryFilter != VoiceCategoryFilter.ALL ||
            ctrl.selectedDownloadFilter != VoiceDownloadFilter.ALL ||
            ctrl.selectedRegionFilter != VoiceRegionFilter.ALL ||
            ctrl.selectedGenderFilter != VoiceGenderFilter.ALL

        val filteredVoices = voices.filter { item ->
            val matchesCategory = when (ctrl.selectedCategoryFilter) {
                VoiceCategoryFilter.ALL -> true
                VoiceCategoryFilter.VIENEU -> item.group == VoiceGroup.VIENEU_BILINGUAL
                VoiceCategoryFilter.AI_STANDARD ->
                    item.group == VoiceGroup.AI_HIGH_QUALITY || item.group == VoiceGroup.ENGLISH_HELPER
                VoiceCategoryFilter.SYSTEM -> item.group == VoiceGroup.SYSTEM
            }
            val matchesDownload = when (ctrl.selectedDownloadFilter) {
                VoiceDownloadFilter.ALL -> true
                VoiceDownloadFilter.DOWNLOADED ->
                    item.installStatus == VoiceInstallStatus.DOWNLOADED ||
                        item.installStatus == VoiceInstallStatus.ACTIVE_DEFAULT
                VoiceDownloadFilter.NOT_DOWNLOADED ->
                    item.installStatus == VoiceInstallStatus.NOT_DOWNLOADED ||
                        item.installStatus == VoiceInstallStatus.DOWNLOADING
            }
            val matchesRegion = when (ctrl.selectedRegionFilter) {
                VoiceRegionFilter.ALL -> true
                VoiceRegionFilter.NORTH -> item.region.contains("Bắc", ignoreCase = true)
                VoiceRegionFilter.CENTER -> item.region.contains("Trung", ignoreCase = true)
                VoiceRegionFilter.SOUTH -> item.region.contains("Nam", ignoreCase = true)
            }
            val matchesGender = when (ctrl.selectedGenderFilter) {
                VoiceGenderFilter.ALL -> true
                VoiceGenderFilter.FEMALE -> item.gender.contains("Nữ", ignoreCase = true)
                VoiceGenderFilter.MALE -> item.gender.contains("Nam", ignoreCase = true)
            }
            val matchesQuery = normalizedQuery.isEmpty() ||
                item.name.foldForSearch().contains(normalizedQuery) ||
                item.region.foldForSearch().contains(normalizedQuery) ||
                item.qualityLabel.foldForSearch().contains(normalizedQuery)

            matchesCategory && matchesDownload && matchesRegion && matchesGender && matchesQuery
        }

        val grouped = linkedMapOf<VoiceGroup, List<VoiceItem>>()
        VoiceGroup.entries.forEach { group ->
            val groupItems = filteredVoices
                .filter { it.group == group }
                .let { items ->
                    if (group == VoiceGroup.AI_HIGH_QUALITY || group == VoiceGroup.VIENEU_BILINGUAL) {
                        items.sortedWith(
                            compareBy<VoiceItem> { voice ->
                                when (voice.installStatus) {
                                    VoiceInstallStatus.ACTIVE_DEFAULT -> 0
                                    VoiceInstallStatus.DOWNLOADED -> 1
                                    VoiceInstallStatus.DOWNLOADING -> 2
                                    VoiceInstallStatus.NOT_DOWNLOADED -> 3
                                }
                            }
                        )
                    } else {
                        items
                    }
                }
            if (groupItems.isNotEmpty()) {
                grouped[group] = groupItems
            }
        }

        val collapsedGroups = if (hasActiveFilter) {
            emptySet()
        } else {
            VoiceGroup.entries.filter { group ->
                val explicit = ctrl.userToggledCollapsed[group]
                if (explicit != null) {
                    explicit
                } else {
                    group == VoiceGroup.AI_HIGH_QUALITY &&
                        activeVoice?.group != VoiceGroup.AI_HIGH_QUALITY
                }
            }.toSet()
        }

        val usedMb = voices
            .filter {
                it.isAiVoice && (
                    it.installStatus == VoiceInstallStatus.DOWNLOADED ||
                        it.installStatus == VoiceInstallStatus.ACTIVE_DEFAULT
                    )
            }
            .distinctBy { it.storageKey }
            .sumOf { it.sizeMb }

        val readyCount = voices.count {
            it.installStatus == VoiceInstallStatus.ACTIVE_DEFAULT ||
                it.installStatus == VoiceInstallStatus.DOWNLOADED
        }

        VoiceManagementUiState(
            activeVoice = activeVoice,
            groupedVoices = grouped,
            selectedCategoryFilter = ctrl.selectedCategoryFilter,
            selectedDownloadFilter = ctrl.selectedDownloadFilter,
            selectedRegionFilter = ctrl.selectedRegionFilter,
            selectedGenderFilter = ctrl.selectedGenderFilter,
            searchQuery = ctrl.searchQuery,
            collapsedGroups = collapsedGroups,
            previewingVoiceId = previewingVoiceId,
            usedStorageMb = usedMb,
            freeStorageLabel = "$readyCount/${voices.size} giọng sẵn sàng",
            storageUsageRatio = (usedMb / 1000f).coerceIn(0f, 1f),
            isTuningSheetVisible = ctrl.isTuningSheetVisible,
            tuningSettings = tuningSettings,
            voicePendingDelete = ctrl.voicePendingDelete,
            playbackState = playbackState
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = VoiceManagementUiState()
    )

    fun onSelectCategoryFilter(filter: VoiceCategoryFilter) {
        controls.update { it.copy(selectedCategoryFilter = filter) }
    }

    fun onSelectDownloadFilter(filter: VoiceDownloadFilter) {
        controls.update { it.copy(selectedDownloadFilter = filter) }
    }

    fun onSelectRegionFilter(filter: VoiceRegionFilter) {
        controls.update { current ->
            val next = if (current.selectedRegionFilter == filter) VoiceRegionFilter.ALL else filter
            current.copy(selectedRegionFilter = next)
        }
    }

    fun onSelectGenderFilter(filter: VoiceGenderFilter) {
        controls.update { current ->
            val next = if (current.selectedGenderFilter == filter) VoiceGenderFilter.ALL else filter
            current.copy(selectedGenderFilter = next)
        }
    }

    fun onSearchQueryChange(query: String) {
        controls.update { it.copy(searchQuery = query) }
    }

    fun onToggleGroupCollapsed(group: VoiceGroup) {
        val activeGroup = repository.voiceItems.value.let { voices ->
            (voices.firstOrNull { it.installStatus == VoiceInstallStatus.ACTIVE_DEFAULT }
                ?: voices.firstOrNull { it.isDefault })?.group
        }
        controls.update { current ->
            val defaultCollapsed =
                group == VoiceGroup.AI_HIGH_QUALITY && activeGroup != VoiceGroup.AI_HIGH_QUALITY
            val currentlyCollapsed = current.userToggledCollapsed[group] ?: defaultCollapsed
            current.copy(
                userToggledCollapsed = current.userToggledCollapsed + (group to !currentlyCollapsed)
            )
        }
    }

    fun onClearAllFilters() {
        controls.update {
            it.copy(
                selectedCategoryFilter = VoiceCategoryFilter.ALL,
                selectedDownloadFilter = VoiceDownloadFilter.ALL,
                selectedRegionFilter = VoiceRegionFilter.ALL,
                selectedGenderFilter = VoiceGenderFilter.ALL,
                searchQuery = ""
            )
        }
    }

    fun onTogglePreviewVoice(voiceId: String) {
        val voice = repository.voiceItems.value.find { it.id == voiceId }
        val currentPreviewId = repository.previewingVoiceId.value
        if (currentPreviewId == voiceId) {
            repository.stopVoicePreview()
        } else {
            if (voice != null) {
                val shortName = voice.presetVoiceKey ?: voice.name
                val sampleQuote = when (voice.engineType) {
                    AiVoiceEngineType.KITTEN_EN ->
                        "Hi, I'm $shortName, ready to read English passages smoothly."
                    AiVoiceEngineType.VIENEU_V3_TURBO ->
                        "Xin chào, tôi là $shortName. Ready to read books with you."
                    AiVoiceEngineType.PIPER_VITS ->
                        "Xin chào, tôi là $shortName. Chúc bạn đọc sách thật thư giãn."
                }
                val tuning = repository.voiceTuningSettings.value
                repository.playVoicePreview(
                    sampleQuote = sampleQuote,
                    voiceName = voice.name,
                    speed = tuning.speed,
                    pitch = tuning.pitch,
                    voiceId = voiceId
                )
            }
        }
    }

    fun onPreviewTuningSettings(settings: VoiceTuningSettings) {
        val defaultVoice = repository.voiceItems.value.firstOrNull { it.isDefault }
            ?: repository.voiceItems.value.firstOrNull()
        val voiceName = defaultVoice?.name ?: "Giọng hệ thống 1"
        repository.playVoicePreview(
            sampleQuote = "Kiểm tra tốc độ đọc ${"%.2f".format(settings.speed)} lần và cao độ giọng nói.",
            voiceName = voiceName,
            speed = settings.speed,
            pitch = settings.pitch,
            voiceId = "tuning_preview"
        )
    }

    fun onStopPreview() {
        repository.stopVoicePreview()
    }

    fun onUseVoiceNow(voiceId: String) {
        repository.setDefaultVoice(voiceId)
    }

    fun onStartDownload(voiceId: String) {
        repository.startVoiceDownload(voiceId)
    }

    fun onTogglePauseDownload(voiceId: String) {
        repository.togglePauseVoiceDownload(voiceId)
    }

    fun onCancelDownload(voiceId: String) {
        repository.cancelVoiceDownload(voiceId)
    }

    fun onRequestDeleteVoice(voice: VoiceItem) {
        controls.update { it.copy(voicePendingDelete = voice) }
    }

    fun onDismissDeleteDialog() {
        controls.update { it.copy(voicePendingDelete = null) }
    }

    fun onConfirmDeleteVoice() {
        val target = controls.value.voicePendingDelete ?: return
        repository.deleteDownloadedVoice(target.id)
        controls.update { it.copy(voicePendingDelete = null) }
    }

    fun onOpenTuningSheet() {
        controls.update { it.copy(isTuningSheetVisible = true) }
    }

    fun onDismissTuningSheet() {
        repository.stopVoicePreview()
        controls.update { it.copy(isTuningSheetVisible = false) }
    }

    fun onApplyTuningSettings(settings: VoiceTuningSettings) {
        repository.stopVoicePreview()
        repository.updateVoiceTuning(settings)
        controls.update { it.copy(isTuningSheetVisible = false) }
    }

    fun onResetTuningSettings() {
        repository.stopVoicePreview()
        repository.resetVoiceTuning()
        controls.update { it.copy(isTuningSheetVisible = false) }
    }

    fun onTogglePlayPause() {
        repository.togglePlayPause()
    }

    override fun onCleared() {
        repository.stopVoicePreview()
        super.onCleared()
    }
}
