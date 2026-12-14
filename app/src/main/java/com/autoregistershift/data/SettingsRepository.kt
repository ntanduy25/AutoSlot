package com.autoregistershift.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.autoregistershift.automation.ScanBudgetPolicy
import com.autoregistershift.model.AppSettings
import com.autoregistershift.model.CoordinatePoint
import com.autoregistershift.model.TargetShift
import com.autoregistershift.model.normalized
import com.autoregistershift.model.encodeDayShiftIds
import com.autoregistershift.model.decodeDayShiftIds
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

val Context.appDataStore by preferencesDataStore(name = "auto_register_shift")

class SettingsRepository internal constructor(private val dataStore: DataStore<Preferences>) {
    constructor(context: Context) : this(context.appDataStore)

    val settings: Flow<AppSettings> = dataStore.data.map { it.toSettings() }

    suspend fun update(transform: (AppSettings) -> AppSettings) {
        dataStore.edit { preferences ->
            preferences.write(transform(preferences.toSettings()).normalized())
        }
    }

    suspend fun reset() = update { AppSettings() }

    suspend fun toggleShift(shiftId: String, selected: Boolean) {
        val canonical = TargetShift.fromId(shiftId)?.id ?: return
        update { current ->
            current.copy(
                selectedShiftIds = if (selected) {
                    current.selectedShiftIds + canonical
                } else {
                    current.selectedShiftIds - canonical
                }
            )
        }
    }

    suspend fun setSelectedShifts(shiftIds: Set<String>) = update { current ->
        current.copy(selectedShiftIds = TargetShift.normalizeSelectedIds(shiftIds))
    }

    /** null removes the override (inherit); emptySet explicitly accepts all shifts on this weekday. */
    suspend fun setSelectedShiftsForDay(dayIso: Int, shiftIds: Set<String>?) {
        require(dayIso in 1..7)
        update { current ->
            current.copy(selectedShiftIdsByDay = if (shiftIds == null) {
                current.selectedShiftIdsByDay - dayIso
            } else {
                current.selectedShiftIdsByDay + (dayIso to TargetShift.normalizeSelectedIds(shiftIds))
            })
        }
    }

    suspend fun toggleZone(zoneId: String, selected: Boolean) {
        val trimmed = zoneId.trim()
        if (trimmed.isEmpty()) return
        update { current ->
            current.copy(
                selectedZoneIds = if (selected) {
                    current.selectedZoneIds + trimmed
                } else {
                    current.selectedZoneIds - trimmed
                }
            )
        }
    }

    suspend fun setSelectedZones(zoneIds: Set<String>) = update { current ->
        current.copy(selectedZoneIds = zoneIds)
    }

    suspend fun setHealthyRefreshMinutes(minMinutes: Int, maxMinutes: Int) = update { current ->
        val (min, max) = AppSettings.normalizeHealthyRefreshMinutes(minMinutes, maxMinutes)
        current.copy(minRefreshIntervalMinutes = min, maxRefreshIntervalMinutes = max)
    }

    suspend fun setPassiveWatchMode(enabled: Boolean) = update { current ->
        current.copy(passiveWatchMode = enabled)
    }

    suspend fun setDryRunMode(enabled: Boolean) = update { current ->
        current.copy(dryRunMode = enabled)
    }

    suspend fun toggleDayOfWeek(dayIso: Int, selected: Boolean) {
        if (dayIso !in 1..7) return
        update { current ->
            val next = if (selected) {
                current.selectedDaysOfWeek + dayIso
            } else {
                current.selectedDaysOfWeek - dayIso
            }
            current.copy(selectedDaysOfWeek = AppSettings.normalizeDaysOfWeek(next))
        }
    }

    suspend fun setSelectedDaysOfWeek(days: Set<Int>) = update { current ->
        current.copy(selectedDaysOfWeek = AppSettings.normalizeDaysOfWeek(days))
    }

    suspend fun setScheduledStart(enabled: Boolean, epochMs: Long?) = update { current ->
        val (cleanEnabled, cleanEpoch) = AppSettings.normalizeScheduledStart(enabled, epochMs)
        current.copy(scheduledStartEnabled = cleanEnabled, scheduledStartEpochMs = cleanEpoch)
    }

    suspend fun setAutoCancelWrongShift(enabled: Boolean) = update { current ->
        current.copy(autoCancelWrongShift = enabled)
    }

