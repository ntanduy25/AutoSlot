package com.autoregistershift.automation

import com.autoregistershift.model.AppSettings
import com.autoregistershift.model.ShiftInfo
import com.autoregistershift.automation.agents.NavigationLabelPolicy
import com.autoregistershift.util.ShiftDateParser
import com.autoregistershift.util.TargetDayHelper
import java.time.LocalDate

sealed interface PreConfirmCheckResult {
    data class Allowed(val date: LocalDate, val startTime: String, val endTime: String) : PreConfirmCheckResult
    data class Mismatch(val reason: String) : PreConfirmCheckResult
}

/** Only observed facts, with null for missing or contradictory evidence. */
data class BookingIdentityEvidence(
    val date: LocalDate?,
    val range: Pair<String, String>?,
    val actualZone: String?
) {
    val isComplete: Boolean get() = date != null && range != null && !actualZone.isNullOrBlank()
}

/**
 * Always-on pre-confirm guard and post-confirm filter validator.
 * Rejects any shift whose detail/confirmation screen date or time range does not match
 * the clicked shift and active non-empty filters.
 */
object WrongShiftGuardPolicy {
    fun confirmedIdentity(
        observed: BookingIdentityEvidence,
        verifiedBeforeSubmit: BookingIdentityEvidence?,
        explicitBookingReceipt: Boolean
    ): BookingIdentityEvidence {
        val verified = verifiedBeforeSubmit?.takeIf { it.isComplete } ?: return observed
        if (!explicitBookingReceipt || observed.isComplete) return observed
        if (observed.date != null && observed.date != verified.date ||
            observed.range != null && observed.range != verified.range ||
            observed.actualZone != null && !NavigationLabelPolicy.exact(observed.actualZone, checkNotNull(verified.actualZone))
        ) return observed
        return verified
    }

    /** Prefer explicit field labels; exact known labels also support detail screens without a prefix. */
    fun actualZone(labels: List<String>, knownZoneLabels: List<String> = emptyList()): String? {
        val prefix = Regex("(?iu)^\\s*(?:khu vực(?: giờ vàng| làm việc)?|zone|area)\\s*[:：]\\s*(.+?)\\s*$")
        val fieldName = Regex("(?iu)^\\s*(?:khu vực(?: giờ vàng| làm việc)?|zone|area)\\s*[:：]?\\s*$")
        val observed = buildList {
            labels.forEachIndexed { index, label ->
                prefix.matchEntire(label)?.groupValues?.get(1)?.let(::add)
                if (fieldName.matches(label)) labels.getOrNull(index + 1)?.trim()?.takeIf { it.isNotBlank() }?.let(::add)
                knownZoneLabels.firstOrNull { NavigationLabelPolicy.exact(label, it) }?.let(::add)
            }
        }.filter { value ->
            value.isNotBlank() && !ShiftDateParser.hasCalendarLabel(value) &&
                !value.any { it == '\n' } && com.autoregistershift.util.TimeRegex.findAll(value).isEmpty()
        }.distinctBy(NavigationLabelPolicy::normalize)
        return observed.singleOrNull()
    }

    fun observedIdentity(
        text: String,
        labels: List<String> = text.lines(),
        selectedDateLabels: List<String> = emptyList(),
        knownZoneLabels: List<String> = emptyList(),
        today: LocalDate = LocalDate.now()
    ): BookingIdentityEvidence = BookingIdentityEvidence(
        date = resolveConcreteDate(text, selectedDateLabels, null, null, today),
        range = SlotRangePolicy.singleRange(text),
        actualZone = actualZone(labels, knownZoneLabels)
    )

