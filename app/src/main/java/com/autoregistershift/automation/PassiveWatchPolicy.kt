package com.autoregistershift.automation

import com.autoregistershift.model.AppSettings
import kotlin.random.Random

enum class WatchScheduleHealth {
    LOADING,
    HEALTHY_WITH_SLOTS,
    HEALTHY_EMPTY,
    RATE_LIMITED,
    LOAD_ERROR,
    OFF_SCHEDULE
}

enum class PassiveWatchAction {
    WAIT_LOADING,
    BOOK_VISIBLE_SLOT,
    PASSIVE_WAIT,
    HEALTHY_REFRESH,
    MANUAL_REFRESH,
    ROTATE_ZONE,
    RECOVER_LOAD_ERROR,
    WAIT_RATE_LIMIT,
    NAVIGATE_TO_SCHEDULE
}

/**
 * Pure runtime policy for passive continuous schedule monitoring:
 * - Reacts immediately when an eligible unprocessed shift is visible.
 * - While healthy, refreshes only once per randomized interval within the configured 2-5 minute range.
 * - While a load-error state is shown, retries with a short bounded backoff until genuinely healthy,
 *   then resets the randomized 2-5 minute countdown.
 */
object PassiveWatchPolicy {
    const val PASSIVE_SNAPSHOT_POLL_MS = 200L
    const val REFRESH_LOAD_TIMEOUT_MS = 6_000L
    const val ERROR_RELOAD_TIMEOUT_MS = 6_000L
    const val HEALTHY_SETTLE_MIN_MS = 250L
    const val ERROR_SETTLE_MIN_MS = 450L
    const val SETTLE_PRIORITY_WAIT_MS = 40L
    const val SETTLE_QUIET_PERIOD_MS = 80L
    const val REFRESH_BLOCKED_RETRY_MS = 3_000L
    const val MIN_ERROR_RECOVERY_REFRESHES_PER_MINUTE = 24

    private val errorBackoffScheduleMs = longArrayOf(
        1_200L,
        2_000L,
        3_000L,
        4_000L,
        5_000L
    )

    fun rateLimitRefreshIntervalMs(rapidEnabled: Boolean, requestedIntervalMs: Long): Long =
        if (rapidEnabled) requestedIntervalMs.coerceIn(100L, 60_000L) else 2_000L

    fun normalizeWindowMs(minMs: Long, maxMs: Long): Pair<Long, Long> {
        val safeMin = minMs.coerceIn(AppSettings.MIN_HEALTHY_REFRESH_MS, AppSettings.MAX_HEALTHY_REFRESH_MS)
        val safeMax = maxMs.coerceIn(safeMin, AppSettings.MAX_HEALTHY_REFRESH_MS)
        return safeMin to safeMax
    }

    /**
     * Uniformly samples a healthy refresh interval inside the normalized [minMs, maxMs] bounds.
     * Non-finite samples fall back to the midpoint instead of pinning to the shortest bound.
     */
    fun sampleHealthyIntervalMs(minMs: Long, maxMs: Long, sample: Double): Long {
        val (safeMin, safeMax) = normalizeWindowMs(minMs, maxMs)
        if (safeMin == safeMax) return safeMin
        val bounded = if (sample.isFinite()) sample.coerceIn(0.0, 1.0) else 0.5
        return safeMin + ((safeMax - safeMin) * bounded).toLong()
    }

    fun sampleHealthyIntervalFromSettings(settings: AppSettings, sample: Double): Long =
        sampleHealthyIntervalMs(settings.minRefreshIntervalMs, settings.maxRefreshIntervalMs, sample)

    /** Short bounded backoff between consecutive error-recovery reloads (1.2s -> 5.0s cap). */
    fun errorRetryDelayMs(completedRetriesBeforeWait: Int): Long {
        val index = completedRetriesBeforeWait.coerceIn(0, errorBackoffScheduleMs.lastIndex)
        return errorBackoffScheduleMs[index]
    }

    fun isConfirmedHealthy(health: WatchScheduleHealth): Boolean =
        health == WatchScheduleHealth.HEALTHY_WITH_SLOTS || health == WatchScheduleHealth.HEALTHY_EMPTY

    fun decide(
        health: WatchScheduleHealth,
        hasEligibleSlot: Boolean,
        manualRefreshRequested: Boolean,
        healthyRefreshDue: Boolean,
        selectedZoneCount: Int
    ): PassiveWatchAction = when {
        health == WatchScheduleHealth.LOADING -> PassiveWatchAction.WAIT_LOADING
        health == WatchScheduleHealth.LOAD_ERROR -> PassiveWatchAction.RECOVER_LOAD_ERROR
        health == WatchScheduleHealth.OFF_SCHEDULE -> PassiveWatchAction.NAVIGATE_TO_SCHEDULE
        health == WatchScheduleHealth.RATE_LIMITED -> when {
            manualRefreshRequested -> PassiveWatchAction.MANUAL_REFRESH
            healthyRefreshDue ->
                if (selectedZoneCount > 1) PassiveWatchAction.ROTATE_ZONE else PassiveWatchAction.HEALTHY_REFRESH
            else -> PassiveWatchAction.WAIT_RATE_LIMIT
        }
        hasEligibleSlot -> PassiveWatchAction.BOOK_VISIBLE_SLOT
        manualRefreshRequested -> PassiveWatchAction.MANUAL_REFRESH
        healthyRefreshDue ->
            if (selectedZoneCount > 1) PassiveWatchAction.ROTATE_ZONE else PassiveWatchAction.HEALTHY_REFRESH
        else -> PassiveWatchAction.PASSIVE_WAIT
    }
}

