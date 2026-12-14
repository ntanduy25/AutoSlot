package com.autoregistershift.model

import com.autoregistershift.util.TimeRegex

/**
 * Nine canonical two-hour shift slots covering 06:00 to 24:00 (1440 min).
 * Stable [id] strings ("HH:mm-HH:mm") are persisted; labels may change independently.
 */
enum class TargetShift(
    val id: String,
    val startTime: String,
    val endTime: String,
    val label: String,
    val shortLabel: String,
    val startMinutes: Int,
    val endMinutes: Int
) {
    SLOT_06_08("06:00-08:00", "06:00", "08:00", "06:00 – 08:00", "06–08", 6 * 60, 8 * 60),
    SLOT_08_10("08:00-10:00", "08:00", "10:00", "08:00 – 10:00", "08–10", 8 * 60, 10 * 60),
    SLOT_10_12("10:00-12:00", "10:00", "12:00", "10:00 – 12:00", "10–12", 10 * 60, 12 * 60),
    SLOT_12_14("12:00-14:00", "12:00", "14:00", "12:00 – 14:00", "12–14", 12 * 60, 14 * 60),
    SLOT_14_16("14:00-16:00", "14:00", "16:00", "14:00 – 16:00", "14–16", 14 * 60, 16 * 60),
    SLOT_16_18("16:00-18:00", "16:00", "18:00", "16:00 – 18:00", "16–18", 16 * 60, 18 * 60),
    SLOT_18_20("18:00-20:00", "18:00", "20:00", "18:00 – 20:00", "18–20", 18 * 60, 20 * 60),
    SLOT_20_22("20:00-22:00", "20:00", "22:00", "20:00 – 22:00", "20–22", 20 * 60, 22 * 60),
    SLOT_22_24("22:00-24:00", "22:00", "24:00", "22:00 – 24:00", "22–24", 22 * 60, 24 * 60);

    fun matchesRange(startTime: String, endTime: String): Boolean {
        val (start, end) = TimeRegex.normalizeRange(startTime, endTime) ?: return false
        return this.startTime == start && this.endTime == end
    }

    companion object {
        val allIds: Set<String> = entries.mapTo(LinkedHashSet()) { it.id }

        /**
         * Explicit migration mapping from the four legacy v1.3.x shift IDs to the exact
         * two-hour slots whose half-open interval [start, end) intersects the legacy window.
         * Late-night 22:00-24:00 did not intersect any legacy window and is never auto-added on upgrade.
         */
        val legacyMigrationMap: Map<String, Set<String>> = mapOf(
            "07:00-10:00" to linkedSetOf(SLOT_06_08.id, SLOT_08_10.id),
            "10:00-14:00" to linkedSetOf(SLOT_10_12.id, SLOT_12_14.id),
            "14:00-17:00" to linkedSetOf(SLOT_14_16.id, SLOT_16_18.id),
            "17:00-21:00" to linkedSetOf(SLOT_16_18.id, SLOT_18_20.id, SLOT_20_22.id)
        )

        fun isValidCanonicalId(id: String): Boolean = id in allIds

        /**
         * Resolves a canonical or formatted two-hour slot ID (accepting ASCII hyphen, en-dash,
         * em-dash, single-digit hours like "6:00-8:00", and midnight end "22:00-00:00").
         */
        fun fromId(id: String): TargetShift? {
            val (start, end) = TimeRegex.parseRange(id) ?: return null
            return entries.firstOrNull { it.startTime == start && it.endTime == end }
        }

        fun fromRange(startTime: String, endTime: String): TargetShift? {
            val (start, end) = TimeRegex.normalizeRange(startTime, endTime) ?: return null
            return entries.firstOrNull { it.startTime == start && it.endTime == end }
        }

        fun fromMinutes(startMinutes: Int, endMinutes: Int): TargetShift? =
            entries.firstOrNull { it.startMinutes == startMinutes && it.endMinutes == endMinutes }

        /** Maps a single persisted legacy shift ID (allowing dash/padding variants) to overlapping 2h IDs. */
        fun migrateLegacyId(rawId: String): Set<String> {
            val canonical = TimeRegex.parseRange(rawId)?.let { (start, end) -> "$start-$end" } ?: return emptySet()
            return legacyMigrationMap[canonical].orEmpty()
        }

        /**
         * Canonicalizes valid two-hour slot IDs into chronological [entries] order and drops unknown entries.
         * When [migrateLegacy] is true (schema < 14 reads), known legacy IDs expand via [legacyMigrationMap].
         * Explicit empty collections remain empty; unknown strings never expand scope.
         */
        fun normalizeSelectedIds(rawIds: Collection<String>, migrateLegacy: Boolean = false): Set<String> {
            val matched = mutableSetOf<String>()
            for (raw in rawIds) {
                val direct = fromId(raw)
                if (direct != null) {
                    matched += direct.id
                } else if (migrateLegacy) {
                    matched += migrateLegacyId(raw)
                }
            }
            return entries.map { it.id }.filterTo(LinkedHashSet()) { it in matched }
        }
    }
}

/** Default live Grab Driver application package. */
const val DEFAULT_TARGET_PACKAGE = "com.grabtaxi.driver2"

/** Keep simulated catalog entries separate from every live target application. */
const val SIMULATOR_PACKAGE = "com.autoregistershift.simulator"
