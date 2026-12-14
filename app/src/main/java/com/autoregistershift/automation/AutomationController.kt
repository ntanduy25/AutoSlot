package com.autoregistershift.automation

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.provider.Settings
import android.view.accessibility.AccessibilityNodeInfo
import androidx.core.content.ContextCompat
import com.autoregistershift.automation.agents.AgentRole
import com.autoregistershift.automation.agents.BookingEventBus
import com.autoregistershift.automation.agents.BookingPhase
import com.autoregistershift.automation.agents.BookingSession
import com.autoregistershift.automation.agents.NavigationSuspendedException
import com.autoregistershift.automation.agents.NavigatorScraperAgent
import com.autoregistershift.automation.agents.UiConfigAgent
import com.autoregistershift.data.AutomationSessionStore
import com.autoregistershift.data.BookingSuccessLogRepository
import com.autoregistershift.data.LogRepository
import com.autoregistershift.data.SettingsRepository
import com.autoregistershift.data.ShiftHistoryRepository
import com.autoregistershift.data.ZoneRepository
import com.autoregistershift.model.AppSettings
import com.autoregistershift.service.AutoRegisterAccessibilityService
import com.autoregistershift.service.AutomationForegroundService
import com.autoregistershift.service.CoordinateCaptureOverlayService
import com.autoregistershift.service.FloatingOverlayService
import java.time.LocalDate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

