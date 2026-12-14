package com.autoregistershift.ui

import androidx.compose.runtime.saveable.mapSaver
import com.autoregistershift.model.AppSettings
import com.autoregistershift.model.encodeDayShiftIds
import com.autoregistershift.model.decodeDayShiftIds

/** Preserve raw form edits and the merge baseline across activity recreation. */
internal val SettingsDraftSaver = mapSaver<AppSettings>(
    save = { saveSettingsDraft(it) },
    restore = { restoreSettingsDraft(it) }
)

internal fun saveSettingsDraft(value: AppSettings): Map<String, Any> = buildMap {
    put("targetPackage", value.targetPackage)
    put("dryRunMode", value.dryRunMode)
    put("selectedDaysOfWeek", ArrayList(value.selectedDaysOfWeek.toList()))
    put("selectedShiftIds", ArrayList(value.selectedShiftIds))
    put("selectedShiftIdsByDay", encodeDayShiftIds(value.selectedShiftIdsByDay))
    put("scheduleScreenTexts", ArrayList(value.scheduleScreenTexts))
    put("detailScreenTexts", ArrayList(value.detailScreenTexts))
    put("registerButtonTexts", ArrayList(value.registerButtonTexts))
    put("noSlotTexts", ArrayList(value.noSlotTexts))
    put("successTexts", ArrayList(value.successTexts))
    put("fullTexts", ArrayList(value.fullTexts))
    put("networkErrorTexts", ArrayList(value.networkErrorTexts))
    put("refreshRateLimitTexts", ArrayList(value.refreshRateLimitTexts))
    put("loadingTexts", ArrayList(value.loadingTexts))
    put("prohibitedTexts", ArrayList(value.prohibitedTexts))
    put("passiveWatchMode", value.passiveWatchMode)
    put("rapidRefreshEnabled", value.rapidRefreshEnabled)
    put("rapidRefreshIntervalMs", value.rapidRefreshIntervalMs)
    put("minRefreshIntervalMinutes", value.minRefreshIntervalMinutes)
    put("maxRefreshIntervalMinutes", value.maxRefreshIntervalMinutes)
    put("scheduledStartEnabled", value.scheduledStartEnabled)
    value.scheduledStartEpochMs?.let { put("scheduledStartEpochMs", it) }
    put("autoCancelWrongShift", value.autoCancelWrongShift)
    put("showOverlay", value.showOverlay)
    put("keepScreenOn", value.keepScreenOn)
    put("continuousMode", value.continuousMode)
    put("registerAll", value.registerAll)
    put("stopAfterSuccess", value.stopAfterSuccess)
    put("autoReturnToList", value.autoReturnToList)
    put("soundOnSuccess", value.soundOnSuccess)
    put("vibrateOnSuccess", value.vibrateOnSuccess)
    put("refreshIntervalMs", value.refreshIntervalMs)
    put("waitAfterSwipeMs", value.waitAfterSwipeMs)
    put("refreshSwipeDurationMs", value.refreshSwipeDurationMs)
    put("antiDetectionEnabled", value.antiDetectionEnabled)
    put("waitAfterOpenSlotMs", value.waitAfterOpenSlotMs)
    put("registrationTimeoutMs", value.registrationTimeoutMs)
    put("clickDebounceMs", value.clickDebounceMs)
    put("shiftCooldownMs", value.shiftCooldownMs)
    put("loadSwipeDurationMs", value.loadSwipeDurationMs)
    put("maxRetry", value.maxRetry)
    put("maxRegistrations", value.maxRegistrations)
    put("maxRunMinutes", value.maxRunMinutes)
    put("maxClicksPerMinute", value.maxClicksPerMinute)
    put("maxUnknownScreens", value.maxUnknownScreens)
}

