package com.vietreader.tts.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.RecordVoiceOver
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vietreader.tts.domain.model.VoiceGroup
import com.vietreader.tts.domain.model.VoiceItem
import com.vietreader.tts.domain.text.foldForSearch
import com.vietreader.tts.ui.theme.HeadlineSerifFamily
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

private enum class PickerEngineFilter(val label: String) {
    ALL("Tất cả"),
    VIENEU("VieNeu AI"),
    OTHER_AI("AI khác"),
    SYSTEM("Hệ thống")
}

private enum class PickerRegionFilter(val label: String) {
    ALL("Tất cả"),
    NORTH("Miền Bắc"),
    CENTER("Miền Trung"),
    SOUTH("Miền Nam")
}

private enum class PickerGenderFilter(val label: String) {
    ALL("Tất cả"),
    FEMALE("Giọng Nữ"),
    MALE("Giọng Nam")
}

/**
 * Reusable bottom-sheet voice selector for Reader & BookDetail with instant accent-insensitive
 * search, engine/region/gender chips, and a fast `LazyColumn` list.
 */
@Composable
fun VoicePickerSheetContent(
    voiceItems: List<VoiceItem>,
    selectedVoiceName: String,
    onSelectVoice: (VoiceItem) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    onManageAllVoicesClick: (() -> Unit)? = null
) {
    var searchQuery by remember { mutableStateOf("") }
    var engineFilter by remember { mutableStateOf(PickerEngineFilter.ALL) }
    var regionFilter by remember { mutableStateOf(PickerRegionFilter.ALL) }
    var genderFilter by remember { mutableStateOf(PickerGenderFilter.ALL) }

    val hasMultipleEngines = remember(voiceItems) {
        voiceItems.map { it.group }.distinct().size > 1
    }

    val filteredItems = remember(voiceItems, selectedVoiceName, searchQuery, engineFilter, regionFilter, genderFilter) {
        val foldedQuery = searchQuery.trim().foldForSearch()
        voiceItems.filter { item ->
            val matchesEngine = when (engineFilter) {
                PickerEngineFilter.ALL -> true
                PickerEngineFilter.VIENEU -> item.group == VoiceGroup.VIENEU_BILINGUAL
                PickerEngineFilter.OTHER_AI -> item.group == VoiceGroup.AI_HIGH_QUALITY
                PickerEngineFilter.SYSTEM -> item.group == VoiceGroup.SYSTEM
            }
            val matchesRegion = when (regionFilter) {
                PickerRegionFilter.ALL -> true
                PickerRegionFilter.NORTH -> item.region.contains("Bắc", ignoreCase = true)
                PickerRegionFilter.CENTER -> item.region.contains("Trung", ignoreCase = true)
                PickerRegionFilter.SOUTH -> item.region.contains("Nam", ignoreCase = true)
            }
            val matchesGender = when (genderFilter) {
                PickerGenderFilter.ALL -> true
                PickerGenderFilter.FEMALE -> item.gender.contains("Nữ", ignoreCase = true)
                PickerGenderFilter.MALE -> item.gender.contains("Nam", ignoreCase = true)
            }
            val matchesQuery = foldedQuery.isEmpty() ||
                item.name.foldForSearch().contains(foldedQuery) ||
                item.region.foldForSearch().contains(foldedQuery) ||
                item.qualityLabel.foldForSearch().contains(foldedQuery)
            matchesEngine && matchesRegion && matchesGender && matchesQuery
        }.sortedWith(
            compareBy<VoiceItem> { if (it.name == selectedVoiceName) 0 else 1 }
        )
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp)
            .padding(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // Header
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column {
                Text(
                    text = "Chọn giọng đọc",
                    style = MaterialTheme.typography.headlineMedium.copy(
                        fontFamily = HeadlineSerifFamily,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.SemiBold
                    ),
                    color = OnSurface
                )
                Text(
                    text = "${voiceItems.size} giọng sẵn sàng trên thiết bị",
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.5.sp),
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

        // Quick Search (shown whenever there are >= 6 installed voices)
        if (voiceItems.size >= 6) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(40.dp),
                shape = RoundedCornerShape(12.dp),
                color = SurfaceContainerLow,
                border = BorderStroke(1.dp, OutlineVariant.copy(alpha = 0.35f))
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Search,
                        contentDescription = null,
                        tint = OnSurfaceVariant,
                        modifier = Modifier.size(17.dp)
                    )
                    Box(
                        modifier = Modifier.weight(1f),
                        contentAlignment = Alignment.CenterStart
                    ) {
                        if (searchQuery.isEmpty()) {
                            Text(
                                text = "Tìm tên giọng (vd: Hải Đăng, Ngọc Huyền)...",
                                style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.5.sp),
                                color = OnSurfaceVariant.copy(alpha = 0.7f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        BasicTextField(
                            value = searchQuery,
                            onValueChange = { searchQuery = it },
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodySmall.copy(
                                fontSize = 12.5.sp,
                                color = OnSurface
                            ),
                            cursorBrush = SolidColor(Primary),
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    if (searchQuery.isNotEmpty()) {
                        Box(
                            modifier = Modifier
                                .size(24.dp)
                                .clip(CircleShape)
                                .clickable { searchQuery = "" },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Close,
                                contentDescription = "Xóa tìm kiếm",
                                tint = OnSurfaceVariant,
                                modifier = Modifier.size(15.dp)
                            )
                        }
                    }
                }
            }

            // Quick Filter Chips
            LazyRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (hasMultipleEngines) {
                    item(key = "engine_vieneu") {
                        PickerChip(
                            label = PickerEngineFilter.VIENEU.label,
                            selected = engineFilter == PickerEngineFilter.VIENEU,
                            onClick = {
                                engineFilter = if (engineFilter == PickerEngineFilter.VIENEU) {
                                    PickerEngineFilter.ALL
                                } else {
                                    PickerEngineFilter.VIENEU
                                }
                            }
                        )
                    }
                    item(key = "engine_system") {
                        PickerChip(
                            label = PickerEngineFilter.SYSTEM.label,
                            selected = engineFilter == PickerEngineFilter.SYSTEM,
                            onClick = {
                                engineFilter = if (engineFilter == PickerEngineFilter.SYSTEM) {
                                    PickerEngineFilter.ALL
                                } else {
                                    PickerEngineFilter.SYSTEM
                                }
                            }
                        )
                    }
                }
                item(key = "region_north") {
                    PickerChip(
                        label = "Miền Bắc",
                        selected = regionFilter == PickerRegionFilter.NORTH,
                        onClick = {
                            regionFilter = if (regionFilter == PickerRegionFilter.NORTH) {
                                PickerRegionFilter.ALL
                            } else {
                                PickerRegionFilter.NORTH
                            }
                        }
                    )
                }
                item(key = "region_center") {
                    PickerChip(
                        label = "Miền Trung",
                        selected = regionFilter == PickerRegionFilter.CENTER,
                        onClick = {
                            regionFilter = if (regionFilter == PickerRegionFilter.CENTER) {
                                PickerRegionFilter.ALL
                            } else {
                                PickerRegionFilter.CENTER
                            }
                        }
                    )
                }
                item(key = "region_south") {
                    PickerChip(
                        label = "Miền Nam",
                        selected = regionFilter == PickerRegionFilter.SOUTH,
                        onClick = {
                            regionFilter = if (regionFilter == PickerRegionFilter.SOUTH) {
                                PickerRegionFilter.ALL
                            } else {
                                PickerRegionFilter.SOUTH
                            }
                        }
                    )
                }
                item(key = "gender_female") {
                    PickerChip(
                        label = "Giọng Nữ",
                        selected = genderFilter == PickerGenderFilter.FEMALE,
                        onClick = {
                            genderFilter = if (genderFilter == PickerGenderFilter.FEMALE) {
                                PickerGenderFilter.ALL
                            } else {
                                PickerGenderFilter.FEMALE
                            }
                        }
                    )
                }
                item(key = "gender_male") {
                    PickerChip(
                        label = "Giọng Nam",
                        selected = genderFilter == PickerGenderFilter.MALE,
                        onClick = {
                            genderFilter = if (genderFilter == PickerGenderFilter.MALE) {
                                PickerGenderFilter.ALL
                            } else {
                                PickerGenderFilter.MALE
                            }
                        }
                    )
                }
            }
        }

        // Scrollable Voice Rows
        if (filteredItems.isEmpty()) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                color = SurfaceContainerLow
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(18.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = "Không có giọng phù hợp bộ lọc",
                        style = MaterialTheme.typography.titleSmall.copy(fontSize = 13.sp),
                        color = OnSurface
                    )
                    Text(
                        text = "Xóa bộ lọc",
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold
                        ),
                        color = Primary,
                        modifier = Modifier
                            .clip(CircleShape)
                            .clickable {
                                searchQuery = ""
                                engineFilter = PickerEngineFilter.ALL
                                regionFilter = PickerRegionFilter.ALL
                                genderFilter = PickerGenderFilter.ALL
                            }
                            .padding(horizontal = 12.dp, vertical = 4.dp)
                    )
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 360.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                contentPadding = PaddingValues(vertical = 2.dp)
            ) {
                items(
                    items = filteredItems,
                    key = { it.id }
                ) { item ->
                    val isSelected = item.name == selectedVoiceName
                    val displayName = remember(item.name) {
                        item.name.removeSuffix(" (VieNeu)")
                    }
                    val engineBadge = when (item.group) {
                        VoiceGroup.VIENEU_BILINGUAL -> "VieNeu v3"
                        VoiceGroup.AI_HIGH_QUALITY -> "AI"
                        VoiceGroup.ENGLISH_HELPER -> "EN"
                        VoiceGroup.SYSTEM -> "Hệ thống"
                    }
                    val subtitle = remember(item) {
                        buildList {
                            if (item.region.isNotBlank()) add(item.region)
                            if (item.gender.isNotBlank()) add(item.gender)
                            val style = item.qualityLabel.substringAfterLast("•").trim()
                            if (item.group == VoiceGroup.VIENEU_BILINGUAL && style.isNotBlank()) {
                                add(style)
                            }
                        }.joinToString(" • ")
                    }

                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(13.dp))
                            .clickable { onSelectVoice(item) },
                        shape = RoundedCornerShape(13.dp),
                        color = if (isSelected) PrimaryContainer.copy(alpha = 0.14f) else SurfaceContainerLow,
                        border = BorderStroke(
                            width = if (isSelected) 1.4.dp else 1.dp,
                            color = if (isSelected) Primary.copy(alpha = 0.55f) else OutlineVariant.copy(alpha = 0.25f)
                        )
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
                                    .size(36.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(if (isSelected) Primary else SurfaceContainerHigh),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = item.initials,
                                    style = MaterialTheme.typography.labelMedium.copy(
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Bold
                                    ),
                                    color = if (isSelected) OnPrimary else OnSurfaceVariant
                                )
                            }

                            Column(modifier = Modifier.weight(1f)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Text(
                                        text = displayName,
                                        style = MaterialTheme.typography.bodyLarge.copy(
                                            fontSize = 13.5.sp,
                                            fontWeight = FontWeight.SemiBold
                                        ),
                                        color = if (isSelected) Primary else OnSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f, fill = false)
                                    )
                                    Box(
                                        modifier = Modifier
                                            .clip(CircleShape)
                                            .background(
                                                if (item.group == VoiceGroup.VIENEU_BILINGUAL) {
                                                    Tertiary.copy(alpha = 0.12f)
                                                } else {
                                                    SurfaceContainerHigh
                                                }
                                            )
                                            .padding(horizontal = 6.dp, vertical = 1.dp)
                                    ) {
                                        Text(
                                            text = engineBadge,
                                            style = MaterialTheme.typography.labelSmall.copy(
                                                fontSize = 9.5.sp,
                                                fontWeight = FontWeight.SemiBold
                                            ),
                                            color = if (item.group == VoiceGroup.VIENEU_BILINGUAL) {
                                                Tertiary
                                            } else {
                                                OnSurfaceVariant
                                            }
                                        )
                                    }
                                }
                                if (subtitle.isNotBlank()) {
                                    Text(
                                        text = subtitle,
                                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                                        color = OnSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }

                            if (isSelected) {
                                Icon(
                                    imageVector = Icons.Filled.CheckCircle,
                                    contentDescription = "Đang chọn",
                                    tint = Primary,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }
                    }
                }
            }
        }

        if (onManageAllVoicesClick != null) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 2.dp)
                    .height(42.dp)
                    .clip(CircleShape)
                    .clickable(onClick = onManageAllVoicesClick),
                shape = CircleShape,
                color = SurfaceContainerHigh
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center
                ) {
                    Icon(
                        imageVector = Icons.Outlined.RecordVoiceOver,
                        contentDescription = null,
                        tint = Primary,
                        modifier = Modifier.size(17.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Quản lý & tải thêm giọng đọc",
                        style = MaterialTheme.typography.labelLarge.copy(
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.SemiBold
                        ),
                        color = Primary
                    )
                }
            }
        }
    }
}

@Composable
private fun PickerChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    Surface(
        modifier = Modifier
            .height(28.dp)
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
            modifier = Modifier.padding(horizontal = 10.dp),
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
