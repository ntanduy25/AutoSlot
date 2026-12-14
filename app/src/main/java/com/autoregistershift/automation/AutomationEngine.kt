package com.autoregistershift.automation

import android.app.KeyguardManager
import android.content.Context
import android.graphics.Rect
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.accessibility.AccessibilityNodeInfo
import com.autoregistershift.automation.agents.AgentRole
import com.autoregistershift.automation.agents.GrabZoneFilterPolicy
import com.autoregistershift.automation.agents.BookingPhase
import com.autoregistershift.automation.agents.BookingSession
import com.autoregistershift.automation.agents.NavigationSuspendedException
import com.autoregistershift.automation.agents.NavigatorScraperAgent
import com.autoregistershift.automation.agents.PollingSniperAgent
import com.autoregistershift.automation.agents.ValidatorFallbackAgent
import com.autoregistershift.data.BookingSuccessLogRepository
import com.autoregistershift.data.PendingRegistrationRepository
import com.autoregistershift.data.LogRepository
import com.autoregistershift.data.ShiftHistoryRepository
import com.autoregistershift.model.AppSettings
import com.autoregistershift.model.CoordinatePoint
import com.autoregistershift.model.LogLevel
import com.autoregistershift.model.PeakHourZone
import com.autoregistershift.model.ShiftAttemptStatus
import com.autoregistershift.model.ShiftInfo
import com.autoregistershift.service.AutoRegisterAccessibilityService
import com.autoregistershift.service.FloatingOverlayService
import com.autoregistershift.util.TargetDayHelper
import com.autoregistershift.util.CoordinateConverter
import com.autoregistershift.util.TimeRegex
import com.autoregistershift.util.UpcomingDay
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.random.Random
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.withTimeoutOrNull

