package com.autoregistershift.automation

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class GestureActionGateTest {
    @Test fun queuedSlotTapCannotDispatchAfterTheScreenChangesToDetailOrAnotherZone() = runTest {
        for (newScreen in listOf("detail", "other-zone")) {
            val gate = GestureActionGate()
            val release = CompletableDeferred<Unit>()
            val first = async { gate.perform({ true }) { release.await(); true } }
            runCurrent()
            var screen = "selected-zone-list"
            var taps = 0
            val queued = async { gate.perform({ screen == "selected-zone-list" }) { taps++; true } }
            runCurrent()
            screen = newScreen
            release.complete(Unit)
            first.await()
            assertFalse(queued.await())
            assertEquals(0, taps)
        }
    }

    @Test fun permissionIsCheckedAfterWaitingForInFlightGesture() = runTest {
        val gate = GestureActionGate()
        val release = CompletableDeferred<Unit>()
        val first = async { gate.perform({ true }) { release.await(); true } }
        runCurrent()
        var allowed = true
        var dispatched = false
        val queued = async { gate.perform({ allowed }) { dispatched = true; true } }
        runCurrent()
        allowed = false // Pause or target app changed while this action was queued.
        release.complete(Unit)
        assertTrue(first.await())
        assertFalse(queued.await())
        assertFalse(dispatched)
    }

    @Test fun aRegisterActionQueuedBeforeSuccessCannotClickTheNewCancelButton() = runTest {
        val gate = GestureActionGate()
        val release = CompletableDeferred<Unit>()
        val first = async { gate.perform({ true }) { release.await(); true } }
        runCurrent()
        var currentLabel = "Đăng ký"
        var clicks = 0
        val queued = async {
            gate.perform({ RegistrationTextPolicy.isRegisterAction(currentLabel, listOf("Đăng ký")) }) {
                clicks++
                true
            }
        }
        runCurrent()
        currentLabel = "Hủy đăng ký" // The previous request succeeded while the next gesture waited.
        release.complete(Unit)
        first.await()
        assertFalse(queued.await())
        assertEquals(0, clicks)
    }
    @Test fun cancelledQueuedActionNeverDispatchesAndDoesNotBlockNextAction() = runTest {
        val gate = GestureActionGate()
        val release = CompletableDeferred<Unit>()
        val first = async { gate.perform({ true }) { release.await(); true } }
        runCurrent()
        var dispatched = false
        val queued = async { gate.perform({ true }) { dispatched = true; true } }
        runCurrent()
        queued.cancel()
        release.complete(Unit)
        first.await()
        assertFalse(dispatched)
        assertTrue(gate.perform({ true }) { true })
    }
}

