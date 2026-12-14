package com.autoregistershift.automation

import com.autoregistershift.automation.agents.NavigationLabelPolicy
import java.time.LocalDate

sealed interface StartFlowResult {
    data class Ready(val zoneIndex: Int, val reusedCurrentZone: Boolean, val daySelected: Boolean = true) : StartFlowResult
    data class Failed(val reason: String) : StartFlowResult
}

/**
 * Executes the deterministic Start preparation sequence:
 * 1. Launch target app (when [launchTarget] is true).
 * 2. When [selectedZoneLabels] is empty, enter/confirm the schedule screen without altering zone filters.
 * 3. Otherwise reuse a verified open zone if it matches, or navigate and select [preferredZoneIndex].
 * 4. Optionally select [initialTargetDate] tab when multi-day scheduling is active.
 */
internal object StartFlowCoordinator {
    suspend fun prepare(
        launchTarget: Boolean,
        probeCurrentZone: Boolean,
        selectedZoneLabels: List<String>,
        preferredZoneIndex: Int,
        initialTargetDate: LocalDate? = null,
        onPhase: (WatchPhase, String) -> Unit,
        launch: suspend () -> Boolean,
        isTargetForeground: () -> Boolean,
        ensureScheduleWithoutZoneChange: suspend () -> Boolean = { true },
        resumeCurrentZone: suspend (List<String>) -> String?,
        openZone: suspend (String) -> Boolean,
        selectDay: suspend (LocalDate) -> Boolean = { true }
    ): StartFlowResult {
        if (launchTarget) {
            onPhase(WatchPhase.LAUNCHING, "Đang mở ứng dụng mục tiêu")
            if (!launch()) {
                return StartFlowResult.Failed("Không mở được ứng dụng mục tiêu. Hãy kiểm tra ứng dụng đã cài.")
            }
        }
        if (!isTargetForeground()) {
            return StartFlowResult.Failed("Đang chờ ứng dụng mục tiêu")
        }

        val resolvedZoneIndex: Int
        val reused: Boolean
        if (selectedZoneLabels.isEmpty()) {
            onPhase(WatchPhase.NAVIGATING, "Đang vào lịch nhận cuốc")
            if (!ensureScheduleWithoutZoneChange()) {
                return StartFlowResult.Failed("Không vào được màn hình lịch nhận cuốc")
            }
            resolvedZoneIndex = 0
            reused = true
        } else {
            val safeIndex = preferredZoneIndex.coerceIn(0, selectedZoneLabels.lastIndex)
            val requestedLabel = selectedZoneLabels[safeIndex]
            var matchedIndex = -1
            if (probeCurrentZone) {
                onPhase(WatchPhase.NAVIGATING, "Đang kiểm tra lịch nhận cuốc")
                val orderedLabels = listOf(requestedLabel) + selectedZoneLabels.filterNot {
                    NavigationLabelPolicy.exact(it, requestedLabel)
                }
                val resumed = resumeCurrentZone(orderedLabels)
                if (resumed != null) {
                    matchedIndex = selectedZoneLabels.indexOfFirst {
                        NavigationLabelPolicy.exact(it, resumed)
                    }
                }
            }
            if (matchedIndex >= 0) {
                resolvedZoneIndex = matchedIndex
                reused = true
            } else {
                onPhase(WatchPhase.SELECTING_ZONE, "Đang mở lịch và chọn khu vực $requestedLabel")
                if (!openZone(requestedLabel)) {
                    return StartFlowResult.Failed("Không mở được khu vực $requestedLabel; hãy đồng bộ lại khu vực")
                }
                resolvedZoneIndex = safeIndex
                reused = false
            }
        }

        val daySelected = if (initialTargetDate != null) {
            onPhase(WatchPhase.SELECTING_DAY, "Đang chọn ngày theo lịch")
            selectDay(initialTargetDate)
        } else {
            true
        }
        return StartFlowResult.Ready(zoneIndex = resolvedZoneIndex, reusedCurrentZone = reused, daySelected = daySelected)
    }
}
