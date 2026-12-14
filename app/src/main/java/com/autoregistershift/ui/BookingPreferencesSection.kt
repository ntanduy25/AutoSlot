package com.autoregistershift.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.autoregistershift.automation.ScanBudgetPolicy
import com.autoregistershift.automation.WatchPhase
import com.autoregistershift.automation.agents.BookingPhase
import com.autoregistershift.automation.agents.BookingRuntimeState
import com.autoregistershift.model.AppSettings
import com.autoregistershift.model.PeakHourZone
import com.autoregistershift.model.TargetShift
import com.autoregistershift.ui.components.FlatCard
import com.autoregistershift.ui.components.SectionCard
import com.autoregistershift.ui.components.ToggleRow
import com.autoregistershift.ui.theme.TabularNumberStyle
import com.autoregistershift.util.TargetDayHelper
import com.autoregistershift.util.UpcomingDay
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

internal enum class ConfigSheetTab(val label: String) {
    SCHEDULE("Lịch"),
    ZONES("Khu vực"),
    TIMING("Hẹn & Nhịp")
}

@Composable
internal fun WatchConfigSummaryCard(
    settings: AppSettings,
    zones: List<PeakHourZone>,
    onOpenTab: (ConfigSheetTab) -> Unit
) {
    val today = remember { LocalDate.now() }
    val daySummary = formatDaysSummary(settings.selectedDaysOfWeek, today)
    val shiftSummary = formatPerDayShiftsSummary(settings)
    val zoneSummary = formatZonesSummary(zones, settings.selectedZoneIds)
    val scheduleSummary = formatScheduledStartSummary(
        enabled = settings.scheduledStartEnabled,
        epochMs = settings.scheduledStartEpochMs
    )
    val refreshSummary = formatRefreshRangeLabel(
        settings.minRefreshIntervalMinutes,
        settings.maxRefreshIntervalMinutes
    )

    FlatCard(cornerRadius = 22.dp, contentPadding = 0.dp) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Text(
                text = "Cấu hình canh ca",
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 6.dp)
            )
            ConfigSummaryRow(
                label = "Ngày",
                value = daySummary,
                tag = "summary_days",
                onClick = { onOpenTab(ConfigSheetTab.SCHEDULE) }
            )
            SummaryDivider()
            ConfigSummaryRow(
                label = "Khung giờ",
                value = shiftSummary,
                tag = "summary_shifts",
                onClick = { onOpenTab(ConfigSheetTab.SCHEDULE) }
            )
            SummaryDivider()
            ConfigSummaryRow(
                label = "Khu vực",
                value = zoneSummary,
                tag = "summary_zones",
                onClick = { onOpenTab(ConfigSheetTab.ZONES) }
            )
            SummaryDivider()
            ConfigSummaryRow(
                label = "Hẹn giờ",
                value = scheduleSummary,
                tag = "summary_schedule_start",
                onClick = { onOpenTab(ConfigSheetTab.TIMING) }
            )
            SummaryDivider()
            ConfigSummaryRow(
                label = "Tải nền",
                value = refreshSummary,
                tag = "summary_refresh",
                onClick = { onOpenTab(ConfigSheetTab.TIMING) }
            )
        }
    }
}

@Composable
private fun ConfigSummaryRow(
    label: String,
    value: String,
    tag: String,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .testTag(tag)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium.merge(TabularNumberStyle),
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = if (tag == "summary_shifts") 2 else 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.End,
            modifier = Modifier.weight(1f)
        )
        Icon(
            imageVector = Icons.Rounded.ChevronRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(18.dp)
        )
    }
}