    suspend fun setShowOverlay(show: Boolean) = update { current ->
        current.copy(showOverlay = show)
    }

    private fun MutablePreferences.write(value: AppSettings) {
        this[Keys.schemaVersion] = CURRENT_SCHEMA_VERSION
        this[Keys.targetPackage] = value.targetPackage
        this[Keys.selectedShifts] = value.selectedShiftIds
        this[Keys.shiftsByDay] = encodeDayShiftIds(value.selectedShiftIdsByDay)
        this[Keys.selectedZones] = value.selectedZoneIds
        this[Keys.dryRun] = value.dryRunMode
        this[Keys.rapidRefreshEnabled] = value.rapidRefreshEnabled
        this[Keys.rapidRefreshIntervalMs] = value.rapidRefreshIntervalMs
        this[Keys.scheduleTexts] = value.scheduleScreenTexts.encodeList()
        this[Keys.registerTexts] = value.registerButtonTexts.encodeList()
        this[Keys.noSlotTexts] = value.noSlotTexts.encodeList()
        this[Keys.successTexts] = value.successTexts.encodeList()
        this[Keys.fullTexts] = value.fullTexts.encodeList()
        this[Keys.errorTexts] = value.networkErrorTexts.encodeList()
        this[Keys.rateLimitTexts] = value.refreshRateLimitTexts.encodeList()
        this[Keys.detailTexts] = value.detailScreenTexts.encodeList()
        this[Keys.loadingTexts] = value.loadingTexts.encodeList()
        this[Keys.prohibitedTexts] = value.prohibitedTexts.encodeList()
        this[Keys.refreshInterval] = value.refreshIntervalMs
        this[Keys.waitAfterSwipe] = value.waitAfterSwipeMs
        this[Keys.waitAfterOpen] = value.waitAfterOpenSlotMs
        this[Keys.resultTimeout] = value.registrationTimeoutMs
        this[Keys.maxRetry] = value.maxRetry
        this[Keys.clickDebounce] = value.clickDebounceMs
        this[Keys.cooldown] = value.shiftCooldownMs
        this[Keys.maxRegistrations] = value.maxRegistrations
        this[Keys.maxRunMinutes] = value.maxRunMinutes
        this[Keys.maxClicks] = value.maxClicksPerMinute
        this[Keys.maxRefreshes] = value.maxRefreshesPerMinute
        this[Keys.maxUnknown] = value.maxUnknownScreens
        this[Keys.refreshDuration] = value.refreshSwipeDurationMs
        this[Keys.loadDuration] = value.loadSwipeDurationMs
        this[Keys.registerAll] = value.registerAll
        this[Keys.stopAfterSuccess] = value.stopAfterSuccess
        this[Keys.autoBack] = value.autoReturnToList
        this[Keys.sound] = value.soundOnSuccess
        this[Keys.vibrate] = value.vibrateOnSuccess
        this[Keys.overlay] = value.showOverlay
        this[Keys.keepScreen] = value.keepScreenOn
        this[Keys.continuousMode] = value.continuousMode
        this[Keys.antiDetection] = value.antiDetectionEnabled
        this[Keys.coordinates] = value.coordinates.joinToString("\n") {
            listOf(it.id, it.name, it.xRatio, it.yRatio, it.enabled).joinToString("\t")
        }
        this[Keys.passiveWatchMode] = value.passiveWatchMode
        this[Keys.minRefreshIntervalMinutes] = value.minRefreshIntervalMinutes
        this[Keys.maxRefreshIntervalMinutes] = value.maxRefreshIntervalMinutes
        this[Keys.selectedDaysOfWeek] = value.selectedDaysOfWeek.mapTo(LinkedHashSet()) { it.toString() }
        this[Keys.scheduledStartEnabled] = value.scheduledStartEnabled
        val cleanEpoch = value.scheduledStartEpochMs?.takeIf { it > 0L }
        if (cleanEpoch != null) {
            this[Keys.scheduledStartEpochMs] = cleanEpoch
        } else {
            remove(Keys.scheduledStartEpochMs)
        }
        this[Keys.autoCancelWrongShift] = value.autoCancelWrongShift
    }

