package com.autoregistershift.automation

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.ExperimentalCoroutinesApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AutomationRunGateTest {
    @Test fun configurationWriteInvalidatesPendingStartAndBlocksOverlayRestart() = runTest {
        val gate = AutomationRunGate()
        val oldRead = CompletableDeferred<Unit>()
        val oldTicket = requireNotNull(gate.beginStart())
        var activated = false
        launch { gate.prepare(oldTicket, { oldRead.await() }) { activated = true } }
        runCurrent()
        gate.beginConfigurationWrite()
        gate.invalidate() // Stop during the write must not accidentally release the write barrier.
        assertNull(gate.beginStart())
        oldRead.complete(Unit)
        runCurrent()
        assertFalse(activated)
        gate.endConfigurationWrite()
        assertTrue(gate.beginStart() != null)
    }

    @Test fun overlappingScopeWritesKeepStartBlockedUntilEveryWriteFinishes() {
        val gate = AutomationRunGate()
        gate.beginConfigurationWrite()
        gate.beginConfigurationWrite()
        gate.endConfigurationWrite()
        assertNull(gate.beginStart())
        gate.endConfigurationWrite()
        assertTrue(gate.beginStart() != null)
    }

    @Test
    fun stopWhileSettingsLoadPreventsServicesAndEngineFromStarting() = runTest {
        val gate = AutomationRunGate()
        val settings = CompletableDeferred<String>()
        val activations = mutableListOf<String>()
        val ticket = requireNotNull(gate.beginStart())
        launch { gate.prepare(ticket, { settings.await() }) { activations += it } }
        runCurrent()
        gate.invalidate()
        settings.complete("stopped session")
        runCurrent()
        assertTrue(activations.isEmpty())
        assertFalse(gate.isStarting)
        assertFalse(gate.isCurrent(ticket))
    }

    @Test
    fun stopThenStartDiscardsOldSettingsAndOldCompletion() = runTest {
        val gate = AutomationRunGate()
        val oldSettings = CompletableDeferred<String>()
        val newSettings = CompletableDeferred<String>()
        val activations = mutableListOf<String>()
        val oldTicket = requireNotNull(gate.beginStart())
        launch { gate.prepare(oldTicket, { oldSettings.await() }) { activations += it } }
        runCurrent()
        gate.invalidate()
        val newTicket = requireNotNull(gate.beginStart())
        launch { gate.prepare(newTicket, { newSettings.await() }) { activations += it } }
        runCurrent()
        newSettings.complete("new session")
        runCurrent()
        oldSettings.complete("old session")
        runCurrent()
        assertEquals(listOf("new session"), activations)
        assertTrue(gate.isCurrent(newTicket))
        assertFalse(gate.isCurrent(oldTicket))
    }

    @Test
    fun failedOldLoadCannotStopANewerRun() = runTest {
        val gate = AutomationRunGate()
        val oldSettings = CompletableDeferred<Unit>()
        val events = mutableListOf<String>()
        val oldTicket = requireNotNull(gate.beginStart())
        launch {
            try {
                gate.prepare(oldTicket, { oldSettings.await() }) { events += "old start" }
            } catch (_: IllegalStateException) {
                synchronized(gate.lock) {
                    if (gate.isCurrent(oldTicket)) {
                        gate.invalidate()
                        events += "failed"
                    }
                }
            }
        }
        runCurrent()
        gate.invalidate()
        val newTicket = requireNotNull(gate.beginStart())
        gate.prepare(newTicket, { Unit }) { events += "new start" }
        oldSettings.completeExceptionally(IllegalStateException("stale read failure"))
        runCurrent()
        assertEquals(listOf("new start"), events)
        assertTrue(gate.isCurrent(newTicket))
    }

    @Test
    fun repeatedStartWhileLoadingCreatesOnlyOnePendingRun() = runTest {
        val gate = AutomationRunGate()
        val settings = CompletableDeferred<Unit>()
        var activations = 0
        val ticket = requireNotNull(gate.beginStart())
        launch { gate.prepare(ticket, { settings.await() }) { activations++ } }
        runCurrent()
        assertNull(gate.beginStart())
        settings.complete(Unit)
        runCurrent()
        assertEquals(1, activations)
        assertFalse(gate.isStarting)
    }

    @Test
    fun pauseDuringLoadUsesTheSameInvalidationAsStop() = runTest {
        val gate = AutomationRunGate()
        val settings = CompletableDeferred<Unit>()
        var activated = false
        val ticket = requireNotNull(gate.beginStart())
        launch { gate.prepare(ticket, { settings.await() }) { activated = true } }
        runCurrent()
        synchronized(gate.lock) {
            if (gate.isStarting) gate.invalidate()
        }
        settings.complete(Unit)
        runCurrent()
        assertFalse(activated)
    }
}
