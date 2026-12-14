package com.autoregistershift.util

import java.util.Locale

/** Keeps stable card text while removing only identifiable capacity counters. */
object ShiftTextNormalizer {
    private val volatileCount = Regex(
        """(?iu)(?<![\p{L}\p{N}])(?:còn|con)\s+\d+(?:\s*/\s*\d+)?(?:\s*(?:chỗ|cho|slots?|suất|suat|người|nguoi))?(?![\p{L}\p{N}])|(?<![\p{L}\p{N}])\d+(?:\s*/\s*\d+)?\s*(?:chỗ|cho|slots?|suất|suat|người|nguoi)(?![\p{L}\p{N}])"""
    )
    private val rangeDashes = Regex(TimeRegex.RANGE_DASH_CLASS)
    private val whitespace = Regex("""\s+""")

    /** Replaces Unicode range dashes (figure dash, en-dash, em-dash, minus, tilde) with ASCII '-'. */
    fun normalizeDashes(text: String): String = rangeDashes.replace(text, "-")

    fun areaKey(content: String, times: List<String> = emptyList()): String {
        val rawTargets = times.map(String::trim).filter(String::isNotBlank)
        val normalizedTargets = rawTargets.mapNotNullTo(mutableSetOf()) { TimeRegex.normalizeTime(it) }
        if (rawTargets.size == 2) {
            TimeRegex.normalizeRange(rawTargets[0], rawTargets[1])?.let { (start, end) ->
                normalizedTargets += start
                normalizedTargets += end
            }
        }
        var text = content
        if (normalizedTargets.isNotEmpty()) {
            // Strip matching formatted time ranges first so dash style (- vs – vs —),
            // single-digit hours, and 24:00 vs 00:00 midnight-end notation keep one identity.
            text = TimeRegex.rangePattern.replace(text) { match ->
                val rawStart = match.groupValues[1]
                val rawEnd = match.groupValues[2]
                val startNorm = TimeRegex.normalizeTime(rawStart)
                val endNorm = TimeRegex.normalizeTime(rawEnd)
                val canonical = TimeRegex.normalizeRange(rawStart, rawEnd)
                val matchesDirect = startNorm in normalizedTargets && endNorm in normalizedTargets
                val matchesCanonical = canonical != null &&
                    canonical.first in normalizedTargets &&
                    canonical.second in normalizedTargets
                if (matchesDirect || matchesCanonical) " " else match.value
            }
            text = TimeRegex.pattern.replace(text) { match ->
                val tokenNorm = TimeRegex.normalizeTime(match.groupValues[1])
                if (tokenNorm in normalizedTargets || (tokenNorm == "00:00" && "24:00" in normalizedTargets)) {
                    " "
                } else {
                    match.value
                }
            }
        }
        rawTargets.forEach { time -> text = text.replace(time, " ") }
        text = volatileCount.replace(text, " ")
        // Bare fractions may be calendar dates or addresses. Preserve them, as
        // well as full area names, to avoid merging distinct shifts.
        return whitespace.replace(text, " ").trim().lowercase(Locale.ROOT)
    }
}
