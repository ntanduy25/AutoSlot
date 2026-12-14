package com.autoregistershift.automation.agents

import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow

enum class BookingPhase { IDLE, SYNCING, NAVIGATING, POLLING, BOOKING, PAUSED, STOPPED, ERROR }
enum class AgentRole { UI_CONFIG, NAVIGATOR_SCRAPER, POLLING_SNIPER, VALIDATOR_FALLBACK, COORDINATOR }

data class BookingMetrics(
    val candidatesObserved: Int = 0,
    val matchingCandidates: Int = 0,
    val bookingAttempts: Int = 0,
    val confirmedBookings: Int = 0,
    val networkRetries: Int = 0,
    val lastBookingLatencyMs: Long = 0,
    val lastPollDurationMs: Long = 0,
    val lastNavigationDurationMs: Long = 0,
    val lastCycleIntervalMs: Long = 0
)

data class BookingRuntimeState(
    val sessionId: Long = 0,
    val phase: BookingPhase = BookingPhase.IDLE,
    val message: String = "Chưa chạy",
    val activeZone: String? = null,
    val dryRun: Boolean = false,
    val metrics: BookingMetrics = BookingMetrics()
)

data class BookingAgentEvent(
    val sessionId: Long,
    val role: AgentRole,
    val phase: BookingPhase,
    val message: String,
    val elapsedMs: Long
)

/** State is lossless; bounded diagnostic events never block a screen action. */
class BookingEventBus(private val now: () -> Long = { System.nanoTime() / 1_000_000 }) {
    private val lock = Any()
    private var nextSession = 0L
    private val mutableState = MutableStateFlow(BookingRuntimeState())
    val state = mutableState.asStateFlow()
    private val mutableEvents = MutableSharedFlow<BookingAgentEvent>(
        extraBufferCapacity = 128, onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    val events = mutableEvents.asSharedFlow()

    fun begin(dryRun: Boolean, phase: BookingPhase, message: String): BookingSession = synchronized(lock) {
        val id = ++nextSession
        mutableState.value = BookingRuntimeState(id, phase, message, dryRun = dryRun)
        BookingSession(this, id)
    }

    internal fun update(
        id: Long, role: AgentRole, phase: BookingPhase, message: String,
        zone: String? = null, metrics: (BookingMetrics) -> BookingMetrics = { it }
    ) = synchronized(lock) {
        val previous = mutableState.value
        if (previous.sessionId != id || previous.phase in setOf(BookingPhase.STOPPED, BookingPhase.ERROR)) return@synchronized
        if (previous.phase == BookingPhase.PAUSED && role != AgentRole.COORDINATOR &&
            phase !in setOf(BookingPhase.STOPPED, BookingPhase.ERROR)) return@synchronized
        mutableState.value = previous.copy(
            phase = phase, message = message, activeZone = zone ?: previous.activeZone,
            metrics = metrics(previous.metrics)
        )
        mutableEvents.tryEmit(BookingAgentEvent(id, role, phase, message, now()))
    }

    fun stop(message: String = "Đã dừng") = synchronized(lock) {
        val previous = mutableState.value
        mutableState.value = previous.copy(phase = BookingPhase.STOPPED, message = message)
        mutableEvents.tryEmit(BookingAgentEvent(previous.sessionId, AgentRole.COORDINATOR, BookingPhase.STOPPED, message, now()))
    }
}

class BookingSession internal constructor(private val bus: BookingEventBus, val id: Long) {
    fun publish(role: AgentRole, phase: BookingPhase, message: String, zone: String? = null,
        metrics: (BookingMetrics) -> BookingMetrics = { it }) = bus.update(id, role, phase, message, zone, metrics)
}
