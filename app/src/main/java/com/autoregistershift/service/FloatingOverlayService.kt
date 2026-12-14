package com.autoregistershift.service

import android.annotation.SuppressLint
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.graphics.Rect
import android.net.Uri
import android.os.IBinder
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Toast
import com.autoregistershift.MainActivity
import com.autoregistershift.automation.AutomationController
import com.autoregistershift.automation.AutomationState
import com.autoregistershift.automation.KeepScreenOnPolicy
import com.autoregistershift.automation.RunButtonPolicy
import com.autoregistershift.automation.StateSnapshot
import com.autoregistershift.automation.WatchPhase
import com.autoregistershift.data.LogRepository
import com.autoregistershift.model.LogEntry
import com.autoregistershift.data.BookingSuccessLogRepository
import com.autoregistershift.data.SettingsRepository
import com.autoregistershift.data.ZoneRepository
import com.autoregistershift.model.AppSettings
import com.autoregistershift.model.BookingSuccessRecord
import com.autoregistershift.model.PeakHourZone
import com.autoregistershift.model.TargetShift
import com.autoregistershift.service.overlay.BookedRecordUiModel
import com.autoregistershift.service.overlay.DayChipUiModel
import com.autoregistershift.service.overlay.LiquidGlassBlurController
import com.autoregistershift.service.overlay.LiquidGlassOverlayView
import com.autoregistershift.service.overlay.OverlayBoundsHelper
import com.autoregistershift.service.overlay.OverlayStatusTone
import com.autoregistershift.service.overlay.OverlayTab
import com.autoregistershift.service.overlay.OverlayUiModel
import com.autoregistershift.service.overlay.OverlayViewCallbacks
import com.autoregistershift.service.overlay.ShiftChipUiModel
import com.autoregistershift.service.overlay.WrongShiftBannerUiModel
import com.autoregistershift.service.overlay.ZoneChipUiModel
import com.autoregistershift.service.overlay.scheduledOverlayOptions
import com.autoregistershift.util.TargetDayHelper
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Collapsible & expandable ultra-clear Liquid Glass overlay window.
 * Keeps `FLAG_NOT_FOCUSABLE | FLAG_NOT_TOUCH_MODAL` in both modes so Grab stays focused
 * and AccessibilityService continues reading the target schedule uninterrupted.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@SuppressLint("StaticFieldLeak")
