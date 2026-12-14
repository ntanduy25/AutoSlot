package com.autoregistershift.automation

import org.junit.Assert.*
import org.junit.Test

class KeepScreenOnPolicyTest {
    @Test fun stoppedPausedIdleAndErrorReleaseTheScreenEvenInContinuousMode() {
        for (state in listOf(AutomationState.IDLE, AutomationState.PAUSED, AutomationState.STOPPED, AutomationState.ERROR)) {
            assertFalse(state.name, KeepScreenOnPolicy.enabled(state, keepScreenOn = true, continuousMode = true))
        }
    }

    @Test fun activeRunHonorsEitherKeepScreenOptionAndResumeRestoresIt() {
        for (state in AutomationState.entries.filterNot {
            it in setOf(AutomationState.IDLE, AutomationState.PAUSED, AutomationState.STOPPED, AutomationState.ERROR)
        }) {
            assertTrue(state.name, KeepScreenOnPolicy.enabled(state, keepScreenOn = false, continuousMode = true))
            assertTrue(state.name, KeepScreenOnPolicy.enabled(state, keepScreenOn = true, continuousMode = false))
            assertFalse(state.name, KeepScreenOnPolicy.enabled(state, keepScreenOn = false, continuousMode = false))
        }
    }
}
