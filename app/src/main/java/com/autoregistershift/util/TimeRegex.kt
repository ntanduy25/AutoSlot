package com.autoregistershift.util

import java.util.Locale

object TimeRegex {
    const val MINUTES_PER_DAY = 24 * 60

    /** Matches ASCII hyphen (-), figure dash (‒), en-dash (–), em-dash (—), minus (−), and tilde (~). */
    const val RANGE_DASH_CLASS = """[-\u2012\u2013\u2014\u2212~]"""

    /** Matches 24-hour times from 0:00 through 23:59 (1- or 2-digit hour) plus end-of-day 24:00. */
    val pattern = Regex("""(?<![\p{L}\d])(?<!\d:)((?:[01]?\d|2[0-3]):[0-5]\d|24:00)(?!\d)(?!:\d)""")

    /** Matches explicit dash-separated time ranges, allowing optional whitespace around the dash. */
    val rangePattern = Regex(
        """(?<![\p{L}\d])(?<!\d:)((?:[01]?\d|2[0-3]):[0-5]\d|24:00)\s*$RANGE_DASH_CLASS\s*((?:[01]?\d|2[0-3]):[0-5]\d|24:00)(?!\d)(?!:\d)"""
    )

    /** Returns canonical zero-padded HH:mm strings (e.g., "6:00" -> "06:00", "24:00" -> "24:00"). */
    fun findAll(text: String): List<String> =
        pattern.findAll(text).mapNotNull { normalizeTime(it.groupValues[1]) }.toList()

    /** Finds explicit dash-separated ranges normalized via [normalizeRange]. */
    fun findAllRanges(text: String): List<Pair<String, String>> =
        rangePattern.findAll(text).mapNotNull { match ->
            normalizeRange(match.groupValues[1], match.groupValues[2])
        }.toList()

    /** Parses "H:mm", "HH:mm", or "24:00" into minutes in 0..1440, or null if invalid. */
    fun toMinutes(raw: String, allowMidnightEnd: Boolean = false): Int? {
        val match = pattern.matchEntire(raw.trim()) ?: return null
        val parts = match.groupValues[1].split(':')
        val hour = parts[0].toIntOrNull() ?: return null
        val minute = parts[1].toIntOrNull() ?: return null
        if (hour == 24) return if (minute == 0) MINUTES_PER_DAY else null
        if (hour !in 0..23 || minute !in 0..59) return null
        val total = hour * 60 + minute
        return if (allowMidnightEnd && total == 0) MINUTES_PER_DAY else total
    }

    /** Formats minutes in 0..1440 to zero-padded "HH:mm" (1440 -> "24:00"). */
    fun formatMinutes(minutes: Int): String? {
        if (minutes !in 0..MINUTES_PER_DAY) return null
        if (minutes == MINUTES_PER_DAY) return "24:00"
        return "%02d:%02d".format(Locale.ROOT, minutes / 60, minutes % 60)
    }

    /** Normalizes a valid single time token to zero-padded "HH:mm" (preserving "24:00"). */
    fun normalizeTime(raw: String): String? = toMinutes(raw)?.let(::formatMinutes)

    /**
     * Normalizes a start/end time pair into canonical zero-padded HH:mm strings.
     * When start > 00:00 and end is 00:00 (or 0:00 / 24:00), end is canonicalized to "24:00" (1440 min).
     * Returns null if either token is invalid or startMinutes >= endMinutes.
     */
    fun normalizeRange(rawStart: String, rawEnd: String): Pair<String, String>? {
        val startMin = toMinutes(rawStart, allowMidnightEnd = false) ?: return null
        if (startMin >= MINUTES_PER_DAY) return null
        val endMin = toMinutes(rawEnd, allowMidnightEnd = startMin > 0) ?: return null
        if (endMin <= startMin) return null
        val start = formatMinutes(startMin) ?: return null
        val end = formatMinutes(endMin) ?: return null
        return start to end
    }

    /** Parses a standalone range string such as "6:00-8:00", "22:00–00:00", or "22:00—24:00". */
    fun parseRange(raw: String): Pair<String, String>? {
        val match = rangePattern.matchEntire(raw.trim()) ?: return null
        return normalizeRange(match.groupValues[1], match.groupValues[2])
    }

    /** Normalizes a start/end time pair to canonical "HH:mm-HH:mm" format, or null if invalid. */
    fun formatRangeId(rawStart: String, rawEnd: String): String? =
        normalizeRange(rawStart, rawEnd)?.let { (start, end) -> "$start-$end" }
}
