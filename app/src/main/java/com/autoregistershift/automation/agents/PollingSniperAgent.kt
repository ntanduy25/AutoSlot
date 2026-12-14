package com.autoregistershift.automation.agents

import com.autoregistershift.automation.RegistrationResult
import com.autoregistershift.automation.RegistrationTextPolicy
import com.autoregistershift.automation.SlotRangePolicy
import com.autoregistershift.model.AppSettings
import com.autoregistershift.model.PeakHourZone
import com.autoregistershift.model.ShiftInfo
import java.time.LocalDate

/**
 * Pure matching keeps accessibility scan, fallback selection, and passive event wake-up consistent.
 *
 * Matching semantics:
 * - Empty `selectedShiftIds` accepts ANY valid shift range.
 * - Non-empty `selectedShiftIds` requires exact canonical "HH:mm-HH:mm" range equality.
 * - Empty `selectedDaysOfWeek` accepts any date; non-empty requires `shift.date`'s ISO weekday to match.
 * - Empty `selectedZoneIds` allows matching on the currently open zone (`confirmedZone` may be null).
 * - Completion keys include `date` so multi-day runs (e.g. T2 & T3) book the same time slot per day.
 */
class PollingSniperAgent(private val settings: AppSettings) {
    fun matches(
        shift: ShiftInfo,
        confirmedZone: PeakHourZone?,
        completedTargets: Set<String> = emptySet(),
        expectedDate: LocalDate? = null
    ): Boolean {
        if (confirmedZone != null) {
            if (confirmedZone.targetPackage != settings.targetPackage || !confirmedZone.isAvailable) return false
            if (settings.selectedZoneIds.isNotEmpty() && confirmedZone.id !in settings.selectedZoneIds) return false
        } else if (settings.selectedZoneIds.isNotEmpty()) {
            return false
        }

        val rangeKey = SlotRangePolicy.canonicalKey(shift.startTime, shift.endTime) ?: return false
        val parsedDate = runCatching { LocalDate.parse(shift.date) }.getOrNull()
        if (expectedDate != null && parsedDate != expectedDate) return false
        if (parsedDate != null) {
            if (!settings.matchesShiftForDate(parsedDate, rangeKey)) return false
        } else {
            if (settings.selectedDaysOfWeek.isNotEmpty() || settings.selectedShiftIdsByDay.isNotEmpty()) return false
            if (!settings.matchesShiftId(rangeKey)) return false
        }

        if (completionKey(confirmedZone, shift.date, rangeKey) in completedTargets) return false
        if (RegistrationTextPolicy.blocksRegistrationAction(shift.content)) return false
        return RegistrationTextPolicy.detect(shift.content, settings) != RegistrationResult.FULL
    }

    fun qualify(shift: ShiftInfo, zone: PeakHourZone?): ShiftInfo {
        val canonical = SlotRangePolicy.canonicalizeRange(shift.startTime, shift.endTime)
        val zoneToken = zone?.id ?: DEFAULT_OPEN_ZONE_ID
        return shift.copy(
            startTime = canonical?.first ?: shift.startTime,
            endTime = canonical?.second ?: shift.endTime,
            area = "${settings.targetPackage}:$zoneToken"
        )
    }

    fun completionKey(zone: PeakHourZone?, shift: ShiftInfo): String {
        val rangeKey = SlotRangePolicy.canonicalKey(shift.startTime, shift.endTime)
            ?: "${shift.startTime}-${shift.endTime}"
        return completionKey(zone, shift.date, rangeKey)
    }

    private fun completionKey(zone: PeakHourZone?, dateIso: String, canonicalRangeKey: String): String {
        val zoneToken = zone?.id ?: DEFAULT_OPEN_ZONE_ID
        return "$zoneToken|$dateIso|$canonicalRangeKey"
    }

    companion object {
        const val DEFAULT_OPEN_ZONE_ID = "current"
    }
}
