package com.autoregistershift.automation

/** Icon availability mirrors command semantics; repeated commands cannot create another run. */
object RunButtonPolicy {
    fun canStart(state: AutomationState): Boolean = state in setOf(
        AutomationState.IDLE, AutomationState.STOPPED, AutomationState.ERROR, AutomationState.PAUSED
    )
    fun canPause(state: AutomationState): Boolean = !canStart(state)
    fun canStop(state: AutomationState): Boolean = state !in setOf(AutomationState.IDLE, AutomationState.STOPPED)
    fun canManualRefresh(snapshot: StateSnapshot): Boolean =
        snapshot.watchPhase in setOf(WatchPhase.WATCHING, WatchPhase.ERROR_RETRYING)
    fun canStartNow(snapshot: StateSnapshot): Boolean =
        snapshot.watchPhase == WatchPhase.SCHEDULED_WAIT
}
