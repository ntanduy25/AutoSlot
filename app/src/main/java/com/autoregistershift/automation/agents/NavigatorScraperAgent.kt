package com.autoregistershift.automation.agents

import android.app.KeyguardManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.os.PowerManager
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.autoregistershift.automation.GestureController
import com.autoregistershift.automation.LoadErrorPolicy
import com.autoregistershift.automation.NodeFinder
import com.autoregistershift.automation.WatchPhase
import com.autoregistershift.model.AppSettings
import com.autoregistershift.service.AutoRegisterAccessibilityService
import com.autoregistershift.util.ShiftDateParser
import com.autoregistershift.util.TargetDayHelper
import com.autoregistershift.util.TimeRegex
import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

class NavigationSuspendedException(message: String) : Exception(message)

/**
 * Owns navigation and read-only zone discovery. It never submits a registration.
 * All actions share the service gesture gate with the booking and validation agents.
 */
class NavigatorScraperAgent(
    context: Context,
    private val targetPackage: String,
    private val settings: AppSettings,
    private val actionAllowed: () -> Boolean,
    private val onStatus: (String) -> Unit = {},
    private val awaitReady: suspend () -> Unit = {},
    private val elapsedMs: () -> Long = SystemClock::elapsedRealtime,
    private val onPhase: (WatchPhase, String) -> Unit = { _, _ -> }
) {
    private val context = context.applicationContext
    private val finder = NodeFinder()
    private var readOnlyFilterEntry = false
    var currentZoneLabel: String? = null
        private set

    /** Recognized informational notice only; no generic OK, top-up, payment or verification action. */
    suspend fun dismissKnownBalanceNotice(): Boolean {
        requireRunning()
        if (!deviceReady()) return false
        val root = serviceOrNull()?.currentRoot() ?: return false
        val nodes = finder.visibleNodes(root)
        if (!GrabBalanceNoticePolicy.matches(targetPackage, root.packageName?.toString(), labels(nodes)) ||
            finder.containsAny(root, settings.prohibitedTexts)) return false
        val actions = nodes.filter { GrabBalanceNoticePolicy.isDismissAction(it.text?.toString()) ||
            GrabBalanceNoticePolicy.isDismissAction(it.contentDescription?.toString()) }
            .mapNotNull(finder::clickable).distinct().filter { it.isEnabled && it.isVisibleToUser }
        val action = actions.singleOrNull() ?: return false
        requireTarget()
        val fresh = service().currentRoot() ?: return false
        if (!GrabBalanceNoticePolicy.matches(targetPackage, fresh.packageName?.toString(), labels(finder.visibleNodes(fresh)))) return false
        if (!gestures().clickNode(action)) return false
        onStatus("Đã đóng thông báo số dư không đủ; tiếp tục vào lịch nhận cuốc")
        checkedDelay(80L, requirePackage = false)
        return true
    }

    /** Called only by the explicit Start/Synchronize flow. */
    suspend fun launchTarget(): Boolean {
        require(targetPackage.isNotBlank()) { "Chưa cấu hình ứng dụng đích." }
        requireRunning()
        if (!deviceReady()) throw NavigationSuspendedException("Thiết bị đang tắt màn hình hoặc bị khóa.")
        if (serviceOrNull()?.currentPackage() == targetPackage) return true
        onPhase(WatchPhase.LAUNCHING, "Đang mở ứng dụng mục tiêu")
        val intent = context.packageManager.getLaunchIntentForPackage(targetPackage)
            ?: return fail("Không tìm thấy ứng dụng $targetPackage trên thiết bị.")
        val launchIntent = Intent(intent).addFlags(
            Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED
        )
        try {
            withContext(Dispatchers.Main.immediate) {
                requireRunning()
                val serviceContext = serviceOrNull()
                if (serviceContext != null) {
                    try {
                        serviceContext.startActivity(launchIntent)
                    } catch (_: SecurityException) {
                        context.startActivity(launchIntent)
                    }
                } else {
                    context.startActivity(launchIntent)
                }
            }
        } catch (_: ActivityNotFoundException) {
            return fail("Ứng dụng đích không có màn hình có thể mở.")
        } catch (_: SecurityException) {
            return fail("Android từ chối mở ứng dụng đích.")
        }
        val deadline = elapsedMs() + SCREEN_TIMEOUT_MS
        while (elapsedMs() < deadline) {
            requireRunning()
            if (serviceOrNull()?.currentPackage() == targetPackage) return true
            checkedDelay(40L, requirePackage = false)
        }
        return fail("Ứng dụng đích chưa xuất hiện sau ${SCREEN_TIMEOUT_MS / 1_000} giây.")
    }

    /** Returns a complete snapshot, or fails without returning a partial catalogue. */
    suspend fun discoverZones(): List<String> {
        currentZoneLabel = null
        readOnlyFilterEntry = false
        verifiedContexts.invalidate(targetPackage)
        ensureZoneList()
        rewindZoneList()
        val progress = ZoneScanProgress(MAX_PAGES)
        while (true) {
            val screen = settledZoneList()
            ensureAllRowsRecognized(screen)
            progress.addPage(screen.fingerprint, screen.rows.map { it.label })
            onStatus("Đang đọc khu vực giờ vàng: trang ${progress.pageCount}.")
            if (!scroll(screen, AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)) {
                confirmUnchangedEnd(screen)
                return progress.completed(endConfirmed = true).also {
                    onStatus("Đã đọc đầy đủ ${it.size} khu vực giờ vàng.")
                }
            }
            awaitChangedZoneList(screen.fingerprint)
        }
    }

    /** Reuse a known current zone; inspect the filter once only when the current Grab schedule has no proof. */
    suspend fun resumeCurrentZone(selectedLabels: List<String>): String? {
        requireRunning()
        val root = service().currentRoot() ?: return null
        if (root.packageName?.toString() != targetPackage) return null
        selectedLabels.firstOrNull { isZoneSchedule(root, it) }?.let {
            currentZoneLabel = it
            onStatus("Tiếp tục tại khu vực $it đang mở.")
            return it
        }
        val nodes = finder.visibleNodes(root)
        if (targetPackage != GrabZoneFilterPolicy.PACKAGE || !isGrabSchedule(nodes, labels(nodes)) ||
            finder.hasLoading(root, settings.loadingTexts)) return null
        val existing = verifiedContexts.current(targetPackage, root.windowId)
        if (existing != null) return null // A different known zone needs the explicit openZone path.
        readOnlyFilterEntry = false
        ensureZoneList()
        if (selectedLabels.size == 1) {
            val requested = selectedLabels.single()
            if (applyGrabZoneFilter(requested)) return requested
            return null
        }
        rewindZoneList()
        val rows = readGrabFilterRows()
        val selected = rows.filter { it.second }.map { it.first }.distinctBy(NavigationLabelPolicy::normalize).singleOrNull()
        if (selected != null && selectedLabels.any { NavigationLabelPolicy.exact(it, selected) } && GrabZoneFilterPolicy.verifySingleton(rows, selected)) {
            leaveVerifiedGrabFilter(rows, selected)
            return selectedLabels.firstOrNull { NavigationLabelPolicy.exact(it, selected) }
        }
        // We already hold a complete filter snapshot. Apply the requested zone here rather than
        // backing out, reopening the same filter and scanning its original selection again.
        selectedLabels.firstOrNull()?.let { requested ->
            if (applyGrabZoneFilter(requested, rows)) return requested
            return null
        }
        check(gestures().back()) { "Không thể trở lại lịch sau khi kiểm tra bộ lọc." }
        check(awaitScreen { isGrabSchedule(it.nodes, it.labels) } != null) { "Chưa quay lại lịch nhận cuốc." }
        return null
    }

    private suspend fun readGrabFilterRows(): List<Pair<String, Boolean>> {
        val progress = ZoneScanProgress(MAX_PAGES)
        val rows = mutableListOf<Pair<String, Boolean>>()
        while (true) {
            val screen = settledZoneList()
            check(screen.grabFilter) { "Đã rời bộ lọc khu vực Grab." }
            ensureAllRowsRecognized(screen)
            progress.addPage(screen.pageFingerprint, screen.rows.map { it.label })
            rows += screen.rows.map { it.label to checkNotNull(it.checked) }
            if (!scroll(screen, AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)) {
                confirmUnchangedEnd(screen)
                progress.completed(true)
                return rows
            }
            awaitChangedZoneList(screen.fingerprint)
        }
    }

    private suspend fun leaveVerifiedGrabFilter(rows: List<Pair<String, Boolean>>, label: String): Boolean {
        check(readOnlyFilterEntry && GrabZoneFilterPolicy.verifySingleton(rows, label)) {
            "Chưa chứng minh bộ lọc đang áp dụng trên lịch."
        }
        check(gestures().back()) { "Không thể trở lại lịch sau khi xác minh khu vực." }
        val returned = awaitScreen { isGrabSchedule(it.nodes, it.labels) }
            ?: error("Chưa quay lại lịch nhận cuốc sau khi xác minh khu vực.")
        verifiedContexts.confirm(targetPackage, returned.root.windowId, rows, label,
            selectionVerified = true, returnedToSchedule = true)
        currentZoneLabel = label
        readOnlyFilterEntry = false
        onStatus("Giữ khu vực $label đang chọn trên lịch.")
        return true
    }
    suspend fun openZone(label: String): Boolean {
        require(ZoneExtractionPolicy.plausibleZoneLabel(label)) { "Tên khu vực không hợp lệ." }
        requireRunning()
        if (isZoneSchedule(service().currentRoot(), label)) {
            currentZoneLabel = label
            return true
        }
        currentZoneLabel = null
        readOnlyFilterEntry = false
        verifiedContexts.invalidate(targetPackage)
        onPhase(WatchPhase.NAVIGATING, "Đang vào lịch nhận cuốc")
        ensureZoneList()
        val visible = settledZoneList()
        onPhase(WatchPhase.SELECTING_ZONE, "Đang chọn khu vực $label")
        if (visible.grabFilter) {
            return applyGrabZoneFilter(label)
        }
        val visibleMatch = visible.rows.singleOrNull { NavigationLabelPolicy.exact(it.label, label) }
        if (visibleMatch != null) return openVisibleZone(visibleMatch, label)
        rewindZoneList()
        val progress = ZoneScanProgress(MAX_PAGES)
        while (true) {
            val screen = settledZoneList()
            val matches = screen.rows.filter { NavigationLabelPolicy.exact(it.label, label) }
            check(matches.size <= 1) { "Có nhiều nút trùng tên khu vực '$label'; không thể chọn chắc chắn." }
            val match = matches.singleOrNull()
            if (match != null) {
                return openVisibleZone(match, label)
            }
            progress.addPage(screen.fingerprint, screen.rows.map { it.label })
            if (!scroll(screen, AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)) {
                confirmUnchangedEnd(screen)
                return fail("Khu vực '$label' không còn trong danh sách. Hãy đồng bộ lại khu vực.")
            }
            awaitChangedZoneList(screen.fingerprint)
        }
    }

    private suspend fun openVisibleZone(row: ZoneRow, label: String): Boolean {
        onStatus("Đang mở lịch khu vực ${row.label}.")
        check(gestures().clickNode(row.node)) { "Không thể bấm khu vực '${row.label}'." }
        check(awaitScreen { isZoneSchedule(it.root, label) } != null) {
            "Chưa xác nhận được lịch của khu vực '$label'; dừng để tránh đăng ký sai khu vực."
        }
        currentZoneLabel = row.label
        return true
    }

    /**
     * Enters the schedule screen without touching zone filter checkboxes.
     * Used when the user leaves `selectedZoneIds` empty ("keep currently active zone").
     */
    suspend fun ensureScheduleWithoutZoneChange(): Boolean {
        requireRunning()
        if (isZoneSchedule(service().currentRoot(), null)) return true
        var navSteps = 0
        var errorRetries = 0
        while (navSteps < MAX_NAVIGATION_STEPS) {
            val screen = settledScreen()
            if (isZoneSchedule(screen.root, null)) return true
            val onGrabHome = GrabZoneFilterPolicy.isHomeEvidence(
                targetPackage,
                screen.nodes.mapNotNull { it.viewIdResourceName }
            )
            val isDetailScreen = !onGrabHome && (screen.labels.any { label ->
                settings.detailScreenTexts.any { NavigationLabelPolicy.exact(label, it) }
            } || finder.findRegisterAction(screen.root, settings.registerButtonTexts) != null)
            if (screen.isZoneList) {
                if (targetPackage != GrabZoneFilterPolicy.PACKAGE && screen.rows.isNotEmpty()) {
                    val firstZone = screen.rows.first()
                    onPhase(WatchPhase.SELECTING_ZONE, "Đang mở khu vực mặc định ${firstZone.label}")
                    check(gestures().clickNode(firstZone.node)) { "Không thể mở khu vực '${firstZone.label}'." }
                    awaitScreen { it.fingerprint != screen.fingerprint }
                    navSteps++
                    continue
                }
                if (gestures().back()) {
                    awaitScreen { it.fingerprint != screen.fingerprint }
                    navSteps++
                    continue
                }
            }
            val grabFallbackSchedule = if (targetPackage == GrabZoneFilterPolicy.PACKAGE) {
                GrabZoneFilterPolicy.SCHEDULE_FALLBACK_LABELS.firstOrNull { exactTarget(screen, it) != null }
            } else null
            val destination = when {
                isGrabMyJobsTab(screen) -> GrabZoneFilterPolicy.SEARCH_TAB
                targetPackage == GrabZoneFilterPolicy.PACKAGE && exactTarget(screen, GrabZoneFilterPolicy.HOME_SCHEDULE) != null ->
                    GrabZoneFilterPolicy.HOME_SCHEDULE
                isDetailScreen -> NavigationLabelPolicy.BACK
                exactTarget(screen, NavigationLabelPolicy.SCHEDULE) != null -> NavigationLabelPolicy.SCHEDULE
                grabFallbackSchedule != null -> grabFallbackSchedule
                targetPackage != GrabZoneFilterPolicy.PACKAGE && exactTarget(screen, NavigationLabelPolicy.PEAK_HOURS) != null ->
                    NavigationLabelPolicy.PEAK_HOURS
                else -> null
            }
            if (destination == null) {
                val assessment = LoadErrorPolicy.assess(
                    visibleTexts = screen.labels,
                    clickableActionLabels = finder.clickableActionLabels(screen.root),
                    configuredErrorMarkers = settings.networkErrorTexts,
                    configuredNoSlotMarkers = settings.noSlotTexts,
                    configuredRateLimitMarkers = settings.refreshRateLimitTexts,
                    hasVisibleSlots = false,
                    loading = screen.loading,
                    isProhibited = false
                )
                if (assessment.hasRateLimitNotice) {
                    onStatus("Grab đang giới hạn tần suất tải • tạm chờ rồi thử lại")
                    throw NavigationSuspendedException("Grab đang giới hạn tần suất tải.")
                }
                val grabJobBoardError = targetPackage == GrabZoneFilterPolicy.PACKAGE &&
                    screen.nodes.any { it.viewIdResourceName == GrabZoneFilterPolicy.GENERAL_ERROR_ROOT_ID }
                val retryNode = if ((assessment.isLoadError || grabJobBoardError) && errorRetries < MAX_NAV_ERROR_RETRIES) {
                    finder.findRetryAction(screen.root, allowGenericRefresh = assessment.hasStrongErrorText)
                } else null
                if (retryNode != null && gestures().clickNode(retryNode)) {
                    errorRetries++
                    val retryMessage = "Lỗi tải khi mở lịch • Đang thử lại (#$errorRetries)"
                    onPhase(WatchPhase.ERROR_RETRYING, retryMessage)
                    onStatus(retryMessage)
                    checkedDelay(1_200L)
                    continue
                }
                return fail("Không nhận diện được đường vào Lịch nhận cuốc. Mở ứng dụng tại trang chính rồi thử lại.")
            }
            onPhase(WatchPhase.NAVIGATING, "Đang vào $destination")
            val target = exactTarget(screen, destination)
                ?: if (destination == GrabZoneFilterPolicy.SEARCH_TAB) findGrabTabTarget(screen.root, destination) else null
            val clicked = if (target != null) gestures().clickNode(target)
                else if (isDetailScreen && destination == NavigationLabelPolicy.BACK) gestures().back()
                else false
            if (!clicked) return fail("Không thể thực hiện bước điều hướng '$destination'.")
            awaitScreen { it.fingerprint != screen.fingerprint }
            navSteps++
        }
        return isZoneSchedule(serviceOrNull()?.currentRoot(), null)
    }

    /** Switches the schedule weekday tab to [targetDate] if visible and not already active. */
    suspend fun selectDay(targetDate: LocalDate, today: LocalDate = LocalDate.now()): Boolean {
        requireRunning()
        val initialRoot = service().currentRoot() ?: return false
        if (isDateSelectedOnRoot(initialRoot, targetDate, today)) return true
        val (_, screenHeight) = service().displaySize()
        val tab = finder.findDayTab(initialRoot, screenHeight, targetDate, today) ?: return false
        val dayLabel = "${TargetDayHelper.shortWeekdayLabel(targetDate)} • ${TargetDayHelper.formatDayMonth(targetDate)}"
        onPhase(WatchPhase.SELECTING_DAY, "Đang chọn ngày $dayLabel")
        onStatus("Chuyển lịch sang $dayLabel")
        val seqBefore = service().contentChangeSequence(targetPackage)
        val clicked = gestures().clickNode(tab) || run {
            val bounds = Rect().also(tab::getBoundsInScreen)
            !bounds.isEmpty && gestures().click(bounds.exactCenterX(), bounds.exactCenterY())
        }
        if (!clicked) return false
        val deadline = elapsedMs() + DAY_SWITCH_TIMEOUT_MS
        while (elapsedMs() < deadline) {
            requireTarget()
            val root = service().currentRoot()
            val loading = finder.hasLoading(root, settings.loadingTexts)
            val seqChanged = service().contentChangeSequence(targetPackage) > seqBefore
            if (!loading && root != null) {
                if (isDateSelectedOnRoot(root, targetDate, today)) {
                    checkedDelay(35L)
                    return true
                }
                if (seqChanged && !hasConflictingSelectedDate(root, targetDate, today)) {
                    checkedDelay(35L)
                    val settled = service().currentRoot()
                    if (settled != null && !hasConflictingSelectedDate(settled, targetDate, today)) {
                        return isDateSelectedOnRoot(settled, targetDate, today) ||
                            selectedCalendarDates(settled, today).isEmpty()
                    }
                }
            }
            checkedDelay(30L)
        }
        return serviceOrNull()?.currentRoot()?.let { isDateSelectedOnRoot(it, targetDate, today) } == true
    }

    private fun selectedCalendarDates(root: AccessibilityNodeInfo, today: LocalDate): List<LocalDate> =
        finder.selectedDateLabels(root).mapNotNull { label ->
            ShiftDateParser.parseSelectedDate(label, today)
                ?: if (TimeRegex.findAll(label).isEmpty()) TargetDayHelper.parseTabDate(label, today) else null
        }.distinct()

    private fun hasConflictingSelectedDate(root: AccessibilityNodeInfo, targetDate: LocalDate, today: LocalDate): Boolean =
        selectedCalendarDates(root, today).any { it != targetDate }

    private fun isDateSelectedOnRoot(root: AccessibilityNodeInfo, targetDate: LocalDate, today: LocalDate): Boolean =
        selectedCalendarDates(root, today).singleOrNull() == targetDate

    /** Simulator markers or the verified, applied Grab filter identify the current schedule. */
    fun isZoneSchedule(root: AccessibilityNodeInfo?, label: String?): Boolean {
        if (root?.packageName?.toString() != targetPackage) {
            return false
        }
        val nodes = finder.visibleNodes(root)
        val labels = labels(nodes)
        invalidateOnFilterOrHome(nodes)
        if (finder.hasLoading(root, settings.loadingTexts)) return false
        if (label.isNullOrBlank()) {
            val hasDetail = labels.any { value ->
                settings.detailScreenTexts.any { NavigationLabelPolicy.exact(value, it) }
            } || finder.findRegisterAction(root, settings.registerButtonTexts) != null
            if (hasDetail || NavigationLabelPolicy.isZoneList(labels)) return false
            return isGrabSchedule(nodes, labels) || NavigationLabelPolicy.hasZoneScreenMarker(labels)
        }
        if (NavigationLabelPolicy.isZoneSchedule(labels, label, settings.detailScreenTexts, settings.registerButtonTexts)) return true
        return verifiedContextMatches(root, label) && isGrabSchedule(nodes, labels)
    }

    /**
     * Returns true when [root] is still hosting the active zone's schedule screen (including a
     * Grab full-screen load-error state where `jobs_rv` is temporarily absent), while rejecting
     * Home, zone lists/filters, and shift detail screens.
     */
    fun isScheduleLoadErrorHost(
        root: AccessibilityNodeInfo?,
        label: String?,
        hasActiveZoneSession: Boolean
    ): Boolean {
        if (root?.packageName?.toString() != targetPackage) return false
        val nodes = finder.visibleNodes(root)
        val labels = labels(nodes)
        invalidateOnFilterOrHome(nodes)
        val resourceIds = nodes.mapNotNull { it.viewIdResourceName }
        val hasDetail = labels.any { value ->
            settings.detailScreenTexts.any { NavigationLabelPolicy.exact(value, it) }
        } || finder.findRegisterAction(root, settings.registerButtonTexts) != null
        if (hasDetail || NavigationLabelPolicy.isZoneList(labels)) return false
        if (resourceIds.any {
                GrabZoneFilterPolicy.isResource(targetPackage, it, GrabZoneFilterPolicy.LIST) ||
                    GrabZoneFilterPolicy.isResource(targetPackage, it, "fl_home_root")
            }
        ) return false
        if (label.isNullOrBlank()) {
            return isZoneSchedule(root, null) || (
                hasActiveZoneSession && (
                    NavigationLabelPolicy.hasZoneScreenMarker(labels) ||
                        GrabZoneFilterPolicy.isErrorHostEvidence(targetPackage, resourceIds, labels, hasDetail = false)
                    )
                )
        }
        if (NavigationLabelPolicy.isZoneSchedule(labels, label, settings.detailScreenTexts, settings.registerButtonTexts)) {
            return true
        }
        if (verifiedContextMatches(root, label) && isGrabSchedule(nodes, labels)) return true
        return hasActiveZoneSession && (
            NavigationLabelPolicy.hasZoneContext(labels, label) ||
                (verifiedContextMatches(root, label) &&
                    GrabZoneFilterPolicy.isErrorHostEvidence(targetPackage, resourceIds, labels, hasDetail = false))
            )
    }

    fun hasZoneContext(root: AccessibilityNodeInfo?, label: String?): Boolean {
        if (root?.packageName?.toString() != targetPackage) {
            return false
        }
        val nodes = finder.visibleNodes(root)
        val labels = labels(nodes)
        invalidateOnFilterOrHome(nodes)
        if (label.isNullOrBlank()) {
            val detail = labels.any { value -> settings.detailScreenTexts.any { NavigationLabelPolicy.exact(value, it) } } ||
                finder.findRegisterAction(root, settings.registerButtonTexts) != null
            return !NavigationLabelPolicy.isZoneList(labels) &&
                (isGrabSchedule(nodes, labels) || NavigationLabelPolicy.hasZoneScreenMarker(labels) || detail)
        }
        if (NavigationLabelPolicy.hasZoneContext(labels, label)) return true
        if (!verifiedContextMatches(root, label) || targetPackage != GrabZoneFilterPolicy.PACKAGE) return false
        val contradictoryZone = labels.any { value ->
            NavigationLabelPolicy.normalize(value).startsWith(NavigationLabelPolicy.normalize(NavigationLabelPolicy.ZONE_SCREEN_PREFIX)) &&
                !NavigationLabelPolicy.exact(value, "${NavigationLabelPolicy.ZONE_SCREEN_PREFIX} $label")
        }
        val detail = labels.any { value -> settings.detailScreenTexts.any { NavigationLabelPolicy.exact(value, it) } } ||
            finder.findRegisterAction(root, settings.registerButtonTexts) != null
        return !contradictoryZone && (isGrabSchedule(nodes, labels) || detail)
    }

    fun invalidateZoneContext() {
        currentZoneLabel = null
        verifiedContexts.invalidate(targetPackage)
    }

    private fun verifiedContextMatches(root: AccessibilityNodeInfo, label: String): Boolean =
        verifiedContexts.current(targetPackage, root.windowId)?.let { NavigationLabelPolicy.exact(it.label, label) } == true

    private fun invalidateGrabFilter() {
        verifiedContexts.invalidate(targetPackage)
        if (targetPackage == GrabZoneFilterPolicy.PACKAGE) currentZoneLabel = null
    }

    private fun invalidateOnFilterOrHome(nodes: List<AccessibilityNodeInfo>) {
        if (nodes.any { GrabZoneFilterPolicy.isResource(targetPackage, it.viewIdResourceName, GrabZoneFilterPolicy.LIST) ||
                GrabZoneFilterPolicy.isResource(targetPackage, it.viewIdResourceName, "fl_home_root") }) invalidateGrabFilter()
    }

    private fun isGrabSchedule(nodes: List<AccessibilityNodeInfo>, labels: List<String>): Boolean =
        GrabZoneFilterPolicy.isScheduleEvidence(targetPackage, nodes.mapNotNull { it.viewIdResourceName }, labels,
            hasDetail = labels.any { value -> settings.detailScreenTexts.any { NavigationLabelPolicy.exact(value, it) } ||
                settings.registerButtonTexts.any { NavigationLabelPolicy.exact(value, it) } })
    private suspend fun applyGrabZoneFilter(label: String, previouslyReadRows: List<Pair<String, Boolean>>? = null): Boolean {
        invalidateGrabFilter()
        if (previouslyReadRows != null) {
            if (readOnlyFilterEntry && GrabZoneFilterPolicy.verifySingleton(previouslyReadRows, label)) {
                return leaveVerifiedGrabFilter(previouslyReadRows, label)
            }
            if (GrabZoneFilterPolicy.verifySingleton(previouslyReadRows, label)) {
                return applyVerifiedGrabFilter(previouslyReadRows, label)
            }
        }
        rewindZoneList()
        var mutated = false
        val collectedRows = mutableListOf<Pair<String, Boolean>>()
        val progress = ZoneScanProgress(MAX_PAGES)
        while (true) {
            var screen = settledZoneList()
            check(screen.grabFilter) { "Đã rời bộ lọc khu vực Grab." }
            ensureAllRowsRecognized(screen)
            progress.addPage(screen.pageFingerprint, screen.rows.map { it.label })
            // Re-read every row after each checkbox mutation; RecyclerView nodes may be recycled.
            repeat(screen.rows.size + 1) {
                val mismatch = screen.rows.firstOrNull { row ->
                    row.checked != GrabZoneFilterPolicy.shouldBeChecked(row.label, label)
                }
                if (mismatch != null) {
                    val expected = GrabZoneFilterPolicy.shouldBeChecked(mismatch.label, label)
                    mutated = true
                    readOnlyFilterEntry = false
                    onStatus("${if (expected) "Chọn" else "Bỏ chọn"} khu vực ${mismatch.label}.")
                    check(gestures().clickNode(mismatch.node)) { "Không thay đổi được lựa chọn khu vực '${mismatch.label}'." }
                    screen = awaitScreen { updated -> updated.grabFilter && updated.rows.any {
                        NavigationLabelPolicy.exact(it.label, mismatch.label) && it.checked == expected
                    } } ?: error("Checkbox khu vực '${mismatch.label}' chưa xác nhận trạng thái mới.")
                }
            }
            check(screen.rows.all { it.checked == GrabZoneFilterPolicy.shouldBeChecked(it.label, label) }) {
                "Lựa chọn khu vực thay đổi trong khi xác minh."
            }
            collectedRows += screen.rows.map { it.label to checkNotNull(it.checked) }
            if (!scroll(screen, AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)) {
                if (progress.pageCount > 1) confirmUnchangedEnd(screen)
                break
            }
            awaitChangedZoneList(screen.fingerprint)
        }
        check(progress.completed(true).any { NavigationLabelPolicy.exact(it, label) }) {
            "Không tìm thấy khu vực '$label'; chưa áp dụng bộ lọc. Hãy đồng bộ lại."
        }
        if (!mutated && GrabZoneFilterPolicy.verifySingleton(collectedRows, label)) {
            return if (readOnlyFilterEntry) {
                leaveVerifiedGrabFilter(collectedRows, label)
            } else {
                applyVerifiedGrabFilter(collectedRows, label)
            }
        }
        if (progress.pageCount == 1 && GrabZoneFilterPolicy.verifySingleton(collectedRows, label)) {
            return applyVerifiedGrabFilter(collectedRows, label)
        }
        val verifiedRows = mutableListOf<Pair<String, Boolean>>()
        val verification = ZoneScanProgress(MAX_PAGES)
        while (true) {
            val screen = settledZoneList()
            check(screen.grabFilter) { "Đã rời bộ lọc khu vực trước khi xác minh." }
            ensureAllRowsRecognized(screen)
            verification.addPage(screen.pageFingerprint, screen.rows.map { it.label })
            verifiedRows += screen.rows.map { it.label to checkNotNull(it.checked) }
            if (!scroll(screen, AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)) {
                if (verification.pageCount > 1) confirmUnchangedEnd(screen)
                break
            }
            awaitChangedZoneList(screen.fingerprint)
        }
        verification.completed(true)
        check(GrabZoneFilterPolicy.verifySingleton(verifiedRows, label)) {
            "Bộ lọc chưa có duy nhất khu vực '$label'; không bấm Áp dụng."
        }
        return applyVerifiedGrabFilter(verifiedRows, label)
    }

    private suspend fun applyVerifiedGrabFilter(verifiedRows: List<Pair<String, Boolean>>, label: String): Boolean {
        check(GrabZoneFilterPolicy.verifySingleton(verifiedRows, label)) { "Chưa xác minh duy nhất khu vực cần áp dụng." }
        val applyScreen = settledZoneList()
        val button = applyScreen.nodes.singleOrNull {
            GrabZoneFilterPolicy.isResource(targetPackage, it.viewIdResourceName, GrabZoneFilterPolicy.APPLY) &&
                GrabZoneFilterPolicy.APPLY_LABELS.any { applyLabel ->
                    NavigationLabelPolicy.exact(it.text?.toString(), applyLabel)
                } && it.isEnabled && it.isClickable
        } ?: error("Nút Áp dụng bộ lọc không khả dụng; chưa xác nhận khu vực.")
        check(gestures().clickNode(button)) { "Không thể áp dụng bộ lọc khu vực." }
        val returned = awaitScreen { isGrabSchedule(it.nodes, it.labels) }
        check(returned != null) { "Đã bấm Áp dụng nhưng chưa quay lại lịch nhận cuốc." }
        verifiedContexts.confirm(targetPackage, checkNotNull(returned).root.windowId, verifiedRows, label,
            selectionVerified = true, returnedToSchedule = true)
        currentZoneLabel = label
        onStatus("Đã xác minh bộ lọc chỉ gồm khu vực $label.")
        return true
    }
    private suspend fun ensureZoneList() {
        var navSteps = 0
        var errorRetries = 0
        var scrolledQuickFilters = false
        while (navSteps < MAX_NAVIGATION_STEPS) {
            val screen = settledScreen()
            if (screen.isZoneList) return
            val onGrabHome = GrabZoneFilterPolicy.isHomeEvidence(
                targetPackage,
                screen.nodes.mapNotNull { it.viewIdResourceName }
            )
            val knownZoneOrDetail = !onGrabHome && (NavigationLabelPolicy.hasZoneScreenMarker(screen.labels) ||
                screen.labels.any { label -> settings.detailScreenTexts.any { NavigationLabelPolicy.exact(label, it) } })
            val grabFallbackPeak = if (targetPackage == GrabZoneFilterPolicy.PACKAGE) {
                GrabZoneFilterPolicy.PEAK_HOURS_FALLBACK_LABELS.firstOrNull { exactTarget(screen, it) != null }
            } else null
            val grabFallbackSchedule = if (targetPackage == GrabZoneFilterPolicy.PACKAGE) {
                GrabZoneFilterPolicy.SCHEDULE_FALLBACK_LABELS.firstOrNull { exactTarget(screen, it) != null }
            } else null
            val destination = when {
                isGrabMyJobsTab(screen) -> GrabZoneFilterPolicy.SEARCH_TAB
                exactTarget(screen, NavigationLabelPolicy.PEAK_HOURS) != null -> NavigationLabelPolicy.PEAK_HOURS
                targetPackage == GrabZoneFilterPolicy.PACKAGE && exactTarget(screen, GrabZoneFilterPolicy.HOME_SCHEDULE) != null -> GrabZoneFilterPolicy.HOME_SCHEDULE
                knownZoneOrDetail -> NavigationLabelPolicy.BACK
                exactTarget(screen, NavigationLabelPolicy.SCHEDULE) != null -> NavigationLabelPolicy.SCHEDULE
                grabFallbackPeak != null -> grabFallbackPeak
                grabFallbackSchedule != null -> grabFallbackSchedule
                else -> null
            }
            if (destination == null) {
                val assessment = LoadErrorPolicy.assess(
                    visibleTexts = screen.labels,
                    clickableActionLabels = finder.clickableActionLabels(screen.root),
                    configuredErrorMarkers = settings.networkErrorTexts,
                    configuredNoSlotMarkers = settings.noSlotTexts,
                    configuredRateLimitMarkers = settings.refreshRateLimitTexts,
                    hasVisibleSlots = false,
                    loading = screen.loading,
                    isProhibited = false
                )
                if (assessment.hasRateLimitNotice) {
                    onStatus("Grab đang giới hạn tần suất tải • tạm chờ rồi thử lại")
                    throw NavigationSuspendedException("Grab đang giới hạn tần suất tải.")
                }
                val grabJobBoardError = targetPackage == GrabZoneFilterPolicy.PACKAGE &&
                    screen.nodes.any { it.viewIdResourceName == GrabZoneFilterPolicy.GENERAL_ERROR_ROOT_ID }
                val retryNode = if ((assessment.isLoadError || grabJobBoardError) && errorRetries < MAX_NAV_ERROR_RETRIES) {
                    finder.findRetryAction(screen.root, allowGenericRefresh = assessment.hasStrongErrorText)
                } else null
                if (retryNode != null && gestures().clickNode(retryNode)) {
                    errorRetries++
                    val retryMessage = "Lỗi tải khi mở lịch • Đang thử lại (#$errorRetries)"
                    onPhase(WatchPhase.ERROR_RETRYING, retryMessage)
                    onStatus(retryMessage)
                    checkedDelay(1_200L)
                    continue
                }
                val quickFilterRv = if (!scrolledQuickFilters &&
                    targetPackage == GrabZoneFilterPolicy.PACKAGE &&
                    isGrabSchedule(screen.nodes, screen.labels)
                ) {
                    screen.nodes.firstOrNull {
                        GrabZoneFilterPolicy.isResource(targetPackage, it.viewIdResourceName, GrabZoneFilterPolicy.QUICK_FILTERS) &&
                            it.isEnabled &&
                            it.actionList.any { action -> action.id == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD }
                    }
                } else null
                if (quickFilterRv != null) {
                    scrolledQuickFilters = true
                    val scrolled = service().withGestureLock(::actionPermissionOrSuspend) {
                        quickFilterRv.refresh() &&
                            quickFilterRv.isVisibleToUser &&
                            quickFilterRv.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
                    }
                    if (scrolled) {
                        awaitScreen { it.fingerprint != screen.fingerprint }
                        navSteps++
                        continue
                    }
                }
                error("Không nhận diện được đường vào Lịch nhận cuốc → Giờ vàng. Mở ứng dụng tại trang chính rồi thử lại.")
            }
            val isPeakEntry = NavigationLabelPolicy.exact(destination, NavigationLabelPolicy.PEAK_HOURS) ||
                GrabZoneFilterPolicy.PEAK_HOURS_FALLBACK_LABELS.any { NavigationLabelPolicy.exact(destination, it) }
            if (isPeakEntry && isGrabSchedule(screen.nodes, screen.labels)) {
                readOnlyFilterEntry = true
            }
            onPhase(WatchPhase.NAVIGATING, "Đang vào $destination")
            onStatus("Điều hướng: $destination.")
            val target = exactTarget(screen, destination)
                ?: if (destination == GrabZoneFilterPolicy.SEARCH_TAB) findGrabTabTarget(screen.root, destination) else null
            val clicked = if (target != null) gestures().clickNode(target)
                else if (knownZoneOrDetail && destination == NavigationLabelPolicy.BACK) gestures().back()
                else false
            check(clicked) { "Không thể thực hiện bước điều hướng '$destination'." }
            check(awaitScreen { it.fingerprint != screen.fingerprint } != null) {
                "Màn hình không thay đổi sau bước '$destination'."
            }
            navSteps++
        }
        error("Vượt quá $MAX_NAVIGATION_STEPS bước điều hướng; chưa tìm thấy danh sách khu vực giờ vàng.")
    }

    private suspend fun rewindZoneList() {
        var scrolledAny = false
        repeat(MAX_PAGES) {
            val screen = settledZoneList()
            if (!scroll(screen, AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)) {
                if (scrolledAny) confirmUnchangedEnd(screen)
                return
            }
            scrolledAny = true
            awaitChangedZoneList(screen.fingerprint)
        }
        error("Chưa xác nhận được đầu danh sách khu vực sau $MAX_PAGES trang.")
    }

    private suspend fun scroll(screen: Screen, direction: Int): Boolean {
        requireTarget()
        val container = screen.scrollable ?: return false
        return service().withGestureLock(::actionPermissionOrSuspend) {
            check(container.refresh()) { "Danh sách khu vực đã thay đổi trước khi cuộn." }
            check(container.packageName?.toString() == targetPackage && container.isVisibleToUser) {
                "Vùng cuộn không còn thuộc màn hình khu vực đang hiển thị."
            }
            actionPermissionOrSuspend()
            if (container.actionList.none { it.id == direction }) return@withGestureLock false
            container.performAction(direction)
        }
    }

    private suspend fun awaitChangedZoneList(previous: String) {
        check(awaitScreen { it.isZoneList && it.fingerprint != previous } != null) {
            "Cuộn được chấp nhận nhưng danh sách khu vực không thay đổi; chưa thể xác nhận đã quét hết."
        }
    }

    private suspend fun confirmUnchangedEnd(previous: Screen) {
        checkedDelay(END_CONFIRMATION_MS)
        val current = settledZoneList()
        check(current.fingerprint == previous.fingerprint) {
            "Danh sách khu vực thay đổi trong lúc xác nhận điểm cuối; hãy đồng bộ lại."
        }
    }

    private suspend fun settledZoneList(): Screen = settledScreen().also {
        check(it.isZoneList) { "Đã rời màn hình khu vực giờ vàng; dừng quét." }
    }

    private suspend fun settledScreen(): Screen = awaitScreen { true }
        ?: error("Màn hình không tải xong trong ${SCREEN_TIMEOUT_MS / 1_000} giây.")

    /** Waits for two matching non-loading snapshots, independent of the user's polling speed. */
    private suspend fun awaitScreen(predicate: (Screen) -> Boolean): Screen? {
        val deadline = elapsedMs() + SCREEN_TIMEOUT_MS
        var previous: String? = null
        var unchangedSince = 0L
        while (elapsedMs() < deadline) {
            val screen = snapshot()
            val now = elapsedMs()
            if (!screen.loading && predicate(screen)) {
                if (previous == screen.fingerprint && now - unchangedSince >= STABLE_SCREEN_MS) return screen
                if (previous != screen.fingerprint) unchangedSince = now
                previous = screen.fingerprint
            } else {
                previous = null
                unchangedSince = now
            }
            checkedDelay(40L)
        }
        return null
    }

    private suspend fun snapshot(): Screen {
        requireTarget()
        dismissKnownBalanceNotice()
        val root = service().currentRoot() ?: error("Không đọc được giao diện ứng dụng đích.")
        if (root.packageName?.toString() != targetPackage) throw NavigationSuspendedException("Ứng dụng đích không còn hiển thị.")
        val nodes = finder.visibleNodes(root)
        val labels = labels(nodes)
        val prohibited = settings.prohibitedTexts.firstOrNull { marker ->
            marker.isNotBlank() && labels.any { NavigationLabelPolicy.normalize(it).contains(NavigationLabelPolicy.normalize(marker)) }
        }
        check(prohibited == null) { "Ứng dụng yêu cầu xác minh '$prohibited'; cần người dùng xử lý trực tiếp." }
        val filterList = nodes.singleOrNull { GrabZoneFilterPolicy.isResource(targetPackage, it.viewIdResourceName, GrabZoneFilterPolicy.LIST) }
        if (filterList != null) return grabFilterSnapshot(root, nodes, labels, filterList)
        val rowEvidence = linkedMapOf<AccessibilityNodeInfo, MutableList<String>>()
        nodes.filter { it.childCount == 0 && !it.isPassword }.forEach { leaf ->
            val anchor = finder.clickable(leaf) ?: return@forEach
            val leafLabels = listOfNotNull(leaf.text?.toString(), leaf.contentDescription?.toString()).filter(String::isNotBlank)
            rowEvidence.getOrPut(anchor) { mutableListOf() }.addAll(leafLabels)
        }
        nodes.filter { it.contentDescription?.toString()?.let { description ->
            NavigationLabelPolicy.normalize(description).startsWith(NavigationLabelPolicy.normalize(NavigationLabelPolicy.ZONE_ROW_PREFIX))
        } == true }.forEach { node ->
            finder.clickable(node)?.let { rowEvidence.putIfAbsent(it, mutableListOf()) }
        }
        val scrollables = nodes.filter { node -> node.isEnabled && (node.isScrollable ||
            node.actionList.any { it.id == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD ||
                it.id == AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD }) }
        val rows = mutableListOf<ZoneRow>()
        val unrecognizedRows = mutableListOf<List<String>>()
        rowEvidence.forEach { (node, leafLabels) ->
            val evidence = ZoneRowEvidence(node.contentDescription?.toString(), leafLabels, node.isEnabled, node.isClickable)
            val zone = ZoneExtractionPolicy.extract(evidence)
            val explicitlyNamed = node.contentDescription?.toString()?.let {
                NavigationLabelPolicy.normalize(it).startsWith(NavigationLabelPolicy.normalize(NavigationLabelPolicy.ZONE_ROW_PREFIX))
            } == true
            val insideList = scrollables.any { it == node || isAncestor(it, node) }
            if (zone != null && (explicitlyNamed || insideList)) rows += ZoneRow(zone, node)
            else if (leafLabels.any(ZoneExtractionPolicy::plausibleZoneLabel)) unrecognizedRows += leafLabels
        }
        nodes.filter { node ->
            node.contentDescription?.toString()?.let {
                NavigationLabelPolicy.normalize(it).startsWith(NavigationLabelPolicy.normalize(NavigationLabelPolicy.ZONE_ROW_PREFIX))
            } == true && finder.clickable(node) == null
        }.forEach { unrecognizedRows += listOf(it.contentDescription.toString()) }
        // Nested containers can be the same list; independent scroll panes are ambiguous.
        val independentScrollables = scrollables.filter { candidate ->
            scrollables.none { other -> other != candidate && isAncestor(candidate, other) }
        }
        check(!NavigationLabelPolicy.isZoneList(labels) || independentScrollables.size <= 1) {
            "Danh sách khu vực có nhiều vùng cuộn độc lập; chưa thể xác nhận quét đầy đủ."
        }
        val fingerprint = labels.joinToString("\u001f") + "|" + rows.joinToString("|") { row ->
            val bounds = Rect().also(row.node::getBoundsInScreen)
            "${NavigationLabelPolicy.normalize(row.label)}@${bounds.top}:${bounds.bottom}"
        }
        return Screen(root, nodes, labels, rows, independentScrollables.singleOrNull(), fingerprint,
            finder.hasLoading(root, settings.loadingTexts), unrecognizedRows)
    }

    private fun grabFilterSnapshot(
        root: AccessibilityNodeInfo,
        nodes: List<AccessibilityNodeInfo>,
        labels: List<String>,
        list: AccessibilityNodeInfo
    ): Screen {
        invalidateGrabFilter()
        val rows = mutableListOf<ZoneRow>()
        val unknown = mutableListOf<List<String>>()
        nodes.filter { GrabZoneFilterPolicy.isResource(targetPackage, it.viewIdResourceName, GrabZoneFilterPolicy.ROW) }
            .forEach { row ->
                val children = finder.allNodes(row)
                val addresses = children.filter { GrabZoneFilterPolicy.isResource(targetPackage, it.viewIdResourceName, GrabZoneFilterPolicy.ADDRESS) }
                    .mapNotNull { it.text?.toString() }
                val address = GrabZoneFilterPolicy.extractLabel(addresses)
                val checkbox = children.singleOrNull {
                    GrabZoneFilterPolicy.isResource(targetPackage, it.viewIdResourceName, GrabZoneFilterPolicy.CHECKBOX) && it.isCheckable
                }
                if (address != null && checkbox != null && row.isClickable && row.isEnabled) {
                    rows += ZoneRow(address, row, checkbox.isChecked)
                } else unknown += addresses.ifEmpty { listOf("Hàng khu vực không đọc được") }
            }
        val pageFingerprint = rows.joinToString("|") {
            val bounds = Rect().also(it.node::getBoundsInScreen)
            "${NavigationLabelPolicy.normalize(it.label)}@${bounds.top}:${bounds.bottom}"
        }
        val fingerprint = pageFingerprint + "#" + rows.joinToString("|") { "${it.label}=${it.checked}" }
        return Screen(root, nodes, labels, rows, list, fingerprint, finder.hasLoading(root, settings.loadingTexts),
            unknown, grabFilter = true, pageFingerprint = pageFingerprint)
    }
    private fun ensureAllRowsRecognized(screen: Screen) {
        check(screen.unrecognizedRows.isEmpty()) {
            "Có hàng khu vực chưa nhận diện rõ (${screen.unrecognizedRows.size} hàng); không lưu danh sách chưa đầy đủ."
        }
        check(screen.rows.isNotEmpty()) { "Không đọc được tên khu vực. Giao diện hiện tại cần được kiểm tra lại bộ nhận diện." }
        check(screen.rows.map { NavigationLabelPolicy.normalize(it.label) }.distinct().size == screen.rows.size) {
            "Có nhiều hàng trùng tên khu vực trên cùng màn hình; không thể chọn chắc chắn."
        }
    }

    private fun exactTarget(screen: Screen, label: String): AccessibilityNodeInfo? {
        val targets = screen.nodes.filter { node ->
            !node.isPassword && (NavigationLabelPolicy.exact(node.text?.toString(), label) ||
                NavigationLabelPolicy.exact(node.contentDescription?.toString(), label))
        }.mapNotNull(finder::clickable).distinct()
        val isGrabPeakLabel = targetPackage == GrabZoneFilterPolicy.PACKAGE && (
            NavigationLabelPolicy.exact(label, NavigationLabelPolicy.PEAK_HOURS) ||
                GrabZoneFilterPolicy.PEAK_HOURS_FALLBACK_LABELS.any { NavigationLabelPolicy.exact(label, it) }
            )
        val resolved = if (targets.size > 1 && isGrabPeakLabel) {
            val quickFilterRv = screen.nodes.firstOrNull {
                GrabZoneFilterPolicy.isResource(targetPackage, it.viewIdResourceName, GrabZoneFilterPolicy.QUICK_FILTERS)
            }
            if (quickFilterRv != null) {
                targets.filter { isAncestor(quickFilterRv, it) }.ifEmpty { targets }
            } else {
                targets
            }
        } else {
            targets
        }
        check(resolved.size <= 1) { "Có nhiều thao tác trùng nhãn '$label'; không thể điều hướng chắc chắn." }
        return resolved.singleOrNull()
    }

    private fun findGrabTabTarget(root: AccessibilityNodeInfo, label: String): AccessibilityNodeInfo? {
        if (targetPackage != GrabZoneFilterPolicy.PACKAGE) return null
        val tabBar = finder.allNodes(root).firstOrNull {
            GrabZoneFilterPolicy.isResource(targetPackage, it.viewIdResourceName, GrabZoneFilterPolicy.JOB_BOARD_TABS)
        } ?: return null
        val targets = finder.allNodes(tabBar).filter { node ->
            !node.isPassword && (
                NavigationLabelPolicy.exact(node.text?.toString(), label) ||
                    NavigationLabelPolicy.exact(node.contentDescription?.toString(), label)
                )
        }.mapNotNull(finder::clickable)
            .filter { candidate ->
                candidate.isEnabled &&
                    runCatching { candidate.isVisibleToUser }.getOrDefault(false) &&
                    !Rect().also(candidate::getBoundsInScreen).isEmpty
            }
            .distinct()
        return targets.singleOrNull()
    }

    private fun labels(nodes: List<AccessibilityNodeInfo>): List<String> = nodes.filterNot { it.isPassword }
        .flatMap { listOfNotNull(it.text?.toString(), it.contentDescription?.toString()) }.filter(String::isNotBlank)
        .distinctBy(NavigationLabelPolicy::normalize)

    private fun isGrabMyJobsTab(screen: Screen): Boolean = !isGrabSchedule(screen.nodes, screen.labels) &&
        GrabZoneFilterPolicy.isMyJobsTabEvidence(
            targetPackage, screen.nodes.mapNotNull { it.viewIdResourceName },
            labels(finder.allNodes(screen.root))
        )

    private fun isAncestor(ancestor: AccessibilityNodeInfo, node: AccessibilityNodeInfo): Boolean {
        var parent = node.parent
        repeat(64) {
            if (parent == null) return false
            if (parent == ancestor) return true
            parent = parent?.parent
        }
        return false
    }

    private fun serviceOrNull(): AutoRegisterAccessibilityService? = AutoRegisterAccessibilityService.instance
    private fun service(): AutoRegisterAccessibilityService = serviceOrNull()
        ?: throw NavigationSuspendedException("Dịch vụ trợ năng chưa kết nối.")
    private fun gestures() = GestureController(service(), ::actionPermissionOrSuspend)
    private fun actionPermissionOrSuspend(): Boolean {
        if (!canAct()) throw NavigationSuspendedException("Điều hướng tạm dừng vì thao tác chưa được phép hoặc ứng dụng đích không còn hiển thị.")
        return true
    }
    private fun canAct(): Boolean {
        if (!actionAllowed() || !deviceReady()) return false
        val root = serviceOrNull()?.currentRoot() ?: return false
        if (root.packageName?.toString() != targetPackage) return false
        return !finder.containsAny(root, settings.prohibitedTexts)
    }

    private fun deviceReady(): Boolean =
        context.getSystemService(PowerManager::class.java)?.isInteractive == true &&
            context.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == false

    private suspend fun requireRunning() {
        currentCoroutineContext().ensureActive()
        awaitReady()
        currentCoroutineContext().ensureActive()
        if (!actionAllowed()) throw NavigationSuspendedException("Điều hướng đã dừng hoặc tạm dừng.")
    }

    private suspend fun requireTarget() {
        requireRunning()
        if (!deviceReady()) throw NavigationSuspendedException("Thiết bị đang tắt màn hình hoặc bị khóa.")
        if (service().currentPackage() != targetPackage) throw NavigationSuspendedException("Ứng dụng đích không còn hiển thị.")
    }

    private suspend fun checkedDelay(durationMs: Long, requirePackage: Boolean = true) {
        val deadline = elapsedMs() + durationMs
        while (elapsedMs() < deadline) {
            if (requirePackage) requireTarget() else requireRunning()
            delay(minOf(50L, deadline - elapsedMs()).coerceAtLeast(1))
        }
        if (requirePackage) requireTarget() else requireRunning()
    }

    private fun fail(message: String): Boolean {
        onStatus(message)
        return false
    }

    private data class ZoneRow(val label: String, val node: AccessibilityNodeInfo, val checked: Boolean? = null)
    private data class Screen(
        val root: AccessibilityNodeInfo,
        val nodes: List<AccessibilityNodeInfo>,
        val labels: List<String>,
        val rows: List<ZoneRow>,
        val scrollable: AccessibilityNodeInfo?,
        val fingerprint: String,
        val loading: Boolean,
        val unrecognizedRows: List<List<String>>,
        val grabFilter: Boolean = false,
        val pageFingerprint: String = fingerprint
    ) {
        val isZoneList: Boolean get() = grabFilter || NavigationLabelPolicy.isZoneList(labels)
    }

    companion object {
        private val verifiedContexts = VerifiedZoneFilterStore()

        /** Call before the service's active-target/event-type early returns, including while stopped. */
        fun observeTargetUi(eventPackage: String, root: AccessibilityNodeInfo?, eventType: Int,
            sourceResourceId: String? = null, bookingRoundTrip: Boolean = false) {
            if (eventPackage != GrabZoneFilterPolicy.PACKAGE || root?.packageName?.toString() != eventPackage) return
            val nodes = NodeFinder().visibleNodes(root)
            val mutation = eventType == AccessibilityEvent.TYPE_VIEW_CLICKED &&
                listOf(GrabZoneFilterPolicy.ROW, GrabZoneFilterPolicy.CHECKBOX, GrabZoneFilterPolicy.APPLY,
                    GrabZoneFilterPolicy.QUICK_FILTERS, "jobs_disclaimer_banner").any {
                    GrabZoneFilterPolicy.isResource(eventPackage, sourceResourceId, it)
                }
            verifiedContexts.observe(eventPackage, root.windowId,
                filterVisible = nodes.any { GrabZoneFilterPolicy.isResource(eventPackage, it.viewIdResourceName, GrabZoneFilterPolicy.LIST) },
                homeVisible = GrabZoneFilterPolicy.isHomeEvidence(eventPackage, nodes.mapNotNull { it.viewIdResourceName }),
                filterMutation = mutation,
                transientBookingWindow = bookingRoundTrip && nodes.none {
                    GrabZoneFilterPolicy.isResource(eventPackage, it.viewIdResourceName, "unified_job_root")
                })
        }

        /** Service reconnect/process lifecycle boundaries require a new read-only verification. */
        fun clearVerifiedContexts() { verifiedContexts.clear() }
        const val SCREEN_TIMEOUT_MS = 10_000L
        const val DAY_SWITCH_TIMEOUT_MS = 2_500L
        const val STABLE_SCREEN_MS = 80L
        const val END_CONFIRMATION_MS = 100L
        const val MAX_NAVIGATION_STEPS = 8
        const val MAX_NAV_ERROR_RETRIES = 4
        const val MAX_PAGES = 40
    }
}











