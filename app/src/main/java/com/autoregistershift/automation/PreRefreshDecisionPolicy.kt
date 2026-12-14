package com.autoregistershift.automation

enum class PreRefreshDecision {
    WAIT_FOR_CURRENT_LOADING,
    USE_VISIBLE_SLOT,
    PASSIVE_WATCH,
    REFRESH
}

object PreRefreshDecisionPolicy {
    fun choose(
        loading: Boolean,
        detectedSlot: Boolean,
        visibleTimeRange: Boolean,
        fallbackEnabled: Boolean,
        allDetectedSlotsProcessed: Boolean = false,
        forceRefresh: Boolean = false,
        passiveWatch: Boolean = false,
        loadError: Boolean = false,
        refreshDue: Boolean = false
    ): PreRefreshDecision = if (passiveWatch) {
        when {
            loading -> PreRefreshDecision.WAIT_FOR_CURRENT_LOADING
            loadError -> PreRefreshDecision.REFRESH
            forceRefresh -> PreRefreshDecision.REFRESH
            allDetectedSlotsProcessed ->
                if (refreshDue) PreRefreshDecision.REFRESH else PreRefreshDecision.PASSIVE_WATCH
            detectedSlot || (visibleTimeRange && fallbackEnabled) ->
                PreRefreshDecision.USE_VISIBLE_SLOT
            refreshDue -> PreRefreshDecision.REFRESH
            else -> PreRefreshDecision.PASSIVE_WATCH
        }
    } else {
        when {
            loading -> PreRefreshDecision.WAIT_FOR_CURRENT_LOADING
            forceRefresh -> PreRefreshDecision.REFRESH
            allDetectedSlotsProcessed -> PreRefreshDecision.REFRESH
            detectedSlot || (visibleTimeRange && fallbackEnabled) ->
                PreRefreshDecision.USE_VISIBLE_SLOT
            else -> PreRefreshDecision.REFRESH
        }
    }
}