class FloatingOverlayService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var windowManager: WindowManager
    private lateinit var settingsRepository: SettingsRepository
    private lateinit var zoneRepository: ZoneRepository
    private lateinit var bookingLogRepository: BookingSuccessLogRepository

    private var overlayView: LiquidGlassOverlayView? = null
    private var overlayParams: WindowManager.LayoutParams? = null
    private var blurController: LiquidGlassBlurController? = null

    private var rapidRefreshDialog: android.app.AlertDialog? = null
    private var countdownJob: Job? = null
    private var bankingConfirmJob: Job? = null
    private var cancelConfirmJob: Job? = null

    private var currentSettings = AppSettings()
    private var currentSnapshot = StateSnapshot()
    private var currentZones: List<PeakHourZone> = emptyList()
    private var currentBookedRecords: List<BookingSuccessRecord> = emptyList()
    private var currentEvents: List<LogEntry> = emptyList()
    private var editingDayIso: Int = LocalDate.now().dayOfWeek.value
    private var isExpanded = false
    private var activeTab: OverlayTab? = null
    private var bankingConfirmPending = false
    private var pendingCancelRecordId: String? = null

    private var draftScheduledDate: LocalDate = LocalDate.now()
    private var draftScheduledHour: Int = 6
    private var draftScheduledMinute: Int = 0
    private var lastSyncedScheduledEpoch: Long? = null

    private var collapsedAnchorX: Int? = null
    private var collapsedAnchorY: Int? = null
    private var draggedWhileExpanded = false

    private val callbacks = object : OverlayViewCallbacks {
        override fun readWindowPosition(): Pair<Int, Int>? =
            overlayParams?.let { it.x to it.y }

        override fun onDragTo(x: Int, y: Int) {
            val view = overlayView ?: return
            val params = overlayParams ?: return
            val viewport = OverlayBoundsHelper.usableViewport(this@FloatingOverlayService, windowManager)
            val width = view.root.width.takeIf { it > 0 } ?: return
            val height = view.root.height.takeIf { it > 0 } ?: return
            val (clampedX, clampedY) = OverlayBoundsHelper.clampPosition(x, y, width, height, viewport, edgeMarginPx = 0)
            params.x = clampedX
            params.y = clampedY
            if (isExpanded) draggedWhileExpanded = true
            runCatching { windowManager.updateViewLayout(view.root, params) }
        }

        override fun onDragFinished() {
            val params = overlayParams ?: return
            clampCurrentLayout()
            if (!isExpanded) {
                collapsedAnchorX = params.x
                collapsedAnchorY = params.y
                savePosition(params)
            }
        }

        override fun onPlayPauseClick() {
            clearTransientConfirms()
            if (RunButtonPolicy.canPause(currentSnapshot.state)) {
                AutomationController.pause()
                return
            }
            if (!RunButtonPolicy.canStart(currentSnapshot.state)) return
            val started = runCatching {
                AutomationController.startOrResume(applicationContext, launchTarget = true)
            }.onFailure { error ->
                showFeedback("Không thể bắt đầu: ${error.message.orEmpty()}")
            }.isSuccess
            if (started && isExpanded) {
                setExpanded(false)
            }
        }

        override fun onStartNowClick() {
            clearTransientConfirms()
            if (RunButtonPolicy.canStartNow(currentSnapshot)) {
                AutomationController.startNow(applicationContext)
                if (isExpanded) setExpanded(false)
            }
        }

        override fun onStopClick() {
            clearTransientConfirms()
            AutomationController.stop()
        }

        override fun onManualRefreshClick() {
            clearTransientConfirms()
            if (!RunButtonPolicy.canManualRefresh(currentSnapshot)) return
            AutomationController.requestManualRefresh()
        }

        override fun onToggleExpanded(expand: Boolean) {
            clearTransientConfirms()
            if (expand) activeTab = null
            setExpanded(expand)
        }

        override fun onSelectTab(tab: OverlayTab) {
            clearTransientConfirms()
            activeTab = if (activeTab == tab) null else tab
            render()
            if (isExpanded) overlayView?.root?.post { clampCurrentLayout() }
        }

        override fun onOpenAppClick() {
            clearTransientConfirms()
            val intent = Intent(applicationContext, MainActivity::class.java).addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP
            )
            runCatching { startActivity(intent) }
                .onSuccess { if (isExpanded) setExpanded(false) }
                .onFailure { showFeedback("Không thể mở ứng dụng AutoDkCa.") }
        }

        override fun onHideOverlayClick() {
            clearTransientConfirms()
            scope.launch {
                try {
                    settingsRepository.setShowOverlay(false)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                }
                stopSelf()
            }
        }

        override fun onCancelWrongShiftClick() {
            clearTransientConfirms()
            if (currentSnapshot.wrongShiftAlert?.canCancel != true) return
            if (isExpanded) setExpanded(false)
            AutomationController.cancelWrongShift(applicationContext)
        }

        override fun onDismissWrongShiftClick() {
            clearTransientConfirms()
            AutomationController.dismissWrongShiftAlert()
        }

        override fun onToggleDay(dayOfWeekIso: Int, selected: Boolean) {
            clearTransientConfirms()
            if (dayOfWeekIso !in 1..7) return
            val transform: (AppSettings) -> AppSettings = { current ->
                val next = if (selected) {
                    current.selectedDaysOfWeek + dayOfWeekIso
                } else {
                    current.selectedDaysOfWeek - dayOfWeekIso
                }
                current.copy(selectedDaysOfWeek = next)
            }
            mutateBookingScope(
                idleWrite = { settingsRepository.update(transform) },
                activeTransform = transform
            )
        }

        override fun onClearDays() {
            clearTransientConfirms()
            mutateBookingScope(
                idleWrite = { settingsRepository.setSelectedDaysOfWeek(emptySet()) },
                activeTransform = { it.copy(selectedDaysOfWeek = emptySet()) }
            )
        }

        override fun onSelectAllDays() {
            clearTransientConfirms()
            val targetDays = if (currentSettings.selectedDaysOfWeek.size < 7) {
                (1..7).toSet()
            } else {
                emptySet()
            }
            mutateBookingScope(
                idleWrite = { settingsRepository.setSelectedDaysOfWeek(targetDays) },
                activeTransform = { it.copy(selectedDaysOfWeek = targetDays) }
            )
        }

        override fun onTapCalendarDay(dayOfWeekIso: Int) {
            if (dayOfWeekIso !in 1..7) return
            clearTransientConfirms()
            val isLit = dayOfWeekIso in currentSettings.selectedDaysOfWeek
            when {
                !isLit -> {
                    editingDayIso = dayOfWeekIso
                    val transform: (AppSettings) -> AppSettings = { current ->
                        current.copy(selectedDaysOfWeek = current.selectedDaysOfWeek + dayOfWeekIso)
                    }
                    mutateBookingScope(
                        idleWrite = { settingsRepository.update(transform) },
                        activeTransform = transform
                    )
                }
                dayOfWeekIso != editingDayIso -> {
                    editingDayIso = dayOfWeekIso
                    render()
                }
                else -> {
                    val transform: (AppSettings) -> AppSettings = { current ->
                        current.copy(selectedDaysOfWeek = current.selectedDaysOfWeek - dayOfWeekIso)
                    }
                    mutateBookingScope(
                        idleWrite = { settingsRepository.update(transform) },
                        activeTransform = transform
                    )
                }
            }
        }

        override fun onEditDay(dayOfWeekIso: Int) {
            onTapCalendarDay(dayOfWeekIso)
        }

        override fun onInheritDaySchedule() {
            val day = editingDayIso
            clearTransientConfirms()
            mutateBookingScope(
                idleWrite = { settingsRepository.update { it.copy(selectedShiftIdsByDay = it.selectedShiftIdsByDay - day) } },
                activeTransform = { it.copy(selectedShiftIdsByDay = it.selectedShiftIdsByDay - day) }
            )
        }

        override fun onCopyDaySchedule() {
            val day = editingDayIso
            clearTransientConfirms()
            val transform: (AppSettings) -> AppSettings = { current ->
                val ids = current.selectedShiftsForDay(day)
                val days = current.selectedDaysOfWeek.ifEmpty { (1..7).toSet() }
                current.copy(selectedShiftIdsByDay = current.selectedShiftIdsByDay + days.associateWith { ids })
            }
            mutateBookingScope(idleWrite = { settingsRepository.update(transform) }, activeTransform = transform)
            showFeedback("Đã sao chép lịch sang các ngày đang canh")
        }

        override fun onToggleShift(shiftId: String, selected: Boolean) {
            val id = TargetShift.fromId(shiftId)?.id ?: return
            val day = editingDayIso
            clearTransientConfirms()
            val transform: (AppSettings) -> AppSettings = { current ->
                val ids = current.selectedShiftsForDay(day)
                val next = if (selected) ids + id else ids - id
                current.copy(selectedShiftIdsByDay = current.selectedShiftIdsByDay + (day to next))
            }
            mutateBookingScope(idleWrite = { settingsRepository.update(transform) }, activeTransform = transform)
        }

        override fun onSelectAnyShift() {
            setDayShifts(emptySet())
        }

        override fun onToggleAllShifts() {
            val selected = currentSettings.selectedShiftsForDay(editingDayIso)
            setDayShifts(if (selected.containsAll(TargetShift.allIds)) emptySet() else TargetShift.allIds)
        }

        override fun onToggleZone(zoneId: String, selected: Boolean) {
            clearTransientConfirms()
            mutateBookingScope(
                idleWrite = { settingsRepository.toggleZone(zoneId, selected) },
                activeTransform = { current ->
                    val next = if (selected) {
                        current.selectedZoneIds + zoneId
                    } else {
                        current.selectedZoneIds - zoneId
                    }
                    current.copy(selectedZoneIds = next)
                }
            )
        }

        override fun onClearZones() {
            clearTransientConfirms()
            if (currentSettings.selectedZoneIds.isEmpty()) return
            mutateBookingScope(
                idleWrite = { settingsRepository.setSelectedZones(emptySet()) },
                activeTransform = { current -> current.copy(selectedZoneIds = emptySet()) }
            )
        }

        override fun onSyncZonesClick() {
            clearTransientConfirms()
            if (isExpanded) setExpanded(false)
            runCatching { AutomationController.syncZones(applicationContext) }
                .onFailure { error -> showFeedback("Không thể đồng bộ khu vực: ${error.message.orEmpty()}") }
        }

        override fun onToggleScheduledStart(enabled: Boolean) {
            clearTransientConfirms()
            val candidateEpoch = computeDraftEpochMs()
            val finalEpoch = if (enabled && candidateEpoch <= System.currentTimeMillis()) {
                val bumped = LocalDate.now()
                    .atTime(LocalTime.of(draftScheduledHour, draftScheduledMinute))
                    .atZone(ZoneId.systemDefault())
                    .toInstant()
                    .toEpochMilli()
                    .let { if (it <= System.currentTimeMillis()) System.currentTimeMillis() + 5 * 60_000L else it }
                syncDraftFieldsFromEpoch(bumped)
                bumped
            } else {
                candidateEpoch
            }
            AutomationController.setScheduledStart(applicationContext, enabled, finalEpoch)
        }

        override fun onSelectScheduledDate(date: LocalDate) {
            clearTransientConfirms()
            draftScheduledDate = date
            val epoch = computeDraftEpochMs()
            lastSyncedScheduledEpoch = epoch
            AutomationController.setScheduledStart(
                applicationContext,
                currentSettings.scheduledStartEnabled,
                epoch
            )
            render()
        }

        override fun onAdjustScheduledTime(deltaMinutes: Int) {
            clearTransientConfirms()
            val currentMinutes = draftScheduledHour * 60 + draftScheduledMinute
            val wrapped = ((currentMinutes + deltaMinutes) % 1440 + 1440) % 1440
            draftScheduledHour = wrapped / 60
            draftScheduledMinute = wrapped % 60
            val epoch = computeDraftEpochMs()
            lastSyncedScheduledEpoch = epoch
            AutomationController.setScheduledStart(
                applicationContext,
                currentSettings.scheduledStartEnabled,
                epoch
            )
            render()
        }

        override fun onRapidRefreshToggle(enabled: Boolean) {
            AutomationController.setRapidRefresh(applicationContext, enabled, currentSettings.rapidRefreshIntervalMs)
        }
        override fun onEditRapidRefresh() { showRapidRefreshEditor() }
        override fun onRefreshRangeChange(minMinutes: Int, maxMinutes: Int) {
            clearTransientConfirms()
            val (normalizedMin, normalizedMax) = AppSettings.normalizeHealthyRefreshMinutes(minMinutes, maxMinutes)
            if (normalizedMin == currentSettings.minRefreshIntervalMinutes &&
                normalizedMax == currentSettings.maxRefreshIntervalMinutes
            ) {
                return
            }
            AutomationController.setHealthyRefreshRange(applicationContext, normalizedMin, normalizedMax)
        }

        override fun onToggleAutoCancelWrongShift(enabled: Boolean) {
            clearTransientConfirms()
            if (enabled == currentSettings.autoCancelWrongShift) return
            scope.launch {
                try {
                    settingsRepository.setAutoCancelWrongShift(enabled)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    showFeedback("Không thể lưu tùy chọn tự hủy ca.")
                }
            }
        }

        override fun onToggleDryRun(enabled: Boolean) {
            clearTransientConfirms()
            if (enabled == currentSettings.dryRunMode) return
            mutateBookingScope(
                idleWrite = { settingsRepository.setDryRunMode(enabled) },
                activeTransform = { current -> current.copy(dryRunMode = enabled) }
            )
        }

        override fun onBankingModeClick() {
            cancelConfirmJob?.cancel()
            cancelConfirmJob = null
            pendingCancelRecordId = null
            if (!bankingConfirmPending) {
                bankingConfirmPending = true
                render()
                bankingConfirmJob?.cancel()
                bankingConfirmJob = scope.launch {
                    delay(CONFIRM_TIMEOUT_MS)
                    bankingConfirmPending = false
                    render()
                }
                return
            }
            clearTransientConfirms()
            AutomationController.enterBankingMode(applicationContext)
        }

        override fun onCancelBookedRecordClick(recordId: String) {
            if (currentBookedRecords.none {
                    it.id == recordId && it.canCancelForTarget(currentSettings.effectiveTargetPackage)
                }) return
            bankingConfirmJob?.cancel()
            bankingConfirmJob = null
            bankingConfirmPending = false
            if (pendingCancelRecordId != recordId) {
                pendingCancelRecordId = recordId
                render()
                cancelConfirmJob?.cancel()
                cancelConfirmJob = scope.launch {
                    delay(CONFIRM_TIMEOUT_MS)
                    pendingCancelRecordId = null
                    render()
                }
                return
            }
            clearTransientConfirms()
            if (isExpanded) setExpanded(false)
            val started = AutomationController.cancelBookedShift(applicationContext, recordId)
            if (!started) {
                showFeedback("Hãy bật Trợ năng để tự động hủy ca.")
            }
        }
    }

    private fun setDayShifts(ids: Set<String>) {
        val day = editingDayIso
        clearTransientConfirms()
        val transform: (AppSettings) -> AppSettings = { current ->
            current.copy(selectedShiftIdsByDay = current.selectedShiftIdsByDay + (day to ids))
        }
        mutateBookingScope(idleWrite = { settingsRepository.update(transform) }, activeTransform = transform)
    }

    override fun onCreate() {
        super.onCreate()
        if (!Settings.canDrawOverlays(this)) {
            stopSelf()
            return
        }
        windowManager = getSystemService(WindowManager::class.java)
        settingsRepository = SettingsRepository(applicationContext)
        zoneRepository = ZoneRepository(applicationContext)
        bookingLogRepository = BookingSuccessLogRepository(applicationContext)
        scope.launch {
            try {
                try {
                    bookingLogRepository.pruneExpired()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                }
                currentSettings = settingsRepository.settings.first()
                initScheduledDraft(currentSettings.scheduledStartEpochMs)
                currentSnapshot = AutomationController.state.value
                currentZones = currentSettings.effectiveTargetPackage
                    .takeIf(String::isNotBlank)
                    ?.let { pkg ->
                        try {
                            zoneRepository.getZones(pkg)
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            emptyList()
                        }
                    }
                    ?: emptyList()
                currentBookedRecords = try {
                    bookingLogRepository.getRecords()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    emptyList()
                }
                if (!isActive) return@launch
                createOverlay()
                launch { AutomationController.state.collectLatest(::onSnapshotChanged) }
                launch {
                    settingsRepository.settings
                        .distinctUntilChanged()
                        .catch { /* Keep last rendered settings if DataStore transiently errors. */ }
                        .collectLatest(::onSettingsChanged)
                }
                launch {
                    LogRepository(applicationContext).logs
                        .map { it.takeLast(20).asReversed() }
                        .distinctUntilChanged()
                        .catch { emit(emptyList()) }
                        .collectLatest { entries ->
                            currentEvents = entries
                            if (isExpanded && activeTab == OverlayTab.BOOKED) render()
                        }
                }
                launch {
                    bookingLogRepository.observeRecords()
                        .catch { /* Keep last rendered booked records. */ }
                        .collectLatest { records ->
                            currentBookedRecords = records
                            render()
                            if (isExpanded && activeTab == OverlayTab.BOOKED) {
                                overlayView?.root?.post { clampCurrentLayout() }
                            }
                        }
                }
                launch {
                    settingsRepository.settings
                        .map { it.effectiveTargetPackage }
                        .distinctUntilChanged()
                        .flatMapLatest { targetPackage ->
                            if (targetPackage.isBlank()) {
                                flowOf(emptyList())
                            } else {
                                zoneRepository.zones(targetPackage).catch { emit(emptyList()) }
                            }
                        }
                        .collectLatest { zones ->
                            currentZones = zones
                            render()
                            if (isExpanded && activeTab == OverlayTab.ZONES) {
                                overlayView?.root?.post { clampCurrentLayout() }
                            }
                        }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                showFeedback("Không thể mở bảng điều khiển nổi. Vui lòng thử lại.")
                stopSelf()
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!Settings.canDrawOverlays(this)) {
            stopSelf()
        } else {
            overlayView?.root?.visibility = View.VISIBLE
        }
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        val view = overlayView ?: return
        val viewport = OverlayBoundsHelper.usableViewport(this, windowManager)
        view.updateViewport(viewport)
        view.root.post { clampCurrentLayout() }
    }

    override fun onDestroy() {
        rapidRefreshDialog?.dismiss()
        rapidRefreshDialog = null
        countdownJob?.cancel()
        countdownJob = null
        bankingConfirmJob?.cancel()
        bankingConfirmJob = null
        cancelConfirmJob?.cancel()
        cancelConfirmJob = null
        blurController?.unregister()
        blurController = null
        overlayView?.let { view ->
            view.destroy()
            runCatching { windowManager.removeView(view.root) }
        }
        overlayView = null
        overlayParams = null
        if (activeInstance === this) {
            activeInstance = null
            _isShowingFlow.value = false
        }
        scope.cancel()
        super.onDestroy()
    }

    private fun createOverlay() {
        if (overlayView != null) return
        val view = LiquidGlassOverlayView(this, callbacks)
        val viewport = OverlayBoundsHelper.usableViewport(this, windowManager)
        view.updateViewport(viewport)

        val prefs = getSharedPreferences(POSITION_PREFERENCES, MODE_PRIVATE)
        val initialX = (prefs.getFloat(KEY_X_RATIO, DEFAULT_X_RATIO) * viewport.widthPx).toInt()
        val initialY = (prefs.getFloat(KEY_Y_RATIO, DEFAULT_Y_RATIO) * viewport.heightPx).toInt()
        val (estWidth, estHeight) = view.estimateSurfaceSize(expanded = false, viewport = viewport)
        val (clampedX, clampedY) = OverlayBoundsHelper.clampPosition(
            initialX, initialY, estWidth, estHeight, viewport, edgeMarginPx = 0
        )
        collapsedAnchorX = clampedX
        collapsedAnchorY = clampedY

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            BASE_WINDOW_FLAGS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = clampedX
            y = clampedY
        }

        val blur = LiquidGlassBlurController(applicationContext, windowManager) {
            updateWindowAttributes()
        }
        blur.applyTo(params, expanded = false)
        applyKeepScreenFlag(params)

        windowManager.addView(view.root, params)
        blur.register()
        overlayView = view
        overlayParams = params
        blurController = blur
        activeInstance = this
        _isShowingFlow.value = true

        render()
        syncCountdownTicker()
        view.root.post { clampCurrentLayout() }
    }

    private fun setExpanded(expand: Boolean) {
        if (isExpanded == expand) return
        val view = overlayView ?: return
        val params = overlayParams ?: return
        val viewport = OverlayBoundsHelper.usableViewport(this, windowManager)
        val currentWidth = view.root.width.takeIf { it > 0 }
            ?: view.estimateSurfaceSize(isExpanded, viewport).first
        val anchorRightEdge = (params.x + currentWidth / 2) > (viewport.widthPx / 2)
        val (targetWidth, targetHeight) = view.estimateSurfaceSize(expand, viewport)

        val desiredX: Int
        val desiredY: Int
        if (expand) {
            collapsedAnchorX = params.x
            collapsedAnchorY = params.y
            draggedWhileExpanded = false
            desiredX = if (anchorRightEdge) params.x + currentWidth - targetWidth else params.x
            desiredY = params.y
        } else {
            val savedX = collapsedAnchorX
            val savedY = collapsedAnchorY
            if (!draggedWhileExpanded && savedX != null && savedY != null) {
                desiredX = savedX
                desiredY = savedY
            } else {
                desiredX = if (anchorRightEdge) params.x + currentWidth - targetWidth else params.x
                desiredY = params.y
            }
            draggedWhileExpanded = false
        }

        val (clampedX, clampedY) = OverlayBoundsHelper.clampPosition(
            desiredX, desiredY, targetWidth, targetHeight, viewport, edgeMarginPx = 0
        )
        isExpanded = expand
        params.x = clampedX
        params.y = clampedY
        if (!expand) {
            collapsedAnchorX = clampedX
            collapsedAnchorY = clampedY
            savePosition(params)
        }
        blurController?.applyTo(params, expanded = expand)
        applyKeepScreenFlag(params)
        render(anchorRightEdge = anchorRightEdge)
        runCatching { windowManager.updateViewLayout(view.root, params) }
        syncCountdownTicker()
        view.root.post { clampCurrentLayout() }
    }

    private fun onSnapshotChanged(snapshot: StateSnapshot) {
        val previous = currentSnapshot
        currentSnapshot = snapshot
        updateWindowAttributes()
        syncCountdownTicker()
        render()
        if (snapshot.state == AutomationState.ERROR &&
            (previous.state != AutomationState.ERROR ||
                previous.enteredAtMs != snapshot.enteredAtMs ||
                previous.message != snapshot.message)
        ) {
            showFeedback(snapshot.message)
        }
    }

    private fun onSettingsChanged(settings: AppSettings) {
        currentSettings = settings
        if (settings.scheduledStartEpochMs != null &&
            settings.scheduledStartEpochMs != lastSyncedScheduledEpoch
        ) {
            syncDraftFieldsFromEpoch(settings.scheduledStartEpochMs)
        }
        updateWindowAttributes()
        render()
    }

    private fun initScheduledDraft(storedEpochMs: Long?) {
        if (storedEpochMs != null && storedEpochMs > 0L) {
            syncDraftFieldsFromEpoch(storedEpochMs)
        } else {
            val defaultInstant = Instant.now().plusSeconds(15 * 60L)
            val zdt = defaultInstant.atZone(ZoneId.systemDefault())
            draftScheduledDate = zdt.toLocalDate()
            draftScheduledHour = zdt.hour
            draftScheduledMinute = zdt.minute
            lastSyncedScheduledEpoch = null
        }
    }

    private fun syncDraftFieldsFromEpoch(epochMs: Long) {
        val zdt = Instant.ofEpochMilli(epochMs).atZone(ZoneId.systemDefault())
        draftScheduledDate = zdt.toLocalDate()
        draftScheduledHour = zdt.hour
        draftScheduledMinute = zdt.minute
        lastSyncedScheduledEpoch = epochMs
    }

    private fun computeDraftEpochMs(): Long = draftScheduledDate
        .atTime(LocalTime.of(draftScheduledHour, draftScheduledMinute))
        .atZone(ZoneId.systemDefault())
        .toInstant()
        .toEpochMilli()

    private fun syncCountdownTicker() {
        if (countdownJob?.isActive == true) return
        countdownJob = scope.launch {
            var previousDate = LocalDate.now()
            while (isActive) {
                delay(if (isExpanded) COUNTDOWN_TICK_MS else 1000L)
                val date = LocalDate.now()
                if (isExpanded || date != previousDate) render()
                previousDate = date
            }
        }
    }

    private fun mutateBookingScope(
        idleWrite: suspend () -> Unit,
        activeTransform: (AppSettings) -> AppSettings
    ) {
        val wasActive = RunButtonPolicy.canStop(currentSnapshot.state)
        scope.launch {
            try {
                if (wasActive) {
                    AutomationController.updateBookingPreferences(applicationContext, activeTransform)
                    showFeedback("Đã lưu thay đổi. Bấm Bắt đầu để chạy cấu hình mới.")
                } else {
                    idleWrite()
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                showFeedback("Không thể lưu thay đổi. Vui lòng thử lại.")
            }
        }
    }

    private fun clearTransientConfirms() {
        bankingConfirmJob?.cancel()
        bankingConfirmJob = null
        cancelConfirmJob?.cancel()
        cancelConfirmJob = null
        val changed = bankingConfirmPending || pendingCancelRecordId != null
        bankingConfirmPending = false
        pendingCancelRecordId = null
        if (changed) render()
    }

    private fun showRapidRefreshEditor() {
        if (rapidRefreshDialog?.isShowing == true) return
        if (RunButtonPolicy.canPause(currentSnapshot.state)) AutomationController.pause()
        val layout = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(40, 20, 40, 20)
        }
        val seconds = android.widget.EditText(this).apply {
            hint = "Giây"
            contentDescription = "Chu kỳ tải: giây"
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            setText((currentSettings.rapidRefreshIntervalMs / 1000).toString())
        }
        val millis = android.widget.EditText(this).apply {
            hint = "Mili giây (0–999)"
            contentDescription = "Chu kỳ tải: mili giây"
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            setText((currentSettings.rapidRefreshIntervalMs % 1000).toString())
        }
        fun unitLabel(label: String) = android.widget.TextView(this).apply {
            text = label
            textSize = 14f
            setTypeface(null, android.graphics.Typeface.BOLD)
            setPadding(0, 12, 0, 0)
        }
        layout.addView(unitLabel("Giây")); layout.addView(seconds)
        layout.addView(unitLabel("Mili giây (0–999)")); layout.addView(millis)
        val dialog = android.app.AlertDialog.Builder(this).setTitle("Chu kỳ tải lịch nhanh")
            .setMessage("Mặc định 800 ms · 100–60000 ms.\nKhi đang chạy: tạm dừng để chỉnh, bấm Tiếp tục sau khi lưu.")
            .setView(layout).setNegativeButton("Hủy", null).setPositiveButton("Lưu", null).create()
        dialog.window?.setType(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY)
        dialog.setOnShowListener { dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val sec = seconds.text.toString().toLongOrNull()
            val ms = millis.text.toString().toLongOrNull()
            if (sec == null || sec !in 0..60 || ms == null || ms !in 0..999 || sec * 1000 + ms !in 100..60000) {
                millis.error = "Nhập tổng thời gian từ 100 đến 60000 ms"
            } else {
                AutomationController.setRapidRefresh(applicationContext, currentSettings.rapidRefreshEnabled, sec * 1000 + ms)
                dialog.dismiss()
            }
        } }
        rapidRefreshDialog = dialog
        dialog.setOnDismissListener { rapidRefreshDialog = null }
        dialog.show()
        dialog.window?.let { window ->
            window.setBackgroundDrawable(com.autoregistershift.service.overlay.LiquidGlassDrawable(
                com.autoregistershift.service.overlay.LiquidGlassSpec(resources.displayMetrics.density,
                    cornerRadiusDp = 28f, isSheetSurface = true, chromaticRim = true, readabilityFrost = true)))
            window.setDimAmount(0.12f)
            if (android.os.Build.VERSION.SDK_INT >= 31 && windowManager.isCrossWindowBlurEnabled) {
                window.addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
                window.attributes = window.attributes.apply { blurBehindRadius = 18 }
            }
            fun readable(view: View) {
                if (view is android.widget.TextView) {
                    view.setTextColor(com.autoregistershift.service.overlay.LiquidGlassPalette.INK_PRIMARY)
                    view.setHintTextColor(com.autoregistershift.service.overlay.LiquidGlassPalette.INK_SECONDARY)
                }
                if (view is android.view.ViewGroup) for (i in 0 until view.childCount) readable(view.getChildAt(i))
            }
            readable(window.decorView)
        }
    }

    private fun render(anchorRightEdge: Boolean = false) {
        val view = overlayView ?: return
        val snapshot = currentSnapshot
        val settings = currentSettings
        val progressDate = currentSnapshot.activeDayDateIso?.let { runCatching { LocalDate.parse(it) }.getOrNull() }?.takeUnless { it.isBefore(LocalDate.now()) } ?: LocalDate.now()
        val allowedZones = currentZones.filter { it.id in settings.selectedZoneIds }.map { it.label }.toSet()
        val progressText = com.autoregistershift.service.overlay.dailyBookingProgress(settings, progressDate, currentBookedRecords, allowedZones, snapshot.activeZoneLabel)
        val nowMs = System.currentTimeMillis()
        val (tone, statusLine) = mapStatusChrome(snapshot, settings, nowMs)
        val isErrorRetrying = snapshot.watchPhase == WatchPhase.ERROR_RETRYING || snapshot.isLoadErrorActive

        val upcoming = TargetDayHelper.upcomingWeekdays(LocalDate.now())
        val dayChips = upcoming.map { day ->
            DayChipUiModel(
                dayOfWeekIso = day.dayOfWeekIso,
                shortLabel = day.shortLabel,
                dayMonthLabel = day.dayMonthLabel,
                selected = day.dayOfWeekIso in settings.selectedDaysOfWeek
            )
        }
        val shiftChips = TargetShift.entries.map { shift ->
            ShiftChipUiModel(
                id = shift.id,
                shortLabel = shift.shortLabel,
                contentDescription = "Khung giờ ${shift.label}",
                selected = shift.id in settings.selectedShiftsForDay(editingDayIso)
            )
        }
        val zoneChips = currentZones.map { zone ->
            ZoneChipUiModel(
                id = zone.id,
                label = zone.label,
                selected = zone.id in settings.selectedZoneIds,
                available = zone.isAvailable
            )
        }
        val bookedUi = currentBookedRecords.map { record ->
            BookedRecordUiModel(
                id = record.id,
                displayLine = record.displayLine + "\n" + listOfNotNull(
                    record.zoneName.takeIf(String::isNotBlank),
                    when (record.targetPackage) {
                        com.autoregistershift.model.SIMULATOR_PACKAGE -> "Mô phỏng"
                        "" -> "Chưa rõ nguồn"
                        else -> "Ứng dụng"
                    }
                ).joinToString(" · "),
                cancelConfirmPending = record.id == pendingCancelRecordId,
                canCancel = record.canCancelForTarget(settings.effectiveTargetPackage)
            )
        }
        val contextParts = buildList {
            snapshot.activeDayLabel?.takeIf(String::isNotBlank)?.let(::add)
            snapshot.activeZoneLabel?.takeIf(String::isNotBlank)?.let(::add)
        }
        val wrongBanner = snapshot.wrongShiftAlert?.let { alert ->
            WrongShiftBannerUiModel(summaryText = "${alert.reason}\n${alert.displayLine} • ${alert.actualZone ?: "Chưa rõ vùng"}", canCancel = alert.canCancel)
        }

        view.render(
            model = OverlayUiModel(
                expanded = isExpanded,
                dailyProgress = progressText,
                rapidRefreshEnabled = settings.rapidRefreshEnabled,
                rapidRefreshIntervalMs = settings.rapidRefreshIntervalMs,
                activeTab = activeTab,
                statusTone = tone,
                statusLine = statusLine,
                contextLine = contextParts.takeIf { it.isNotEmpty() }?.joinToString(" • "),
                canStart = RunButtonPolicy.canStart(snapshot.state),
                canStartNow = RunButtonPolicy.canStartNow(snapshot),
                canPause = RunButtonPolicy.canPause(snapshot.state),
                canStop = RunButtonPolicy.canStop(snapshot.state),
                canManualRefresh = RunButtonPolicy.canManualRefresh(snapshot),
                isPaused = snapshot.state == AutomationState.PAUSED || snapshot.watchPhase == WatchPhase.PAUSED,
                isErrorRetrying = isErrorRetrying,
                isSyncing = snapshot.watchPhase == WatchPhase.SYNCING || AutomationController.isSynchronizing,
                isCanceling = snapshot.watchPhase == WatchPhase.CANCELING,
                wrongShiftBanner = wrongBanner,
                upcomingDays = dayChips,
                anyDaySelected = settings.selectedDaysOfWeek.isEmpty(),
                editingDayIso = editingDayIso,
                inheritedSchedule = editingDayIso !in settings.selectedShiftIdsByDay,
                editingDayEnabled = settings.selectedDaysOfWeek.isEmpty() || editingDayIso in settings.selectedDaysOfWeek,
                shifts = shiftChips,
                anyShiftSelected = settings.selectedShiftsForDay(editingDayIso).isEmpty(),
                zones = zoneChips,
                anyZoneSelected = settings.selectedZoneIds.isEmpty(),
                selectedZoneCount = settings.selectedZoneIds.size,
                scheduledStartEnabled = settings.scheduledStartEnabled,
                scheduledDateOptions = scheduledOverlayOptions(dayChips, LocalDate.now()),
                selectedScheduledDateIso = draftScheduledDate,
                scheduledHour = draftScheduledHour,
                scheduledMinute = draftScheduledMinute,
                minRefreshMinutes = settings.minRefreshIntervalMinutes,
                maxRefreshMinutes = settings.maxRefreshIntervalMinutes,
                minAllowedMinutes = AppSettings.MIN_HEALTHY_REFRESH_MINUTES,
                maxAllowedMinutes = AppSettings.MAX_HEALTHY_REFRESH_MINUTES,
                autoCancelWrongShift = settings.autoCancelWrongShift,
                dryRunMode = settings.dryRunMode,
                bankingConfirmPending = bankingConfirmPending,
                bookedRecords = bookedUi,
                recentEvents = currentEvents.map { entry ->
                    val time = Instant.ofEpochMilli(entry.timestampMs).atZone(ZoneId.systemDefault()).toLocalTime()
                    "%02d:%02d · %s".format(Locale.ROOT, time.hour, time.minute, entry.message.take(240))
                }
            ),
            anchorRightEdge = anchorRightEdge
        )
    }

    private fun mapStatusChrome(
        snapshot: StateSnapshot,
        settings: AppSettings,
        nowEpochMs: Long
    ): Pair<OverlayStatusTone, String> = when (snapshot.watchPhase) {
        WatchPhase.WATCHING -> {
            val nextAt = snapshot.nextRefreshAtEpochMs
            val text = if (nextAt != null) {
                "Canh ca • ${formatCountdownMmSs(nextAt - nowEpochMs)}"
            } else {
                "Canh ca trực tiếp"
            }
            OverlayStatusTone.RUNNING to text
        }
        WatchPhase.SCHEDULED_WAIT -> {
            val targetAt = snapshot.scheduledStartEpochMs ?: settings.scheduledStartEpochMs
            val text = if (targetAt != null) {
                val zdt = Instant.ofEpochMilli(targetAt).atZone(ZoneId.systemDefault())
                val hhmm = String.format(Locale.ROOT, "%02d:%02d", zdt.hour, zdt.minute)
                "Hẹn chạy $hhmm • ${formatCountdownHhMmSs(targetAt - nowEpochMs)}"
            } else {
                "Đang chờ giờ hẹn"
            }
            OverlayStatusTone.SCHEDULED_WAIT to text
        }
        WatchPhase.ERROR_RETRYING -> {
            val suffix = if (snapshot.errorRetryCount > 0) " #${snapshot.errorRetryCount}" else ""
            OverlayStatusTone.ERROR_RETRYING to "Lỗi tải • Thử$suffix"
        }
        WatchPhase.LAUNCHING -> {
            val target = if (settings.dryRunMode) "mô phỏng" else "Grab"
            OverlayStatusTone.NAVIGATING to "Đang mở $target…"
        }
        WatchPhase.NAVIGATING -> OverlayStatusTone.NAVIGATING to "Đang vào lịch…"
        WatchPhase.SELECTING_ZONE -> OverlayStatusTone.NAVIGATING to "Đang chọn vùng…"
        WatchPhase.SELECTING_DAY -> {
            val dayText = snapshot.activeDayLabel?.let { " $it" }.orEmpty()
            OverlayStatusTone.NAVIGATING to "Đổi ngày$dayText"
        }
        WatchPhase.REFRESHING -> if (snapshot.isLoadErrorActive) {
            val suffix = if (snapshot.errorRetryCount > 0) " #${snapshot.errorRetryCount}" else ""
            OverlayStatusTone.ERROR_RETRYING to "Lỗi tải • Thử$suffix"
        } else {
            OverlayStatusTone.RUNNING to "Đang tải lại lịch…"
        }
        WatchPhase.REGISTERING -> OverlayStatusTone.RUNNING to "Đang đăng ký ca…"
        WatchPhase.CANCELING -> OverlayStatusTone.CANCELING to "Đang hủy ca…"
        WatchPhase.SYNCING -> OverlayStatusTone.NAVIGATING to "Đồng bộ vùng…"
        WatchPhase.PAUSED -> OverlayStatusTone.PAUSED to "Tạm dừng"
        WatchPhase.ERROR -> OverlayStatusTone.ERROR to snapshot.message.ifBlank { "Đã gặp lỗi" }
        WatchPhase.IDLE, WatchPhase.STOPPED -> OverlayStatusTone.IDLE to "Sẵn sàng"
    }

    private fun updateWindowAttributes() {
        val view = overlayView ?: return
        val params = overlayParams ?: return
        blurController?.applyTo(params, expanded = isExpanded)
        applyKeepScreenFlag(params)
        runCatching { windowManager.updateViewLayout(view.root, params) }
    }

    private fun applyKeepScreenFlag(params: WindowManager.LayoutParams) {
        val enabled = KeepScreenOnPolicy.enabled(
            currentSnapshot.state,
            currentSettings.keepScreenOn,
            currentSettings.continuousMode
        )
        params.flags = if (enabled) {
            params.flags or WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
        } else {
            params.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON.inv()
        }
    }

    private fun clampCurrentLayout() {
        val view = overlayView ?: return
        if (!view.root.isAttachedToWindow) return
        val params = overlayParams ?: return
        val width = view.root.width
        val height = view.root.height
        if (width <= 0 || height <= 0) return
        val viewport = OverlayBoundsHelper.usableViewport(this, windowManager)
        val (clampedX, clampedY) = OverlayBoundsHelper.clampPosition(
            params.x, params.y, width, height, viewport, edgeMarginPx = 0
        )
        if (params.x != clampedX || params.y != clampedY) {
            params.x = clampedX
            params.y = clampedY
            runCatching { windowManager.updateViewLayout(view.root, params) }
        }
    }

    private fun savePosition(params: WindowManager.LayoutParams) {
        val viewport = OverlayBoundsHelper.usableViewport(this, windowManager)
        getSharedPreferences(POSITION_PREFERENCES, MODE_PRIVATE).edit()
            .putFloat(KEY_X_RATIO, (params.x.toFloat() / viewport.widthPx).coerceIn(0f, 1f))
            .putFloat(KEY_Y_RATIO, (params.y.toFloat() / viewport.heightPx).coerceIn(0f, 1f))
            .apply()
    }

    private fun coversPoint(x: Float, y: Float): Boolean {
        val surface = overlayView?.visibleSurfaceView() ?: return false
        if (!surface.isShown || surface.width <= 0 || surface.height <= 0) return false
        val location = IntArray(2)
        surface.getLocationOnScreen(location)
        return Rect(location[0], location[1], location[0] + surface.width, location[1] + surface.height)
            .contains(x.toInt(), y.toInt())
    }

    private fun formatCountdownMmSs(remainingMs: Long): String {
        val totalSeconds = (remainingMs.coerceAtLeast(0L) + 999L) / 1_000L
        return String.format(Locale.ROOT, "%02d:%02d", totalSeconds / 60L, totalSeconds % 60L)
    }

    private fun formatCountdownHhMmSs(remainingMs: Long): String {
        val totalSeconds = (remainingMs.coerceAtLeast(0L) + 999L) / 1_000L
        val hours = totalSeconds / 3_600L
        val minutes = (totalSeconds % 3_600L) / 60L
        val seconds = totalSeconds % 60L
        return if (hours > 0L) {
            String.format(Locale.ROOT, "%02d:%02d:%02d", hours, minutes, seconds)
        } else {
            String.format(Locale.ROOT, "%02d:%02d", minutes, seconds)
        }
    }

    private fun showFeedback(message: String) {
        if (message.isBlank()) return
        Toast.makeText(applicationContext, message, Toast.LENGTH_LONG).show()
    }

    companion object {
        @Volatile
        private var activeInstance: FloatingOverlayService? = null
        val isRunning: Boolean get() = activeInstance != null

        private val _isShowingFlow = MutableStateFlow(false)
        val isShowingFlow: StateFlow<Boolean> = _isShowingFlow.asStateFlow()

        fun show(context: Context) {
            if (!Settings.canDrawOverlays(context)) {
                context.startActivity(
                    Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:${context.packageName}")
                    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
                return
            }
            context.startService(Intent(context, FloatingOverlayService::class.java))
        }

        fun hide(context: Context) {
            context.stopService(Intent(context, FloatingOverlayService::class.java))
        }

        fun toggle(context: Context) {
            if (isRunning) hide(context) else show(context)
        }

        suspend fun isPointCovered(x: Float, y: Float): Boolean = withContext(Dispatchers.Main.immediate) {
            activeInstance?.coversPoint(x, y) == true
        }

        private const val BASE_WINDOW_FLAGS =
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
        private const val POSITION_PREFERENCES = "floating_overlay_position"
        private const val KEY_X_RATIO = "x_ratio"
        private const val KEY_Y_RATIO = "y_ratio"
        private const val DEFAULT_X_RATIO = 0.96f
        private const val DEFAULT_Y_RATIO = 0.72f
        private const val COUNTDOWN_TICK_MS = 1_000L
        private const val CONFIRM_TIMEOUT_MS = 4_000L
    }
}
