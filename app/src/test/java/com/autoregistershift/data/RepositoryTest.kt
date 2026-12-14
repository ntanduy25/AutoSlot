package com.autoregistershift.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import com.autoregistershift.model.AppSettings
import com.autoregistershift.model.DEFAULT_TARGET_PACKAGE
import com.autoregistershift.model.SIMULATOR_PACKAGE
import com.autoregistershift.model.ShiftAttemptStatus
import com.autoregistershift.model.TargetShift
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** Uses the real transactional DataStore implementation and a fresh on-disk file per test. */
class RepositoryTest {
    @get:Rule val temporaryFolder = TemporaryFolder()
    private lateinit var storeScope: CoroutineScope
    private lateinit var store: DataStore<Preferences>

    @Before
    fun createStore() {
        storeScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        val file = File(temporaryFolder.root, "audit.preferences_pb")
        store = PreferenceDataStoreFactory.create(scope = storeScope, produceFile = { file })
    }

    @After
    fun closeStore() = runBlocking {
        storeScope.coroutineContext[Job]!!.cancelAndJoin()
    }

    @Test
    fun concurrentHistoryRecordsFromTwoRepositoriesAreNotLost() = runBlocking {
        val first = ShiftHistoryRepository(store)
        val second = ShiftHistoryRepository(store)
        coroutineScope {
            repeat(80) { index ->
                launch(Dispatchers.Default) {
                    val repository = if (index % 2 == 0) first else second
                    repository.record("shift-$index", ShiftAttemptStatus.SUCCESS, 1_000L + index)
                }
            }
        }

        val storedHistory = store.data.first()[stringSetPreferencesKey("shift_history")].orEmpty()
        assertEquals(80, storedHistory.size)
        repeat(80) { index ->
            assertTrue("Missing shift-$index", first.shouldSkip("shift-$index", 30_000, 2_000))
            assertTrue("Other instance missed shift-$index", second.shouldSkip("shift-$index", 30_000, 2_000))
        }
    }

    @Test
    fun clearFromOtherRepositoryImmediatelyInvalidatesPreviouslyReadHistory() = runBlocking {
        val first = ShiftHistoryRepository(store)
        val second = ShiftHistoryRepository(store)
        first.record("shift", ShiftAttemptStatus.SUCCESS, 1_000)
        assertTrue(first.shouldSkip("shift", 30_000, 2_000))
        assertTrue(second.shouldSkip("shift", 30_000, 2_000))

        second.clear()

        assertFalse(first.shouldSkip("shift", 30_000, 2_000))
        assertFalse(second.shouldSkip("shift", 30_000, 2_000))
        first.record("new-shift", ShiftAttemptStatus.FULL, 3_000)
        assertTrue(second.shouldSkip("new-shift", 30_000, 4_000))
        assertFalse(first.shouldSkip("shift", 30_000, 4_000))
    }

    @Test
    fun emptyRecognitionListsSurviveWriteReadAndUnrelatedUpdate() = runBlocking {
        val repository = SettingsRepository(store)
        repository.update {
            it.copy(
                scheduleScreenTexts = emptyList(),
                detailScreenTexts = emptyList(),
                registerButtonTexts = emptyList(),
                noSlotTexts = emptyList(),
                successTexts = emptyList(),
                fullTexts = emptyList(),
                networkErrorTexts = emptyList(),
                refreshRateLimitTexts = emptyList(),
                loadingTexts = emptyList(),
                prohibitedTexts = emptyList()
            )
        }
        repository.update { it.copy(soundOnSuccess = false) }

        val settings = SettingsRepository(store).settings.first()
        listOf(
            settings.scheduleScreenTexts, settings.detailScreenTexts, settings.registerButtonTexts,
            settings.noSlotTexts, settings.successTexts, settings.fullTexts, settings.networkErrorTexts,
            settings.refreshRateLimitTexts, settings.loadingTexts, settings.prohibitedTexts
        ).forEach { assertTrue("Deleted markers reappeared: $it", it.isEmpty()) }
    }

    @Test
    fun customMarkersAreNormalizedWithoutAppendingDefaultAppMarkers() = runBlocking {
        val repository = SettingsRepository(store)
        repository.update {
            it.copy(
                noSlotTexts = listOf("  No shifts  ", "", "No shifts"),
                detailScreenTexts = listOf("Shift information"),
                fullTexts = listOf("Unavailable")
            )
        }

        val settings = repository.settings.first()
        assertEquals(listOf("No shifts"), settings.noSlotTexts)
        assertEquals(listOf("Shift information"), settings.detailScreenTexts)
        assertEquals(listOf("Unavailable"), settings.fullTexts)
    }

