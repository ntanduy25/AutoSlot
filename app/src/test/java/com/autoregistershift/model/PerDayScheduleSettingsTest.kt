package com.autoregistershift.model

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import com.autoregistershift.data.SettingsRepository
import com.autoregistershift.ui.mergeSettingsDraft
import com.autoregistershift.ui.restoreSettingsDraft
import com.autoregistershift.ui.saveSettingsDraft
import java.io.File
import java.time.LocalDate
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PerDayScheduleSettingsTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun normalizeAndCodecPreserveEmptyOverridesWithoutEnablingDays() {
        val settings = AppSettings(
            selectedShiftIds = setOf("10:00-12:00"), selectedDaysOfWeek = setOf(1),
            selectedShiftIdsByDay = mapOf(0 to setOf("06:00-08:00"), 1 to setOf("6:00–8:00", "bad"),
                2 to emptySet(), 7 to setOf("22:00-00:00"), 8 to emptySet())
        ).normalized()
        val expected = mapOf(1 to setOf("06:00-08:00"), 2 to emptySet(), 7 to setOf("22:00-24:00"))
        assertEquals(expected, settings.selectedShiftIdsByDay)
        assertEquals("1=06:00-08:00;2=;7=22:00-24:00", encodeDayShiftIds(settings.selectedShiftIdsByDay))
        assertEquals(expected, decodeDayShiftIds("1=06:00-08:00;2=;7=22:00-24:00"))
        assertEquals(setOf(1), settings.selectedDaysOfWeek)
        assertEquals(setOf("10:00-12:00"), settings.selectedShiftsForDay(3))
        assertEquals(emptySet<String>(), settings.selectedShiftsForDay(2))
        assertFalse(settings.matchesShiftForDate(LocalDate.of(2026, 12, 15), "08:00-10:00"))
        assertFalse(settings.autoCancelWrongShift)
    }

    @Test fun legacySchemaAndDaysMigrateWithoutMapOrDayExpansionAndSurviveRealStorage() = runBlocking {
        val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        val store = PreferenceDataStoreFactory.create(scope = scope, produceFile = { File(folder.root, "perday.preferences_pb") })
        try {
            store.edit {
                it[intPreferencesKey("settings_schema_version")] = 13
                it[stringSetPreferencesKey("selected_shift_ids")] = setOf("07:00-10:00")
                it[stringSetPreferencesKey("selected_days_of_week")] = setOf("1", "3")
            }
            val repo = SettingsRepository(store)
            val old = repo.settings.first()
            assertEquals(setOf("06:00-08:00", "08:00-10:00"), old.selectedShiftIds)
            assertEquals(setOf(1, 3), old.selectedDaysOfWeek)
            assertTrue(old.selectedShiftIdsByDay.isEmpty())
            repo.setSelectedShiftsForDay(1, setOf("22:00-00:00"))
            repo.setSelectedShiftsForDay(2, emptySet())
            val read = SettingsRepository(store).settings.first()
            assertEquals(mapOf(1 to setOf("22:00-24:00"), 2 to emptySet()), read.selectedShiftIdsByDay)
            assertEquals(setOf(1, 3), read.selectedDaysOfWeek)
            assertEquals(17, store.data.first()[intPreferencesKey("settings_schema_version")])
            repo.setSelectedShiftsForDay(1, null)
            assertEquals(setOf("06:00-08:00", "08:00-10:00"), repo.settings.first().selectedShiftsForDay(1))
            assertTrue(repo.settings.first().selectedShiftIdsByDay.containsKey(2))
        } finally { scope.coroutineContext[Job]!!.cancelAndJoin() }
    }

    @Test fun draftRecreationAndPerWeekdayMergeKeepConcurrentEditsAndOverrideDeletion() {
        val baseline = AppSettings(selectedShiftIds = setOf("10:00-12:00"),
            selectedShiftIdsByDay = mapOf(1 to setOf("06:00-08:00"), 4 to setOf("12:00-14:00")))
        val draft = baseline.copy(selectedShiftIdsByDay = mapOf(1 to emptySet()))
        val current = baseline.copy(selectedShiftIdsByDay = baseline.selectedShiftIdsByDay + (2 to setOf("08:00-10:00")))
        val restored = restoreSettingsDraft(saveSettingsDraft(draft))
        assertEquals(draft.selectedShiftIds, restored.selectedShiftIds)
        assertEquals(draft.selectedShiftIdsByDay, restored.selectedShiftIdsByDay)
        val merged = mergeSettingsDraft(baseline, restored, current)
        assertEquals(mapOf(1 to emptySet(), 2 to setOf("08:00-10:00")), merged.selectedShiftIdsByDay)
        assertEquals(emptySet<Int>(), merged.selectedDaysOfWeek)
    }
}