@Composable
private fun SummaryDivider() {
    HorizontalDivider(
        modifier = Modifier.padding(horizontal = 16.dp),
        thickness = 1.dp,
        color = MaterialTheme.colorScheme.outlineVariant
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun WatchConfigModalSheet(
    initialTab: ConfigSheetTab,
    settings: AppSettings,
    zones: List<PeakHourZone>,
    runtime: BookingRuntimeState,
    saving: Boolean,
    catalogLoading: Boolean,
    catalogError: String?,
    onDismiss: () -> Unit,
    onSelectTab: (ConfigSheetTab) -> Unit,
    onDayToggled: (Int, Boolean) -> Unit,
    onClearDays: () -> Unit,
    onShiftChanged: (String, Boolean) -> Unit,
    onShiftsChanged: (Set<String>) -> Unit,
    onZoneChanged: (String, Boolean) -> Unit,
    onClearZones: () -> Unit,
    onSyncZones: () -> Unit,
    onRetryCatalog: () -> Unit,
    onScheduledStartChanged: (Boolean, Long?) -> Unit,
    onRefreshRangeChanged: (Int, Int) -> Unit,
    onAutoCancelWrongShiftChanged: (Boolean) -> Unit,
    onDayShiftChanged: (Int, String, Boolean) -> Unit,
    onDayShiftsChanged: (Int, Set<String>?) -> Unit,
    onCopyDaySchedule: (Int?) -> Unit,
    onRapidRefreshChanged: (Boolean, Long) -> Unit = { _, _ -> }
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            SegmentedTabBar(
                selectedTab = initialTab,
                onSelectTab = onSelectTab
            )
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 520.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                when (initialTab) {
                    ConfigSheetTab.SCHEDULE -> ScheduleTabContent(
                        settings = settings,
                        selectedDaysOfWeek = settings.selectedDaysOfWeek,
                        selectedShiftIds = settings.selectedShiftIds,
                        enabled = !saving,
                        onDayToggled = onDayToggled,
                        onClearDays = onClearDays,
                        onShiftChanged = onShiftChanged,
                        onShiftsChanged = onShiftsChanged,
                        onDayShiftChanged = onDayShiftChanged,
                        onDayShiftsChanged = onDayShiftsChanged,
                        onCopyDaySchedule = onCopyDaySchedule
                    )
                    ConfigSheetTab.ZONES -> ZonesTabContent(
                        zones = zones,
                        selectedZoneIds = settings.selectedZoneIds,
                        syncing = runtime.phase == BookingPhase.SYNCING,
                        enabled = !saving,
                        catalogLoading = catalogLoading,
                        catalogError = catalogError,
                        onZoneChanged = onZoneChanged,
                        onClearZones = onClearZones,
                        onSyncZones = onSyncZones,
                        onRetryCatalog = onRetryCatalog
                    )
                    ConfigSheetTab.TIMING -> TimingTabContent(
                        scheduledStartEnabled = settings.scheduledStartEnabled,
                        scheduledStartEpochMs = settings.scheduledStartEpochMs,
                        minRefreshMinutes = settings.minRefreshIntervalMinutes,
                        maxRefreshMinutes = settings.maxRefreshIntervalMinutes,
                        autoCancelWrongShift = settings.autoCancelWrongShift,
                        enabled = !saving,
                        onScheduledStartChanged = onScheduledStartChanged,
                        onRefreshRangeChanged = onRefreshRangeChanged,
                        rapidRefreshEnabled = settings.rapidRefreshEnabled,
                        rapidRefreshIntervalMs = settings.rapidRefreshIntervalMs,
                        onRapidRefreshChanged = onRapidRefreshChanged,
                        onAutoCancelWrongShiftChanged = onAutoCancelWrongShiftChanged
                    )
                }
            }
        }
    }
}

