package com.autoregistershift

import android.app.UiAutomation
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.provider.Settings
import android.view.accessibility.AccessibilityNodeInfo
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.autoregistershift.automation.AutomationController
import com.autoregistershift.automation.AutomationState
import com.autoregistershift.data.BookingSuccessLogRepository
import com.autoregistershift.data.LogRepository
import com.autoregistershift.data.SettingsRepository
import com.autoregistershift.data.ShiftHistoryRepository
import com.autoregistershift.data.ZoneRepository
import com.autoregistershift.data.appDataStore
import com.autoregistershift.data.bookingSuccessDataStore
import com.autoregistershift.model.AppSettings
import com.autoregistershift.model.SIMULATOR_PACKAGE
import com.autoregistershift.service.AutoRegisterAccessibilityService
import com.autoregistershift.service.FloatingOverlayService
import java.io.FileInputStream
import java.time.LocalDate
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Real Accessibility interactions; only the explicit local Simulator receives actions. */
@RunWith(AndroidJUnit4::class)
class PerDaySimulatorDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private lateinit var automation: UiAutomation
    private var savedSettings: Preferences? = null
    private var savedSuccess: Preferences? = null
    private val today get() = LocalDate.now()

    @Before fun setup() = runBlocking {
        automation = instrumentation.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        savedSettings = context.appDataStore.data.first()
        savedSuccess = context.bookingSuccessDataStore.data.first()
        onMain { AutomationController.stop(); FloatingOverlayService.hide(context) }
        if (AutoRegisterAccessibilityService.instance == null) reconnectService()
        await("accessibility connected", 15_000) { AutoRegisterAccessibilityService.instance != null }
        context.bookingSuccessDataStore.updateData { emptyPreferences() }
        ShiftHistoryRepository(context).clear()
        val zones = ZoneRepository(context).replaceDiscovered(SIMULATOR_PACKAGE, listOf("Hải Châu", "Sơn Trà", "Thanh Khê"))
        SettingsRepository(context).update {
            AppSettings(targetPackage = SIMULATOR_PACKAGE, dryRunMode = true,
                selectedShiftIds = setOf("06:00-08:00"),
                selectedZoneIds = zones.filter { it.label == "Hải Châu" }.map { it.id }.toSet(),
                showOverlay = false, soundOnSuccess = false, vibrateOnSuccess = false,
                continuousMode = false, maxRunMinutes = 3, maxRegistrations = 2,
                maxClicksPerMinute = 120, antiDetectionEnabled = false)
        }
    }

    @After fun cleanup() = runBlocking {
        onMain { AutomationController.stop() }
        SystemClock.sleep(500)
        savedSettings?.let { backup -> context.appDataStore.updateData { backup } }
        savedSuccess?.let { backup -> context.bookingSuccessDataStore.updateData { backup } }
        shell("am start -W -n ${context.packageName}/com.autoregistershift.MainActivity")
        Unit
    }

    @Test fun separateHoursForTodayAndTomorrowNeverCrossMatch() {
        val first = today
        val second = first.plusDays(1)
        runBlocking { SettingsRepository(context).update { it.copy(
            selectedDaysOfWeek = setOf(first.dayOfWeek.value, second.dayOfWeek.value),
            selectedShiftIdsByDay = mapOf(first.dayOfWeek.value to setOf("06:00-08:00"),
                second.dayOfWeek.value to setOf("08:00-10:00"))) } }
        start("normal")
        await("two distinct daily bookings", 60_000) {
            rows("stats").single()["successes"] == "2" && AutomationController.state.value.successCount == 2
        }
        onMain { AutomationController.stop() }
        val booked = rows("bookings").filter { it["status"] == "booked" }
        assertEquals(2, booked.size)
        assertEquals(setOf(first.toString() to "06:00-08:00", second.toString() to "08:00-10:00"),
            booked.map { it["shift_date"] to it["shift_id"] }.toSet())
        assertTrue(booked.all { it["zone"] == "Hải Châu" })
        assertEquals("0", rows("stats").single()["duplicates"])
        report("per_day")
    }

    @Test fun wrongTimeIsCancelledUsingActualCommittedRange() = autoCancel("wrong_time", "Hải Châu", "08:00-10:00")

    @Test fun wrongZoneIsCancelledWithoutDeletingOtherZonesSameTimeLog() {
        runBlocking { BookingSuccessLogRepository(context).recordSuccess(today, "06:00", "08:00", "Thanh Khê", targetPackage = SIMULATOR_PACKAGE) }
        autoCancel("wrong_zone", "Sơn Trà", "06:00-08:00")
        runBlocking {
            val kept = BookingSuccessLogRepository(context).getRecords()
            assertEquals(1, kept.size)
            assertEquals("Thanh Khê", kept.single().zoneName)
        }
    }

    @Test fun manualWrongZoneCancellationUsesAlertIdentity() {
        start("wrong_zone")
        await("actual wrong-zone alert", 60_000) {
            AutomationController.state.value.wrongShiftAlert?.let { it.canCancel && it.actualZone == "Sơn Trà" } == true
        }
        val alert = requireNotNull(AutomationController.state.value.wrongShiftAlert)
        assertEquals(today.toString(), alert.dateIso)
        assertEquals("06:00", alert.startTime)
        assertEquals("08:00", alert.endTime)
        assertTrue(alert.reason.contains("khu vực"))
        onMain { assertTrue(AutomationController.cancelWrongShift(context)) }
        awaitCancelled("Sơn Trà", "06:00-08:00")
        onMain { AutomationController.stop() }
        assertEquals("1", rows("stats").single()["submissions"])
        report("manual_wrong_zone")
    }

    @Test fun wrongZoneBeforeConfirmationNeverSubmits() {
        start("preconfirm_wrong_zone")
        await("explicit wrong-zone preconfirm block", 60_000) {
            runBlocking { LogRepository(context).logs.first().any { it.message.contains("Chặn xác nhận lệch ca") && it.message.contains("Khu vực") } }
        }
        onMain { AutomationController.stop() }
        val before = rows("stats").single()
        SystemClock.sleep(700)
        assertEquals("0", before["submissions"])
        assertEquals("0", rows("stats").single()["submissions"])
        assertTrue(rows("bookings").isEmpty())
        runBlocking { assertTrue(BookingSuccessLogRepository(context).getRecords().isEmpty()) }
        report("preconfirm_wrong_zone")
    }

    private fun autoCancel(scenario: String, actualZone: String, actualRange: String) {
        runBlocking { SettingsRepository(context).update { it.copy(autoCancelWrongShift = true) } }
        start(scenario)
        awaitCancelled(actualZone, actualRange)
        onMain { AutomationController.stop() }
        val bookings = rows("bookings")
        assertEquals(1, bookings.size)
        assertEquals(actualZone, bookings.single()["zone"])
        assertEquals(actualRange, bookings.single()["shift_id"])
        assertEquals("cancelled", bookings.single()["status"])
        assertEquals("1", rows("stats").single()["submissions"])
        assertEquals("0", rows("stats").single()["duplicates"])
        report(scenario)
    }

    private fun awaitCancelled(zone: String, range: String) = await("verified cancellation $zone $range", 60_000) {
        rows("bookings").any { it["zone"] == zone && it["shift_id"] == range && it["status"] == "cancelled" } &&
            runBlocking { BookingSuccessLogRepository(context).getRecords().none { it.zoneName == zone && it.canonicalRangeId == range } }
    }

    private fun start(name: String) {
        shell("am start -W -n $SIMULATOR_PACKAGE/.SimulatorActivity --ez reset true --es scenario $name --ei load_delay_ms 120 --ei booking_delay_ms 120")
        shell("am start -W -n ${context.packageName}/com.autoregistershift.MainActivity")
        await("tool foreground", 10_000) { AutoRegisterAccessibilityService.instance?.currentPackage() == context.packageName }
        onMain { AutomationController.startOrResume(context) }
    }

    private fun rows(path: String): List<Map<String, String?>> = requireNotNull(context.contentResolver.query(
        Uri.parse("content://$SIMULATOR_PACKAGE.metrics/$path"), null, null, null, null)).use { cursor ->
        buildList { while (cursor.moveToNext()) add(cursor.columnNames.associateWith { cursor.getString(cursor.getColumnIndexOrThrow(it)) }) }
    }

    private fun report(name: String) { println("PER_DAY_SIMULATOR $name stats=${rows("stats")} bookings=${rows("bookings")}") }
    private fun onMain(block: () -> Unit) = instrumentation.runOnMainSync(block)
    private fun shell(command: String): String = automation.executeShellCommand(command).use {
        FileInputStream(it.fileDescriptor).bufferedReader().use { reader -> reader.readText() }
    }
    private fun await(label: String, timeoutMs: Long, ready: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            if (ready()) return
            assertNotEquals("$label: ${AutomationController.state.value}", AutomationState.ERROR, AutomationController.state.value.state)
            SystemClock.sleep(100)
        }
        val recentLogs = runBlocking { LogRepository(context).logs.first().takeLast(8).map { it.message } }
        fail("Timeout $label; state=${AutomationController.state.value}; agent=${AutomationController.bookingState.value}; simulator=${runCatching { rows("stats") }.getOrNull()}; logs=$recentLogs")
    }

    /** Instrumentation restarts the app process; realme may require the user-authorized service to reconnect. */
    private fun reconnectService() {
        context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        SystemClock.sleep(1_000)
        fun nodes(): List<AccessibilityNodeInfo> {
            val result = mutableListOf<AccessibilityNodeInfo>()
            fun visit(node: AccessibilityNodeInfo?) {
                if (node == null) return
                result += node
                for (i in 0 until node.childCount) visit(node.getChild(i))
            }
            visit(automation.rootInActiveWindow)
            return result
        }
        repeat(16) {
            if (AutoRegisterAccessibilityService.instance != null) return
            val all = nodes()
            val consent = all.firstOrNull { it.isClickable && it.text?.toString() in setOf("Cho phép", "Allow", "Dừng", "Tắt", "OK") }
            val toggle = if (all.any { it.text?.toString() == "Giới thiệu về chức năng này" }) all.firstOrNull { it.isCheckable && it.isClickable } else null
            val navigation = all.firstOrNull { it.text?.toString() == "AutoDkCa – Trợ năng" }
                ?: all.firstOrNull { it.text?.toString() == "Ứng dụng đã tải xuống" }
            var target = consent ?: toggle ?: navigation
            while (target != null && !target.isClickable) target = target.parent
            target?.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            if (target == null) context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            SystemClock.sleep(1_000)
        }
    }
}
