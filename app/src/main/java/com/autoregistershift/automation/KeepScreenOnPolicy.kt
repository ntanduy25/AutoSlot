package com.autoregistershift.automation

/** Keep the overlay available after Stop without keeping the device awake. */
object KeepScreenOnPolicy {
    fun enabled(state: AutomationState, keepScreenOn: Boolean, continuousMode: Boolean): Boolean =
        (keepScreenOn || continuousMode) && state !in setOf(
            AutomationState.IDLE, AutomationState.PAUSED, AutomationState.STOPPED, AutomationState.ERROR
        )
}