    @Test
    fun malformedLegacyCoordinatesAreDisabledAndTimeoutsAreBounded() = runBlocking {
        store.edit {
            it[intPreferencesKey("settings_schema_version")] = 12
            it[stringPreferencesKey("coordinates")] = listOf(
                "register\tRegister\tNaN\t0.5\ttrue",
                "first_slot\tFirst slot\t0.5\tInfinity\ttrue",
                "refresh_start\tRefresh start\t-0.2\t0.5\ttrue",
                "refresh_end\tRefresh end\t0.5\t1.2\ttrue"
            ).joinToString("\n")
            it[longPreferencesKey("result_timeout")] = Long.MAX_VALUE
            it[longPreferencesKey("wait_after_open")] = Long.MIN_VALUE
            it[longPreferencesKey("click_debounce")] = Long.MAX_VALUE
            it[longPreferencesKey("cooldown")] = Long.MAX_VALUE
            it[intPreferencesKey("max_retry")] = -5
            it[intPreferencesKey("max_clicks")] = Int.MAX_VALUE
        }

        val settings = SettingsRepository(store).settings.first()
        setOf("register", "first_slot", "refresh_start", "refresh_end").forEach { id ->
            val point = settings.coordinates.first { it.id == id }
            assertFalse("Invalid coordinate $id is enabled", point.enabled)
            assertTrue(point.xRatio.isFinite() && point.yRatio.isFinite())
        }
        assertEquals(120_000L, settings.registrationTimeoutMs)
        assertEquals(200L, settings.waitAfterOpenSlotMs)
        assertEquals(60_000L, settings.clickDebounceMs)
        assertEquals(86_400_000L, settings.shiftCooldownMs)
        assertEquals(0, settings.maxRetry)
        assertEquals(120, settings.maxClicksPerMinute)
    }

    @Test
    fun schema12CustomRegisterCoordinateIsNotRemigratedOnReadOrWrite() = runBlocking {
        val repository = SettingsRepository(store)
        repository.update { current ->
            current.copy(coordinates = current.coordinates.map {
                if (it.id == "register") it.copy(xRatio = .50f, yRatio = .82f) else it
            })
        }
        assertEquals(.82f, repository.settings.first().coordinates.first { it.id == "register" }.yRatio, 0f)
        repository.update { it.copy(soundOnSuccess = false) }
        assertEquals(.82f, repository.settings.first().coordinates.first { it.id == "register" }.yRatio, 0f)
    }

    @Test
    fun legacyRegisterDefaultMigratesOnceWhileCustomPositionStaysUnchanged() = runBlocking {
        store.edit {
            it[intPreferencesKey("settings_schema_version")] = 11
            it[stringPreferencesKey("coordinates")] = "register\tRegister\t0.5\t0.82\ttrue"
        }
        val repository = SettingsRepository(store)
        assertEquals(.91f, repository.settings.first().coordinates.first { it.id == "register" }.yRatio, 0f)
        repository.update { it.copy(soundOnSuccess = false) }
        assertEquals(SettingsRepository.CURRENT_SCHEMA_VERSION, store.data.first()[intPreferencesKey("settings_schema_version")])
        assertEquals(.91f, repository.settings.first().coordinates.first { it.id == "register" }.yRatio, 0f)

        store.edit {
            it[intPreferencesKey("settings_schema_version")] = 11
            it[stringPreferencesKey("coordinates")] = "register\tRegister\t0.5\t0.73\ttrue"
        }
        assertEquals(.73f, repository.settings.first().coordinates.first { it.id == "register" }.yRatio, 0f)
    }

    @Test
    fun updateThroughAnotherRepositoryPreservesTheLatestStoredFields() = runBlocking {
        val first = SettingsRepository(store)
        val second = SettingsRepository(store)
        first.update { it.copy(targetPackage = "com.example.shift") }
        second.update { it.copy(refreshIntervalMs = 1_200) }
        first.update { it.copy(vibrateOnSuccess = false) }

        val settings = second.settings.first()
        assertEquals("com.example.shift", settings.targetPackage)
        assertEquals(1_200L, settings.refreshIntervalMs)
        assertFalse(settings.vibrateOnSuccess)
    }

