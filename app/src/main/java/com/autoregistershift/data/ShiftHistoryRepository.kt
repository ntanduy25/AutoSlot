package com.autoregistershift.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringSetPreferencesKey
import com.autoregistershift.automation.DuplicateGuard
import com.autoregistershift.model.ShiftAttemptStatus
import com.autoregistershift.model.ShiftHistoryEntry
import kotlinx.coroutines.flow.first

class ShiftHistoryRepository internal constructor(private val dataStore: DataStore<Preferences>) {
    constructor(context: Context) : this(context.appDataStore)

    private val key = stringSetPreferencesKey("shift_history")
    suspend fun record(identifier: String, status: ShiftAttemptStatus, nowMs: Long = System.currentTimeMillis()) {
        // Read and merge inside the same transaction: concurrent sessions must not
        // overwrite each other's history or expose an update before it is persisted.
        dataStore.edit { preferences ->
            val current = preferences[key].orEmpty().mapNotNull(::decode)
            val updated = (current.filterNot { it.identifier == identifier } +
                ShiftHistoryEntry(identifier, status, nowMs))
                .sortedByDescending { it.timestampMs }
                .take(200)
            preferences[key] = updated.map(::encode).toSet()
        }
    }

    suspend fun shouldSkip(identifier: String, cooldownMs: Long, nowMs: Long = System.currentTimeMillis()): Boolean {
        val entries = ensureLoaded()
        return DuplicateGuard.shouldSkip(entries, identifier, cooldownMs, nowMs)
    }

    suspend fun clear() {
        dataStore.edit { it.remove(key) }
    }

    // DataStore already caches its current immutable state. A separate repository
    // cache can go stale when another instance records or clears a shift.
    private suspend fun ensureLoaded(): List<ShiftHistoryEntry> =
        dataStore.data.first()[key].orEmpty().mapNotNull(::decode)

    private fun encode(value: ShiftHistoryEntry) =
        "${value.timestampMs}\t${value.status.name}\t${value.identifier.replace("\t", " ")}"

    private fun decode(raw: String): ShiftHistoryEntry? {
        val parts = raw.split('\t', limit = 3)
        if (parts.size != 3) return null
        return ShiftHistoryEntry(
            identifier = parts[2],
            status = runCatching { ShiftAttemptStatus.valueOf(parts[1]) }.getOrNull() ?: return null,
            timestampMs = parts[0].toLongOrNull() ?: return null
        )
    }
}
