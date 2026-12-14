package com.autoregistershift.ui

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.autoregistershift.automation.AutomationController
import com.autoregistershift.automation.AutomationState
import com.autoregistershift.automation.RunButtonPolicy
import com.autoregistershift.automation.StateSnapshot
import com.autoregistershift.automation.WatchPhase
import com.autoregistershift.automation.WrongShiftAlert
import com.autoregistershift.automation.agents.BookingPhase
import com.autoregistershift.data.SettingsRepository
import com.autoregistershift.data.ZoneRepository
import com.autoregistershift.model.AppSettings
import com.autoregistershift.model.BookingSuccessRecord
import com.autoregistershift.service.FloatingOverlayService
import com.autoregistershift.ui.components.FlatCard
import com.autoregistershift.ui.theme.TabularNumberStyle
import com.autoregistershift.util.PackageUtils
import com.autoregistershift.util.TargetDayHelper
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun MainScreen(
    bookedRecords: List<BookingSuccessRecord> = emptyList(),
    onOpenBooked: () -> Unit = {},
    onSettings: () -> Unit,
    @Suppress("UNUSED_PARAMETER") onCoordinates: () -> Unit = {},
    @Suppress("UNUSED_PARAMETER") onLogs: () -> Unit = onOpenBooked
) {
    val context = LocalContext.current
    val repository = remember { SettingsRepository(context.applicationContext) }
    val storedSettings by repository.settings.collectAsStateWithLifecycle(initialValue = null)
    val settings = storedSettings ?: AppSettings()
    val zoneRepository = remember { ZoneRepository(context.applicationContext) }
    val bookingPackage = settings.effectiveTargetPackage
    var catalogReload by remember { mutableIntStateOf(0) }
    val zoneFlow = remember(bookingPackage, catalogReload) {
        zoneRepository.zones(bookingPackage).asZoneCatalogUiState(bookingPackage)
    }
    val observedCatalog by zoneFlow.collectAsStateWithLifecycle(initialValue = ZoneCatalogUiState(bookingPackage))
    val catalog = observedCatalog.takeIf { it.packageName == bookingPackage } ?: ZoneCatalogUiState(bookingPackage)
    val zones = catalog.zones
    val bookingRuntime by AutomationController.bookingState.collectAsStateWithLifecycle()
    val runtime by AutomationController.state.collectAsStateWithLifecycle()
    var savingPreferences by remember { mutableStateOf(false) }
    var activeSheetTab by remember { mutableStateOf<ConfigSheetTab?>(null) }
    val scope = rememberCoroutineScope()

    var permissionRefresh by remember { mutableIntStateOf(0) }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) permissionRefresh++
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    @Suppress("UNUSED_VARIABLE")
    val refreshToken = permissionRefresh
    val accessibilityGranted = PackageUtils.isAccessibilityEnabled(context)
    val accessibilityConnected by com.autoregistershift.service.AutoRegisterAccessibilityService.connectionState.collectAsStateWithLifecycle()
    val accessibilityEnabled = accessibilityGranted && accessibilityConnected
    val overlayEnabled = Settings.canDrawOverlays(context)
    val isOverlayShowing by FloatingOverlayService.isShowingFlow.collectAsStateWithLifecycle()

    val tickTargetEpoch = runtime.scheduledStartEpochMs?.takeIf { runtime.watchPhase == WatchPhase.SCHEDULED_WAIT }
        ?: runtime.nextRefreshAtEpochMs
    var nowEpochMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(tickTargetEpoch) {
        if (tickTargetEpoch != null) {
            while (true) {
                nowEpochMs = System.currentTimeMillis()
                delay(1_000L)
            }
        }
    }
    val currentEpochMs = maxOf(nowEpochMs, System.currentTimeMillis())
    val remainingRefreshMs = runtime.nextRefreshAtEpochMs?.let { (it - currentEpochMs).coerceAtLeast(0L) }
    val remainingScheduledMs = runtime.scheduledStartEpochMs
        ?.takeIf { runtime.watchPhase == WatchPhase.SCHEDULED_WAIT }
        ?.let { (it - currentEpochMs).coerceAtLeast(0L) }

    val updateBookingPreferences: ((AppSettings) -> AppSettings) -> Unit = { transform ->
        if (!savingPreferences && storedSettings != null) {
            savingPreferences = true
            scope.launch {
                try {
                    AutomationController.updateBookingPreferences(context, transform)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    withContext(Dispatchers.Main.immediate) {
                        Toast.makeText(context, "Không thể lưu lựa chọn: ${failure.message}", Toast.LENGTH_LONG).show()
                    }
                } finally {
                    savingPreferences = false
                }
            }
        }
    }

    val saveSettingsDirect: (suspend () -> Unit) -> Unit = { block ->
        if (!savingPreferences && storedSettings != null) {
            savingPreferences = true
            scope.launch {
                try {
                    block()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    withContext(Dispatchers.Main.immediate) {
                        Toast.makeText(context, "Không thể lưu: ${failure.message}", Toast.LENGTH_LONG).show()
                    }
                } finally {
                    savingPreferences = false
                }
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        TopHeaderBar(
            dryRunMode = settings.dryRunMode,
            overlayActive = isOverlayShowing,
            onToggleOverlay = {
                if (!overlayEnabled) {
                    context.startActivity(
                        Intent(
                            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                            Uri.parse("package:${context.packageName}")
                        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                    Toast.makeText(context, "Hãy cấp quyền Hiển thị trên ứng dụng khác", Toast.LENGTH_LONG).show()
                } else {
                    val nextShow = !isOverlayShowing
                    if (nextShow) {
                        FloatingOverlayService.show(context)
                    } else {
                        FloatingOverlayService.hide(context)
                    }
                    scope.launch { repository.setShowOverlay(nextShow) }
                }
            },
            onSettings = onSettings
        )

        PermissionSetupStrip(
            accessibilityEnabled = accessibilityEnabled,
            accessibilityGranted = accessibilityGranted,
            overlayEnabled = overlayEnabled,
            onOpenAccessibility = {
                context.startActivity(
                    Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            },
            onOpenOverlay = {
                context.startActivity(
                    Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:${context.packageName}")
                    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
        )

        HeroControlCard(
            snapshot = runtime,
            remainingRefreshMs = remainingRefreshMs,
            remainingScheduledMs = remainingScheduledMs,
            canPressStart = storedSettings != null &&
                !savingPreferences &&
                bookingRuntime.phase != BookingPhase.SYNCING &&
                RunButtonPolicy.canStart(runtime.state),
            onStartOrResume = {
                when {
                    runtime.state == AutomationState.PAUSED && AutomationController.isSynchronizing ->
                        AutomationController.startOrResume(context)
                    !accessibilityEnabled -> Toast.makeText(
                        context, "Hãy bật quyền Trợ năng trước", Toast.LENGTH_LONG
                    ).show()
                    bookingPackage.isBlank() -> Toast.makeText(
                        context, "Hãy chọn ứng dụng mục tiêu trong Cài đặt", Toast.LENGTH_LONG
                    ).show()
                    else -> {
                        if (settings.showOverlay && overlayEnabled && !isOverlayShowing) {
                            FloatingOverlayService.show(context)
                        }
                        AutomationController.startOrResume(context, launchTarget = true)
                    }
                }
            },
            onStartNow = {
                if (!accessibilityEnabled) {
                    Toast.makeText(context, "Hãy bật quyền Trợ năng trước", Toast.LENGTH_LONG).show()
                } else {
                    if (settings.showOverlay && overlayEnabled && !isOverlayShowing) {
                        FloatingOverlayService.show(context)
                    }
                    AutomationController.startNow(context)
                }
            },
            onPause = AutomationController::pause,
            onStop = AutomationController::stop,
            onManualRefresh = {
                if (!AutomationController.requestManualRefresh()) {
                    Toast.makeText(context, "Chưa thể tải lại ở trạng thái hiện tại", Toast.LENGTH_SHORT).show()
                }
            }
        )

        runtime.wrongShiftAlert?.let { alert ->
            WrongShiftAlertCard(
                alert = alert,
                onCancelShift = {
                    if (!accessibilityEnabled) {
                        Toast.makeText(context, "Hãy bật quyền Trợ năng để hủy ca", Toast.LENGTH_LONG).show()
                    } else {
                        AutomationController.cancelWrongShift(context)
                    }
                },
                onDismiss = AutomationController::dismissWrongShiftAlert
            )
        }

        WatchConfigSummaryCard(
            settings = settings,
            zones = zones,
            onOpenTab = { activeSheetTab = it }
        )

        if (bookedRecords.isNotEmpty()) {
            UpcomingBookedPeekCard(
                records = bookedRecords,
                onSeeAll = onOpenBooked
            )
        }
    }

    activeSheetTab?.let { currentTab ->
        WatchConfigModalSheet(
            initialTab = currentTab,
            settings = settings,
            zones = zones,
            runtime = bookingRuntime,
            saving = savingPreferences || storedSettings == null,
            catalogLoading = catalog.isLoading,
            catalogError = catalog.errorMessage,
            onDismiss = { activeSheetTab = null },
            onSelectTab = { activeSheetTab = it },
            onDayToggled = { dayIso, selected ->
                updateBookingPreferences { current ->
                    val nextDays = if (selected) current.selectedDaysOfWeek + dayIso else current.selectedDaysOfWeek - dayIso
                    current.copy(selectedDaysOfWeek = AppSettings.normalizeDaysOfWeek(nextDays))
                }
            },
            onClearDays = {
                updateBookingPreferences { it.copy(selectedDaysOfWeek = emptySet()) }
            },
            onShiftChanged = { id, selected ->
                updateBookingPreferences { current ->
                    current.copy(selectedShiftIds = if (selected) current.selectedShiftIds + id else current.selectedShiftIds - id)
                }
            },
            onShiftsChanged = { ids ->
                updateBookingPreferences { it.copy(selectedShiftIds = ids) }
            },
            onDayShiftChanged = { dayIso, id, selected ->
                updateBookingPreferences { current -> current.withDayShiftToggled(dayIso, id, selected) }
            },
            onDayShiftsChanged = { dayIso, ids ->
                updateBookingPreferences { current -> current.withDaySchedule(dayIso, ids) }
            },
            onCopyDaySchedule = { sourceDayIso ->
                updateBookingPreferences { current -> current.copyScheduleToEnabledDays(sourceDayIso) }
            },
            onZoneChanged = { id, selected ->
                updateBookingPreferences { current ->
                    current.copy(selectedZoneIds = if (selected) current.selectedZoneIds + id else current.selectedZoneIds - id)
                }
            },
            onClearZones = {
                updateBookingPreferences { it.copy(selectedZoneIds = emptySet()) }
            },
            onSyncZones = {
                when {
                    !accessibilityEnabled -> Toast.makeText(context, "Hãy bật quyền Trợ năng trước", Toast.LENGTH_LONG).show()
                    bookingPackage.isBlank() -> Toast.makeText(context, "Hãy chọn ứng dụng mục tiêu", Toast.LENGTH_LONG).show()
                    else -> {
                        activeSheetTab = null
                        AutomationController.syncZones(context)
                    }
                }
            },
            onRetryCatalog = { catalogReload++ },
            onScheduledStartChanged = { enabled, epochMs ->
                AutomationController.setScheduledStart(context, enabled, epochMs)
            },
            onRapidRefreshChanged = { enabled, interval ->
                AutomationController.setRapidRefresh(context, enabled, interval)
            },
            onRefreshRangeChanged = { minMin, maxMin ->
                AutomationController.setHealthyRefreshRange(context, minMin, maxMin)
            },
            onAutoCancelWrongShiftChanged = { enabled ->
                saveSettingsDirect { repository.setAutoCancelWrongShift(enabled) }
            }
        )
    }
}

@Composable
private fun TopHeaderBar(
    dryRunMode: Boolean,
    overlayActive: Boolean,
    onToggleOverlay: () -> Unit,
    onSettings: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.weight(1f),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = "AutoDkCa",
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onBackground
            )
            if (dryRunMode) {
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = MaterialTheme.colorScheme.secondaryContainer
                ) {
                    Text(
                        text = "Mô phỏng",
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSecondaryContainer
                    )
                }
            }
        }

        Surface(
            modifier = Modifier
                .clip(RoundedCornerShape(999.dp))
                .clickable(onClick = onToggleOverlay),
            shape = RoundedCornerShape(999.dp),
            color = if (overlayActive) {
                MaterialTheme.colorScheme.primaryContainer
            } else {
                MaterialTheme.colorScheme.surface
            },
            border = BorderStroke(
                width = 1.dp,
                color = if (overlayActive) {
                    MaterialTheme.colorScheme.primary.copy(alpha = 0.4f)
                } else {
                    MaterialTheme.colorScheme.outlineVariant
                }
            )
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 11.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Icon(
                    imageVector = if (overlayActive) Icons.Rounded.Layers else Icons.Outlined.Layers,
                    contentDescription = "Nút nổi",
                    tint = if (overlayActive) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    modifier = Modifier.size(16.dp)
                )
                Text(
                    text = "Nổi",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = if (overlayActive) {
                        MaterialTheme.colorScheme.onPrimaryContainer
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    }
                )
            }
        }

        IconButton(onClick = onSettings) {
            Icon(
                imageVector = Icons.Outlined.Settings,
                contentDescription = "Cài đặt",
                tint = MaterialTheme.colorScheme.onSurface
            )
        }
    }
}

@Composable
private fun PermissionSetupStrip(
    accessibilityEnabled: Boolean,
    accessibilityGranted: Boolean,
    overlayEnabled: Boolean,
    onOpenAccessibility: () -> Unit,
    onOpenOverlay: () -> Unit
) {
    FlatCard(
        cornerRadius = 20.dp,
        containerColor = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f),
        borderColor = MaterialTheme.colorScheme.secondary.copy(alpha = 0.3f),
        contentPadding = 14.dp
    ) {
        Text(
            text = when {
                accessibilityEnabled -> "Trợ năng đang hoạt động"
                accessibilityGranted -> "Trợ năng chưa kết nối • mở Trợ năng để tắt rồi bật lại"
                else -> "Bật Trợ năng để tự động nhận ca"
            },
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSecondaryContainer
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Button(
                onClick = onOpenAccessibility,
                modifier = Modifier.weight(1f),
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.secondary,
                    contentColor = MaterialTheme.colorScheme.onSecondary
                )
            ) { Text("Mở Trợ năng") }
            if (!overlayEnabled) {
                OutlinedButton(
                    onClick = onOpenOverlay,
                    modifier = Modifier.weight(1f)
                ) { Text("Bật Nút nổi") }
            }
        }
    }
}

