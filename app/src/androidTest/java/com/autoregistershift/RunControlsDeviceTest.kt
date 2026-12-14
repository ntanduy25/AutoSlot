package com.autoregistershift

import android.app.UiAutomation
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.autoregistershift.automation.AutomationController
import com.autoregistershift.automation.AutomationState
import com.autoregistershift.automation.agents.AgentRole
import com.autoregistershift.automation.agents.BookingPhase
import com.autoregistershift.data.AutomationSessionStore
import com.autoregistershift.data.SettingsRepository
import com.autoregistershift.data.ShiftHistoryRepository
import com.autoregistershift.data.ZoneRepository
import com.autoregistershift.model.AppSettings
import com.autoregistershift.model.SIMULATOR_PACKAGE
import com.autoregistershift.service.AutoRegisterAccessibilityService
import java.io.FileInputStream
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.dropWhile
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Control lifecycle regressions using the real Accessibility service and the separate fixture APK.
 * These tests deliberately skip physical devices and cannot launch a live booking package.
 */
@RunWith(AndroidJUnit4::class)
class RunControlsDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private lateinit var automation: UiAutomation
    private var previousServices: String? = null
    private var previousAccessibilityEnabled: String? = null
    private var previousSettings: AppSettings? = null

    @Before fun setup() {
        assumeTrue("RunControlsDeviceTest is restricted to an Android emulator", isEmulator())
        automation = instrumentation.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        previousServices = shell("settings get secure enabled_accessibility_services").trim()
        previousAccessibilityEnabled = shell("settings get secure accessibility_enabled").trim()
        previousSettings = runBlocking { SettingsRepository(context).settings.first() }
        onMain { AutomationController.stop() }
        shell("settings put secure enabled_accessibility_services ${context.packageName}/com.autoregistershift.service.AutoRegisterAccessibilityService")
        shell("settings put secure accessibility_enabled 1")
        if (Build.VERSION.SDK_INT >= 33) shell("pm grant ${context.packageName} android.permission.POST_NOTIFICATIONS")
        await("Accessibility service connected", 15_000) { AutoRegisterAccessibilityService.instance != null }
        runBlocking {
            ShiftHistoryRepository(context).clear()
            val catalog = ZoneRepository(context).replaceDiscovered(SIMULATOR_PACKAGE, listOf(TEST_ZONE))
            SettingsRepository(context).update {
                AppSettings(
                    targetPackage = "com.example.never.launch.live",
                    dryRunMode = true,
                    selectedZoneIds = setOf(catalog.single { it.label == TEST_ZONE }.id),
                    selectedShiftIds = setOf(FIRST_SHIFT),
                    continuousMode = true,
                    showOverlay = false,
                    soundOnSuccess = false,
                    vibrateOnSuccess = false,
                    antiDetectionEnabled = false,
                    refreshIntervalMs = 500,
                    waitAfterOpenSlotMs = 200,
                    registrationTimeoutMs = 3_000,
                    shiftCooldownMs = 60_000,
                    maxRunMinutes = 2,
                    maxClicksPerMinute = 120
                )
            }
        }
    }

    @After fun cleanup() {
        // An assumption may have skipped setup on a real phone; leave that device untouched.
        if (!::automation.isInitialized) return
        onMain { AutomationController.stop() }
        previousSettings?.let { original -> runBlocking { SettingsRepository(context).update { original } } }
        restoreSecureSetting("enabled_accessibility_services", previousServices)
        restoreSecureSetting("accessibility_enabled", previousAccessibilityEnabled)
    }

    @Test fun repeatedStartKeepsTheSameEngineSessionAndSelectedSchedule() {
        launchFixture(scenario = "full")
        val precedingSession = AutomationController.bookingState.value.sessionId
        onMain { repeat(12) { AutomationController.startOrResume(context) } }
        awaitPollingAfterFullResult()
        val runningSession = AutomationController.bookingState.value.sessionId
        assertEquals("A burst of Start taps must create exactly one session", precedingSession + 1, runningSession)
        val before = stats()

        onMain { repeat(12) { AutomationController.startOrResume(context) } }

        assertNoDispatchFor(1_200, before, expectedSession = runningSession)
        assertEquals("Repeated Start must not start another agent session", runningSession, AutomationController.bookingState.value.sessionId)
        assertEquals("SLOTS", stats()["screen"])
        assertEquals(TEST_ZONE, stats()["zone"])
        assertEquals("1", stats()["submissions"])
        assertEquals("0", stats()["duplicates"])
    }

    @Test fun pauseDuringPollingHoldsUntilExplicitResumeWithoutReopeningTheRegion() {
        launchFixture(scenario = "full")
        onMain { AutomationController.startOrResume(context) }
        awaitPollingAfterFullResult()
        val runningSession = AutomationController.bookingState.value.sessionId
        onMain { AutomationController.pause() }
        awaitPaused()
        val pausedStats = stats()
        val refreshesAtPause = AutomationController.state.value.refreshCount
        assertTrue(AutomationSessionStore(context).isPaused)

        assertPausedAndQuietFor(1_200, pausedStats)

        onMain { AutomationController.startOrResume(context) }
        await("polling resumed", 8_000) {
            AutomationController.state.value.state in POLLING_STATES &&
                AutomationController.state.value.refreshCount > refreshesAtPause
        }
        assertNoDispatchFor(800, pausedStats, expectedSession = runningSession)
        assertEquals("Resuming a selected schedule must preserve its navigation count", pausedStats["navigation_count"], stats()["navigation_count"])
        assertFalse(AutomationSessionStore(context).isPaused)
    }

    @Test fun restartOnTheExistingSelectedScheduleDoesNotReopenTheZone() {
        launchFixture(scenario = "full")
        onMain { AutomationController.startOrResume(context) }
        awaitPollingAfterFullResult()
        val before = stats()
        val oldSession = AutomationController.bookingState.value.sessionId
        onMain { AutomationController.stop(); AutomationController.startOrResume(context) }
        await("new run reuses current schedule", 8_000) {
            AutomationController.bookingState.value.sessionId > oldSession &&
                AutomationController.state.value.refreshCount > 0
        }
        assertEquals(before["navigation_count"], stats()["navigation_count"])
        assertEquals(before["submissions"], stats()["submissions"])
    }

    @Test fun discoveryPauseRetainsItsPhaseAndResumeDoesNotStartBooking() {
        launchFixture(scenario = "full", loadDelayMs = LOADING_DELAY_MS)
        onMain { AutomationController.syncZones(context) }
        await("discovery loading", 12_000) { stats()["screen"] == "ZONES" }
        onMain { AutomationController.pause() }
        awaitPaused()
        val before = stats()
        assertPausedAndQuietFor(LOADING_DELAY_MS + 500L, before)
        onMain { AutomationController.startOrResume(context) }
        await("discovery completed after resume", 20_000) {
            AutomationController.bookingState.value.phase == BookingPhase.STOPPED
        }
        assertEquals("0", stats()["submissions"])
        assertFalse(AutomationSessionStore(context).shouldRun)
        assertTrue(runBlocking { ZoneRepository(context).getZones(SIMULATOR_PACKAGE) }.size >= 3)
    }

    @Test fun pauseWhileOpeningTheScheduleSurvivesTheDelayedNavigationCallback() {
        launchFixture(scenario = "full", loadDelayMs = LOADING_DELAY_MS)
        onMain { AutomationController.startOrResume(context) }
        await("zone list loading before any submission", 12_000) {
            stats().let { it["screen"] == "ZONES" && it["submissions"] == "0" }
        }
        onMain { AutomationController.pause() }
        awaitPaused()
        val pausedStats = stats()
        assertEquals("ZONES", pausedStats["screen"])

        // Outlast fixture loading so a late navigator callback cannot silently resume the run.
        assertPausedAndQuietFor(LOADING_DELAY_MS + 500L, pausedStats)

        onMain { AutomationController.startOrResume(context) }
        awaitPollingAfterFullResult()
        assertEquals("1", stats()["submissions"])
        assertEquals("0", stats()["duplicates"])
    }

    @Test fun pauseDuringStartupPreventsDelayedActivationUntilTheNextStart() {
        launchFixture(scenario = "full")
        val before = stats()
        onMain {
            AutomationController.startOrResume(context)
            AutomationController.pause()
        }
        awaitPaused()
        assertPausedAndQuietFor(1_000, before)
        assertTrue("The user's paused intent is retained", AutomationSessionStore(context).isPaused)

        onMain { AutomationController.startOrResume(context) }
        awaitPollingAfterFullResult()
        assertEquals("1", stats()["submissions"])
    }

    @Test fun stopAndImmediateStartCannotBeOverwrittenByTheOldRunsCleanup() {
        launchFixture(scenario = "full", loadDelayMs = LOADING_DELAY_MS)
        onMain { AutomationController.startOrResume(context) }
        await("first run navigating", 12_000) { stats()["screen"] == "ZONES" }
        val oldSession = AutomationController.bookingState.value.sessionId

        onMain {
            AutomationController.stop()
            AutomationController.startOrResume(context)
        }

        await("replacement session active", 10_000) { AutomationController.bookingState.value.sessionId > oldSession }
        val replacementSession = AutomationController.bookingState.value.sessionId
        awaitPollingAfterFullResult()
        assertNoDispatchFor(1_200, stats(), expectedSession = replacementSession)
        assertTrue("Old cleanup must not clear the replacement run intent", AutomationSessionStore(context).shouldRun)
        assertFalse(AutomationSessionStore(context).isPaused)
        assertEquals("1", stats()["submissions"])
        assertEquals("0", stats()["duplicates"])
    }

    @Test fun stopWhileNavigatingPreventsTheNextClickAndBookingDispatch() {
        launchFixture(scenario = "full", loadDelayMs = LOADING_DELAY_MS)
        onMain { AutomationController.startOrResume(context) }
        await("zone list loading", 12_000) { stats()["screen"] == "ZONES" }
        onMain { AutomationController.stop() }
        assertEquals(AutomationState.STOPPED, AutomationController.state.value.state)
        val stoppedStats = stats()

        assertNoDispatchFor(LOADING_DELAY_MS + 500L, stoppedStats, expectedState = AutomationState.STOPPED)
        assertEquals("No booking may be dispatched after Stop", "0", stats()["submissions"])
        assertFalse(AutomationSessionStore(context).shouldRun)
    }

    @Test fun pauseDuringPendingBookingKeepsItsConfirmationAndResumesWithoutDuplicateSubmission() {
        runBlocking { SettingsRepository(context).update { it.copy(selectedShiftIds = setOf(FIRST_SHIFT, SECOND_SHIFT)) } }
        launchFixture(scenario = "normal", bookingDelayMs = 1_600)
        onMain { AutomationController.startOrResume(context) }
        await("first simulator request pending", 20_000) {
            stats().let { it["submissions"] == "1" && it["pending"] == "1" }
        }
        onMain { AutomationController.pause() }
        awaitPaused()

        // The fixture backend may finish an already submitted request while the UI run is paused.
        // Pause must prevent subsequent dispatch and preserve that confirmation for resume.
        val leftPause = runBlocking {
            withTimeoutOrNull(3_600) {
                AutomationController.state.first { it.state != AutomationState.PAUSED }
            }
        }
        assertNull("A pending response must not release Pause: $leftPause", leftPause)
        assertEquals("1", stats()["submissions"])
        assertEquals("1", stats()["successes"])
        assertEquals(BookingPhase.PAUSED, AutomationController.bookingState.value.phase)

        onMain { AutomationController.startOrResume(context) }
        await("both confirmations consumed after resume", 30_000) {
            AutomationController.bookingState.value.metrics.confirmedBookings == 2
        }
        val finalStats = stats()
        assertEquals("2", finalStats["submissions"])
        assertEquals("2", finalStats["successes"])
        assertEquals("0", finalStats["duplicates"])
    }

    @Test fun rateLimitNoticeReloadsWithinSecondsAndKeepsLiveSettings() {
        launchFixture(scenario = "rate_limited")
        onMain { AutomationController.startOrResume(context) }
        await("rate-limit page",15000) { stats()["screen"]=="SLOTS" }
        val count=stats()["navigation_count"]!!.toInt()
        await("actual rate-limit reload",6000) { stats()["navigation_count"]!!.toInt()>count }
        onMain { AutomationController.setScanInterval(context,1200) }
        runBlocking {
            assertNotNull(withTimeoutOrNull(5000) { SettingsRepository(context).settings.first { it.refreshIntervalMs==1200L } })
        }
        assertEquals(TEST_ZONE,stats()["zone"])
        assertEquals("0",stats()["submissions"])
        assertNotEquals(AutomationState.ERROR,AutomationController.state.value.state)
    }

    private fun launchFixture(scenario: String, loadDelayMs: Int = 0, bookingDelayMs: Int = 80) {
        val settings = runBlocking { SettingsRepository(context).settings.first() }
        check(settings.dryRunMode) { "Control tests must always use dry-run mode" }
        shell("am start -n $SIMULATOR_PACKAGE/.SimulatorActivity --ez reset true --es scenario $scenario --ei load_delay_ms $loadDelayMs --ei booking_delay_ms $bookingDelayMs")
        await("reset fixture at Home", 8_000) {
            stats().let { it["screen"] == "HOME" && it["submissions"] == "0" }
        }
        shell("am start -n ${context.packageName}/com.autoregistershift.MainActivity")
        await("automation UI foreground", 8_000) {
            AutoRegisterAccessibilityService.instance?.currentPackage() == context.packageName
        }
    }

    private fun awaitPollingAfterFullResult() {
        await("full result consumed and schedule polling", 35_000) {
            stats().let {
                it["full_failures"] == "1" && it["screen"] == "SLOTS" &&
                    AutomationController.state.value.state in POLLING_STATES &&
                    AutomationController.state.value.fullCount >= 1
            }
        }
        assertEquals(TEST_ZONE, stats()["zone"])
    }

    private fun awaitPaused() {
        await("controller and agent bus paused", 5_000) {
            AutomationController.state.value.state == AutomationState.PAUSED &&
                AutomationController.bookingState.value.phase == BookingPhase.PAUSED
        }
    }

    private fun assertPausedAndQuietFor(durationMs: Long, baseline: Map<String, String?>) = runBlocking {
        val unexpectedState = async(start = CoroutineStart.UNDISPATCHED) {
            withTimeoutOrNull(durationMs) {
                AutomationController.state.first { it.state != AutomationState.PAUSED }
            }
        }
        assertNoDispatchFor(durationMs, baseline, expectedState = AutomationState.PAUSED)
        assertNull("A background callback replaced Pause", unexpectedState.await())
        assertEquals(BookingPhase.PAUSED, AutomationController.bookingState.value.phase)
    }

    /** A bounded observation interval checks absence of side effects, rather than racing short sleeps. */
    private fun assertNoDispatchFor(
        durationMs: Long,
        baseline: Map<String, String?>,
        expectedState: AutomationState? = null,
        expectedSession: Long? = null
    ) = runBlocking {
        val deadline = SystemClock.elapsedRealtime() + durationMs
        do {
            val now = stats()
            assertEquals("Unexpected navigation after control action: $now", baseline["navigation_count"], now["navigation_count"])
            assertEquals("Unexpected submit after control action: $now", baseline["submissions"], now["submissions"])
            expectedState?.let { assertEquals(it, AutomationController.state.value.state) }
            expectedSession?.let {
                assertEquals(it, AutomationController.bookingState.value.sessionId)
                assertTrue("Replacement run became inactive: ${AutomationController.state.value}",
                    AutomationController.state.value.state !in setOf(AutomationState.STOPPED, AutomationState.ERROR, AutomationState.IDLE))
            }
            val remaining = deadline - SystemClock.elapsedRealtime()
            if (remaining > 0) delay(minOf(100L, remaining))
        } while (SystemClock.elapsedRealtime() < deadline)
    }

    private fun stats(): Map<String, String?> = requireNotNull(context.contentResolver.query(
        Uri.parse("content://$SIMULATOR_PACKAGE.metrics/stats"), null, null, null, null
    )) { "Install the simulator with the same signing certificate as this debug app" }.use { cursor ->
        check(cursor.moveToFirst()) { "Simulator stats must contain one row" }
        cursor.columnNames.associateWith { column ->
            val index = cursor.getColumnIndexOrThrow(column)
            if (cursor.isNull(index)) null else cursor.getString(index)
        }
    }

    private fun await(description: String, timeoutMs: Long, ready: () -> Boolean) = runBlocking {
        val completed = withTimeoutOrNull(timeoutMs) {
            while (!ready()) {
                assertNotEquals("Engine failed while awaiting $description: ${AutomationController.state.value}",
                    AutomationState.ERROR, AutomationController.state.value.state)
                delay(100)
            }
            true
        } ?: false
        assertTrue("Timed out awaiting $description; runtime=${AutomationController.bookingState.value}; state=${AutomationController.state.value}; stats=${stats()}", completed)
    }

    private fun onMain(action: () -> Unit) = instrumentation.runOnMainSync { action() }
    private fun shell(command: String): String = automation.executeShellCommand(command).use {
        FileInputStream(it.fileDescriptor).bufferedReader().use { reader -> reader.readText() }
    }

    private fun restoreSecureSetting(key: String, value: String?) {
        if (value == null) return
        if (value.isBlank() || value == "null") shell("settings delete secure $key")
        else shell("settings put secure $key $value")
    }

    private fun isEmulator(): Boolean = Build.HARDWARE in setOf("goldfish", "ranchu") ||
        Build.FINGERPRINT.startsWith("generic") || Build.FINGERPRINT.contains("emulator") ||
        Build.MODEL.contains("Android SDK built for")

    private companion object {
        const val TEST_ZONE = "Hải Châu"
        const val FIRST_SHIFT = "07:00-10:00"
        const val SECOND_SHIFT = "10:00-14:00"
        const val LOADING_DELAY_MS = 2_000
        const val RATE_NOTICE_PREFIX = "Thông báo tải thường xuyên"
        val POLLING_STATES = setOf(AutomationState.REFRESHING, AutomationState.WAITING_FOR_DATA, AutomationState.CHECKING_SLOTS)
    }
}


