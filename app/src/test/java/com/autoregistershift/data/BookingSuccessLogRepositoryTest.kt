package com.autoregistershift.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import java.io.File
import java.time.LocalDate
import com.autoregistershift.automation.DaySelectionPolicy
import com.autoregistershift.model.AppSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class BookingSuccessLogRepositoryTest {
    @get:Rule val temporaryFolder = TemporaryFolder()
    private lateinit var storeScope: CoroutineScope
    private lateinit var store: DataStore<Preferences>
    private var today: LocalDate = LocalDate.of(2026, 12, 10)

    @Before
    fun createStore() {
        storeScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        val file = File(temporaryFolder.root, "booking_success.preferences_pb")
        store = PreferenceDataStoreFactory.create(scope = storeScope, produceFile = { file })
    }

    @After
    fun closeStore() = runBlocking {
        storeScope.coroutineContext[Job]!!.cancelAndJoin()
    }

    @Test
    fun recordsDeduplicateWithinZoneAndFormatStrictlyWithWeekdayDateAndTimeOnly() = runBlocking {
        val repo = BookingSuccessLogRepository(store) { today }
        val targetDate = LocalDate.of(2026, 12, 14) // Monday (T2)

        val first = repo.recordSuccess(targetDate, "8:00", "10:00", zoneName = "Hải Châu", bookedAtEpochMs = 1_000L)
        val duplicate = repo.recordSuccess(targetDate, "08:00", "10:00", zoneName = "Sơn Trà", bookedAtEpochMs = 2_000L)
        val midnight = repo.recordSuccess(targetDate, "22:00", "00:00", zoneName = "Thanh Khê", bookedAtEpochMs = 3_000L)

        assertNotEquals(first?.id, duplicate?.id)
        assertEquals(first?.id, repo.recordSuccess(targetDate, "08:00", "10:00", zoneName = "Hải Châu", bookedAtEpochMs = 2_500L)?.id)
        assertEquals("T2 • 14/12 • 08:00–10:00", duplicate?.displayLine)
        assertEquals("T2 • 14/12 • 22:00–24:00", midnight?.displayLine)

        val records = repo.observeRecords().first()
        assertEquals(3, records.size)
        assertEquals(listOf("T2 • 14/12 • 08:00–10:00", "T2 • 14/12 • 08:00–10:00", "T2 • 14/12 • 22:00–24:00"), records.map { it.displayLine })
        assertEquals(setOf("08:00-10:00", "22:00-24:00"), repo.getBookedRangeIdsForDate(targetDate))
    }

    @Test
    fun expiredDatesAreAutoPrunedWhileTodayAndFutureDatesRemain() = runBlocking {
        val repo = BookingSuccessLogRepository(store) { today }
        val dec10 = LocalDate.of(2026, 12, 10)
        val dec11 = LocalDate.of(2026, 12, 11)
        val dec12 = LocalDate.of(2026, 12, 12)

        repo.recordSuccess(dec10, "06:00", "08:00", bookedAtEpochMs = 100L)
        repo.recordSuccess(dec11, "10:00", "12:00", bookedAtEpochMs = 200L)
        repo.recordSuccess(dec12, "14:00", "16:00", bookedAtEpochMs = 300L)
        assertNull(repo.recordSuccess(dec10.minusDays(1), "08:00", "10:00"))

        // Advance calendar past dec10 -> observe/get hide dec10 immediately, pruneExpired removes it on disk.
        today = dec11
        assertEquals(listOf(dec11.toString(), dec12.toString()), repo.observeRecords().first().map { it.shiftDateIso })
        assertTrue(repo.getBookedRangeIdsForDate(dec10).isEmpty())
        repo.pruneExpired(dec11)

        val remaining = repo.getRecords()
        assertEquals(2, remaining.size)
        assertEquals(listOf("2026-12-11", "2026-12-12"), remaining.map { it.shiftDateIso })
    }

    @Test
    fun removeByIdDateRangeAndClearAllUpdateReactiveFlow() = runBlocking {
        val repo = BookingSuccessLogRepository(store) { today }
        val dec14 = LocalDate.of(2026, 12, 14)
        val rec1 = repo.recordSuccess(dec14, "06:00", "08:00")!!
        repo.recordSuccess(dec14, "22:00", "24:00")!!

        repo.removeById(rec1.id)
        assertEquals(listOf("22:00-24:00"), repo.getRecords().map { it.canonicalRangeId })

        repo.removeByDateAndRange("2026-12-14", "22:00-00:00")
        assertTrue(repo.getRecords().isEmpty())

        repo.recordSuccess(dec14, "16:00", "18:00")
        assertEquals(1, repo.getRecords().size)
        repo.clearAll()
        assertTrue(repo.observeRecords().first().isEmpty())
        assertNull(repo.recordSuccess(dec14, "invalid", "18:00"))
    }

    @Test fun sourceAndZoneIdentitySurviveReopenAndOnlyEligibleRecordsCompleteADay() = runBlocking {
        val repo = BookingSuccessLogRepository(store) { today }
        val date = LocalDate.of(2026, 12, 14)
        val simulator = "com.autoregistershift.simulator"
        val live = "com.grabtaxi.driver2"
        val good = repo.recordSuccess(date, "06:00", "08:00", "Hải Châu", targetPackage = simulator)!!
        val wrongZone = repo.recordSuccess(date, "06:00", "08:00", "Sơn Trà", targetPackage = simulator)!!
        val otherApp = repo.recordSuccess(date, "06:00", "08:00", "Hải Châu", targetPackage = live)!!
        assertEquals(3, BookingSuccessLogRepository(store) { today }.getRecords().size)
        assertTrue(good.canCancelForTarget(simulator))
        assertTrue(!good.canCancelForTarget(live))
        assertTrue(!good.copy(targetPackage = "").canCancelForTarget(simulator))
        repo.removeById(wrongZone.id)
        assertEquals(setOf(good.id, otherApp.id), repo.getRecords().map { it.id }.toSet())
        assertEquals(setOf("06:00-08:00"), repo.getBookedRangeIdsForDate(date, simulator, setOf("Hải Châu")))
        assertTrue(repo.getBookedRangeIdsForDate(date, simulator, setOf("Sơn Trà")).isEmpty())
        repo.removeById(good.id)
        assertTrue(repo.getBookedRangeIdsForDate(date, simulator, setOf("Hải Châu")).isEmpty())
        assertEquals(setOf("06:00-08:00"), repo.getBookedRangeIdsForDate(date, live, setOf("Hải Châu")))
    }

    @Test fun legacyRowsRemainVisibleButCannotCancelOrSatisfyKnownSourceCompletion() = runBlocking {
        store.edit { it[stringPreferencesKey("booking_success_records")] =
            "legacy\t2026-12-14\t1\t06:00\t08:00\tHải Châu\t100" }
        val repo = BookingSuccessLogRepository(store) { today }
        val record = repo.getRecords().single()
        assertEquals("", record.targetPackage)
        assertTrue(!record.canCancelForTarget("com.grabtaxi.driver2"))
        assertTrue(repo.getBookedRangeIdsForDate(LocalDate.of(2026, 12, 14),
            "com.grabtaxi.driver2", setOf("Hải Châu")).isEmpty())
    }

    @Test fun wrongZoneAndOtherOriginRowsDoNotMarkSelectedDayComplete() = runBlocking {
        val repo = BookingSuccessLogRepository(store) { today }
        val day = LocalDate.of(2026, 12, 14)
        val target = "com.autoregistershift.simulator"
        repo.recordSuccess(day, "06:00", "08:00", "Sơn Trà", targetPackage = target)
        repo.recordSuccess(day, "06:00", "08:00", "Hải Châu", targetPackage = "com.grabtaxi.driver2")
        val eligible = repo.getBookedRangeIdsForDate(day, target, setOf("Hải Châu"))
        val settings = AppSettings(targetPackage = target, selectedDaysOfWeek = setOf(1), selectedShiftIds = setOf("06:00-08:00"))
        assertTrue(eligible.isEmpty())
        assertEquals(listOf(day), DaySelectionPolicy.pendingTargets(settings, mapOf(day to eligible), day).map { it.date })
        assertTrue(!DaySelectionPolicy.allDesiredDaysComplete(settings, mapOf(day to eligible), day))
    }
}
