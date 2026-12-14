package com.autoregistershift.ui

import com.autoregistershift.model.AppSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsDraftTest {
    @Test
    fun unrelatedFormEditPreservesConcurrentOverlayTimingAndModeUpdates() {
        val baseline = AppSettings()
        val draft = baseline.copy(targetPackage = "com.example.other")
        val current = baseline.copy(
            selectedDaysOfWeek = setOf(1, 3),
            scheduledStartEnabled = true,
            scheduledStartEpochMs = 1_900_000_000_000L,
            minRefreshIntervalMinutes = 3,
            maxRefreshIntervalMinutes = 4,
            autoCancelWrongShift = true,
            passiveWatchMode = false,
            refreshIntervalMs = 1_200,
            continuousMode = false,
            showOverlay = false
        )

        val saved = mergeSettingsDraft(baseline, draft, current)

        assertEquals("com.example.other", saved.targetPackage)
        assertEquals(setOf(1, 3), saved.selectedDaysOfWeek)
        assertTrue(saved.scheduledStartEnabled)
        assertEquals(1_900_000_000_000L, saved.scheduledStartEpochMs)
        assertEquals(3, saved.minRefreshIntervalMinutes)
        assertEquals(4, saved.maxRefreshIntervalMinutes)
        assertTrue(saved.autoCancelWrongShift)
        assertFalse(saved.passiveWatchMode)
        assertEquals(1_200L, saved.refreshIntervalMs)
        assertFalse(saved.continuousMode)
        assertFalse(saved.showOverlay)
    }

    @Test
    fun explicitHealthyRefreshRangeEditMergesAtomicallyOverConcurrentOverlayRange() {
        val baseline = AppSettings(minRefreshIntervalMinutes = 2, maxRefreshIntervalMinutes = 5)
        val draft = baseline.copy(minRefreshIntervalMinutes = 2, maxRefreshIntervalMinutes = 3)
        val current = baseline.copy(minRefreshIntervalMinutes = 4, maxRefreshIntervalMinutes = 5)

        val saved = mergeSettingsDraft(baseline, draft, current)

        assertEquals(2, saved.minRefreshIntervalMinutes)
        assertEquals(3, saved.maxRefreshIntervalMinutes)
    }

    @Test
    fun explicitScheduledStartEditMergesAtomicallyOverConcurrentOverlaySchedule() {
        val baseline = AppSettings(scheduledStartEnabled = false, scheduledStartEpochMs = null)
        val draft = baseline.copy(scheduledStartEnabled = true, scheduledStartEpochMs = 1_850_000_000_000L)
        val current = baseline.copy(scheduledStartEnabled = true, scheduledStartEpochMs = 1_860_000_000_000L)

        val saved = mergeSettingsDraft(baseline, draft, current)

        assertTrue(saved.scheduledStartEnabled)
        assertEquals(1_850_000_000_000L, saved.scheduledStartEpochMs)
    }

    @Test
    fun explicitFormEditWinsWhenOverlayChangesTheSameField() {
        val baseline = AppSettings()
        val draft = baseline.copy(
            minRefreshIntervalMinutes = 3,
            maxRefreshIntervalMinutes = 5,
            autoCancelWrongShift = true,
            showOverlay = false,
            dryRunMode = true,
            refreshIntervalMs = 800
        )
        val current = baseline.copy(
            minRefreshIntervalMinutes = 2,
            maxRefreshIntervalMinutes = 4,
            autoCancelWrongShift = false,
            showOverlay = true,
            dryRunMode = false,
            refreshIntervalMs = 1_200
        )

        val saved = mergeSettingsDraft(baseline, draft, current)

        assertEquals(3, saved.minRefreshIntervalMinutes)
        assertEquals(5, saved.maxRefreshIntervalMinutes)
        assertTrue(saved.autoCancelWrongShift)
        assertFalse(saved.showOverlay)
        assertTrue(saved.dryRunMode)
        assertEquals(800L, saved.refreshIntervalMs)
    }

    @Test
    fun savingRecognitionTextKeepsCoordinatesAndScheduledStartCapturedWhileFormWasOpen() {
        val baseline = AppSettings()
        val draft = baseline.copy(registerButtonTexts = listOf("Accept shift"))
        val current = baseline.copy(
            scheduledStartEnabled = true,
            scheduledStartEpochMs = 1_870_000_000_000L,
            coordinates = baseline.coordinates.map {
                if (it.id == "register") it.copy(xRatio = 0.7f, yRatio = 0.8f) else it
            }
        )

        val saved = mergeSettingsDraft(baseline, draft, current)

        assertEquals(listOf("Accept shift"), saved.registerButtonTexts)
        assertTrue(saved.scheduledStartEnabled)
        assertEquals(1_870_000_000_000L, saved.scheduledStartEpochMs)
        assertEquals(current.coordinates, saved.coordinates)
    }

    @Test
    fun savingUnchangedDraftDoesNotUndoConcurrentSettingsChanges() {
        val baseline = AppSettings()
        val current = baseline.copy(
            registerButtonTexts = listOf("New label"),
            maxRegistrations = 3,
            stopAfterSuccess = true,
            selectedDaysOfWeek = setOf(2, 5),
            scheduledStartEnabled = true,
            scheduledStartEpochMs = 1_880_000_000_000L,
            autoCancelWrongShift = true
        )

        assertEquals(current, mergeSettingsDraft(baseline, baseline, current))
    }

    @Test
    fun disablingScheduledStartPreservesNullSafely() {
        val baseline = AppSettings(scheduledStartEnabled = true, scheduledStartEpochMs = 1_880_000_000_000L)
        val draft = baseline.copy(scheduledStartEnabled = false, scheduledStartEpochMs = null)
        val current = baseline

        val saved = mergeSettingsDraft(baseline, draft, current)

        assertFalse(saved.scheduledStartEnabled)
        assertNull(saved.scheduledStartEpochMs)
    }
}
