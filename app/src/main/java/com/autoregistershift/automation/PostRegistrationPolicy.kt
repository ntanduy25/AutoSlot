package com.autoregistershift.automation

/** The explicit single-shift / stay-on-detail choices also apply in continuous mode. */
object PostRegistrationPolicy {
    fun shouldStop(
        registerAll: Boolean,
        autoReturnToList: Boolean,
        stopAfterSuccess: Boolean,
        continuousMode: Boolean,
        successCount: Int,
        maximumRegistrations: Int
    ): Boolean = !registerAll || !autoReturnToList ||
        (!continuousMode && stopAfterSuccess) ||
        ContinuousRunPolicy.maximumRegistrationsReached(
            continuousMode, successCount, maximumRegistrations
        )
}
