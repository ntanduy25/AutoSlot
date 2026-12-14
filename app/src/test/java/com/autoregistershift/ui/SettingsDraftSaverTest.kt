package com.autoregistershift.ui

import com.autoregistershift.model.AppSettings
import org.junit.Assert.*
import org.junit.Test

class SettingsDraftSaverTest {
    @Test fun roundTripRetainsRawEditsAndWave2FieldsWithOriginalMergeBaseline() {
        val baseline = AppSettings().copy(
            selectedDaysOfWeek = setOf(1, 2),
            scheduledStartEnabled = false,
            scheduledStartEpochMs = null,
            autoCancelWrongShift = false,
            showOverlay = true,
            dryRunMode = false,
            minRefreshIntervalMinutes = 2,
            maxRefreshIntervalMinutes = 5,
            passiveWatchMode = true,
            refreshIntervalMs = 500
        )
        val draft = baseline.copy(
            scheduleScreenTexts = listOf("Schedule A", "Schedule B", ""),
            selectedDaysOfWeek = setOf(1, 4, 7),
            scheduledStartEnabled = true,
            scheduledStartEpochMs = 1_890_000_000_000L,
            autoCancelWrongShift = true,
            showOverlay = false,
            dryRunMode = true,
            minRefreshIntervalMinutes = 3,
            maxRefreshIntervalMinutes = 4,
            passiveWatchMode = false,
            refreshIntervalMs = 800,
            registrationTimeoutMs = 0,
            targetPackage = "com.example.target"
        )
        val restoredBaseline = restoreSettingsDraft(saveSettingsDraft(baseline))
        val restoredDraft = restoreSettingsDraft(saveSettingsDraft(draft))
        assertEquals(draft.scheduleScreenTexts, restoredDraft.scheduleScreenTexts)
        assertEquals(setOf(1, 4, 7), restoredDraft.selectedDaysOfWeek)
        assertTrue(restoredDraft.scheduledStartEnabled)
        assertEquals(1_890_000_000_000L, restoredDraft.scheduledStartEpochMs)
        assertTrue(restoredDraft.autoCancelWrongShift)
        assertFalse(restoredDraft.showOverlay)
        assertTrue(restoredDraft.dryRunMode)
        assertEquals(0L, restoredDraft.registrationTimeoutMs)
        assertEquals(3, restoredDraft.minRefreshIntervalMinutes)
        assertEquals(4, restoredDraft.maxRefreshIntervalMinutes)
        assertFalse(restoredDraft.passiveWatchMode)
        assertEquals(800L, restoredDraft.refreshIntervalMs)

        val concurrentlyChanged = baseline.copy(
            waitAfterSwipeMs = 300,
            continuousMode = false,
            minRefreshIntervalMinutes = 4,
            maxRefreshIntervalMinutes = 5
        )
        val merged = mergeSettingsDraft(restoredBaseline, restoredDraft, concurrentlyChanged)
        assertEquals(setOf(1, 4, 7), merged.selectedDaysOfWeek)
        assertTrue(merged.scheduledStartEnabled)
        assertEquals(1_890_000_000_000L, merged.scheduledStartEpochMs)
        assertTrue(merged.autoCancelWrongShift)
        assertFalse(merged.showOverlay)
        assertTrue(merged.dryRunMode)
        assertEquals(3, merged.minRefreshIntervalMinutes)
        assertEquals(4, merged.maxRefreshIntervalMinutes)
        assertFalse(merged.passiveWatchMode)
        assertEquals(800L, merged.refreshIntervalMs)
        assertEquals(300L, merged.waitAfterSwipeMs)
        assertFalse(merged.continuousMode)
        assertEquals("com.example.target", merged.targetPackage)
    }

    @Test fun restoreDefaultsHealthyRefreshAndWave2FieldsWhenMissingFromLegacyBundle() {
        val restored = restoreSettingsDraft(emptyMap())
        assertEquals(AppSettings.DEFAULT_PASSIVE_WATCH_MODE, restored.passiveWatchMode)
        assertEquals(AppSettings.DEFAULT_MIN_HEALTHY_REFRESH_MINUTES, restored.minRefreshIntervalMinutes)
        assertEquals(AppSettings.DEFAULT_MAX_HEALTHY_REFRESH_MINUTES, restored.maxRefreshIntervalMinutes)
        assertTrue(restored.selectedDaysOfWeek.isEmpty())
        assertFalse(restored.scheduledStartEnabled)
        assertNull(restored.scheduledStartEpochMs)
        assertFalse(restored.autoCancelWrongShift)
        assertTrue(restored.showOverlay)
    }
}