class AutomationEngine(
    private val context: Context,
    private val settings: AppSettings,
    private val logs: LogRepository,
    private val history: ShiftHistoryRepository,
    private val bookingSuccessLog: BookingSuccessLogRepository,
    private val selectedZones: List<PeakHourZone>,
    private val bookingSession: BookingSession,
    launchTargetOnStart: Boolean = true,
    private val onConsumeScheduledStart: suspend () -> Unit = {},
    private val onSnapshot: (StateSnapshot) -> Unit
) {
    private val stopToken = AutomationStopToken()
    private val controls = RunControlGate(SystemClock::elapsedRealtime)
    private val watchLock = Any()
    private val watchTracker = PassiveWatchTracker(
        minRefreshMs = settings.minRefreshIntervalMs,
        maxRefreshMs = settings.maxRefreshIntervalMs
    )
    private val stolenTracker = StolenShiftTracker()
    private val localRetryCooldowns = ConcurrentHashMap<String, Long>()
    private val stateMachine = StateMachine()
    private val finder = NodeFinder()
    private val resultDetector = ValidatorFallbackAgent(finder)
    private val pollingAgent = PollingSniperAgent(settings)
    private var zoneIndex = 0
    private val activeZone: PeakHourZone? get() = selectedZones.getOrNull(zoneIndex)
    private val activeZoneLabel: String? get() = activeZone?.label ?: navigator.currentZoneLabel
    private var zoneNeedsNavigation = true
    private var probeCurrentZone = true
    private var zoneEnteredAtMs = 0L
    private var activeTargetDay: UpcomingDay? = null
    private var dayNeedsSelection = false
    private var dayTabConfirmed = true
    private var daySelectRetries = 0
    private var lastPrunedDate: LocalDate = LocalDate.now()
    private val launchRequested = AtomicBoolean(launchTargetOnStart)
    private val manualRefreshRequested = AtomicBoolean(false)
    private val startNowRequested = AtomicBoolean(false)
    @Volatile private var scheduledStartTargetMs: Long? =
        if (settings.isScheduledStartPending()) settings.scheduledStartEpochMs else null
    @Volatile private var scheduledTriggerWasPending = scheduledStartTargetMs != null
    @Volatile private var activeWrongShiftAlert: WrongShiftAlert? = null
    private val wakeSignals = MutableSharedFlow<Unit>(
        replay = 0,
        extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    private var pendingShift: ShiftInfo? = null
    private var currentObservedCardZone: String? = null
    private var verifiedRegistrationIdentity: BookingIdentityEvidence? = null
    private var lastRegistrationGateReason: String? = null
    private val pendingRegistrations = PendingRegistrationRepository(context)
    private val quarantinedSubmissions = mutableSetOf<String>()
    private var observedActiveDate: LocalDate? = null
    private var lastRejectedSlots: String? = null
    private var currentAttemptBudget: SlotAttemptBudget? = null
    private var exitingAttempt = false
    @Volatile private var rapidRefreshEnabled = settings.rapidRefreshEnabled
    @Volatile private var rapidRefreshIntervalMs = settings.rapidRefreshIntervalMs
    private var nextRapidRefreshAtMs = 0L
    private var rateLimitRefreshNotBeforeMs = 0L
    private var rateLimitRecoveryAttempts = 0
    private val completedTargets = mutableSetOf<String>()
    private val navigator = NavigatorScraperAgent(
        context = context,
        targetPackage = settings.targetPackage,
        settings = settings,
        actionAllowed = { stopToken.isActive && !controls.isPaused && deviceReady() },
        onStatus = { message ->
            bookingSession.publish(AgentRole.NAVIGATOR_SCRAPER, BookingPhase.NAVIGATING, message, activeZoneLabel)
            publish(message)
        },
        awaitReady = { waitWhilePaused() },
        elapsedMs = controls::activeTimeMs,
        onPhase = { phase, message ->
            transition(
                if (phase == WatchPhase.LAUNCHING) AutomationState.WAITING_FOR_TARGET_APP
                else AutomationState.WAITING_FOR_SCHEDULE_SCREEN,
                message,
                phase
            )
        }
    )
    @Volatile private var scanIntervalMs =
        ScanBudgetPolicy.normalizeInterval(settings.refreshIntervalMs)
    @Volatile private var behaviorJitterEnabled = settings.antiDetectionEnabled
    @Volatile private var waitAfterSwipeMs = settings.waitAfterSwipeMs
    @Volatile private var maxRefreshesPerMinute = settings.maxRefreshesPerMinute
    @Volatile private var refreshSwipeDurationMs = settings.refreshSwipeDurationMs
    @Volatile private var continuousMode = settings.continuousMode
    private val clickLimiter = RateLimiter(limit = { settings.maxClicksPerMinute })
    private val refreshLimiter = RateLimiter(limit = { maxRefreshesPerMinute })
    private val errorRefreshLimiter = RateLimiter(limit = {
        maxOf(maxRefreshesPerMinute, PassiveWatchPolicy.MIN_ERROR_RECOVERY_REFRESHES_PER_MINUTE)
    })
    @Volatile private var refreshCount = 0
    @Volatile private var successCount = 0
    @Volatile private var fullCount = 0
    @Volatile private var scannedCount = 0
    private var unknownScreenCount = 0
    private var lastCountedSequence = -1L
    private var lastObservedShiftIds: List<String> = emptyList()
    private var pendingHealthyResetAfterLoad = false
    private var rateLimitBannerLogged = false
    @Volatile private var watchPhase: WatchPhase = when {
        scheduledStartTargetMs != null -> WatchPhase.SCHEDULED_WAIT
        launchTargetOnStart -> WatchPhase.LAUNCHING
        else -> WatchPhase.NAVIGATING
    }
    @Volatile private var currentMessage: String = "Đã dừng"
    private val startedAt = SystemClock.elapsedRealtime()

    val isPaused: Boolean get() = controls.isPaused
    val isActive: Boolean get() = stopToken.isActive && controls.isActive
    val currentWrongShiftAlert: WrongShiftAlert? get() = activeWrongShiftAlert

    fun updateContinuousMode(enabled: Boolean) {
        continuousMode = enabled
        publish(if (enabled) "Chế độ 24/7 đang bật" else "Chế độ 24/7 đã tắt")
    }

    /** Queues an immediate refresh without interrupting the active automation session. */
    fun requestManualRefresh(): Boolean {
        if (!stopToken.isActive || controls.isPaused || scheduledStartTargetMs != null) return false
        manualRefreshRequested.set(true)
        wakeSignals.tryEmit(Unit)
        return true
    }

    /** Releases a pending [WatchPhase.SCHEDULED_WAIT] immediately to start launching now. */
    fun triggerStartNow(): Boolean {
        if (!stopToken.isActive) return false
        if (scheduledStartTargetMs == null) return false
        startNowRequested.set(true)
        scheduledStartTargetMs = null
        if (controls.isPaused) controls.resume()
        wakeSignals.tryEmit(Unit)
        return true
    }

    fun updateScheduledStart(enabled: Boolean, epochMs: Long?) {
        if (watchPhase != WatchPhase.SCHEDULED_WAIT) {
            return
        }
        val next = if (enabled && (epochMs ?: 0L) > System.currentTimeMillis()) epochMs else null
        scheduledStartTargetMs = next
        if (next == null) {
            startNowRequested.set(true)
        }
        wakeSignals.tryEmit(Unit)
        publish()
    }

    fun clearWrongShiftAlert() {
        activeWrongShiftAlert = null
        publish()
    }

    /** Applies updated 2-5 minute healthy refresh bounds and gesture timing live. */
    fun updateScanTiming(newSettings: AppSettings) {
        rapidRefreshEnabled = newSettings.rapidRefreshEnabled
        rapidRefreshIntervalMs = newSettings.rapidRefreshIntervalMs.coerceIn(100L, 60_000L)
        nextRapidRefreshAtMs = controls.activeTimeMs() + rapidRefreshIntervalMs
        if (rateLimitRefreshNotBeforeMs > 0L) rateLimitRefreshNotBeforeMs = controls.activeTimeMs() +
            PassiveWatchPolicy.rateLimitRefreshIntervalMs(rapidRefreshEnabled, rapidRefreshIntervalMs)
        scanIntervalMs = ScanBudgetPolicy.normalizeInterval(newSettings.refreshIntervalMs)
        behaviorJitterEnabled = newSettings.antiDetectionEnabled
        waitAfterSwipeMs = newSettings.waitAfterSwipeMs.coerceIn(20, 1_500)
        refreshSwipeDurationMs = newSettings.refreshSwipeDurationMs
            .coerceIn(ScanBudgetPolicy.MIN_SWIPE_MS, 400)
        maxRefreshesPerMinute = ScanBudgetPolicy.refreshesPerMinute(scanIntervalMs)
        val activeNow = controls.activeTimeMs()
        synchronized(watchLock) {
            watchTracker.updateWindow(
                newMinMs = newSettings.minRefreshIntervalMs,
                newMaxMs = newSettings.maxRefreshIntervalMs,
                activeNowMs = activeNow
            )
        }
        wakeSignals.tryEmit(Unit)
        val (minMinutes, maxMinutes) = AppSettings.normalizeHealthyRefreshMinutes(
            newSettings.minRefreshIntervalMinutes,
            newSettings.maxRefreshIntervalMinutes
        )
        publish(if (rapidRefreshEnabled) "Tải lịch tùy chọn • ${rapidRefreshIntervalMs} ms"
            else "Làm mới định kỳ • $minMinutes–$maxMinutes phút")
    }

    suspend fun run() {
        try {
            pendingRegistrations.prune()
            quarantinedSubmissions.addAll(pendingRegistrations.identities(settings.effectiveTargetPackage))
            bookingSuccessLog.pruneExpired()
            lastPrunedDate = LocalDate.now()
            val (minMinutes, maxMinutes) = AppSettings.normalizeHealthyRefreshMinutes(
                settings.minRefreshIntervalMinutes,
                settings.maxRefreshIntervalMinutes
            )
            if (scheduledStartTargetMs != null) {
                awaitScheduledStartWindow()
                if (!stopToken.isActive) return
            }
            transition(
                AutomationState.WAITING_FOR_TARGET_APP,
                "Tool bắt đầu",
                if (launchRequested.get()) WatchPhase.LAUNCHING else WatchPhase.NAVIGATING
            )
            logs.add(
                "Tool bắt đầu • theo dõi trực tiếp (làm mới định kỳ $minMinutes–$maxMinutes phút)" +
                    if (continuousMode) " • 24/7" else ""
            )
            while (stopToken.isActive) {
                try {
                    runAutomationLoop()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    logs.add(
                        "Lỗi runtime: ${error.message ?: error::class.java.simpleName}",
                        LogLevel.ERROR
                    )
                    transition(
                        if (continuousMode) AutomationState.WAITING_FOR_SCHEDULE_SCREEN else AutomationState.ERROR,
                        "Có lỗi • ${if (continuousMode) "đang tự phục hồi" else "đã dừng"}",
                        if (continuousMode) WatchPhase.NAVIGATING else WatchPhase.ERROR
                    )
                    if (!continuousMode) {
                        stopToken.stop()
                        break
                    }
                    delay(1_500)
                }
            }
        } catch (_: CancellationException) {
            // Stop is immediate: every pending delay and gesture wait is cancelled.
        } finally {
            stopToken.stop()
            controls.stop()
            synchronized(watchLock) { watchTracker.clearSchedule() }
        }
    }

    private suspend fun awaitScheduledStartWindow() {
        while (stopToken.isActive && !startNowRequested.get()) {
            waitWhilePaused()
            val targetMs = scheduledStartTargetMs ?: break
            val remaining = targetMs - System.currentTimeMillis()
            if (remaining <= 0L) break
            val clockLabel = formatClockTime(targetMs)
            transition(
                AutomationState.WAITING_FOR_TARGET_APP,
                "Hẹn chạy lúc $clockLabel",
                WatchPhase.SCHEDULED_WAIT
            )
            bookingSession.publish(AgentRole.COORDINATOR, BookingPhase.NAVIGATING, "Hẹn chạy lúc $clockLabel")
            waitInterruptibly(minOf(remaining, 1_000L))
        }
        if (!stopToken.isActive) return
        scheduledStartTargetMs = null
        startNowRequested.set(false)
        if (scheduledTriggerWasPending) {
            scheduledTriggerWasPending = false
            launchRequested.set(true)
            try {
                onConsumeScheduledStart()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
            }
            logs.add("Đã tới giờ hẹn • bắt đầu mở ứng dụng mục tiêu")
        }
    }

    private suspend fun runAutomationLoop() {
        while (stopToken.isActive) {
            currentCoroutineContext().ensureActive()
            waitWhilePaused()
            if (maximumRunReached()) {
                failAndStop("Đã đạt thời gian chạy tối đa")
                break
            }
            val service = AutoRegisterAccessibilityService.instance
            if (service == null) {
                synchronized(watchLock) { watchTracker.clearSchedule() }
                transition(AutomationState.WAITING_FOR_TARGET_APP, "Đang chờ dịch vụ Trợ năng", WatchPhase.NAVIGATING)
                delay(500)
                continue
            }
            if (!deviceReady()) {
                transition(
                    AutomationState.WAITING_FOR_TARGET_APP,
                    "Thiết bị đang khóa hoặc màn hình tắt",
                    WatchPhase.NAVIGATING
                )
                delay(500)
                continue
            }

            if (navigator.dismissKnownBalanceNotice()) {
                waitInterruptibly(40L)
                continue
            }

            if (launchRequested.get() || zoneNeedsNavigation || probeCurrentZone) {
                val dayPlan = refreshDayPlan(advanceFromCurrent = false)
                if (dayPlan.allCompleted) {
                    val doneMsg = "Đã đăng ký đủ các khung giờ cho tất cả các ngày đã chọn"
                    logs.add(doneMsg, LogLevel.SUCCESS)
                    publish(doneMsg, WatchPhase.STOPPED)
                    stop()
                    break
                }
                val shouldLaunch = launchRequested.get()
                if (!shouldLaunch && service.currentPackage() != settings.targetPackage) {
                    handleOffTargetApp()
                    continue
                }
                launchRequested.set(false)
                val navigationStarted = SystemClock.elapsedRealtime()
                val outcome = try {
                    StartFlowCoordinator.prepare(
                        launchTarget = shouldLaunch,
                        probeCurrentZone = probeCurrentZone,
                        selectedZoneLabels = selectedZones.map { it.label },
                        preferredZoneIndex = zoneIndex,
                        initialTargetDate = dayPlan.targetDay?.date,
                        onPhase = { phase, message ->
                            val machineState = if (phase == WatchPhase.LAUNCHING) {
                                AutomationState.WAITING_FOR_TARGET_APP
                            } else {
                                AutomationState.WAITING_FOR_SCHEDULE_SCREEN
                            }
                            transition(machineState, message, phase)
                        },
                        launch = { navigator.launchTarget() },
                        isTargetForeground = { service.currentPackage() == settings.targetPackage },
                        ensureScheduleWithoutZoneChange = { navigator.ensureScheduleWithoutZoneChange() },
                        resumeCurrentZone = { labels -> navigator.resumeCurrentZone(labels) },
                        openZone = { label -> navigator.openZone(label) },
                        selectDay = { targetDate -> navigator.selectDay(targetDate) }
                    )
                } catch (_: NavigationSuspendedException) {
                    if (shouldLaunch && service.currentPackage() != settings.targetPackage) {
                        launchRequested.set(true)
                    }
                    waitWhilePaused()
                    delay(100)
                    continue
                }
                when (outcome) {
                    is StartFlowResult.Failed -> {
                        if (!shouldLaunch && service.currentPackage() != settings.targetPackage) {
                            handleOffTargetApp()
                            continue
                        }
                        failAndStop(outcome.reason)
                        break
                    }
                    is StartFlowResult.Ready -> {
                        zoneIndex = outcome.zoneIndex
                        zoneNeedsNavigation = false
                        probeCurrentZone = false
                        dayNeedsSelection = dayPlan.targetDay != null && !outcome.daySelected
                        dayTabConfirmed = dayPlan.targetDay == null || outcome.daySelected
                        daySelectRetries = 0
                        pendingShift = null
                        pendingHealthyResetAfterLoad = false
                        rateLimitBannerLogged = false
                        unknownScreenCount = 0
                        resetObservedShiftCache()
                        stolenTracker.clear()
                        val activeNow = controls.activeTimeMs()
                        zoneEnteredAtMs = activeNow
                        val sampledIntervalMs = synchronized(watchLock) {
                            resetHealthyRefreshSchedule(activeNow)
                        }
                        val zoneDesc = activeZoneLabel ?: "Khu vực hiện tại"
                        val daySuffix = activeTargetDay?.let { " • ${DaySelectionPolicy.formatActiveDayLabel(it)}" }.orEmpty()
                        val status = "Đang theo dõi trực tiếp • $zoneDesc$daySuffix"
                        bookingSession.publish(
                            AgentRole.NAVIGATOR_SCRAPER,
                            BookingPhase.POLLING,
                            status,
                            activeZoneLabel
                        ) {
                            it.copy(
                                lastNavigationDurationMs = SystemClock.elapsedRealtime() - navigationStarted,
                                lastCycleIntervalMs = sampledIntervalMs
                            )
                        }
                        logs.add(
                            "${if (outcome.reusedCurrentZone) "Tiếp tục" else "Đã mở"} $zoneDesc$daySuffix" +
                                " • làm mới định kỳ sau ${formatDuration(sampledIntervalMs)}"
                        )
                        transition(AutomationState.CHECKING_SLOTS, status, WatchPhase.WATCHING)
                        continue
                    }
                }
            }

            if (service.currentPackage() != settings.targetPackage) {
                handleOffTargetApp()
                continue
            }

            val observedSequence = service.contentChangeSequence(settings.targetPackage)
            val root = service.currentRoot()
            if (finder.containsAny(root, settings.prohibitedTexts)) {
                failAndStop("Phát hiện CAPTCHA/OTP/xác minh; tool đã dừng")
                break
            }

            // Day rollover check + sequential day tab switch when scheduled day changes.
            if (LocalDate.now() != lastPrunedDate) {
                val rolloverPlan = refreshDayPlan(advanceFromCurrent = false)
                if (rolloverPlan.allCompleted) {
                    logs.add("Đã đăng ký đủ các khung giờ cho tất cả các ngày đã chọn", LogLevel.SUCCESS)
                    stop()
                    break
                }
            }
            if (dayNeedsSelection && activeTargetDay != null && isScheduleScreen(root)) {
                val target = activeTargetDay!!
                val dayLabel = DaySelectionPolicy.formatActiveDayLabel(target)
                transition(AutomationState.WAITING_FOR_SCHEDULE_SCREEN, "Đang chọn ngày $dayLabel", WatchPhase.SELECTING_DAY)
                val switched = navigator.selectDay(target.date)
                if (switched) {
                    dayNeedsSelection = false
                    dayTabConfirmed = true
                    daySelectRetries = 0
                } else {
                    dayTabConfirmed = false
                    daySelectRetries++
                    if (daySelectRetries >= MAX_DAY_SELECT_RETRIES) {
                        // Grab may keep its current tab without exposing a selected state.
                        // The detail screen still has to confirm the actual date before submitting.
                        dayNeedsSelection = false
                    } else {
                        delay(400L)
                    }
                }
                resetObservedShiftCache()
                stolenTracker.clear()
                continue
            }

            val onErrorHost = isScheduleLoadErrorHost(root)
            if (isDetail(service) ||
                (!onErrorHost && resultDetector.detect(root, settings) == RegistrationResult.FULL)
            ) {
                unknownScreenCount = 0
                dismissFullOrBlockingModal(service)
                returnToList(service)
                delay(40)
                continue
            }

            val (_, screenHeight) = service.displaySize()
            val onVerifiedSchedule = isScheduleScreen(root)
            val scan = if (onVerifiedSchedule) {
                scanScheduleShifts(root, screenHeight, observedSequence)
            } else {
                ShiftScanResult.EMPTY
            }
            val fallbackEnabled = point("first_slot")?.enabled == true
            val hasTimeRange = onVerifiedSchedule && finder.hasTimeRange(root)
            val hasVisibleSlots = scan.observed.isNotEmpty() || hasTimeRange
            val evaluation = evaluateScheduleHealth(root, onVerifiedSchedule, hasVisibleSlots)

            val activeNow = controls.activeTimeMs()
            if (evaluation.health != WatchScheduleHealth.RATE_LIMITED) {
                rateLimitBannerLogged = false
            }
            if (PassiveWatchPolicy.isConfirmedHealthy(evaluation.health) && rateLimitRefreshNotBeforeMs > 0L) {
                rateLimitRefreshNotBeforeMs = 0L
                rateLimitRecoveryAttempts = 0
                synchronized(watchLock) { resetHealthyRefreshSchedule(activeNow) }
            }
            var resetAfterSlowRefresh = false
            val recoveredRetries = synchronized(watchLock) {
                when {
                    watchTracker.isLoadErrorActive && PassiveWatchPolicy.isConfirmedHealthy(evaluation.health) -> {
                        val attempts = watchTracker.errorRetryCount
                        pendingHealthyResetAfterLoad = false
                        resetHealthyRefreshSchedule(activeNow)
                        attempts
                    }
                    pendingHealthyResetAfterLoad && PassiveWatchPolicy.isConfirmedHealthy(evaluation.health) -> {
                        pendingHealthyResetAfterLoad = false
                        resetHealthyRefreshSchedule(activeNow)
                        resetAfterSlowRefresh = true
                        -1
                    }
                    pendingHealthyResetAfterLoad && evaluation.health == WatchScheduleHealth.RATE_LIMITED -> {
                        pendingHealthyResetAfterLoad = false
                        rateLimitBannerLogged = false
                        resetHealthyRefreshSchedule(activeNow)
                        -1
                    }
                    evaluation.health == WatchScheduleHealth.LOAD_ERROR -> {
                        pendingHealthyResetAfterLoad = false
                        -1
                    }
                    else -> {
                        if (PassiveWatchPolicy.isConfirmedHealthy(evaluation.health)) {
                            watchTracker.ensureHealthySchedule(activeNow)
                        }
                        -1
                    }
                }
            }
            if (resetAfterSlowRefresh) {
                val nextIntervalMs = synchronized(watchLock) { watchTracker.lastSampledIntervalMs }
                bookingSession.publish(
                    AgentRole.POLLING_SNIPER,
                    BookingPhase.POLLING,
                    "Đang theo dõi trực tiếp • ${activeZoneLabel ?: "Lịch ca"}",
                    activeZoneLabel
                ) { it.copy(lastCycleIntervalMs = nextIntervalMs) }
                logs.addRoutine("Làm mới hoàn tất • lần làm mới tới sau ${formatDuration(nextIntervalMs)}")
            }
            if (recoveredRetries >= 0) {
                val nextIntervalMs = synchronized(watchLock) { watchTracker.lastSampledIntervalMs }
                bookingSession.publish(
                    AgentRole.POLLING_SNIPER,
                    BookingPhase.POLLING,
                    "Đã khôi phục lịch • ${activeZoneLabel ?: "Lịch ca"}",
                    activeZoneLabel
                ) { it.copy(lastCycleIntervalMs = nextIntervalMs) }
                logs.add(
                    "Lịch ca đã bình thường sau $recoveredRetries lần thử lại • làm mới định kỳ sau ${formatDuration(nextIntervalMs)}"
                )
            }

            val candidate = if (onVerifiedSchedule) {
                resolveEligibleBookingCandidate(root, scan, hasTimeRange, fallbackEnabled)
            } else null
            val legacyRotationDue = rapidRefreshEnabled && activeNow - zoneEnteredAtMs >= settings.minRefreshIntervalMs
            val healthyRefreshDue = if (evaluation.health == WatchScheduleHealth.RATE_LIMITED) {
                rateLimitRefreshNotBeforeMs > 0L && activeNow >= rateLimitRefreshNotBeforeMs
            } else if (rapidRefreshEnabled) activeNow >= nextRapidRefreshAtMs
                else synchronized(watchLock) { watchTracker.isHealthyRefreshDue(activeNow) }
            val action = PassiveWatchPolicy.decide(
                health = evaluation.health,
                hasEligibleSlot = candidate != null,
                manualRefreshRequested = manualRefreshRequested.get(),
                healthyRefreshDue = healthyRefreshDue,
                selectedZoneCount = if (rapidRefreshEnabled && !legacyRotationDue) 0 else selectedZones.size
            )

            when (action) {
                PassiveWatchAction.WAIT_LOADING -> {
                    unknownScreenCount = 0
                    val recovering = isLoadErrorActive()
                    waitForRefreshSettle(
                        service = service,
                        contentSequenceBeforeRefresh = observedSequence,
                        timeoutMs = PassiveWatchPolicy.REFRESH_LOAD_TIMEOUT_MS,
                        isErrorRecovery = recovering
                    )
                }

                PassiveWatchAction.NAVIGATE_TO_SCHEDULE -> {
                    zoneNeedsNavigation = true
                    probeCurrentZone = true
                    synchronized(watchLock) { watchTracker.clearSchedule() }
                    unknownScreenCount++
                    transition(
                        AutomationState.WAITING_FOR_SCHEDULE_SCREEN,
                        "Đang chờ đúng màn hình đăng ký ca",
                        WatchPhase.NAVIGATING
                    )
                    if (ContinuousRunPolicy.shouldStopForUnknownScreen(
                            continuousMode,
                            unknownScreenCount,
                            settings.maxUnknownScreens
                        )
                    ) {
                        failAndStop("Giao diện không xác định quá nhiều lần")
                        break
                    }
                    unknownScreenCount = unknownScreenCount.coerceAtMost(settings.maxUnknownScreens)
                    delay(500)
                }

                PassiveWatchAction.WAIT_RATE_LIMIT -> {
                    unknownScreenCount = 0
                    val dismissed = dismissRateLimitDialog(service, closeOnly = true)
                    waitWhilePaused()
                    service.clearRecentEventTexts(settings.targetPackage)
                    val rateLimitNow = controls.activeTimeMs()
                    val intervalMs = synchronized(watchLock) {
                        pendingHealthyResetAfterLoad = false
                        if (rateLimitRefreshNotBeforeMs <= 0L) {
                            rateLimitRefreshNotBeforeMs = rateLimitNow + PassiveWatchPolicy.rateLimitRefreshIntervalMs(rapidRefreshEnabled, rapidRefreshIntervalMs)
                        }
                        (rateLimitRefreshNotBeforeMs - rateLimitNow).coerceAtLeast(0L)
                    }
                    if (dismissed || !rateLimitBannerLogged) {
                        val status = "Thông báo tải thường xuyên • chờ ${formatDuration(intervalMs)}"
                        bookingSession.publish(
                            AgentRole.POLLING_SNIPER,
                            BookingPhase.POLLING,
                            status,
                            activeZoneLabel
                        ) { it.copy(lastCycleIntervalMs = intervalMs) }
                        rateLimitBannerLogged = !dismissed
                    }
                    val watchLabel = if (dismissed) {
                        "Đang theo dõi trực tiếp • ${activeZoneLabel ?: "Lịch ca"}"
                    } else {
                        "Thông báo tải thường xuyên • ${activeZoneLabel ?: "Lịch ca"}"
                    }
                    transition(AutomationState.CHECKING_SLOTS, watchLabel, WatchPhase.WATCHING)
                    waitDuringPassiveWatch(
                        service = service,
                        initialSequence = service.contentChangeSequence(settings.targetPackage),
                        allowRateLimitBanner = !dismissed
                    )
                }

                PassiveWatchAction.RECOVER_LOAD_ERROR -> {
                    unknownScreenCount = 0
                    manualRefreshRequested.set(false)
                    val (backoffMs, attempt) = synchronized(watchLock) {
                        val waitMs = watchTracker.recordErrorRetryAttempt()
                        waitMs to watchTracker.errorRetryCount
                    }
                    val retryLabel = "Lỗi tải • Đang thử lại (#$attempt)"
                    transition(AutomationState.REFRESHING, retryLabel, WatchPhase.ERROR_RETRYING)
                    bookingSession.publish(
                        AgentRole.POLLING_SNIPER,
                        BookingPhase.POLLING,
                        retryLabel,
                        activeZoneLabel
                    )
                    val seqBefore = service.contentChangeSequence(settings.targetPackage)
                    val dispatched = performScheduleRefresh(
                        service = service,
                        isErrorRecovery = true,
                        allowGenericRefreshButton = evaluation.assessment.hasStrongErrorText
                    )
                    resetObservedShiftCache()
                    if (dispatched) {
                        waitForRefreshSettle(
                            service = service,
                            contentSequenceBeforeRefresh = seqBefore,
                            timeoutMs = PassiveWatchPolicy.ERROR_RELOAD_TIMEOUT_MS,
                            isErrorRecovery = true
                        )
                    }
                    if (!stopToken.isActive || controls.isPaused || !deviceReady() ||
                        service.currentPackage() != settings.targetPackage
                    ) {
                        continue
                    }
                    val afterRoot = service.currentRoot()
                    if (finder.containsAny(afterRoot, settings.prohibitedTexts)) continue
                    val afterOnSchedule = isScheduleScreen(afterRoot)
                    val afterHasSlots = afterOnSchedule &&
                        (finder.hasTimeRange(afterRoot) || finder.detectShifts(afterRoot, screenHeight, confirmedActiveDate()).isNotEmpty())
                    val afterEval = evaluateScheduleHealth(afterRoot, afterOnSchedule, afterHasSlots)
                    if (PassiveWatchPolicy.isConfirmedHealthy(afterEval.health)) {
                        continue
                    }
                    transition(AutomationState.WAITING_FOR_DATA, retryLabel, WatchPhase.ERROR_RETRYING)
                    waitDuringErrorBackoff(service, backoffMs, screenHeight)
                }

                PassiveWatchAction.MANUAL_REFRESH,
                PassiveWatchAction.HEALTHY_REFRESH -> {
                    unknownScreenCount = 0
                    val isManual = action == PassiveWatchAction.MANUAL_REFRESH
                    manualRefreshRequested.set(false)
                    // Stay on the active day until all required shifts for that day are booked.
                    if (!isManual && settings.selectedDaysOfWeek.isNotEmpty()) {
                        val plan = refreshDayPlan(advanceFromCurrent = false)
                        if (plan.allCompleted) {
                            logs.add("Đã đăng ký đủ các khung giờ cho tất cả các ngày đã chọn", LogLevel.SUCCESS)
                            stop()
                            break
                        }
                        if (dayNeedsSelection && plan.targetDay != null) {
                            synchronized(watchLock) { resetHealthyRefreshSchedule(controls.activeTimeMs()) }
                            continue
                        }
                    }
                    val recoveringRateLimit = evaluation.health == WatchScheduleHealth.RATE_LIMITED
                    val statusLabel = if (recoveringRateLimit) "Đang tải lại trang báo giới hạn" else if (isManual) "Đang tải lại thủ công" else "Đang làm mới định kỳ"
                    transition(AutomationState.REFRESHING, statusLabel, WatchPhase.REFRESHING)
                    val seqBefore = service.contentChangeSequence(settings.targetPackage)
                    val dispatched = performScheduleRefresh(
                        service = service,
                        isErrorRecovery = recoveringRateLimit,
                        allowGenericRefreshButton = false
                    )
                    resetObservedShiftCache()
                    if (!dispatched) {
                        pendingHealthyResetAfterLoad = false
                        synchronized(watchLock) {
                            watchTracker.deferRefresh(controls.activeTimeMs(), PassiveWatchPolicy.REFRESH_BLOCKED_RETRY_MS)
                        }
                        if (recoveringRateLimit) rateLimitRefreshNotBeforeMs = controls.activeTimeMs() + PassiveWatchPolicy.rateLimitRefreshIntervalMs(rapidRefreshEnabled, rapidRefreshIntervalMs)
                        transition(AutomationState.CHECKING_SLOTS, "Tạm hoãn làm mới • ${activeZoneLabel ?: "Lịch ca"}", WatchPhase.WATCHING)
                        waitDuringPassiveWatch(service, observedSequence)
                        continue
                    }
                    if (recoveringRateLimit) {
                        rateLimitRecoveryAttempts++
                        rateLimitRefreshNotBeforeMs = controls.activeTimeMs() + PassiveWatchPolicy.rateLimitRefreshIntervalMs(rapidRefreshEnabled, rapidRefreshIntervalMs)
                        logs.add("Đã tải lại trang báo giới hạn • lần $rateLimitRecoveryAttempts")
                    }
                    pendingHealthyResetAfterLoad = true
                    waitForRefreshSettle(
                        service = service,
                        contentSequenceBeforeRefresh = seqBefore,
                        timeoutMs = PassiveWatchPolicy.REFRESH_LOAD_TIMEOUT_MS,
                        isErrorRecovery = recoveringRateLimit
                    )
                    if (!stopToken.isActive || controls.isPaused || !deviceReady() ||
                        service.currentPackage() != settings.targetPackage
                    ) {
                        continue
                    }
                    val afterRoot = service.currentRoot()
                    if (finder.containsAny(afterRoot, settings.prohibitedTexts)) continue
                    val afterOnSchedule = isScheduleScreen(afterRoot)
                    val afterHasSlots = afterOnSchedule &&
                        (finder.hasTimeRange(afterRoot) || finder.detectShifts(afterRoot, screenHeight, confirmedActiveDate()).isNotEmpty())
                    val afterEval = evaluateScheduleHealth(afterRoot, afterOnSchedule, afterHasSlots)
                    when {
                        PassiveWatchPolicy.isConfirmedHealthy(afterEval.health) -> {
                            pendingHealthyResetAfterLoad = false
                            rateLimitRecoveryAttempts = 0
                            rateLimitRefreshNotBeforeMs = 0L
                            val nextIntervalMs = synchronized(watchLock) {
                                resetHealthyRefreshSchedule(controls.activeTimeMs())
                            }
                            bookingSession.publish(
                                AgentRole.POLLING_SNIPER,
                                BookingPhase.POLLING,
                                "Đang theo dõi trực tiếp • ${activeZoneLabel ?: "Lịch ca"}",
                                activeZoneLabel
                            ) { it.copy(lastCycleIntervalMs = nextIntervalMs) }
                        }
                        afterEval.health == WatchScheduleHealth.RATE_LIMITED -> {
                            pendingHealthyResetAfterLoad = false
                            rateLimitBannerLogged = false
                            if (rateLimitRefreshNotBeforeMs <= 0L) {
                                rateLimitRefreshNotBeforeMs = controls.activeTimeMs() + PassiveWatchPolicy.rateLimitRefreshIntervalMs(rapidRefreshEnabled, rapidRefreshIntervalMs)
                            }
                        }
                        afterEval.health == WatchScheduleHealth.LOAD_ERROR -> {
                            pendingHealthyResetAfterLoad = false
                            synchronized(watchLock) { watchTracker.enterLoadError() }
                        }
                    }
                }

                PassiveWatchAction.ROTATE_ZONE -> {
                    unknownScreenCount = 0
                    manualRefreshRequested.set(false)
                    if (selectedZones.size > 1) {
                        val previousLabel = activeZoneLabel ?: ""
                        zoneIndex = (zoneIndex + 1) % selectedZones.size
                        zoneNeedsNavigation = true
                        probeCurrentZone = false
                        resetObservedShiftCache()
                        stolenTracker.clear()
                        synchronized(watchLock) { watchTracker.clearSchedule() }
                        logs.add(
                            "Hết chu kỳ theo dõi $previousLabel • chuyển sang ${activeZone?.label.orEmpty()} (${zoneIndex + 1}/${selectedZones.size})"
                        )
                    }
                }

                PassiveWatchAction.PASSIVE_WAIT -> {
                    unknownScreenCount = 0
                    val zoneDesc = activeZoneLabel ?: "Lịch ca"
                    val watchMessage = when {
                        scan.observed.isNotEmpty() && scan.selected == null ->
                            "Đang theo dõi $zoneDesc • chưa có ca phù hợp mới"
                        evaluation.assessment.hasHealthyEmptyText ->
                            "Đang theo dõi $zoneDesc • chưa có ca"
                        else -> "Đang theo dõi trực tiếp • $zoneDesc"
                    }
                    transition(AutomationState.CHECKING_SLOTS, watchMessage, WatchPhase.WATCHING)
                    waitDuringPassiveWatch(service, observedSequence)
                }

                PassiveWatchAction.BOOK_VISIBLE_SLOT -> {
                    unknownScreenCount = 0
                    if (candidate == null) {
                        transition(AutomationState.CHECKING_SLOTS, "Đang theo dõi trực tiếp • ${activeZoneLabel ?: "Lịch ca"}", WatchPhase.WATCHING)
                        waitDuringPassiveWatch(service, observedSequence)
                        continue
                    }
                    if (!attemptBooking(service, candidate.detected, candidate.shift)) {
                        break
                    }
                }
            }
        }
    }

    private fun resetHealthyRefreshSchedule(activeNowMs: Long): Long {
        val legacy = watchTracker.resetHealthySchedule(activeNowMs)
        nextRapidRefreshAtMs = activeNowMs + rapidRefreshIntervalMs
        return if (rapidRefreshEnabled) rapidRefreshIntervalMs else legacy
    }

    /** One candidate owns one deadline, including recovery; retries cannot extend it. */
    private suspend fun attemptBooking(service: AutoRegisterAccessibilityService, selected: DetectedShift?, shift: ShiftInfo): Boolean {
        val budget = SlotAttemptBudget(SystemClock.elapsedRealtime(), SystemClock::elapsedRealtime)
        currentAttemptBudget = budget
        exitingAttempt = false
        budget.progress("opening")
        var outcome: Boolean? = null
        var abandonedReason: String? = null
        try {
            outcome = withTimeoutOrNull(budget.remainingWorkMs().coerceAtLeast(1L)) {
                attemptBookingWork(service, selected, shift)
            }
            if (outcome == null) abandonedReason = "Hết thời gian xử lý ca"
        } catch (abandoned: SlotAttemptAbandoned) {
            abandonedReason = abandoned.detail
        } finally {
            exitingAttempt = true
            try {
                if (budget.needsReconciliation()) {
                    quarantinedSubmissions += shift.identifier
                    pendingRegistrations.mark(settings.effectiveTargetPackage, shift)
                    logs.add("Chờ xác minh • ${shift.date} • ${shift.canonicalRangeId} • ${shift.area}")
                }
                if (stopToken.isActive && !controls.isPaused) {
                    if (abandonedReason == "Ca đã có người nhận") {
                        budget.markResponseKnown()
                        pendingRegistrations.resolve(settings.effectiveTargetPackage, shift)
                        quarantinedSubmissions -= shift.identifier
                        fullCount++
                        stolenTracker.markStolen(shift.identifier)
                    }
                    if (abandonedReason != null) {
                        markLocalRetryCooldown(shift.identifier)
                        logs.add("${abandonedReason} • bỏ ca để nhận ca khác")
                    }
                    if (!isScheduleScreen(service.currentRoot())) {
                        val returned = returnToList(service)
                        if (!returned && stopToken.isActive && !controls.isPaused) {
                            failAndStop("Không về được danh sách trong giới hạn 5 giây; đã dừng để tránh kẹt thao tác")
                        }
                    }
                }
            } finally {
                currentAttemptBudget = null
                exitingAttempt = false
                pendingShift = null
                currentObservedCardZone = null
                verifiedRegistrationIdentity = null
                lastRegistrationGateReason = null
            }
        }
        return outcome != false && stopToken.isActive
    }

    /** Returns true to keep running the automation loop, or false if the run has stopped. */
    private suspend fun attemptBookingWork(
        service: AutoRegisterAccessibilityService,
        selected: DetectedShift?,
        shift: ShiftInfo
    ): Boolean {
        pendingShift = shift
        // Grab's map paints the zone name but does not expose it to accessibility.
        // Retain the explicit zone from the actual clicked card, never from settings alone.
        val isGrab = settings.targetPackage == GrabZoneFilterPolicy.PACKAGE
        val observedCardZone = if (isGrab && selected != null) {
            WrongShiftGuardPolicy.actualZone(finder.visibleNodes(selected.node).map { finder.nodeText(it) }, selectedZones.map { it.label })
        } else null
        currentObservedCardZone = observedCardZone
        service.clearRecentEventTexts(settings.targetPackage)
        val slotActionStartedAt = SystemClock.elapsedRealtime()

        val opened = openSlot(service, selected, slotActionStartedAt)
        if ((!isGrab || !opened) && isShiftAlreadyTaken(service, slotActionStartedAt)) {
            handleFullShiftAndExit(service, shift)
            return true
        }
        if (!opened) {
            markLocalRetryCooldown(shift.identifier)
            dismissBlockingDialog(service)
            returnToList(service)
            settleAfterReturningToSchedule(service)
            return true
        }
        currentAttemptBudget?.progress("detail-opened")
        val pressed = if (isGrab) tryGrabRegistration(service, slotActionStartedAt, shift) else null
        val registrationEventStartedAt = pressed?.startedAtMs ?: SystemClock.elapsedRealtime()
        val dispatchedAtMs = pressed?.acceptedAtMs ?: submitRegistrationFallback(service, shift, slotActionStartedAt)
        if (dispatchedAtMs == null) {
            if (isShiftAlreadyTaken(service, slotActionStartedAt)) {
                handleFullShiftAndExit(service, shift)
                return true
            }
            markLocalRetryCooldown(shift.identifier)
            dismissBlockingDialog(service)
            returnToList(service)
            settleAfterReturningToSchedule(service)
            return true
        }
        bookingSession.publish(
            AgentRole.POLLING_SNIPER,
            BookingPhase.BOOKING,
            "Đăng ký ${shift.startTime}–${shift.endTime}",
            activeZoneLabel
        ) { it.copy(bookingAttempts = it.bookingAttempts + 1) }

        logs.add("Đã gửi đăng ký • ${shift.date} ${shift.canonicalRangeId} • khu vực đọc từ thẻ: ${observedCardZone ?: activeZoneLabel}")
        val pressTiming = if (pressed == null) {
            "Từ mở ca đến Android nhận thao tác: ${dispatchedAtMs - slotActionStartedAt} ms"
        } else {
            "Mở ca → gửi thao tác ${pressed.startedAtMs - slotActionStartedAt} ms" +
                " • thấy nút → gửi ${pressed.startedAtMs - pressed.buttonSeenAtMs} ms" +
                " • xác thực → gửi ${pressed.startedAtMs - pressed.verifiedAtMs} ms" +
                " • Android phản hồi ${pressed.acceptedAtMs - pressed.startedAtMs} ms" +
                (if (pressed.direct) " • nút Trợ năng" else " • chạm tọa độ")
        }
        logs.add(pressTiming)
        bookingSession.publish(AgentRole.POLLING_SNIPER, BookingPhase.BOOKING, pressTiming, activeZoneLabel)
        val result = awaitRegistrationResult(service, registrationEventStartedAt)
        val latencyMs = SystemClock.elapsedRealtime() - registrationEventStartedAt
        logs.add("Thông báo gốc Grab • " + service.recentEventTexts(settings.targetPackage, registrationEventStartedAt).takeLast(8).joinToString(" | "))
        logs.add("Phản hồi đăng ký • $result • ${latencyMs}ms • ${shift.date} ${shift.canonicalRangeId}")
        resultDetector.recordResult(bookingSession, result, latencyMs)
        when (result) {
            RegistrationResult.SUCCESS -> {
                currentAttemptBudget?.markResponseKnown()
                quarantinedSubmissions -= shift.identifier
                pendingRegistrations.resolve(settings.effectiveTargetPackage, shift)
                val confirmedRoot = service.currentRoot()
                val confirmedLabels = finder.visibleNodes(confirmedRoot).filterNot { it.isPassword }.map { finder.nodeText(it) }
                val observed = WrongShiftGuardPolicy.observedIdentity(
                    text = confirmedLabels.joinToString("\n"),
                    labels = confirmedLabels + listOfNotNull(observedCardZone),
                    selectedDateLabels = finder.selectedDateLabels(confirmedRoot),
                    knownZoneLabels = selectedZones.map { it.label }
                )
                val actual = WrongShiftGuardPolicy.confirmedIdentity(
                    observed,
                    verifiedRegistrationIdentity,
                    settings.targetPackage == GrabZoneFilterPolicy.PACKAGE &&
                        service.recentEventTexts(settings.targetPackage, registrationEventStartedAt)
                            .any(RegistrationEventPolicy::isGrabBookingConfirmed)
                )
                val record = if (actual.isComplete) bookingSuccessLog.recordSuccess(
                    date = actual.date!!,
                    startTime = actual.range!!.first,
                    endTime = actual.range.second,
                    zoneName = actual.actualZone!!,
                    targetPackage = settings.effectiveTargetPackage
                ) else null
                val alert = WrongShiftGuardPolicy.confirmedAlert(settings, actual, shift, activeZoneLabel, record?.id)
                if (alert != null) {
                    logs.add("Phát hiện xác nhận lệch ca: ${alert.reason} • ${alert.displayLine} • ${alert.actualZone ?: "khu vực chưa rõ"}", LogLevel.ERROR)
                    if (settings.autoCancelWrongShift && alert.canCancel) {
                        val cancelled = runAutoCancelWrongShift(service, alert)
                        if (!stopToken.isActive) return false
                        if (cancelled) return true
                    }
                    activeWrongShiftAlert = alert
                    pause()
                    publish("${alert.reason}: ${alert.displayLine}", WatchPhase.PAUSED)
                    return true
                }
                // confirmedAlert returns null only for a complete, matching observed identity.
                val resolvedDate = actual.date!!
                val canonical = actual.range!!
                val confirmedShift = shift.copy(
                    date = resolvedDate.toString(),
                    startTime = canonical.first,
                    endTime = canonical.second
                )

                successCount++
                history.record(shift.identifier, ShiftAttemptStatus.SUCCESS)
                val compactLine = TargetDayHelper.formatCompactBookingLine(
                    resolvedDate,
                    canonical.first,
                    canonical.second
                )
                logs.add("Đăng ký thành công • $compactLine", LogLevel.SUCCESS)
                notifySuccess()
                completedTargets += pollingAgent.completionKey(activeZone, confirmedShift)
                val desiredForDate = settings.selectedShiftsForDay(resolvedDate)

                if (settings.selectedDaysOfWeek.isNotEmpty()) {
                    val bookedForDay = bookingSuccessLog.getBookedRangeIdsForDate(resolvedDate,
                        settings.effectiveTargetPackage, activeZoneLabel?.let { setOf(it) } ?: emptySet())
                    val dayFinished = DaySelectionPolicy.isDayComplete(resolvedDate, settings, bookedForDay)
                    val shouldAdvanceDay = dayFinished
                    val nextPlan = refreshDayPlan(advanceFromCurrent = shouldAdvanceDay)
                    if (nextPlan.allCompleted) {
                        logs.add("Đã đăng ký đủ các khung giờ cho tất cả các ngày đã chọn", LogLevel.SUCCESS)
                        stop()
                        return false
                    }
                } else if (desiredForDate.isNotEmpty() &&
                    (if (selectedZones.isEmpty()) listOf(null) else selectedZones).all { zone ->
                        desiredForDate.all { range ->
                            val times = TimeRegex.parseRange(range) ?: return@all false
                            pollingAgent.completionKey(zone, confirmedShift.copy(startTime = times.first, endTime = times.second)) in completedTargets
                        }
                    }
                ) {
                    logs.add("Đã đăng ký đủ các khung giờ đã chọn", LogLevel.SUCCESS)
                    stop()
                    return false
                }

                transition(AutomationState.CHECKING_RESULT, "Đăng ký thành công", WatchPhase.REGISTERING)
                if (PostRegistrationPolicy.shouldStop(
                        registerAll = settings.registerAll,
                        autoReturnToList = settings.autoReturnToList,
                        stopAfterSuccess = settings.stopAfterSuccess,
                        continuousMode = continuousMode,
                        successCount = successCount,
                        maximumRegistrations = settings.maxRegistrations
                    )
                ) {
                    stop()
                    return false
                }
                if (settings.autoReturnToList && !returnToList(service)) {
                    logs.add(
                        "Đăng ký thành công nhưng chưa xác nhận được màn hình danh sách; đang chờ phục hồi",
                        LogLevel.ERROR
                    )
                }
                settleAfterReturningToSchedule(service)
            }
            RegistrationResult.FULL -> {
                handleFullShiftAndExit(service, shift)
            }
            RegistrationResult.NETWORK_ERROR,
            RegistrationResult.UNKNOWN -> {
                markLocalRetryCooldown(shift.identifier)
                dismissBlockingDialog(service)
                returnToList(service)
                settleAfterReturningToSchedule(service)
            }
        }
        return true
    }

    private suspend fun runAutoCancelWrongShift(
        service: AutoRegisterAccessibilityService,
        alert: WrongShiftAlert
    ): Boolean {
        if (!alert.canCancel) return false
        transition(AutomationState.RETURNING_TO_LIST, "Đang tự hủy ca lệch: ${alert.displayLine}", WatchPhase.CANCELING)
        val coordinator = CancelShiftCoordinator(
            settings = settings,
            navigator = navigator,
            successLog = bookingSuccessLog,
            finder = finder,
            onStatus = { status -> publish(status, WatchPhase.CANCELING) }
        )
        val targetDate = runCatching { LocalDate.parse(alert.dateIso) }.getOrNull() ?: return false
        val rangeId = "${alert.startTime}-${alert.endTime}"
        val outcome = coordinator.cancel(
            service = createServiceAccess(service),
            targetDate = targetDate,
            canonicalRangeId = rangeId,
            recordId = alert.recordId,
            activeZoneLabel = alert.actualZone,
            launchIfNeeded = false
        )
        return when (outcome) {
            is CancelShiftOutcome.Cancelled -> {
                activeWrongShiftAlert = null
                pendingShift?.identifier?.let(::markLocalRetryCooldown)
                zoneNeedsNavigation = true
                logs.add("Đã tự hủy ca lệch ${alert.displayLine}")
                settleAfterReturningToSchedule(service)
                true
            }
            is CancelShiftOutcome.BlockedBySafety -> {
                failAndStop(outcome.reason)
                false
            }
            is CancelShiftOutcome.Failed -> {
                logs.add("Tự hủy ca lệch chưa xong: ${outcome.reason}", LogLevel.ERROR)
                false
            }
        }
    }

    private suspend fun handleOffTargetApp() {
        zoneNeedsNavigation = true
        probeCurrentZone = true
        resetObservedShiftCache()
        stolenTracker.clear()
        synchronized(watchLock) { watchTracker.resetAll() }
        transition(
            AutomationState.WAITING_FOR_TARGET_APP,
            "Đã rời ứng dụng mục tiêu • tạm ngừng thao tác",
            WatchPhase.NAVIGATING
        )
        launchRequested.set(true)
        waitInterruptibly(1_000L)
    }

    fun pause() {
        if (!stopToken.isActive || !controls.pause()) return
        wakeSignals.tryEmit(Unit)
        publish()
    }

    fun resume() {
        if (!stopToken.isActive || !controls.resume()) return
        wakeSignals.tryEmit(Unit)
        bookingSession.publish(AgentRole.COORDINATOR, BookingPhase.POLLING, "Đang tiếp tục", activeZoneLabel)
        publish("Đang tiếp tục")
    }

    fun stop() {
        stopToken.stop()
        controls.stop()
        manualRefreshRequested.set(false)
        scheduledStartTargetMs = null
        stolenTracker.clear()
        synchronized(watchLock) { watchTracker.resetAll() }
        wakeSignals.tryEmit(Unit)
        transition(AutomationState.STOPPED, "Đã dừng", WatchPhase.STOPPED)
    }

    private suspend fun performScheduleRefresh(
        service: AutoRegisterAccessibilityService,
        isErrorRecovery: Boolean,
        allowGenericRefreshButton: Boolean
    ): Boolean {
        waitWhilePaused()
        val root = service.currentRoot()
        if (finder.containsAny(root, settings.prohibitedTexts)) return false
        val limiter = if (isErrorRecovery) errorRefreshLimiter else refreshLimiter
        var permitAcquired = false
        if (isErrorRecovery) {
            val retryNode = finder.findRetryAction(root, allowGenericRefresh = allowGenericRefreshButton)
            if (retryNode != null) {
                if (!limiter.tryAcquire()) return false
                permitAcquired = true
                val retryText = finder.nodeText(retryNode).ifBlank { finder.subtreeText(retryNode) }
                val clicked = verifyAndClickNodeFast(
                    service = service,
                    node = retryNode,
                    allowNonSchedule = true,
                    jitterPx = TAP_JITTER_PX
                ) {
                    canAct(service, allowNonSchedule = isScheduleLoadErrorHost(service.currentRoot()))
                }
                if (clicked) {
                    refreshCount++
                    logs.add("Đã bấm nút thử lại '$retryText'")
                    publish()
                    return true
                }
            }
        }

        if (!permitAcquired && !limiter.tryAcquire()) return false
        val start = point("refresh_start") ?: return false
        val end = point("refresh_end") ?: return false
        val allowHost = isErrorRecovery && isScheduleLoadErrorHost(service.currentRoot())
        if (!start.enabled || !end.enabled || !canAct(service, allowNonSchedule = allowHost)) return false
        val (width, height) = service.displaySize()
        val startX = CoordinateConverter.toReal(start.xRatio, width).toFloat()
        val startY = CoordinateConverter.toReal(start.yRatio, height).toFloat()
        val endX = CoordinateConverter.toReal(end.xRatio, width).toFloat()
        val endY = CoordinateConverter.toReal(end.yRatio, height).toFloat()
        val offsetX = if (behaviorJitterEnabled) AntiDetectionPolicy.swipeOffsetPx(width, Random.nextDouble()) else 0f
        val offsetY = if (behaviorJitterEnabled) AntiDetectionPolicy.swipeOffsetPx(width, Random.nextDouble()) else 0f
        val curvePx = if (behaviorJitterEnabled) AntiDetectionPolicy.swipeCurvePx(width, Random.nextDouble()) else 0f
        val baseSwipeMs = refreshSwipeDurationMs.coerceIn(ScanBudgetPolicy.MIN_SWIPE_MS, 400L)
        val durationMs = if (behaviorJitterEnabled) AntiDetectionPolicy.durationMs(baseSwipeMs, Random.nextDouble()) else baseSwipeMs
        val ok = GestureController(service) {
            canAct(service, allowNonSchedule = isErrorRecovery && isScheduleLoadErrorHost(service.currentRoot()))
        }.swipe(
            startX + offsetX,
            startY + offsetY,
            endX + offsetX,
            endY + offsetY,
            durationMs,
            curvePx
        )
        if (ok) {
            refreshCount++
            publish()
        }
        return ok
    }

    private suspend fun waitForRefreshSettle(
        service: AutoRegisterAccessibilityService,
        contentSequenceBeforeRefresh: Long,
        timeoutMs: Long,
        isErrorRecovery: Boolean
    ) {
        val phase = if (isErrorRecovery) WatchPhase.ERROR_RETRYING else WatchPhase.REFRESHING
        val label = if (isErrorRecovery) {
            val count = synchronized(watchLock) { watchTracker.errorRetryCount }
            "Lỗi tải • Đang chờ tải lại (#$count)"
        } else {
            "Đang chờ dữ liệu"
        }
        transition(AutomationState.WAITING_FOR_DATA, label, phase)
        val started = controls.activeTimeMs()
        val minWait = if (isErrorRecovery) {
            maxOf(waitAfterSwipeMs, PassiveWatchPolicy.ERROR_SETTLE_MIN_MS)
        } else {
            maxOf(waitAfterSwipeMs, PassiveWatchPolicy.HEALTHY_SETTLE_MIN_MS)
        }
        val settlePolicy = RefreshContentSettlePolicy(
            minimumWaitMs = minWait,
            priorityContentWaitMs = PassiveWatchPolicy.SETTLE_PRIORITY_WAIT_MS,
            quietPeriodMs = PassiveWatchPolicy.SETTLE_QUIET_PERIOD_MS
        )
        val (_, screenHeight) = service.displaySize()
        while (stopToken.isActive && controls.activeTimeMs() - started < timeoutMs) {
            waitWhilePaused()
            if (!deviceReady() || service.currentPackage() != settings.targetPackage) return
            val root = service.currentRoot()
            if (finder.containsAny(root, settings.prohibitedTexts)) return
            val loading = finder.hasLoading(root, settings.loadingTexts)
            if (!loading && !isScheduleLoadErrorHost(root)) return
            val onSchedule = !loading && isScheduleScreen(root)
            val hasTimeRange = onSchedule && finder.hasTimeRange(root)
            if (onSchedule && hasTimeRange) {
                val hasUnprocessedShift = finder.detectShifts(root, screenHeight, confirmedActiveDate()).any {
                    val qualified = pollingAgent.qualify(it.shift, activeZone)
                    pollingAgent.matches(it.shift, activeZone, completedTargets, activeTargetDay?.date) &&
                        !stolenTracker.isStolenOnScreen(qualified.identifier) &&
                        !isInLocalRetryCooldown(qualified.identifier) &&
                        qualified.identifier !in quarantinedSubmissions &&
                        !history.shouldSkip(qualified.identifier, settings.shiftCooldownMs)
                }
                if (hasUnprocessedShift) return
            }
            val nowElapsed = SystemClock.elapsedRealtime()
            val lastContentEventAt = service.lastContentEventAtMs(settings.targetPackage)
            val quietForMs = if (lastContentEventAt == 0L) Long.MAX_VALUE else (nowElapsed - lastContentEventAt).coerceAtLeast(0L)
            val contentChanged = service.contentChangeSequence(settings.targetPackage) > contentSequenceBeforeRefresh
            if (settlePolicy.isReady(
                    elapsedMs = (controls.activeTimeMs() - started).coerceAtLeast(0L),
                    loading = loading,
                    contentChanged = contentChanged,
                    quietForMs = quietForMs,
                    priorityContentVisible = hasTimeRange
                )
            ) {
                return
            }
            waitInterruptibly(40L)
        }
    }

    /**
     * Stays silently on the healthy schedule screen until one of:
     * - Zero-lag Accessibility event signals new UI content
     * - 200 ms passive read-only snapshot check detects a silent update
     * - A load-error or prohibited verification prompt appears
     * - User taps Manual Refresh or updates the 2-5 minute window
     * - Randomized 2-5 minute healthy refresh timer expires
     */
    private suspend fun waitDuringPassiveWatch(
        service: AutoRegisterAccessibilityService,
        initialSequence: Long,
        allowRateLimitBanner: Boolean = false
    ) {
        var lastSequence = initialSequence
        val (_, screenHeight) = service.displaySize()
        while (stopToken.isActive) {
            waitWhilePaused()
            if (manualRefreshRequested.get()) return
            if (!deviceReady() || service.currentPackage() != settings.targetPackage) return
            val remainingMs = if (rateLimitRefreshNotBeforeMs > 0L) {
                (rateLimitRefreshNotBeforeMs - controls.activeTimeMs()).coerceAtLeast(0L)
            } else if (rapidRefreshEnabled) {
                (maxOf(nextRapidRefreshAtMs, rateLimitRefreshNotBeforeMs) - controls.activeTimeMs()).coerceAtLeast(0L)
            } else synchronized(watchLock) {
                watchTracker.remainingHealthyWaitMs(controls.activeTimeMs())
            }
            if (remainingMs <= 0L) return

            val currentSequence = service.contentChangeSequence(settings.targetPackage)
            if (currentSequence == lastSequence) {
                val sliceMs = minOf(remainingMs, PassiveWatchPolicy.PASSIVE_SNAPSHOT_POLL_MS).coerceAtLeast(1L)
                waitInterruptibly(sliceMs)
            }
            waitWhilePaused()
            if (manualRefreshRequested.get()) return
            if (!deviceReady() || service.currentPackage() != settings.targetPackage) return

            val updatedSequence = service.contentChangeSequence(settings.targetPackage)
            lastSequence = updatedSequence
            val root = service.currentRoot()
            if (finder.containsAny(root, settings.prohibitedTexts)) return
            val loading = finder.hasLoading(root, settings.loadingTexts)
            if (loading) continue
            val onSchedule = isScheduleScreen(root)
            if (!onSchedule && !(allowRateLimitBanner && isScheduleLoadErrorHost(root))) return

            val previousScannedCount = scannedCount
            val scan = if (onSchedule) {
                scanScheduleShifts(root, screenHeight, updatedSequence)
            } else {
                ShiftScanResult.EMPTY
            }
            if (scannedCount != previousScannedCount) {
                publish()
            }
            val fallbackEnabled = point("first_slot")?.enabled == true
            val hasTimeRange = onSchedule && finder.hasTimeRange(root)
            val evaluation = evaluateScheduleHealth(
                root = root,
                onVerifiedSchedule = onSchedule,
                hasVisibleSlots = scan.observed.isNotEmpty() || hasTimeRange
            )
            val stayInPassiveWait = if (allowRateLimitBanner) {
                evaluation.health == WatchScheduleHealth.RATE_LIMITED
            } else {
                PassiveWatchPolicy.isConfirmedHealthy(evaluation.health)
            }
            if (!stayInPassiveWait) return
            if (evaluation.health == WatchScheduleHealth.RATE_LIMITED) continue

            val candidate = resolveEligibleBookingCandidate(root, scan, hasTimeRange, fallbackEnabled)
            if (RefreshWakePolicy.shouldWake(
                    contentEventForTarget = true,
                    targetAppActive = true,
                    scheduleScreen = true,
                    loading = false,
                    unprocessedSlotVisible = candidate != null
                )
            ) {
                transition(AutomationState.CHECKING_SLOTS, "Phát hiện ca mới • mở tức thì", WatchPhase.REGISTERING)
                return
            }
        }
    }

    private suspend fun waitDuringErrorBackoff(
        service: AutoRegisterAccessibilityService,
        backoffMs: Long,
        screenHeight: Int
    ) {
        val deadline = controls.activeTimeMs() + backoffMs.coerceAtLeast(250L)
        while (stopToken.isActive) {
            waitWhilePaused()
            if (manualRefreshRequested.get()) return
            val remaining = deadline - controls.activeTimeMs()
            if (remaining <= 0L) return
            waitInterruptibly(minOf(remaining, 250L).coerceAtLeast(1L))
            if (!deviceReady() || service.currentPackage() != settings.targetPackage) return
            val root = service.currentRoot()
            if (finder.containsAny(root, settings.prohibitedTexts)) return
            val onSchedule = isScheduleScreen(root)
            if (onSchedule) {
                val hasSlots = finder.hasTimeRange(root) || finder.detectShifts(root, screenHeight, confirmedActiveDate()).isNotEmpty()
                val evaluation = evaluateScheduleHealth(root, onVerifiedSchedule = true, hasVisibleSlots = hasSlots)
                if (PassiveWatchPolicy.isConfirmedHealthy(evaluation.health)) return
            }
        }
    }

    private suspend fun waitInterruptibly(durationMs: Long, checkAttemptStall: Boolean = true) {
        if (checkAttemptStall) observeAttemptProgress()
        val remaining = if (exitingAttempt) currentAttemptBudget?.remainingTotalMs() else currentAttemptBudget?.remainingWorkMs()
        val boundedWait = remaining?.let { minOf(durationMs, it) } ?: durationMs
        withTimeoutOrNull(boundedWait.coerceAtLeast(1L)) {
            merge(
                AutomationController.uiEvents.filter { it.isNotBlank() },
                wakeSignals
            ).first()
        }
    }

    private fun observeAttemptProgress() {
        val budget = currentAttemptBudget ?: return
        if (exitingAttempt) return
        val service = AutoRegisterAccessibilityService.instance
        val root = service?.currentRoot()
        if (service != null && !budget.responseKnown && isShiftAlreadyTaken(service, 0L)) {
            budget.markResponseKnown()
            throw SlotAttemptAbandoned("Ca đã có người nhận")
        }
        val result = resultDetector.detect(root, settings)
        when {
            result == RegistrationResult.SUCCESS -> budget.progress("success-visible")
            result == RegistrationResult.NETWORK_ERROR -> budget.progress("network-error-visible")
            isScheduleScreen(root) -> budget.progress("list")
            service != null && isDetail(service) -> budget.progress(if (budget.submitted) "submitted-detail" else "detail")
        }
        if (budget.workExpired()) throw SlotAttemptAbandoned(
            if (budget.remainingWorkMs() <= 0L) "Hết thời gian xử lý ca" else "Ca không có tiến triển")
    }

    /**
     * Re-verifies node freshness (`refresh()`), `isVisibleToUser`, non-empty screen-clamped bounds,
     * before a direct `ACTION_CLICK`. Injected touches also check overlay coverage and use
     * live re-measured bounds with a 30 ms gesture at the center.
     */
    private suspend fun verifyAndClickNodeFast(
        service: AutoRegisterAccessibilityService,
        node: AccessibilityNodeInfo,
        allowNonSchedule: Boolean,
        jitterPx: Float = 0f,
        onDispatch: () -> Unit = {},
        extraAllowed: () -> Boolean = { true }
    ): Boolean {
        waitWhilePaused()
        if (!canAct(service, allowNonSchedule = allowNonSchedule)) return false
        val target = finder.clickable(node) ?: node
        if (!target.refresh() || !target.isVisibleToUser || !target.isEnabled) return false
        val (screenWidth, screenHeight) = service.displaySize()
        val bounds = Rect().also(target::getBoundsInScreen)
        val clamped = clampBoundsToScreen(bounds, screenWidth, screenHeight) ?: return false
        if (!clickLimiter.tryAcquire()) return false

        val actionClicked = GestureController(service) {
            canAct(service, allowNonSchedule = allowNonSchedule) && extraAllowed()
        }.clickNode(target, onDispatch)
        if (actionClicked) return true

        // Re-read live bounds before dispatching the crisp 30 ms gesture fallback.
        if (!target.refresh() || !target.isVisibleToUser || !target.isEnabled) return false
        val liveBounds = Rect().also(target::getBoundsInScreen)
        val liveClamped = clampBoundsToScreen(liveBounds, screenWidth, screenHeight) ?: return false
        val tapX = liveClamped.exactCenterX() + if (jitterPx > 0f && behaviorJitterEnabled) {
            AntiDetectionPolicy.tapOffsetPx(minOf(jitterPx, liveClamped.width() * 0.2f), Random.nextDouble())
        } else 0f
        val tapY = liveClamped.exactCenterY() + if (jitterPx > 0f && behaviorJitterEnabled) {
            AntiDetectionPolicy.tapOffsetPx(minOf(jitterPx, liveClamped.height() * 0.2f), Random.nextDouble())
        } else 0f
        if (!canAct(service, allowNonSchedule = allowNonSchedule) || !extraAllowed()) return false
        return GestureController(service) {
            canAct(service, allowNonSchedule = allowNonSchedule) && extraAllowed()
        }.click(tapX, tapY, GestureController.DEFAULT_TAP_DURATION_MS)
    }

    private fun clampBoundsToScreen(bounds: Rect, screenWidth: Int, screenHeight: Int): Rect? {
        if (bounds.isEmpty || screenWidth <= 0 || screenHeight <= 0) return null
        val clamped = Rect(
            bounds.left.coerceIn(0, screenWidth),
            bounds.top.coerceIn(0, screenHeight),
            bounds.right.coerceIn(0, screenWidth),
            bounds.bottom.coerceIn(0, screenHeight)
        )
        return clamped.takeIf { !it.isEmpty && it.width() > 1 && it.height() > 1 }
    }

    private suspend fun openSlot(
        service: AutoRegisterAccessibilityService,
        detected: DetectedShift?,
        actionStartedAtMs: Long
    ): Boolean {
        transition(AutomationState.OPENING_SLOT, "Đang mở ca", WatchPhase.REGISTERING)
        val fullTimeoutMs = settings.waitAfterOpenSlotMs.coerceAtLeast(350L)
        if (detected != null) {
            var openingDispatchedAtMs = 0L
            val clicked = verifyAndClickNodeFast(
                service = service,
                node = detected.node,
                allowNonSchedule = false,
                jitterPx = 0f,
                onDispatch = { openingDispatchedAtMs = SystemClock.elapsedRealtime() }
            )
            if (clicked) {
                val detailReady = waitForDetailEventDriven(service, actionStartedAtMs, fullTimeoutMs)
                bookingSession.publish(AgentRole.POLLING_SNIPER, BookingPhase.BOOKING,
                    "Chuẩn bị mở ca ${openingDispatchedAtMs - actionStartedAtMs} ms • chờ trang ${SystemClock.elapsedRealtime() - openingDispatchedAtMs} ms",
                    activeZoneLabel)
                if (detailReady) return true
                if (isShiftAlreadyTaken(service, actionStartedAtMs)) return false
            }
            // Fallback to clamped detected bounds if node reference went stale during list update.
            val (width, height) = service.displaySize()
            val clamped = clampBoundsToScreen(detected.bounds, width, height)
            if (clamped != null &&
                safeClickScreenPoint(
                    service,
                    clamped.exactCenterX(),
                    clamped.exactCenterY(),
                    jitterPx = 0f
                ) { canAct(service) }
            ) {
                if (waitForDetailEventDriven(service, actionStartedAtMs, fullTimeoutMs)) return true
                if (isShiftAlreadyTaken(service, actionStartedAtMs)) return false
            }
        }
        for (id in SlotSelectionPolicy.coordinateFallbackIds(detected != null)) {
            val coordinate = point(id) ?: continue
            if (!coordinate.enabled || !safeClickRatio(service, coordinate)) continue
            if (waitForDetailEventDriven(service, actionStartedAtMs, fullTimeoutMs)) return true
            if (isShiftAlreadyTaken(service, actionStartedAtMs)) return false
        }
        return isDetail(service)
    }

    private suspend fun waitForDetailEventDriven(
        service: AutoRegisterAccessibilityService,
        actionStartedAtMs: Long,
        timeoutMs: Long = settings.waitAfterOpenSlotMs.coerceAtLeast(350L)
    ): Boolean {
        val started = controls.activeTimeMs()
        while (stopToken.isActive && controls.activeTimeMs() - started < timeoutMs) {
            waitWhilePaused()
            if (!canAct(service, allowNonSchedule = true)) return false
            if (isShiftAlreadyTaken(service, actionStartedAtMs)) return false
            if (isDetail(service)) return true
            waitInterruptibly(DETAIL_EVENT_POLL_CEILING_MS)
        }
        return isDetail(service)
    }

    private suspend fun findRegisterButton(
        service: AutoRegisterAccessibilityService,
        actionStartedAtMs: Long
    ): AccessibilityNodeInfo? {
        waitWhilePaused()
        transition(AutomationState.FINDING_REGISTER_BUTTON, "Đang tìm nút đăng ký", WatchPhase.REGISTERING)
        findConfirmOrRegisterNode(service.currentRoot(), service)?.let { return it }
        if (isShiftAlreadyTaken(service, actionStartedAtMs)) return null

        val quickWaitStart = SystemClock.elapsedRealtime()
        while (stopToken.isActive && SystemClock.elapsedRealtime() - quickWaitStart < CONFIRM_SHEET_WATCH_MS) {
            if (isShiftAlreadyTaken(service, actionStartedAtMs)) return null
            findConfirmOrRegisterNode(service.currentRoot(), service)?.let { return it }
            waitInterruptibly(DETAIL_EVENT_POLL_CEILING_MS)
        }

        val start = point("load_start")
        val end = point("load_end")
        if (start?.enabled == true && end?.enabled == true && canAct(service, allowNonSchedule = true)) {
            if (isShiftAlreadyTaken(service, actionStartedAtMs)) return null
            val (width, height) = service.displaySize()
            GestureController(service) { canAct(service, allowNonSchedule = true) }.swipe(
                CoordinateConverter.toReal(start.xRatio, width).toFloat(),
                CoordinateConverter.toReal(start.yRatio, height).toFloat(),
                CoordinateConverter.toReal(end.xRatio, width).toFloat(),
                CoordinateConverter.toReal(end.yRatio, height).toFloat(),
                settings.loadSwipeDurationMs
            )
            val started = SystemClock.elapsedRealtime()
            while (stopToken.isActive && SystemClock.elapsedRealtime() - started < 450L) {
                if (isShiftAlreadyTaken(service, actionStartedAtMs)) return null
                findConfirmOrRegisterNode(service.currentRoot(), service)?.let { return it }
                waitInterruptibly(DETAIL_EVENT_POLL_CEILING_MS)
            }
        }
        return findConfirmOrRegisterNode(service.currentRoot(), service)
    }

    private fun isBookingConfirmSheet(root: AccessibilityNodeInfo?, service: AutoRegisterAccessibilityService): Boolean {
        if (root == null || service.currentPackage() != settings.targetPackage) return false
        if (isDetail(service)) return true
        if (isScheduleScreen(root)) return false
        val text = finder.visibleNodes(root).filterNot { it.isPassword }.joinToString(" ") { finder.nodeText(it) }
        if (CancelShiftCoordinator.CANCEL_ACTION_LABELS.any { text.contains(it, ignoreCase = true) }) return false
        return SlotRangePolicy.singleRange(text) != null &&
            finder.findExactTextAction(root, CONFIRM_REGISTER_FALLBACK_LABELS) != null
    }

    private fun findConfirmOrRegisterNode(
        root: AccessibilityNodeInfo?,
        service: AutoRegisterAccessibilityService
    ): AccessibilityNodeInfo? {
        finder.findRegisterAction(root, settings.registerButtonTexts)?.let { return it }
        if (!isBookingConfirmSheet(root, service)) return null
        val text = finder.visibleNodes(root).joinToString(" ") { finder.nodeText(it) }
        if (CancelShiftCoordinator.CANCEL_ACTION_LABELS.any { text.contains(it, ignoreCase = true) }) {
            return null
        }
        return finder.findExactTextAction(root, CONFIRM_REGISTER_FALLBACK_LABELS)
    }

    private suspend fun markRegistrationSubmitted() {
        currentAttemptBudget?.markSubmitted()
        pendingShift?.let { pendingRegistrations.mark(settings.effectiveTargetPackage, it) }
    }

    private data class GrabPress(
        val buttonSeenAtMs: Long,
        val verifiedAtMs: Long,
        val startedAtMs: Long,
        val acceptedAtMs: Long,
        val direct: Boolean
    )

    private suspend fun tryGrabRegistration(
        service: AutoRegisterAccessibilityService,
        openedAtMs: Long,
        shift: ShiftInfo
    ): GrabPress? {
        var buttonSeenAtMs: Long? = null
        var verifiedAtMs = 0L
        var dispatchStartedAtMs = 0L
        var directAction = false
        var previousBounds: Rect? = null
        var previousWindowId: Int? = null
        val searchStartedAtMs = SystemClock.elapsedRealtime()
        val gesture = GestureController(service) {
            stopToken.isActive && !controls.isPaused && deviceReady() &&
                currentAttemptBudget?.remainingWorkMs()?.let { it > 0L } == true
        }
        for (attempt in 0..2) {
            val clicked = gesture.clickPrepared(
                onDispatch = { direct ->
                    directAction = direct
                    dispatchStartedAtMs = SystemClock.elapsedRealtime()
                },
                touchAllowed = {
                    val activeRoot = service.currentRoot()
                    activeRoot?.windowId == previousWindowId && activeRoot?.packageName?.toString() == GrabZoneFilterPolicy.PACKAGE &&
                        RegistrationEventPolicy.latestResult(service.recentEventTexts(settings.targetPackage, openedAtMs), settings) ==
                        RegistrationResult.UNKNOWN
                }
            ) {
                val root = service.currentRoot() ?: return@clickPrepared null
                if (root.packageName?.toString() != GrabZoneFilterPolicy.PACKAGE) return@clickPrepared null
                val parents = mutableMapOf<AccessibilityNodeInfo, AccessibilityNodeInfo>()
                val nodes = finder.visibleNodesWithParents(root, parents)
                val label = nodes.singleOrNull { node ->
                    node.isEnabled && listOfNotNull(node.text, node.contentDescription).any {
                        RegistrationTextPolicy.isRegisterAction(it.toString(), settings.registerButtonTexts)
                    }
                } ?: return@clickPrepared null
                if (buttonSeenAtMs == null) buttonSeenAtMs = SystemClock.elapsedRealtime()
                if (!grabRegistrationReady(nodes)) return@clickPrepared null
                val (width, height) = service.displaySize()
                val bounds = clampBoundsToScreen(Rect().also(label::getBoundsInScreen), width, height)
                    ?: return@clickPrepared null
                // Grab wraps the text of this CTA several levels below its actionable control.
                val button = finder.clickable(label, parents, maxNodes = 9)?.takeIf {
                    val buttonBounds = Rect().also(it::getBoundsInScreen)
                    it.windowId == root.windowId && it.isVisibleToUser && buttonBounds.contains(bounds) &&
                        buttonBounds.height() <= bounds.height() * 4
                }
                // Coordinate taps need two observations in the same window. A native click can
                // address the validated button directly even while its position is still moving.
                val allowTouch = previousWindowId == root.windowId && previousBounds?.let { earlier ->
                    Rect(earlier).apply { inset(width() / 4, height() / 4) }.contains(bounds.centerX(), bounds.centerY())
                } == true
                previousBounds = bounds
                previousWindowId = root.windowId
                if (button == null && !allowTouch) return@clickPrepared null
                val activeRoot = service.currentRoot() ?: return@clickPrepared null
                if (activeRoot.windowId != root.windowId || activeRoot.packageName?.toString() != GrabZoneFilterPolicy.PACKAGE) {
                    return@clickPrepared null
                }
                val recentResult = RegistrationEventPolicy.latestResult(service.recentEventTexts(settings.targetPackage, openedAtMs), settings)
                if (recentResult != RegistrationResult.UNKNOWN || !clickLimiter.tryAcquire()) return@clickPrepared null
                verifiedAtMs = SystemClock.elapsedRealtime()
                GestureController.PreparedTap(bounds.exactCenterX(), bounds.exactCenterY(), button, allowTouch)
            }
            if (clicked) {
                val acceptedAtMs = SystemClock.elapsedRealtime()
                markRegistrationSubmitted()
                transition(AutomationState.REGISTERING, "Đang đăng ký ${shift.startTime}–${shift.endTime}", WatchPhase.REGISTERING)
                return GrabPress(checkNotNull(buttonSeenAtMs), verifiedAtMs, dispatchStartedAtMs, acceptedAtMs, directAction)
            }
            val retryUntil = (buttonSeenAtMs ?: searchStartedAtMs) + GRAB_BUTTON_TRANSITION_WINDOW_MS
            if (attempt == 2 || SystemClock.elapsedRealtime() >= retryUntil || isShiftAlreadyTaken(service, openedAtMs)) break
            waitInterruptibly(DETAIL_EVENT_POLL_CEILING_MS, checkAttemptStall = false)
        }
        return null
    }

    private suspend fun submitRegistrationFallback(
        service: AutoRegisterAccessibilityService,
        shift: ShiftInfo,
        openedAtMs: Long
    ): Long? {
        val registerNode = findRegisterButton(service, openedAtMs)
        if (isShiftAlreadyTaken(service, openedAtMs)) return null
        if (registerNode == null && (!isDetail(service) || point("register")?.enabled != true)) return null
        val detailRoot = service.currentRoot()
        val detailLabels = finder.visibleNodes(detailRoot).filterNot { it.isPassword }.map(finder::nodeText)
        val detailText = detailLabels.joinToString("\n")
        val guardResult = WrongShiftGuardPolicy.evaluatePreConfirm(
            settings = settings,
            expectedShift = shift,
            detailScreenText = detailText,
            selectedDateLabels = finder.selectedDateLabels(detailRoot),
            activeTargetDate = activeTargetDay?.date,
            expectedZoneLabel = activeZoneLabel,
            detailLabels = detailLabels,
            knownZoneLabels = selectedZones.map { it.label },
            observedCardZone = currentObservedCardZone.takeIf { detailText.contains("MapLibre") }
        )
        if (guardResult is PreConfirmCheckResult.Mismatch) {
            logs.add("Chặn xác nhận lệch ca: ${guardResult.reason}")
            return null
        }
        currentAttemptBudget?.progress("validated-detail")
        transition(AutomationState.REGISTERING, "Đang đăng ký ${shift.startTime}–${shift.endTime}", WatchPhase.REGISTERING)
        return clickRegisterButtonWithRetry(service, openedAtMs)
    }

    private fun grabRegistrationReady(nodes: List<AccessibilityNodeInfo>): Boolean {
        val shift = pendingShift ?: return false
        val labels = nodes.filterNot { it.isPassword }.map(finder::nodeText)
        val detailHeading = "${GrabZoneFilterPolicy.PACKAGE}:id/gds_appbar_heading_regular"
        if (nodes.none { it.viewIdResourceName == detailHeading }) return registrationBlocked("Trang chi tiết Grab chưa ổn định")
        if (labels.any(RegistrationTextPolicy::blocksRegistrationAction) ||
            labels.any { label -> settings.prohibitedTexts.any { it.isNotBlank() && label.contains(it, ignoreCase = true) } }
        ) return registrationBlocked("Nhãn trạng thái không cho đăng ký")
        val detailText = labels.joinToString("\n")
        val currentResult = resultDetector.detectText(detailText, settings)
        if (currentResult != RegistrationResult.UNKNOWN) return registrationBlocked("Đã có phản hồi $currentResult")
        val check = WrongShiftGuardPolicy.evaluatePreConfirm(
            settings = settings,
            expectedShift = shift,
            detailScreenText = detailText,
            selectedDateLabels = emptyList(),
            activeTargetDate = activeTargetDay?.date,
            expectedZoneLabel = activeZoneLabel,
            detailLabels = labels,
            knownZoneLabels = selectedZones.map { it.label },
            observedCardZone = currentObservedCardZone.takeIf { detailText.contains("MapLibre") }
        )
        if (check is PreConfirmCheckResult.Mismatch) return registrationBlocked(check.reason)
        if (check is PreConfirmCheckResult.Allowed) {
            verifiedRegistrationIdentity = BookingIdentityEvidence(
                check.date, check.startTime to check.endTime,
                WrongShiftGuardPolicy.actualZone(labels, selectedZones.map { it.label }) ?: currentObservedCardZone
            )
        }
        return true
    }

    /**
     * Clicks confirm/register decisively (0 ms artificial delay) and retries up to 2 extra times
     * with `node.refresh()` if the first tap was swallowed by bottom-sheet enter animation.
     */
    private suspend fun clickRegisterButtonWithRetry(
        service: AutoRegisterAccessibilityService,
        actionStartedAtMs: Long
    ): Long? {
        val isGrab = settings.targetPackage == GrabZoneFilterPolicy.PACKAGE
        val canSubmit = {
            (!isGrab || RegistrationEventPolicy.latestResult(
                service.recentEventTexts(settings.targetPackage, actionStartedAtMs), settings
            ) == RegistrationResult.UNKNOWN) && canRegister(service)
        }
        var dispatchedAtMs: Long? = null
        for (attempt in 0..MAX_CONFIRM_TAP_RETRIES) {
            waitWhilePaused()
            if (!canSubmit()) return dispatchedAtMs
            val currentNode = findConfirmOrRegisterNode(service.currentRoot(), service)
            val clicked = if (currentNode != null) {
                verifyAndClickNodeFast(
                    service = service,
                    node = currentNode,
                    allowNonSchedule = true,
                    jitterPx = 0f
                ) { canSubmit() }
            } else {
                val fallback = point("register")
                fallback?.enabled == true && canSubmit() && safeClickRatio(service, fallback)
            }
            if (clicked) {
                if (dispatchedAtMs == null) dispatchedAtMs = SystemClock.elapsedRealtime()
                markRegistrationSubmitted()
                // Grab may leave the button visible during the transition to its progress dialog.
                // Once Android accepted the click, wait for the result or an explicit retryable error.
                if (isGrab) return dispatchedAtMs
            } else if (attempt == 0) {
                return null
            }

            if (attempt == MAX_CONFIRM_TAP_RETRIES) break
            // Brief event-driven check: if result arrived, loading started, or confirm button disappeared, stop retrying.
            val checkDeadline = SystemClock.elapsedRealtime() + CONFIRM_SWALLOW_CHECK_MS
            while (stopToken.isActive && SystemClock.elapsedRealtime() < checkDeadline) {
                if (!canAct(service, allowNonSchedule = true)) return dispatchedAtMs
                val root = service.currentRoot()
                if (finder.hasLoading(root, settings.loadingTexts)) return dispatchedAtMs
                if (isShiftAlreadyTaken(service, actionStartedAtMs)) return dispatchedAtMs
                val immediateResult = resultDetector.detectRecent(
                    root,
                    settings,
                    service.recentEventTexts(settings.targetPackage, actionStartedAtMs)
                )
                if (immediateResult != RegistrationResult.UNKNOWN) return dispatchedAtMs
                if (findConfirmOrRegisterNode(root, service) == null) return dispatchedAtMs
                waitInterruptibly(DETAIL_EVENT_POLL_CEILING_MS)
            }
            if (!canRegister(service)) return dispatchedAtMs
        }
        return dispatchedAtMs
    }

    private suspend fun awaitRegistrationResult(
        service: AutoRegisterAccessibilityService,
        registrationEventStartedAt: Long
    ): RegistrationResult {
        transition(AutomationState.CHECKING_RESULT, "Đang kiểm tra kết quả", WatchPhase.REGISTERING)
        val networkRetry = RetryPolicy(settings.maxRetry)
        val started = controls.activeTimeMs()
        var currentAttemptStartedAt = registrationEventStartedAt
        while (stopToken.isActive && controls.activeTimeMs() - started < settings.registrationTimeoutMs) {
            waitWhilePaused()
            if (!deviceReady()) return RegistrationResult.UNKNOWN
            // Reading a result does not require a gesture. Grab can recreate the active root
            // while dismissing its progress dialog, before its acknowledgement is published.
            val root = service.currentRoot()?.takeIf { it.packageName?.toString() == settings.targetPackage }
            if (finder.containsAny(root, settings.prohibitedTexts)) return RegistrationResult.UNKNOWN
            val transientEventTexts = service.recentEventTexts(
                settings.targetPackage,
                currentAttemptStartedAt
            )
            when (val result = resultDetector.detectRecent(root, settings, transientEventTexts)) {
                RegistrationResult.NETWORK_ERROR -> {
                    currentAttemptBudget?.markResponseKnown()
                    pendingShift?.let { pendingRegistrations.resolve(settings.effectiveTargetPackage, it) }
                    if (!networkRetry.canRetry()) return result
                    service.clearRecentEventTexts(settings.targetPackage)
                    dismissBlockingDialog(service)
                    waitInterruptibly(REGISTRATION_NETWORK_RETRY_MS)
                    waitWhilePaused()
                    if (!canAct(service, allowNonSchedule = true)) return RegistrationResult.UNKNOWN
                    val recoveredResult = resultDetector.detectRecent(
                        service.currentRoot(),
                        settings,
                        service.recentEventTexts(settings.targetPackage, currentAttemptStartedAt)
                    )
                    if (recoveredResult == RegistrationResult.SUCCESS ||
                        recoveredResult == RegistrationResult.FULL
                    ) return recoveredResult
                    if (!canRegister(service)) return result
                    val retryStartedAt = SystemClock.elapsedRealtime()
                    if (!retryRegisterButton(service)) {
                        val finalResult = resultDetector.detectRecent(
                            service.currentRoot(),
                            settings,
                            service.recentEventTexts(settings.targetPackage, currentAttemptStartedAt)
                        )
                        return if (finalResult == RegistrationResult.UNKNOWN) result else finalResult
                    }
                    currentAttemptBudget?.markSubmitted()
                    pendingShift?.let { pendingRegistrations.mark(settings.effectiveTargetPackage, it) }
                    networkRetry.recordRetry()
                    bookingSession.publish(AgentRole.VALIDATOR_FALLBACK, BookingPhase.BOOKING, "Thử lại sau lỗi mạng") {
                        it.copy(networkRetries = it.networkRetries + 1, bookingAttempts = it.bookingAttempts + 1)
                    }
                    currentAttemptStartedAt = retryStartedAt
                }
                RegistrationResult.UNKNOWN -> waitInterruptibly(DETAIL_EVENT_POLL_CEILING_MS, checkAttemptStall = false)
                else -> {
                    currentAttemptBudget?.markResponseKnown()
                    pendingShift?.let { pendingRegistrations.resolve(settings.effectiveTargetPackage, it) }
                    return result
                }
            }
        }
        return RegistrationResult.UNKNOWN
    }

    private suspend fun retryRegisterButton(
        service: AutoRegisterAccessibilityService
    ): Boolean {
        waitWhilePaused()
        if (!canRegister(service)) return false
        val node = findConfirmOrRegisterNode(service.currentRoot(), service)
        if (node != null && verifyAndClickNodeFast(service, node, allowNonSchedule = true, jitterPx = 0f) { canRegister(service) }) {
            return true
        }
        val fallback = point("register")
        return fallback?.enabled == true && canRegister(service) && safeClickRatio(service, fallback)
    }

    private fun registrationBlocked(reason: String): Boolean {
        if (lastRegistrationGateReason != reason) {
            lastRegistrationGateReason = reason
            bookingSession.publish(AgentRole.VALIDATOR_FALLBACK, BookingPhase.BOOKING, "Chặn bấm đăng ký: $reason")
        }
        return false
    }

    private fun canRegister(service: AutoRegisterAccessibilityService, snapshot: AccessibilityNodeInfo? = service.currentRoot()): Boolean {
        val root = snapshot ?: return registrationBlocked("Chưa có cây giao diện")
        if (!canAct(service, allowNonSchedule = true)) return registrationBlocked("Cổng thao tác đóng hoặc hết thời gian ca")
        if (!isBookingConfirmSheet(root, service)) return registrationBlocked("Chưa đúng trang xác nhận")
        val expected = pendingShift ?: return registrationBlocked("Chưa có ca đang xử lý")
        val expectedZone = activeZoneLabel
        if (expectedZone != null && !navigator.hasZoneContext(root, expectedZone) &&
            !com.autoregistershift.automation.agents.NavigationLabelPolicy.exact(currentObservedCardZone, expectedZone))
            return registrationBlocked("Chưa có bằng chứng khu vực")
        val labels = finder.visibleNodes(root).filterNot { it.isPassword }.map { finder.nodeText(it) }
        val check = WrongShiftGuardPolicy.evaluatePreConfirm(
            settings = settings, expectedShift = expected, detailScreenText = labels.joinToString("\n"),
            selectedDateLabels = finder.selectedDateLabels(root), activeTargetDate = activeTargetDay?.date,
            expectedZoneLabel = expectedZone, detailLabels = labels, knownZoneLabels = selectedZones.map { it.label },
            observedCardZone = currentObservedCardZone.takeIf { labels.any { label -> label.contains("MapLibre") } }
        )
        if (check is PreConfirmCheckResult.Mismatch) return registrationBlocked(check.reason)
        val result = resultDetector.detect(root, settings)
        if (result != RegistrationResult.UNKNOWN) return registrationBlocked("Đã có phản hồi $result")
        if (labels.any(RegistrationTextPolicy::blocksRegistrationAction)) return registrationBlocked("Nhãn trạng thái không cho đăng ký")
        lastRegistrationGateReason = null
        return true
    }

    private fun isShiftAlreadyTaken(
        service: AutoRegisterAccessibilityService,
        sinceMs: Long
    ): Boolean {
        val root = service.currentRoot()
        val eventTexts = service.recentEventTexts(settings.targetPackage, sinceMs)
        if (RegistrationEventPolicy.latestResult(eventTexts, settings) == RegistrationResult.FULL) {
            return true
        }
        if (!isScheduleScreen(root) && resultDetector.detect(root, settings) == RegistrationResult.FULL) {
            return true
        }
        return false
    }

    private suspend fun handleFullShiftAndExit(
        service: AutoRegisterAccessibilityService,
        shift: ShiftInfo
    ) {
        currentAttemptBudget?.markResponseKnown()
        quarantinedSubmissions -= shift.identifier
        pendingRegistrations.resolve(settings.effectiveTargetPackage, shift)
        fullCount++
        stolenTracker.markStolen(shift.identifier)
        transition(
            AutomationState.CHECKING_RESULT,
            "Ca đã có người nhận • quay lại ngay",
            WatchPhase.REGISTERING
        )
        returnToList(service)
        settleAfterReturningToSchedule(service)
    }

    /**
     * Dismisses an alert modal immediately after a shift is stolen/full:
     * prefers close-only controls (`Đóng`, `Đã hiểu`, `Got it`, `Dismiss`, `Close`),
     * and clicks `OK` ONLY when `RegistrationResult.FULL` is visibly confirmed on screen.
     */
    private suspend fun dismissFullOrBlockingModal(service: AutoRegisterAccessibilityService): Boolean {
        if (dismissBlockingDialog(service)) return true
        val root = service.currentRoot() ?: return false
        if (resultDetector.detect(root, settings) != RegistrationResult.FULL) return false
        val okNode = finder.findExactTextAction(root, listOf("OK", "Ok")) ?: return false
        return verifyAndClickNodeFast(service, okNode, allowNonSchedule = true, jitterPx = 0f) {
            canAct(service, allowNonSchedule = true)
        }
    }

    private suspend fun returnToList(service: AutoRegisterAccessibilityService): Boolean {
        val wasExiting = exitingAttempt
        exitingAttempt = true
        try {
            val allowedMs = minOf(1_000L, currentAttemptBudget?.remainingTotalMs() ?: 1_000L)
            if (allowedMs <= 0L) return isScheduleScreen(service.currentRoot())
            return withTimeoutOrNull(allowedMs) {
                transition(AutomationState.RETURNING_TO_LIST, "Đang thoát nhanh về danh sách", WatchPhase.NAVIGATING)
                var backCount = 0
                var lastBackAt = 0L
                while (stopToken.isActive && !controls.isPaused && deviceReady()) {
                    val root = service.currentRoot()
                    // Closing a modal replaces the root; a missing root is not proof of leaving.
                    if (root == null || root.packageName == null) { delay(20L); continue }
                    if (root.packageName.toString() != settings.targetPackage || finder.containsAny(root,settings.prohibitedTexts)) return@withTimeoutOrNull false
                    if (navigator.isZoneSchedule(root, null)) {
                        if (!isScheduleScreen(root)) { zoneNeedsNavigation = true; probeCurrentZone = true }
                        return@withTimeoutOrNull true
                    }
                    if (dismissFullOrBlockingModal(service)) { delay(60L); continue }
                    if (backCount < 2 && SystemClock.elapsedRealtime()-lastBackAt >= 600L) {
                        if (GestureController(service) { canAct(service, allowNonSchedule = true) }.back()) {
                            backCount++;lastBackAt=SystemClock.elapsedRealtime()
                        }
                    }
                    delay(20L)
                }
                false
            } ?: isScheduleScreen(service.currentRoot())
        } finally { exitingAttempt = wasExiting }
    }

    private suspend fun safeClickNode(
        service: AutoRegisterAccessibilityService,
        node: AccessibilityNodeInfo,
        skipDebounce: Boolean = false,
        extraAllowed: () -> Boolean = { true }
    ): Boolean = verifyAndClickNodeFast(
        service = service,
        node = node,
        allowNonSchedule = true,
        jitterPx = if (skipDebounce) 0f else TAP_JITTER_PX,
        extraAllowed = extraAllowed
    )

    private suspend fun safeClickRatio(
        service: AutoRegisterAccessibilityService,
        point: CoordinatePoint
    ): Boolean {
        waitWhilePaused()
        if (!canAct(service, allowNonSchedule = true) || !clickLimiter.tryAcquire()) return false
        if (!stopToken.isActive || controls.isPaused) return false
        if (point.id == "register" && !canRegister(service)) return false
        if (point.id in setOf("first_slot", "slot_fallback") && !canAct(service)) return false
        return service.clickRatio(point.xRatio, point.yRatio, settings.targetPackage) {
            canAct(service, allowNonSchedule = true) &&
                (point.id != "register" || canRegister(service)) &&
                (point.id !in setOf("first_slot", "slot_fallback") || canAct(service))
        }
    }

    private suspend fun safeClickScreenPoint(
        service: AutoRegisterAccessibilityService,
        x: Float,
        y: Float,
        jitterPx: Float = TAP_JITTER_PX,
        extraAllowed: () -> Boolean = { true }
    ): Boolean {
        waitWhilePaused()
        if (!canAct(service, allowNonSchedule = true) || !clickLimiter.tryAcquire()) return false
        if (!stopToken.isActive || controls.isPaused) return false
        val tapX = if (jitterPx > 0f && behaviorJitterEnabled) {
            x + AntiDetectionPolicy.tapOffsetPx(jitterPx, Random.nextDouble())
        } else x
        val tapY = if (jitterPx > 0f && behaviorJitterEnabled) {
            y + AntiDetectionPolicy.tapOffsetPx(jitterPx, Random.nextDouble())
        } else y
        if (!canAct(service, allowNonSchedule = true)) return false
        return GestureController(service) { canAct(service, allowNonSchedule = true) && extraAllowed() }
            .click(tapX, tapY, GestureController.DEFAULT_TAP_DURATION_MS)
    }

    private fun isDetail(service: AutoRegisterAccessibilityService): Boolean {
        val root = service.currentRoot()
        if (root?.packageName?.toString() != settings.targetPackage) return false
        val nodes = finder.visibleNodes(root)
        val resourceIds = nodes.mapNotNull { it.viewIdResourceName }
        if (com.autoregistershift.automation.agents.GrabZoneFilterPolicy.isHomeEvidence(
                settings.targetPackage,
                resourceIds
            )
        ) {
            return false
        }
        return ScreenKindPolicy.isDetail(
            hasDetailMarker = finder.containsAny(nodes, settings.detailScreenTexts),
            hasRegisterButton = finder.findRegisterAction(nodes, settings.registerButtonTexts) != null
        )
    }

    private fun isScheduleScreen(root: AccessibilityNodeInfo?): Boolean =
        navigator.isZoneSchedule(root, activeZoneLabel)

    private fun isScheduleLoadErrorHost(root: AccessibilityNodeInfo?): Boolean =
        isScheduleScreen(root) || navigator.isScheduleLoadErrorHost(
            root = root,
            label = activeZoneLabel,
            hasActiveZoneSession = !zoneNeedsNavigation
        )

    private fun evaluateScheduleHealth(
        root: AccessibilityNodeInfo?,
        onVerifiedSchedule: Boolean,
        hasVisibleSlots: Boolean
    ): ScheduleHealthEvaluation {
        val emptyAssessment = LoadErrorAssessment(
            isLoadError = false,
            hasStrongErrorText = false,
            hasRetryButton = false,
            hasHealthyEmptyText = false,
            hasRateLimitNotice = false
        )
        if (root == null) return ScheduleHealthEvaluation(WatchScheduleHealth.OFF_SCHEDULE, emptyAssessment)
        val loading = finder.hasLoading(root, settings.loadingTexts)
        val onErrorHost = onVerifiedSchedule || isScheduleLoadErrorHost(root)
        if (loading && onErrorHost) {
            return ScheduleHealthEvaluation(WatchScheduleHealth.LOADING, emptyAssessment)
        }
        val visibleTexts = finder.visibleNodes(root)
            .filterNot { it.isPassword }
            .map { finder.nodeText(it) }
            .filter(String::isNotBlank)
        val clickableLabels = finder.clickableActionLabels(root)
        val assessment = LoadErrorPolicy.assess(
            visibleTexts = visibleTexts,
            clickableActionLabels = clickableLabels,
            configuredErrorMarkers = settings.networkErrorTexts,
            configuredNoSlotMarkers = settings.noSlotTexts,
            configuredRateLimitMarkers = settings.refreshRateLimitTexts,
            hasVisibleSlots = hasVisibleSlots,
            loading = false,
            isProhibited = false
        )
        val health = when {
            assessment.hasRateLimitNotice && onErrorHost -> WatchScheduleHealth.RATE_LIMITED
            assessment.isLoadError && onErrorHost -> WatchScheduleHealth.LOAD_ERROR
            !onVerifiedSchedule && isLoadErrorActive() && onErrorHost -> WatchScheduleHealth.LOAD_ERROR
            !onVerifiedSchedule -> WatchScheduleHealth.OFF_SCHEDULE
            hasVisibleSlots -> WatchScheduleHealth.HEALTHY_WITH_SLOTS
            else -> WatchScheduleHealth.HEALTHY_EMPTY
        }
        return ScheduleHealthEvaluation(health, assessment)
    }

    private suspend fun scanScheduleShifts(
        root: AccessibilityNodeInfo?,
        height: Int,
        contentSequence: Long
    ): ShiftScanResult {
        val started = SystemClock.elapsedRealtime()
        val observedDates = finder.selectedDateLabels(root).mapNotNull { label ->
            com.autoregistershift.util.ShiftDateParser.parseSelectedDate(label)
                ?: TargetDayHelper.parseTabDate(label)
        }.distinct()
        observedActiveDate = observedDates.singleOrNull()
        val verifiedDate = observedActiveDate ?: confirmedActiveDate()
        // Only the Grab detail screen may confirm a provisional date from its calendar.
        val dateToInspect = verifiedDate ?: activeTargetDay?.date.takeIf {
            settings.targetPackage == GrabZoneFilterPolicy.PACKAGE
        }
        val observed = finder.detectShifts(root, height, defaultDate = dateToInspect)
        val qualifiedObserved = observed.map { it.copy(shift = pollingAgent.qualify(it.shift, activeZone)) }
        stolenTracker.retainVisible(qualifiedObserved.mapTo(HashSet()) { it.shift.identifier })
        for (observedShift in qualifiedObserved) {
            val observed = observedShift.shift
            if (observed.identifier in quarantinedSubmissions &&
                observed.content.contains("đã đăng ký", ignoreCase = true) &&
                !activeZoneLabel.isNullOrBlank()) {
                val date = runCatching { LocalDate.parse(observed.date) }.getOrNull()
                val cardDate = com.autoregistershift.util.ShiftDateParser.parse(observed.content)
                if (date != null && (verifiedDate == date || cardDate == date)) {
                    bookingSuccessLog.recordSuccess(date, observed.startTime, observed.endTime,
                        activeZoneLabel!!, targetPackage = settings.effectiveTargetPackage)
                    pendingRegistrations.resolve(settings.effectiveTargetPackage, observed)
                    quarantinedSubmissions -= observed.identifier
                    history.record(observed.identifier, ShiftAttemptStatus.SUCCESS)
                    logs.add("Đã xác minh ca chờ • ${observed.canonicalRangeId}", LogLevel.SUCCESS)
                }
            }
        }
        val matches = qualifiedObserved.filter {
            pollingAgent.matches(it.shift, activeZone, completedTargets, activeTargetDay?.date)
        }
        val rejected = qualifiedObserved.filter { it !in matches }.joinToString("; ") { item ->
            val date = runCatching { LocalDate.parse(item.shift.date) }.getOrNull()
            val reason = when {
                date != null && !settings.matchesDayOfWeek(date.dayOfWeek.value) -> "ngày chưa chọn"
                date != null && !settings.matchesShiftForDate(date, item.shift.canonicalRangeId) -> "khung giờ chưa chọn"
                activeTargetDay != null && date != activeTargetDay?.date -> "khác ngày đang canh"
                else -> "không khớp điều kiện khu vực/trạng thái hoặc đã nhận"
            }
            "${item.shift.date} ${item.shift.canonicalRangeId}: $reason"
        }
        if (rejected.isNotEmpty() && rejected != lastRejectedSlots) {
            logs.add("Bỏ qua ca • $rejected")
        }
        lastRejectedSlots = rejected
        val selected = matches.firstOrNull {
            !stolenTracker.isStolenOnScreen(it.shift.identifier) &&
                !isInLocalRetryCooldown(it.shift.identifier) &&
                it.shift.identifier !in quarantinedSubmissions &&
                !history.shouldSkip(it.shift.identifier, settings.shiftCooldownMs)
        }
        val observedIds = qualifiedObserved.map { it.shift.identifier }
        if (contentSequence != lastCountedSequence || observedIds != lastObservedShiftIds) {
            lastCountedSequence = contentSequence
            lastObservedShiftIds = observedIds
            if (observed.isNotEmpty()) {
                scannedCount += observed.size
            }
            bookingSession.publish(
                AgentRole.POLLING_SNIPER,
                BookingPhase.POLLING,
                "${activeZoneLabel ?: "Lịch ca"}: ${matches.size}/${observed.size} ca khớp",
                activeZoneLabel
            ) {
                it.copy(
                    candidatesObserved = it.candidatesObserved + observed.size,
                    matchingCandidates = it.matchingCandidates + matches.size,
                    lastPollDurationMs = SystemClock.elapsedRealtime() - started
                )
            }
        }
        return ShiftScanResult(observed = qualifiedObserved, selected = selected)
    }

    private suspend fun resolveEligibleBookingCandidate(
        root: AccessibilityNodeInfo?,
        scan: ShiftScanResult,
        hasTimeRange: Boolean,
        fallbackEnabled: Boolean
    ): BookingCandidate? {
        val selection = SlotSelectionPolicy.choose(
            hasDetectedSlot = scan.selected != null,
            hasTimeRangeSignal = hasTimeRange && scan.observed.isEmpty(),
            fallbackEnabled = fallbackEnabled
        )
        return when (selection) {
            SlotSelection.ACCESSIBILITY_NODE -> {
                val detected = scan.selected ?: return null
                if (stolenTracker.isStolenOnScreen(detected.shift.identifier) ||
                    isInLocalRetryCooldown(detected.shift.identifier) ||
                    detected.shift.identifier in quarantinedSubmissions ||
                    history.shouldSkip(detected.shift.identifier, settings.shiftCooldownMs)
                ) null else BookingCandidate(detected = detected, shift = detected.shift)
            }
            SlotSelection.SEMANTIC_COORDINATE_FALLBACK -> {
                val qualified = finder.fallbackShiftInfo(root, confirmedActiveDate())
                    ?.takeIf { pollingAgent.matches(it, activeZone, completedTargets, activeTargetDay?.date) }
                    ?.let { pollingAgent.qualify(it, activeZone) }
                    ?: return null
                if (stolenTracker.isStolenOnScreen(qualified.identifier) ||
                    isInLocalRetryCooldown(qualified.identifier) ||
                    qualified.identifier in quarantinedSubmissions ||
                    history.shouldSkip(qualified.identifier, settings.shiftCooldownMs)
                ) null else BookingCandidate(detected = null, shift = qualified)
            }
            SlotSelection.WAIT_FOR_NEXT_REFRESH -> null
        }
    }

    private suspend fun refreshDayPlan(advanceFromCurrent: Boolean): DayPlanResult {
        val today = LocalDate.now()
        if (today != lastPrunedDate) {
            bookingSuccessLog.pruneExpired(today)
            lastPrunedDate = today
        }
        if (settings.selectedDaysOfWeek.isEmpty()) {
            activeTargetDay = null
            dayNeedsSelection = false
            dayTabConfirmed = true
            daySelectRetries = 0
            return DayPlanResult(targetDay = null, allCompleted = false)
        }
        val upcoming = DaySelectionPolicy.upcomingTargets(settings.selectedDaysOfWeek, today)
        val completionZones = activeZoneLabel?.let { setOf(it) } ?: selectedZones.map { it.label }.toSet()
        val bookedByDate = upcoming.associate { day ->
            day.date to bookingSuccessLog.getBookedRangeIdsForDate(day.date, settings.effectiveTargetPackage, completionZones)
        }
        if (DaySelectionPolicy.allDesiredDaysComplete(
                settings = settings,
                bookedRangesByDate = bookedByDate,
                today = today
            )
        ) {
            activeTargetDay = null
            dayNeedsSelection = false
            return DayPlanResult(targetDay = null, allCompleted = true)
        }
        val pending = DaySelectionPolicy.pendingTargets(
            settings = settings,
            bookedRangesByDate = bookedByDate,
            today = today
        )
        val previousDate = activeTargetDay?.date
        val chosen = if (advanceFromCurrent) {
            DaySelectionPolicy.nextTargetAfter(previousDate, pending)
        } else {
            pending.firstOrNull { it.date == previousDate } ?: pending.firstOrNull()
        }
        activeTargetDay = chosen
        dayNeedsSelection = chosen != null && chosen.date != previousDate
        if (dayNeedsSelection) {
            dayTabConfirmed = false
            daySelectRetries = 0
        }
        return DayPlanResult(targetDay = chosen, allCompleted = false)
    }

    private fun confirmedActiveDate(): LocalDate? =
        if (dayTabConfirmed) activeTargetDay?.date ?: observedActiveDate else null

    private fun markLocalRetryCooldown(identifier: String) {
        if (identifier.isNotBlank()) {
            localRetryCooldowns[identifier] = SystemClock.elapsedRealtime() + LOCAL_RETRY_COOLDOWN_MS
        }
    }

    private fun isInLocalRetryCooldown(identifier: String): Boolean {
        val until = localRetryCooldowns[identifier] ?: return false
        if (SystemClock.elapsedRealtime() >= until) {
            localRetryCooldowns.remove(identifier)
            return false
        }
        return true
    }

    private fun resetObservedShiftCache() {
        lastCountedSequence = -1L
        lastObservedShiftIds = emptyList()
    }

    private fun isLoadErrorActive(): Boolean = synchronized(watchLock) { watchTracker.isLoadErrorActive }

    private fun isDismissAction(node: AccessibilityNodeInfo): Boolean =
        node.isEnabled && listOfNotNull(node.text, node.contentDescription)
            .filter { it.isNotBlank() }
            .let { labels -> labels.isNotEmpty() && labels.all { DialogActionPolicy.isDismissAction(it.toString()) } }

    private suspend fun dismissBlockingDialog(service: AutoRegisterAccessibilityService): Boolean =
        dismissRateLimitDialog(service, closeOnly = true)

    private suspend fun clickUiBackButton(service: AutoRegisterAccessibilityService): Boolean {
        if (!canAct(service, allowNonSchedule = true)) return false
        val root = service.currentRoot() ?: return false
        val backLabels = listOf("Quay lại", "Trở về", "Navigate up", "Back", "Đóng")
        val node = finder.findByTexts(root, backLabels) ?: return false
        return verifyAndClickNodeFast(service, node, allowNonSchedule = true, jitterPx = 0f) {
            canAct(service, allowNonSchedule = true)
        }
    }

    private suspend fun dismissRateLimitDialog(
        service: AutoRegisterAccessibilityService,
        closeOnly: Boolean = false
    ): Boolean {
        if (!canAct(service, allowNonSchedule = true)) return false
        val root = service.currentRoot() ?: return false
        val buttonNode = finder.visibleNodes(root).firstOrNull { node ->
            isDismissAction(node) && (!closeOnly || listOfNotNull(node.text, node.contentDescription)
                .filter { it.isNotBlank() }.all { DialogActionPolicy.isCloseOnlyAction(it.toString()) })
        } ?: return false
        return verifyAndClickNodeFast(service, buttonNode, allowNonSchedule = true, jitterPx = 0f) {
            canAct(service, allowNonSchedule = true)
        }
    }

    private fun createServiceAccess(service: AutoRegisterAccessibilityService) =
        object : AutoRegisterAccessibilityServiceAccess {
            override fun currentPackage(): String? = service.currentPackage()
            override fun currentRoot(): AccessibilityNodeInfo? = service.currentRoot()
            override fun displaySize(): Pair<Int, Int> = service.displaySize()
            override suspend fun clickNodeOrCenter(node: AccessibilityNodeInfo, fallbackBounds: Rect): Boolean {
                if (verifyAndClickNodeFast(service, node, allowNonSchedule = true, jitterPx = 0f)) return true
                val (w, h) = service.displaySize()
                val clamped = clampBoundsToScreen(fallbackBounds, w, h) ?: return false
                return safeClickScreenPoint(service, clamped.exactCenterX(), clamped.exactCenterY(), jitterPx = 0f)
            }
            override suspend fun clickNodeOrBounds(node: AccessibilityNodeInfo): Boolean =
                verifyAndClickNodeFast(service, node, allowNonSchedule = true, jitterPx = 0f)
            override suspend fun pressBack(): Boolean =
                GestureController(service) { canAct(service, allowNonSchedule = true) }.back()
        }

    private fun canAct(
        service: AutoRegisterAccessibilityService,
        allowNonSchedule: Boolean = false
    ): Boolean {
        if (!stopToken.isActive || controls.isPaused || !deviceReady()) return false
        val budget = currentAttemptBudget
        if (budget != null && (if (exitingAttempt) budget.remainingTotalMs() <= 0L else budget.remainingWorkMs() <= 0L)) return false
        val root = service.currentRoot()
        if (!AutomationSafetyGate.canInteract(
                currentPackage = root?.packageName?.toString(),
                targetPackage = settings.targetPackage,
                deviceReady = deviceReady(),
                prohibitedStepDetected = finder.containsAny(root, settings.prohibitedTexts)
            )
        ) return false
        return allowNonSchedule || isScheduleScreen(root)
    }

    private suspend fun waitWhilePaused() {
        currentCoroutineContext().ensureActive()
        controls.awaitRunning()
        if (!stopToken.isActive) throw CancellationException("Run stopped")
    }

    private fun maximumRunReached(): Boolean = ContinuousRunPolicy.maximumRunReached(
        continuousMode = continuousMode,
        elapsedMs = SystemClock.elapsedRealtime() - startedAt,
        maximumMinutes = settings.maxRunMinutes
    )

    private fun deviceReady(): Boolean {
        val power = context.getSystemService(PowerManager::class.java)
        val keyguard = context.getSystemService(KeyguardManager::class.java)
        return power?.isInteractive == true && keyguard?.isKeyguardLocked == false
    }

    private fun point(id: String): CoordinatePoint? = settings.coordinates.firstOrNull { it.id == id }

    private suspend fun settleAfterReturningToSchedule(service: AutoRegisterAccessibilityService) {
        resetObservedShiftCache()
        val deadline = SystemClock.elapsedRealtime() + VISIBLE_SLOTS_SETTLE_MS
        while (stopToken.isActive && !controls.isPaused && SystemClock.elapsedRealtime() < deadline) {
            val root = service.currentRoot()
            if (service.currentPackage() == settings.targetPackage && root != null &&
                isScheduleScreen(root) && !finder.hasLoading(root, settings.loadingTexts)
            ) {
                return
            }
            waitInterruptibly(20L)
        }
    }

    private suspend fun failAndStop(message: String) {
        logs.add(message, LogLevel.ERROR)
        synchronized(watchLock) { watchTracker.resetAll() }
        transition(AutomationState.ERROR, message, WatchPhase.ERROR)
        stopToken.stop()
    }

    private fun transition(state: AutomationState, message: String, phase: WatchPhase? = null) {
        if (controls.isPaused && state !in setOf(AutomationState.STOPPED, AutomationState.ERROR)) {
            publish()
            return
        }
        stateMachine.force(state)
        publish(message, phase)
    }

    private fun publish(message: String? = null, phase: WatchPhase? = null) {
        val resolvedMessage = if (message != null) {
            currentMessage = message
            message
        } else {
            currentMessage
        }
        if (phase != null) {
            watchPhase = phase
        }
        val paused = controls.isPaused && stopToken.isActive
        val effectivePhase = when {
            paused -> WatchPhase.PAUSED
            !stopToken.isActive && stateMachine.state == AutomationState.ERROR -> WatchPhase.ERROR
            !stopToken.isActive -> WatchPhase.STOPPED
            else -> watchPhase
        }
        val activeNow = controls.activeTimeMs()
        val wallNow = System.currentTimeMillis()
        val (loadError, retryCount, nextEpoch) = synchronized(watchLock) {
            Triple(
                watchTracker.isLoadErrorActive,
                watchTracker.errorRetryCount,
                watchTracker.nextRefreshEpochMs(
                    activeNowMs = activeNow,
                    wallNowMs = wallNow,
                    watchingAndUnpaused = effectivePhase == WatchPhase.WATCHING && !paused
                )
            )
        }
        val stopped = effectivePhase == WatchPhase.STOPPED
        onSnapshot(
            StateSnapshot(
                state = if (paused) AutomationState.PAUSED else stateMachine.state,
                enteredAtMs = stateMachine.enteredAtMs,
                message = if (paused && activeWrongShiftAlert == null) "Đã tạm dừng" else resolvedMessage,
                refreshCount = refreshCount,
                successCount = successCount,
                fullCount = fullCount,
                scannedCount = scannedCount,
                watchPhase = effectivePhase,
                isLoadErrorActive = if (stopped) false else loadError,
                nextRefreshAtEpochMs = if (rateLimitRefreshNotBeforeMs > 0L && effectivePhase == WatchPhase.WATCHING && !paused)
                    wallNow + (rateLimitRefreshNotBeforeMs - activeNow).coerceAtLeast(0L)
                else if (rapidRefreshEnabled && effectivePhase == WatchPhase.WATCHING && !paused)
                    wallNow + (maxOf(nextRapidRefreshAtMs, rateLimitRefreshNotBeforeMs) - activeNow).coerceAtLeast(0L) else nextEpoch,
                errorRetryCount = if (stopped) 0 else retryCount,
                activeZoneLabel = if (stopped) null else activeZoneLabel,
                selectedZoneCount = if (stopped) 0 else selectedZones.size,
                activeDayLabel = if (stopped) null else activeTargetDay?.let(DaySelectionPolicy::formatActiveDayLabel),
                activeDayDateIso = if (stopped) null else (activeTargetDay?.date ?: confirmedActiveDate())?.toString(),
                scheduledStartEpochMs = if (effectivePhase == WatchPhase.SCHEDULED_WAIT) scheduledStartTargetMs else null,
                wrongShiftAlert = if (stopped) null else activeWrongShiftAlert
            )
        )
    }

    private fun notifySuccess() {
        if (settings.soundOnSuccess) {
            ToneGenerator(AudioManager.STREAM_NOTIFICATION, 90).apply {
                startTone(ToneGenerator.TONE_PROP_ACK, 500)
                Handler(Looper.getMainLooper()).postDelayed({ release() }, 550)
            }
        }
        if (settings.vibrateOnSuccess) {
            val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                context.getSystemService(VibratorManager::class.java).defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                context.getSystemService(Vibrator::class.java)
            }
            vibrator.vibrate(VibrationEffect.createOneShot(500, VibrationEffect.DEFAULT_AMPLITUDE))
        }
    }

    private fun formatDuration(durationMs: Long): String {
        val totalSeconds = (durationMs / 1_000L).coerceAtLeast(0L)
        val minutes = totalSeconds / 60L
        val seconds = totalSeconds % 60L
        return String.format(Locale.ROOT, "%02d:%02d", minutes, seconds)
    }

    private fun formatClockTime(epochMs: Long): String = Instant.ofEpochMilli(epochMs)
        .atZone(ZoneId.systemDefault())
        .format(DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT))

    private data class DayPlanResult(
        val targetDay: UpcomingDay?,
        val allCompleted: Boolean
    )

    private data class BookingCandidate(
        val detected: DetectedShift?,
        val shift: ShiftInfo
    )

    private data class ShiftScanResult(
        val observed: List<DetectedShift>,
        val selected: DetectedShift?
    ) {
        companion object {
            val EMPTY = ShiftScanResult(emptyList(), null)
        }
    }

    private data class ScheduleHealthEvaluation(
        val health: WatchScheduleHealth,
        val assessment: LoadErrorAssessment
    )

    companion object {
        private const val REGISTRATION_NETWORK_RETRY_MS = 250L
        private const val TAP_JITTER_PX = 9f
        private const val MAX_RETURN_ATTEMPTS = 4
        private const val RETURN_CONFIRM_TIMEOUT_MS = 8_000L
        private const val VISIBLE_SLOTS_SETTLE_MS = 300L
        private const val DETAIL_EVENT_POLL_CEILING_MS = 45L
        private const val GRAB_BUTTON_TRANSITION_WINDOW_MS = 250L
        private const val CONFIRM_SHEET_WATCH_MS = 180L
        private const val CONFIRM_SWALLOW_CHECK_MS = 80L
        private const val MAX_CONFIRM_TAP_RETRIES = 2
        private const val MAX_DAY_SELECT_RETRIES = 3
        private const val LOCAL_RETRY_COOLDOWN_MS = 2_000L
        private val CONFIRM_REGISTER_FALLBACK_LABELS = listOf("Đăng ký ca", "Xác nhận", "Confirm")
    }
}
