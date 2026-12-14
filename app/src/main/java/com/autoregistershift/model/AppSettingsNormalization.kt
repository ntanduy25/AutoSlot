package com.autoregistershift.model

import com.autoregistershift.automation.ScanBudgetPolicy

/** Validate every storage read/write, including changes made outside Settings UI. */
fun AppSettings.normalized(): AppSettings {
    val (minRefreshMinutes, maxRefreshMinutes) = AppSettings.normalizeHealthyRefreshMinutes(
        minRefreshIntervalMinutes,
        maxRefreshIntervalMinutes
    )
    val (cleanScheduledEnabled, cleanScheduledEpoch) = AppSettings.normalizeScheduledStart(
        scheduledStartEnabled,
        scheduledStartEpochMs
    )
    return copy(
        targetPackage = targetPackage.trim(),
        selectedShiftIds = TargetShift.normalizeSelectedIds(selectedShiftIds, migrateLegacy = false),
        selectedShiftIdsByDay = AppSettings.normalizeShiftIdsByDay(selectedShiftIdsByDay),
        selectedZoneIds = selectedZoneIds.map(String::trim).filter(String::isNotBlank).toSet(),
        scheduleScreenTexts = scheduleScreenTexts.cleaned(),
        detailScreenTexts = detailScreenTexts.cleaned(),
        registerButtonTexts = registerButtonTexts.cleaned(),
        noSlotTexts = noSlotTexts.cleaned(),
        successTexts = successTexts.cleaned(),
        fullTexts = fullTexts.cleaned(),
        networkErrorTexts = networkErrorTexts.cleaned(),
        refreshRateLimitTexts = refreshRateLimitTexts.cleaned(),
        loadingTexts = loadingTexts.cleaned(),
        prohibitedTexts = prohibitedTexts.cleaned(),
        refreshIntervalMs = ScanBudgetPolicy.normalizeInterval(refreshIntervalMs),
        waitAfterSwipeMs = waitAfterSwipeMs.coerceIn(20, 1_500),
        scanJitterPercent = scanJitterPercent.coerceIn(0, 30),
        waitAfterOpenSlotMs = waitAfterOpenSlotMs.coerceIn(200, 60_000),
        registrationTimeoutMs = registrationTimeoutMs.coerceIn(1_000, 120_000),
        maxRetry = maxRetry.coerceIn(0, 10),
        clickDebounceMs = clickDebounceMs.coerceIn(60, 60_000),
        shiftCooldownMs = shiftCooldownMs.coerceIn(1_000, 86_400_000),
        maxRegistrations = maxRegistrations.coerceAtLeast(1),
        maxRunMinutes = maxRunMinutes.coerceAtLeast(1),
        maxClicksPerMinute = maxClicksPerMinute.coerceIn(1, 120),
        maxRefreshesPerMinute = ScanBudgetPolicy.refreshesPerMinute(refreshIntervalMs),
        refreshSwipeDurationMs = refreshSwipeDurationMs.coerceIn(60, 400),
        loadSwipeDurationMs = loadSwipeDurationMs.coerceIn(350, 600),
        maxUnknownScreens = maxUnknownScreens.coerceIn(1, 20),
        coordinates = coordinates.map { point ->
            if (point.xRatio.isFinite() && point.yRatio.isFinite() &&
                point.xRatio in 0f..1f && point.yRatio in 0f..1f
            ) point else point.copy(xRatio = .5f, yRatio = .5f, enabled = false)
        },
        passiveWatchMode = passiveWatchMode,
        rapidRefreshIntervalMs = rapidRefreshIntervalMs.coerceIn(100L, 60_000L),
        minRefreshIntervalMinutes = minRefreshMinutes,
        maxRefreshIntervalMinutes = maxRefreshMinutes,
        selectedDaysOfWeek = AppSettings.normalizeDaysOfWeek(selectedDaysOfWeek),
        scheduledStartEnabled = cleanScheduledEnabled,
        scheduledStartEpochMs = cleanScheduledEpoch,
        autoCancelWrongShift = autoCancelWrongShift
    )
}

private fun List<String>.cleaned() = map(String::trim).filter(String::isNotBlank).distinct()

/** Canonical, deterministic storage; `1=` preserves an explicit ANY override. */
internal fun encodeDayShiftIds(days: Map<Int, Set<String>>): String =
    AppSettings.normalizeShiftIdsByDay(days).entries.joinToString(";") { (day, ids) ->
        "$day=${ids.joinToString(",")}"
    }

internal fun decodeDayShiftIds(raw: String): Map<Int, Set<String>> = buildMap {
    raw.split(';').forEach { row ->
        val parts = row.split('=', limit = 2)
        val day = parts.firstOrNull()?.toIntOrNull() ?: return@forEach
        if (day !in 1..7 || parts.size != 2 || containsKey(day)) return@forEach
        put(day, TargetShift.normalizeSelectedIds(parts[1].split(',').filter(String::isNotBlank)))
    }
}