@Composable
private fun SegmentedTabBar(
    selectedTab: ConfigSheetTab,
    onSelectTab: (ConfigSheetTab) -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceVariant
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            ConfigSheetTab.entries.forEach { tab ->
                val active = tab == selectedTab
                Surface(
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 38.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .clickable { onSelectTab(tab) },
                    shape = RoundedCornerShape(10.dp),
                    color = if (active) {
                        MaterialTheme.colorScheme.surface
                    } else {
                        MaterialTheme.colorScheme.surfaceVariant
                    },
                    border = if (active) {
                        BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                    } else {
                        null
                    }
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Text(
                            text = tab.label,
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                            color = if (active) {
                                MaterialTheme.colorScheme.onSurface
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            }
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ScheduleTabContent(
    settings: AppSettings,
    selectedDaysOfWeek: Set<Int>,
    selectedShiftIds: Set<String>,
    enabled: Boolean,
    onDayToggled: (Int, Boolean) -> Unit,
    onClearDays: () -> Unit,
    onShiftChanged: (String, Boolean) -> Unit,
    onShiftsChanged: (Set<String>) -> Unit,
    onDayShiftChanged: (Int, String, Boolean) -> Unit,
    onDayShiftsChanged: (Int, Set<String>?) -> Unit,
    onCopyDaySchedule: (Int?) -> Unit
) {
    val upcomingDays = remember { TargetDayHelper.upcomingWeekdays() }
    // Editor focus is independent of which weekdays the automation is allowed to book.
    var editingDayIso by rememberSaveable { mutableIntStateOf(LocalDate.now().dayOfWeek.value) }
    val editingCommon = editingDayIso == 0
    val editingShifts = if (editingCommon) selectedShiftIds else settings.selectedShiftsForDay(editingDayIso)
    val allShiftsSelected = TargetShift.entries.all { it.id in editingShifts }
    val setEditingShifts: (Set<String>) -> Unit = { ids ->
        if (editingCommon) onShiftsChanged(ids) else onDayShiftsChanged(editingDayIso, ids)
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = if (selectedDaysOfWeek.isEmpty()) "Ngày đăng ký (đang mở)" else "Ngày đăng ký (${selectedDaysOfWeek.size}/7)",
            style = MaterialTheme.typography.titleSmall
        )
        FilterChip(
            selected = selectedDaysOfWeek.isEmpty(),
            enabled = enabled,
            onClick = onClearDays,
            label = { Text("Bỏ chọn ngày", style = MaterialTheme.typography.labelMedium) },
            modifier = Modifier.testTag("day_any")
        )
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        upcomingDays.forEach { day ->
            val selected = day.dayOfWeekIso in selectedDaysOfWeek
            val shape = RoundedCornerShape(12.dp)
            Surface(
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 52.dp)
                    .testTag("day_${day.dayOfWeekIso}")
                    .clip(shape)
                    .toggleable(
                        value = selected,
                        enabled = enabled,
                        role = Role.Checkbox,
                        onValueChange = { onDayToggled(day.dayOfWeekIso, it) }
                    ),
                shape = shape,
                color = if (selected) {
                    MaterialTheme.colorScheme.primaryContainer
                } else {
                    MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f)
                },
                border = BorderStroke(
                    width = 1.dp,
                    color = if (selected) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.outlineVariant
                    }
                )
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 2.dp, vertical = 7.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        text = day.shortLabel,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.SemiBold,
                        color = if (selected) {
                            MaterialTheme.colorScheme.onPrimaryContainer
                        } else {
                            MaterialTheme.colorScheme.onSurface
                        },
                        maxLines = 1,
                        softWrap = false
                    )
                    Text(
                        text = day.dayMonthLabel,
                        style = MaterialTheme.typography.labelSmall.merge(TabularNumberStyle),
                        color = if (selected) {
                            MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.85f)
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
        }
    }

    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text("Chỉnh giờ theo ngày", style = MaterialTheme.typography.titleSmall)
        FilterChip(
            selected = editingCommon,
            enabled = enabled,
            onClick = { editingDayIso = 0 },
            label = { Text("Lịch chung") },
            modifier = Modifier.testTag("edit_common_schedule")
        )
    }
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        (1..7).forEach { dayIso ->
            val active = dayIso == editingDayIso
            Surface(
                modifier = Modifier.weight(1f).heightIn(min = 44.dp)
                    .testTag("edit_day_$dayIso")
                    .clip(RoundedCornerShape(10.dp))
                    .clickable(enabled = enabled) { editingDayIso = dayIso },
                color = if (active) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(1.dp, if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Text(weekdayScheduleLabel(dayIso), style = MaterialTheme.typography.labelMedium,
                        fontWeight = if (active) FontWeight.Bold else FontWeight.Medium)
                }
            }
        }
    }
    Text(
        text = when {
            editingCommon -> "Lịch chung áp dụng cho ngày chưa có giờ riêng."
            editingDayIso !in settings.selectedShiftIdsByDay -> "${weekdayScheduleLabel(editingDayIso)} đang dùng lịch chung. Chạm một giờ để tạo lịch riêng."
            editingShifts.isEmpty() -> "${weekdayScheduleLabel(editingDayIso)}: nhận mọi ca mở."
            else -> "${weekdayScheduleLabel(editingDayIso)}: ${formatShiftsSummary(editingShifts)}"
        },
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.testTag("editing_day_schedule_summary")
    )

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = if (editingShifts.isEmpty()) "Khung giờ · Mọi ca" else "Khung giờ · ${editingShifts.size}/9",
            style = MaterialTheme.typography.titleSmall
        )
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FilterChip(
                selected = editingShifts.isEmpty(),
                enabled = enabled,
                onClick = { setEditingShifts(emptySet()) },
                label = { Text("Mọi ca", style = MaterialTheme.typography.labelMedium) },
                modifier = Modifier.testTag("shift_any")
            )
            TextButton(
                onClick = { setEditingShifts(if (allShiftsSelected) emptySet() else TargetShift.allIds) },
                enabled = enabled,
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                modifier = Modifier.heightIn(min = 32.dp).testTag("toggle_all_shifts")
            ) {
                Text(
                    if (allShiftsSelected) "Bỏ chọn" else "Chọn hết",
                    style = MaterialTheme.typography.labelMedium
                )
            }
        }
    }

    ShiftSlotGrid(
        selectedShiftIds = editingShifts,
        enabled = enabled,
        onShiftChanged = { id, selected ->
            if (editingCommon) onShiftChanged(id, selected) else onDayShiftChanged(editingDayIso, id, selected)
        }
    )

    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (!editingCommon && editingDayIso in settings.selectedShiftIdsByDay) {
            OutlinedButton(
                enabled = enabled,
                onClick = { onDayShiftsChanged(editingDayIso, null) },
                modifier = Modifier.testTag("inherit_common_schedule")
            ) { Text("Dùng lịch chung") }
        }
        OutlinedButton(
            enabled = enabled,
            onClick = { onCopyDaySchedule(editingDayIso.takeIf { it > 0 }) },
            modifier = Modifier.testTag("copy_day_schedule")
        ) { Text(if (selectedDaysOfWeek.isEmpty()) "Chép cho cả tuần" else "Chép cho ngày đã chọn") }
    }

    Text(
        text = "Chỉnh giờ không thay đổi các ngày nhận ca ở phía trên. Mọi ca nghĩa là không lọc khung giờ.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ZonesTabContent(
    zones: List<PeakHourZone>,
    selectedZoneIds: Set<String>,
    syncing: Boolean,
    enabled: Boolean,
    catalogLoading: Boolean,
    catalogError: String?,
    onZoneChanged: (String, Boolean) -> Unit,
    onClearZones: () -> Unit,
    onSyncZones: () -> Unit,
    onRetryCatalog: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = "Khu vực Giờ vàng",
            style = MaterialTheme.typography.titleSmall
        )
        FilterChip(
            selected = selectedZoneIds.isEmpty(),
            enabled = enabled,
            onClick = onClearZones,
            label = { Text("Mặc định", style = MaterialTheme.typography.labelMedium) },
            modifier = Modifier.testTag("zone_default_clear")
        )
    }

    if (catalogError != null) {
        Text(
            text = catalogError,
            color = MaterialTheme.colorScheme.error,
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.testTag("zone_catalog_error")
        )
        OutlinedButton(
            onClick = onRetryCatalog,
            enabled = enabled,
            modifier = Modifier.fillMaxWidth().testTag("retry_zone_catalog")
        ) { Text("Tải lại danh sách khu vực") }
    } else if (catalogLoading) {
        Text(
            text = "Đang tải danh sách khu vực…",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    } else if (zones.isEmpty()) {
        Text(
            text = "Chưa có khu vực đã lưu. Để trống để giữ khu vực đang mở trên Grab, hoặc bấm Đồng bộ.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    } else {
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            zones.forEach { zone ->
                val selected = zone.id in selectedZoneIds
                FilterChip(
                    selected = selected,
                    enabled = enabled && (zone.isAvailable || selected),
                    onClick = { onZoneChanged(zone.id, !selected) },
                    label = {
                        Text(
                            text = if (zone.isAvailable) zone.label else "${zone.label} (cũ)",
                            style = MaterialTheme.typography.labelMedium
                        )
                    },
                    modifier = Modifier.testTag("zone_${zone.id}")
                )
            }
        }
    }

    OutlinedButton(
        onClick = onSyncZones,
        enabled = enabled && !syncing,
        modifier = Modifier.fillMaxWidth().testTag("sync_zones")
    ) {
        Icon(
            imageVector = Icons.Rounded.Sync,
            contentDescription = null,
            modifier = Modifier.size(18.dp)
        )
        Spacer(Modifier.size(6.dp))
        Text(if (syncing) "Đang đồng bộ khu vực…" else "Đồng bộ khu vực")
    }
}

