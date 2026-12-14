package com.autoregistershift.util

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class ShiftDateParserTest {
    private val reference = LocalDate.of(2026, 11, 15)

    @Test fun readsActualGrabVietnameseHeadingAndRejectsConflicts() {
        val reference = LocalDate.of(2026,12,10)
        assertEquals(LocalDate.of(2026,12,11),ShiftDateParser.parse("thứ sáu, 11 tháng 12",reference))
        assertEquals(LocalDate.of(2027,1,2),ShiftDateParser.parse("thứ bảy, 2 tháng 1 năm 2027",reference))
        assertNull(ShiftDateParser.parse("31 tháng 2",reference))
        assertNull(ShiftDateParser.parse("11 tháng 12 Ngày 12/12",reference))
    }

    @Test
    fun readsExplicitCalendarDatesAndRelativeLabels() {
        assertEquals(LocalDate.of(2026, 11, 16), ShiftDateParser.parse("Ngày 16/11/2026 17:00-21:00", reference))
        assertEquals(LocalDate.of(2026, 11, 16), ShiftDateParser.parse("2026-11-16 Khu 1", reference))
        assertEquals(LocalDate.of(2026, 11, 16), ShiftDateParser.parse("Ngày 16/11 Khu 1", reference))
        assertEquals(reference, ShiftDateParser.parse("Hôm nay", reference))
        assertEquals(reference.plusDays(1), ShiftDateParser.parse("Ngày mai", reference))
    }

    @Test
    fun rejectsAmbiguousMultipleDatesAndInvalidDates() {
        assertNull(ShiftDateParser.parse("Ngày 31/02/2026", reference))
        assertNull(ShiftDateParser.parse("Ngày 29/02/2025", reference))
        assertNull(ShiftDateParser.parse("2026-11-16 2026-11-17", reference))
        assertNull(ShiftDateParser.parse("Hôm nay Ngày mai", reference))
        assertNull(ShiftDateParser.parse("Ngày mai 2026-11-17", reference))
        assertEquals(LocalDate.of(2024, 2, 29), ShiftDateParser.parse("29/02/2024", reference))
    }

    @Test
    fun neverReadsCapacityCountsOrNumericAddressesAsCalendarDates() {
        assertNull(ShiftDateParser.parse("3/20 chỗ", reference))
        assertNull(ShiftDateParser.parse("Khu 3/11", reference))
        assertNull(ShiftDateParser.parse("16/11", reference))
        assertNull(ShiftDateParser.parse("Đường 1232026-11-16", reference))
    }

    @Test
    fun unicodeCaseInVisibleDateLabelsDoesNotChangeTheDate() {
        assertEquals(reference, ShiftDateParser.parse("HÔM NAY", reference))
        assertEquals(reference.plusDays(1), ShiftDateParser.parse("NGÀY MAI", reference))
        assertEquals(reference.plusDays(1), ShiftDateParser.parse("NGÀY 16/11", reference))
    }
    @Test
    fun selectedCalendarLabelCanUseBareDayAndMonthOnly() {
        assertEquals(reference.plusDays(1), ShiftDateParser.parseSelectedDate("16/11", reference))
        assertEquals(reference.plusDays(1), ShiftDateParser.parseSelectedDate(" 16/11 ", reference))
        assertEquals(reference.plusDays(1), ShiftDateParser.parseSelectedDate("Ngày mai", reference))
        assertEquals(LocalDate.of(2027, 11, 16), ShiftDateParser.parseSelectedDate("16/11/2027", reference))
        assertNull(ShiftDateParser.parseSelectedDate("31/02", reference))
        assertNull(ShiftDateParser.parseSelectedDate("3/20 chỗ", reference))
        assertNull(ShiftDateParser.parseSelectedDate("Khu 3/11", reference))
        assertNull(ShiftDateParser.parseSelectedDate("16/11 17/11", reference))
        assertNull(ShiftDateParser.parse("16/11", reference))
    }
    @Test
    fun handlesYearBoundaryAndRepeatedEquivalentLabels() {
        assertEquals(LocalDate.of(2027, 1, 1), ShiftDateParser.parse("Ngày mai", LocalDate.of(2026, 12, 31)))
        assertEquals(reference.plusDays(1), ShiftDateParser.parse("Ngày mai 16/11/2026", reference))
        assertEquals(reference, ShiftDateParser.parse("Hôm nay 2026-11-15", reference))
    }

    @Test
    fun parsesStartDateAlongsideMidnightEndAndSingleDigitTwoHourRanges() {
        val expected = LocalDate.of(2026, 11, 16)
        assertEquals(expected, ShiftDateParser.parse("Ngày 16/11/2026 22:00-24:00", reference))
        assertEquals(expected, ShiftDateParser.parse("Ngày 16/11/2026 22:00–00:00", reference))
        assertEquals(expected, ShiftDateParser.parse("2026-11-16 22:00—00:00", reference))
        assertEquals(expected, ShiftDateParser.parse("Ngày 16/11 6:00-8:00", reference))
        assertEquals(expected, ShiftDateParser.parse("16/11/2026 6:00–8:00", reference))
        for (bareRange in listOf("22:00-24:00", "22:00–00:00", "6:00-8:00")) {
            assertNull(bareRange, ShiftDateParser.parse(bareRange, reference))
            assertFalse(bareRange, ShiftDateParser.hasCalendarLabel(bareRange))
        }
    }
}
