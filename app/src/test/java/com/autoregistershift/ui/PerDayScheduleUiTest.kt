package com.autoregistershift.ui

import com.autoregistershift.model.AppSettings
import org.junit.Assert.*
import org.junit.Test

class PerDayScheduleUiTest {
    private val morning = setOf("06:00-08:00")
    private val later = setOf("08:00-10:00")
    private val afternoon = setOf("14:00-16:00")

    @Test fun changingTuesdayHoursDoesNotEnableDaysOrChangeMonday() {
        val original = AppSettings(selectedDaysOfWeek = setOf(1, 2), selectedShiftIds = morning)
        val changed = original.withDaySchedule(2, later)
        assertEquals(setOf(1, 2), changed.selectedDaysOfWeek)
        assertEquals(morning, changed.selectedShiftsForDay(1))
        assertEquals(later, changed.selectedShiftsForDay(2))
        assertEquals(morning, changed.selectedShiftIds)
        assertTrue(changed.selectedShiftIdsByDay.keys == setOf(2))
    }

    @Test fun togglingInheritedDayStartsWithLatestCommonHours() {
        val latest = AppSettings(selectedShiftIds = morning)
        val changed = latest.withDayShiftToggled(2, "08:00-10:00", true)
        assertEquals(morning + later, changed.selectedShiftsForDay(2))
        assertEquals(morning, changed.selectedShiftsForDay(1))
    }

    @Test fun explicitAnyAndInheritingCommonRemainDifferent() {
        val any = AppSettings(selectedShiftIds = morning).withDaySchedule(2, emptySet())
        assertTrue(any.selectedShiftIdsByDay.containsKey(2))
        assertTrue(any.selectedShiftsForDay(2).isEmpty())
        val inherited = any.withDaySchedule(2, null)
        assertFalse(inherited.selectedShiftIdsByDay.containsKey(2))
        assertEquals(morning, inherited.selectedShiftsForDay(2))
    }

    @Test fun copyingUsesOnlyEnabledDaysAndPreservesDisabledDayOverrides() {
        val original = AppSettings(selectedDaysOfWeek = setOf(1, 2), selectedShiftIds = morning,
            selectedShiftIdsByDay = mapOf(2 to later, 5 to afternoon))
        val changed = original.copyScheduleToEnabledDays(2)
        assertEquals(later, changed.selectedShiftsForDay(1))
        assertEquals(later, changed.selectedShiftsForDay(2))
        assertEquals(afternoon, changed.selectedShiftsForDay(5))
        assertEquals(setOf(1, 2), changed.selectedDaysOfWeek)
        assertEquals(morning, changed.selectedShiftIds)
    }

    @Test fun copyingAnyDayToWeekKeepsAnyDayFilterAndExplicitAnyHours() {
        val original = AppSettings(selectedShiftIds = morning, selectedShiftIdsByDay = mapOf(2 to emptySet()))
        val changed = original.copyScheduleToEnabledDays(2)
        assertTrue(changed.selectedDaysOfWeek.isEmpty())
        assertEquals((1..7).toSet(), changed.selectedShiftIdsByDay.keys)
        assertTrue(changed.selectedShiftIdsByDay.values.all { it.isEmpty() })
    }

    @Test fun summaryKeepsMondayAndTuesdayHoursSeparate() {
        val settings = AppSettings(selectedDaysOfWeek = setOf(1, 2), selectedShiftIdsByDay = mapOf(1 to morning, 2 to later))
        val summary = formatPerDayShiftsSummary(settings)
        assertTrue(summary, summary.contains("T2: 06–08"))
        assertTrue(summary, summary.contains("T3: 08–10"))
        assertFalse(summary, summary.contains("2 khung giờ"))
    }

    @Test fun formEditOfOneDayPreservesConcurrentPopupEditOfAnotherDay() {
        val baseline = AppSettings(selectedShiftIdsByDay = mapOf(1 to morning))
        val draft = baseline.withDaySchedule(1, later)
        val current = baseline.withDaySchedule(2, afternoon)
        val merged = mergeSettingsDraft(baseline, draft, current)
        assertEquals(later, merged.selectedShiftsForDay(1))
        assertEquals(afternoon, merged.selectedShiftsForDay(2))
    }

    @Test fun removingAnOverrideAndSavingOtherFieldsPreservesConcurrentDays() {
        val baseline = AppSettings(selectedShiftIds = morning, selectedShiftIdsByDay = mapOf(1 to later))
        val draft = baseline.withDaySchedule(1, null).copy(showOverlay = false)
        val current = baseline.withDaySchedule(2, emptySet())
        val merged = mergeSettingsDraft(baseline, draft, current)
        assertFalse(merged.selectedShiftIdsByDay.containsKey(1))
        assertTrue(merged.selectedShiftIdsByDay.containsKey(2))
        assertTrue(merged.selectedShiftsForDay(2).isEmpty())
        assertFalse(merged.showOverlay)
    }

    @Test fun activityRecreationPreservesCommonInheritedAndExplicitAnySchedules() {
        val original = AppSettings(selectedShiftIds = morning,
            selectedShiftIdsByDay = mapOf(1 to later, 2 to emptySet()))
        val restored = restoreSettingsDraft(saveSettingsDraft(original))
        assertEquals(original.selectedShiftIdsByDay, restored.selectedShiftIdsByDay)
        assertEquals(morning, restored.selectedShiftsForDay(3))
        assertEquals(later, restored.selectedShiftsForDay(1))
        assertTrue(restored.selectedShiftsForDay(2).isEmpty())
    }
}