@Composable
private fun TimingTabContent(
    scheduledStartEnabled: Boolean,
    scheduledStartEpochMs: Long?,
    minRefreshMinutes: Int,
    maxRefreshMinutes: Int,
    autoCancelWrongShift: Boolean,
    enabled: Boolean,
    onScheduledStartChanged: (Boolean, Long?) -> Unit,
    onRefreshRangeChanged: (Int, Int) -> Unit,
    rapidRefreshEnabled: Boolean,
    rapidRefreshIntervalMs: Long,
    onRapidRefreshChanged: (Boolean, Long) -> Unit,
    onAutoCancelWrongShiftChanged: (Boolean) -> Unit
) {
    val upcomingDays = remember { TargetDayHelper.upcomingWeekdays() }
    val zoneId = remember { ZoneId.systemDefault() }
    val initialDateTime = remember(scheduledStartEpochMs) {
        val base = scheduledStartEpochMs?.takeIf { it > 0L }?.let {
            Instant.ofEpochMilli(it).atZone(zoneId).toLocalDateTime()
        } ?: LocalDateTime.now().plusMinutes(15).withSecond(0).withNano(0)
        base
    }
    var selectedDate by remember(scheduledStartEpochMs) { mutableStateOf(initialDateTime.toLocalDate()) }
    var selectedHour by remember(scheduledStartEpochMs) { mutableIntStateOf(initialDateTime.hour) }
    var selectedMinute by remember(scheduledStartEpochMs) { mutableIntStateOf(initialDateTime.minute) }

    val computeEpoch: (LocalDate, Int, Int) -> Long = { date, hour, minute ->
        LocalDateTime.of(date, LocalTime.of(hour, minute)).atZone(zoneId).toInstant().toEpochMilli()
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text("Hẹn giờ bắt đầu", style = MaterialTheme.typography.titleSmall)
            Text(
                text = if (scheduledStartEnabled) {
                    "Tự mở Grab & canh ca đúng lúc ${String.format(Locale.US, "%02d:%02d", selectedHour, selectedMinute)} • ${TargetDayHelper.formatDayMonth(selectedDate)}"
                } else {
                    "Chạy ngay khi bấm Bắt đầu"
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Switch(
            checked = scheduledStartEnabled,
            enabled = enabled,
            onCheckedChange = { checked ->
                val candidateEpoch = computeEpoch(selectedDate, selectedHour, selectedMinute)
                val targetEpoch = if (checked && candidateEpoch <= System.currentTimeMillis()) {
                    val bumped = LocalDateTime.now().plusMinutes(5).withSecond(0).withNano(0)
                    selectedDate = bumped.toLocalDate()
                    selectedHour = bumped.hour
                    selectedMinute = bumped.minute
                    bumped.atZone(zoneId).toInstant().toEpochMilli()
                } else {
                    candidateEpoch
                }
                onScheduledStartChanged(checked, targetEpoch)
            }
        )
    }

    if (scheduledStartEnabled) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            upcomingDays.take(4).forEachIndexed { idx, day ->
                val isSelected = selectedDate == day.date
                val chipLabel = when (idx) {
                    0 -> "Hôm nay"
                    1 -> "Ngày mai"
                    else -> "${day.shortLabel} ${day.dayMonthLabel}"
                }
                FilterChip(
                    selected = isSelected,
                    enabled = enabled,
                    onClick = {
                        selectedDate = day.date
                        onScheduledStartChanged(true, computeEpoch(day.date, selectedHour, selectedMinute))
                    },
                    label = {
                        Text(
                            chipLabel,
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 1,
                            softWrap = false
                        )
                    },
                    modifier = Modifier.weight(1f)
                )
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            ClockStepper(
                label = "Giờ",
                valueText = String.format(Locale.US, "%02d", selectedHour),
                enabled = enabled,
                onStep = { delta ->
                    selectedHour = (selectedHour + delta + 24) % 24
                    onScheduledStartChanged(true, computeEpoch(selectedDate, selectedHour, selectedMinute))
                },
                modifier = Modifier.weight(1f)
            )
            ClockStepper(
                label = "Phút",
                valueText = String.format(Locale.US, "%02d", selectedMinute),
                enabled = enabled,
                onStep = { delta ->
                    selectedMinute = (selectedMinute + delta + 60) % 60
                    onScheduledStartChanged(true, computeEpoch(selectedDate, selectedHour, selectedMinute))
                },
                modifier = Modifier.weight(1f)
            )
        }
    }

    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

    ToggleRow(label = "Tải lịch nhanh", checked = rapidRefreshEnabled, enabled = enabled,
        subtitle = "Tắt để giữ nhịp tải lịch cũ 2–5 phút.",
        onCheckedChange = { onRapidRefreshChanged(it, rapidRefreshIntervalMs) })
    var rapidInput by remember(rapidRefreshIntervalMs) { mutableStateOf(rapidRefreshIntervalMs.toString()) }
    OutlinedTextField(value = rapidInput, onValueChange = { rapidInput = it },
        label = { Text("Chu kỳ (ms) · 1000 ms = 1 giây") },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        singleLine = true, modifier = Modifier.fillMaxWidth())
    TextButton(enabled = enabled && rapidInput.toLongOrNull()?.let { it in 100L..60000L } == true,
        onClick = { rapidInput.toLongOrNull()?.let { onRapidRefreshChanged(rapidRefreshEnabled, it) } }) { Text("Lưu chu kỳ tải nhanh") }
    Text("Làm mới định kỳ (khi tắt tải nhanh)", style = MaterialTheme.typography.titleSmall)
    HealthyRefreshRangeControls(
        minMinutes = minRefreshMinutes,
        maxMinutes = maxRefreshMinutes,
        enabled = enabled,
        onRangeChanged = onRefreshRangeChanged
    )
    Text(
        text = "Lỗi tải sẽ tự tải lại liên tục tới khi hết lỗi, sau đó quay lại chu kỳ " +
            "${formatRefreshRangeLabel(minRefreshMinutes, maxRefreshMinutes)}.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )

    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

    ToggleRow(
        label = "Tự hủy ca sai giờ hoặc khu vực",
        checked = autoCancelWrongShift,
        enabled = enabled,
        subtitle = "Chỉ hủy khi xác minh đủ ngày, giờ và khu vực thực tế của ca đã nhận.",
        onCheckedChange = onAutoCancelWrongShiftChanged
    )
}

@Composable
private fun ClockStepper(
    label: String,
    valueText: String,
    enabled: Boolean,
    onStep: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f)
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = { onStep(-1) },
                    enabled = enabled,
                    contentPadding = PaddingValues(0.dp),
                    modifier = Modifier.size(32.dp)
                ) { Text("−", fontWeight = FontWeight.Bold) }
                Text(
                    text = valueText,
                    style = MaterialTheme.typography.titleMedium.merge(TabularNumberStyle),
                    fontWeight = FontWeight.Bold
                )
                OutlinedButton(
                    onClick = { onStep(1) },
                    enabled = enabled,
                    contentPadding = PaddingValues(0.dp),
                    modifier = Modifier.size(32.dp)
                ) { Text("+", fontWeight = FontWeight.Bold) }
            }
        }
    }
}