    @Test
    fun resetRestoresDefaultMarkersAfterExplicitDeletion() = runBlocking {
        val repository = SettingsRepository(store)
        repository.update { it.copy(detailScreenTexts = emptyList(), noSlotTexts = emptyList()) }
        repository.reset()

        val settings = repository.settings.first()
        assertEquals(AppSettings().detailScreenTexts, settings.detailScreenTexts)
        assertEquals(AppSettings().noSlotTexts, settings.noSlotTexts)
    }
    @Test
    fun nonNumericAndTruncatedCoordinateRowsNeverEnableDefaults() = runBlocking {
        store.edit {
            it[intPreferencesKey("settings_schema_version")] = 12
            it[stringPreferencesKey("coordinates")] = listOf(
                "register\tRegister\tgarbage\t0.5\ttrue",
                "first_slot\tFirst slot\t0.5\tnot-a-number\ttrue",
                "refresh_start\tMissing fields"
            ).joinToString("\n")
        }
        val settings = SettingsRepository(store).settings.first()
        for (id in listOf("register", "first_slot", "refresh_start")) {
            assertFalse("Malformed $id must remain disabled", settings.coordinates.first { it.id == id }.enabled)
        }
        // Unrelated points still receive their normal defaults.
        assertTrue(settings.coordinates.first { it.id == "load_start" }.enabled)
    }

    @Test
    fun selectedShiftAndZonePreferencesSurviveUnrelatedUpdatesAndExplicitEmptySelection() = runBlocking {
        val first = SettingsRepository(store)
        val second = SettingsRepository(store)
        first.update {
            it.copy(
                selectedShiftIds = setOf("06:00-08:00", "22:00-24:00"),
                selectedZoneIds = setOf("live:zone-a", "simulator:zone-b"),
                dryRunMode = true
            )
        }
        second.update { it.copy(refreshIntervalMs = 200) }
        val read = first.settings.first()
        assertEquals(setOf("06:00-08:00", "22:00-24:00"), read.selectedShiftIds)
        assertEquals(setOf("live:zone-a", "simulator:zone-b"), read.selectedZoneIds)
        assertTrue(read.dryRunMode)
        first.update { it.copy(selectedShiftIds = emptySet(), selectedZoneIds = emptySet()) }
        second.update { it.copy(vibrateOnSuccess = false) }
        assertTrue(first.settings.first().selectedShiftIds.isEmpty())
        assertTrue(first.settings.first().selectedZoneIds.isEmpty())
    }

    @Test
    fun absentNewPreferencesDefaultToOpenFiltersPassiveWatchAndTwoToFiveMinuteRefresh() = runBlocking {
        store.edit {
            it[intPreferencesKey("settings_schema_version")] = 12
            it[longPreferencesKey("refresh_interval")] = 800
        }
        val settings = SettingsRepository(store).settings.first()
        assertTrue(settings.selectedShiftIds.isEmpty())
        assertTrue(settings.selectedDaysOfWeek.isEmpty())
        assertTrue(settings.selectedZoneIds.isEmpty())
        assertFalse(settings.dryRunMode)
        assertFalse(settings.scheduledStartEnabled)
        assertEquals(null, settings.scheduledStartEpochMs)
        assertFalse(settings.autoCancelWrongShift)
        assertEquals(DEFAULT_TARGET_PACKAGE, settings.effectiveTargetPackage)
        assertTrue(settings.passiveWatchMode)
        assertEquals(2, settings.minRefreshIntervalMinutes)
        assertEquals(5, settings.maxRefreshIntervalMinutes)
        assertEquals(120_000L, settings.minRefreshIntervalMs)
        assertEquals(300_000L, settings.maxRefreshIntervalMs)
        assertEquals(800L, settings.refreshIntervalMs)
    }