@SuppressLint("StaticFieldLeak")
object AutomationController {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val runGate = AutomationRunGate()
    private val lifecycleLock = runGate.lock
    private val _state = MutableStateFlow(StateSnapshot())
    val state = _state.asStateFlow()
    private val _uiEvents = MutableSharedFlow<String>(
        replay = 0,
        extraBufferCapacity = 64,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    val uiEvents = _uiEvents.asSharedFlow()
    private val bookingBus = BookingEventBus()
    val bookingState = bookingBus.state
    val bookingEvents = bookingBus.events
    @Volatile private var bookingSession: BookingSession? = null
    @Volatile private var syncJob: Job? = null
    @Volatile private var cancelJob: Job? = null
    private var syncControls: RunControlGate? = null
    val isSynchronizing: Boolean get() = syncJob?.isActive == true

    @Volatile private var appContext: Context? = null
    @Volatile private var engine: AutomationEngine? = null
    @Volatile private var automationJob: Job? = null
    private var startupJob: Job? = null
    private var lastStoppingJob: Job? = null
    @Volatile internal var activeTargetPackage: String? = null
        private set

    fun initialize(context: Context) {
        appContext = context.applicationContext
    }

    fun startOrResume(context: Context, launchTarget: Boolean = true) {
        startInternal(context, launchTarget = launchTarget, ignoreScheduledStart = false)
    }

    private fun startInternal(context: Context, launchTarget: Boolean, ignoreScheduledStart: Boolean) {
        initialize(context)
        val app = context.applicationContext
        val generation = synchronized(lifecycleLock) {
            if (isSynchronizing) {
                if (syncControls?.resume() == true) {
                    bookingSession?.publish(AgentRole.COORDINATOR, BookingPhase.SYNCING, "Đang tiếp tục đồng bộ")
                    _state.value = _state.value.copy(
                        state = AutomationState.WAITING_FOR_SCHEDULE_SCREEN,
                        watchPhase = WatchPhase.SYNCING,
                        nextRefreshAtEpochMs = null,
                        message = "Đang tiếp tục đồng bộ"
                    )
                }
                return
            }
            engine?.let { existing ->
                if (existing.isActive) {
                    if (existing.isPaused) {
                        AutomationSessionStore(app).markRunning()
                        existing.resume()
                    }
                    return
                }
                stop()
            }
            val ticket = runGate.beginStart() ?: return
            _state.value = StateSnapshot(
                state = AutomationState.WAITING_FOR_TARGET_APP,
                watchPhase = if (launchTarget) WatchPhase.LAUNCHING else WatchPhase.NAVIGATING,
                message = "Đang bắt đầu…"
            )
            ticket
        }
        val startup = scope.launch(start = CoroutineStart.LAZY) {
            try {
                val previousWorker = synchronized(lifecycleLock) { lastStoppingJob }
                previousWorker?.join()
                runGate.prepare(generation, {
                    val settingsRepo = SettingsRepository(app)
                    settingsRepo.update { it.copy(showOverlay = true) }
                    val successRepo = BookingSuccessLogRepository(app)
                    successRepo.pruneExpired()
                    if (ignoreScheduledStart) {
                        settingsRepo.update { it.copy(scheduledStartEnabled = false) }
                    }
                    val effective = UiConfigAgent(settingsRepo).load()
                    val repository = ZoneRepository(app)
                    val zones = if (effective.selectedZoneIds.isEmpty()) {
                        emptyList()
                    } else {
                        repository.getZones(effective.targetPackage)
                            .filter { it.id in effective.selectedZoneIds && it.isAvailable }
                    }
                    UiConfigAgent.validate(effective, zones)
                    repository.recordRunConfiguration("${System.currentTimeMillis()}-$generation", effective)
                    Triple(effective, zones, successRepo)
                }) { (settings, zones, successRepo) ->
                    val session = bookingBus.begin(settings.dryRunMode, BookingPhase.NAVIGATING, "Đang chuẩn bị lịch nhận cuốc")
                    bookingSession = session
                    val logs = LogRepository(app)
                    require(settings.targetPackage.isNotBlank()) {
                        "Chưa cấu hình package ứng dụng mục tiêu"
                    }
                    val settingsRepo = SettingsRepository(app)
                    val created = AutomationEngine(
                        context = app,
                        settings = settings,
                        logs = logs,
                        history = ShiftHistoryRepository(app),
                        bookingSuccessLog = successRepo,
                        selectedZones = zones,
                        bookingSession = session,
                        launchTargetOnStart = launchTarget,
                        onConsumeScheduledStart = {
                            settingsRepo.update { it.copy(scheduledStartEnabled = false) }
                        },
                        onSnapshot = { snapshot ->
                            synchronized(lifecycleLock) {
                                if (runGate.isCurrent(generation)) {
                                    _state.value = if (engine?.isPaused == true) snapshot.copy(
                                        state = AutomationState.PAUSED,
                                        watchPhase = WatchPhase.PAUSED,
                                        nextRefreshAtEpochMs = null,
                                        message = snapshot.wrongShiftAlert?.let { "Lệch ca chọn: ${it.displayLine}" } ?: "Đã tạm dừng"
                                    ) else snapshot
                                }
                            }
                        }
                    )
                    activeTargetPackage = settings.targetPackage
                    AutomationSessionStore(app).markRunning()
                    ContextCompat.startForegroundService(
                        app,
                        Intent(app, AutomationForegroundService::class.java)
                            .setAction(AutomationForegroundService.ACTION_START)
                    )
                    if (settings.showOverlay && Settings.canDrawOverlays(app)) {
                        app.startService(Intent(app, FloatingOverlayService::class.java))
                    }
                    engine = created
                    automationJob = scope.launch(start = CoroutineStart.LAZY) {
                        try {
                            created.run()
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (error: Exception) {
                            finishRun(generation, error)
                        } finally {
                            finishRun(generation)
                        }
                    }.also { it.start() }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                finishRun(generation, error)
            }
        }
        synchronized(lifecycleLock) {
            if (runGate.isCurrent(generation) && runGate.isStarting) {
                startupJob = startup
                startup.start()
            } else startup.cancel()
        }
    }

    /** Immediately bypasses an active [WatchPhase.SCHEDULED_WAIT] or starts a stopped/paused run now. */
    fun startNow(context: Context): Boolean {
        initialize(context)
        val active = synchronized(lifecycleLock) { engine }
        if (active != null && active.isActive) {
            if (active.triggerStartNow()) {
                scope.launch {
                    SettingsRepository(context.applicationContext).update {
                        it.copy(scheduledStartEnabled = false)
                    }
                }
                return true
            }
            if (active.isPaused) {
                startInternal(context, launchTarget = true, ignoreScheduledStart = true)
                return true
            }
            return false
        }
        startInternal(context, launchTarget = true, ignoreScheduledStart = true)
        return true
    }

    fun setScheduledStart(context: Context, enabled: Boolean, epochMs: Long?) {
        initialize(context)
        val app = context.applicationContext
        scope.launch {
            SettingsRepository(app).setScheduledStart(enabled, epochMs)
            engine?.updateScheduledStart(enabled, epochMs)
        }
    }

    fun pause() = synchronized(lifecycleLock) {
        if (isSynchronizing) {
            syncControls?.pause()
            _state.value = _state.value.copy(
                state = AutomationState.PAUSED,
                watchPhase = WatchPhase.PAUSED,
                nextRefreshAtEpochMs = null,
                message = "Đã tạm dừng đồng bộ"
            )
            bookingSession?.publish(AgentRole.COORDINATOR, BookingPhase.PAUSED, "Đã tạm dừng đồng bộ")
            return@synchronized
        }
        if (!runGate.isStarting && engine == null) return@synchronized
        appContext?.let { AutomationSessionStore(it).markPaused() }
        if (runGate.isStarting) {
            runGate.invalidate()
            startupJob?.cancel()
            startupJob = null
            bookingSession = bookingBus.begin(false, BookingPhase.PAUSED, "Đã tạm dừng")
            _state.value = _state.value.copy(
                state = AutomationState.PAUSED,
                watchPhase = WatchPhase.PAUSED,
                nextRefreshAtEpochMs = null,
                enteredAtMs = System.currentTimeMillis(),
                message = "Đã tạm dừng"
            )
        }
        engine?.pause()
        bookingSession?.publish(AgentRole.COORDINATOR, BookingPhase.PAUSED, "Đã tạm dừng")
    }

    fun requestManualRefresh(): Boolean {
        val active = synchronized(lifecycleLock) { engine } ?: return false
        return active.requestManualRefresh()
    }

    fun dismissWrongShiftAlert() {
        engine?.clearWrongShiftAlert()
        _state.value = _state.value.copy(wrongShiftAlert = null)
    }

    fun cancelWrongShift(context: Context): Boolean {
        val alert = _state.value.wrongShiftAlert ?: return false
        if (!alert.canCancel) {
            _state.value = _state.value.copy(message = "Chưa xác minh đủ ngày/giờ/khu vực thực tế để hủy ca")
            return false
        }
        return launchCancellation(
            context = context,
            dateIso = alert.dateIso,
            canonicalRangeId = "${alert.startTime}-${alert.endTime}",
            recordId = alert.recordId,
            activeZoneLabel = alert.actualZone,
            resumeAfterCancel = engine?.isActive == true,
            expectedTargetPackage = activeTargetPackage
        )
    }

    fun cancelBookedShift(context: Context, recordId: String): Boolean {
        initialize(context)
        val app = context.applicationContext
        val service = AutoRegisterAccessibilityService.instance
        if (service == null) {
            _state.value = _state.value.copy(message = "Hãy bật quyền Trợ năng để hủy ca tự động")
            return false
        }
        scope.launch {
            val record = BookingSuccessLogRepository(app).getRecords().firstOrNull { it.id == recordId }
            if (record == null) {
                LogRepository(app).add("Không tìm thấy ca cần hủy trong danh sách đã đặt")
                return@launch
            }
            val currentSettings = SettingsRepository(app).settings.first()
            if (!record.canCancelForTarget(currentSettings.effectiveTargetPackage)) {
                LogRepository(app).add("Không hủy ca: nguồn ứng dụng của bản ghi chưa rõ hoặc khác ứng dụng đang chọn", com.autoregistershift.model.LogLevel.ERROR)
                _state.value = _state.value.copy(message = "Không thể hủy: ca thuộc ứng dụng khác hoặc chưa rõ nguồn")
                return@launch
            }
            launchCancellation(
                context = app,
                dateIso = record.shiftDateIso,
                canonicalRangeId = record.canonicalRangeId,
                recordId = record.id,
                activeZoneLabel = record.zoneName.takeIf { it.isNotBlank() },
                resumeAfterCancel = false,
                expectedTargetPackage = record.targetPackage
            )
        }
        return true
    }

    private fun launchCancellation(
        context: Context,
        dateIso: String,
        canonicalRangeId: String,
        recordId: String?,
        activeZoneLabel: String?,
        resumeAfterCancel: Boolean,
        expectedTargetPackage: String?
    ): Boolean {
        initialize(context)
        val app = context.applicationContext
        val targetDate = runCatching { LocalDate.parse(dateIso) }.getOrNull() ?: return false
        if (expectedTargetPackage.isNullOrBlank()) return false
        if (AutoRegisterAccessibilityService.instance == null) return false
        val generation = synchronized(lifecycleLock) {
            stop()
            runGate.beginStart() ?: return false
        }
        val launcher = scope.launch(start = CoroutineStart.LAZY) {
            try {
                val previousWorker = synchronized(lifecycleLock) { lastStoppingJob }
                previousWorker?.join()
                runGate.prepare(generation, { UiConfigAgent(SettingsRepository(app)).load() }) { settings ->
                    check(settings.effectiveTargetPackage == expectedTargetPackage) { "Ứng dụng mục tiêu đã đổi; đã dừng hủy ca" }
                    activeTargetPackage = settings.targetPackage
                    val successRepo = BookingSuccessLogRepository(app)
                    val logs = LogRepository(app)
                    _state.value = _state.value.copy(
                        state = AutomationState.WAITING_FOR_SCHEDULE_SCREEN,
                        watchPhase = WatchPhase.CANCELING,
                        nextRefreshAtEpochMs = null,
                        message = "Đang hủy ca $canonicalRangeId"
                    )
                    val navigator = NavigatorScraperAgent(
                        context = app,
                        targetPackage = settings.targetPackage,
                        settings = settings,
                        actionAllowed = { runGate.isCurrent(generation) },
                        onStatus = { text ->
                            if (runGate.isCurrent(generation)) {
                                _state.value = _state.value.copy(
                                    watchPhase = WatchPhase.CANCELING,
                                    message = text
                                )
                            }
                        }
                    )
                    val coordinator = CancelShiftCoordinator(
                        settings = settings,
                        navigator = navigator,
                        successLog = successRepo,
                        onStatus = { text ->
                            if (runGate.isCurrent(generation)) {
                                _state.value = _state.value.copy(
                                    watchPhase = WatchPhase.CANCELING,
                                    message = text
                                )
                            }
                        }
                    )
                    val svc = AutoRegisterAccessibilityService.instance
                    if (svc == null) {
                        finishRun(generation, IllegalStateException("Chưa bật Trợ năng"))
                        return@prepare
                    }
                    cancelJob = scope.launch(start = CoroutineStart.LAZY) {
                        try {
                            val access = createServiceAccess(app, settings, svc)
                            val outcome = coordinator.cancel(
                                service = access,
                                targetDate = targetDate,
                                canonicalRangeId = canonicalRangeId,
                                recordId = recordId,
                                activeZoneLabel = activeZoneLabel,
                                launchIfNeeded = true
                            )
                            when (outcome) {
                                is CancelShiftOutcome.Cancelled -> {
                                    logs.add("Đã hủy ca $canonicalRangeId ngày $dateIso", com.autoregistershift.model.LogLevel.SUCCESS)
                                    _state.value = _state.value.copy(wrongShiftAlert = null)
                                    finishRun(generation, message = "Đã hủy ca $canonicalRangeId")
                                    if (resumeAfterCancel) {
                                        startOrResume(app, launchTarget = false)
                                    }
                                }
                                is CancelShiftOutcome.BlockedBySafety -> {
                                    finishRun(generation, IllegalStateException(outcome.reason))
                                }
                                is CancelShiftOutcome.Failed -> {
                                    logs.add("Hủy ca thất bại: ${outcome.reason}", com.autoregistershift.model.LogLevel.ERROR)
                                    finishRun(generation, IllegalStateException(outcome.reason))
                                }
                            }
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (error: Exception) {
                            finishRun(generation, error)
                        }
                    }.also { it.start() }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                finishRun(generation, error)
            }
        }
        synchronized(lifecycleLock) {
            if (runGate.isCurrent(generation) && runGate.isStarting) {
                startupJob = launcher
                launcher.start()
            } else {
                launcher.cancel()
            }
        }
        return true
    }

    private fun createServiceAccess(
        app: Context,
        settings: AppSettings,
        service: AutoRegisterAccessibilityService
    ) = object : AutoRegisterAccessibilityServiceAccess {
        private val finder = NodeFinder()
        override fun currentPackage(): String? = service.currentPackage()
        override fun currentRoot(): AccessibilityNodeInfo? = service.currentRoot()
        override fun displaySize(): Pair<Int, Int> = service.displaySize()
        override suspend fun clickNodeOrCenter(node: AccessibilityNodeInfo, fallbackBounds: Rect): Boolean {
            if (clickNodeOrBounds(node)) return true
            val (w, h) = service.displaySize()
            val clamped = Rect(
                fallbackBounds.left.coerceIn(0, w),
                fallbackBounds.top.coerceIn(0, h),
                fallbackBounds.right.coerceIn(0, w),
                fallbackBounds.bottom.coerceIn(0, h)
            )
            if (clamped.isEmpty) return false
            return GestureController(service) { service.currentPackage() == settings.targetPackage }
                .click(clamped.exactCenterX(), clamped.exactCenterY(), GestureController.DEFAULT_TAP_DURATION_MS)
        }
        override suspend fun clickNodeOrBounds(node: AccessibilityNodeInfo): Boolean {
            val target = finder.clickable(node) ?: node
            if (!target.refresh() || !target.isVisibleToUser || !target.isEnabled) return false
            val gesture = GestureController(service) { service.currentPackage() == settings.targetPackage }
            if (gesture.clickNode(target)) return true
            if (!target.refresh()) return false
            val bounds = Rect().also(target::getBoundsInScreen)
            return !bounds.isEmpty && gesture.click(
                bounds.exactCenterX(),
                bounds.exactCenterY(),
                GestureController.DEFAULT_TAP_DURATION_MS
            )
        }
        override suspend fun pressBack(): Boolean =
            GestureController(service) { service.currentPackage() == settings.targetPackage }.back()
    }

    fun setRapidRefresh(context: Context, enabled: Boolean, intervalMs: Long) {
        initialize(context)
        val app = context.applicationContext
        scope.launch {
            val repository = SettingsRepository(app)
            repository.update { it.copy(rapidRefreshEnabled = enabled, rapidRefreshIntervalMs = intervalMs.coerceIn(100,60000)) }
            engine?.updateScanTiming(repository.settings.first())
        }
    }

    fun setHealthyRefreshRange(context: Context, minMinutes: Int, maxMinutes: Int) {
        initialize(context)
        val app = appContext ?: return
        scope.launch {
            val (safeMin, safeMax) = AppSettings.normalizeHealthyRefreshMinutes(minMinutes, maxMinutes)
            val repository = SettingsRepository(app)
            repository.setHealthyRefreshMinutes(safeMin, safeMax)
            engine?.updateScanTiming(repository.settings.first())
            LogRepository(app).add("Đã đổi chu kỳ làm mới định kỳ thành $safeMin–$safeMax phút")
        }
    }

    /** All entry points (including the floating control) wait for scope writes to finish. */
    suspend fun updateBookingPreferences(context: Context, transform: (AppSettings) -> AppSettings) {
        initialize(context)
        synchronized(lifecycleLock) {
            runGate.beginConfigurationWrite()
            stop()
        }
        try {
            SettingsRepository(context.applicationContext).update(transform)
        } finally {
            runGate.endConfigurationWrite()
        }
    }

    fun setContinuousMode(enabled: Boolean) {
        engine?.updateContinuousMode(enabled)
        val app = appContext ?: return
        scope.launch {
            SettingsRepository(app).update { current ->
                current.copy(
                    continuousMode = enabled,
                    stopAfterSuccess = if (enabled) false else current.stopAfterSuccess
                )
            }
            LogRepository(app).add(
                if (enabled) "Đã bật chế độ chạy liên tục 24/7" else "Đã tắt chế độ chạy liên tục"
            )
        }
    }

    /** Legacy compatibility API: updates `refreshIntervalMs` and syncs timing to any running engine. */
    fun setScanInterval(context: Context, intervalMs: Long) {
        initialize(context)
        val app = appContext ?: return
        scope.launch {
            val repository = SettingsRepository(app)
            val applied = ScanBudgetPolicy.normalizeInterval(intervalMs)
            repository.update { it.copy(refreshIntervalMs = applied) }
            engine?.updateScanTiming(repository.settings.first())
        }
    }

    fun syncScanTiming(context: Context) {
        initialize(context)
        val app = appContext ?: return
        val running = engine ?: return
        scope.launch { running.updateScanTiming(SettingsRepository(app).settings.first()) }
    }

    fun restoreIfNeeded(context: Context) = synchronized(lifecycleLock) {
        initialize(context)
        val session = AutomationSessionStore(context.applicationContext)
        if (session.shouldRun && !session.isPaused && AutoRegisterAccessibilityService.isEnabled() &&
            !runGate.isStarting && engine == null) {
            startOrResume(context.applicationContext, launchTarget = true)
        }
    }

    fun stop() = stopInternal(preserveRunIntent = false)

    private fun stopInternal(preserveRunIntent: Boolean) = synchronized(lifecycleLock) {
        runGate.invalidate()
        val previous = engine
        engine = null
        previous?.stop()
        startupJob?.cancel()
        startupJob = null
        automationJob?.let { lastStoppingJob = it; it.cancel() }
        automationJob = null
        cancelJob?.cancel()
        cancelJob = null
        syncControls?.stop()
        syncControls = null
        syncJob?.let { lastStoppingJob = it; it.cancel() }
        syncJob = null
        bookingBus.stop()
        activeTargetPackage = null
        AutoRegisterAccessibilityService.instance?.clearObservedContent()
        _state.value = _state.value.copy(
            state = AutomationState.STOPPED,
            watchPhase = WatchPhase.STOPPED,
            isLoadErrorActive = false,
            nextRefreshAtEpochMs = null,
            errorRetryCount = 0,
            activeZoneLabel = null,
            selectedZoneCount = 0,
            activeDayLabel = null,
            scheduledStartEpochMs = null,
            wrongShiftAlert = null,
            enteredAtMs = System.currentTimeMillis(),
            message = "Đã dừng"
        )
        appContext?.let { app ->
            if (!preserveRunIntent) {
                AutomationSessionStore(app).markStopped()
                app.stopService(Intent(app, AutomationForegroundService::class.java))
            } else {
                _state.value = _state.value.copy(
                    state = AutomationState.WAITING_FOR_TARGET_APP,
                    watchPhase = WatchPhase.PAUSED,
                    message = "Trợ năng mất kết nối • chờ kết nối lại hoặc mở Trợ năng"
                )
            }
        }
    }

    private fun finishRun(generation: Long, error: Exception? = null, message: String = "Đã dừng") = synchronized(lifecycleLock) {
        if (!runGate.isCurrent(generation)) return@synchronized
        runGate.invalidate()
        engine = null
        automationJob = null
        cancelJob = null
        syncJob = null
        syncControls?.stop()
        syncControls = null
        if (error != null) {
            val session = if (bookingState.value.phase in setOf(BookingPhase.IDLE, BookingPhase.STOPPED, BookingPhase.ERROR)) {
                bookingBus.begin(false, BookingPhase.NAVIGATING, error.message.orEmpty())
            } else bookingSession ?: bookingBus.begin(false, BookingPhase.NAVIGATING, error.message.orEmpty())
            session.publish(AgentRole.COORDINATOR, BookingPhase.ERROR, error.message ?: "Không thể chạy")
        } else if (_state.value.state == AutomationState.ERROR) {
            bookingSession?.publish(AgentRole.COORDINATOR, BookingPhase.ERROR, _state.value.message)
        } else bookingBus.stop(message)
        activeTargetPackage = null
        AutoRegisterAccessibilityService.instance?.clearObservedContent()
        if (error != null) {
            _state.value = _state.value.copy(
                state = AutomationState.ERROR,
                watchPhase = WatchPhase.ERROR,
                isLoadErrorActive = false,
                nextRefreshAtEpochMs = null,
                errorRetryCount = 0,
                scheduledStartEpochMs = null,
                enteredAtMs = System.currentTimeMillis(),
                message = "Không thể chạy tool: ${error.message ?: error::class.java.simpleName}"
            )
        } else if (_state.value.state == AutomationState.ERROR) {
            _state.value = _state.value.copy(
                watchPhase = WatchPhase.ERROR,
                isLoadErrorActive = false,
                nextRefreshAtEpochMs = null,
                errorRetryCount = 0,
                scheduledStartEpochMs = null
            )
        } else {
            _state.value = _state.value.copy(
                state = AutomationState.STOPPED,
                watchPhase = WatchPhase.STOPPED,
                isLoadErrorActive = false,
                nextRefreshAtEpochMs = null,
                errorRetryCount = 0,
                activeZoneLabel = null,
                selectedZoneCount = 0,
                activeDayLabel = null,
                scheduledStartEpochMs = null,
                enteredAtMs = System.currentTimeMillis(),
                message = message
            )
        }
        appContext?.let { app ->
            AutomationSessionStore(app).markStopped()
            app.stopService(Intent(app, AutomationForegroundService::class.java))
        }
    }

    /** Discovery and booking share the same ownership gate and cannot click concurrently. */
    fun syncZones(context: Context) {
        initialize(context)
        val app = context.applicationContext
        val generation = synchronized(lifecycleLock) {
            stop()
            runGate.beginStart() ?: return
        }
        scope.launch {
            try {
                runGate.prepare(generation, { UiConfigAgent(SettingsRepository(app)).load() }) { settings ->
                    val session = bookingBus.begin(settings.dryRunMode, BookingPhase.SYNCING, "Đang đồng bộ khu vực Giờ vàng")
                    bookingSession = session
                    activeTargetPackage = settings.targetPackage
                    _state.value = StateSnapshot(
                        state = AutomationState.WAITING_FOR_SCHEDULE_SCREEN,
                        watchPhase = WatchPhase.SYNCING,
                        message = "Đang đồng bộ khu vực"
                    )
                    val discoveryControls = RunControlGate(android.os.SystemClock::elapsedRealtime)
                    syncControls = discoveryControls
                    syncJob = scope.launch(start = CoroutineStart.LAZY) {
                        try {
                            val navigator = NavigatorScraperAgent(
                                context = app,
                                targetPackage = settings.targetPackage,
                                settings = settings,
                                actionAllowed = { runGate.isCurrent(generation) && !discoveryControls.isPaused },
                                onStatus = { text ->
                                    session.publish(AgentRole.NAVIGATOR_SCRAPER, BookingPhase.SYNCING, text)
                                    synchronized(lifecycleLock) {
                                        if (runGate.isCurrent(generation) && !discoveryControls.isPaused) {
                                            _state.value = _state.value.copy(
                                                state = AutomationState.WAITING_FOR_SCHEDULE_SCREEN,
                                                watchPhase = WatchPhase.SYNCING,
                                                nextRefreshAtEpochMs = null,
                                                message = text
                                            )
                                        }
                                    }
                                },
                                awaitReady = { discoveryControls.awaitRunning() },
                                elapsedMs = discoveryControls::activeTimeMs
                            )
                            check(AutoRegisterAccessibilityService.instance != null) { "Hãy bật Trợ năng trước khi đồng bộ khu vực" }
                            var launched = false
                            while (runGate.isCurrent(generation)) {
                                discoveryControls.awaitRunning()
                                try {
                                    if (!launched) {
                                        check(navigator.launchTarget()) { "Không mở được ứng dụng mục tiêu; hãy cài ứng dụng mô phỏng nếu đang thử" }
                                        launched = true
                                    }
                                    val labels = navigator.discoverZones()
                                    check(labels.isNotEmpty()) { "Chưa đọc được khu vực Giờ vàng; không thay dữ liệu đã lưu" }
                                    if (!runGate.isCurrent(generation)) return@launch
                                    val zones = ZoneRepository(app).replaceDiscovered(settings.targetPackage, labels)
                                    val message = "Đã đồng bộ ${zones.size} khu vực. Quay lại tool để chọn khu vực và ca."
                                    LogRepository(app).add(message)
                                    finishRun(generation, message = message)
                                    break
                                } catch (_: NavigationSuspendedException) {
                                    discoveryControls.awaitRunning()
                                    delay(150)
                                }
                            }
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (error: Exception) {
                            finishRun(generation, error)
                        } finally {
                            if (runGate.isCurrent(generation)) finishRun(generation)
                        }
                    }.also { it.start() }
                    ContextCompat.startForegroundService(
                        app,
                        Intent(app, AutomationForegroundService::class.java).setAction(AutomationForegroundService.ACTION_SYNC)
                    )
                }
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                finishRun(generation, error)
            }
        }
    }

    fun enterBankingMode(context: Context) {
        initialize(context)
        val accessibilityService = AutoRegisterAccessibilityService.instance
        stop()
        val app = context.applicationContext
        app.stopService(Intent(app, FloatingOverlayService::class.java))
        app.stopService(Intent(app, CoordinateCaptureOverlayService::class.java))
        accessibilityService?.disableForBankingMode()
        _state.value = StateSnapshot(
            state = AutomationState.STOPPED,
            watchPhase = WatchPhase.STOPPED,
            message = "Chế độ ngân hàng • đã tắt tool, nút nổi và Trợ năng"
        )
    }

    fun onUiEvent(packageName: String) {
        _uiEvents.tryEmit(packageName)
    }

    fun onAccessibilityConnectionChanged(enabled: Boolean) {
        if (enabled) return
        synchronized(lifecycleLock) {
            val preserveRunIntent = appContext?.let { AutomationSessionStore(it).shouldRun } == true
            stopInternal(preserveRunIntent)
        }
    }
}
