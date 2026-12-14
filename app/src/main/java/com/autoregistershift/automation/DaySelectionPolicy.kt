package com.autoregistershift.automation

import com.autoregistershift.model.TargetShift
import com.autoregistershift.model.AppSettings
import com.autoregistershift.util.TargetDayHelper
import com.autoregistershift.util.UpcomingDay
import java.time.LocalDate

/**
 * Pure multi-day scheduling policy:
 * - Empty [selectedDaysOfWeek] means no day filter (stay on currently visible day tab).
 * - Non-empty [selectedDaysOfWeek] orders upcoming target dates chronologically from [today].
 * - A target day is pending while any desired shift in [selectedShiftIds] is not yet booked for that date,
 *   or always pending when [selectedShiftIds] is empty ("any shift").
 */
object DaySelectionPolicy {
    fun pendingTargets(
        settings: AppSettings,
        bookedRangesByDate: Map<LocalDate, Set<String>>,
        today: LocalDate = LocalDate.now()
    ): List<UpcomingDay> = upcomingTargets(settings.selectedDaysOfWeek, today).filter { day ->
        !isDayComplete(day.date, settings, bookedRangesByDate[day.date].orEmpty())
    }

    fun isDayComplete(date: LocalDate, settings: AppSettings, bookedRangesForDate: Set<String>): Boolean =
        settings.matchesDayOfWeek(date.dayOfWeek.value) &&
            isDayComplete(date, settings.selectedShiftsForDay(date), bookedRangesForDate)

    fun allDesiredDaysComplete(
        settings: AppSettings,
        bookedRangesByDate: Map<LocalDate, Set<String>>,
        today: LocalDate = LocalDate.now()
    ): Boolean = upcomingTargets(settings.selectedDaysOfWeek, today).let { days ->
        days.isNotEmpty() && days.all { isDayComplete(it.date, settings, bookedRangesByDate[it.date].orEmpty()) }
    }
    fun formatActiveDayLabel(day: UpcomingDay): String =
        "${day.shortLabel} • ${day.dayMonthLabel}"

    fun upcomingTargets(
        selectedDaysOfWeek: Set<Int>,
        today: LocalDate = LocalDate.now()
    ): List<UpcomingDay> = TargetDayHelper.upcomingSelectedDays(selectedDaysOfWeek, today)

    fun pendingTargets(
        selectedDaysOfWeek: Set<Int>,
        selectedShiftIds: Set<String>,
        bookedRangesByDate: Map<LocalDate, Set<String>>,
        today: LocalDate = LocalDate.now()
    ): List<UpcomingDay> {
        val upcoming = upcomingTargets(selectedDaysOfWeek, today)
        if (upcoming.isEmpty()) return emptyList()
        val desiredShifts = TargetShift.normalizeSelectedIds(selectedShiftIds)
        if (desiredShifts.isEmpty()) return upcoming
        return upcoming.filter { day ->
            val bookedForDay = bookedRangesByDate[day.date].orEmpty()
            desiredShifts.any { it !in bookedForDay }
        }
    }

    fun isDayComplete(
        date: LocalDate,
        selectedShiftIds: Set<String>,
        bookedRangesForDate: Set<String>
    ): Boolean {
        val desiredShifts = TargetShift.normalizeSelectedIds(selectedShiftIds)
        if (desiredShifts.isEmpty()) return false
        return desiredShifts.all { it in bookedRangesForDate }
    }

    fun nextTargetAfter(
        currentDate: LocalDate?,
        pendingDays: List<UpcomingDay>
    ): UpcomingDay? {
        if (pendingDays.isEmpty()) return null
        if (currentDate == null) return pendingDays.first()
        val exactIndex = pendingDays.indexOfFirst { it.date == currentDate }
        if (exactIndex >= 0) {
            return pendingDays[(exactIndex + 1) % pendingDays.size]
        }
        return pendingDays.firstOrNull { it.date.isAfter(currentDate) } ?: pendingDays.first()
    }

    fun allDesiredDaysComplete(
        selectedDaysOfWeek: Set<Int>,
        selectedShiftIds: Set<String>,
        bookedRangesByDate: Map<LocalDate, Set<String>>,
        today: LocalDate = LocalDate.now()
    ): Boolean {
        if (selectedDaysOfWeek.isEmpty()) return false
        val desiredShifts = TargetShift.normalizeSelectedIds(selectedShiftIds)
        if (desiredShifts.isEmpty()) return false
        return pendingTargets(selectedDaysOfWeek, desiredShifts, bookedRangesByDate, today).isEmpty()
    }
}