@Composable
internal fun ShiftSlotGrid(
    selectedShiftIds: Set<String>,
    enabled: Boolean,
    onShiftChanged: (String, Boolean) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        TargetShift.entries.chunked(3).forEach { rowShifts ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                rowShifts.forEach { shift ->
                    val selected = shift.id in selectedShiftIds
                    val shape = RoundedCornerShape(12.dp)
                    Surface(
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 42.dp)
                            .testTag("shift_${shift.id}")
                            .clip(shape)
                            .toggleable(
                                value = selected,
                                enabled = enabled,
                                role = Role.Checkbox,
                                onValueChange = { onShiftChanged(shift.id, it) }
                            ),
                        shape = shape,
                        color = if (selected) {
                            MaterialTheme.colorScheme.primaryContainer
                        } else {
                            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f)
                        },
                        border = BorderStroke(
                            width = 1.dp,
                            color = if (selected) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.outlineVariant
                            }
                        )
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 4.dp, vertical = 10.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = shift.shortLabel,
                                style = MaterialTheme.typography.labelMedium.merge(TabularNumberStyle),
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                color = (if (selected) {
                                    MaterialTheme.colorScheme.onPrimaryContainer
                                } else {
                                    MaterialTheme.colorScheme.onSurface
                                }).copy(alpha = if (enabled) 1f else 0.5f),
                                maxLines = 1,
                                softWrap = false,
                                textAlign = TextAlign.Center
                            )
                        }
                    }
                }
                repeat(3 - rowShifts.size) {
                    Spacer(Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
internal fun HealthyRefreshRangeControls(
    minMinutes: Int,
    maxMinutes: Int,
    enabled: Boolean,
    onRangeChanged: (Int, Int) -> Unit
) {
    val (normMin, normMax) = AppSettings.normalizeHealthyRefreshMinutes(minMinutes, maxMinutes)
    Row(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        AppSettings.HEALTHY_REFRESH_PRESETS.forEach { (presetMin, presetMax) ->
            val label = "${presetMin}–${presetMax}p"
            FilterChip(
                selected = normMin == presetMin && normMax == presetMax,
                enabled = enabled,
                onClick = { onRangeChanged(presetMin, presetMax) },
                label = {
                    Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                        Text(
                            label,
                            style = MaterialTheme.typography.labelMedium.merge(TabularNumberStyle),
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                },
                modifier = Modifier
                    .weight(1f)
                    .testTag("refresh_preset_${presetMin}_${presetMax}")
            )
        }
    }
    Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        MinuteStepper(
            label = "Từ",
            minutes = normMin,
            canDecrease = enabled && normMin > AppSettings.MIN_HEALTHY_REFRESH_MINUTES,
            canIncrease = enabled && normMin < AppSettings.MAX_HEALTHY_REFRESH_MINUTES,
            decreaseTag = "refresh_min_dec",
            valueTag = "refresh_min_value",
            increaseTag = "refresh_min_inc",
            onDecrease = {
                val (nextMin, nextMax) = stepHealthyRefreshMin(normMin, normMax, -1)
                onRangeChanged(nextMin, nextMax)
            },
            onIncrease = {
                val (nextMin, nextMax) = stepHealthyRefreshMin(normMin, normMax, 1)
                onRangeChanged(nextMin, nextMax)
            },
            modifier = Modifier.weight(1f)
        )
        MinuteStepper(
            label = "Đến",
            minutes = normMax,
            canDecrease = enabled && normMax > AppSettings.MIN_HEALTHY_REFRESH_MINUTES,
            canIncrease = enabled && normMax < AppSettings.MAX_HEALTHY_REFRESH_MINUTES,
            decreaseTag = "refresh_max_dec",
            valueTag = "refresh_max_value",
            increaseTag = "refresh_max_inc",
            onDecrease = {
                val (nextMin, nextMax) = stepHealthyRefreshMax(normMin, normMax, -1)
                onRangeChanged(nextMin, nextMax)
            },
            onIncrease = {
                val (nextMin, nextMax) = stepHealthyRefreshMax(normMin, normMax, 1)
                onRangeChanged(nextMin, nextMax)
            },
            modifier = Modifier.weight(1f)
        )
    }
}

@Composable
private fun MinuteStepper(
    label: String,
    minutes: Int,
    canDecrease: Boolean,
    canIncrease: Boolean,
    decreaseTag: String,
    valueTag: String,
    increaseTag: String,
    onDecrease: () -> Unit,
    onIncrease: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f)
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                OutlinedButton(
                    onClick = onDecrease,
                    enabled = canDecrease,
                    contentPadding = PaddingValues(0.dp),
                    modifier = Modifier.size(32.dp).testTag(decreaseTag)
                ) { Text("−", fontWeight = FontWeight.Bold) }
                Text(
                    "$minutes phút",
                    style = MaterialTheme.typography.bodyMedium.merge(TabularNumberStyle),
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    softWrap = false,
                    modifier = Modifier.testTag(valueTag)
                )
                OutlinedButton(
                    onClick = onIncrease,
                    enabled = canIncrease,
                    contentPadding = PaddingValues(0.dp),
                    modifier = Modifier.size(32.dp).testTag(increaseTag)
                ) { Text("+", fontWeight = FontWeight.Bold) }
            }
        }
    }
}

