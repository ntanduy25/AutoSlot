package com.autoregistershift.automation

import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class FallbackShiftPolicyTest {
    private val reference = LocalDate.of(2026, 11, 15)
    private fun resolve(fragments: List<String>, selected: List<String> = emptyList(), screen: String = fragments.joinToString(" ")) =
        FallbackShiftPolicy.resolve(fragments, screen, selected, reference)

    @Test fun grabTabWithoutSelectedAccessibilityFlagUsesConfirmedNavigationDate() {
        val tomorrow = reference.plusDays(1)
        val card = FallbackShiftPolicy.resolve(listOf("08:00 - 10:00"),
            "Th 6 16 Th 7 17 Giờ vàng Đà Nẵng_Khu 1 08:00 - 10:00", emptyList(), reference, tomorrow)
        assertEquals(tomorrow.toString(), card!!.date)
        assertNull(FallbackShiftPolicy.resolve(listOf("08:00 - 10:00"), "08:00 - 10:00",
            listOf("17/11"), reference, tomorrow))
    }

    @Test fun splitTimesUseSelectedCalendarDate() {
        val shift = resolve(listOf("17:00", "21:00"), listOf("16/11"))!!
        assertEquals("2026-11-16", shift.date)
        assertEquals("17:00", shift.startTime)
        assertEquals("21:00", shift.endTime)
    }

    @Test fun repeatedDescriptionWithinOneNodeDoesNotBecomeZeroLengthShift() {
        val shift = resolve(listOf("17:00-21:00 17:00-21:00 Khu A"))!!
        assertEquals("17:00", shift.startTime)
        assertEquals("21:00", shift.endTime)
    }

    @Test fun multipleRowsCannotBecomeOneFallbackEvenWhenTimesAreEqual() {
        assertNull(resolve(listOf("07:00-11:00", "17:00-21:00")))
        assertNull(resolve(listOf("17:00-21:00 Khu A", "17:00-21:00 Khu B")))
        assertNull(resolve(listOf("17:00", "21:00", "17:00", "21:00")))
        assertNull(resolve(listOf("17:00")))
    }

    @Test fun conflictingOrInvalidDatesFailClosed() {
        assertNull(resolve(listOf("17:00-21:00"), listOf("16/11", "17/11")))
        assertNull(resolve(listOf("Ngày 16/11 17:00-21:00"), listOf("17/11")))
        assertNull(resolve(listOf("Ngày 31/02/2026 17:00-21:00")))
        assertNull(resolve(listOf("17:00-21:00"), listOf("31/02")))
    }

    @Test fun explicitScreenDateWorksWithoutASelectedTab() {
        assertEquals("2026-11-16", resolve(listOf("17:00", "21:00"),
            screen = "Ngày 16/11/2026 Khu A 17:00-21:00")!!.date)
        assertNull(resolve(listOf("17:00", "21:00"),
            screen = "Ngày 16/11/2026 Ngày 17/11/2026 Khu A 17:00-21:00"))
    }

    @Test fun selectedDateCanCoexistWithOtherUnselectedCalendarTabs() {
        assertEquals("2026-11-16", resolve(listOf("17:00-21:00"), listOf("16/11"),
            "Ngày 15/11 Ngày 16/11 Ngày 17/11 17:00-21:00 Khu A")!!.date)
    }
}
