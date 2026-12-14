package com.autoregistershift.util

import java.time.DateTimeException
import java.time.LocalDate

/** Reads only explicit calendar labels, never a bare fraction/capacity counter. */
object ShiftDateParser {
    private val isoDate = Regex("""(?<!\d)(\d{4})-(\d{1,2})-(\d{1,2})(?!\d)""")
    private val fullDate = Regex("""(?<![\d/])(\d{1,2})/(\d{1,2})/(\d{4})(?![\d/])""")
    private val labeledDate = Regex("""(?iu)\bngày\s+(\d{1,2})/(\d{1,2})(?![\d/])""")
    private val today = Regex("""(?iu)\bhôm\s+nay\b""")
    private val tomorrow = Regex("""(?iu)\bngày\s+mai\b""")

    private val vietnameseDate = Regex("""(?iu)(?<![\p{L}\d])(\d{1,2})\s+tháng\s+(\d{1,2})(?:\s+năm\s+(\d{4}))?(?!\d)""")

    private val selectedShortDate = Regex("""\s*(\d{1,2})/(\d{1,2})\s*""")

    fun hasCalendarLabel(text: String): Boolean = isoDate.containsMatchIn(text) ||
        fullDate.containsMatchIn(text) || labeledDate.containsMatchIn(text) || vietnameseDate.containsMatchIn(text) ||
        today.containsMatchIn(text) || tomorrow.containsMatchIn(text)

    fun hasSelectedCalendarLabel(text: String): Boolean =
        hasCalendarLabel(text) || selectedShortDate.matches(text)

    /** Only selected calendar labels may use a bare day/month value. */
    fun parseSelectedDate(text: String, referenceDate: LocalDate = LocalDate.now()): LocalDate? {
        parse(text, referenceDate)?.let { return it }
        val match = selectedShortDate.matchEntire(text) ?: return null
        return try {
            LocalDate.of(referenceDate.year, match.groupValues[2].toInt(), match.groupValues[1].toInt())
        } catch (_: DateTimeException) {
            null
        }
    }
    fun parse(text: String, referenceDate: LocalDate = LocalDate.now()): LocalDate? {
        val dates = mutableSetOf<LocalDate>()
        var invalid = false
        fun add(year: Int, month: Int, day: Int) {
            try {
                dates += LocalDate.of(year, month, day)
            } catch (_: DateTimeException) {
                invalid = true
            }
        }
        isoDate.findAll(text).forEach { add(it.groupValues[1].toInt(), it.groupValues[2].toInt(), it.groupValues[3].toInt()) }
        fullDate.findAll(text).forEach { add(it.groupValues[3].toInt(), it.groupValues[2].toInt(), it.groupValues[1].toInt()) }
        labeledDate.findAll(text).forEach { add(referenceDate.year, it.groupValues[2].toInt(), it.groupValues[1].toInt()) }
        vietnameseDate.findAll(text).forEach {
            add(it.groupValues[3].toIntOrNull() ?: referenceDate.year, it.groupValues[2].toInt(), it.groupValues[1].toInt())
        }
        if (today.containsMatchIn(text)) dates += referenceDate
        if (tomorrow.containsMatchIn(text)) dates += referenceDate.plusDays(1)
        return if (invalid) null else dates.singleOrNull()
    }
}
