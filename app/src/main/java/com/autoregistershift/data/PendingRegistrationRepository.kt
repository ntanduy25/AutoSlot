package com.autoregistershift.data

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringSetPreferencesKey
import com.autoregistershift.model.ShiftInfo
import java.time.LocalDate
import kotlinx.coroutines.flow.first

/** Unconfirmed submissions are never silently retried after timeout/process recreation. */
class PendingRegistrationRepository(context: Context) {
    private val store = context.appDataStore
    private val key = stringSetPreferencesKey("pending_registration_identities")
    private fun identity(source: String, shift: ShiftInfo) = "$source\t${shift.identifier}"
    suspend fun identities(source: String): Set<String> = store.data.first()[key].orEmpty()
        .filter { it.startsWith("$source\t") }.map { it.substringAfter('\t') }.toSet()
    suspend fun mark(source: String, shift: ShiftInfo) {
        store.edit { it[key] = it[key].orEmpty() + identity(source, shift) }
    }
    suspend fun resolve(source: String, shift: ShiftInfo) {
        store.edit { it[key] = it[key].orEmpty() - identity(source, shift) }
    }
    suspend fun prune(today: LocalDate = LocalDate.now()) {
        store.edit { prefs -> prefs[key] = prefs[key].orEmpty().filter { entry ->
            val date = entry.substringAfter('\t').substringBefore('|')
            runCatching { LocalDate.parse(date) >= today }.getOrDefault(false)
        }.toSet() }
    }
    suspend fun clear() { store.edit { it.remove(key) } }
}
