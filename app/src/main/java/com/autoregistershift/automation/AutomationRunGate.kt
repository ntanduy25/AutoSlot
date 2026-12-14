package com.autoregistershift.automation

/** Serializes activation with stop/pause while settings are loaded asynchronously. */
internal class AutomationRunGate {
    val lock = Any()
    private var generation = 0L
    private var pendingConfigurationWrites = 0
    var isStarting = false
        private set

    fun beginStart(): Long? = synchronized(lock) {
        if (isStarting || pendingConfigurationWrites > 0) return@synchronized null
        isStarting = true
        ++generation
    }

    fun beginConfigurationWrite() = synchronized(lock) {
        pendingConfigurationWrites++
        invalidate()
    }

    fun endConfigurationWrite() = synchronized(lock) {
        check(pendingConfigurationWrites > 0)
        pendingConfigurationWrites--
    }

    suspend fun <T> prepare(
        ticket: Long,
        load: suspend () -> T,
        activate: (T) -> Unit
    ) {
        val prepared = load()
        synchronized(lock) {
            if (!isCurrent(ticket) || !isStarting) return@synchronized
            activate(prepared)
            isStarting = false
        }
    }

    fun isCurrent(ticket: Long): Boolean = synchronized(lock) { ticket == generation }

    fun invalidate() = synchronized(lock) {
        ++generation
        isStarting = false
    }
}
