package com.autoregistershift

import android.app.UiAutomation
import android.app.ActivityManager
import com.autoregistershift.data.AutomationSessionStore
import android.net.Uri
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.autoregistershift.automation.AutomationController
import com.autoregistershift.automation.agents.BookingPhase
import com.autoregistershift.data.SettingsRepository
import com.autoregistershift.data.ShiftHistoryRepository
import com.autoregistershift.data.ZoneRepository
import com.autoregistershift.model.AppSettings
import com.autoregistershift.model.SIMULATOR_PACKAGE
import com.autoregistershift.service.AutoRegisterAccessibilityService
import java.io.File
import java.io.FileInputStream
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** End-to-end fixture: real Accessibility service drives the separate simulator APK. */
@RunWith(AndroidJUnit4::class)
class BookingPipelineDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private lateinit var automation: UiAutomation
    private var oldServices = ""
    private var oldEnabled = ""

    @Before fun setup() {
        automation = instrumentation.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        oldServices = shell("settings get secure enabled_accessibility_services").trim()
        oldEnabled = shell("settings get secure accessibility_enabled").trim()
        AutomationController.stop()
        shell("settings put secure enabled_accessibility_services ${context.packageName}/com.autoregistershift.service.AutoRegisterAccessibilityService")
        shell("settings put secure accessibility_enabled 1")
        shell("pm grant ${context.packageName} android.permission.POST_NOTIFICATIONS")
        await("Accessibility service", 15_000) { AutoRegisterAccessibilityService.instance != null }
        runBlocking {
            ShiftHistoryRepository(context).clear()
            SettingsRepository(context).update {
                AppSettings(targetPackage = "com.example.never.launch.live", dryRunMode = true,
                    selectedShiftIds = emptySet(), selectedZoneIds = emptySet(),
                    showOverlay = false, soundOnSuccess = false, vibrateOnSuccess = false,
                    continuousMode = false, maxRunMinutes = 2, maxRegistrations = 20,
                    maxClicksPerMinute = 120, refreshIntervalMs = 200, antiDetectionEnabled = false)
            }
        }
    }

    @After fun cleanup() {
        AutomationController.stop()
        if (::automation.isInitialized) {
            if (oldServices.isBlank() || oldServices == "null") shell("settings delete secure enabled_accessibility_services")
            else shell("settings put secure enabled_accessibility_services $oldServices")
            if (oldEnabled.isBlank() || oldEnabled == "null") shell("settings delete secure accessibility_enabled")
            else shell("settings put secure accessibility_enabled $oldEnabled")
        }
    }

    @Test fun simulatorMetricsRequireMatchingSignaturePermission() {
        val permission = "$SIMULATOR_PACKAGE.permission.READ_METRICS"
        val manager = context.packageManager
        val definition = manager.getPermissionInfo(permission, 0)
        assertEquals(android.content.pm.PermissionInfo.PROTECTION_SIGNATURE,
            definition.protectionLevel and android.content.pm.PermissionInfo.PROTECTION_MASK_BASE)
        assertEquals(android.content.pm.PackageManager.PERMISSION_GRANTED,
            manager.checkPermission(permission, context.packageName))
        assertEquals(android.content.pm.PackageManager.PERMISSION_DENIED,
            manager.checkPermission(permission, "com.android.shell"))
        assertEquals(1, readRows("stats").size)
    }

    @Test fun selectedZonesAndSlotsAreBookedWithoutCrossSelectionOrDuplicates() {
        executeScenario("normal", setOf("Hải Châu", "Sơn Trà"), setOf("07:00-10:00", "17:00-21:00"), expectedSuccesses = 4)
        val stats = readRows("stats").single()
        assertEquals("4", stats["submissions"])
        assertEquals("0", stats["duplicates"])
        assertEquals("0", stats["failures"])
    }

    @Test fun aSingleNetworkFailureRetriesOnceAndPreservesConfirmation() {
        executeScenario("network_once", setOf("Thanh Khê"), setOf("10:00-14:00"), expectedSuccesses = 1)
        val stats = readRows("stats").single()
        assertEquals("2", stats["submissions"])
        assertEquals("1", stats["network_failures"])
        assertEquals("0", stats["duplicates"])
    }

    @Test fun fullShiftIsNeverCountedAsBookedAndStopPreventsFurtherSubmissions() {
        executeScenario("full", setOf("Sơn Trà"), setOf("14:00-17:00"), expectedSuccesses = 0)
        val stats = readRows("stats").single()
        val attempts = stats["submissions"]
        assertEquals("0", stats["successes"])
        AutomationController.stop()
        SystemClock.sleep(700)
        assertEquals(attempts, readRows("stats").single()["submissions"])
    }

    private fun executeScenario(scenario: String, selectedLabels: Set<String>, shifts: Set<String>, expectedSuccesses: Int) {
        val started = SystemClock.elapsedRealtime()
        shell("am start -W -n $SIMULATOR_PACKAGE/.SimulatorActivity --ez reset true --es scenario $scenario --ei load_delay_ms 120 --ei booking_delay_ms 120")
        // Emulate pressing Sync while the tool itself is in the foreground.
        shell("am start -W -n ${context.packageName}/com.autoregistershift.MainActivity")
        await("tool screen is active before pressing its button", 10_000) {
            AutoRegisterAccessibilityService.instance?.currentPackage() == context.packageName
        }
        val before = AutomationController.bookingState.value.sessionId
        instrumentation.runOnMainSync { AutomationController.syncZones(context) }
        await("discovery foreground service", 10_000) {
            @Suppress("DEPRECATION")
            context.getSystemService(ActivityManager::class.java).getRunningServices(100).any {
                it.service.className.endsWith("AutomationForegroundService") && it.foreground
            }
        }
        assertFalse("Discovery must not persist an intent to book after process death", AutomationSessionStore(context).shouldRun)
        await("zone discovery", 45_000) {
            val state = AutomationController.bookingState.value
            state.sessionId > before && state.phase in setOf(BookingPhase.STOPPED, BookingPhase.ERROR)
        }
        assertNotEquals(AutomationController.bookingState.value.message, BookingPhase.ERROR, AutomationController.bookingState.value.phase)
        val catalog = runBlocking { ZoneRepository(context).getZones(SIMULATOR_PACKAGE) }.filter { it.isAvailable }
        assertEquals(setOf("Hải Châu", "Sơn Trà", "Thanh Khê"), catalog.map { it.label }.toSet())
        runBlocking {
            SettingsRepository(context).update { it.copy(
                selectedZoneIds = catalog.filter { it.label in selectedLabels }.map { it.id }.toSet(),
                selectedShiftIds = shifts
            ) }
        }
        shell("am start -W -n ${context.packageName}/com.autoregistershift.MainActivity")
        await("tool screen is active before pressing its button", 10_000) {
            AutoRegisterAccessibilityService.instance?.currentPackage() == context.packageName
        }
        instrumentation.runOnMainSync { AutomationController.startOrResume(context) }
        await("$scenario booking", 90_000) {
            val stats = readRows("stats").single()
            val done = if (scenario == "full") stats["full_failures"]!!.toInt() >= 1
                else stats["successes"]!!.toInt() == expectedSuccesses
            done || AutomationController.bookingState.value.phase == BookingPhase.ERROR
        }
        assertNotEquals(AutomationController.bookingState.value.message, BookingPhase.ERROR, AutomationController.bookingState.value.phase)
        // Allow the validator to consume the response emitted by the simulator.
        if (expectedSuccesses > 0) await("confirmation metrics", 10_000) {
            AutomationController.bookingState.value.metrics.confirmedBookings == expectedSuccesses
        }
        else SystemClock.sleep(500)
        val rows = readRows("bookings")
        assertTrue(rows.isNotEmpty())
        assertTrue(rows.all { it["zone"] in selectedLabels && it["shift_id"] in shifts })
        assertEquals(expectedSuccesses, rows.count { it["status"] == "booked" })
        if (expectedSuccesses > 0) assertEquals(selectedLabels.size * shifts.size, rows.size)
        val metrics = AutomationController.bookingState.value.metrics
        val report = JSONObject().put("scenario", scenario).put("elapsed_ms", SystemClock.elapsedRealtime() - started)
            .put("rows", JSONArray(rows.map { JSONObject(it) })).put("stats", JSONObject(readRows("stats").single()))
            .put("selector_accuracy", rows.count { it["zone"] in selectedLabels && it["shift_id"] in shifts }.toDouble() / rows.size)
            .put("last_booking_latency_ms", metrics.lastBookingLatencyMs).put("last_poll_duration_ms", metrics.lastPollDurationMs)
            .put("confirmed_bookings", metrics.confirmedBookings).put("network_retries", metrics.networkRetries)
        File(context.filesDir, "pipeline-$scenario.json").writeText(report.toString(2))
        println("PIPELINE_RESULT $report")
    }

    private fun readRows(path: String): List<Map<String, String?>> {
        val cursor = context.contentResolver.query(Uri.parse("content://$SIMULATOR_PACKAGE.metrics/$path"), null, null, null, null)
            ?: error("Install the :simulator debug APK before running these tests")
        return cursor.use {
            buildList { while (it.moveToNext()) add(it.columnNames.associateWith { name ->
                val index = it.getColumnIndexOrThrow(name)
                if (it.isNull(index)) null else it.getString(index)
            }) }
        }
    }

    private fun shell(command: String): String = automation.executeShellCommand(command).use {
        FileInputStream(it.fileDescriptor).bufferedReader().use { reader -> reader.readText() }
    }

    private fun await(description: String, timeout: Long, ready: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + timeout
        while (SystemClock.elapsedRealtime() < deadline) {
            if (ready()) return
            SystemClock.sleep(100)
        }
        fail("Timeout $description: ${AutomationController.bookingState.value}; engine=${AutomationController.state.value}")
    }
}
