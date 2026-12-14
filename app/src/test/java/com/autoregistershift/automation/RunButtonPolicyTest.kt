package com.autoregistershift.automation

import org.junit.Assert.*
import org.junit.Test

class RunButtonPolicyTest {
    @Test fun pausedRunOnlyAllowsResumeOrStop() {
        assertTrue(RunButtonPolicy.canStart(AutomationState.PAUSED))
        assertFalse(RunButtonPolicy.canPause(AutomationState.PAUSED))
        assertTrue(RunButtonPolicy.canStop(AutomationState.PAUSED))
    }
    @Test fun activeRunDoesNotExposeDuplicateStart() {
        for (state in listOf(AutomationState.WAITING_FOR_TARGET_APP, AutomationState.REFRESHING, AutomationState.REGISTERING)) {
            assertFalse(RunButtonPolicy.canStart(state))
            assertTrue(RunButtonPolicy.canPause(state))
            assertTrue(RunButtonPolicy.canStop(state))
        }
    }
    @Test fun stoppedRunOnlyAllowsStart() {
        assertTrue(RunButtonPolicy.canStart(AutomationState.STOPPED))
        assertFalse(RunButtonPolicy.canPause(AutomationState.STOPPED))
        assertFalse(RunButtonPolicy.canStop(AutomationState.STOPPED))
    }
}