internal fun formatDaysSummary(
    selectedDaysOfWeek: Set<Int>,
    today: LocalDate = LocalDate.now()
): String {
    if (selectedDaysOfWeek.isEmpty()) return "Mọi ngày"
    val ordered = TargetDayHelper.upcomingSelectedDays(selectedDaysOfWeek, today)
    if (ordered.isEmpty()) return "Mọi ngày"
    return if (ordered.size <= 3) {
        ordered.joinToString(", ") { it.shortLabel }
    } else {
        "${ordered.take(2).joinToString(", ") { it.shortLabel }} +${ordered.size - 2}"
    }
}

internal fun formatShiftsSummary(selectedShiftIds: Set<String>): String {
    if (selectedShiftIds.isEmpty()) return "Mọi ca"
    val ordered = TargetShift.entries.filter { it.id in selectedShiftIds }
    if (ordered.isEmpty()) return "Mọi ca"
    if (ordered.size == TargetShift.entries.size) return "Tất cả (9 ca)"
    return if (ordered.size <= 2) {
        ordered.joinToString(", ") { it.shortLabel }
    } else {
        "${ordered.size} khung giờ"
    }
}

internal fun weekdayScheduleLabel(dayIso: Int): String = if (dayIso == 7) "CN" else "T${dayIso + 1}"

/** Human readable per-day summaries never combine unrelated days' ranges into a union. */
internal fun formatPerDayShiftsSummary(settings: AppSettings): String {
    val enabledDays = settings.selectedDaysOfWeek.ifEmpty { (1..7).toSet() }.sorted()
    val overrides = settings.selectedShiftIdsByDay.filterKeys { it in enabledDays }
    if (overrides.isEmpty()) return formatShiftsSummary(settings.selectedShiftIds)
    val effective = enabledDays.map { settings.selectedShiftsForDay(it) }.distinct()
    if (effective.size == 1) return formatShiftsSummary(effective.single())
    val lines = if (settings.selectedDaysOfWeek.isEmpty()) {
        listOf("Chung: ${formatShiftsSummary(settings.selectedShiftIds)}") +
            overrides.toSortedMap().map { (day, ids) -> "${weekdayScheduleLabel(day)}: ${formatShiftsSummary(ids)}" }
    } else enabledDays.map { day -> "${weekdayScheduleLabel(day)}: ${formatShiftsSummary(settings.selectedShiftsForDay(day))}" }
    return lines.take(3).joinToString(" · ") + if (lines.size > 3) " · +${lines.size - 3}" else ""
}

