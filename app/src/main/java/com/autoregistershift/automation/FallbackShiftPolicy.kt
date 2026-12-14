package com.autoregistershift.automation

import com.autoregistershift.model.ShiftInfo
import com.autoregistershift.util.ShiftDateParser
import java.time.LocalDate

/** Coordinate selection needs one identifiable shift before it may update history. */
internal object FallbackShiftPolicy {
    fun resolve(
        rangeFragments: List<String>,
        screenText: String,
        selectedDateLabels: List<String>,
        referenceDate: LocalDate,
        confirmedDate: LocalDate? = null
    ): ShiftInfo? {
        val range = SlotRangePolicy.fallbackRange(rangeFragments) ?: return null
        val rangeText = rangeFragments.joinToString(" ")
        val cardDate = ShiftDateParser.parse(rangeText, referenceDate)
        if (cardDate == null && ShiftDateParser.hasCalendarLabel(rangeText)) return null
        val dates = selectedDateLabels.mapNotNull { label ->
            val parsed = ShiftDateParser.parseSelectedDate(label, referenceDate)
            if (parsed == null && ShiftDateParser.hasSelectedCalendarLabel(label)) return null
            parsed
        }.distinct()
        if (dates.size > 1) return null
        val selectedDate = dates.singleOrNull()
        if (selectedDate != null && confirmedDate != null && selectedDate != confirmedDate) return null
        if (cardDate != null && confirmedDate != null && cardDate != confirmedDate) return null
        if (cardDate != null && selectedDate != null && cardDate != selectedDate) return null
        val date = cardDate ?: selectedDate ?: confirmedDate ?: run {
            val screenDate = ShiftDateParser.parse(screenText, referenceDate)
            if (screenDate == null && ShiftDateParser.hasCalendarLabel(screenText)) return null
            screenDate ?: referenceDate
        }
        return ShiftInfo(date.toString(), range.first, range.second, content = screenText)
    }
}
