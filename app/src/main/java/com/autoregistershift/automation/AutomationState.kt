package com.autoregistershift.automation

enum class AutomationState {
    IDLE,
    WAITING_FOR_TARGET_APP,
    WAITING_FOR_SCHEDULE_SCREEN,
    REFRESHING,
    WAITING_FOR_DATA,
    CHECKING_SLOTS,
    OPENING_SLOT,
    WAITING_FOR_DETAIL,
    FINDING_REGISTER_BUTTON,
    REGISTERING,
    CHECKING_RESULT,
    RETURNING_TO_LIST,
    PAUSED,
    STOPPED,
    ERROR
}

/** High-level live phase rendered by the floating overlay and main dashboard. */
enum class WatchPhase {
    IDLE,
    SCHEDULED_WAIT,
    LAUNCHING,
    NAVIGATING,
    SELECTING_ZONE,
    SELECTING_DAY,
    WATCHING,
    REFRESHING,
    ERROR_RETRYING,
    REGISTERING,
    CANCELING,
    SYNCING,
    PAUSED,
    STOPPED,
    ERROR
}

/** Alert surfaced when a confirmed booking falls outside non-empty user day/shift filters. */
data class WrongShiftAlert(
    val dateIso: String,
    val dayOfWeekIso: Int,
    val startTime: String,
    val endTime: String,
    val displayLine: String,
    val recordId: String? = null,
    val reason: String = "Ca nằm ngoài lịch đã chọn",
    /** Actual label read from detail/confirmation; never filled from the selected zone. */
    val actualZone: String? = null
) {
    val canCancel: Boolean get() = runCatching { java.time.LocalDate.parse(dateIso) }.isSuccess &&
        SlotRangePolicy.canonicalKey(startTime, endTime) != null && !actualZone.isNullOrBlank()
}

data class StateSnapshot(
    val state: AutomationState = AutomationState.IDLE,
    val enteredAtMs: Long = System.currentTimeMillis(),
    val message: String = "Đã dừng",
    val refreshCount: Int = 0,
    val successCount: Int = 0,
    val fullCount: Int = 0,
    val scannedCount: Int = 0,
    val watchPhase: WatchPhase = WatchPhase.IDLE,
    val isLoadErrorActive: Boolean = false,
    val nextRefreshAtEpochMs: Long? = null,
    val errorRetryCount: Int = 0,
    val activeZoneLabel: String? = null,
    val selectedZoneCount: Int = 0,
    val activeDayLabel: String? = null,
    val activeDayDateIso: String? = null,
    val scheduledStartEpochMs: Long? = null,
    val wrongShiftAlert: WrongShiftAlert? = null
)