/** These transforms run against the latest persisted value, avoiding stale popup/form snapshots. */
internal fun AppSettings.withDaySchedule(dayIso: Int, ids: Set<String>?): AppSettings {
    require(dayIso in 1..7)
    val next = if (ids == null) selectedShiftIdsByDay - dayIso
        else selectedShiftIdsByDay + (dayIso to TargetShift.normalizeSelectedIds(ids))
    return copy(selectedShiftIdsByDay = next)
}

internal fun AppSettings.withDayShiftToggled(dayIso: Int, id: String, selected: Boolean): AppSettings {
    val current = selectedShiftsForDay(dayIso)
    return withDaySchedule(dayIso, if (selected) current + id else current - id)
}

internal fun AppSettings.copyScheduleToEnabledDays(sourceDayIso: Int?): AppSettings {
    require(sourceDayIso == null || sourceDayIso in 1..7)
    val source = sourceDayIso?.let(::selectedShiftsForDay) ?: selectedShiftIds
    val targets = selectedDaysOfWeek.ifEmpty { (1..7).toSet() }
    return copy(selectedShiftIdsByDay = selectedShiftIdsByDay + targets.associateWith { source.toSet() })
}

internal fun formatZonesSummary(
    zones: List<PeakHourZone>,
    selectedZoneIds: Set<String>
): String {
    if (selectedZoneIds.isEmpty()) return "Mặc định"
    val labels = zones.filter { it.id in selectedZoneIds }.map { it.label }
    if (labels.isEmpty()) return "${selectedZoneIds.size} khu vực"
    return if (labels.size <= 2) {
        labels.joinToString(", ")
    } else {
        "${labels.first()} +${labels.size - 1}"
    }
}

internal fun formatScheduledStartSummary(
    enabled: Boolean,
    epochMs: Long?,
    zoneId: ZoneId = ZoneId.systemDefault()
): String {
    if (!enabled || epochMs == null || epochMs <= 0L) return "Chạy ngay"
    val dt = Instant.ofEpochMilli(epochMs).atZone(zoneId).toLocalDateTime()
    val timeText = dt.format(DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT))
    val dateText = dt.format(DateTimeFormatter.ofPattern("dd/MM", Locale.ROOT))
    return "$timeText • $dateText"
}

internal fun formatScheduledClock(
    epochMs: Long?,
    zoneId: ZoneId = ZoneId.systemDefault()
): String {
    if (epochMs == null || epochMs <= 0L) return "--:--"
    return Instant.ofEpochMilli(epochMs).atZone(zoneId)
        .format(DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT))
}

internal fun stepHealthyRefreshMin(currentMin: Int, currentMax: Int, delta: Int): Pair<Int, Int> {
    val (normMin, normMax) = AppSettings.normalizeHealthyRefreshMinutes(currentMin, currentMax)
    val nextMin = (normMin + delta).coerceIn(
        AppSettings.MIN_HEALTHY_REFRESH_MINUTES,
        AppSettings.MAX_HEALTHY_REFRESH_MINUTES
    )
    return AppSettings.normalizeHealthyRefreshMinutes(nextMin, maxOf(normMax, nextMin))
}

internal fun stepHealthyRefreshMax(currentMin: Int, currentMax: Int, delta: Int): Pair<Int, Int> {
    val (normMin, normMax) = AppSettings.normalizeHealthyRefreshMinutes(currentMin, currentMax)
    val nextMax = (normMax + delta).coerceIn(
        AppSettings.MIN_HEALTHY_REFRESH_MINUTES,
        AppSettings.MAX_HEALTHY_REFRESH_MINUTES
    )
    return AppSettings.normalizeHealthyRefreshMinutes(minOf(normMin, nextMax), nextMax)
}

internal fun validHealthyRefreshRange(minInput: String, maxInput: String): Pair<Int, Int>? {
    val min = minInput.trim().toIntOrNull() ?: return null
    val max = maxInput.trim().toIntOrNull() ?: return null
    val allowed = AppSettings.MIN_HEALTHY_REFRESH_MINUTES..AppSettings.MAX_HEALTHY_REFRESH_MINUTES
    return if (min in allowed && max in allowed && min <= max) min to max else null
}

internal fun formatRefreshRangeLabel(minMinutes: Int, maxMinutes: Int): String {
    val (normMin, normMax) = AppSettings.normalizeHealthyRefreshMinutes(minMinutes, maxMinutes)
    return if (normMin == normMax) "$normMin phút" else "$normMin–$normMax phút"
}

internal fun formatCountdown(remainingMs: Long): String {
    val clamped = remainingMs.coerceAtLeast(0L)
    val totalSeconds = clamped / 1_000L + if (clamped % 1_000L > 0L) 1L else 0L
    val minutes = totalSeconds / 60L
    val seconds = totalSeconds % 60L
    return String.format(Locale.US, "%02d:%02d", minutes, seconds)
}

internal fun formatLongCountdown(remainingMs: Long): String {
    val clamped = remainingMs.coerceAtLeast(0L)
    val totalSeconds = clamped / 1_000L + if (clamped % 1_000L > 0L) 1L else 0L
    val hours = totalSeconds / 3_600L
    val minutes = (totalSeconds % 3_600L) / 60L
    val seconds = totalSeconds % 60L
    return String.format(Locale.US, "%02d:%02d:%02d", hours, minutes, seconds)
}

