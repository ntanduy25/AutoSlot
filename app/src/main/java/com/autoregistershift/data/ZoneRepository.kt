package com.autoregistershift.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.autoregistershift.model.AppSettings
import com.autoregistershift.model.PeakHourZone
import com.autoregistershift.model.normalized
import java.text.Normalizer
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray

/**
 * SQLite catalog, shared across UI and navigator repository instances.
 * User preferences remain canonical in DataStore; booking_runs contains immutable audit snapshots.
 */
class ZoneRepository internal constructor(
    context: Context,
    databaseName: String,
    private val nowMs: () -> Long
) {
    constructor(context: Context) : this(context, DATABASE_NAME, System::currentTimeMillis)

    private val databasePath = context.getDatabasePath(databaseName).absolutePath
    private val shared = databases.getOrPut(databasePath) {
        SharedDatabase(ZoneDatabase(context.applicationContext, databaseName))
    }

    fun zones(packageName: String): Flow<List<PeakHourZone>> = shared.revision
        .map { getZones(packageName) }
        .distinctUntilChanged()

    suspend fun getZones(packageName: String): List<PeakHourZone> = withContext(Dispatchers.IO) {
        readZones(shared.helper.readableDatabase, packageName.trim())
    }

    /**
     * Call only after a complete, successful discovery. Failed/partial scans must not call this.
     * Empty results preserve the last known catalog because an empty page can mean a failed load.
     * Missing zones are retained as unavailable, preserving their IDs and user selections.
     */
    suspend fun replaceDiscovered(packageName: String, labels: List<String>): List<PeakHourZone> =
        withContext(Dispatchers.IO) {
            val targetPackage = packageName.trim()
            require(targetPackage.isNotEmpty()) { "A target package is required" }
            val discovered = labels.map { it.canonicalDisplayLabel() }
                .filter(String::isNotEmpty)
                .distinctBy(::normalizedZoneLabel)
            if (discovered.isEmpty()) return@withContext getZones(targetPackage)
            shared.mutex.withLock {
                val database = shared.helper.writableDatabase
                val timestamp = nowMs()
                database.beginTransaction()
                try {
                    database.update(
                        "zones",
                        ContentValues().apply { put("is_available", 0) },
                        "target_package = ?",
                        arrayOf(targetPackage)
                    )
                    discovered.forEach { label ->
                        val key = normalizedZoneLabel(label)
                        val values = ContentValues().apply {
                            put("id", stableZoneId(targetPackage, label))
                            put("target_package", targetPackage)
                            put("label", label)
                            put("normalized_label", key)
                            put("last_seen_at_ms", timestamp)
                            put("is_available", 1)
                        }
                        val changed = database.update(
                            "zones", values, "target_package = ? AND normalized_label = ?",
                            arrayOf(targetPackage, key)
                        )
                        if (changed == 0) database.insertOrThrow("zones", null, values)
                    }
                    database.setTransactionSuccessful()
                } finally {
                    database.endTransaction()
                }
                shared.revision.update { it + 1 }
                readZones(database, targetPackage)
            }
        }

    /** Capture exactly what a run used without creating a second editable config source. */
    suspend fun recordRunConfiguration(runId: String, settings: AppSettings): Unit =
        withContext(Dispatchers.IO) {
            require(runId.isNotBlank()) { "A run ID is required" }
            val config = settings.normalized()
            val effectivePackage = config.effectiveTargetPackage
            require(effectivePackage.isNotBlank()) { "A target package is required" }
            shared.mutex.withLock {
                val values = ContentValues().apply {
                    put("run_id", runId)
                    put("target_package", effectivePackage)
                    put("selected_shift_ids", JSONArray(config.selectedShiftIds.sorted()).toString())
                    put("selected_zone_ids", JSONArray(config.selectedZoneIds.sorted()).toString())
                    put("refresh_interval_ms", config.refreshIntervalMs)
                    put("dry_run", if (config.dryRunMode) 1 else 0)
                    put("created_at_ms", nowMs())
                }
                // Duplicate run IDs preserve the original immutable snapshot.
                shared.helper.writableDatabase.insertWithOnConflict(
                    "booking_runs", null, values, SQLiteDatabase.CONFLICT_IGNORE
                )
                Unit
            }
        }

    internal fun closeForTests() {
        if (databases.remove(databasePath, shared)) shared.helper.close()
    }

    private fun readZones(database: SQLiteDatabase, packageName: String): List<PeakHourZone> =
        database.query(
            "zones", arrayOf("id", "target_package", "label", "last_seen_at_ms", "is_available"),
            "target_package = ?", arrayOf(packageName), null, null,
            "is_available DESC, normalized_label ASC"
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    add(PeakHourZone(cursor.getString(0), cursor.getString(1), cursor.getString(2),
                        cursor.getLong(3), cursor.getInt(4) != 0))
                }
            }
        }

    private class SharedDatabase(val helper: ZoneDatabase) {
        val revision = MutableStateFlow(0L)
        val mutex = Mutex()
    }

    private class ZoneDatabase(context: Context, name: String) : SQLiteOpenHelper(context, name, null, 1) {
        init { setWriteAheadLoggingEnabled(true) }

        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL("""
                CREATE TABLE zones (
                    id TEXT PRIMARY KEY NOT NULL,
                    target_package TEXT NOT NULL,
                    label TEXT NOT NULL,
                    normalized_label TEXT NOT NULL,
                    last_seen_at_ms INTEGER NOT NULL,
                    is_available INTEGER NOT NULL DEFAULT 1 CHECK(is_available IN (0, 1)),
                    UNIQUE(target_package, normalized_label)
                )
            """.trimIndent())
            db.execSQL("""
                CREATE TABLE booking_runs (
                    run_id TEXT PRIMARY KEY NOT NULL,
                    target_package TEXT NOT NULL,
                    selected_shift_ids TEXT NOT NULL,
                    selected_zone_ids TEXT NOT NULL,
                    refresh_interval_ms INTEGER NOT NULL CHECK(refresh_interval_ms > 0),
                    dry_run INTEGER NOT NULL CHECK(dry_run IN (0, 1)),
                    created_at_ms INTEGER NOT NULL
                )
            """.trimIndent())
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
            error("Missing zone database migration from $oldVersion to $newVersion")
        }
    }

    companion object {
        const val DATABASE_NAME = "booking_zones.db"
        private val databases = ConcurrentHashMap<String, SharedDatabase>()
    }
}

private val zoneWhitespace = Regex("[\\s\\p{Z}]+")

private fun String.canonicalDisplayLabel(): String =
    Normalizer.normalize(this, Normalizer.Form.NFKC).replace(zoneWhitespace, " ").trim()

internal fun normalizedZoneLabel(label: String): String =
    label.canonicalDisplayLabel().lowercase(Locale.ROOT)

internal fun stableZoneId(packageName: String, label: String): String =
    packageName.trim() + ":" + UUID.nameUUIDFromBytes(
        (packageName.trim() + "\u0000" + normalizedZoneLabel(label)).toByteArray(Charsets.UTF_8)
    ).toString()