/**
 * Tracks the randomized healthy-refresh schedule (in pause-excluded active milliseconds)
 * and consecutive load-error retry counter across passive watch iterations.
 */
class PassiveWatchTracker(
    minRefreshMs: Long = AppSettings.MIN_HEALTHY_REFRESH_MS,
    maxRefreshMs: Long = AppSettings.MAX_HEALTHY_REFRESH_MS,
    private val sampler: () -> Double = { Random.nextDouble() }
) {
    var minRefreshMs: Long
        private set
    var maxRefreshMs: Long
        private set
    var nextRefreshActiveAtMs: Long = 0L
        private set
    var lastSampledIntervalMs: Long = 0L
        private set
    var isLoadErrorActive: Boolean = false
        private set
    var errorRetryCount: Int = 0
        private set

    init {
        val (safeMin, safeMax) = PassiveWatchPolicy.normalizeWindowMs(minRefreshMs, maxRefreshMs)
        this.minRefreshMs = safeMin
        this.maxRefreshMs = safeMax
    }

    /** Arms a randomized countdown only when none is active (or when transitioning out of load error). */
    fun ensureHealthySchedule(activeNowMs: Long): Long {
        if (!isLoadErrorActive && nextRefreshActiveAtMs > 0L) return lastSampledIntervalMs
        return resetHealthySchedule(activeNowMs)
    }

    /** Clears load-error state and schedules a fresh randomized wait within [minRefreshMs, maxRefreshMs]. */
    fun resetHealthySchedule(activeNowMs: Long): Long {
        val interval = PassiveWatchPolicy.sampleHealthyIntervalMs(minRefreshMs, maxRefreshMs, sampler())
        isLoadErrorActive = false
        errorRetryCount = 0
        lastSampledIntervalMs = interval
        nextRefreshActiveAtMs = activeNowMs + interval
        return interval
    }

    /** Schedules a short retry delay after a healthy/manual refresh could not be dispatched. */
    fun deferRefresh(activeNowMs: Long, delayMs: Long) {
        if (isLoadErrorActive) return
        nextRefreshActiveAtMs = activeNowMs + delayMs.coerceAtLeast(1L)
    }

    /** Updates healthy interval bounds live without interrupting an active in-range countdown. */
    fun updateWindow(newMinMs: Long, newMaxMs: Long, activeNowMs: Long) {
        val (safeMin, safeMax) = PassiveWatchPolicy.normalizeWindowMs(newMinMs, newMaxMs)
        minRefreshMs = safeMin
        maxRefreshMs = safeMax
        if (!isLoadErrorActive && nextRefreshActiveAtMs > 0L) {
            val remaining = (nextRefreshActiveAtMs - activeNowMs).coerceAtLeast(0L)
            val intervalOutOfRange = lastSampledIntervalMs !in safeMin..safeMax
            if (remaining > safeMax || (remaining < safeMin && intervalOutOfRange)) {
                resetHealthySchedule(activeNowMs)
            }
        }
    }

    /** Marks load-error recovery active and clears any pending healthy countdown. */
    fun enterLoadError() {
        isLoadErrorActive = true
        nextRefreshActiveAtMs = 0L
    }

    /** Records an error-recovery reload attempt and returns the bounded backoff wait if recovery has not cleared yet. */
    fun recordErrorRetryAttempt(): Long {
        isLoadErrorActive = true
        nextRefreshActiveAtMs = 0L
        val backoffMs = PassiveWatchPolicy.errorRetryDelayMs(errorRetryCount)
        errorRetryCount++
        return backoffMs
    }

    fun clearSchedule() {
        nextRefreshActiveAtMs = 0L
        lastSampledIntervalMs = 0L
    }

    fun resetAll() {
        clearSchedule()
        isLoadErrorActive = false
        errorRetryCount = 0
    }

    fun remainingHealthyWaitMs(activeNowMs: Long): Long {
        if (isLoadErrorActive || nextRefreshActiveAtMs <= 0L) return 0L
        return (nextRefreshActiveAtMs - activeNowMs).coerceAtLeast(0L)
    }

    fun isHealthyRefreshDue(activeNowMs: Long): Boolean =
        !isLoadErrorActive && nextRefreshActiveAtMs > 0L && activeNowMs >= nextRefreshActiveAtMs

    fun nextRefreshEpochMs(activeNowMs: Long, wallNowMs: Long, watchingAndUnpaused: Boolean): Long? {
        if (!watchingAndUnpaused || isLoadErrorActive || nextRefreshActiveAtMs <= 0L) return null
        return wallNowMs + remainingHealthyWaitMs(activeNowMs)
    }
}