    @Test
    fun schema14To16UpgradePreservesSavedShiftsAndDefaultsWave2Fields() = runBlocking {
        store.edit {
            it[intPreferencesKey("settings_schema_version")] = 14
            it[stringSetPreferencesKey("selected_shift_ids")] = setOf("08:00-10:00", "18:00-20:00")
            it[intPreferencesKey("min_refresh_interval_minutes")] = 3
            it[intPreferencesKey("max_refresh_interval_minutes")] = 4
        }
        val upgraded = SettingsRepository(store).settings.first()
        assertEquals(setOf("08:00-10:00", "18:00-20:00"), upgraded.selectedShiftIds)
        assertEquals(3, upgraded.minRefreshIntervalMinutes)
        assertEquals(4, upgraded.maxRefreshIntervalMinutes)
        assertTrue(upgraded.selectedDaysOfWeek.isEmpty())
        assertFalse(upgraded.scheduledStartEnabled)
        assertEquals(null, upgraded.scheduledStartEpochMs)
        assertFalse(upgraded.autoCancelWrongShift)

        // Updating another field writes schema 16 without overwriting the legacy schedule.
        SettingsRepository(store).update { it.copy(soundOnSuccess = false) }
        assertEquals(17, store.data.first()[intPreferencesKey("settings_schema_version")])
        assertTrue(SettingsRepository(store).settings.first().selectedShiftIdsByDay.isEmpty())
        assertEquals(setOf("08:00-10:00", "18:00-20:00"), SettingsRepository(store).settings.first().selectedShiftIds)
    }

    @Test
    fun emptyShiftAndDayFiltersMatchAnyValidShiftOrDayWhileNonEmptyFiltersRestrictStrictly() {
        val openSettings = AppSettings()
        assertTrue(openSettings.selectedShiftIds.isEmpty())
        assertTrue(openSettings.selectedDaysOfWeek.isEmpty())
        assertTrue(openSettings.matchesShiftId("06:00-08:00"))
        assertTrue(openSettings.matchesShiftId("22:00-00:00"))
        assertTrue(openSettings.matchesShiftId("09:00-11:00"))
        assertFalse(openSettings.matchesShiftId("invalid"))
        assertTrue(openSettings.matchesShiftRange("22:00", "00:00"))
        (1..7).forEach { assertTrue(openSettings.matchesDayOfWeek(it)) }
        assertFalse(openSettings.matchesDayOfWeek(0))
        assertFalse(openSettings.matchesDayOfWeek(8))

        val unnormalized = AppSettings(
            selectedShiftIds = setOf(" 6:00–8:00 ", "22:00-00:00"),
            selectedDaysOfWeek = setOf(1, 7)
        )
        assertTrue(unnormalized.matchesShiftId("06:00-08:00"))
        assertTrue(unnormalized.matchesShiftId("22:00-24:00"))
        assertFalse(unnormalized.matchesShiftId("08:00-10:00"))

        val restricted = AppSettings(
            selectedShiftIds = setOf("06:00-08:00", "22:00-24:00"),
            selectedDaysOfWeek = setOf(1, 7)
        )
        assertTrue(restricted.matchesShiftId("6:00–8:00"))
        assertTrue(restricted.matchesShiftId("22:00-00:00"))
        assertFalse(restricted.matchesShiftId("08:00-10:00"))
        assertFalse(restricted.matchesShiftId("09:00-11:00"))
        assertTrue(restricted.matchesDayOfWeek(1))
        assertTrue(restricted.matchesDayOfWeek(7))
        assertFalse(restricted.matchesDayOfWeek(3))
        assertFalse(restricted.matchesDayOfWeek(0))
    }

    @Test
    fun wave2SettingsPersistDaysScheduledStartAutoCancelAndShowOverlay() = runBlocking {
        val repository = SettingsRepository(store)
        val triggerAt = 1_900_000_000_000L
        repository.toggleDayOfWeek(5, true)
        repository.toggleDayOfWeek(1, true)
        repository.toggleDayOfWeek(9, true)
        repository.setScheduledStart(true, triggerAt)
        repository.setAutoCancelWrongShift(true)
        repository.setShowOverlay(false)

        val read = repository.settings.first()
        assertEquals(listOf(1, 5), read.selectedDaysOfWeek.toList())
        assertTrue(read.scheduledStartEnabled)
        assertEquals(triggerAt, read.scheduledStartEpochMs)
        assertTrue(read.isScheduledStartPending(triggerAt - 1_000L))
        assertFalse(read.isScheduledStartPending(triggerAt))
        assertTrue(read.autoCancelWrongShift)
        assertFalse(read.showOverlay)

        // Disabling scheduled start keeps the positive timestamp remembered while pending stays false.
        repository.setScheduledStart(false, triggerAt)
        val disabled = repository.settings.first()
        assertFalse(disabled.scheduledStartEnabled)
        assertEquals(triggerAt, disabled.scheduledStartEpochMs)
        assertFalse(disabled.isScheduledStartPending(triggerAt - 1_000L))

        // Clearing or invalidating timestamp forces scheduledStartEnabled false and removes the stored key.
        repository.setScheduledStart(true, null)
        val cleared = repository.settings.first()
        assertFalse(cleared.scheduledStartEnabled)
        assertEquals(null, cleared.scheduledStartEpochMs)

        repository.toggleDayOfWeek(1, false)
        assertEquals(setOf(5), repository.settings.first().selectedDaysOfWeek)
        repository.setSelectedDaysOfWeek(setOf(0, 3, 2, 8))
        assertEquals(listOf(2, 3), repository.settings.first().selectedDaysOfWeek.toList())
    }

