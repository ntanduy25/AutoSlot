package com.autoregistershift.automation

data class ScanCycleBudget(
    val totalMs: Long,
    val swipeDurationMs: Long,
    val settleMs: Long,
    val loadTimeoutMs: Long
)

/** Plans each refresh independently within the user's fixed 200 ms window. */
object ScanBudgetPolicy {
    const val MIN_INTERVAL_MS = 150L
    const val MAX_INTERVAL_MS = 5_000L
    const val JITTER_WINDOW_MS = 200L
    const val MIN_SWIPE_MS = 60L
    private const val MAX_SWIPE_RATIO = .35
    private const val MAX_SETTLE_RATIO = .6

    fun normalizeInterval(intervalMs: Long): Long =
        intervalMs.coerceIn(MIN_INTERVAL_MS, MAX_INTERVAL_MS)

    fun lowerBoundMs(intervalMs: Long): Long =
        (normalizeInterval(intervalMs) - JITTER_WINDOW_MS).coerceAtLeast(MIN_INTERVAL_MS)

    /**
     * sample=0 chooses the configured ceiling; sample=1 chooses its lower bound.
     * The window is always active, independent of gesture variation settings.
     * Non-finite samples use the ceiling; no call accumulates or increases the next interval.
     */
    fun jitteredIntervalMs(intervalMs: Long, sample: Double): Long {
        val upper = normalizeInterval(intervalMs)
        val lower = lowerBoundMs(upper)
        val boundedSample = if (sample.isFinite()) sample.coerceIn(0.0, 1.0) else 0.0
        return upper - ((upper - lower) * boundedSample).toLong()
    }

    fun plan(
        configuredIntervalMs: Long,
        requestedSwipeMs: Long,
        requestedSettleMs: Long,
        sample: Double
    ): ScanCycleBudget {
        val total = jitteredIntervalMs(configuredIntervalMs, sample)
        val maxSwipe = (total * MAX_SWIPE_RATIO).toLong().coerceAtLeast(MIN_SWIPE_MS)
        val swipe = requestedSwipeMs.coerceIn(MIN_SWIPE_MS, maxSwipe)
        val remaining = total - swipe
        val maxSettle = (remaining * MAX_SETTLE_RATIO).toLong().coerceAtLeast(1)
        val settle = requestedSettleMs.coerceIn(1, maxSettle)
        return ScanCycleBudget(
            totalMs = total,
            swipeDurationMs = swipe,
            settleMs = settle,
            loadTimeoutMs = remaining
        )
    }

    /** Include every refresh that can occur at the fastest supported cadence, plus boundary margin. */
    fun refreshesPerMinute(intervalMs: Long): Int =
        (60_000L / lowerBoundMs(intervalMs)).toInt() + 5
}