    private fun androidx.datastore.preferences.core.Preferences.toSettings(): AppSettings {
        val defaults = AppSettings()
        val schemaVersion = this[Keys.schemaVersion] ?: 0
        val storedRefresh = this[Keys.refreshInterval] ?: defaults.refreshIntervalMs
        val storedWaitAfterSwipe = this[Keys.waitAfterSwipe] ?: defaults.waitAfterSwipeMs
        val storedClickDebounce = this[Keys.clickDebounce] ?: defaults.clickDebounceMs
        val storedRefreshDuration = this[Keys.refreshDuration] ?: defaults.refreshSwipeDurationMs
        val wasPreviousFastPreset = schemaVersion == 4 &&
            storedRefresh == 1_000L &&
            storedWaitAfterSwipe == 600L
        val wasExtremeFastPreset = schemaVersion == 5 &&
            storedRefresh == 500L &&
            storedWaitAfterSwipe == 300L
        // Preserve any persisted user interval. The 1000 ms default only applies when absent.
        val hasCustomScanTiming = schemaVersion >= 12
        val scanIntervalMs = ScanBudgetPolicy.normalizeInterval(storedRefresh)
        val scanJitterPercent = (if (hasCustomScanTiming) {
            this[Keys.scanJitter] ?: defaults.scanJitterPercent
        } else {
            defaults.scanJitterPercent
        }).coerceIn(0, 30)
        val antiDetectionEnabled = if (hasCustomScanTiming) {
            this[Keys.antiDetection] ?: defaults.antiDetectionEnabled
        } else {
            defaults.antiDetectionEnabled
        }
        val storedSelectedShifts = this[Keys.selectedShifts]
        val selectedShiftIds = if (storedSelectedShifts == null) {
            defaults.selectedShiftIds
        } else {
            TargetShift.normalizeSelectedIds(
                storedSelectedShifts,
                migrateLegacy = schemaVersion < SCHEMA_VERSION_TWO_HOUR_SLOTS
            )
        }
        val (minRefreshMinutes, maxRefreshMinutes) = AppSettings.normalizeHealthyRefreshMinutes(
            this[Keys.minRefreshIntervalMinutes] ?: defaults.minRefreshIntervalMinutes,
            this[Keys.maxRefreshIntervalMinutes] ?: defaults.maxRefreshIntervalMinutes
        )
        val selectedDays = this[Keys.selectedDaysOfWeek]
            ?.mapNotNull(String::toIntOrNull)
            ?.let(AppSettings::normalizeDaysOfWeek)
            ?: defaults.selectedDaysOfWeek
        val (scheduledStartEnabled, scheduledStartEpochMs) = AppSettings.normalizeScheduledStart(
            this[Keys.scheduledStartEnabled] ?: defaults.scheduledStartEnabled,
            this[Keys.scheduledStartEpochMs] ?: defaults.scheduledStartEpochMs
        )
        return defaults.copy(
            targetPackage = this[Keys.targetPackage] ?: defaults.targetPackage,
            selectedShiftIds = selectedShiftIds,
            selectedShiftIdsByDay = decodeDayShiftIds(this[Keys.shiftsByDay].orEmpty()),
            selectedZoneIds = this[Keys.selectedZones] ?: defaults.selectedZoneIds,
            dryRunMode = this[Keys.dryRun] ?: defaults.dryRunMode,
            rapidRefreshEnabled = this[Keys.rapidRefreshEnabled] ?: false,
            rapidRefreshIntervalMs = this[Keys.rapidRefreshIntervalMs] ?: 800L,
            scheduleScreenTexts = this[Keys.scheduleTexts].decodeList(defaults.scheduleScreenTexts),
            registerButtonTexts = this[Keys.registerTexts].decodeList(defaults.registerButtonTexts),
            noSlotTexts = this[Keys.noSlotTexts].decodeList(defaults.noSlotTexts),
            successTexts = this[Keys.successTexts].decodeList(defaults.successTexts),
            fullTexts = this[Keys.fullTexts].decodeList(defaults.fullTexts),
            networkErrorTexts = this[Keys.errorTexts].decodeList(defaults.networkErrorTexts),
            refreshRateLimitTexts =
                this[Keys.rateLimitTexts].decodeList(defaults.refreshRateLimitTexts),
            detailScreenTexts = this[Keys.detailTexts].decodeList(defaults.detailScreenTexts),
            loadingTexts = this[Keys.loadingTexts].decodeList(defaults.loadingTexts),
            prohibitedTexts = this[Keys.prohibitedTexts].decodeList(defaults.prohibitedTexts),
            refreshIntervalMs = scanIntervalMs,
            waitAfterSwipeMs = if (hasCustomScanTiming) {
                (this[Keys.waitAfterSwipe] ?: defaults.waitAfterSwipeMs).coerceIn(20, 1_500)
            } else {
                defaults.waitAfterSwipeMs
            },
            waitAfterOpenSlotMs = this[Keys.waitAfterOpen] ?: defaults.waitAfterOpenSlotMs,
            registrationTimeoutMs = this[Keys.resultTimeout] ?: defaults.registrationTimeoutMs,
            maxRetry = this[Keys.maxRetry] ?: defaults.maxRetry,
            clickDebounceMs = when {
                schemaVersion < 10 -> 60L
                wasPreviousFastPreset && storedClickDebounce == 150L -> 100L
                wasExtremeFastPreset && storedClickDebounce == 100L -> 100L
                schemaVersion < 4 && storedClickDebounce == 500L -> 200L
                else -> storedClickDebounce
            },
            shiftCooldownMs = this[Keys.cooldown] ?: defaults.shiftCooldownMs,
            maxRegistrations = this[Keys.maxRegistrations] ?: defaults.maxRegistrations,
            maxRunMinutes = this[Keys.maxRunMinutes] ?: defaults.maxRunMinutes,
            maxClicksPerMinute = this[Keys.maxClicks] ?: defaults.maxClicksPerMinute,
            maxRefreshesPerMinute = ScanBudgetPolicy.refreshesPerMinute(scanIntervalMs),
            maxUnknownScreens = this[Keys.maxUnknown] ?: defaults.maxUnknownScreens,
            refreshSwipeDurationMs = if (hasCustomScanTiming) {
                storedRefreshDuration.coerceIn(60, 400)
            } else {
                defaults.refreshSwipeDurationMs
            },
            loadSwipeDurationMs = this[Keys.loadDuration] ?: defaults.loadSwipeDurationMs,
            registerAll = this[Keys.registerAll] ?: defaults.registerAll,
            stopAfterSuccess = this[Keys.stopAfterSuccess] ?: defaults.stopAfterSuccess,
            autoReturnToList = this[Keys.autoBack] ?: defaults.autoReturnToList,
            soundOnSuccess = this[Keys.sound] ?: defaults.soundOnSuccess,
            vibrateOnSuccess = this[Keys.vibrate] ?: defaults.vibrateOnSuccess,
            showOverlay = this[Keys.overlay] ?: defaults.showOverlay,
            keepScreenOn = this[Keys.keepScreen] ?: defaults.keepScreenOn,
            continuousMode = this[Keys.continuousMode] ?: defaults.continuousMode,
            antiDetectionEnabled = antiDetectionEnabled,
            scanJitterPercent = scanJitterPercent,
            coordinates = decodeCoordinates(this[Keys.coordinates], defaults.coordinates, schemaVersion),
            passiveWatchMode = this[Keys.passiveWatchMode] ?: defaults.passiveWatchMode,
            minRefreshIntervalMinutes = minRefreshMinutes,
            maxRefreshIntervalMinutes = maxRefreshMinutes,
            selectedDaysOfWeek = selectedDays,
            scheduledStartEnabled = scheduledStartEnabled,
            scheduledStartEpochMs = scheduledStartEpochMs,
            autoCancelWrongShift = this[Keys.autoCancelWrongShift] ?: defaults.autoCancelWrongShift
        ).normalized()
    }

