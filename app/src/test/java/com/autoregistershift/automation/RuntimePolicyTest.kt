package com.autoregistershift.automation

import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class RuntimePolicyTest {
    @Test
    fun slidingLimitExpiresEachAcquisitionAtTheExactBoundary() {
        var now = 0L
        val limiter = RateLimiter(limit = { 2 }, windowMs = 1_000, now = { now })
        assertTrue(limiter.tryAcquire())
        now = 100
        assertTrue(limiter.tryAcquire())
        now = 999
        assertFalse(limiter.tryAcquire())
        now = 1_000
        assertTrue(limiter.tryAcquire())
        assertFalse(limiter.tryAcquire())
        now = 1_100
        assertTrue(limiter.tryAcquire())
    }

    @Test
    fun changingTheLimitDoesNotEraseAcquisitionsStillInTheWindow() {
        var limit = 3
        val limiter = RateLimiter(limit = { limit }, now = { 1_000 })
        repeat(3) { assertTrue(limiter.tryAcquire()) }
        limit = 1
        assertFalse(limiter.tryAcquire())
        limit = 4
        assertTrue(limiter.tryAcquire())
        assertFalse(limiter.tryAcquire())
        limiter.clear()
        assertTrue(limiter.tryAcquire())
    }

    @Test
    fun simultaneousRequestsNeverExceedTheLimit() {
        val executor = Executors.newFixedThreadPool(8)
        val start = CountDownLatch(1)
        val limiter = RateLimiter(limit = { 7 }, now = { 1_000 })
        try {
            val jobs = (1..64).map {
                executor.submit(Callable {
                    check(start.await(5, TimeUnit.SECONDS))
                    limiter.tryAcquire()
                })
            }
            start.countDown()
            assertEquals(7, jobs.count { it.get(5, TimeUnit.SECONDS) })
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun stoppedPausedAndErrorStatesCannotJumpDirectlyToActions() {
        for (state in listOf(AutomationState.IDLE, AutomationState.STOPPED, AutomationState.PAUSED, AutomationState.ERROR)) {
            val machine = StateMachine()
            machine.force(state)
            for (action in listOf(AutomationState.REGISTERING, AutomationState.OPENING_SLOT, AutomationState.REFRESHING)) {
                assertThrows("$state -> $action", IllegalArgumentException::class.java) { machine.transition(action) }
                assertEquals(state, machine.state)
            }
            machine.transition(AutomationState.WAITING_FOR_TARGET_APP)
            assertEquals(AutomationState.WAITING_FOR_TARGET_APP, machine.state)
        }
    }

    @Test
    fun everyActiveStateAllowsEmergencyStopAndPause() {
        val inactive = setOf(AutomationState.IDLE, AutomationState.STOPPED, AutomationState.PAUSED, AutomationState.ERROR)
        for (state in AutomationState.entries.filterNot { it in inactive }) {
            val machine = StateMachine()
            machine.force(state)
            machine.transition(AutomationState.STOPPED)
            assertEquals(AutomationState.STOPPED, machine.state)
            machine.force(state)
            machine.transition(AutomationState.PAUSED)
            assertEquals(AutomationState.PAUSED, machine.state)
        }
    }

    @Test
    fun retryBudgetAndAcknowledgementStartFreshForEachAttempt() {
        val retry = RetryPolicy(1)
        assertTrue(retry.recordRetry())
        assertFalse(retry.recordRetry())
        retry.reset()
        assertTrue(retry.recordRetry())
        assertFalse(RetryPolicy(-1).recordRetry())

        val acknowledgement = RegistrationAcknowledgementPolicy(1)
        assertFalse(acknowledgement.shouldRetry(10_000, registerButtonVisible = true, loading = false))
        assertFalse(acknowledgement.recordRetry(10_000))
        acknowledgement.recordInitialClick(1_000)
        assertTrue(acknowledgement.recordRetry(1_350))
        assertFalse(acknowledgement.shouldRetry(5_000, registerButtonVisible = true, loading = false))
        acknowledgement.recordInitialClick(10_000)
        assertFalse(acknowledgement.shouldRetry(10_349, registerButtonVisible = true, loading = false))
        assertTrue(acknowledgement.shouldRetry(10_350, registerButtonVisible = true, loading = false))
    }

    @Test
    fun cyclePlansStayWithinTheBudgetAcrossAllSupportedSettings() {
        for (interval in 150L..5_000L step 37) {
            for (sample in listOf(0.0, 0.25, 0.5, 0.75, 1.0)) {
                val plan = ScanBudgetPolicy.plan(interval, 400, 1_500, sample)
                assertTrue(plan.totalMs in ScanBudgetPolicy.lowerBoundMs(interval)..interval)
                assertEquals(plan.totalMs, plan.swipeDurationMs + plan.loadTimeoutMs)
                assertTrue(plan.swipeDurationMs >= ScanBudgetPolicy.MIN_SWIPE_MS)
                assertTrue(plan.settleMs > 0)
                assertTrue(plan.settleMs <= plan.loadTimeoutMs)
            }
        }
    }
}
