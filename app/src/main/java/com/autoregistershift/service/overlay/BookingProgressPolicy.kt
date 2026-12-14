package com.autoregistershift.service.overlay

import com.autoregistershift.automation.agents.NavigationLabelPolicy
import com.autoregistershift.model.AppSettings
import com.autoregistershift.model.BookingSuccessRecord
import java.time.LocalDate

internal data class BookingProgressUiModel(val date: LocalDate, val booked: Int, val total: Int?) {
    val label: String get() = "$booked/${total ?: "∞"}"
    val description: String get() = "Tiến độ ngày $date: đã đăng ký $booked trên ${total ?: "mọi"} ca đã chọn"
}

/** Count committed, matching identities; a pending or foreign booking cannot raise this badge. */
internal fun bookingProgressForDay(
    date: LocalDate,
    settings: AppSettings,
    records: List<BookingSuccessRecord>,
    selectedZoneLabels: Set<String>,
    activeZoneLabel: String?
): BookingProgressUiModel {
    if (!settings.matchesDayOfWeek(date.dayOfWeek.value)) return BookingProgressUiModel(date, 0, 0)
    val desired = settings.selectedShiftsForDay(date)
    val allowedZones = when {
        settings.selectedZoneIds.isNotEmpty() -> selectedZoneLabels
        !activeZoneLabel.isNullOrBlank() -> setOf(activeZoneLabel)
        else -> null
    }
    val ranges = records.asSequence().filter { record ->
        record.targetPackage == settings.effectiveTargetPackage && record.targetPackage.isNotBlank() &&
            record.shiftDateIso == date.toString() && record.zoneName.isNotBlank() &&
            settings.matchesShiftForDate(date, record.startTime, record.endTime) &&
            (allowedZones == null || allowedZones.any { NavigationLabelPolicy.exact(record.zoneName, it) })
    }.map { it.canonicalRangeId }.toSet()
    return BookingProgressUiModel(date, ranges.size, desired.size.takeIf { desired.isNotEmpty() })
}