    @Test
    fun unknownShiftIdsCannotExpandTheSelectedTimeScope() = runBlocking {
        val repository = SettingsRepository(store)
        repository.update {
            it.copy(selectedShiftIds = setOf(" 6:00\u20138:00 ", "22:00-00:00", "all", "", "00:00-23:59"))
        }
        assertEquals(setOf("06:00-08:00", "22:00-24:00"), repository.settings.first().selectedShiftIds)
        repository.update { it.copy(selectedShiftIds = setOf("obsolete")) }
        assertTrue(repository.settings.first().selectedShiftIds.isEmpty())
    }

    @Test
    fun legacySchemaShiftIdsMigrateToOverlappingTwoHourSlotsWithoutAddingLateNight() = runBlocking {
        val repository = SettingsRepository(store)
        val cases = listOf(
            setOf("07:00-10:00") to setOf("06:00-08:00", "08:00-10:00"),
            setOf("10:00-14:00") to setOf("10:00-12:00", "12:00-14:00"),
            setOf("14:00-17:00") to setOf("14:00-16:00", "16:00-18:00"),
            setOf("17:00-21:00") to setOf("16:00-18:00", "18:00-20:00", "20:00-22:00"),
            setOf("07:00-10:00", "10:00-14:00", "14:00-17:00", "17:00-21:00") to setOf(
                "06:00-08:00", "08:00-10:00", "10:00-12:00", "12:00-14:00",
                "14:00-16:00", "16:00-18:00", "18:00-20:00", "20:00-22:00"
            ),
            emptySet<String>() to emptySet(),
            setOf("all", "obsolete", "00:00-23:59") to emptySet()
        )
        for ((legacy, expected) in cases) {
            store.edit {
                it[intPreferencesKey("settings_schema_version")] = 13
                it[stringSetPreferencesKey("selected_shift_ids")] = legacy
            }
            val migrated = repository.settings.first().selectedShiftIds
            assertEquals("legacy=$legacy", expected, migrated)
            assertFalse("legacy=$legacy must not opt into 22:00-24:00", "22:00-24:00" in migrated)
        }

        store.edit {
            it.remove(intPreferencesKey("settings_schema_version"))
            it[stringSetPreferencesKey("selected_shift_ids")] = setOf("7:00\u201310:00", "22:00\u201400:00", "unknown")
        }
        assertEquals(
            setOf("06:00-08:00", "08:00-10:00", "22:00-24:00"),
            repository.settings.first().selectedShiftIds
        )
        repository.update { it.copy(soundOnSuccess = false) }
        assertEquals(
            setOf("06:00-08:00", "08:00-10:00", "22:00-24:00"),
            store.data.first()[stringSetPreferencesKey("selected_shift_ids")]
        )

        store.edit {
            it[intPreferencesKey("settings_schema_version")] = SettingsRepository.CURRENT_SCHEMA_VERSION
            it[stringSetPreferencesKey("selected_shift_ids")] = setOf("07:00-10:00")
        }
        assertTrue(repository.settings.first().selectedShiftIds.isEmpty())
    }

