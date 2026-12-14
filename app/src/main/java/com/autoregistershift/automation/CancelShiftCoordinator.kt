package com.autoregistershift.automation

import android.view.accessibility.AccessibilityNodeInfo
import com.autoregistershift.automation.agents.NavigatorScraperAgent
import com.autoregistershift.automation.agents.NavigationLabelPolicy
import com.autoregistershift.data.BookingSuccessLogRepository
import com.autoregistershift.model.AppSettings
import com.autoregistershift.util.ShiftDateParser
import com.autoregistershift.util.TargetDayHelper
import java.time.LocalDate
import kotlinx.coroutines.delay

sealed interface CancelShiftOutcome {
    data class Cancelled(val recordId: String?, val dateIso: String, val rangeId: String) : CancelShiftOutcome
    data class BlockedBySafety(val reason: String) : CancelShiftOutcome
    data class Failed(val reason: String) : CancelShiftOutcome
}

/**
 * Pure matching safety rules for shift cancellation:
 * Never cancels a shift whose date or canonical 2-hour time range differs from the requested target.
 */
internal object CancelShiftSafetyPolicy {
    enum class SnapshotDisposition { WAIT_FOR_WINDOW, VERIFY, BLOCK_FOREIGN_APP }

    fun snapshotDisposition(actualPackage: String?, targetPackage: String): SnapshotDisposition = when {
        actualPackage.isNullOrBlank() -> SnapshotDisposition.WAIT_FOR_WINDOW
        actualPackage == targetPackage -> SnapshotDisposition.VERIFY
        else -> SnapshotDisposition.BLOCK_FOREIGN_APP
    }
    fun detailMatchesTarget(
        detailText: String,
        targetDate: LocalDate,
        canonicalRangeId: String,
        selectedDateLabels: List<String>,
        today: LocalDate = LocalDate.now(),
        requireConfirmedDate: Boolean = false,
        targetZone: String? = null,
        detailLabels: List<String> = detailText.lines()
    ): Boolean {
        if (targetZone.isNullOrBlank() || !NavigationLabelPolicy.exact(
                WrongShiftGuardPolicy.actualZone(detailLabels, listOf(targetZone)), targetZone
            )) return false
        val actualRange = SlotRangePolicy.singleRange(detailText) ?: return false
        if ("${actualRange.first}-${actualRange.second}" != canonicalRangeId) return false
        val explicitDate = ShiftDateParser.parse(detailText, today)
        if (explicitDate == null && ShiftDateParser.hasCalendarLabel(detailText)) return false
        if (explicitDate != null) return explicitDate == targetDate

        val selectedDates = selectedDateLabels.mapNotNull { label ->
            ShiftDateParser.parseSelectedDate(label, today)
                ?: TargetDayHelper.parseTabDate(label, today)
        }.distinct()
        if (selectedDates.size > 1) return false
        return selectedDates.singleOrNull() == targetDate
    }

    /** Modal may omit identity already verified on detail; any contradictory field blocks confirmation. */
    fun confirmationCompatible(text: String, labels: List<String>, targetDate: LocalDate, rangeId: String, zone: String): Boolean {
        if (ShiftDateParser.hasCalendarLabel(text) && ShiftDateParser.parse(text) != targetDate) return false
        if (com.autoregistershift.util.TimeRegex.findAll(text).isNotEmpty() &&
            SlotRangePolicy.singleRange(text)?.let { "${it.first}-${it.second}" } != rangeId) return false
        val actualZone = WrongShiftGuardPolicy.actualZone(labels, listOf(zone))
        val hasZoneField = labels.any { Regex("(?iu)^\\s*(?:khu vực|zone|area).*[:：].*").matches(it) }
        return if (hasZoneField || actualZone != null) NavigationLabelPolicy.exact(actualZone, zone) else true
    }