    fun evaluatePreConfirm(
        settings: AppSettings,
        expectedShift: ShiftInfo,
        detailScreenText: String,
        selectedDateLabels: List<String>,
        activeTargetDate: LocalDate?,
        today: LocalDate = LocalDate.now(),
        expectedZoneLabel: String? = null,
        detailLabels: List<String> = detailScreenText.lines(),
        knownZoneLabels: List<String> = emptyList(),
        observedCardZone: String? = null
    ): PreConfirmCheckResult {
        val actualRange = SlotRangePolicy.singleRange(detailScreenText)
            ?: return PreConfirmCheckResult.Mismatch("Không xác định duy nhất khung giờ trên trang xác nhận")
        val expectedRange = SlotRangePolicy.canonicalizeRange(expectedShift.startTime, expectedShift.endTime)
            ?: (expectedShift.startTime to expectedShift.endTime)
        if (actualRange != expectedRange) {
            return PreConfirmCheckResult.Mismatch(
                "Khung giờ hiển thị (${actualRange.first}–${actualRange.second}) lệch ca đã chọn (${expectedRange.first}–${expectedRange.second})"
            )
        }
        val resolvedDate = resolveConcreteDate(
            detailText = detailScreenText,
            selectedDateLabels = selectedDateLabels,
            fallbackDateIso = null,
            activeTargetDate = null,
            today = today
        ) ?: return PreConfirmCheckResult.Mismatch("Không xác minh được ngày của ca trước khi xác nhận")

        if (!settings.matchesShiftForDate(resolvedDate, actualRange.first, actualRange.second)) {
            return PreConfirmCheckResult.Mismatch(
                "Khung giờ ${actualRange.first}–${actualRange.second} không nằm trong khung giờ đã chọn"
            )
        }
        if (!settings.matchesDayOfWeek(resolvedDate.dayOfWeek.value)) {
            return PreConfirmCheckResult.Mismatch(
                "Ngày ${TargetDayHelper.shortWeekdayLabel(resolvedDate)} • ${TargetDayHelper.formatDayMonth(resolvedDate)} không nằm trong các ngày đã chọn"
            )
        }
        if (activeTargetDate != null && resolvedDate != activeTargetDate) {
            return PreConfirmCheckResult.Mismatch(
                "Ngày hiển thị ($resolvedDate) lệch ngày đang canh ($activeTargetDate)"
            )
        }
        val expectedDate = runCatching { LocalDate.parse(expectedShift.date) }.getOrNull()
        if (expectedDate != null && expectedDate != resolvedDate) {
            return PreConfirmCheckResult.Mismatch("Ngày hiển thị lệch ngày ca đã bấm")
        }
        val detailZone = actualZone(detailLabels, knownZoneLabels)
        val hasZoneEvidence = detailLabels.any { label ->
            Regex("(?iu)^\\s*(?:khu vực(?: giờ vàng| làm việc)?|zone|area)\\s*[:：]").containsMatchIn(label) ||
                knownZoneLabels.any { NavigationLabelPolicy.exact(label, it) }
        }
        if (detailZone == null && hasZoneEvidence) {
            return PreConfirmCheckResult.Mismatch("Khu vực hiển thị mâu thuẫn; không dùng khu vực từ thẻ để ghi đè")
        }
        val actualZone = detailZone ?: observedCardZone
        if (!expectedZoneLabel.isNullOrBlank() && !NavigationLabelPolicy.exact(actualZone, expectedZoneLabel)) {
            return PreConfirmCheckResult.Mismatch("Khu vực thực tế ${actualZone ?: "chưa xác minh"} lệch khu vực ca đã chọn $expectedZoneLabel")
        }
        if (settings.selectedZoneIds.isNotEmpty() && expectedZoneLabel.isNullOrBlank()) {
            return PreConfirmCheckResult.Mismatch("Chưa xác minh được khu vực ca đã chọn")
        }
        return PreConfirmCheckResult.Allowed(resolvedDate, actualRange.first, actualRange.second)
    }

    fun isConfirmedWithinSelection(
        settings: AppSettings,
        date: LocalDate,
        startTime: String,
        endTime: String,
        actualZone: String? = null,
        expectedZoneLabel: String? = null
    ): Boolean = settings.matchesShiftForDate(date, startTime, endTime) &&
        (if (expectedZoneLabel.isNullOrBlank()) settings.selectedZoneIds.isEmpty()
        else NavigationLabelPolicy.exact(actualZone, expectedZoneLabel))

