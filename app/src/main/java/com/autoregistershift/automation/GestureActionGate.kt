package com.autoregistershift.automation

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Permission is checked after waiting for any in-flight gesture. */
internal class GestureActionGate {
    private val mutex = Mutex()

    suspend fun perform(allowed: () -> Boolean, action: suspend () -> Boolean): Boolean =
        mutex.withLock { if (allowed()) action() else false }
}
