package com.autoregistershift.automation

/** Quyết định có bỏ qua phần còn lại của chu kỳ chờ để phản ứng ngay hay không. */
object RefreshWakePolicy {
    fun shouldWake(
        contentEventForTarget: Boolean,
        targetAppActive: Boolean,
        scheduleScreen: Boolean,
        loading: Boolean,
        unprocessedSlotVisible: Boolean,
        loadErrorDetected: Boolean = false,
        manualRefreshRequested: Boolean = false
    ): Boolean = targetAppActive && (
        manualRefreshRequested ||
            (!loading && loadErrorDetected) ||
            (contentEventForTarget && scheduleScreen && !loading && unprocessedSlotVisible)
        )
}