    /** A missing fact surfaces an alert but never creates an automatic cancellation target. */
    fun confirmedAlert(
        settings: AppSettings,
        actual: BookingIdentityEvidence,
        expectedShift: ShiftInfo,
        expectedZoneLabel: String?,
        recordId: String? = null
    ): WrongShiftAlert? {
        val range = actual.range
        val date = actual.date
        val expectedDate = runCatching { LocalDate.parse(expectedShift.date) }.getOrNull()
        val reason = when {
            !actual.isComplete -> "Chưa đủ bằng chứng ngày/giờ/khu vực thực tế; cần kiểm tra ca đã đăng ký"
            !expectedZoneLabel.isNullOrBlank() && !NavigationLabelPolicy.exact(actual.actualZone, expectedZoneLabel) -> "Sai khu vực thực tế"
            date != expectedDate && expectedDate != null -> "Sai ngày thực tế"
            range != SlotRangePolicy.canonicalizeRange(expectedShift.startTime, expectedShift.endTime) -> "Sai khung giờ thực tế"
            !isConfirmedWithinSelection(settings, date!!, range!!.first, range.second, actual.actualZone, expectedZoneLabel) -> "Ca thực tế nằm ngoài lịch đã chọn"
            else -> return null
        }
        return WrongShiftAlert(
            dateIso = date?.toString().orEmpty(),
            dayOfWeekIso = date?.dayOfWeek?.value ?: 0,
            startTime = range?.first.orEmpty(),
            endTime = range?.second.orEmpty(),
            displayLine = if (date != null && range != null) TargetDayHelper.formatCompactBookingLine(date, range.first, range.second)
                else "${date ?: "Ngày chưa rõ"} • ${range?.let { "${it.first}–${it.second}" } ?: "Giờ chưa rõ"}",
            recordId = recordId,
            reason = reason,
            actualZone = actual.actualZone
        )
    }

    fun toAlert(
        date: LocalDate,
        startTime: String,
        endTime: String,
        recordId: String? = null,
        actualZone: String? = null,
        reason: String = "Ca nằm ngoài lịch đã chọn"
    ): WrongShiftAlert {
        val canonical = SlotRangePolicy.canonicalizeRange(startTime, endTime) ?: (startTime to endTime)
        return WrongShiftAlert(
            dateIso = date.toString(),
            dayOfWeekIso = date.dayOfWeek.value,
            startTime = canonical.first,
            endTime = canonical.second,
            displayLine = TargetDayHelper.formatCompactBookingLine(date, canonical.first, canonical.second),
            recordId = recordId,
            actualZone = actualZone,
            reason = reason
        )
    }

    fun resolveConcreteDate(
        detailText: String,
        selectedDateLabels: List<String>,
        fallbackDateIso: String?,
        activeTargetDate: LocalDate?,
        today: LocalDate = LocalDate.now()
    ): LocalDate? {
        val explicitInDetail = ShiftDateParser.parse(detailText, today)
        if (explicitInDetail == null && ShiftDateParser.hasCalendarLabel(detailText)) return null
        if (explicitInDetail != null) return explicitInDetail

        val selectedDates = selectedDateLabels.mapNotNull { label ->
            ShiftDateParser.parseSelectedDate(label, today)
                ?: TargetDayHelper.parseTabDate(label, today)
        }.distinct()
        if (selectedDates.size > 1) return null
        if (selectedDates.size == 1) return selectedDates.single()

        if (activeTargetDate != null) return activeTargetDate
        return fallbackDateIso?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
    }
}

/**
 * Tracks stolen/taken cards currently still visible on the schedule screen.
 * The instant a card leaves the snapshot, its cooldown clears so if another driver
 * drops the same slot again, it can be snapped up immediately.
 */
class StolenShiftTracker {
    private val staleIds = linkedSetOf<String>()

    @Synchronized
    fun markStolen(identifier: String) {
        if (identifier.isNotBlank()) staleIds += identifier
    }

    @Synchronized
    fun isStolenOnScreen(identifier: String): Boolean = identifier in staleIds

    @Synchronized
    fun retainVisible(visibleIdentifiers: Set<String>) {
        staleIds.retainAll(visibleIdentifiers)
    }

    @Synchronized
    fun clear() = staleIds.clear()
}
