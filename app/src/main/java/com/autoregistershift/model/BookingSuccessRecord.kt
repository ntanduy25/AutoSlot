package com.autoregistershift.model

import com.autoregistershift.util.TargetDayHelper
import com.autoregistershift.util.TimeRegex

/**
 * Confirmed successful shift booking record. Only verified successes are stored;
 * expired past dates are automatically pruned against the local calendar day.
 */
data class BookingSuccessRecord(
    val id: String,
    val shiftDateIso: String,
    val dayOfWeekIso: Int,
    val startTime: String,
    val endTime: String,
    val zoneName: String = "",
    val bookedAtEpochMs: Long = 0L,
    /** Empty for legacy records whose originating app cannot be verified. */
    val targetPackage: String = ""
) {
    val canonicalRangeId: String
        get() = TimeRegex.formatRangeId(startTime, endTime) ?: "$startTime-$endTime"

    fun canCancelForTarget(currentTargetPackage: String): Boolean = targetPackage.isNotBlank() &&
        targetPackage == currentTargetPackage && zoneName.isNotBlank() &&
        runCatching { java.time.LocalDate.parse(shiftDateIso) }.isSuccess &&
        TimeRegex.normalizeRange(startTime, endTime) != null

    val displayLine: String
        get() = TargetDayHelper.formatCompactBookingLine(
            dateIso = shiftDateIso,
            dayOfWeekIso = dayOfWeekIso,
            startTime = startTime,
            endTime = endTime
        )

    companion object {
        fun stableId(shiftDateIso: String, canonicalRangeId: String, zoneName: String = "", targetPackage: String = ""): String {
            val normalizedZone = com.autoregistershift.automation.agents.NavigationLabelPolicy.normalize(zoneName)
            val zone = java.net.URLEncoder.encode(normalizedZone, java.nio.charset.StandardCharsets.UTF_8.name())
            return "$shiftDateIso|$canonicalRangeId" + (if (zone.isBlank()) "" else "|$zone") +
                (if (targetPackage.isBlank()) "" else "|${targetPackage.trim()}")
        }
    }
}
