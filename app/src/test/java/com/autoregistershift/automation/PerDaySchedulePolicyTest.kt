package com.autoregistershift.automation

import com.autoregistershift.automation.agents.PollingSniperAgent
import com.autoregistershift.model.AppSettings
import com.autoregistershift.model.ShiftInfo
import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class PerDaySchedulePolicyTest {
    private val monday = LocalDate.of(2026, 12, 14)
    private val tuesday = LocalDate.of(2026, 12, 15)
    private val settings = AppSettings(selectedDaysOfWeek = setOf(1, 2),
        selectedShiftIds = setOf("12:00-14:00"),
        selectedShiftIdsByDay = mapOf(1 to setOf("06:00-08:00"), 2 to setOf("08:00-10:00")))

    @Test fun actualGrabHeadingAndObservedCardZonePermitExactMatchOnly() {
        val date=LocalDate.of(2026,12,11)
        val s=AppSettings(selectedDaysOfWeek=setOf(5),selectedShiftIds=setOf("08:00-10:00"),selectedZoneIds=setOf("dn"))
        val expected=ShiftInfo(date.toString(),"08:00","10:00",content="Đà Nẵng_Khu 1")
        fun check(detail:String,zone:String?)=WrongShiftGuardPolicy.evaluatePreConfirm(s,expected,detail,emptyList(),date,
            today=LocalDate.of(2026,12,10),expectedZoneLabel="Đà Nẵng_Khu 1",knownZoneLabels=listOf("Đà Nẵng_Khu 1","Sơn Trà"),observedCardZone=zone)
        val detail="thứ sáu, 11 tháng 12\n08:00 - 10:00\nĐăng ký giờ làm"
        assertTrue(check(detail,"Đà Nẵng_Khu 1") is PreConfirmCheckResult.Allowed)
        assertTrue(check(detail,null) is PreConfirmCheckResult.Mismatch)
        assertTrue(check(detail+"\nKhu vực: Sơn Trà","Đà Nẵng_Khu 1") is PreConfirmCheckResult.Mismatch)
        assertTrue(check(detail+"\nKhu vực: Sơn Trà\nKhu vực: Đà Nẵng_Khu 1","Đà Nẵng_Khu 1") is PreConfirmCheckResult.Mismatch)
        assertTrue(check(detail.replace("08:00 - 10:00","10:00 - 12:00"),"Đà Nẵng_Khu 1") is PreConfirmCheckResult.Mismatch)
        assertTrue(check(detail.replace("11 tháng 12","12 tháng 12"),"Đà Nẵng_Khu 1") is PreConfirmCheckResult.Mismatch)
    }

    @Test fun actualCalendarDateControlsNormalAndFallbackMatchingAndCompletionKeys() {
        val agent = PollingSniperAgent(settings)
        val mondayA = ShiftInfo(monday.toString(), "06:00", "08:00", content = "Đăng ký")
        val tuesdayB = ShiftInfo(tuesday.toString(), "08:00", "10:00", content = "Đăng ký")
        assertTrue(agent.matches(mondayA, null))
        assertTrue(agent.matches(tuesdayB, null))
        assertFalse(agent.matches(mondayA.copy(date = tuesday.toString()), null))
        assertFalse(agent.matches(tuesdayB.copy(date = monday.toString()), null))
        assertFalse(agent.matches(mondayA.copy(date = ""), null, expectedDate = monday))
        assertFalse(agent.matches(tuesdayB, null, setOf(agent.completionKey(null, tuesdayB))))
        assertTrue(agent.matches(mondayA, null, setOf(agent.completionKey(null, tuesdayB))))
    }

    @Test fun pendingAndCompletionUseEachDaysOwnSetAndNeverCrossDayUnion() {
        val crossBooked = mapOf(monday to setOf("08:00-10:00"), tuesday to setOf("06:00-08:00"))
        assertEquals(listOf(monday, tuesday), DaySelectionPolicy.pendingTargets(settings, crossBooked, monday).map { it.date })
        val mondayBooked = mapOf(monday to setOf("06:00-08:00"))
        assertEquals(listOf(tuesday), DaySelectionPolicy.pendingTargets(settings, mondayBooked, monday).map { it.date })
        val both = mondayBooked + (tuesday to setOf("08:00-10:00"))
        assertTrue(DaySelectionPolicy.allDesiredDaysComplete(settings, both, monday))
        assertFalse(DaySelectionPolicy.allDesiredDaysComplete(settings, crossBooked, monday))
        val anyTuesday = settings.copy(selectedShiftIdsByDay = settings.selectedShiftIdsByDay + (2 to emptySet()))
        assertFalse(DaySelectionPolicy.allDesiredDaysComplete(anyTuesday, both, monday))
        assertEquals(listOf(tuesday), DaySelectionPolicy.pendingTargets(anyTuesday, both, monday).map { it.date })
    }

    @Test fun preAndPostConfirmRejectSameRangeOnOtherWeekdayEvenWhenClickedShiftMatches() {
        fun pre(date: LocalDate, start: String, end: String) = WrongShiftGuardPolicy.evaluatePreConfirm(
            settings, ShiftInfo(date.toString(), start, end, content = "Đăng ký"), "Chi tiết $start–$end Ngày $date",
            emptyList(), date, today = monday)
        assertTrue(pre(monday, "06:00", "08:00") is PreConfirmCheckResult.Allowed)
        assertTrue(pre(tuesday, "08:00", "10:00") is PreConfirmCheckResult.Allowed)
        assertTrue(pre(monday, "08:00", "10:00") is PreConfirmCheckResult.Mismatch)
        assertTrue(pre(tuesday, "06:00", "08:00") is PreConfirmCheckResult.Mismatch)
        assertTrue(WrongShiftGuardPolicy.isConfirmedWithinSelection(settings, monday, "06:00", "08:00"))
        assertFalse(WrongShiftGuardPolicy.isConfirmedWithinSelection(settings, monday, "08:00", "10:00"))
        assertFalse(WrongShiftGuardPolicy.isConfirmedWithinSelection(settings, tuesday, "06:00", "08:00"))
    }
}