@Composable
private fun HeroControlCard(
    snapshot: StateSnapshot,
    remainingRefreshMs: Long?,
    remainingScheduledMs: Long?,
    canPressStart: Boolean,
    onStartOrResume: () -> Unit,
    onStartNow: () -> Unit,
    onPause: () -> Unit,
    onStop: () -> Unit,
    onManualRefresh: () -> Unit
) {
    val phase = snapshot.watchPhase
    val isErrorState = phase == WatchPhase.ERROR_RETRYING ||
        phase == WatchPhase.ERROR ||
        snapshot.isLoadErrorActive
    val isErrorRetrying = phase == WatchPhase.ERROR_RETRYING || snapshot.isLoadErrorActive
    val isAmberState = phase == WatchPhase.SCHEDULED_WAIT || phase == WatchPhase.PAUSED
    val isActiveRun = RunButtonPolicy.canStop(snapshot.state)

    val dotColor = when {
        isErrorState -> MaterialTheme.colorScheme.error
        isAmberState -> MaterialTheme.colorScheme.secondary
        phase in setOf(
            WatchPhase.WATCHING,
            WatchPhase.REGISTERING,
            WatchPhase.REFRESHING,
            WatchPhase.LAUNCHING,
            WatchPhase.NAVIGATING,
            WatchPhase.SELECTING_ZONE,
            WatchPhase.SELECTING_DAY,
            WatchPhase.SYNCING
        ) -> MaterialTheme.colorScheme.primary
        phase == WatchPhase.CANCELING -> MaterialTheme.colorScheme.error
        else -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
    }

    val statusHeadline = watchPhaseBadgeLabel(
        phase = phase,
        errorRetryCount = snapshot.errorRetryCount,
        scheduledStartEpochMs = snapshot.scheduledStartEpochMs
    )

    val subline = when {
        phase == WatchPhase.SCHEDULED_WAIT && snapshot.scheduledStartEpochMs != null -> {
            val dt = Instant.ofEpochMilli(snapshot.scheduledStartEpochMs)
                .atZone(ZoneId.systemDefault())
                .toLocalDateTime()
            val timeStr = dt.format(DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT))
            val dayStr = "${TargetDayHelper.shortWeekdayLabel(dt.toLocalDate())} ${TargetDayHelper.formatDayMonth(dt.toLocalDate())}"
            val countdown = remainingScheduledMs?.let(::formatLongCountdown) ?: "--:--:--"
            "Bắt đầu sau $countdown • $timeStr $dayStr"
        }
        isErrorRetrying -> "Đang tự tải lại liên tục cho đến khi màn hình ổn định"
        phase == WatchPhase.ERROR -> snapshot.message.ifBlank { "Đã dừng do lỗi" }
        phase == WatchPhase.WATCHING && remainingRefreshMs != null ->
            "Làm mới định kỳ sau ${formatCountdown(remainingRefreshMs)}"
        phase == WatchPhase.WATCHING -> "Đang canh liên tục, tự bấm ngay khi có ca"
        phase == WatchPhase.PAUSED -> snapshot.message.ifBlank { "Đã tạm dừng" }
        phase == WatchPhase.IDLE || phase == WatchPhase.STOPPED ->
            "Mở Grab → vào lịch → chọn khu vực & ngày → canh ca 0ms"
        else -> snapshot.message
    }

    val contextMeta = buildList {
        snapshot.activeDayLabel?.takeIf { it.isNotBlank() }?.let { add(it) }
        snapshot.activeZoneLabel?.takeIf { it.isNotBlank() }?.let { add(it) }
    }

    val showMetrics = isActiveRun || snapshot.scannedCount > 0 || snapshot.successCount > 0

    FlatCard(
        cornerRadius = 24.dp,
        borderColor = when {
            isErrorState -> MaterialTheme.colorScheme.error.copy(alpha = 0.35f)
            isAmberState -> MaterialTheme.colorScheme.secondary.copy(alpha = 0.35f)
            else -> MaterialTheme.colorScheme.outlineVariant
        },
        contentPadding = 18.dp
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(10.dp)
                    .clip(CircleShape)
                    .background(dotColor)
            )
            Text(
                text = statusHeadline,
                style = MaterialTheme.typography.titleLarge.merge(TabularNumberStyle),
                color = if (isErrorState) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f)
            )
        }

        Text(
            text = subline,
            style = MaterialTheme.typography.bodyMedium.merge(TabularNumberStyle),
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        if (contextMeta.isNotEmpty() || showMetrics) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = contextMeta.joinToString(" · "),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.weight(1f, fill = false)
                )
                if (showMetrics) {
                    Text(
                        text = "Quét ${snapshot.scannedCount} · Nhận ${snapshot.successCount}",
                        style = MaterialTheme.typography.labelMedium.merge(TabularNumberStyle),
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

        if (RunButtonPolicy.canStartNow(snapshot)) {
            Button(
                onClick = onStartNow,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                shape = RoundedCornerShape(999.dp)
            ) {
                Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(20.dp))
                Spacer(Modifier.size(6.dp))
                Text("Chạy ngay")
            }
        } else if (RunButtonPolicy.canStart(snapshot.state)) {
            Button(
                onClick = onStartOrResume,
                enabled = canPressStart,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                shape = RoundedCornerShape(999.dp)
            ) {
                Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(20.dp))
                Spacer(Modifier.size(6.dp))
                Text(if (snapshot.state == AutomationState.PAUSED) "Tiếp tục" else "Bắt đầu")
            }
        } else {
            Button(
                onClick = onPause,
                enabled = RunButtonPolicy.canPause(snapshot.state),
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                shape = RoundedCornerShape(999.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.secondaryContainer,
                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer
                )
            ) {
                Icon(Icons.Rounded.Pause, contentDescription = null, modifier = Modifier.size(20.dp))
                Spacer(Modifier.size(6.dp))
                Text("Tạm dừng")
            }
        }

        if (isActiveRun) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = onStop,
                    modifier = Modifier.weight(1f).heightIn(min = 42.dp),
                    shape = RoundedCornerShape(999.dp)
                ) {
                    Icon(Icons.Rounded.Stop, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.size(4.dp))
                    Text("Dừng")
                }
                if (RunButtonPolicy.canManualRefresh(snapshot)) {
                    OutlinedButton(
                        onClick = onManualRefresh,
                        modifier = Modifier.weight(1f).heightIn(min = 42.dp),
                        shape = RoundedCornerShape(999.dp)
                    ) {
                        Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.size(4.dp))
                        Text("Tải lại")
                    }
                }
            }
        }
    }
}

