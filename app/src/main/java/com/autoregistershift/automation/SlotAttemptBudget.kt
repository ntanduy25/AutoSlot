package com.autoregistershift.automation

/** A single monotonic deadline. Progress/retries never extend the candidate's lifetime. */
internal class SlotAttemptBudget(
    private val startedAtMs: Long,
    private val now: () -> Long,
    val totalMs: Long = 5_000L,
    private val exitReserveMs: Long = 1_000L,
    private val stallMs: Long = 1_200L
) {
    private var lastProgressAtMs = startedAtMs
    private var lastPhase: String? = null
    var submitted: Boolean = false
        private set
    var responseKnown: Boolean = false
        private set

    fun progress(phase: String) {
        if (phase != lastPhase) {
            lastPhase = phase
            lastProgressAtMs = now()
        }
    }
    fun markSubmitted() { submitted = true; responseKnown = false; progress("submitted") }
    fun markResponseKnown() { responseKnown = true; progress("result") }
    fun remainingTotalMs(): Long = (startedAtMs + totalMs - now()).coerceAtLeast(0)
    fun remainingWorkMs(): Long = (startedAtMs + totalMs - exitReserveMs - now()).coerceAtLeast(0)
    fun stalled(): Boolean = now() - lastProgressAtMs >= stallMs
    fun workExpired(): Boolean = remainingWorkMs() == 0L || stalled()
    fun needsReconciliation(): Boolean = submitted && !responseKnown
}

internal class SlotAttemptAbandoned(val detail: String) : Exception(detail)
