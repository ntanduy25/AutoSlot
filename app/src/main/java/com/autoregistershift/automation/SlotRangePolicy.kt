package com.autoregistershift.automation

import com.autoregistershift.util.TimeRegex

/**
 * Extracts and canonicalizes a single shift time range.
 * Multiple distinct ranges identify a container, not a single shift card.
 *
 * Boundary semantics:
 * - Single-digit hours are zero-padded ("6:00-8:00" -> "06:00" to "08:00").
 * - Midnight end-of-day is canonicalized to "24:00" whenever start > "00:00"
 *   ("22:00-00:00" and "22:00–24:00" both become "22:00" to "24:00").
 * - Midnight start remains "00:00" ("00:00-02:00" -> "00:00" to "02:00").
 * - Zero-length or inverted ranges return null.
 */
internal object SlotRangePolicy {
    fun canonicalizeRange(startTime: String, endTime: String): Pair<String, String>? =
        TimeRegex.normalizeRange(startTime, endTime)

    fun canonicalKey(startTime: String, endTime: String): String? =
        TimeRegex.formatRangeId(startTime, endTime)

    fun normalizeShiftId(rawId: String): String? =
        TimeRegex.parseRange(rawId)?.let { (start, end) -> "$start-$end" }

    fun singleRange(text: String): Pair<String, String>? {
        val tokens = TimeRegex.findAll(text)
        if (tokens.size < 2) return null
        if (tokens.size % 2 == 0) {
            val paired = tokens.chunked(2).map { (start, end) ->
                TimeRegex.normalizeRange(start, end) ?: return null
            }.distinct()
            return paired.singleOrNull()
        }
        val explicitRanges = TimeRegex.findAllRanges(text).distinct()
        if (explicitRanges.size > 1) return null
        val distinctTokens = tokens.distinct()
        return if (distinctTokens.size == 2) {
            TimeRegex.normalizeRange(distinctTokens[0], distinctTokens[1])
        } else {
            null
        }
    }

    /** Independent text nodes repeating a time may describe separate same-time cards. */
    fun fallbackRange(fragments: List<String>): Pair<String, String>? {
        val tokens = mutableListOf<String>()
        for (fragment in fragments) {
            val found = TimeRegex.findAll(fragment)
            if (found.isEmpty()) continue
            val collapsed = singleRange(fragment)
            if (collapsed != null) {
                tokens += collapsed.first
                tokens += collapsed.second
            } else {
                val distinct = found.distinct()
                if (distinct.size != 1) return null
                tokens += distinct.single()
            }
        }
        return if (tokens.size == 2) TimeRegex.normalizeRange(tokens[0], tokens[1]) else null
    }
}
