package com.autoregistershift.service.overlay

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Test

class OverlayCalendarPolicyTest {
    @Test fun thursdayStartOffersTodayThenFridaySaturdaySundayDespiteMondayEditorOrder() {
        val editorDays = (1..7).map { DayChipUiModel(it, "D$it", "date$it", false) }
        assertEquals(listOf(4, 5, 6, 7), scheduledOverlayOptions(editorDays, LocalDate.of(2026, 12, 10)).map { it.dayOfWeekIso })
    }
    @Test fun sundayStartWrapsForwardIntoNextWeek() {
        val editorDays = (1..7).map { DayChipUiModel(it, "D$it", "date$it", false) }
        assertEquals(listOf(7, 1, 2, 3), scheduledOverlayOptions(editorDays, LocalDate.of(2026, 12, 13)).map { it.dayOfWeekIso })
    }
}
