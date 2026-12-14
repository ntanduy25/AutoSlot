package com.autoregistershift.ui

import com.autoregistershift.model.AppSettings

/** Merge only edited form fields into the latest settings from DataStore. */
internal fun mergeSettingsDraft(
    baseline: AppSettings,
    draft: AppSettings,
    current: AppSettings
): AppSettings {
    // Merge healthy refresh min/max and scheduled start as pairs so concurrent edits never tear state.
    val refreshRangeEdited =
        draft.minRefreshIntervalMinutes != baseline.minRefreshIntervalMinutes ||
            draft.maxRefreshIntervalMinutes != baseline.maxRefreshIntervalMinutes
    val scheduledStartEdited =
        draft.scheduledStartEnabled != baseline.scheduledStartEnabled ||
            draft.scheduledStartEpochMs != baseline.scheduledStartEpochMs
    return current.copy(
        targetPackage = edited(baseline.targetPackage, draft.targetPackage, current.targetPackage),
        dryRunMode = edited(baseline.dryRunMode, draft.dryRunMode, current.dryRunMode),
        selectedDaysOfWeek = edited(baseline.selectedDaysOfWeek, draft.selectedDaysOfWeek, current.selectedDaysOfWeek),
        selectedShiftIds = edited(baseline.selectedShiftIds, draft.selectedShiftIds, current.selectedShiftIds),
        selectedShiftIdsByDay = buildMap {
            (baseline.selectedShiftIdsByDay.keys + draft.selectedShiftIdsByDay.keys + current.selectedShiftIdsByDay.keys).forEach { day ->
                val source = if (baseline.selectedShiftIdsByDay[day] != draft.selectedShiftIdsByDay[day]) draft else current
                source.selectedShiftIdsByDay[day]?.let { put(day, it) }
            }
        },
        scheduleScreenTexts = edited(baseline.scheduleScreenTexts, draft.scheduleScreenTexts, current.scheduleScreenTexts),
        detailScreenTexts = edited(baseline.detailScreenTexts, draft.detailScreenTexts, current.detailScreenTexts),
        registerButtonTexts = edited(baseline.registerButtonTexts, draft.registerButtonTexts, current.registerButtonTexts),
        noSlotTexts = edited(baseline.noSlotTexts, draft.noSlotTexts, current.noSlotTexts),
        successTexts = edited(baseline.successTexts, draft.successTexts, current.successTexts),
        fullTexts = edited(baseline.fullTexts, draft.fullTexts, current.fullTexts),
        networkErrorTexts = edited(baseline.networkErrorTexts, draft.networkErrorTexts, current.networkErrorTexts),
        refreshRateLimitTexts = edited(baseline.refreshRateLimitTexts, draft.refreshRateLimitTexts, current.refreshRateLimitTexts),
        loadingTexts = edited(baseline.loadingTexts, draft.loadingTexts, current.loadingTexts),
        prohibitedTexts = edited(baseline.prohibitedTexts, draft.prohibitedTexts, current.prohibitedTexts),
        passiveWatchMode = edited(baseline.passiveWatchMode, draft.passiveWatchMode, current.passiveWatchMode),
        rapidRefreshEnabled = edited(baseline.rapidRefreshEnabled, draft.rapidRefreshEnabled, current.rapidRefreshEnabled),
        rapidRefreshIntervalMs = edited(baseline.rapidRefreshIntervalMs, draft.rapidRefreshIntervalMs, current.rapidRefreshIntervalMs),
        minRefreshIntervalMinutes = if (refreshRangeEdited) draft.minRefreshIntervalMinutes else current.minRefreshIntervalMinutes,
        maxRefreshIntervalMinutes = if (refreshRangeEdited) draft.maxRefreshIntervalMinutes else current.maxRefreshIntervalMinutes,
        scheduledStartEnabled = if (scheduledStartEdited) draft.scheduledStartEnabled else current.scheduledStartEnabled,
        scheduledStartEpochMs = if (scheduledStartEdited) draft.scheduledStartEpochMs else current.scheduledStartEpochMs,
        autoCancelWrongShift = edited(baseline.autoCancelWrongShift, draft.autoCancelWrongShift, current.autoCancelWrongShift),
        showOverlay = edited(baseline.showOverlay, draft.showOverlay, current.showOverlay),
        keepScreenOn = edited(baseline.keepScreenOn, draft.keepScreenOn, current.keepScreenOn),
        continuousMode = edited(baseline.continuousMode, draft.continuousMode, current.continuousMode),
        registerAll = edited(baseline.registerAll, draft.registerAll, current.registerAll),
        stopAfterSuccess = edited(baseline.stopAfterSuccess, draft.stopAfterSuccess, current.stopAfterSuccess),
        autoReturnToList = edited(baseline.autoReturnToList, draft.autoReturnToList, current.autoReturnToList),
        soundOnSuccess = edited(baseline.soundOnSuccess, draft.soundOnSuccess, current.soundOnSuccess),
        vibrateOnSuccess = edited(baseline.vibrateOnSuccess, draft.vibrateOnSuccess, current.vibrateOnSuccess),
        refreshIntervalMs = edited(baseline.refreshIntervalMs, draft.refreshIntervalMs, current.refreshIntervalMs),
        waitAfterSwipeMs = edited(baseline.waitAfterSwipeMs, draft.waitAfterSwipeMs, current.waitAfterSwipeMs),
        refreshSwipeDurationMs = edited(baseline.refreshSwipeDurationMs, draft.refreshSwipeDurationMs, current.refreshSwipeDurationMs),
        antiDetectionEnabled = edited(baseline.antiDetectionEnabled, draft.antiDetectionEnabled, current.antiDetectionEnabled),
        waitAfterOpenSlotMs = edited(baseline.waitAfterOpenSlotMs, draft.waitAfterOpenSlotMs, current.waitAfterOpenSlotMs),
        registrationTimeoutMs = edited(baseline.registrationTimeoutMs, draft.registrationTimeoutMs, current.registrationTimeoutMs),
        clickDebounceMs = edited(baseline.clickDebounceMs, draft.clickDebounceMs, current.clickDebounceMs),
        shiftCooldownMs = edited(baseline.shiftCooldownMs, draft.shiftCooldownMs, current.shiftCooldownMs),
        loadSwipeDurationMs = edited(baseline.loadSwipeDurationMs, draft.loadSwipeDurationMs, current.loadSwipeDurationMs),
        maxRetry = edited(baseline.maxRetry, draft.maxRetry, current.maxRetry),
        maxRegistrations = edited(baseline.maxRegistrations, draft.maxRegistrations, current.maxRegistrations),
        maxRunMinutes = edited(baseline.maxRunMinutes, draft.maxRunMinutes, current.maxRunMinutes),
        maxClicksPerMinute = edited(baseline.maxClicksPerMinute, draft.maxClicksPerMinute, current.maxClicksPerMinute),
        maxUnknownScreens = edited(baseline.maxUnknownScreens, draft.maxUnknownScreens, current.maxUnknownScreens)
    )
}

private fun <T> edited(baseline: T, draft: T, current: T): T =
    if (draft != baseline) draft else current
