package com.autoregistershift.util

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TargetDayHelperTest {
    // 2026-12-10 is Thursday (ISO 4 -> T5).
    private val thursdayDec10 = LocalDate.of(2026, 12, 10)

    @Test
    fun upcomingWeekdaysStartFromTodayAndMapVietnameseShortLabels() {
        val upcoming = TargetDayHelper.upcomingWeekdays(thursdayDec10)
        assertEquals(7, upcoming.size)
        assertEquals(listOf("T5", "T6", "T7", "CN", "T2", "T3", "T4"), upcoming.map { it.shortLabel })
        assertEquals(
            listOf("10/12", "11/12", "12/12", "13/12", "14/12", "15/12", "16/12"),
            upcoming.map { it.dayMonthLabel }
        )
        assertEquals(listOf(4, 5, 6, 7, 1, 2, 3), upcoming.map { it.dayOfWeekIso })
    }

    @Test
    fun upcomingSelectedDaysKeepChronologicalOrderStartingFromToday() {
        assertTrue(TargetDayHelper.upcomingSelectedDays(emptySet(), thursdayDec10).isEmpty())
        val selected = TargetDayHelper.upcomingSelectedDays(setOf(1, 2, 5), thursdayDec10)
        assertEquals(
            listOf(
                LocalDate.of(2026, 12, 11), // T6 (5)
                LocalDate.of(2026, 12, 14), // T2 (1)
                LocalDate.of(2026, 12, 15)  // T3 (2)
            ),
            selected.map { it.date }
        )
    }

    @Test
    fun formatCompactBookingLineShowsOnlyWeekdayDateAndTimeRange() {
        assertEquals(
            "T2 • 14/12 • 08:00–10:00",
            TargetDayHelper.formatCompactBookingLine("2026-12-14", 1, "8:00", "10:00")
        )
        assertEquals(
            "T2 • 14/12 • 22:00–24:00",
            TargetDayHelper.formatCompactBookingLine(LocalDate.of(2026, 12, 14), "22:00", "00:00")
        )
    }

    @Test
    fun parsesVietnameseAndEnglishTabLabelsAndRejectsConflicts() {
        assertEquals(1, TargetDayHelper.parseDayOfWeekIso("T2"))
        assertEquals(1, TargetDayHelper.parseDayOfWeekIso("Thứ 2"))
        assertEquals(1, TargetDayHelper.parseDayOfWeekIso("Thu 2"))
        assertEquals(1, TargetDayHelper.parseDayOfWeekIso("Th 2"))
        assertEquals(4, TargetDayHelper.parseDayOfWeekIso("Thu"))
        assertEquals(7, TargetDayHelper.parseDayOfWeekIso("CN"))
        assertEquals(7, TargetDayHelper.parseDayOfWeekIso("Chủ nhật"))
        assertNull(TargetDayHelper.parseDayOfWeekIso("T20"))

        assertEquals(LocalDate.of(2026, 12, 14), TargetDayHelper.parseTabDate("T2", thursdayDec10))
        assertEquals(LocalDate.of(2026, 12, 14), TargetDayHelper.parseTabDate("Thứ 2 • 14/12", thursdayDec10))
        assertEquals(LocalDate.of(2026, 12, 13), TargetDayHelper.parseTabDate("CN\n13/12", thursdayDec10))
        assertEquals(thursdayDec10, TargetDayHelper.parseTabDate("Hôm nay", thursdayDec10))
        assertEquals(thursdayDec10.plusDays(1), TargetDayHelper.parseTabDate("Ngày mai", thursdayDec10))
        assertEquals(LocalDate.of(2026, 12, 15), TargetDayHelper.parseTabDate("15/12", thursdayDec10))

        // Year-end rollover: Dec 30 + "T6 01/01" -> 2027-01-01 (Friday = T6).
        val dec30 = LocalDate.of(2026, 12, 30)
        assertEquals(LocalDate.of(2027, 1, 1), TargetDayHelper.parseTabDate("T6 01/01", dec30))

        // Conflicting weekday and date must be rejected.
        assertNull(TargetDayHelper.parseTabDate("T2 15/12", thursdayDec10))
        assertNull(TargetDayHelper.parseTabDate("Hôm nay 14/12", thursdayDec10))
        assertNull(TargetDayHelper.parseTabDate("2026-12-10 2026-12-11", thursdayDec10))
        assertEquals(thursdayDec10, TargetDayHelper.parseTabDate("Hôm nay 10/12", thursdayDec10))
        assertTrue(TargetDayHelper.matchesTabText("T2\n14/12", LocalDate.of(2026, 12, 14), thursdayDec10))
        assertFalse(TargetDayHelper.matchesTabText("T3\n15/12", LocalDate.of(2026, 12, 14), thursdayDec10))
    }
}
