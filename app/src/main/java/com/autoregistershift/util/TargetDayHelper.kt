package com.autoregistershift.util

import java.time.DateTimeException
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

data class UpcomingDay(
    val date: LocalDate,
    val dayOfWeekIso: Int,
    val shortLabel: String,
    val dayMonthLabel: String
)

object TargetDayHelper {
    private val dayMonthFormatter: DateTimeFormatter = DateTimeFormatter.ofPattern("dd/MM", Locale.ROOT)
    private val explicitDayMonthRegex = Regex("""(?<![\d/])(\d{1,2})/(\d{1,2})(?![\d/])""")
    private val weekdayViRegex = Regex("""(?iu)(?<![\p{L}\d])(?:thứ|thu|th)\s*([2-7])(?![\p{L}\d])|(?<![\p{L}\d])t\s*([2-7])(?![\p{L}\d])""")
    private val sundayRegex = Regex("""(?iu)(?<![\p{L}\d])(?:cn|chủ\s*nhật|chu\s*nhat|sun(?:day)?)(?![\p{L}\d])""")
    private val englishWeekdayTokens = listOf(
        1 to Regex("""(?iu)(?<![\p{L}\d])mon(?:day)?(?![\p{L}\d])"""),
        2 to Regex("""(?iu)(?<![\p{L}\d])tue(?:sday)?(?![\p{L}\d])"""),
        3 to Regex("""(?iu)(?<![\p{L}\d])wed(?:nesday)?(?![\p{L}\d])"""),
        4 to Regex("""(?iu)(?<![\p{L}\d])thu(?:rsday)?(?![\p{L}\d])(?!\s*[2-7](?![\p{L}\d]))"""),
        5 to Regex("""(?iu)(?<![\p{L}\d])fri(?:day)?(?![\p{L}\d])"""),
        6 to Regex("""(?iu)(?<![\p{L}\d])sat(?:urday)?(?![\p{L}\d])""")
    )
    private val todayRegex = Regex("""(?iu)(?<![\p{L}\d])(?:hôm\s*nay|hom\s*nay|today)(?![\p{L}\d])""")
    private val tomorrowRegex = Regex("""(?iu)(?<![\p{L}\d])(?:ngày\s*mai|ngay\s*mai|tomorrow)(?![\p{L}\d])""")

    fun shortWeekdayLabel(dayOfWeekIso: Int): String = when (dayOfWeekIso) {
        1 -> "T2"
        2 -> "T3"
        3 -> "T4"
        4 -> "T5"
        5 -> "T6"
        6 -> "T7"
        7 -> "CN"
        else -> ""
    }

    fun shortWeekdayLabel(date: LocalDate): String = shortWeekdayLabel(date.dayOfWeek.value)

    fun formatDayMonth(date: LocalDate): String = date.format(dayMonthFormatter)

    fun upcomingWeekdays(today: LocalDate = LocalDate.now()): List<UpcomingDay> =
        (0L..6L).map { offset ->
            val date = today.plusDays(offset)
            val iso = date.dayOfWeek.value
            UpcomingDay(
                date = date,
                dayOfWeekIso = iso,
                shortLabel = shortWeekdayLabel(iso),
                dayMonthLabel = formatDayMonth(date)
            )
        }

    /** Returns selected upcoming days in chronological order starting from [today]; empty if [selectedDaysOfWeek] is empty. */
    fun upcomingSelectedDays(
        selectedDaysOfWeek: Set<Int>,
        today: LocalDate = LocalDate.now()
    ): List<UpcomingDay> {
        if (selectedDaysOfWeek.isEmpty()) return emptyList()
        return upcomingWeekdays(today).filter { it.dayOfWeekIso in selectedDaysOfWeek }
    }

    /** Strictly formats weekday, dd/MM date, and HH:mm–HH:mm range (no zone/status/error text). */
    fun formatCompactBookingLine(
        dateIso: String,
        dayOfWeekIso: Int,
        startTime: String,
        endTime: String
    ): String {
        val parsedDate = runCatching { LocalDate.parse(dateIso.trim()) }.getOrNull()
        val resolvedIso = if (dayOfWeekIso in 1..7) dayOfWeekIso else parsedDate?.dayOfWeek?.value ?: 0
        val weekday = shortWeekdayLabel(resolvedIso).ifBlank { dateIso }
        val dayMonth = parsedDate?.let(::formatDayMonth) ?: dateIso
        val (normStart, normEnd) = TimeRegex.normalizeRange(startTime, endTime)
            ?: (startTime.trim() to endTime.trim())
        return "$weekday • $dayMonth • $normStart\u2013$normEnd"
    }