internal fun watchPhaseBadgeLabel(
    phase: WatchPhase,
    errorRetryCount: Int = 0,
    scheduledStartEpochMs: Long? = null
): String = when (phase) {
    WatchPhase.IDLE -> "Sẵn sàng"
    WatchPhase.SCHEDULED_WAIT -> "Hẹn chạy ${formatScheduledClock(scheduledStartEpochMs)}"
    WatchPhase.LAUNCHING -> "Đang mở Grab"
    WatchPhase.NAVIGATING -> "Đang vào lịch"
    WatchPhase.SELECTING_ZONE -> "Đang chọn khu vực"
    WatchPhase.SELECTING_DAY -> "Đang chọn ngày"
    WatchPhase.WATCHING -> "Đang canh ca"
    WatchPhase.REFRESHING -> "Đang tải lại"
    WatchPhase.ERROR_RETRYING ->
        if (errorRetryCount > 0) "Lỗi tải • Thử lại #$errorRetryCount" else "Lỗi tải • Thử lại"
    WatchPhase.REGISTERING -> "Đang đăng ký"
    WatchPhase.CANCELING -> "Đang hủy ca"
    WatchPhase.SYNCING -> "Đồng bộ vùng"
    WatchPhase.PAUSED -> "Tạm dừng"
    WatchPhase.STOPPED -> "Sẵn sàng"
    WatchPhase.ERROR -> "Lỗi"
}

@Deprecated("Use WatchConfigSummaryCard and WatchConfigModalSheet.")
@Composable
fun BookingPreferencesSection(
    settings: AppSettings,
    zones: List<PeakHourZone>,
    runtime: BookingRuntimeState,
    saving: Boolean,
    onShiftChanged: (String, Boolean) -> Unit,
    onZoneChanged: (String, Boolean) -> Unit,
    onDryRunChanged: (Boolean) -> Unit,
    onSyncZones: () -> Unit,
    onIntervalChanged: (Long) -> Unit = {},
    catalogLoading: Boolean = false,
    catalogError: String? = null,
    onRetryCatalog: () -> Unit = {}
) {
    SectionCard("Ca và khu vực đăng ký") {
        ToggleRow("Chạy thử trên ứng dụng mô phỏng", settings.dryRunMode, onCheckedChange = onDryRunChanged)
        ShiftSlotGrid(
            selectedShiftIds = settings.selectedShiftIds,
            enabled = !saving,
            onShiftChanged = onShiftChanged
        )
        OutlinedButton(
            onClick = onSyncZones,
            enabled = !saving && runtime.phase != BookingPhase.SYNCING,
            modifier = Modifier.fillMaxWidth().testTag("sync_zones")
        ) { Text("Đồng bộ khu vực") }
        if (catalogError != null) {
            Text(catalogError, color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("zone_catalog_error"))
            OutlinedButton(
                onClick = onRetryCatalog,
                enabled = !saving,
                modifier = Modifier.fillMaxWidth().testTag("retry_zone_catalog")
            ) { Text("Tải lại") }
        } else if (!catalogLoading) {
            zones.forEach { zone ->
                val selected = zone.id in settings.selectedZoneIds
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("zone_${zone.id}")
                        .toggleable(selected, enabled = !saving && (zone.isAvailable || selected), role = Role.Checkbox) {
                            onZoneChanged(zone.id, it)
                        },
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Checkbox(checked = selected, onCheckedChange = null)
                    Text(zone.label, modifier = Modifier.weight(1f))
                }
            }
        }
    }
    @Suppress("DEPRECATION")
    PollingSpeedSection(settings.refreshIntervalMs, onIntervalChanged)
}

@Deprecated("Use HealthyRefreshRangeControls for passive continuous watch 2–5 minute refresh cadence.")
@Composable
fun PollingSpeedSection(intervalMs: Long, onIntervalChanged: (Long) -> Unit) {
    var input by rememberSaveable(intervalMs) { mutableStateOf(intervalMs.toString()) }
    val parsed = validPollingInterval(input)
    SectionCard("Chu kỳ làm mới") {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            listOf(200L to "Nhanh", 500L to "Thường", 1_000L to "Ổn định").forEach { (value, label) ->
                FilterChip(
                    selected = intervalMs == value,
                    onClick = { input = value.toString(); onIntervalChanged(value) },
                    label = { Column { Text(label); Text("$value ms") } },
                    modifier = Modifier.weight(1f).testTag("interval_$value")
                )
            }
        }
        OutlinedTextField(
            value = input,
            onValueChange = { input = it },
            label = { Text("Chu kỳ tải ca (ms)") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            singleLine = true,
            isError = parsed == null,
            supportingText = {
                Text("Nhập số nguyên từ ${ScanBudgetPolicy.MIN_INTERVAL_MS} đến ${ScanBudgetPolicy.MAX_INTERVAL_MS} ms.")
            },
            modifier = Modifier.fillMaxWidth().testTag("custom_polling_interval")
        )
        Button(
            onClick = { parsed?.let(onIntervalChanged) },
            enabled = parsed != null,
            modifier = Modifier.fillMaxWidth().testTag("apply_polling_interval")
        ) { Text("Áp dụng") }
    }
}

internal fun validPollingInterval(input: String): Long? = input.trim().toLongOrNull()
    ?.takeIf { it in ScanBudgetPolicy.MIN_INTERVAL_MS..ScanBudgetPolicy.MAX_INTERVAL_MS }
