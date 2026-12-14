package com.autoregistershift

import android.app.UiAutomation
import android.content.Intent
import android.provider.Settings
import android.view.accessibility.AccessibilityNodeInfo
import android.net.Uri
import android.os.SystemClock
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.autoregistershift.automation.AutomationController
import com.autoregistershift.automation.AutomationState
import com.autoregistershift.data.*
import com.autoregistershift.model.AppSettings
import com.autoregistershift.model.SIMULATOR_PACKAGE
import com.autoregistershift.service.AutoRegisterAccessibilityService
import java.io.FileInputStream
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Exercises the installed distribution against the separately signed simulator. */
@RunWith(AndroidJUnit4::class)
class SimulatorSmokeDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private lateinit var automation: UiAutomation
    private var savedSettings: Preferences? = null
    private var savedSuccess: Preferences? = null

    @Before fun setup() = runBlocking {
        automation = instrumentation.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        savedSettings = context.appDataStore.data.first()
        savedSuccess = context.bookingSuccessDataStore.data.first()
        AutomationController.stop()
        if (AutoRegisterAccessibilityService.instance == null) reconnectService()
        await("enabled accessibility service", 15_000) { AutoRegisterAccessibilityService.instance != null }
        context.bookingSuccessDataStore.updateData { emptyPreferences() }
        ShiftHistoryRepository(context).clear()
        PendingRegistrationRepository(context).clear()
        val zones = ZoneRepository(context).replaceDiscovered(SIMULATOR_PACKAGE, listOf("Hải Châu"))
        SettingsRepository(context).update {
            AppSettings(targetPackage = SIMULATOR_PACKAGE, dryRunMode = true,
                selectedShiftIds = setOf("06:00-08:00"),
                selectedZoneIds = zones.filter { it.isAvailable && it.label == "Hải Châu" }.map { it.id }.toSet(),
                showOverlay = false, soundOnSuccess = false, vibrateOnSuccess = false,
                continuousMode = false, maxRunMinutes = 2, maxRegistrations = 1,
                maxClicksPerMinute = 120, antiDetectionEnabled = false)
        }
    }

    @After fun cleanup() = runBlocking {
        AutomationController.stop()
        SystemClock.sleep(500)
        savedSettings?.let { backup -> context.appDataStore.updateData { backup } }
        savedSuccess?.let { backup -> context.bookingSuccessDataStore.updateData { backup } }
        shell("am start -W -n ${context.packageName}/com.autoregistershift.MainActivity")
        Unit
    }

    @Test fun normalBookingIsConfirmedExactlyOnce() = scenario("normal", success = true)
    @Test fun accessibilityDisconnectPreservesRunAndExplicitStopPreventsRecovery() {
        startFixture("full", bookingDelayMs = 80)
        waitRaw("running fixture", 15000) { rows("stats").single()["full_failures"] == "1" }
        waitRaw("returned list", 5000) { rows("stats").single()["screen"] == "SLOTS" }
        val session = AutomationSessionStore(context)
        instrumentation.runOnMainSync { checkNotNull(AutoRegisterAccessibilityService.instance).disableSelf() }
        waitRaw("accessibility disconnected", 10000) { AutoRegisterAccessibilityService.instance == null }
        assertTrue(session.shouldRun)
        assertEquals(AutomationState.WAITING_FOR_TARGET_APP, AutomationController.state.value.state)
        reconnectService()
        waitRaw("recovered polling", 15000) { AutomationController.state.value.watchPhase ==
            com.autoregistershift.automation.WatchPhase.WATCHING }
        instrumentation.runOnMainSync { AutomationController.stop() }
        assertFalse(session.shouldRun)
        instrumentation.runOnMainSync { AutomationController.restoreIfNeeded(context) }
        SystemClock.sleep(800)
        assertEquals(AutomationState.STOPPED, AutomationController.state.value.state)
    }
    @Test fun networkFailureRetriesAndConfirmsExactlyOnce() = scenario("network_once", success = true)
    @Test fun fullShiftIsNotRecordedAndStopPreventsMoreActions() = scenario("full", success = false)
    @Test fun stolenShiftIsNotRecordedAndStopPreventsMoreActions() = scenario("stolen", success = false)
    @Test fun loadErrorRecoversAndThenBooks() = scenario("load_error", success = true)

    @Test fun delayedRegistrationResponseIsReadBeforeLeavingTheShift() {
        scenario("normal", success = true, bookingDelayMs = 1_650)
    }

    @Test fun inlineRateLimitReloadsAndExitsWithoutWaitingMinutes() {
        runBlocking { SettingsRepository(context).update { it.copy(rapidRefreshEnabled=false, selectedShiftIds=setOf("22:00-24:00")) } }
        startBounded("rate_limited_once")
        waitRaw("rate limit page",15000) { rows("stats").single()["screen"]=="SLOTS" }
        val before=rows("stats").single()["navigation_count"]!!.toInt()
        val started=SystemClock.elapsedRealtime()
        waitRaw("real reload exits inline rate notice",6000) {
            rows("stats").single()["navigation_count"]!!.toInt()>before &&
                com.autoregistershift.automation.NodeFinder().hasTimeRange(AutoRegisterAccessibilityService.instance?.currentRoot())
        }
        assertTrue(SystemClock.elapsedRealtime()-started<6000)
        assertEquals("0",rows("stats").single()["submissions"])
        AutomationController.stop()
    }
    @Test fun knownBalanceNoticeClosesAndContinuesToSchedule() {
        runBlocking { SettingsRepository(context).update { it.copy(selectedShiftIds=setOf("22:00-24:00")) } }
        startBounded("balance_notice")
        waitRaw("known balance notice dismissal and lobby",15000) { rows("stats").single()["screen"] == "SLOTS" }
        assertEquals("0",rows("stats").single()["submissions"])
        AutomationController.stop()
    }
    @Test fun stolenNoticeReturnsToListImmediately() {
        startBounded("stolen")
        waitRaw("stolen response", 12000) { rows("stats").single()["full_failures"] == "1" }
        val resultAt=SystemClock.elapsedRealtime()
        waitRaw("immediate stolen exit", 1500) { rows("stats").single()["screen"] == "SLOTS" }
        assertTrue(SystemClock.elapsedRealtime()-resultAt < 1500)
        AutomationController.stop()
    }
    @Test fun hangingDetailExitsWithinTotalBudget() = boundedFailure("hang_detail", false)
    @Test fun hangingSubmissionIsQuarantinedAndNeverResubmitted() = boundedFailure("hang_submit", true)
    @Test fun blockedReturnStopsRatherThanLooping() {
        startBounded("blocked_return")
        waitRaw("detail open", 12000) { rows("stats").single()["screen"] == "DETAIL" }
        val detailAt=SystemClock.elapsedRealtime()
        waitRaw("blocked return terminal", 5500) { AutomationController.state.value.state == AutomationState.ERROR }
        assertTrue(SystemClock.elapsedRealtime()-detailAt <= 5500)
        val before=rows("stats").single()["navigation_count"]
        SystemClock.sleep(800)
        assertEquals(before,rows("stats").single()["navigation_count"])
    }
    @Test fun persistentNetworkFailureLeavesCandidateWithinBudget() = boundedFailure("network_always", true)
    @Test fun rapidRefreshAndLobbyReentryStopCleanly() {
        runBlocking { SettingsRepository(context).update { it.copy(rapidRefreshEnabled=true,
            rapidRefreshIntervalMs=800,selectedShiftIds=setOf("22:00-24:00")) } }
        startBounded("normal")
        waitRaw("initial lobby",12000) { rows("stats").single()["screen"] == "SLOTS" }
        val nav=rows("stats").single()["navigation_count"]!!.toInt()
        waitRaw("actual rapid reload",4000) { rows("stats").single()["navigation_count"]!!.toInt() > nav }
        shell("am start -W -n $SIMULATOR_PACKAGE/.SimulatorActivity --ez reset true --es scenario normal")
        waitRaw("return after kicked to home",16000) { rows("stats").single()["screen"] == "SLOTS" }
        AutomationController.stop()
        val before=rows("stats").single()["navigation_count"]
        SystemClock.sleep(1600)
        assertEquals(before,rows("stats").single()["navigation_count"])
    }
    private fun boundedFailure(name:String, submitted:Boolean) {
        startBounded(name)
        waitRaw("detail $name",12000) { rows("stats").single()["screen"] == "DETAIL" }
        val detailAt=SystemClock.elapsedRealtime()
        waitRaw("return from $name",5500) { rows("stats").single()["screen"] == "SLOTS" }
        assertTrue(SystemClock.elapsedRealtime()-detailAt <= 5500)
        if (submitted) assertTrue(rows("stats").single()["submissions"]!!.toInt() >= 1)
        if (name=="hang_submit") {
            val before=rows("stats").single()["submissions"]
            SystemClock.sleep(2500)
            assertEquals(before,rows("stats").single()["submissions"])
            runBlocking { assertTrue(BookingSuccessLogRepository(context).getRecords().isEmpty()) }
        }
        AutomationController.stop()
        println("BOUNDED_ATTEMPT $name elapsed=${SystemClock.elapsedRealtime()-detailAt} stats=${rows("stats")}")
    }
    private fun startBounded(name:String) {
        startFixture(name, bookingDelayMs = 120)
    }
    private fun waitRaw(label:String,timeout:Long,ready:()->Boolean) {
        val end=SystemClock.elapsedRealtime()+timeout
        while(SystemClock.elapsedRealtime()<end){if(ready())return;SystemClock.sleep(30)}
        runBlocking { println("RECOVERY_LOG " + LogRepository(context).logs.first().takeLast(12)) }
        fail("Timeout $label: ${AutomationController.state.value}; stats=${rows("stats")}; root=${AutoRegisterAccessibilityService.instance?.currentPackage()}")
    }

    private fun scenario(name: String, success: Boolean, bookingDelayMs: Int = 120) {
        startFixture(name, bookingDelayMs)
        await("$name result", 60_000) {
            val stats = rows("stats").single()
            if (success) stats["successes"] == "1" && AutomationController.state.value.successCount == 1
            else stats["full_failures"] == "1" && AutomationController.state.value.fullCount >= 1
        }
        AutomationController.stop()
        SystemClock.sleep(500)
        val before = rows("stats").single()
        SystemClock.sleep(1_000)
        val after = rows("stats").single()
        assertEquals(before["submissions"], after["submissions"])
        assertEquals("0", after["duplicates"])
        assertEquals(if (success) "1" else "0", after["successes"])
        if (name == "network_once") {
            assertEquals("1", after["network_failures"])
            assertEquals("2", after["submissions"])
        }
        val bookings = rows("bookings")
        assertTrue(bookings.isNotEmpty())
        assertTrue(bookings.all { it["zone"] == "Hải Châu" && it["shift_id"] == "06:00-08:00" })
        runBlocking { assertEquals(if (success) 1 else 0, BookingSuccessLogRepository(context).getRecords().size) }
        println("SIMULATOR_SMOKE $name $after")
    }

    private fun startFixture(name: String, bookingDelayMs: Int) {
        shell("am start -W -n $SIMULATOR_PACKAGE/.SimulatorActivity --ez reset true --es scenario $name --ei load_delay_ms 120 --ei booking_delay_ms $bookingDelayMs")
        await("simulator foreground", 10_000) {
            AutoRegisterAccessibilityService.instance?.currentPackage() == SIMULATOR_PACKAGE
        }
        instrumentation.runOnMainSync { AutomationController.startOrResume(context, launchTarget = false) }
    }

    private fun rows(path: String): List<Map<String, String?>> = requireNotNull(context.contentResolver.query(
        Uri.parse("content://$SIMULATOR_PACKAGE.metrics/$path"), null, null, null, null
    )).use { cursor -> buildList {
        while (cursor.moveToNext()) add(cursor.columnNames.associateWith {
            cursor.getString(cursor.getColumnIndexOrThrow(it))
        })
    } }

    private fun await(label: String, timeout: Long, ready: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + timeout
        while (SystemClock.elapsedRealtime() < end) {
            if (ready()) return
            assertNotEquals("$label: ${AutomationController.state.value}", AutomationState.ERROR, AutomationController.state.value.state)
            SystemClock.sleep(100)
        }
        fail("Timeout $label: ${AutomationController.state.value}; agent=${AutomationController.bookingState.value}; simulator=${runCatching { rows("stats") }.getOrNull()}")
    }
    private fun reconnectService() {
        context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        SystemClock.sleep(1_000)
        fun nodes(): List<AccessibilityNodeInfo> {
            val out = mutableListOf<AccessibilityNodeInfo>()
            fun visit(n: AccessibilityNodeInfo?) {
                if (n == null) return
                out.add(n)
                for (i in 0 until n.childCount) visit(n.getChild(i))
            }
            visit(automation.rootInActiveWindow)
            return out
        }
        repeat(16) {
            if (AutoRegisterAccessibilityService.instance != null) return
            val all = nodes()
            println("ACCESSIBILITY_SETUP " + all.mapNotNull { it.text?.toString() })
            val consent = all.firstOrNull { it.text?.toString() in setOf("Cho phép", "Allow", "Dừng", "Tắt", "OK") && it.isClickable }
            val toggle = if (all.any { it.text?.toString() == "Giới thiệu về chức năng này" })
                all.firstOrNull { it.isCheckable && it.isClickable } else null
            val navigation = all.firstOrNull { it.text?.toString() == "AutoDkCa – Trợ năng" }
                ?: all.firstOrNull { it.text?.toString() == "Ứng dụng đã tải xuống" }
            var target = consent ?: toggle ?: navigation
            while (target != null && !target.isClickable) target = target.parent
            target?.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            if (target == null) context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            SystemClock.sleep(1_000)
        }
    }
    private fun shell(command: String): String = automation.executeShellCommand(command).use {
        FileInputStream(it.fileDescriptor).bufferedReader().use { reader -> reader.readText() }
    }
}