@Composable
private fun WrongShiftAlertCard(
    alert: WrongShiftAlert,
    onCancelShift: () -> Unit,
    onDismiss: () -> Unit
) {
    FlatCard(
        cornerRadius = 20.dp,
        containerColor = MaterialTheme.colorScheme.errorContainer,
        borderColor = MaterialTheme.colorScheme.error.copy(alpha = 0.35f),
        contentPadding = 14.dp
    ) {
        Text(
            text = "${alert.reason} · ${alert.displayLine}",
            style = MaterialTheme.typography.titleSmall.merge(TabularNumberStyle),
            color = MaterialTheme.colorScheme.onErrorContainer
        )
        Text(
            text = "Khu vực thực tế: ${alert.actualZone ?: "Chưa xác minh"}",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onErrorContainer
        )
        if (!alert.canCancel) {
            Text(
                text = "Chưa đủ thông tin để hủy đúng ca. Hãy kiểm tra ca trong ứng dụng nhận cuốc.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onErrorContainer
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Button(
                onClick = onCancelShift,
                enabled = alert.canCancel,
                modifier = Modifier.weight(1f),
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.error,
                    contentColor = MaterialTheme.colorScheme.onError
                )
            ) { Text("Hủy ca") }
            OutlinedButton(
                onClick = onDismiss,
                modifier = Modifier.weight(1f)
            ) { Text("Bỏ qua") }
        }
    }
}

@Composable
private fun UpcomingBookedPeekCard(
    records: List<BookingSuccessRecord>,
    onSeeAll: () -> Unit
) {
    FlatCard(cornerRadius = 20.dp, contentPadding = 14.dp) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Sắp tới (${records.size})",
                style = MaterialTheme.typography.titleSmall
            )
            TextButton(
                onClick = onSeeAll,
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                modifier = Modifier.heightIn(min = 32.dp)
            ) {
                Text("Xem tất cả →", style = MaterialTheme.typography.labelLarge)
            }
        }
        records.take(2).forEach { record ->
            Text(
                text = record.displayLine,
                style = MaterialTheme.typography.bodyMedium.merge(TabularNumberStyle),
                color = MaterialTheme.colorScheme.onSurface
            )
        }
    }
}
