package com.autoregistershift.util

import com.autoregistershift.automation.AntiDetectionPolicy
import com.autoregistershift.automation.AutomationStopToken
import com.autoregistershift.automation.ContinuousRunPolicy
import com.autoregistershift.automation.ScanBudgetPolicy
import com.autoregistershift.automation.DuplicateGuard
import com.autoregistershift.automation.RegistrationAcknowledgementPolicy
import com.autoregistershift.automation.RefreshContentSettlePolicy
import com.autoregistershift.automation.RefreshCadencePolicy
import com.autoregistershift.automation.RefreshWakePolicy
import com.autoregistershift.automation.RetryPolicy
import com.autoregistershift.model.ShiftAttemptStatus
import com.autoregistershift.model.ShiftHistoryEntry
import com.autoregistershift.model.ShiftInfo
import com.autoregistershift.model.CoordinatePoint
import com.autoregistershift.model.AppSettings
import com.autoregistershift.model.TargetShift
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CoreUtilityTest {
    @Test
    fun convertsRatioAndClampsValues() {
        assertEquals(540, CoordinateConverter.toReal(.5f, 1080))
        assertEquals(0, CoordinateConverter.toReal(-1f, 1080))
        assertEquals(1080, CoordinateConverter.toReal(2f, 1080))
        assertEquals(.5f, CoordinateConverter.toRatio(960f, 1920), .0001f)
    }

    @Test
    fun detectsValid24HourTimesIncludingSingleDigitHoursAnd2400() {
        assertEquals(listOf("07:05", "23:59"), TimeRegex.findAll("Ca 07:05–23:59"))
        assertEquals(listOf("06:00", "08:00"), TimeRegex.findAll("6:00-8:00"))
        assertEquals(listOf("22:00", "24:00"), TimeRegex.findAll("22:00–24:00"))
        assertEquals(listOf("22:00", "00:00"), TimeRegex.findAll("22:00—00:00"))
        assertEquals(listOf("09:30"), TimeRegex.findAll("Thời gian:9:30"))
        assertTrue(TimeRegex.findAll("24:01 25:00 12:60 123:00 06:005 12:30:45 v6:00").isEmpty())
    }

    @Test
    fun normalizesTimeRangesIncludingMidnightEndAndUnicodeDashes() {
        assertEquals("06:00" to "08:00", TimeRegex.parseRange("6:00-8:00"))
        assertEquals("06:00" to "08:00", TimeRegex.parseRange(" 06:00 – 08:00 "))
        assertEquals("22:00" to "24:00", TimeRegex.parseRange("22:00-24:00"))
        assertEquals("22:00" to "24:00", TimeRegex.parseRange("22:00-00:00"))
        assertEquals("22:00" to "24:00", TimeRegex.parseRange("22:00–24:00"))
        assertEquals("22:00" to "24:00", TimeRegex.parseRange("22:00—00:00"))
        assertEquals("22:00" to "24:00", TimeRegex.parseRange("22:00 - 0:00"))
        assertEquals("00:00" to "02:00", TimeRegex.parseRange("00:00-02:00"))
        assertEquals(listOf("06:00" to "08:00", "22:00" to "24:00"), TimeRegex.findAllRanges("6:00–8:00 / 22:00-00:00"))
        assertEquals(1440, TimeRegex.toMinutes("24:00"))
        assertEquals(1440, TimeRegex.toMinutes("00:00", allowMidnightEnd = true))
        assertEquals(0, TimeRegex.toMinutes("00:00", allowMidnightEnd = false))
        assertEquals("24:00", TimeRegex.formatMinutes(1440))
        assertNull(TimeRegex.formatMinutes(1441))
        assertNull(TimeRegex.normalizeRange("24:00", "02:00"))
        assertNull(TimeRegex.normalizeRange("08:00", "08:00"))
        assertNull(TimeRegex.normalizeRange("10:00", "08:00"))
        assertNull(TimeRegex.normalizeRange("22:00", "01:00"))
        assertNull(TimeRegex.normalizeRange("00:00", "00:00"))
    }

    @Test
    fun targetShiftDefinesNineContiguousTwoHourSlots() {
        val expectedIds = listOf(
            "06:00-08:00", "08:00-10:00", "10:00-12:00",
            "12:00-14:00", "14:00-16:00", "16:00-18:00",
            "18:00-20:00", "20:00-22:00", "22:00-24:00"
        )
        assertEquals(expectedIds, TargetShift.entries.map { it.id })
        assertEquals(expectedIds.toSet(), TargetShift.allIds)
        TargetShift.entries.forEachIndexed { index, shift ->
            assertEquals(360 + index * 120, shift.startMinutes)
            assertEquals(480 + index * 120, shift.endMinutes)
            assertEquals(shift, TargetShift.fromId(shift.id))
            assertEquals(shift, TargetShift.fromRange(shift.startTime, shift.endTime))
            assertEquals(shift, TargetShift.fromMinutes(shift.startMinutes, shift.endMinutes))
        }
        assertEquals(TargetShift.SLOT_06_08, TargetShift.fromId("6:00-8:00"))
        assertEquals(TargetShift.SLOT_22_24, TargetShift.fromId("22:00-00:00"))
        assertEquals(TargetShift.SLOT_22_24, TargetShift.fromId("22:00–24:00"))
        assertEquals(TargetShift.SLOT_22_24, TargetShift.fromRange("22:00", "00:00"))
        assertTrue(TargetShift.SLOT_22_24.matchesRange("22:00", "00:00"))
        assertTrue(TargetShift.SLOT_06_08.matchesRange("6:00", "8:00"))
        assertFalse(TargetShift.SLOT_06_08.matchesRange("08:00", "10:00"))
        assertNull(TargetShift.fromId("06:00-10:00"))
        assertNull(TargetShift.fromId("07:00-10:00"))
        assertNull(TargetShift.fromId("07:00-14:00"))
    }

    @Test
    fun duplicateGuardHonorsCooldownAndPermanentSuccess() {
        val entries = listOf(
            ShiftHistoryEntry("A", ShiftAttemptStatus.ERROR, 10_000),
            ShiftHistoryEntry("B", ShiftAttemptStatus.SUCCESS, 1_000),
            ShiftHistoryEntry("FULL", ShiftAttemptStatus.FULL, 1_000)
        )
        assertTrue(DuplicateGuard.shouldSkip(entries, "A", 30_000, 20_000))
        assertFalse(DuplicateGuard.shouldSkip(entries, "A", 30_000, 50_001))
        assertTrue(DuplicateGuard.shouldSkip(entries, "B", 30_000, 99_999))
        assertTrue(DuplicateGuard.shouldSkip(entries, "FULL", 30_000, 99_999))
        assertFalse(DuplicateGuard.shouldSkip(entries, "C", 30_000, 20_000))
    }

    @Test
    fun retryStopsAtConfiguredMaximum() {
        val retry = RetryPolicy(3)
        assertTrue(retry.recordRetry())
        assertTrue(retry.recordRetry())
        assertTrue(retry.recordRetry())
        assertFalse(retry.recordRetry())
        assertEquals(3, retry.retryCount)
    }

    @Test
    fun registrationClickRetryWaitsForAcknowledgementAndNeverSpams() {
        val retry = RegistrationAcknowledgementPolicy(maximumRetries = 5)
        retry.recordInitialClick(1_000)

        assertEquals(2, retry.maximumRetries)
        assertFalse(retry.shouldRetry(1_349, registerButtonVisible = true, loading = false))
        assertFalse(retry.shouldRetry(1_400, registerButtonVisible = true, loading = true))
        assertFalse(retry.shouldRetry(1_400, registerButtonVisible = false, loading = false))

        assertTrue(retry.shouldRetry(1_350, registerButtonVisible = true, loading = false))
        assertTrue(retry.recordRetry(1_350))
        assertFalse(retry.shouldRetry(1_799, registerButtonVisible = true, loading = false))

        assertTrue(retry.shouldRetry(1_800, registerButtonVisible = true, loading = false))
        assertTrue(retry.recordRetry(1_800))
        assertFalse(retry.shouldRetry(4_000, registerButtonVisible = true, loading = false))
        assertFalse(retry.recordRetry(4_000))
    }

    @Test
    fun emergencyStopIsImmediateAndIdempotent() {
        val token = AutomationStopToken()
        assertTrue(token.isActive)
        token.stop()
        token.stop()
        assertFalse(token.isActive)
    }

    @Test
    fun continuousModeIgnoresRuntimeAndRegistrationLimits() {
        assertFalse(ContinuousRunPolicy.maximumRunReached(true, 10_000_000, 1))
        assertFalse(ContinuousRunPolicy.maximumRegistrationsReached(true, 999, 1))
        assertFalse(ContinuousRunPolicy.shouldStopForUnknownScreen(true, 999, 5))

        assertTrue(ContinuousRunPolicy.maximumRunReached(false, 60_000, 1))
        assertTrue(ContinuousRunPolicy.maximumRegistrationsReached(false, 2, 2))
        assertTrue(ContinuousRunPolicy.shouldStopForUnknownScreen(false, 5, 5))
    }

    @Test
    fun aSecondDistinctShiftIsNotBlockedByFirstShiftSuccess() {
        val entries = listOf(
            ShiftHistoryEntry("2026-07-31|10:00|14:00|Khu 1", ShiftAttemptStatus.SUCCESS, 1_000)
        )
        assertFalse(
            DuplicateGuard.shouldSkip(
                entries,
                "2026-07-31|14:00|17:00|Khu 1",
                30_000,
                2_000
            )
        )
    }

    @Test
    fun defaultRegisterPointMatchesBottomButtonInRealScreen() {
        val register = CoordinatePoint.defaults.first { it.id == "register" }
        assertEquals(.50f, register.xRatio, .0001f)
        assertEquals(.91f, register.yRatio, .0001f)
        assertTrue(register.enabled)
    }

    @Test
    fun defaultTimingUsesOneSecondCeilingAndFastSlotHandling() {
        val timing = AppSettings()
        assertEquals(1_000L, timing.refreshIntervalMs)
        assertEquals(100L, timing.waitAfterSwipeMs)
        assertEquals(80, timing.maxRefreshesPerMinute)
        assertEquals(60L, timing.clickDebounceMs)
        assertEquals(120L, timing.refreshSwipeDurationMs)
        assertTrue(timing.passiveWatchMode)
        assertEquals(2, timing.minRefreshIntervalMinutes)
        assertEquals(5, timing.maxRefreshIntervalMinutes)
        assertEquals(120_000L, timing.minRefreshIntervalMs)
        assertEquals(300_000L, timing.maxRefreshIntervalMs)
        assertEquals("com.grabtaxi.driver2", timing.targetPackage)
    }

    @Test
    fun refreshWaitOnlyWakesForAvailableSlotInTargetSchedule() {
        assertTrue(RefreshWakePolicy.shouldWake(true, true, true, false, true))
        assertFalse(RefreshWakePolicy.shouldWake(false, true, true, false, true))
        assertFalse(RefreshWakePolicy.shouldWake(true, false, true, false, true))
        assertFalse(RefreshWakePolicy.shouldWake(true, true, true, true, true))
        assertFalse(RefreshWakePolicy.shouldWake(true, true, true, false, false))
    }

    @Test
    fun refreshCadenceIncludesSwipeAndDataWaitInsideHalfSecond() {
        assertEquals(500L, RefreshCadencePolicy.remainingWaitMs(10_000, 0, 500))
        assertEquals(280L, RefreshCadencePolicy.remainingWaitMs(10_220, 10_000, 500))
        assertEquals(0L, RefreshCadencePolicy.remainingWaitMs(10_501, 10_000, 500))
    }

    @Test
    fun refreshSettlePolicyIsFastForSlotsButWaitsForLoadingAndEventBursts() {
        val policy = RefreshContentSettlePolicy(minimumWaitMs = 300)

        assertFalse(
            policy.isReady(200, loading = true, contentChanged = true, quietForMs = 200, priorityContentVisible = true)
        )
        assertFalse(
            policy.isReady(20, loading = false, contentChanged = true, quietForMs = 100, priorityContentVisible = true)
        )
        assertTrue(
            policy.isReady(30, loading = false, contentChanged = true, quietForMs = 20, priorityContentVisible = true)
        )
        assertTrue(
            policy.isReady(30, loading = false, contentChanged = false, quietForMs = 0, priorityContentVisible = true)
        )
        assertFalse(
            policy.isReady(300, loading = false, contentChanged = true, quietForMs = 10, priorityContentVisible = false)
        )
        assertTrue(
            policy.isReady(300, loading = false, contentChanged = false, quietForMs = 0, priorityContentVisible = false)
        )
    }

    @Test
    fun scanCycleNeverExceedsChosenInterval() {
        val chosen = 600L
        assertEquals(600L, ScanBudgetPolicy.jitteredIntervalMs(chosen, 0.0))
        assertEquals(400L, ScanBudgetPolicy.jitteredIntervalMs(chosen, 1.0))

        for (sample in listOf(0.0, .25, .5, .99, 1.0)) {
            val plan = ScanBudgetPolicy.plan(chosen, 120, 100, sample)
            assertTrue(plan.totalMs <= chosen)
            assertEquals(plan.totalMs, plan.swipeDurationMs + plan.loadTimeoutMs)
            assertTrue(plan.swipeDurationMs + plan.settleMs <= plan.totalMs)
        }
    }

    @Test
    fun shortScanCycleShrinksSwipeAndSettleToFitBudget() {
        val plan = ScanBudgetPolicy.plan(
            configuredIntervalMs = 150,
            requestedSwipeMs = 400,
            requestedSettleMs = 500,
            sample = 0.0
        )
        assertEquals(150L, plan.totalMs)
        assertEquals(60L, plan.swipeDurationMs)
        assertTrue(plan.settleMs + plan.swipeDurationMs <= plan.totalMs)
    }

    @Test
    fun boundedVariationStaysInsideAllowedRange() {
        assertEquals(0f, AntiDetectionPolicy.offsetPx(20f, .5), .0001f)
        assertTrue(kotlin.math.abs(AntiDetectionPolicy.offsetPx(20f, 1.0)) <= 20f)
        assertTrue(kotlin.math.abs(AntiDetectionPolicy.offsetPx(20f, 0.0)) <= 20f)
        assertTrue(AntiDetectionPolicy.durationMs(120, 1.0) in 1..120)
        assertTrue(
            ScanBudgetPolicy.refreshesPerMinute(300) >=
                (60_000L / ScanBudgetPolicy.jitteredIntervalMs(300, 1.0)).toInt()
        )
    }

    @Test
    fun shiftIdentityStaysStableWhenRemainingSeatCountChanges() {
        val first = ShiftInfo(
            date = "2026-11-13",
            startTime = "17:00",
            endTime = "21:00",
            content = "17:00–21:00 • Khu 1 • còn 3 chỗ"
        )
        val second = first.copy(content = "17:00–21:00 • Khu 1 • còn 1 chỗ")
        assertEquals(first.identifier, second.identifier)
        assertTrue(
            DuplicateGuard.shouldSkip(
                listOf(ShiftHistoryEntry(first.identifier, ShiftAttemptStatus.SUCCESS, 1_000)),
                second.identifier,
                30_000,
                2_000
            )
        )
    }

    @Test
    fun differentAreasWithSameHoursKeepDistinctIdentity() {
        val khuA = ShiftInfo("2026-11-13", "17:00", "21:00", content = "Khu A")
        val khuB = ShiftInfo("2026-11-13", "17:00", "21:00", content = "Khu B")
        assertTrue(khuA.identifier != khuB.identifier)

        val khu1 = ShiftInfo("2026-11-13", "17:00", "21:00", content = "Khu 1")
        val khu2 = ShiftInfo("2026-11-13", "17:00", "21:00", content = "Khu 2")
        assertTrue(khu1.identifier != khu2.identifier)
    }

    @Test
    fun midnightAndSingleDigitShiftRepresentationsShareStableIdentity() {
        val midnightZero = ShiftInfo("2026-11-13", "22:00", "00:00", content = "22:00–00:00 • Khu 1 • còn 3 chỗ")
        val midnight24 = ShiftInfo("2026-11-13", "22:00", "24:00", content = "22:00 - 24:00 • Khu 1 • còn 1 chỗ")
        assertEquals("22:00-24:00", midnightZero.canonicalRangeId)
        assertEquals(TargetShift.SLOT_22_24, midnightZero.targetShift)
        assertEquals(midnightZero.identifier, midnight24.identifier)

        val singleDigit = ShiftInfo("2026-11-13", "6:00", "8:00", content = "6:00—8:00 • Khu 1")
        val padded = ShiftInfo("2026-11-13", "06:00", "08:00", content = "06:00-08:00 • Khu 1")
        assertEquals("06:00-08:00", singleDigit.canonicalRangeId)
        assertEquals(TargetShift.SLOT_06_08, singleDigit.targetShift)
        assertEquals(singleDigit.identifier, padded.identifier)

        assertEquals("22:00-24:00", ShiftTextNormalizer.normalizeDashes("22:00–24:00"))
        assertEquals("22:00-00:00", ShiftTextNormalizer.normalizeDashes("22:00—00:00"))
    }
}
