package com.autoregistershift.model

import com.autoregistershift.util.TimeRegex
import java.time.LocalDate

data class AppSettings(
    val targetPackage: String = com.autoregistershift.model.DEFAULT_TARGET_PACKAGE,
    /** Selected canonical 2h shift IDs; empty means accept ANY open shift. */
    val selectedShiftIds: Set<String> = emptySet(),
    val selectedZoneIds: Set<String> = emptySet(),
    val dryRunMode: Boolean = false,
    val scheduleScreenTexts: List<String> = listOf("Lịch nhận cuốc", "Giờ vàng", "Khung giờ"),
    val registerButtonTexts: List<String> = listOf("Đăng ký giờ làm", "Đăng ký"),
    val noSlotTexts: List<String> = listOf(
        "Các khung giờ đã được đặt hết",
        "Hiện chưa có cuốc xe nào",
        "Vui lòng thử lại hoặc chuyển sang ngày khác",
        "Không có khung giờ",
        "Không có ca"
    ),
    val successTexts: List<String> = listOf("Đăng ký thành công"),
    val fullTexts: List<String> = listOf(
        "Ca đã đầy",
        "Không còn chỗ",
        "Khung giờ đã được đặt hết",
        "đã được đặt hết",
        "đã đặt hết",
        "đã bị người khác đăng ký",
        "người khác đăng ký",
        "đã có người đăng ký",
        "đã có người nhận",
        "đã hết chỗ",
        "hết chỗ",
        "hết ca",
        "hết lượt",
        "đã đủ người",
        "đã đủ số lượng",
        "không còn khả dụng",
        "không khả dụng"
    ),
    val networkErrorTexts: List<String> = listOf("Có lỗi xảy ra", "Không thể kết nối", "Vui lòng thử lại"),
    val refreshRateLimitTexts: List<String> = listOf(
        "kiểm tra cuốc xe quá thường xuyên",
        "thao tác chậm hơn",
        "thao tác chậm lại",
        "thao tác quá nhanh",
        "thử lại sau ít phút",
        "thử lại sau vài phút",
        "vui lòng thử lại sau"
    ),
    val detailScreenTexts: List<String> = listOf(
        "Chi tiết",
        "Đăng ký giờ làm",
        "Thời gian làm việc",
        "Thu nhập cố định",
        "Loại dịch vụ",
        "Cách thức hoạt động của Giờ vàng"
    ),
    val loadingTexts: List<String> = listOf("Đang tải", "Vui lòng chờ"),
    val prohibitedTexts: List<String> = listOf(
        "CAPTCHA", "Mã OTP", "Nhập OTP", "Xác minh danh tính", "Verification code"
    ),
    val refreshIntervalMs: Long = 1_000,
    val waitAfterSwipeMs: Long = 100,
    val waitAfterOpenSlotMs: Long = 1_000,
    val registrationTimeoutMs: Long = 8_000,
    val maxRetry: Int = 3,
    val clickDebounceMs: Long = 60,
    val shiftCooldownMs: Long = 30_000,
    val maxRegistrations: Int = 10,
    val maxRunMinutes: Int = 60,
    val maxClicksPerMinute: Int = 20,
    val maxRefreshesPerMinute: Int = 80,
    val maxUnknownScreens: Int = 5,
    val refreshSwipeDurationMs: Long = 120,
    val loadSwipeDurationMs: Long = 450,
    val registerAll: Boolean = true,
    val stopAfterSuccess: Boolean = false,
    val autoReturnToList: Boolean = true,
    val soundOnSuccess: Boolean = true,
    val vibrateOnSuccess: Boolean = true,
    val showOverlay: Boolean = true,
    val keepScreenOn: Boolean = false,
    val continuousMode: Boolean = true,
    /**
     * Enables bounded spatial/duration gesture variation in [com.autoregistershift.automation.AntiDetectionPolicy];
     * defaults to `true`. Immediate shift registration taps bypass artificial pre-click delays regardless.
     */
    val antiDetectionEnabled: Boolean = true,
    /** Legacy value retained for decoding older DataStore files; no runtime effect. */
    val scanJitterPercent: Int = 12,
    val coordinates: List<CoordinatePoint> = CoordinatePoint.defaults,
    /** Stay on the schedule screen passively watching continuously; healthy reloads use the minute range below. */
    val passiveWatchMode: Boolean = DEFAULT_PASSIVE_WATCH_MODE,
    /** Optional schedule reload cadence; off retains the passive 2–5 minute policy. */
    val rapidRefreshEnabled: Boolean = false,
    val rapidRefreshIntervalMs: Long = 800L,
    /** Lower bound (minutes, 2..5) for randomized periodic refresh while the schedule screen is healthy. */
    val minRefreshIntervalMinutes: Int = DEFAULT_MIN_HEALTHY_REFRESH_MINUTES,
    /** Upper bound (minutes, min..5) for randomized periodic refresh while the schedule screen is healthy. */
    val maxRefreshIntervalMinutes: Int = DEFAULT_MAX_HEALTHY_REFRESH_MINUTES,
    /** Selected ISO-8601 weekdays (`1=Mon/T2 .. 7=Sun/CN`); empty means ANY day / no day filter. */
    val selectedDaysOfWeek: Set<Int> = emptySet(),
    /** Delayed start toggle; when true with a valid [scheduledStartEpochMs], parks in wait until due. */
    val scheduledStartEnabled: Boolean = false,
    /** One-shot wall-clock trigger epoch ms for delayed start; preserved while disabled so UI remembers choice. */
    val scheduledStartEpochMs: Long? = null,
    /** Automatically cancel confirmed bookings that violate non-empty day/shift filters (pre-confirm abort always runs). */
    val autoCancelWrongShift: Boolean = false,
    /** ISO weekday -> canonical 2h IDs. Missing inherits selectedShiftIds; explicit empty accepts any shift.
     * This map never enables a weekday: selectedDaysOfWeek remains the independent day filter.
     */
    val selectedShiftIdsByDay: Map<Int, Set<String>> = emptyMap()
) {
    /** Normalized healthy-refresh lower bound in milliseconds (120_000..300_000). */
    val minRefreshIntervalMs: Long
        get() = normalizeHealthyRefreshMinutes(minRefreshIntervalMinutes, maxRefreshIntervalMinutes).first * MILLIS_PER_MINUTE

    /** Normalized healthy-refresh upper bound in milliseconds (minRefreshIntervalMs..300_000). */
    val maxRefreshIntervalMs: Long
        get() = normalizeHealthyRefreshMinutes(minRefreshIntervalMinutes, maxRefreshIntervalMinutes).second * MILLIS_PER_MINUTE

    /** Active package routed to [SIMULATOR_PACKAGE] when [dryRunMode] is enabled. */
    val effectiveTargetPackage: String
        get() = if (dryRunMode) SIMULATOR_PACKAGE else targetPackage

    /** Empty [selectedShiftIds] accepts any valid shift range (canonicalizing 22:00-00:00 and 6:00-8:00). */
    fun matchesShiftId(shiftId: String): Boolean {
        val canonical = TargetShift.fromId(shiftId)?.id
        if (selectedShiftIds.isEmpty()) {
            return canonical != null || TimeRegex.parseRange(shiftId) != null
        }
        if (canonical == null) return false
        return selectedShiftIds.any { it == canonical || TargetShift.fromId(it)?.id == canonical }
    }

    /** Convenience range check against [selectedShiftIds], accepting midnight 00:00 end and single-digit hours. */
    fun matchesShiftRange(startTime: String, endTime: String): Boolean {
        val (start, end) = TimeRegex.normalizeRange(startTime, endTime) ?: return false
        return matchesShiftId("$start-$end")
    }

    fun selectedShiftsForDay(dayOfWeekIso: Int): Set<String> =
        selectedShiftIdsByDay[dayOfWeekIso] ?: selectedShiftIds

    fun selectedShiftsForDay(date: LocalDate): Set<String> = selectedShiftsForDay(date.dayOfWeek.value)

    /** Match the actual calendar date, never the union of different weekdays' shifts. */
    fun matchesShiftForDate(date: LocalDate, shiftId: String): Boolean {
        if (!matchesDayOfWeek(date.dayOfWeek.value)) return false
        val selected = selectedShiftsForDay(date)
        if (selected.isEmpty()) return TimeRegex.parseRange(shiftId) != null
        val canonical = TargetShift.fromId(shiftId)?.id ?: return false
        return selected.any { TargetShift.fromId(it)?.id == canonical }
    }

    fun matchesShiftForDate(date: LocalDate, startTime: String, endTime: String): Boolean =
        TimeRegex.formatRangeId(startTime, endTime)?.let { matchesShiftForDate(date, it) } == true

    /** Empty [selectedDaysOfWeek] accepts any ISO-8601 weekday `1..7`. */
    fun matchesDayOfWeek(dayOfWeekIso: Int): Boolean =
        dayOfWeekIso in 1..7 && (selectedDaysOfWeek.isEmpty() || dayOfWeekIso in selectedDaysOfWeek)

    /** True only when delayed start is enabled with a future trigger timestamp. */
    fun isScheduledStartPending(nowEpochMs: Long = System.currentTimeMillis()): Boolean =
        scheduledStartEnabled && (scheduledStartEpochMs ?: 0L) > nowEpochMs

    companion object {
        const val DEFAULT_TARGET_PACKAGE = com.autoregistershift.model.DEFAULT_TARGET_PACKAGE
        const val DEFAULT_PASSIVE_WATCH_MODE = true
        const val MIN_HEALTHY_REFRESH_MINUTES = 2
        const val MAX_HEALTHY_REFRESH_MINUTES = 5
        const val DEFAULT_MIN_HEALTHY_REFRESH_MINUTES = 2
        const val DEFAULT_MAX_HEALTHY_REFRESH_MINUTES = 5
        const val MILLIS_PER_MINUTE = 60_000L
        const val MIN_HEALTHY_REFRESH_MS = MIN_HEALTHY_REFRESH_MINUTES * MILLIS_PER_MINUTE
        const val MAX_HEALTHY_REFRESH_MS = MAX_HEALTHY_REFRESH_MINUTES * MILLIS_PER_MINUTE
        val HEALTHY_REFRESH_PRESETS: List<Pair<Int, Int>> = listOf(2 to 3, 2 to 5, 3 to 5)

        /** Clamps both bounds into [MIN_HEALTHY_REFRESH_MINUTES]..[MAX_HEALTHY_REFRESH_MINUTES] with min <= max. */
        fun normalizeHealthyRefreshMinutes(minMinutes: Int, maxMinutes: Int): Pair<Int, Int> {
            val clampedMin = minMinutes.coerceIn(MIN_HEALTHY_REFRESH_MINUTES, MAX_HEALTHY_REFRESH_MINUTES)
            val clampedMax = maxMinutes.coerceIn(clampedMin, MAX_HEALTHY_REFRESH_MINUTES)
            return clampedMin to clampedMax
        }

        /** Filters and sorts ISO-8601 weekdays (`1=Mon/T2 .. 7=Sun/CN`) into a deterministic set. */
        fun normalizeDaysOfWeek(days: Collection<Int>): Set<Int> =
            days.filter { it in 1..7 }.toSortedSet().toCollection(LinkedHashSet())

        fun normalizeShiftIdsByDay(days: Map<Int, Set<String>>): Map<Int, Set<String>> =
            days.filterKeys { it in 1..7 }.toSortedMap().mapValues { (_, ids) ->
                TargetShift.normalizeSelectedIds(ids)
            }

        /**
         * Normalizes delayed scheduled start: preserves positive saved timestamps even when disabled,
         * drops non-positive timestamps to null, and forces [enabled] false if timestamp is missing.
         */
        fun normalizeScheduledStart(enabled: Boolean, epochMs: Long?): Pair<Boolean, Long?> {
            val cleanEpoch = epochMs?.takeIf { it > 0L }
            return (enabled && cleanEpoch != null) to cleanEpoch
        }
    }
}
