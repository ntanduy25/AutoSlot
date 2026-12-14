package com.autoregistershift.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.autoregistershift.model.AppSettings
import com.autoregistershift.model.SIMULATOR_PACKAGE
import java.util.UUID
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ZoneRepositoryDeviceTest {
    private lateinit var context: Context
    private lateinit var repository: ZoneRepository
    private lateinit var databaseName: String
    private var now = 1_000L

    @Before fun setup() {
        context = ApplicationProvider.getApplicationContext()
        databaseName = "zone-test-${UUID.randomUUID()}.db"
        repository = ZoneRepository(context, databaseName) { now }
    }

    @After fun cleanup() {
        repository.closeForTests()
        context.deleteDatabase(databaseName)
    }

    @Test fun unicodeCaseAndWhitespaceVariantsKeepStableIdentity() = runBlocking {
        val first = repository.replaceDiscovered("live.app", listOf("  Quận   1 ", "QUẬN 1", "Thủ Đức"))
        assertEquals(2, first.size)
        val districtId = first.first { it.label == "Quận 1" }.id
        now = 2_000
        val second = repository.replaceDiscovered("live.app", listOf("QUẬN\u00A01", "Thu\u0309 Đu\u031B\u0301c"))
        assertEquals(districtId, second.first { it.label == "QUẬN 1" }.id)
        assertEquals(first.map { it.id }.toSet(), second.map { it.id }.toSet())
        assertTrue(second.all { it.lastSeenAtMs == 2_000L && it.isAvailable })
    }

    @Test fun completedCatalogMarksMissingZonesUnavailableAndReusesTheirIdsOnReturn() = runBlocking {
        val before = repository.replaceDiscovered("live.app", listOf("Quận 1", "Quận 7"))
        val missingId = before.first { it.label == "Quận 7" }.id
        now = 3_000
        val after = repository.replaceDiscovered("live.app", listOf("Quận 1"))
        assertEquals(2, after.size)
        assertFalse(after.first { it.id == missingId }.isAvailable)
        assertEquals(1_000L, after.first { it.id == missingId }.lastSeenAtMs)
        assertEquals(3_000L, after.first { it.label == "Quận 1" }.lastSeenAtMs)
        val recovered = repository.replaceDiscovered("live.app", listOf("Quận 1", "Quận 7"))
        assertTrue(recovered.first { it.id == missingId }.isAvailable)
    }

    @Test fun emptyOrBlankDiscoveryNeverErasesTheKnownCatalog() = runBlocking {
        val before = repository.replaceDiscovered("live.app", listOf("Quận 1", "Quận 7"))
        assertEquals(before, repository.replaceDiscovered("live.app", emptyList()))
        assertEquals(before, repository.replaceDiscovered("live.app", listOf("", "  ", "\n")))
    }

    @Test fun concurrentCatalogsWithTheSameLabelsStayIsolatedByPackage() = runBlocking {
        coroutineScope {
            launch { repository.replaceDiscovered("live.app", listOf("Quận 1", "Quận 7")) }
            launch { repository.replaceDiscovered(SIMULATOR_PACKAGE, listOf("Quận 1")) }
        }
        val live = repository.getZones("live.app")
        val test = repository.getZones(SIMULATOR_PACKAGE)
        assertEquals(2, live.size)
        assertEquals(1, test.size)
        assertNotEquals(live.first { it.label == "Quận 1" }.id, test.single().id)
        assertTrue(live.all { it.targetPackage == "live.app" })
    }

    @Test fun separateRepositoryInstancesPublishCatalogChangesToCollectors() = runBlocking {
        val other = ZoneRepository(context, databaseName) { now }
        val observed = async {
            withTimeout(5_000) { repository.zones("live.app").first { it.isNotEmpty() } }
        }
        other.replaceDiscovered("live.app", listOf("Thủ Đức"))
        assertEquals("Thủ Đức", observed.await().single().label)
    }

    @Test fun runConfigurationIsImmutableAndDryRunUsesOnlySimulatorPackage() = runBlocking {
        val settings = AppSettings(
            targetPackage = "live.app", dryRunMode = true,
            selectedShiftIds = setOf("17:00-21:00", "07:00-10:00"),
            selectedZoneIds = setOf("simulator:a"), refreshIntervalMs = 200
        )
        repository.recordRunConfiguration("run-1", settings)
        now = 9_000
        repository.recordRunConfiguration("run-1", settings.copy(refreshIntervalMs = 1000))
        context.openOrCreateDatabase(databaseName, Context.MODE_PRIVATE, null).use { database ->
            database.rawQuery("SELECT * FROM booking_runs WHERE run_id = ?", arrayOf("run-1")).use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(SIMULATOR_PACKAGE, cursor.getString(cursor.getColumnIndexOrThrow("target_package")))
                assertEquals(200L, cursor.getLong(cursor.getColumnIndexOrThrow("refresh_interval_ms")))
                assertEquals(1_000L, cursor.getLong(cursor.getColumnIndexOrThrow("created_at_ms")))
                val shifts = JSONArray(cursor.getString(cursor.getColumnIndexOrThrow("selected_shift_ids")))
                assertEquals(2, shifts.length())
                assertEquals("07:00-10:00", shifts.getString(0))
                assertFalse(cursor.moveToNext())
            }
        }
    }
}
