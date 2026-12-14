package com.autoregistershift.automation

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first

/** Stop is terminal; Pause suspends progress without cancelling the run or losing its step. */
internal class RunControlGate(private val elapsedMs: () -> Long = { System.nanoTime() / 1_000_000 }) {
    private enum class Mode { RUNNING, PAUSED, STOPPED }
    private val lock = Any()
    private val mode = MutableStateFlow(Mode.RUNNING)
    private var pauseStartedAt = 0L
    private var pausedDuration = 0L
    val isPaused: Boolean get() = mode.value == Mode.PAUSED
    val isActive: Boolean get() = mode.value != Mode.STOPPED

    fun pause(): Boolean = synchronized(lock) {
        if (mode.value != Mode.RUNNING) return@synchronized false
        pauseStartedAt = elapsedMs()
        mode.value = Mode.PAUSED
        true
    }
    fun resume(): Boolean = synchronized(lock) {
        if (mode.value != Mode.PAUSED) return@synchronized false
        pausedDuration += (elapsedMs() - pauseStartedAt).coerceAtLeast(0)
        mode.value = Mode.RUNNING
        true
    }
    fun stop() = synchronized(lock) { mode.value = Mode.STOPPED }
    suspend fun awaitRunning() {
        if (mode.first { it != Mode.PAUSED } == Mode.STOPPED) throw CancellationException("Run stopped")
    }
    /** Excludes time paused, for request/detail deadlines. Event timestamps still use the real clock. */
    fun activeTimeMs(): Long = synchronized(lock) {
        (if (mode.value == Mode.PAUSED) pauseStartedAt else elapsedMs()) - pausedDuration
    }
}
