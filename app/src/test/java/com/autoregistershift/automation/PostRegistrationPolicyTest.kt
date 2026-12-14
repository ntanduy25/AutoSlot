package com.autoregistershift.automation

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PostRegistrationPolicyTest {
    @Test
    fun singleShiftChoiceStopsEvenInContinuousMode() {
        assertTrue(PostRegistrationPolicy.shouldStop(false, true, false, true, 1, 10))
    }

    @Test
    fun stayOnDetailStopsBeforeNextLoopCanNavigateBack() {
        assertTrue(PostRegistrationPolicy.shouldStop(true, false, false, true, 1, 10))
    }

    @Test
    fun ordinaryRunHonorsStopAfterSuccessAndCountLimit() {
        assertTrue(PostRegistrationPolicy.shouldStop(true, true, true, false, 1, 10))
        assertTrue(PostRegistrationPolicy.shouldStop(true, true, false, false, 10, 10))
        assertFalse(PostRegistrationPolicy.shouldStop(true, true, false, false, 1, 10))
    }

    @Test
    fun enablingContinuousModeOverridesOldStopAndCountSnapshot() {
        assertFalse(PostRegistrationPolicy.shouldStop(true, true, true, true, 10, 10))
    }
}