    fun cancellationVerified(text: String, labels: List<String>, selectedDates: List<String>,
        targetDate: LocalDate, rangeId: String, zone: String, explicitSuccess: Boolean,
        hasEnabledRegisterAction: Boolean): Boolean =
        (explicitSuccess && confirmationCompatible(text, labels, targetDate, rangeId, zone)) ||
            (hasEnabledRegisterAction && !RegistrationTextPolicy.blocksRegistrationAction(text) &&
                detailMatchesTarget(text, targetDate, rangeId, selectedDates, targetZone = zone, detailLabels = labels))
}

/**
 * Safely cancels a specific booked shift inside [settings.effectiveTargetPackage] by:
 * 1. Ensuring the target app schedule screen is active (halting on CAPTCHA/OTP/wrong app).
 * 2. Switching to [targetDate] tab if present (failing closed if tab switch isn't confirmed).
 * 3. Opening the shift card matching the exact [targetDate] and [canonicalRangeId].
 * 4. Re-verifying the opened detail screen matches [targetDate] + [canonicalRangeId] before tapping cancel.
 * 5. Confirming cancellation, removing the booking from [BookingSuccessLogRepository], and returning to lobby.
 */
internal class CancelShiftCoordinator(
    private val settings: AppSettings,
    private val navigator: NavigatorScraperAgent,
    private val successLog: BookingSuccessLogRepository,
    private val finder: NodeFinder = NodeFinder(),
    private val onStatus: (String) -> Unit = {}
) {
    private var verificationDiagnostic: String = "Chưa đọc được giao diện sau khi hủy"
    suspend fun cancel(
        service: AutoRegisterAccessibilityServiceAccess,
        targetDate: LocalDate,
        canonicalRangeId: String,
        recordId: String? = null,
        activeZoneLabel: String? = null,
        launchIfNeeded: Boolean = false
    ): CancelShiftOutcome {
        val targetPackage = settings.effectiveTargetPackage
        if (targetPackage.isBlank()) {
            return CancelShiftOutcome.Failed("Chưa cấu hình ứng dụng mục tiêu")
        }
        if (launchIfNeeded && service.currentPackage() != targetPackage) {
            if (!navigator.launchTarget()) {
                return CancelShiftOutcome.Failed("Không mở được ứng dụng mục tiêu để hủy ca")
            }
        }
        if (service.currentPackage() != targetPackage) {
            return CancelShiftOutcome.Failed("Ứng dụng mục tiêu không ở tiền cảnh")
        }
        if (containsProhibited(service.currentRoot())) {
            return CancelShiftOutcome.BlockedBySafety("Phát hiện CAPTCHA/OTP/xác minh; dừng hủy ca")
        }

        val actualTargetZone = activeZoneLabel?.takeIf(String::isNotBlank)
            ?: return CancelShiftOutcome.BlockedBySafety("Chưa có bằng chứng khu vực thực tế; không hủy ca")

        val currentDetail = service.currentRoot()?.takeIf { root ->
            val labels = finder.visibleNodes(root).filterNot { it.isPassword }.map { finder.nodeText(it) }
            finder.findExactTextAction(root, CANCEL_ACTION_LABELS) != null &&
                CancelShiftSafetyPolicy.detailMatchesTarget(labels.joinToString("\n"), targetDate, canonicalRangeId,
                    finder.selectedDateLabels(root), targetZone = actualTargetZone, detailLabels = labels)
        }
        val detailRoot = if (currentDetail != null) currentDetail else {
        if (!navigator.isZoneSchedule(service.currentRoot(), actualTargetZone)) {
            val entered = if (activeZoneLabel.isNullOrBlank()) {
                navigator.ensureScheduleWithoutZoneChange()
            } else {
                navigator.openZone(activeZoneLabel)
            }
            if (!entered) {
                return CancelShiftOutcome.Failed("Không mở được màn hình lịch để hủy ca")
            }
        }
        if (containsProhibited(service.currentRoot())) {
            return CancelShiftOutcome.BlockedBySafety("Phát hiện CAPTCHA/OTP/xác minh; dừng hủy ca")
        }

        onStatus("Đang chuyển tới ngày ${TargetDayHelper.shortWeekdayLabel(targetDate)} • ${TargetDayHelper.formatDayMonth(targetDate)}")
        val daySelected = navigator.selectDay(targetDate)
        delay(80L)

        val root = service.currentRoot()
        if (containsProhibited(root)) {
            return CancelShiftOutcome.BlockedBySafety("Phát hiện CAPTCHA/OTP/xác minh; dừng hủy ca")
        }
        val (_, screenHeight) = service.displaySize()
        val card = finder.findBookedShiftCard(
            root = root,
            screenHeight = screenHeight,
            targetDate = targetDate,
            canonicalRangeId = canonicalRangeId,
            defaultDate = if (daySelected) targetDate else null
        ) ?: return CancelShiftOutcome.Failed("Không tìm thấy ca $canonicalRangeId ngày ${TargetDayHelper.formatDayMonth(targetDate)} để hủy")

        onStatus("Đang mở chi tiết ca $canonicalRangeId để hủy")
        if (!service.clickNodeOrCenter(card.node, card.bounds)) {
            return CancelShiftOutcome.Failed("Không mở được chi tiết ca $canonicalRangeId")
        }

        awaitDetailOrConfirmScreen(service, targetPackage)
            ?: return CancelShiftOutcome.Failed("Chưa mở được trang chi tiết ca $canonicalRangeId")
        }
        if (containsProhibited(detailRoot)) {
            return CancelShiftOutcome.BlockedBySafety("Phát hiện CAPTCHA/OTP/xác minh; dừng hủy ca")
        }

        val detailLabels = finder.visibleNodes(detailRoot)
            .filterNot { it.isPassword }
            .map { finder.nodeText(it) }
        val detailText = detailLabels.joinToString("\n")
        val selectedDateLabels = finder.selectedDateLabels(detailRoot)
        if (!CancelShiftSafetyPolicy.detailMatchesTarget(
                detailText = detailText,
                targetDate = targetDate,
                canonicalRangeId = canonicalRangeId,
                selectedDateLabels = selectedDateLabels,
                requireConfirmedDate = true,
                targetZone = actualTargetZone,
                detailLabels = detailLabels
            )
        ) {
            service.pressBack()
            return CancelShiftOutcome.BlockedBySafety("Chi tiết ca không khớp ngày/giờ/khu vực thực tế; đã dừng để tránh hủy nhầm")
        }

        val cancelNode = finder.findExactTextAction(detailRoot, CANCEL_ACTION_LABELS)
            ?: return CancelShiftOutcome.Failed("Không tìm thấy nút hủy ca cho $canonicalRangeId")
        val detailWindowId = detailRoot.windowId
        val resolvedCancelTarget = finder.clickable(cancelNode) ?: cancelNode
        val latestRoot = service.currentRoot() ?: return CancelShiftOutcome.Failed("Không đọc được chi tiết ca")
        val latestLabels = finder.visibleNodes(latestRoot).filterNot { it.isPassword }.map { finder.nodeText(it) }
        if (!CancelShiftSafetyPolicy.detailMatchesTarget(latestLabels.joinToString("\n"), targetDate, canonicalRangeId,
                finder.selectedDateLabels(latestRoot), targetZone = actualTargetZone, detailLabels = latestLabels)) {
            return CancelShiftOutcome.BlockedBySafety("Identity ca thay đổi trước khi hủy")
        }
        onStatus("Đang bấm hủy ca $canonicalRangeId")
        if (!service.clickNodeOrBounds(cancelNode)) {
            return CancelShiftOutcome.Failed("Không bấm được nút hủy ca $canonicalRangeId")
        }

        val dialogOutcome = awaitAndConfirmCancelDialog(
            service = service,
            targetPackage = targetPackage,
            detailWindowId = detailWindowId,
            originalCancelNode = resolvedCancelTarget,
            targetDate = targetDate,
            rangeId = canonicalRangeId,
            zone = actualTargetZone
        )
        if (dialogOutcome != null) return dialogOutcome

        val cancelSettled = awaitCancellationVerified(service, targetPackage, targetDate, canonicalRangeId, activeZoneLabel)
        if (!cancelSettled) {
            return CancelShiftOutcome.Failed("Chưa xác nhận được ca $canonicalRangeId đã hủy: $verificationDiagnostic")
        }

        val dateIso = targetDate.toString()
        if (!recordId.isNullOrBlank()) {
            successLog.removeById(recordId)
        } else {
            successLog.removeByDateAndRange(dateIso, canonicalRangeId, actualTargetZone, targetPackage)
        }
        if (!navigator.isZoneSchedule(service.currentRoot(), activeZoneLabel)) {
            service.pressBack()
            delay(150L)
        }
        return CancelShiftOutcome.Cancelled(recordId = recordId, dateIso = dateIso, rangeId = canonicalRangeId)
    }

    private suspend fun awaitDetailOrConfirmScreen(
        service: AutoRegisterAccessibilityServiceAccess,
        targetPackage: String
    ): AccessibilityNodeInfo? {
        repeat(30) {
            if (service.currentPackage() != targetPackage) return null
            val root = service.currentRoot() ?: return@repeat
            if (containsProhibited(root)) return root
            if (finder.findExactTextAction(root, CANCEL_ACTION_LABELS) != null) return root
            delay(50L)
        }
        return service.currentRoot()?.takeIf { finder.findExactTextAction(it, CANCEL_ACTION_LABELS) != null }
    }

    private suspend fun awaitAndConfirmCancelDialog(
        service: AutoRegisterAccessibilityServiceAccess,
        targetPackage: String,
        detailWindowId: Int,
        originalCancelNode: AccessibilityNodeInfo,
        targetDate: LocalDate,
        rangeId: String,
        zone: String
    ): CancelShiftOutcome? {
        // Give the confirmation modal a frame to appear before inspecting nodes.
        delay(60L)
        repeat(24) {
            if (service.currentPackage() != targetPackage) return CancelShiftOutcome.Failed("Rời ứng dụng")
            val root = service.currentRoot() ?: return@repeat
            if (containsProhibited(root)) {
                return CancelShiftOutcome.BlockedBySafety("Phát hiện CAPTCHA/OTP/xác minh; dừng hủy ca")
            }
            val text = finder.visibleNodes(root).joinToString(" ") { finder.nodeText(it) }
            if (CANCEL_SUCCESS_MARKERS.any { text.contains(it, ignoreCase = true) }) {
                return null
            }
            if (!CancelShiftSafetyPolicy.confirmationCompatible(text,
                    finder.visibleNodes(root).map { finder.nodeText(it) }, targetDate, rangeId, zone)) {
                return CancelShiftOutcome.BlockedBySafety("Xác nhận hủy hiển thị identity khác ca cần hủy")
            }
            val strongBtn = finder.findExactTextAction(root, STRONG_CANCEL_CONFIRM_LABELS)
            if (strongBtn != null && service.clickNodeOrBounds(strongBtn)) {
                return null
            }
            val echoBtn = finder.findExactTextAction(root, ECHO_CANCEL_CONFIRM_LABELS)
            if (echoBtn != null) {
                val echoClickable = finder.clickable(echoBtn) ?: echoBtn
                val isDistinctDialogNode = root.windowId != detailWindowId || echoClickable != originalCancelNode
                if (isDistinctDialogNode && service.clickNodeOrBounds(echoBtn)) {
                    return null
                }
            }
            delay(50L)
        }
        return null
    }

    private suspend fun awaitCancellationVerified(
        service: AutoRegisterAccessibilityServiceAccess,
        targetPackage: String,
        targetDate: LocalDate,
        canonicalRangeId: String,
        activeZoneLabel: String?
    ): Boolean {
        repeat(40) {
            // Closing a confirmation dialog and replacing the content view can briefly make
            // rootInActiveWindow null. Use one snapshot, and wait without taking any action.
            val root = service.currentRoot()
            when (CancelShiftSafetyPolicy.snapshotDisposition(root?.packageName?.toString(), targetPackage)) {
                CancelShiftSafetyPolicy.SnapshotDisposition.WAIT_FOR_WINDOW -> {
                    verificationDiagnostic = "Đang chờ cửa sổ ứng dụng sau khi đóng xác nhận"
                    delay(60L)
                    return@repeat
                }
                CancelShiftSafetyPolicy.SnapshotDisposition.BLOCK_FOREIGN_APP -> {
                    verificationDiagnostic = "Ứng dụng hiện tại=${root?.packageName} khác $targetPackage"
                    return false
                }
                CancelShiftSafetyPolicy.SnapshotDisposition.VERIFY -> Unit
            }
            root ?: return@repeat
            if (containsProhibited(root)) {
                verificationDiagnostic = "Gặp nội dung xác minh bị chặn"
                return false
            }
            val text = finder.visibleNodes(root).joinToString(" ") { finder.nodeText(it) }
            val labels = finder.visibleNodes(root).filterNot { it.isPassword }.map { finder.nodeText(it) }
            val zone = activeZoneLabel ?: return false
            val explicitSuccess = CANCEL_SUCCESS_MARKERS.any { text.contains(it, ignoreCase = true) }
            val compatible = CancelShiftSafetyPolicy.confirmationCompatible(text, labels, targetDate, canonicalRangeId, zone)
            verificationDiagnostic = "ngày=${ShiftDateParser.parse(text)}, giờ=${SlotRangePolicy.singleRange(text)}, " +
                "vùng=${WrongShiftGuardPolicy.actualZone(labels, listOf(zone))}, thànhCông=$explicitSuccess, khớp=$compatible"
            // A missing card may mean loading, pagination, or a changed day/zone. Require a
            // positively identified detail screen whose register action became available again.
            if (CancelShiftSafetyPolicy.cancellationVerified(text, labels, finder.selectedDateLabels(root),
                    targetDate, canonicalRangeId, zone, explicitSuccess,
                    finder.findRegisterAction(root, settings.registerButtonTexts) != null)) {
                return true
            }
            delay(60L)
        }
        return false
    }

    private fun containsProhibited(root: AccessibilityNodeInfo?): Boolean =
        finder.containsAny(root, settings.prohibitedTexts)

    companion object {
        val CANCEL_ACTION_LABELS = listOf(
            "Hủy ca",
            "Huỷ ca",
            "Hủy đăng ký",
            "Huỷ đăng ký",
            "Hủy lịch",
            "Huỷ lịch",
            "Cancel shift",
            "Cancel booking",
            "Drop shift"
        )
        val STRONG_CANCEL_CONFIRM_LABELS = listOf(
            "Xác nhận",
            "Đồng ý",
            "Confirm"
        )
        val ECHO_CANCEL_CONFIRM_LABELS = listOf(
            "Hủy ca",
            "Huỷ ca"
        )
        val CANCEL_CONFIRM_LABELS = STRONG_CANCEL_CONFIRM_LABELS + ECHO_CANCEL_CONFIRM_LABELS
        val CANCEL_SUCCESS_MARKERS = listOf(
            "Hủy ca thành công",
            "Huỷ ca thành công",
            "Đã hủy ca",
            "Đã huỷ ca",
            "Đã hủy đăng ký",
            "Đã huỷ đăng ký",
            "Cancellation confirmed",
            "Shift cancelled",
            "Shift canceled"
        )
    }
}

/** Narrow abstraction over live Accessibility interactions so [CancelShiftCoordinator] stays cleanly decoupled. */
internal interface AutoRegisterAccessibilityServiceAccess {
    fun currentPackage(): String?
    fun currentRoot(): AccessibilityNodeInfo?
    fun displaySize(): Pair<Int, Int>
    suspend fun clickNodeOrCenter(node: AccessibilityNodeInfo, fallbackBounds: android.graphics.Rect): Boolean
    suspend fun clickNodeOrBounds(node: AccessibilityNodeInfo): Boolean
    suspend fun pressBack(): Boolean
}