    private fun List<String>.encodeList() = joinToString("\n")
    private fun String?.decodeList(default: List<String>) =
        this?.lineSequence()?.map(String::trim)?.filter(String::isNotBlank)?.toList()
            ?: default

    private fun decodeCoordinates(
        raw: String?,
        defaults: List<CoordinatePoint>,
        schemaVersion: Int
    ): List<CoordinatePoint> {
        if (raw.isNullOrBlank()) return defaults
        val parsed = raw.lineSequence().mapNotNull { line ->
            val parts = line.split('\t')
            val default = defaults.firstOrNull { it.id == parts.firstOrNull() }
                ?: return@mapNotNull null
            val disabledDefault = default.copy(enabled = false)
            if (parts.size != 5) return@mapNotNull disabledDefault
            val point = CoordinatePoint(
                id = parts[0],
                name = parts[1],
                xRatio = parts[2].toFloatOrNull() ?: return@mapNotNull disabledDefault,
                yRatio = parts[3].toFloatOrNull() ?: return@mapNotNull disabledDefault,
                enabled = parts[4].toBooleanStrictOrNull() ?: false
            )
            // Only migrate the old default. A schema-12 point may be intentionally
            // placed at this position and must survive unrelated settings updates.
            if (schemaVersion < 12 && point.id == "register" &&
                kotlin.math.abs(point.xRatio - .50f) < .001f &&
                kotlin.math.abs(point.yRatio - .82f) < .001f
            ) {
                point.copy(yRatio = .91f)
            } else {
                point
            }
        }.associateBy { it.id }
        return defaults.map { parsed[it.id] ?: it }
    }

