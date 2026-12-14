package com.autoregistershift.automation

import com.autoregistershift.model.AppSettings
import com.autoregistershift.model.normalized
import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

class FixedScanWindowTest {
    @Test fun fixedWindowUsesTheSame200MillisecondsForEveryConfiguredCeiling() {
        assertEquals(800L, ScanBudgetPolicy.lowerBoundMs(1_000))
        assertEquals(1_000L, ScanBudgetPolicy.lowerBoundMs(1_200))
        assertEquals(1_000L, ScanBudgetPolicy.jitteredIntervalMs(1_000, 0.0))
        assertEquals(900L, ScanBudgetPolicy.jitteredIntervalMs(1_000, 0.5))
        assertEquals(800L, ScanBudgetPolicy.jitteredIntervalMs(1_000, 1.0))
        assertEquals(1_200L, ScanBudgetPolicy.jitteredIntervalMs(1_200, 0.0))
        assertEquals(1_100L, ScanBudgetPolicy.jitteredIntervalMs(1_200, 0.5))
        assertEquals(1_000L, ScanBudgetPolicy.jitteredIntervalMs(1_200, 1.0))
    }

    @Test fun shortestIntervalsNeverDipBelow150Milliseconds() {
        for (ceiling in 150L..350L) {
            assertEquals(150L, ScanBudgetPolicy.lowerBoundMs(ceiling))
            assertEquals(150L, ScanBudgetPolicy.jitteredIntervalMs(ceiling, 1.0))
            for (sample in listOf(0.0, 0.25, 0.5, 0.75, 1.0)) {
                assertTrue(ScanBudgetPolicy.jitteredIntervalMs(ceiling, sample) in 150L..ceiling)
            }
        }
    }

    @Test fun repeatedSamplesNeverAccumulateDelayOrDriftOutsideConfiguredWindow() {
        val random = Random(7)
        for (ceiling in listOf(150L, 200L, 500L, 1_000L, 1_200L, 5_000L)) {
            repeat(10_000) {
                val sampled = ScanBudgetPolicy.jitteredIntervalMs(ceiling, random.nextDouble())
                assertTrue("$sampled outside window for $ceiling",
                    sampled in ScanBudgetPolicy.lowerBoundMs(ceiling)..ceiling)
            }
            assertEquals(ceiling, ScanBudgetPolicy.jitteredIntervalMs(ceiling, 0.0))
        }
    }

    @Test fun malformedInputsNormalizeWithoutOverflowOrCreatingABelowMinimumInterval() {
        assertEquals(150L, ScanBudgetPolicy.jitteredIntervalMs(Long.MIN_VALUE, 1.0))
        assertEquals(4_800L, ScanBudgetPolicy.jitteredIntervalMs(Long.MAX_VALUE, 1.0))
        assertEquals(1_000L, ScanBudgetPolicy.jitteredIntervalMs(1_000, -1.0))
        assertEquals(800L, ScanBudgetPolicy.jitteredIntervalMs(1_000, 2.0))
        for (nonFinite in listOf(Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY)) {
            assertEquals(1_000L, ScanBudgetPolicy.jitteredIntervalMs(1_000, nonFinite))
        }
    }

    @Test fun gestureVariationAndLegacyPercentageDoNotChangeRefreshLimitOrWindow() {
        for (enabled in listOf(true, false)) {
            for (legacyPercent in listOf(0, 12, 30)) {
                val config = AppSettings(refreshIntervalMs = 1_000,
                    antiDetectionEnabled = enabled, scanJitterPercent = legacyPercent).normalized()
                assertEquals(80, config.maxRefreshesPerMinute)
                assertEquals(800L, ScanBudgetPolicy.lowerBoundMs(config.refreshIntervalMs))
            }
        }
    }

    @Test fun limiterAcceptsTheFastestCadenceAcrossSeveralCompleteSlidingWindows() {
        for (ceiling in listOf(150L, 200L, 500L, 1_000L, 1_200L, 5_000L)) {
            var now = 0L
            val limiter = RateLimiter({ ScanBudgetPolicy.refreshesPerMinute(ceiling) }, now = { now })
            while (now <= 180_000L) {
                assertTrue("Unexpected limiter pause at t=$now, ceiling=$ceiling", limiter.tryAcquire())
                now += ScanBudgetPolicy.lowerBoundMs(ceiling)
            }
        }
    }
}
