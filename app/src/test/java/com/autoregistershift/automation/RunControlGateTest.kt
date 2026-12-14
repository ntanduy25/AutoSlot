package com.autoregistershift.automation

import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class RunControlGateTest {
    @Test fun pauseIsIdempotentAndResumeReleasesTheExistingStep() = runTest {
        val gate = RunControlGate { testScheduler.currentTime }
        assertTrue(gate.pause())
        assertFalse(gate.pause())
        var progressed = false
        val waiting = async { gate.awaitRunning(); progressed = true }
        runCurrent()
        assertFalse(progressed)
        assertTrue(gate.resume())
        assertFalse(gate.resume())
        waiting.await()
        assertTrue(progressed)
    }
    @Test fun stopWakesPausedWorkerAndCannotBeResumed() = runTest {
        val gate = RunControlGate()
        gate.pause()
        val waiting = async { gate.awaitRunning() }
        runCurrent()
        gate.stop()
        assertFalse(gate.resume())
        assertFalse(gate.isActive)
        runCurrent()
        assertTrue(waiting.isCancelled)
    }
    @Test fun longPauseDoesNotExpireAnInFlightRequestDeadline() {
        var now = 10_000L
        val gate = RunControlGate { now }
        val began = gate.activeTimeMs()
        now += 250
        gate.pause()
        now += 120_000
        assertEquals(250L, gate.activeTimeMs() - began)
        gate.resume()
        now += 500
        assertEquals(750L, gate.activeTimeMs() - began)
    }
}