    private object Keys {
        val schemaVersion = intPreferencesKey("settings_schema_version")
        val targetPackage = stringPreferencesKey("target_package")
        val selectedShifts = stringSetPreferencesKey("selected_shift_ids")
        val shiftsByDay = stringPreferencesKey("selected_shift_ids_by_day")
        val selectedZones = stringSetPreferencesKey("selected_zone_ids")
        val dryRun = booleanPreferencesKey("dry_run_mode")
        val scheduleTexts = stringPreferencesKey("schedule_texts")
        val registerTexts = stringPreferencesKey("register_texts")
        val noSlotTexts = stringPreferencesKey("no_slot_texts")
        val successTexts = stringPreferencesKey("success_texts")
        val fullTexts = stringPreferencesKey("full_texts")
        val errorTexts = stringPreferencesKey("error_texts")
        val rateLimitTexts = stringPreferencesKey("rate_limit_texts")
        val detailTexts = stringPreferencesKey("detail_texts")
        val loadingTexts = stringPreferencesKey("loading_texts")
        val prohibitedTexts = stringPreferencesKey("prohibited_texts")
        val rapidRefreshEnabled = booleanPreferencesKey("rapid_refresh_enabled")
        val rapidRefreshIntervalMs = longPreferencesKey("rapid_refresh_interval_ms")
        val refreshInterval = longPreferencesKey("refresh_interval")
        val waitAfterSwipe = longPreferencesKey("wait_after_swipe")
        val waitAfterOpen = longPreferencesKey("wait_after_open")
        val resultTimeout = longPreferencesKey("result_timeout")
        val maxRetry = intPreferencesKey("max_retry")
        val clickDebounce = longPreferencesKey("click_debounce")
        val cooldown = longPreferencesKey("cooldown")
        val maxRegistrations = intPreferencesKey("max_registrations")
        val maxRunMinutes = intPreferencesKey("max_run_minutes")
        val maxClicks = intPreferencesKey("max_clicks")
        val maxRefreshes = intPreferencesKey("max_refreshes")
        val maxUnknown = intPreferencesKey("max_unknown")
        val refreshDuration = longPreferencesKey("refresh_duration")
        val loadDuration = longPreferencesKey("load_duration")
        val registerAll = booleanPreferencesKey("register_all")
        val stopAfterSuccess = booleanPreferencesKey("stop_after_success")
        val autoBack = booleanPreferencesKey("auto_back")
        val sound = booleanPreferencesKey("sound")
        val vibrate = booleanPreferencesKey("vibrate")
        val overlay = booleanPreferencesKey("overlay")
        val keepScreen = booleanPreferencesKey("keep_screen")
        val continuousMode = booleanPreferencesKey("continuous_mode")
        val antiDetection = booleanPreferencesKey("anti_detection")
        val scanJitter = intPreferencesKey("scan_jitter_percent")
        val coordinates = stringPreferencesKey("coordinates")
        val passiveWatchMode = booleanPreferencesKey("passive_watch_mode")
        val minRefreshIntervalMinutes = intPreferencesKey("min_refresh_interval_minutes")
        val maxRefreshIntervalMinutes = intPreferencesKey("max_refresh_interval_minutes")
        val selectedDaysOfWeek = stringSetPreferencesKey("selected_days_of_week")
        val scheduledStartEnabled = booleanPreferencesKey("scheduled_start_enabled")
        val scheduledStartEpochMs = longPreferencesKey("scheduled_start_epoch_ms")
        val autoCancelWrongShift = booleanPreferencesKey("auto_cancel_wrong_shift")
    }

    companion object {
        private const val SCHEMA_VERSION_TWO_HOUR_SLOTS = 14
        internal const val CURRENT_SCHEMA_VERSION = 17
    }
}
