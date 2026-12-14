package com.autoregistershift.ui

import com.autoregistershift.automation.WatchPhase
import com.autoregistershift.model.AppSettings
import com.autoregistershift.model.PeakHourZone
import com.autoregistershift.model.TargetShift
import com.autoregistershift.model.normalized
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.*
import org.junit.Test

class BookingPreferencesTest {
    @Test fun shiftIdsMatchTheNineTwoHourWindowsCovering0600To2400() {
        val expected = listOf(
            "06:00-08:00",
            "08:00-10:00",
            "10:00-12:00",
            "12:00-14:00",
            "14:00-16:00",
            "16:00-18:00",
            "18:00-20:00",
            "20:00-22:00",
            "22:00-24:00"
        )
        assertEquals(expected, TargetShift.entries.map { it.id })
        assertEquals(expected.toSet(), TargetShift.allIds)
        TargetShift.entries.forEach { shift ->
            assertEquals("${shift.startTime}-${shift.endTime}", shift.id)
            assertEquals(120, shift.endMinutes - shift.startMinutes)
            assertEquals(shift, TargetShift.fromId(shift.id))
        }
        assertEquals(TargetShift.SLOT_22_24, TargetShift.fromId("22:00-00:00"))
        assertNull(TargetShift.fromId("07:00-10:00"))
        assertNull(TargetShift.fromId("06:00-10:00"))
    }

    @Test fun emptyDaysAndEmptyShiftsFormatBroadSummaries() {
        val today = LocalDate.of(2026, 12, 14) // Monday (T2)
        assertEquals("Mọi ngày", formatDaysSummary(emptySet(), today))
        assertEquals("T2, T3", formatDaysSummary(setOf(1, 2), today))
        assertEquals("T2, T3 +2", formatDaysSummary(setOf(1, 2, 4, 6), today))

        assertEquals("Mọi ca", formatShiftsSummary(emptySet()))
        assertEquals("06–08, 08–10", formatShiftsSummary(setOf("06:00-08:00", "08:00-10:00")))
        assertEquals("3 khung giờ", formatShiftsSummary(setOf("06:00-08:00", "08:00-10:00", "10:00-12:00")))
        assertEquals("Tất cả (9 ca)", formatShiftsSummary(TargetShift.allIds))

        val zones = listOf(
            PeakHourZone("z1", "pkg", "Quận 1", 1L),
            PeakHourZone("z2", "pkg", "Quận 3", 1L),
            PeakHourZone("z3", "pkg", "Thủ Đức", 1L)
        )
        assertEquals("Mặc định", formatZonesSummary(zones, emptySet()))
        assertEquals("Quận 1, Quận 3", formatZonesSummary(zones, setOf("z1", "z2")))
        assertEquals("Quận 1 +2", formatZonesSummary(zones, setOf("z1", "z2", "z3")))
    }

    @Test fun scheduledStartFormattingAndValidation() {
        assertEquals("Chạy ngay", formatScheduledStartSummary(false, null))
        assertEquals("Chạy ngay", formatScheduledStartSummary(false, 1_800_000_000_000L))
        assertEquals("Chạy ngay", formatScheduledStartSummary(true, 0L))
        assertEquals("--:--", formatScheduledClock(null))

        val zone = ZoneId.of("Asia/Ho_Chi_Minh")
        val epoch = LocalDateTime.of(2026, 12, 14, 5, 59).atZone(zone).toInstant().toEpochMilli()
        assertEquals("05:59 • 14/12", formatScheduledStartSummary(true, epoch, zone))
        assertEquals("05:59", formatScheduledClock(epoch, zone))
    }

    @Test fun healthyRefreshRangeAcceptsValidTwoToFiveMinuteBoundsAndPresets() {
        AppSettings.HEALTHY_REFRESH_PRESETS.forEach { (min, max) ->
            assertEquals(min to max, validHealthyRefreshRange(" $min ", " $max "))
        }
        assertEquals(2 to 2, validHealthyRefreshRange("2", "2"))
        assertEquals(5 to 5, validHealthyRefreshRange("5", "5"))
        assertEquals(3 to 4, validHealthyRefreshRange("3", "4"))
    }

    @Test fun healthyRefreshRangeRejectsOutOfRangeInvertedAndMalformedInputs() {
        listOf(
            "" to "5",
            "2" to "",
            "1" to "5",
            "2" to "6",
            "4" to "3",
            "0" to "0",
            "-2" to "5",
            "2.5" to "5",
            "2 phút" to "5",
            "999999999999" to "5"
        ).forEach { (min, max) ->
            assertNull("Expected invalid range $min..$max", validHealthyRefreshRange(min, max))
        }
    }

