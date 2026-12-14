package com.autoregistershift.automation

import com.autoregistershift.automation.agents.AgentRole
import com.autoregistershift.automation.agents.BookingEventBus
import com.autoregistershift.automation.agents.BookingPhase
import com.autoregistershift.automation.agents.PollingSniperAgent
import com.autoregistershift.automation.agents.UiConfigAgent
import com.autoregistershift.automation.agents.ValidatorFallbackAgent
import com.autoregistershift.model.AppSettings
import com.autoregistershift.model.PeakHourZone
import com.autoregistershift.model.SIMULATOR_PACKAGE
import com.autoregistershift.model.ShiftInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class BookingAgentsTest {
    private val zone = PeakHourZone("zone-1", "live.app", "Area 1", 1)
    private val settings = AppSettings(
        targetPackage = "live.app",
        selectedShiftIds = setOf("06:00-08:00", "22:00-24:00"),
        selectedZoneIds = setOf(zone.id)
    )
    private fun shift(start: String = "06:00", end: String = "08:00", content: String = "Khu vực 1") =
        ShiftInfo("2026-11-15", start, end, content = content)

    @Test fun realGrabGoldenHourCardRespectsExactSelectedRange() {
        val grabZone = PeakHourZone("danang", "com.grabtaxi.driver2", "Đà Nẵng_Khu 1", 1)
        val configured = AppSettings(targetPackage="com.grabtaxi.driver2", selectedDaysOfWeek=setOf(5,6),
            selectedZoneIds=setOf(grabZone.id), selectedShiftIds=setOf("08:00-10:00","10:00-12:00","12:00-14:00","14:00-16:00"))
        val card = ShiftInfo("2026-12-11","16:00","18:00",content="Giờ vàng Food · Đi chợ Đang có nhiều cuốc 16:00 - 18:00 GrabFood GrabMart Đà Nẵng_Khu 1")
        val agent = PollingSniperAgent(configured)
        assertFalse(agent.matches(agent.qualify(card,grabZone),grabZone))
        val selected = PollingSniperAgent(configured.copy(selectedShiftIds=setOf("16:00-18:00")))
        assertTrue(selected.matches(selected.qualify(card,grabZone),grabZone))
    }

    @Test fun onlyCoordinatorCanResumeAPausedSession() {
        val bus = BookingEventBus()
        val session = bus.begin(false, BookingPhase.POLLING, "run")
        session.publish(AgentRole.COORDINATOR, BookingPhase.PAUSED, "paused")
        session.publish(AgentRole.POLLING_SNIPER, BookingPhase.POLLING, "late snapshot")
        assertEquals(BookingPhase.PAUSED, bus.state.value.phase)
        session.publish(AgentRole.COORDINATOR, BookingPhase.NAVIGATING, "resume")
        assertEquals(BookingPhase.NAVIGATING, bus.state.value.phase)
    }

    @Test fun completedShiftIsTrackedPerZoneAndDateSoMultiDaySchedulesWork() {
        val agent = PollingSniperAgent(settings)
        assertFalse(agent.matches(shift(), zone, setOf("${zone.id}|2026-11-15|06:00-08:00")))
        assertTrue(agent.matches(shift().copy(date = "2026-11-16"), zone, setOf("${zone.id}|2026-11-15|06:00-08:00")))
        assertTrue(agent.matches(shift("22:00", "24:00"), zone, setOf("${zone.id}|2026-11-15|06:00-08:00")))
        assertFalse(agent.matches(shift("22:00", "00:00"), zone, setOf("${zone.id}|2026-11-15|22:00-24:00")))
    }

    @Test fun onlyExactSelectedWindowsMatchIncludingMidnightEndCanonicalization() {
        val agent = PollingSniperAgent(settings)
        assertTrue(agent.matches(shift("06:00", "08:00"), zone))
        assertTrue(agent.matches(shift("6:00", "8:00"), zone))
        assertTrue(agent.matches(shift("22:00", "24:00"), zone))
        assertTrue(agent.matches(shift("22:00", "00:00"), zone))
        assertFalse(agent.matches(shift("08:00", "10:00"), zone))
        assertFalse(agent.matches(shift("06:00", "10:00"), zone))
        assertFalse(agent.matches(shift("20:00", "22:00"), zone))
        assertFalse(agent.matches(shift("00:00", "02:00"), zone))
    }

    @Test fun unknownUnselectedUnavailableAndCrossPackageZonesNeverMatch() {
        val agent = PollingSniperAgent(settings)
        assertFalse(agent.matches(shift(), null))
        assertFalse(agent.matches(shift(), zone.copy(id = "zone-2")))
        assertFalse(agent.matches(shift(), zone.copy(targetPackage = "other.app")))
        assertFalse(agent.matches(shift(), zone.copy(isAvailable = false)))
    }

    @Test fun registeredAndFullCardsAreNotCandidates() {
        val agent = PollingSniperAgent(settings)
        assertFalse(agent.matches(shift(content = "Đã đăng ký"), zone))
        assertFalse(agent.matches(shift(content = "Ca đã đầy"), zone))
    }

    @Test fun historyIdentityIncludesPackageAndStableZone() {
        val agent = PollingSniperAgent(settings)
        val first = agent.qualify(shift(), zone)
        assertNotEquals(first.identifier, agent.qualify(shift(), zone.copy(id = "zone-2")).identifier)
        val dry = PollingSniperAgent(settings.copy(targetPackage = SIMULATOR_PACKAGE))
        assertNotEquals(first.identifier, dry.qualify(shift(), zone.copy(targetPackage = SIMULATOR_PACKAGE)).identifier)
        assertEquals(first.identifier, agent.qualify(shift(content = "Nội dung và số chỗ đã đổi"), zone).identifier)
        assertEquals(
            agent.qualify(shift("22:00", "00:00"), zone).identifier,
            agent.qualify(shift("22:00", "24:00"), zone).identifier
        )
    }

    @Test fun dryRunAlwaysOverridesTheSavedLiveTarget() {
        assertEquals(SIMULATOR_PACKAGE, UiConfigAgent.effective(settings.copy(dryRunMode = true)).targetPackage)
        assertEquals("live.app", UiConfigAgent.effective(settings).targetPackage)
    }

    @Test fun emptyShiftsDaysAndZonesAreAllowedAndAcceptBroadMatches() {
        val broadSettings = AppSettings(
            targetPackage = "live.app",
            selectedShiftIds = emptySet(),
            selectedDaysOfWeek = emptySet(),
            selectedZoneIds = emptySet()
        )
        UiConfigAgent.validate(broadSettings, emptyList())
        val agent = PollingSniperAgent(broadSettings)
        assertTrue(agent.matches(shift("10:00", "12:00"), confirmedZone = null))
        assertTrue(agent.matches(shift("22:00", "00:00"), confirmedZone = zone))
        assertFalse(agent.matches(shift("10:00", "12:00", content = "Đã đăng ký"), confirmedZone = null))
    }

    @Test fun configAllowsEmptySelectionsAndRejectsInvalidOrUnavailableNonEmptySelections() {
        UiConfigAgent.validate(settings, listOf(zone))
        UiConfigAgent.validate(settings.copy(selectedShiftIds = setOf("22:00-00:00")), listOf(zone))
        UiConfigAgent.validate(settings.copy(selectedShiftIds = emptySet()), listOf(zone))
        UiConfigAgent.validate(settings.copy(selectedZoneIds = emptySet()), emptyList())
        for ((config, zones) in listOf(
            settings.copy(targetPackage = "") to listOf(zone),
            settings.copy(selectedShiftIds = setOf("bad")) to listOf(zone),
            settings.copy(selectedShiftIds = setOf("07:00-10:00")) to listOf(zone),
            settings to emptyList(),
            settings to listOf(zone.copy(isAvailable = false)),
            settings to listOf(zone.copy(targetPackage = "other.app"))
        )) {
            assertThrows(IllegalArgumentException::class.java) { UiConfigAgent.validate(config, zones) }
        }
    }

    @Test fun staleAgentEventsCannotReviveStoppedOrReplacedSession() {
        val bus = BookingEventBus { 42 }
        val old = bus.begin(false, BookingPhase.NAVIGATING, "old")
        bus.stop()
        old.publish(AgentRole.POLLING_SNIPER, BookingPhase.BOOKING, "late click")
        assertEquals(BookingPhase.STOPPED, bus.state.value.phase)
        val current = bus.begin(true, BookingPhase.POLLING, "new")
        old.publish(AgentRole.NAVIGATOR_SCRAPER, BookingPhase.ERROR, "late failure")
        assertEquals(current.id, bus.state.value.sessionId)
        assertEquals("new", bus.state.value.message)
        assertTrue(bus.state.value.dryRun)
    }

    @Test fun validatorRecordsOnlyConfirmedSuccessAndBoundedLatency() {
        val bus = BookingEventBus()
        val session = bus.begin(true, BookingPhase.BOOKING, "test")
        val validator = ValidatorFallbackAgent()
        validator.recordResult(session, RegistrationResult.UNKNOWN, -1)
        assertEquals(0, bus.state.value.metrics.confirmedBookings)
        assertEquals(0L, bus.state.value.metrics.lastBookingLatencyMs)
        validator.recordResult(session, RegistrationResult.SUCCESS, 123)
        assertEquals(1, bus.state.value.metrics.confirmedBookings)
        assertEquals(123L, bus.state.value.metrics.lastBookingLatencyMs)
    }
}