    @Test
    fun healthyRefreshMinutesAreClampedToTwoToFiveMinutesWithMinAtMostMax() = runBlocking {
        val repository = SettingsRepository(store)
        val cases = listOf(
            (0 to 10) to (2 to 5),
            (1 to 1) to (2 to 2),
            (6 to 9) to (5 to 5),
            (4 to 2) to (4 to 4),
            (2 to 3) to (2 to 3),
            (3 to 5) to (3 to 5)
        )
        for ((raw, expected) in cases) {
            store.edit {
                it[intPreferencesKey("min_refresh_interval_minutes")] = raw.first
                it[intPreferencesKey("max_refresh_interval_minutes")] = raw.second
            }
            val read = repository.settings.first()
            assertEquals("raw=$raw min", expected.first, read.minRefreshIntervalMinutes)
            assertEquals("raw=$raw max", expected.second, read.maxRefreshIntervalMinutes)
            assertEquals(expected.first * 60_000L, read.minRefreshIntervalMs)
            assertEquals(expected.second * 60_000L, read.maxRefreshIntervalMs)
        }

        store.edit {
            it[intPreferencesKey("min_refresh_interval_minutes")] = 4
            it.remove(intPreferencesKey("max_refresh_interval_minutes"))
        }
        assertEquals(4 to 5, repository.settings.first().let { it.minRefreshIntervalMinutes to it.maxRefreshIntervalMinutes })
        store.edit {
            it.remove(intPreferencesKey("min_refresh_interval_minutes"))
            it[intPreferencesKey("max_refresh_interval_minutes")] = 3
        }
        assertEquals(2 to 3, repository.settings.first().let { it.minRefreshIntervalMinutes to it.maxRefreshIntervalMinutes })

        val unnormalized = AppSettings(minRefreshIntervalMinutes = 5, maxRefreshIntervalMinutes = 2)
        assertEquals(300_000L, unnormalized.minRefreshIntervalMs)
        assertEquals(300_000L, unnormalized.maxRefreshIntervalMs)
    }

    @Test
    fun repositoryToggleHelpersPersistAcrossSeparateInstances() = runBlocking {
        val first = SettingsRepository(store)
        val second = SettingsRepository(store)
        first.setSelectedShifts(emptySet())
        first.toggleShift("22:00\u201300:00", true)
        second.toggleShift("6:00-8:00", true)
        first.toggleShift("invalid", true)
        first.toggleZone(" live:q1 ", true)
        second.toggleZone("   ", true)
        first.setHealthyRefreshMinutes(3, 5)
        second.setPassiveWatchMode(false)
        first.setDryRunMode(true)

        val settings = second.settings.first()
        assertEquals(setOf("06:00-08:00", "22:00-24:00"), settings.selectedShiftIds)
        assertEquals(setOf("live:q1"), settings.selectedZoneIds)
        assertEquals(3, settings.minRefreshIntervalMinutes)
        assertEquals(5, settings.maxRefreshIntervalMinutes)
        assertFalse(settings.passiveWatchMode)
        assertEquals(SIMULATOR_PACKAGE, settings.effectiveTargetPackage)

        second.toggleShift("22:00-24:00", false)
        first.toggleZone("live:q1", false)
        second.setDryRunMode(false)
        val updated = first.settings.first()
        assertEquals(setOf("06:00-08:00"), updated.selectedShiftIds)
        assertTrue(updated.selectedZoneIds.isEmpty())
        assertEquals(DEFAULT_TARGET_PACKAGE, updated.effectiveTargetPackage)
    }
    @Test
    fun missingPollingIntervalUsesOneSecondDefaultButExplicitOlderChoicesSurvive() = runBlocking {
        val repository = SettingsRepository(store)
        assertEquals(1_000L, repository.settings.first().refreshIntervalMs)
        for (schema in listOf(0, 4, 11, 12, 13)) {
            for (storedInterval in listOf(200L, 500L, 800L, 1_200L)) {
                store.edit {
                    it[intPreferencesKey("settings_schema_version")] = schema
                    it[longPreferencesKey("refresh_interval")] = storedInterval
                }
                assertEquals("schema=$schema", storedInterval, repository.settings.first().refreshIntervalMs)
                repository.update { it.copy(soundOnSuccess = false) }
                assertEquals(storedInterval, repository.settings.first().refreshIntervalMs)
            }
        }
    }

    @Test
    fun decodedLegacyJitterCannotAlterTheFixedWindowRefreshLimit() = runBlocking {
        store.edit {
            it[intPreferencesKey("settings_schema_version")] = 12
            it[longPreferencesKey("refresh_interval")] = 1_000L
            it[intPreferencesKey("scan_jitter_percent")] = 0
            it[booleanPreferencesKey("anti_detection")] = false
        }
        val repository = SettingsRepository(store)
        val before = repository.settings.first()
        assertEquals(0, before.scanJitterPercent)
        assertFalse(before.antiDetectionEnabled)
        assertEquals(80, before.maxRefreshesPerMinute)
        repository.update { it.copy(refreshIntervalMs = 1_200) }
        assertEquals(65, repository.settings.first().maxRefreshesPerMinute)
        assertEquals(0, store.data.first()[intPreferencesKey("scan_jitter_percent")])
    }
}