    @Test fun healthyRefreshSteppersKeepBoundsOrderedWithinTwoToFiveMinutes() {
        assertEquals(2 to 5, stepHealthyRefreshMin(2, 5, -1))
        assertEquals(3 to 5, stepHealthyRefreshMin(2, 5, 1))
        assertEquals(4 to 4, stepHealthyRefreshMin(3, 3, 1))
        assertEquals(5 to 5, stepHealthyRefreshMin(5, 5, 1))

        assertEquals(2 to 4, stepHealthyRefreshMax(2, 5, -1))
        assertEquals(3 to 3, stepHealthyRefreshMax(4, 4, -1))
        assertEquals(2 to 2, stepHealthyRefreshMax(2, 2, -1))
        assertEquals(2 to 5, stepHealthyRefreshMax(2, 5, 1))
    }

    @Test fun refreshRangeAndCountdownLabelsFormatCleanly() {
        assertEquals("2–5 phút", formatRefreshRangeLabel(2, 5))
        assertEquals("3 phút", formatRefreshRangeLabel(3, 3))
        assertEquals("2–5 phút", formatRefreshRangeLabel(1, 9))

        assertEquals("00:00", formatCountdown(-250L))
        assertEquals("00:00", formatCountdown(0L))
        assertEquals("00:01", formatCountdown(1L))
        assertEquals("00:59", formatCountdown(59_000L))
        assertEquals("01:00", formatCountdown(59_001L))
        assertEquals("02:00", formatCountdown(120_000L))
        assertEquals("03:05", formatCountdown(185_000L))
        assertEquals("05:00", formatCountdown(300_000L))
        assertEquals("01:02:03", formatLongCountdown(3_723_000L))
    }

    @Test fun everyWatchPhaseHasNonBlankDashboardBadgeLabelIncludingWave2Phases() {
        WatchPhase.entries.forEach { phase ->
            assertTrue("Blank badge for $phase", watchPhaseBadgeLabel(phase).isNotBlank())
        }
        assertEquals("Đang chọn ngày", watchPhaseBadgeLabel(WatchPhase.SELECTING_DAY))
        assertEquals("Đang hủy ca", watchPhaseBadgeLabel(WatchPhase.CANCELING))
        assertEquals("Lỗi tải • Thử lại #3", watchPhaseBadgeLabel(WatchPhase.ERROR_RETRYING, errorRetryCount = 3))
        val zone = ZoneId.systemDefault()
        val epoch = LocalDateTime.of(2026, 12, 14, 5, 59).atZone(zone).toInstant().toEpochMilli()
        assertEquals("Hẹn chạy 05:59", watchPhaseBadgeLabel(WatchPhase.SCHEDULED_WAIT, scheduledStartEpochMs = epoch))
    }

    @Test fun keyboardIntervalAcceptsEverySupportedLegacyPresetAndCustomValue() {
        listOf(150L, 200L, 500L, 800L, 1000L, 5000L).forEach {
            assertEquals(it, validPollingInterval(" $it "))
        }
    }

    @Test fun keyboardIntervalRejectsEmptyNegativeOverflowAndOutOfRangeValues() {
        listOf("", " ", "0", "-1", "149", "5001", "1.5", "500 ms", "999999999999999999999999").forEach {
            assertNull("Invalid input $it", validPollingInterval(it))
        }
    }

    @Test fun zoneSelectionNormalizationKeepsPackagesAndExplicitEmptyShiftSet() {
        val settings = AppSettings(
            selectedShiftIds = emptySet(),
            selectedZoneIds = setOf(" live:a ", "simulator:b", "", "  "),
            selectedDaysOfWeek = setOf(0, 7, 2, 8),
            minRefreshIntervalMinutes = 1,
            maxRefreshIntervalMinutes = 9
        ).normalized()
        assertTrue(settings.selectedShiftIds.isEmpty())
        assertEquals(setOf("live:a", "simulator:b"), settings.selectedZoneIds)
        assertEquals(setOf(2, 7), settings.selectedDaysOfWeek)
        assertEquals(2, settings.minRefreshIntervalMinutes)
        assertEquals(5, settings.maxRefreshIntervalMinutes)
    }
}