internal fun restoreSettingsDraft(saved: Map<String, Any?>): AppSettings {
    val defaults = AppSettings()
    val restoredDays = (saved["selectedDaysOfWeek"] as? List<*>)
        ?.mapNotNull { (it as? Number)?.toInt() }
        ?.let(AppSettings::normalizeDaysOfWeek)
        ?: defaults.selectedDaysOfWeek
    return defaults.copy(
        targetPackage = saved["targetPackage"] as? String ?: defaults.targetPackage,
        rapidRefreshEnabled = saved["rapidRefreshEnabled"] as? Boolean ?: false,
        rapidRefreshIntervalMs = saved["rapidRefreshIntervalMs"] as? Long ?: 800L,
        dryRunMode = saved["dryRunMode"] as? Boolean ?: defaults.dryRunMode,
        selectedDaysOfWeek = restoredDays,
        selectedShiftIds = (saved["selectedShiftIds"] as? List<*>)?.filterIsInstance<String>()?.toSet() ?: defaults.selectedShiftIds,
        selectedShiftIdsByDay = decodeDayShiftIds(saved["selectedShiftIdsByDay"] as? String ?: ""),
        scheduleScreenTexts = (saved["scheduleScreenTexts"] as? List<*>)?.mapNotNull { it as? String } ?: defaults.scheduleScreenTexts,
        detailScreenTexts = (saved["detailScreenTexts"] as? List<*>)?.mapNotNull { it as? String } ?: defaults.detailScreenTexts,
        registerButtonTexts = (saved["registerButtonTexts"] as? List<*>)?.mapNotNull { it as? String } ?: defaults.registerButtonTexts,
        noSlotTexts = (saved["noSlotTexts"] as? List<*>)?.mapNotNull { it as? String } ?: defaults.noSlotTexts,
        successTexts = (saved["successTexts"] as? List<*>)?.mapNotNull { it as? String } ?: defaults.successTexts,
        fullTexts = (saved["fullTexts"] as? List<*>)?.mapNotNull { it as? String } ?: defaults.fullTexts,
        networkErrorTexts = (saved["networkErrorTexts"] as? List<*>)?.mapNotNull { it as? String } ?: defaults.networkErrorTexts,
        refreshRateLimitTexts = (saved["refreshRateLimitTexts"] as? List<*>)?.mapNotNull { it as? String } ?: defaults.refreshRateLimitTexts,
        loadingTexts = (saved["loadingTexts"] as? List<*>)?.mapNotNull { it as? String } ?: defaults.loadingTexts,
        prohibitedTexts = (saved["prohibitedTexts"] as? List<*>)?.mapNotNull { it as? String } ?: defaults.prohibitedTexts,
        passiveWatchMode = saved["passiveWatchMode"] as? Boolean ?: defaults.passiveWatchMode,
        minRefreshIntervalMinutes = saved["minRefreshIntervalMinutes"] as? Int ?: defaults.minRefreshIntervalMinutes,
        maxRefreshIntervalMinutes = saved["maxRefreshIntervalMinutes"] as? Int ?: defaults.maxRefreshIntervalMinutes,
        scheduledStartEnabled = saved["scheduledStartEnabled"] as? Boolean ?: defaults.scheduledStartEnabled,
        scheduledStartEpochMs = (saved["scheduledStartEpochMs"] as? Number)?.toLong(),
        autoCancelWrongShift = saved["autoCancelWrongShift"] as? Boolean ?: defaults.autoCancelWrongShift,
        showOverlay = saved["showOverlay"] as? Boolean ?: defaults.showOverlay,
        keepScreenOn = saved["keepScreenOn"] as? Boolean ?: defaults.keepScreenOn,
        continuousMode = saved["continuousMode"] as? Boolean ?: defaults.continuousMode,
        registerAll = saved["registerAll"] as? Boolean ?: defaults.registerAll,
        stopAfterSuccess = saved["stopAfterSuccess"] as? Boolean ?: defaults.stopAfterSuccess,
        autoReturnToList = saved["autoReturnToList"] as? Boolean ?: defaults.autoReturnToList,
        soundOnSuccess = saved["soundOnSuccess"] as? Boolean ?: defaults.soundOnSuccess,
        vibrateOnSuccess = saved["vibrateOnSuccess"] as? Boolean ?: defaults.vibrateOnSuccess,
        refreshIntervalMs = saved["refreshIntervalMs"] as? Long ?: defaults.refreshIntervalMs,
        waitAfterSwipeMs = saved["waitAfterSwipeMs"] as? Long ?: defaults.waitAfterSwipeMs,
        refreshSwipeDurationMs = saved["refreshSwipeDurationMs"] as? Long ?: defaults.refreshSwipeDurationMs,
        antiDetectionEnabled = saved["antiDetectionEnabled"] as? Boolean ?: defaults.antiDetectionEnabled,
        waitAfterOpenSlotMs = saved["waitAfterOpenSlotMs"] as? Long ?: defaults.waitAfterOpenSlotMs,
        registrationTimeoutMs = saved["registrationTimeoutMs"] as? Long ?: defaults.registrationTimeoutMs,
        clickDebounceMs = saved["clickDebounceMs"] as? Long ?: defaults.clickDebounceMs,
        shiftCooldownMs = saved["shiftCooldownMs"] as? Long ?: defaults.shiftCooldownMs,
        loadSwipeDurationMs = saved["loadSwipeDurationMs"] as? Long ?: defaults.loadSwipeDurationMs,
        maxRetry = saved["maxRetry"] as? Int ?: defaults.maxRetry,
        maxRegistrations = saved["maxRegistrations"] as? Int ?: defaults.maxRegistrations,
        maxRunMinutes = saved["maxRunMinutes"] as? Int ?: defaults.maxRunMinutes,
        maxClicksPerMinute = saved["maxClicksPerMinute"] as? Int ?: defaults.maxClicksPerMinute,
        maxUnknownScreens = saved["maxUnknownScreens"] as? Int ?: defaults.maxUnknownScreens
    )
}
