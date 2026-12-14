package com.autoregistershift.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.autoregistershift.model.BookingSuccessRecord
import com.autoregistershift.automation.agents.NavigationLabelPolicy
import com.autoregistershift.util.TimeRegex
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.time.LocalDate
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

val Context.bookingSuccessDataStore by preferencesDataStore(name = "booking_success_log")

/**
 * Stores only confirmed successful shift bookings using process-wide DataStore synchronization.
 * Records whose [BookingSuccessRecord.shiftDateIso] is strictly before today are pruned on every
 * observe, read, and write.
 */
class BookingSuccessLogRepository internal constructor(
    private val dataStore: DataStore<Preferences>,
    private val nowDate: () -> LocalDate = LocalDate::now
) {
    constructor(context: Context) : this(context.bookingSuccessDataStore, LocalDate::now)

    private val key = stringPreferencesKey("booking_success_records")

    fun observeRecords(): Flow<List<BookingSuccessRecord>> = dataStore.data
        .map { preferences ->
            val todayIso = nowDate().toString()
            decodeAll(preferences[key].orEmpty())
                .filter { it.shiftDateIso >= todayIso }
                .sortedWith(recordComparator)
        }
        .distinctUntilChanged()

    suspend fun getRecords(): List<BookingSuccessRecord> = observeRecords().first()

    suspend fun getBookedRangeIdsForDate(date: LocalDate, targetPackage: String? = null, zoneNames: Set<String>? = null): Set<String> {
        val todayIso = nowDate().toString()
        val targetIso = date.toString()
        if (targetIso < todayIso) return emptySet()
        return getRecords()
            .filter { it.shiftDateIso == targetIso &&
                (targetPackage == null || it.targetPackage == targetPackage) &&
                (zoneNames == null || zoneNames.any { zone -> NavigationLabelPolicy.exact(it.zoneName, zone) }) }
            .mapTo(LinkedHashSet()) { it.canonicalRangeId }
    }

    suspend fun pruneExpired(today: LocalDate = nowDate()) {
        val todayIso = today.toString()
        dataStore.edit { preferences ->
            val current = decodeAll(preferences[key].orEmpty())
            val active = current.filter { it.shiftDateIso >= todayIso }.sortedWith(recordComparator)
            if (active.size != current.size || active != current) {
                preferences[key] = encodeAll(active)
            }
        }
    }

    suspend fun recordSuccess(
        date: LocalDate,
        startTime: String,
        endTime: String,
        zoneName: String = "",
        bookedAtEpochMs: Long = System.currentTimeMillis(),
        targetPackage: String = ""
    ): BookingSuccessRecord? {
        val (normStart, normEnd) = TimeRegex.normalizeRange(startTime, endTime) ?: return null
        val todayIso = nowDate().toString()
        val dateIso = date.toString()
        val canonicalRange = "$normStart-$normEnd"
        val stableId = BookingSuccessRecord.stableId(dateIso, canonicalRange, zoneName, targetPackage)
        val newRecord = BookingSuccessRecord(
            id = stableId,
            shiftDateIso = dateIso,
            dayOfWeekIso = date.dayOfWeek.value,
            startTime = normStart,
            endTime = normEnd,
            zoneName = zoneName.trim(),
            bookedAtEpochMs = bookedAtEpochMs,
            targetPackage = targetPackage.trim()
        )
        var saved: BookingSuccessRecord? = null
        dataStore.edit { preferences ->
            val active = decodeAll(preferences[key].orEmpty())
                .filter { it.shiftDateIso >= todayIso }
            val updated = if (dateIso >= todayIso) {
                saved = newRecord
                (active.filterNot { it.id == stableId } + newRecord).sortedWith(recordComparator)
            } else {
                active.sortedWith(recordComparator)
            }
            preferences[key] = encodeAll(updated)
        }
        return saved
    }

    suspend fun removeById(id: String) {
        val targetId = id.trim()
        if (targetId.isEmpty()) return
        val todayIso = nowDate().toString()
        dataStore.edit { preferences ->
            val active = decodeAll(preferences[key].orEmpty())
                .filter { it.shiftDateIso >= todayIso && it.id != targetId }
                .sortedWith(recordComparator)
            preferences[key] = encodeAll(active)
        }
    }

    suspend fun removeByDateAndRange(dateIso: String, rangeId: String, zoneName: String = "", targetPackage: String = "") {
        val cleanDate = dateIso.trim()
        val canonicalRange = TimeRegex.parseRange(rangeId)?.let { (s, e) -> "$s-$e" } ?: rangeId.trim()
        if (cleanDate.isEmpty() || canonicalRange.isEmpty()) return
        val targetId = BookingSuccessRecord.stableId(cleanDate, canonicalRange, zoneName, targetPackage)
        removeById(targetId)
    }

    suspend fun clearAll() {
        dataStore.edit { it.remove(key) }
    }

    private fun encodeAll(records: List<BookingSuccessRecord>): String =
        records.joinToString("\n") { record ->
            val safeZone = URLEncoder.encode(record.zoneName, StandardCharsets.UTF_8.name())
            listOf(
                record.id,
                record.shiftDateIso,
                record.dayOfWeekIso.toString(),
                record.startTime,
                record.endTime,
                safeZone,
                record.bookedAtEpochMs.toString(),
                record.targetPackage
            ).joinToString("\t")
        }

    private fun decodeAll(raw: String): List<BookingSuccessRecord> {
        if (raw.isBlank()) return emptyList()
        val byId = LinkedHashMap<String, BookingSuccessRecord>()
        raw.lineSequence().forEach { line ->
            val record = decodeLine(line) ?: return@forEach
            val existing = byId[record.id]
            if (existing == null || record.bookedAtEpochMs >= existing.bookedAtEpochMs) {
                byId[record.id] = record
            }
        }
        return byId.values.toList()
    }

    private fun decodeLine(line: String): BookingSuccessRecord? {
        if (line.isBlank()) return null
        val parts = line.split('\t', limit = 8)
        if (parts.size < 7) return null
        val parsedDate = runCatching { LocalDate.parse(parts[1].trim()) }.getOrNull() ?: return null
        val (normStart, normEnd) = TimeRegex.normalizeRange(parts[3], parts[4]) ?: return null
        val dateIso = parsedDate.toString()
        val rangeId = "$normStart-$normEnd"
        val dayIso = parts[2].toIntOrNull()?.takeIf { it in 1..7 } ?: parsedDate.dayOfWeek.value
        val zone = runCatching {
            URLDecoder.decode(parts[5], StandardCharsets.UTF_8.name())
        }.getOrDefault(parts[5])
        val bookedAt = parts[6].toLongOrNull() ?: 0L
        val targetPackage = parts.getOrNull(7)?.trim().orEmpty()
        return BookingSuccessRecord(
            id = BookingSuccessRecord.stableId(dateIso, rangeId, zone, targetPackage),
            shiftDateIso = dateIso,
            dayOfWeekIso = dayIso,
            startTime = normStart,
            endTime = normEnd,
            zoneName = zone,
            bookedAtEpochMs = bookedAt,
            targetPackage = targetPackage
        )
    }

    companion object {
        private val recordComparator = compareBy<BookingSuccessRecord>(
            { it.shiftDateIso },
            { it.startTime },
            { it.endTime },
            { it.id }
        )
    }
}