    fun formatCompactBookingLine(
        date: LocalDate,
        startTime: String,
        endTime: String
    ): String = formatCompactBookingLine(
        dateIso = date.toString(),
        dayOfWeekIso = date.dayOfWeek.value,
        startTime = startTime,
        endTime = endTime
    )

    fun parseDayOfWeekIso(raw: String): Int? {
        val text = raw.trim()
        if (text.isEmpty()) return null
        val matchedIsos = mutableSetOf<Int>()
        weekdayViRegex.findAll(text).forEach { match ->
            val digit = match.groupValues[1].ifEmpty { match.groupValues[2] }.toIntOrNull()
            if (digit in 2..7) matchedIsos += (digit!! - 1)
        }
        if (sundayRegex.containsMatchIn(text)) matchedIsos += 7
        for ((iso, regex) in englishWeekdayTokens) {
            if (regex.containsMatchIn(text)) matchedIsos += iso
        }
        return matchedIsos.singleOrNull()
    }

    /** Parses a weekday/date tab label (e.g. "T2", "Thứ 2", "14/12", "T2 • 14/12", "Hôm nay", "Ngày mai") relative to [today]. */
    fun parseTabDate(raw: String, today: LocalDate = LocalDate.now()): LocalDate? {
        val text = raw.trim()
        if (text.isEmpty()) return null

        val explicitDates = resolveExplicitTabDates(text, today) ?: return null
        if (explicitDates.size > 1) return null
        val explicitDate = explicitDates.singleOrNull()

        val relativeDates = mutableSetOf<LocalDate>()
        if (todayRegex.containsMatchIn(text)) relativeDates += today
        if (tomorrowRegex.containsMatchIn(text)) relativeDates += today.plusDays(1)
        if (relativeDates.size > 1) return null
        val relativeDate = relativeDates.singleOrNull()

        val iso = parseDayOfWeekIso(text)

        if (explicitDate != null && relativeDate != null && explicitDate != relativeDate) return null
        val concreteDate = explicitDate ?: relativeDate
        if (concreteDate != null) {
            if (iso != null && concreteDate.dayOfWeek.value != iso) return null
            return concreteDate
        }
        if (iso != null) {
            return upcomingWeekdays(today).firstOrNull { it.dayOfWeekIso == iso }?.date
        }
        return null
    }

    fun matchesTabText(tabText: String, targetDate: LocalDate, today: LocalDate = LocalDate.now()): Boolean =
        parseTabDate(tabText, today) == targetDate

    private fun resolveExplicitTabDates(text: String, today: LocalDate): Set<LocalDate>? {
        val parsed = mutableSetOf<LocalDate>()
        val calendarDate = ShiftDateParser.parse(text, today)
        if (calendarDate == null && ShiftDateParser.hasCalendarLabel(text)) return null
        if (calendarDate != null) parsed += calendarDate

        val matches = explicitDayMonthRegex.findAll(text).toList()
        for (match in matches) {
            val day = match.groupValues[1].toIntOrNull() ?: return null
            val month = match.groupValues[2].toIntOrNull() ?: return null
            val resolved = resolveClosestYearDate(day, month, today) ?: return null
            parsed += resolved
        }
        return parsed
    }

    private fun resolveClosestYearDate(day: Int, month: Int, today: LocalDate): LocalDate? {
        val candidates = listOf(today.year - 1, today.year, today.year + 1).mapNotNull { year ->
            try {
                LocalDate.of(year, month, day)
            } catch (_: DateTimeException) {
                null
            }
        }
        if (candidates.isEmpty()) return null
        val upcomingMatch = candidates.firstOrNull { !it.isBefore(today.minusDays(1)) && !it.isAfter(today.plusDays(14)) }
        if (upcomingMatch != null) return upcomingMatch
        return try {
            LocalDate.of(today.year, month, day)
        } catch (_: DateTimeException) {
            candidates.first()
        }
    }
}
