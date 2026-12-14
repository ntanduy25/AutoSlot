package com.autoregistershift.automation.agents

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class VerifiedZoneFilterStoreTest {
    private val target = GrabZoneFilterPolicy.PACKAGE
    private val rows = listOf("Quận 1" to false, "Quận 3" to true)
    private fun verified() = VerifiedZoneFilterStore().apply {
        confirm(target, 12, rows, "Quận 3", selectionVerified = true, returnedToSchedule = true)
    }

    @Test fun sameWindowKeepsVerifiedNonFirstZoneAcrossConsumers() {
        val store = verified()
        assertEquals("Quận 3", store.current(target, 12)?.label)
        assertNotNull(store.current(target, 12))
        assertTrue(checkNotNull(store.current(target, 12)).fingerprint.contains("quận 3=true"))
    }

    @Test fun otherApplicationDoesNotDiscardForegroundReturnEvidence() {
        val store = verified()
        store.observe("com.autoregistershift.debug", 33, false, false, false)
        assertEquals("Quận 3", store.current(target, 12)?.label)
        assertNull(store.current("com.autoregistershift.debug", 33))
    }

    @Test fun differentWindowCannotReuseProofAndTargetWindowChangeInvalidatesOldProof() {
        val store = verified()
        assertNull(store.current(target, 13))
        store.observe(target, 13, false, false, false)
        assertNull(store.current(target, 12))
        assertNull(store.current(target, 13))
    }

    @Test fun detailAndProgressDialogKeepProofOnlyForOriginalScheduleWindow() {
        val store = verified()
        store.observe(target, 13, false, false, false, transientBookingWindow = true)
        store.observe(target, 14, false, false, false, transientBookingWindow = true)
        assertNull(store.current(target, 13))
        assertNull(store.current(target, 14))
        store.observe(target, 12, false, false, false)
        assertEquals("Quận 3", store.current(target, 12)?.label)
        store.observe(target, 15, true, false, false, transientBookingWindow = true)
        assertNull(store.current(target, 12))
    }

    @Test fun observedFilterHomeOrMutationRequiresVerificationAgain() {
        listOf(Triple(true, false, false), Triple(false, true, false), Triple(false, false, true)).forEach {
            val store = verified()
            store.observe(target, 12, it.first, it.second, it.third)
            assertNull(store.current(target, 12))
        }
    }

    @Test fun ordinaryScheduleContentRefreshPreservesVerifiedZone() {
        val store = verified()
        repeat(20) { store.observe(target, 12, false, false, false) }
        assertEquals("Quận 3", store.current(target, 12)?.label)
    }

    @Test fun readOnlyVerificationCanProveCurrentSelectionWithoutApply() {
        val store = VerifiedZoneFilterStore()
        store.confirm(target, 12, rows, "Quận 3", selectionVerified = true, returnedToSchedule = true)
        assertEquals("Quận 3", store.current(target, 12)?.label)
    }

    @Test fun noProofFromPartialUnconfirmedOrAmbiguousSelection() {
        val store = VerifiedZoneFilterStore()
        assertThrows(IllegalStateException::class.java) { store.confirm(target, 12, rows, "Quận 3", false, true) }
        assertThrows(IllegalStateException::class.java) { store.confirm(target, 12, rows, "Quận 3", true, false) }
        assertThrows(IllegalStateException::class.java) {
            store.confirm(target, 12, listOf("Quận 1" to true, "Quận 3" to true), "Quận 3", true, true)
        }
        assertNull(store.current(target, 12))
    }

    @Test fun serviceDisconnectOrNewStoreHasNoReusableEvidence() {
        val store = verified()
        store.clear()
        assertNull(store.current(target, 12))
        assertNull(VerifiedZoneFilterStore().current(target, 12))
    }

    @Test fun invalidWindowIdentityCannotBeRecorded() {
        assertThrows(IllegalArgumentException::class.java) {
            VerifiedZoneFilterStore().confirm(target, -1, rows, "Quận 3", true, true)
        }
    }
}
