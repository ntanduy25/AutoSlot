package com.autoregistershift.automation

import com.autoregistershift.automation.agents.PollingSniperAgent
import com.autoregistershift.model.AppSettings
import com.autoregistershift.model.PeakHourZone
import com.autoregistershift.model.ShiftInfo
import com.autoregistershift.util.TargetDayHelper
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Wave2AutomationTest {
    private val settings = AppSettings()

    @Test
    fun passiveWatchPollIs200MsAndStartNowPolicyOnlyEnablesInScheduledWait() {
        assertEquals(200L, PassiveWatchPolicy.PASSIVE_SNAPSHOT_POLL_MS)
        assertEquals(30L, GestureController.DEFAULT_TAP_DURATION_MS)
        assertTrue(RunButtonPolicy.canStartNow(StateSnapshot(watchPhase = WatchPhase.SCHEDULED_WAIT)))
        assertFalse(RunButtonPolicy.canStartNow(StateSnapshot(watchPhase = WatchPhase.WATCHING)))
        assertFalse(RunButtonPolicy.canStartNow(StateSnapshot(watchPhase = WatchPhase.IDLE)))
    }

    @Test
    fun multiDaySequentialSchedulingAdvancesImmediatelyWhenCurrentDayCompletes() {
        // 2026-12-10 is Thursday (ISO 4). User selected Mon (1) and Tue (2) -> upcoming order is 2026-12-14 (T2) then 2026-12-15 (T3).
        val today = LocalDate.of(2026, 12, 10)
        val monday = LocalDate.of(2026, 12, 14)
        val tuesday = LocalDate.of(2026, 12, 15)
        val selectedDays = setOf(1, 2)
        val desiredShifts = setOf("08:00-10:00", "10:00-12:00")

        val initialPending = DaySelectionPolicy.pendingTargets(
            selectedDaysOfWeek = selectedDays,
            selectedShiftIds = desiredShifts,
            bookedRangesByDate = emptyMap(),
            today = today
        )
        assertEquals(listOf(monday, tuesday), initialPending.map { it.date })
        assertEquals("T2 • 14/12", DaySelectionPolicy.formatActiveDayLabel(initialPending.first()))
        assertFalse(DaySelectionPolicy.allDesiredDaysComplete(selectedDays, desiredShifts, emptyMap(), today))

        // Only 1 of 2 shifts booked on T2 -> T2 is not yet complete, next rotation goes to T3.
        val partialBooked = mapOf(monday to setOf("08:00-10:00"))
        assertFalse(DaySelectionPolicy.isDayComplete(monday, desiredShifts, partialBooked[monday].orEmpty()))
        val partialPending = DaySelectionPolicy.pendingTargets(selectedDays, desiredShifts, partialBooked, today)
        assertEquals(listOf(monday, tuesday), partialPending.map { it.date })
        assertEquals(tuesday, DaySelectionPolicy.nextTargetAfter(monday, partialPending)?.date)

        // All shifts for T2 are now booked -> T2 drops out of pending, immediately jumping to T3.
        val mondayComplete = mapOf(monday to setOf("08:00-10:00", "10:00-12:00"))
        assertTrue(DaySelectionPolicy.isDayComplete(monday, desiredShifts, mondayComplete[monday].orEmpty()))
        val remaining = DaySelectionPolicy.pendingTargets(selectedDays, desiredShifts, mondayComplete, today)
        assertEquals(listOf(tuesday), remaining.map { it.date })
        assertEquals(tuesday, DaySelectionPolicy.nextTargetAfter(monday, remaining)?.date)
        assertFalse(DaySelectionPolicy.allDesiredDaysComplete(selectedDays, desiredShifts, mondayComplete, today))

        // T3 also completed -> all desired days complete!
        val allComplete = mapOf(
            monday to setOf("08:00-10:00", "10:00-12:00"),
            tuesday to setOf("08:00-10:00", "10:00-12:00")
        )
        assertTrue(DaySelectionPolicy.allDesiredDaysComplete(selectedDays, desiredShifts, allComplete, today))
        assertTrue(DaySelectionPolicy.pendingTargets(selectedDays, desiredShifts, allComplete, today).isEmpty())
    }

    @Test
    fun staysOnCurrentDayUntilAllRequiredShiftsAreBookedEvenAcrossRefreshes() {
        val today = LocalDate.of(2026, 12, 10) // T5
        val tomorrow = today.plusDays(1)       // T6
        val perDay = mapOf(
            today.dayOfWeek.value to setOf("08:00-10:00", "10:00-12:00"),
            tomorrow.dayOfWeek.value to setOf("14:00-16:00")
        )
        val multiDaySettings = AppSettings(
            selectedDaysOfWeek = setOf(today.dayOfWeek.value, tomorrow.dayOfWeek.value),
            selectedShiftIdsByDay = perDay
        )

        val partialBooked = mapOf(today to setOf("08:00-10:00"))
        val pendingWhilePartial = DaySelectionPolicy.pendingTargets(
            settings = multiDaySettings,
            bookedRangesByDate = partialBooked,
            today = today
        )
        val stayOnToday = pendingWhilePartial.firstOrNull { it.date == today } ?: pendingWhilePartial.firstOrNull()
        assertEquals(today, stayOnToday?.date)

        val todayComplete = mapOf(today to setOf("08:00-10:00", "10:00-12:00"))
        val pendingAfterTodayComplete = DaySelectionPolicy.pendingTargets(
            settings = multiDaySettings,
            bookedRangesByDate = todayComplete,
            today = today
        )
        val nextDay = pendingAfterTodayComplete.firstOrNull { it.date == today } ?: pendingAfterTodayComplete.firstOrNull()
        assertEquals(tomorrow, nextDay?.date)
    }

    @Test
    fun multiDayWithEmptyShiftFilterKeepsDaysPendingAndRotatesCleanly() {
        val today = LocalDate.of(2026, 12, 10)
        val monday = LocalDate.of(2026, 12, 14)
        val tuesday = LocalDate.of(2026, 12, 15)
        val selectedDays = setOf(1, 2)

        val pending = DaySelectionPolicy.pendingTargets(
            selectedDaysOfWeek = selectedDays,
            selectedShiftIds = emptySet(),
            bookedRangesByDate = mapOf(monday to setOf("08:00-10:00")),
            today = today
        )
        assertEquals(listOf(monday, tuesday), pending.map { it.date })
        assertFalse(DaySelectionPolicy.allDesiredDaysComplete(selectedDays, emptySet(), mapOf(monday to setOf("08:00-10:00")), today))
        assertEquals(tuesday, DaySelectionPolicy.nextTargetAfter(monday, pending)?.date)
        assertEquals(monday, DaySelectionPolicy.nextTargetAfter(tuesday, pending)?.date)
    }

    @Test
    fun stolenAndTakenVietnameseAndEnglishMarkersAreDetectedWithoutBreakingOwnAcceptance() {
        val detector = RegistrationResultDetector()
        val stolenPhrases = listOf(
            "Đã có người nhận ca",
            "Ca làm việc này đã có người nhận hoặc không còn khả dụng.",
            "Rất tiếc, ca này đã bị lấy",
            "Ca không còn khả dụng",
            "Ca đã đóng",
            "Đã đủ số lượng tài xế",
            "Sorry, this shift is no longer available",
            "Shift has already been taken",
            "Slot sold out",
            "Shift unavailable",
            "This shift is full"
        )
        for (phrase in stolenPhrases) {
            assertEquals("Expected FULL for: $phrase", RegistrationResult.FULL, detector.detectText(phrase, settings))
        }

        // Short English tokens must use word boundaries and not match unrelated words.
        assertEquals(RegistrationResult.UNKNOWN, detector.detectText("Successfully mistakencard", settings))
        // Ambiguous own-acceptance phrasing remains UNKNOWN (AdversarialPolicyTest invariant).
        assertEquals(RegistrationResult.UNKNOWN, detector.detectText("Ca đã được nhận", settings))
    }

    @Test
    fun stolenShiftTrackerBlocksStaleCardWhileVisibleAndClearsImmediatelyOnceGone() {
        val tracker = StolenShiftTracker()
        val stolenId = "2026-12-14|08:00|10:00|zone1"
        val otherId = "2026-12-14|10:00|12:00|zone1"

        tracker.markStolen(stolenId)
        assertTrue(tracker.isStolenOnScreen(stolenId))

        // While card remains visible on screen, stay suppressed to avoid double-tap.
        tracker.retainVisible(setOf(stolenId, otherId))
        assertTrue(tracker.isStolenOnScreen(stolenId))

        // Card disappears from snapshot -> cooldown clears immediately.
        tracker.retainVisible(setOf(otherId))
        assertFalse(tracker.isStolenOnScreen(stolenId))

        // Another driver drops the same slot again -> immediately eligible!
        tracker.retainVisible(setOf(stolenId, otherId))
        assertFalse(tracker.isStolenOnScreen(stolenId))
    }

    @Test
    fun preConfirmGuardRejectsRangeOrDayMismatchAndAllowsMatchingShift() {
        val monday = LocalDate.of(2026, 12, 14) // ISO 1 (T2)
        val tuesday = LocalDate.of(2026, 12, 15) // ISO 2 (T3)
        val restricted = AppSettings(
            selectedShiftIds = setOf("08:00-10:00"),
            selectedDaysOfWeek = setOf(1) // Only T2
        )
        val expected = ShiftInfo(monday.toString(), "08:00", "10:00", content = "08:00-10:00")

        val ok = WrongShiftGuardPolicy.evaluatePreConfirm(
            settings = restricted,
            expectedShift = expected,
            detailScreenText = "Chi tiết 08:00 – 10:00 Ngày 14/12/2026",
            selectedDateLabels = listOf("T2 • 14/12"),
            activeTargetDate = monday,
            today = LocalDate.of(2026, 12, 10)
        )
        assertTrue(ok is PreConfirmCheckResult.Allowed)

        // List shifted mid-tap -> detail shows 10:00-12:00 instead of 08:00-10:00.
        val rangeMismatch = WrongShiftGuardPolicy.evaluatePreConfirm(
            settings = restricted,
            expectedShift = expected,
            detailScreenText = "Chi tiết 10:00 – 12:00 Ngày 14/12/2026",
            selectedDateLabels = listOf("T2 • 14/12"),
            activeTargetDate = monday,
            today = LocalDate.of(2026, 12, 10)
        )
        assertTrue(rangeMismatch is PreConfirmCheckResult.Mismatch)

        // Wrong day (T3 instead of T2).
        val dayMismatch = WrongShiftGuardPolicy.evaluatePreConfirm(
            settings = restricted,
            expectedShift = expected,
            detailScreenText = "Chi tiết 08:00 – 10:00 Ngày 15/12/2026",
            selectedDateLabels = listOf("T3 • 15/12"),
            activeTargetDate = tuesday,
            today = LocalDate.of(2026, 12, 10)
        )
        assertTrue(dayMismatch is PreConfirmCheckResult.Mismatch)
    }

    @Test
    fun postConfirmWrongShiftAlertAndCancelSafetyVerifyExactTargetMatch() {
        val monday = LocalDate.of(2026, 12, 14) // T2
        val tuesday = LocalDate.of(2026, 12, 15) // T3
        val restricted = AppSettings(
            selectedShiftIds = setOf("08:00-10:00"),
            selectedDaysOfWeek = setOf(1),
            autoCancelWrongShift = false
        )

        assertTrue(WrongShiftGuardPolicy.isConfirmedWithinSelection(restricted, monday, "08:00", "10:00"))
        assertFalse(WrongShiftGuardPolicy.isConfirmedWithinSelection(restricted, tuesday, "08:00", "10:00"))
        assertFalse(WrongShiftGuardPolicy.isConfirmedWithinSelection(restricted, monday, "10:00", "12:00"))

        val alert = WrongShiftGuardPolicy.toAlert(tuesday, "10:00", "12:00", recordId = "2026-12-15|10:00-12:00")
        assertEquals("T3 • 15/12 • 10:00–12:00", alert.displayLine)
        assertEquals(TargetDayHelper.formatCompactBookingLine(tuesday, "10:00", "12:00"), alert.displayLine)

        // Cancel safety rejects any detail screen that does not match EXACT target date + range.
        assertTrue(
            CancelShiftSafetyPolicy.detailMatchesTarget(
                detailText = "Chi tiết 10:00 – 12:00 15/12/2026 Đã đăng ký Hủy ca",
                targetDate = tuesday,
                canonicalRangeId = "10:00-12:00",
                targetZone = "Sơn Trà",
                detailLabels = listOf("Khu vực: Sơn Trà"),
                selectedDateLabels = listOf("15/12/2026"),
                today = LocalDate.of(2026, 12, 10)
            )
        )
        assertFalse(
            CancelShiftSafetyPolicy.detailMatchesTarget(
                detailText = "Chi tiết 08:00 – 10:00 15/12/2026 Đã đăng ký Hủy ca",
                targetDate = tuesday,
                canonicalRangeId = "10:00-12:00",
                targetZone = "Sơn Trà",
                detailLabels = listOf("Khu vực: Sơn Trà"),
                selectedDateLabels = listOf("15/12/2026"),
                today = LocalDate.of(2026, 12, 10)
            )
        )
        assertFalse(
            CancelShiftSafetyPolicy.detailMatchesTarget(
                detailText = "Chi tiết 10:00 – 12:00 14/12/2026 Đã đăng ký Hủy ca",
                targetDate = tuesday,
                canonicalRangeId = "10:00-12:00",
                targetZone = "Sơn Trà",
                detailLabels = listOf("Khu vực: Sơn Trà"),
                selectedDateLabels = listOf("14/12/2026"),
                today = LocalDate.of(2026, 12, 10)
            )
        )
        // When tab switch wasn't confirmed (requireConfirmedDate=true), missing date labels must fail closed.
        assertFalse(
            CancelShiftSafetyPolicy.detailMatchesTarget(
                detailText = "Chi tiết 10:00 – 12:00 Đã đăng ký Hủy ca",
                targetDate = tuesday,
                canonicalRangeId = "10:00-12:00",
                targetZone = "Sơn Trà",
                detailLabels = listOf("Khu vực: Sơn Trà"),
                selectedDateLabels = emptyList(),
                today = LocalDate.of(2026, 12, 10),
                requireConfirmedDate = true
            )
        )
        assertTrue(
            CancelShiftSafetyPolicy.detailMatchesTarget(
                detailText = "Chi tiết 10:00 – 12:00 15/12/2026 Đã đăng ký Hủy ca",
                targetDate = tuesday,
                canonicalRangeId = "10:00-12:00",
                targetZone = "Sơn Trà",
                detailLabels = listOf("Khu vực: Sơn Trà"),
                selectedDateLabels = emptyList(),
                today = LocalDate.of(2026, 12, 10),
                requireConfirmedDate = true
            )
        )
    }

    @Test
    fun malformedNonEmptySelectedShiftIdsNeverWidenToAllShifts() {
        val zone = PeakHourZone("z1", "live.app", "Hải Châu", 1L)
        val malformed = AppSettings(
            targetPackage = "live.app",
            selectedShiftIds = setOf("invalid-slot"),
            selectedZoneIds = setOf(zone.id)
        )
        val agent = PollingSniperAgent(malformed)
        assertFalse(agent.matches(ShiftInfo("2026-12-14", "08:00", "10:00", content = "Còn chỗ"), zone))
    }

    @Test
    fun pollingSniperRespectsDayOfWeekFilterWhenNonEmpty() {
        val zone = PeakHourZone("z1", "live.app", "Hải Châu", 1L)
        val mondaySettings = AppSettings(
            targetPackage = "live.app",
            selectedShiftIds = emptySet(), // ANY shift
            selectedDaysOfWeek = setOf(1), // Only T2
            selectedZoneIds = setOf(zone.id)
        )
        val agent = PollingSniperAgent(mondaySettings)
        assertTrue(agent.matches(ShiftInfo("2026-12-14", "14:00", "16:00", content = "Còn chỗ"), zone))
        assertFalse(agent.matches(ShiftInfo("2026-12-15", "14:00", "16:00", content = "Còn chỗ"), zone))
        assertNotNull(StateSnapshot().copy(scheduledStartEpochMs = 123L).scheduledStartEpochMs)
        assertNull(StateSnapshot().wrongShiftAlert)
    }
}
