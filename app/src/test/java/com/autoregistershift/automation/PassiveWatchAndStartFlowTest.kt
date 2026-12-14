package com.autoregistershift.automation

import com.autoregistershift.automation.agents.GrabZoneFilterPolicy
import com.autoregistershift.automation.agents.PollingSniperAgent
import com.autoregistershift.model.AppSettings
import com.autoregistershift.model.PeakHourZone
import com.autoregistershift.model.ShiftInfo
import com.autoregistershift.model.TargetShift
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PassiveWatchAndStartFlowTest {
    private val settings = AppSettings()

    @Test
    fun healthyScheduleWaitsTwoToFiveMinutesWhileBookingVisibleSlotImmediately() {
        val samples = ArrayDeque(listOf(0.0, 0.5, 1.0))
        val tracker = PassiveWatchTracker(
            minRefreshMs = settings.minRefreshIntervalMs,
            maxRefreshMs = settings.maxRefreshIntervalMs,
            sampler = { samples.removeFirst() }
        )

        val firstInterval = tracker.resetHealthySchedule(activeNowMs = 1_000L)
        assertEquals(120_000L, firstInterval)
        assertFalse(tracker.isLoadErrorActive)
        assertEquals(0, tracker.errorRetryCount)
        assertEquals(120_000L, tracker.remainingHealthyWaitMs(1_000L))
        assertEquals(50_000L + 120_000L, tracker.nextRefreshEpochMs(1_000L, 50_000L, watchingAndUnpaused = true))
        assertNull(tracker.nextRefreshEpochMs(1_000L, 50_000L, watchingAndUnpaused = false))

        // Mid-window with no eligible slot: stay in passive watch (never aggressive reload).
        assertFalse(tracker.isHealthyRefreshDue(60_000L))
        assertEquals(
            PassiveWatchAction.PASSIVE_WAIT,
            PassiveWatchPolicy.decide(
                health = WatchScheduleHealth.HEALTHY_EMPTY,
                hasEligibleSlot = false,
                manualRefreshRequested = false,
                healthyRefreshDue = false,
                selectedZoneCount = 1
            )
        )

        // Matching shift drops mid-window: book immediately without waiting for timer expiry.
        assertEquals(
            PassiveWatchAction.BOOK_VISIBLE_SLOT,
            PassiveWatchPolicy.decide(
                health = WatchScheduleHealth.HEALTHY_WITH_SLOTS,
                hasEligibleSlot = true,
                manualRefreshRequested = false,
                healthyRefreshDue = false,
                selectedZoneCount = 1
            )
        )
        assertEquals(
            PreRefreshDecision.PASSIVE_WATCH,
            PreRefreshDecisionPolicy.choose(
                loading = false,
                detectedSlot = false,
                visibleTimeRange = false,
                fallbackEnabled = false,
                passiveWatch = true,
                loadError = false,
                refreshDue = false
            )
        )
        assertEquals(
            PreRefreshDecision.USE_VISIBLE_SLOT,
            PreRefreshDecisionPolicy.choose(
                loading = false,
                detectedSlot = true,
                visibleTimeRange = true,
                fallbackEnabled = false,
                passiveWatch = true,
                loadError = false,
                refreshDue = true
            )
        )

        // Manual refresh triggers immediately before deadline.
        assertEquals(
            PassiveWatchAction.MANUAL_REFRESH,
            PassiveWatchPolicy.decide(
                health = WatchScheduleHealth.HEALTHY_EMPTY,
                hasEligibleSlot = false,
                manualRefreshRequested = true,
                healthyRefreshDue = false,
                selectedZoneCount = 2
            )
        )

        // Deadline reached: refresh single zone or rotate when multiple zones are configured.
        assertTrue(tracker.isHealthyRefreshDue(121_000L))
        assertEquals(
            PassiveWatchAction.HEALTHY_REFRESH,
            PassiveWatchPolicy.decide(
                health = WatchScheduleHealth.HEALTHY_EMPTY,
                hasEligibleSlot = false,
                manualRefreshRequested = false,
                healthyRefreshDue = true,
                selectedZoneCount = 1
            )
        )
        assertEquals(
            PassiveWatchAction.ROTATE_ZONE,
            PassiveWatchPolicy.decide(
                health = WatchScheduleHealth.HEALTHY_EMPTY,
                hasEligibleSlot = false,
                manualRefreshRequested = false,
                healthyRefreshDue = true,
                selectedZoneCount = 3
            )
        )

        // Subsequent samples span midpoint (210s) and upper bound (300s).
        assertEquals(210_000L, tracker.resetHealthySchedule(activeNowMs = 121_000L))
        assertEquals(300_000L, tracker.resetHealthySchedule(activeNowMs = 331_000L))
    }

    @Test
    fun healthyRefreshSamplingClampsBoundsAndHandlesNonFiniteInput() {
        assertEquals(120_000L, PassiveWatchPolicy.sampleHealthyIntervalMs(500L, 1_000L, 0.5))
        assertEquals(300_000L, PassiveWatchPolicy.sampleHealthyIntervalMs(600_000L, 900_000L, 0.5))
        assertEquals(180_000L, PassiveWatchPolicy.sampleHealthyIntervalMs(180_000L, 120_000L, 1.0))
        assertEquals(210_000L, PassiveWatchPolicy.sampleHealthyIntervalMs(120_000L, 300_000L, Double.NaN))
        assertEquals(210_000L, PassiveWatchPolicy.sampleHealthyIntervalMs(120_000L, 300_000L, Double.POSITIVE_INFINITY))
    }

    @Test
    fun loadErrorRepeatsWithBoundedBackoffUntilHealthyThenResetsTwoToFiveMinuteWindow() {
        val tracker = PassiveWatchTracker(
            minRefreshMs = 120_000L,
            maxRefreshMs = 300_000L,
            sampler = { 0.5 }
        )
        tracker.resetHealthySchedule(activeNowMs = 10_000L)
        assertNotNull(tracker.nextRefreshEpochMs(10_000L, 100_000L, watchingAndUnpaused = true))

        assertEquals(
            PassiveWatchAction.RECOVER_LOAD_ERROR,
            PassiveWatchPolicy.decide(
                health = WatchScheduleHealth.LOAD_ERROR,
                hasEligibleSlot = false,
                manualRefreshRequested = false,
                healthyRefreshDue = false,
                selectedZoneCount = 1
            )
        )

        val expectedBackoffs = listOf(1_200L, 2_000L, 3_000L, 4_000L, 5_000L, 5_000L, 5_000L)
        expectedBackoffs.forEachIndexed { index, expectedDelay ->
            val delayMs = tracker.recordErrorRetryAttempt()
            assertEquals(expectedDelay, delayMs)
            assertTrue(tracker.isLoadErrorActive)
            assertEquals(index + 1, tracker.errorRetryCount)
            assertNull(tracker.nextRefreshEpochMs(20_000L, 200_000L, watchingAndUnpaused = true))
        }

        // Recovery clears error flag & counter and restores the randomized 2-5 min healthy countdown.
        val recoveredInterval = tracker.resetHealthySchedule(activeNowMs = 50_000L)
        assertEquals(210_000L, recoveredInterval)
        assertFalse(tracker.isLoadErrorActive)
        assertEquals(0, tracker.errorRetryCount)
        assertEquals(260_000L, tracker.nextRefreshActiveAtMs)
        assertEquals(300_000L + 210_000L, tracker.nextRefreshEpochMs(50_000L, 300_000L, watchingAndUnpaused = true))
    }

    @Test
    fun loadErrorPolicyDetectsFailuresWithoutFlaggingHealthyEmptyOrRateLimitScreens() {
        val errorMessages = listOf(
            "Không thể tải danh sách ca",
            "Lỗi mạng, không thể kết nối máy chủ",
            "Đã xảy ra lỗi. Vui lòng thử lại",
            "Hết thời gian chờ kết nối",
            "Thiết bị đang ngoại tuyến",
            "Something went wrong",
            "Unable to load shifts",
            "Network error",
            "Request timed out",
            "You are offline"
        )
        for (message in errorMessages) {
            val result = LoadErrorPolicy.assess(
                visibleTexts = listOf("Lịch nhận cuốc", message),
                clickableActionLabels = listOf("Thử lại"),
                configuredErrorMarkers = settings.networkErrorTexts,
                configuredNoSlotMarkers = settings.noSlotTexts,
                configuredRateLimitMarkers = settings.refreshRateLimitTexts,
                hasVisibleSlots = false,
                loading = false,
                isProhibited = false
            )
            assertTrue("Expected load error for: $message", result.isLoadError)
            assertEquals("Thử lại", result.matchedRetryLabel)
        }

        // Empty schedule with only an explicit retry button is treated as a load error.
        val retryOnly = LoadErrorPolicy.assess(
            visibleTexts = listOf("Lịch nhận cuốc", "Tải lại"),
            clickableActionLabels = listOf("Tải lại"),
            configuredErrorMarkers = settings.networkErrorTexts,
            configuredNoSlotMarkers = settings.noSlotTexts,
            configuredRateLimitMarkers = settings.refreshRateLimitTexts,
            hasVisibleSlots = false,
            loading = false,
            isProhibited = false
        )
        assertTrue(retryOnly.isLoadError)
        assertEquals("Tải lại", retryOnly.matchedRetryLabel)

        // Healthy Grab empty screen (including live Grab typo "laị") — must NOT reload loop.
        val healthyEmpty = LoadErrorPolicy.assess(
            visibleTexts = listOf(
                "Lịch nhận cuốc",
                "Hiện chưa có cuốc xe nào",
                "Vui lòng thử lại hoặc chuyển sang ngày khác."
            ),
            clickableActionLabels = emptyList(),
            configuredErrorMarkers = settings.networkErrorTexts,
            configuredNoSlotMarkers = settings.noSlotTexts,
            configuredRateLimitMarkers = settings.refreshRateLimitTexts,
            hasVisibleSlots = false,
            loading = false,
            isProhibited = false
        )
        assertFalse(healthyEmpty.isLoadError)
        assertTrue(healthyEmpty.hasHealthyEmptyText)

        val healthyEmptyLiveTypo = LoadErrorPolicy.assess(
            visibleTexts = listOf(
                "Lịch nhận cuốc",
                "Hiện chưa có cuốc xe nào",
                "Vui lòng thử laị hoặc chuyển sang ngày khác."
            ),
            clickableActionLabels = emptyList(),
            configuredErrorMarkers = settings.networkErrorTexts,
            configuredNoSlotMarkers = settings.noSlotTexts,
            configuredRateLimitMarkers = settings.refreshRateLimitTexts,
            hasVisibleSlots = false,
            loading = false,
            isProhibited = false
        )
        assertFalse(healthyEmptyLiveTypo.isLoadError)
        assertTrue(healthyEmptyLiveTypo.hasHealthyEmptyText)

        // Rate-limit notice must stay separated from aggressive error recovery.
        val rateLimited = LoadErrorPolicy.assess(
            visibleTexts = listOf(
                "Lịch nhận cuốc",
                "Bạn đang kiểm tra cuốc xe quá thường xuyên. Vui lòng thử lại sau ít phút."
            ),
            clickableActionLabels = listOf("Đóng"),
            configuredErrorMarkers = settings.networkErrorTexts,
            configuredNoSlotMarkers = settings.noSlotTexts,
            configuredRateLimitMarkers = settings.refreshRateLimitTexts,
            hasVisibleSlots = false,
            loading = false,
            isProhibited = false
        )
        assertFalse(rateLimited.isLoadError)
        assertTrue(rateLimited.hasRateLimitNotice)

        // CAPTCHA / OTP screen must never be treated as a reloadable error.
        val captcha = LoadErrorPolicy.assess(
            visibleTexts = listOf("Không thể tải", "CAPTCHA"),
            clickableActionLabels = listOf("Thử lại"),
            configuredErrorMarkers = settings.networkErrorTexts,
            configuredNoSlotMarkers = settings.noSlotTexts,
            configuredRateLimitMarkers = settings.refreshRateLimitTexts,
            hasVisibleSlots = false,
            loading = false,
            isProhibited = true
        )
        assertFalse(captcha.isLoadError)

        // Cleanup dialog policy still rejects retry controls.
        assertFalse(DialogActionPolicy.isDismissAction("Thử lại"))
        assertFalse(DialogActionPolicy.isDismissAction("Retry"))
    }

    @Test
    fun rateLimitedBannerWaitsUntilWindowExpiryThenRefreshesOrRotatesAndAllowsManualRefresh() {
        assertEquals(
            PassiveWatchAction.WAIT_RATE_LIMIT,
            PassiveWatchPolicy.decide(
                health = WatchScheduleHealth.RATE_LIMITED,
                hasEligibleSlot = true,
                manualRefreshRequested = false,
                healthyRefreshDue = false,
                selectedZoneCount = 1
            )
        )
        assertEquals(
            PassiveWatchAction.MANUAL_REFRESH,
            PassiveWatchPolicy.decide(
                health = WatchScheduleHealth.RATE_LIMITED,
                hasEligibleSlot = false,
                manualRefreshRequested = true,
                healthyRefreshDue = true,
                selectedZoneCount = 2
            )
        )
        assertEquals(
            PassiveWatchAction.HEALTHY_REFRESH,
            PassiveWatchPolicy.decide(
                health = WatchScheduleHealth.RATE_LIMITED,
                hasEligibleSlot = false,
                manualRefreshRequested = false,
                healthyRefreshDue = true,
                selectedZoneCount = 1
            )
        )
        assertEquals(
            PassiveWatchAction.ROTATE_ZONE,
            PassiveWatchPolicy.decide(
                health = WatchScheduleHealth.RATE_LIMITED,
                hasEligibleSlot = false,
                manualRefreshRequested = false,
                healthyRefreshDue = true,
                selectedZoneCount = 2
            )
        )
    }

    @Test
    fun allNineTwoHourSlotsMatchCleanlyWithStrictBoundariesAndMidnightEnd() {
        val zone = PeakHourZone("z1", "com.grabtaxi.driver2", "Đà Nẵng_Khu 1", 1L)
        val expectedIds = listOf(
            "06:00-08:00", "08:00-10:00", "10:00-12:00",
            "12:00-14:00", "14:00-16:00", "16:00-18:00",
            "18:00-20:00", "20:00-22:00", "22:00-24:00"
        )
        assertEquals(expectedIds, TargetShift.entries.map { it.id })

        for (slot in TargetShift.entries) {
            val agent = PollingSniperAgent(
                settings.copy(selectedShiftIds = setOf(slot.id), selectedZoneIds = setOf(zone.id))
            )
            for (candidate in TargetShift.entries) {
                val shift = ShiftInfo("2026-12-10", candidate.startTime, candidate.endTime, content = zone.label)
                assertEquals(
                    "selected=${slot.id} candidate=${candidate.id}",
                    slot == candidate,
                    agent.matches(shift, zone)
                )
            }
        }

        // Single-digit padding, Unicode dashes, and 22:00-00:00 <-> 22:00-24:00 canonicalization.
        assertEquals("06:00" to "08:00", SlotRangePolicy.singleRange("6:00–8:00 Còn chỗ"))
        assertEquals("22:00" to "24:00", SlotRangePolicy.singleRange("22:00 - 24:00 Còn chỗ"))
        assertEquals("22:00" to "24:00", SlotRangePolicy.singleRange("22:00–00:00 Còn chỗ"))
        assertEquals("22:00" to "24:00", SlotRangePolicy.singleRange("22:00-24:00 22:00-00:00 ${zone.label}"))
        assertEquals("22:00" to "24:00", SlotRangePolicy.fallbackRange(listOf("22:00", "00:00")))
        assertNull(SlotRangePolicy.singleRange("06:00-08:00 Khu A 08:00-10:00 Khu B"))
        assertNull(SlotRangePolicy.singleRange("08:00-08:00"))
        assertNull(SlotRangePolicy.singleRange("10:00-08:00"))
        assertEquals("00:00" to "02:00", SlotRangePolicy.singleRange("00:00-02:00"))

        val lateAgent = PollingSniperAgent(
            settings.copy(selectedShiftIds = setOf("22:00-24:00"), selectedZoneIds = setOf(zone.id))
        )
        assertTrue(lateAgent.matches(ShiftInfo("2026-12-10", "22:00", "00:00", content = "Còn chỗ"), zone))
        assertFalse(lateAgent.matches(ShiftInfo("2026-12-10", "20:00", "24:00", content = "Còn chỗ"), zone))
    }

    @Test
    fun startFlowLaunchesTargetNavigatesAndSelectsConfiguredZoneInOrder() = runBlocking {
        val steps = mutableListOf<String>()
        var foreground = false
        val result = StartFlowCoordinator.prepare(
            launchTarget = true,
            probeCurrentZone = true,
            selectedZoneLabels = listOf("Đà Nẵng_Khu 1", "Hải Châu"),
            preferredZoneIndex = 0,
            onPhase = { phase, _ -> steps += "phase:$phase" },
            launch = {
                steps += "launch"
                foreground = true
                true
            },
            isTargetForeground = { foreground },
            resumeCurrentZone = { labels ->
                steps += "resume:${labels.size}"
                null
            },
            openZone = { label ->
                steps += "open:$label"
                true
            }
        )

        assertEquals(StartFlowResult.Ready(zoneIndex = 0, reusedCurrentZone = false), result)
        assertEquals(
            listOf(
                "phase:LAUNCHING",
                "launch",
                "phase:NAVIGATING",
                "resume:2",
                "phase:SELECTING_ZONE",
                "open:Đà Nẵng_Khu 1"
            ),
            steps
        )
    }

    @Test
    fun startFlowReusesVerifiedOpenZoneWithoutReopeningAndFailsFastOnLaunchError() = runBlocking {
        var openCalled = false
        val reused = StartFlowCoordinator.prepare(
            launchTarget = true,
            probeCurrentZone = true,
            selectedZoneLabels = listOf("Đà Nẵng_Khu 1", "Hải Châu"),
            preferredZoneIndex = 0,
            onPhase = { _, _ -> },
            launch = { true },
            isTargetForeground = { true },
            resumeCurrentZone = { "hải châu" },
            openZone = { openCalled = true; true }
        )
        assertEquals(StartFlowResult.Ready(zoneIndex = 1, reusedCurrentZone = true), reused)
        assertFalse(openCalled)

        var resumedAfterFailedLaunch = false
        val failedLaunch = StartFlowCoordinator.prepare(
            launchTarget = true,
            probeCurrentZone = true,
            selectedZoneLabels = listOf("Hải Châu"),
            preferredZoneIndex = 0,
            onPhase = { _, _ -> },
            launch = { false },
            isTargetForeground = { false },
            resumeCurrentZone = { resumedAfterFailedLaunch = true; null },
            openZone = { openCalled = true; true }
        )
        assertTrue(failedLaunch is StartFlowResult.Failed)
        assertFalse(resumedAfterFailedLaunch)
        assertFalse(openCalled)

        var launchedWhenEmpty = false
        var openedScheduleWithoutZoneChange = false
        var touchedZoneFilterWhenEmpty = false
        val emptyZones = StartFlowCoordinator.prepare(
            launchTarget = true,
            probeCurrentZone = true,
            selectedZoneLabels = emptyList(),
            preferredZoneIndex = 0,
            onPhase = { _, _ -> },
            launch = { launchedWhenEmpty = true; true },
            isTargetForeground = { true },
            ensureScheduleWithoutZoneChange = { openedScheduleWithoutZoneChange = true; true },
            resumeCurrentZone = { touchedZoneFilterWhenEmpty = true; null },
            openZone = { touchedZoneFilterWhenEmpty = true; true }
        )
        assertEquals(StartFlowResult.Ready(zoneIndex = 0, reusedCurrentZone = true), emptyZones)
        assertTrue(launchedWhenEmpty)
        assertTrue(openedScheduleWithoutZoneChange)
        assertFalse(touchedZoneFilterWhenEmpty)
    }

    @Test
    fun manualRefreshButtonAndGrabErrorHostEvidenceAreStrictlyScoped() {
        assertTrue(RunButtonPolicy.canManualRefresh(StateSnapshot(watchPhase = WatchPhase.WATCHING)))
        assertTrue(RunButtonPolicy.canManualRefresh(StateSnapshot(watchPhase = WatchPhase.ERROR_RETRYING)))
        assertFalse(RunButtonPolicy.canManualRefresh(StateSnapshot(watchPhase = WatchPhase.PAUSED)))
        assertFalse(RunButtonPolicy.canManualRefresh(StateSnapshot(watchPhase = WatchPhase.STOPPED)))
        assertFalse(RunButtonPolicy.canManualRefresh(StateSnapshot(watchPhase = WatchPhase.REFRESHING)))

        assertTrue(
            GrabZoneFilterPolicy.isErrorHostEvidence(
                targetPackage = GrabZoneFilterPolicy.PACKAGE,
                resourceIds = listOf("com.grabtaxi.driver2:id/quick_filter_rv"),
                labels = listOf("Lịch nhận cuốc", "Không thể tải"),
                hasDetail = false
            )
        )
        assertFalse(
            GrabZoneFilterPolicy.isErrorHostEvidence(
                targetPackage = GrabZoneFilterPolicy.PACKAGE,
                resourceIds = listOf("com.grabtaxi.driver2:id/fl_home_root"),
                labels = listOf("Lịch nhận cuốc"),
                hasDetail = false
            )
        )
        assertFalse(
            GrabZoneFilterPolicy.isErrorHostEvidence(
                targetPackage = GrabZoneFilterPolicy.PACKAGE,
                resourceIds = listOf("com.grabtaxi.driver2:id/rv_zone_filters"),
                labels = listOf("Lịch nhận cuốc"),
                hasDetail = false
            )
        )
        assertFalse(
            GrabZoneFilterPolicy.isErrorHostEvidence(
                targetPackage = GrabZoneFilterPolicy.PACKAGE,
                resourceIds = listOf("com.grabtaxi.driver2:id/quick_filter_rv"),
                labels = listOf("Lịch nhận cuốc"),
                hasDetail = true
            )
        )
        assertFalse(
            GrabZoneFilterPolicy.isErrorHostEvidence(
                targetPackage = "other.app",
                resourceIds = listOf("com.grabtaxi.driver2:id/quick_filter_rv"),
                labels = listOf("Lịch nhận cuốc"),
                hasDetail = false
            )
        )

        // Grab's bottom job_board_tabs exposes both tabs even while already on Lịch nhận cuốc.
        assertFalse(
            GrabZoneFilterPolicy.isMyJobsTabEvidence(
                targetPackage = GrabZoneFilterPolicy.PACKAGE,
                resourceIds = listOf(
                    "com.grabtaxi.driver2:id/quick_filter_rv",
                    "com.grabtaxi.driver2:id/jobs_rv",
                    "com.grabtaxi.driver2:id/job_board_tabs"
                ),
                labels = listOf("Lịch nhận cuốc", "Tìm kiếm", "Cuốc xe của tôi")
            )
        )
        assertTrue(
            GrabZoneFilterPolicy.isMyJobsTabEvidence(
                targetPackage = GrabZoneFilterPolicy.PACKAGE,
                resourceIds = listOf("com.grabtaxi.driver2:id/job_board_tabs"),
                labels = listOf("Tìm kiếm", "Cuốc xe của tôi")
            )
        )
        assertTrue(
            GrabZoneFilterPolicy.isHomeEvidence(
                targetPackage = GrabZoneFilterPolicy.PACKAGE,
                resourceIds = listOf("com.grabtaxi.driver2:id/fl_home_root")
            )
        )
        assertTrue(
            GrabZoneFilterPolicy.isHomeEvidence(
                targetPackage = GrabZoneFilterPolicy.PACKAGE,
                resourceIds = listOf("com.grabtaxi.driver2:id/home_bottom_navigation")
            )
        )
        assertFalse(
            GrabZoneFilterPolicy.isHomeEvidence(
                targetPackage = GrabZoneFilterPolicy.PACKAGE,
                resourceIds = listOf("com.grabtaxi.driver2:id/quick_filter_rv", "com.grabtaxi.driver2:id/jobs_rv")
            )
        )
        assertFalse(
            GrabZoneFilterPolicy.isHomeEvidence(
                targetPackage = "other.app",
                resourceIds = listOf("com.grabtaxi.driver2:id/fl_home_root")
            )
        )
        // Rate-limited Tìm kiếm screen hides quick_filter_rv and title but keeps jobs_rv / jobs_swipe_refresh.
        assertFalse(
            GrabZoneFilterPolicy.isMyJobsTabEvidence(
                targetPackage = GrabZoneFilterPolicy.PACKAGE,
                resourceIds = listOf(
                    "com.grabtaxi.driver2:id/jobs_swipe_refresh",
                    "com.grabtaxi.driver2:id/jobs_rv",
                    "com.grabtaxi.driver2:id/job_board_tabs"
                ),
                labels = listOf(
                    "Bạn đang kiểm tra cuốc xe quá thường xuyên. Vui lòng thao tác chậm hơn và thử lại sau ít phút",
                    "Tìm kiếm",
                    "Cuốc xe của tôi"
                )
            )
        )
    }
}
