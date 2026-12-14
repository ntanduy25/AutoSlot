package com.autoregistershift.simulator

import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.os.SystemClock
import android.util.Log

/** A fixture-only database. No production accounts, credentials or locations are read. */
internal class SimulatorStore private constructor(context: Context) :
    SQLiteOpenHelper(context.applicationContext, "shift_simulator.db", null, 2) {

    data class Config(val scenario: String, val loadDelayMs: Long, val bookingDelayMs: Long)
    data class Attempt(val zone: String, val dateIso: String, val shiftId: String, val startedAt: Long, val runId: String)

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE state (key TEXT PRIMARY KEY NOT NULL, value TEXT NOT NULL)")
        db.execSQL("""CREATE TABLE bookings (
            zone TEXT NOT NULL,
            shift_date TEXT NOT NULL DEFAULT '',
            shift_id TEXT NOT NULL,
            status TEXT NOT NULL,
            attempts INTEGER NOT NULL DEFAULT 0 CHECK (attempts >= 0),
            latency_ms INTEGER NOT NULL DEFAULT 0,
            booked_at_ms INTEGER,
            PRIMARY KEY(zone, shift_date, shift_id)
        )""")
        initialState(db)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        db.execSQL("DROP TABLE IF EXISTS bookings")
        db.execSQL("DROP TABLE IF EXISTS state")
        onCreate(db)
    }

    private fun initialState(db: SQLiteDatabase) {
        mapOf(
            "run_id" to System.currentTimeMillis().toString(),
            "scenario" to "normal",
            "load_delay_ms" to "0",
            "booking_delay_ms" to "80",
            "submissions" to "0",
            "successes" to "0",
            "duplicates" to "0",
            "network_failures" to "0",
            "full_failures" to "0",
            "navigation_count" to "0",
            "last_latency_ms" to "0",
            "total_latency_ms" to "0",
            "screen" to "HOME",
            "zone" to "",
            "shift_id" to ""
        ).forEach { (key, value) -> set(db, key, value) }
    }

    /** Reset/configuration exists only on the explicit simulator launcher intent. */
    @Synchronized
    fun configure(intent: Intent) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            if (intent.getBooleanExtra("reset", false)) {
                db.delete("bookings", null, null)
                db.delete("state", null, null)
                initialState(db)
            }
            val scenario = when {
                intent.getBooleanExtra("network_failure_once", false) -> "network_once"
                intent.hasExtra("scenario") -> intent.getStringExtra("scenario")
                else -> null
            }
            if (scenario != null) {
                require(scenario in VALID_SCENARIOS) {
                    "scenario must be normal, loading, network_once, full, stolen, load_error or rate_limited"
                }
                set(db, "scenario", scenario)
                if (scenario == "loading" && !intent.hasExtra("load_delay_ms")) {
                    set(db, "load_delay_ms", "800")
                }
            }
            for (name in listOf("load_delay_ms", "booking_delay_ms")) {
                if (intent.hasExtra(name)) {
                    @Suppress("DEPRECATION")
                    val number = intent.extras?.get(name) as? Number
                    require(number != null && number.toLong() in 0L..10_000L) {
                        "$name must be an integer from 0 to 10000"
                    }
                    set(db, name, number.toLong().toString())
                }
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    @Synchronized
    fun recoverLoadError() {
        if (get("scenario") != "load_error") return
        val db = writableDatabase
        db.beginTransaction()
        try {
            set(db, "scenario", "normal")
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    @Synchronized
    fun config(): Config = Config(
        get("scenario"), get("load_delay_ms").toLong(), get("booking_delay_ms").toLong()
    )

    /** Fault injection changes the committed booking identity, not merely the visible label. */
    @Synchronized
    fun committedAttempt(attempt: Attempt): Attempt = when (get("scenario")) {
        "wrong_time" -> attempt.copy(shiftId = "08:00-10:00")
        "wrong_zone" -> attempt.copy(zone = "Sơn Trà")
        else -> attempt
    }

    @Synchronized
    fun visit(screen: String, zone: String?, shift: String?) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            set(db, "screen", screen)
            set(db, "zone", zone.orEmpty())
            set(db, "shift_id", shift.orEmpty())
            increment(db, "navigation_count")
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
        Log.i(TAG, "screen=$screen zone=${zone.orEmpty()} shift=${shift.orEmpty()}")
    }

    @Synchronized
    fun isBooked(zone: String, dateIso: String, shift: String): Boolean = readableDatabase.rawQuery(
        "SELECT status FROM bookings WHERE zone=? AND shift_date=? AND shift_id=?",
        arrayOf(zone, dateIso, shift)
    ).use { it.moveToFirst() && it.getString(0) == "booked" }

    @Synchronized
    fun isPending(zone: String, dateIso: String, shift: String): Boolean = readableDatabase.rawQuery(
        "SELECT status FROM bookings WHERE zone=? AND shift_date=? AND shift_id=?",
        arrayOf(zone, dateIso, shift)
    ).use { it.moveToFirst() && it.getString(0) == "pending" }

    /** Requests on an already committed booking are observable but never commit twice. */
    @Synchronized
    fun beginAttempt(zone: String, dateIso: String, shift: String): Attempt? {
        val db = writableDatabase
        val alreadyBooked = isBooked(zone, dateIso, shift)
        db.beginTransaction()
        try {
            db.execSQL(
                "INSERT OR IGNORE INTO bookings(zone,shift_date,shift_id,status,attempts) VALUES(?,?,?,?,0)",
                arrayOf(zone, dateIso, shift, "pending")
            )
            db.execSQL(
                "UPDATE bookings SET attempts=attempts+1 WHERE zone=? AND shift_date=? AND shift_id=?",
                arrayOf(zone, dateIso, shift)
            )
            increment(db, "submissions")
            if (alreadyBooked) increment(db, "duplicates")
            else db.execSQL(
                "UPDATE bookings SET status='pending' WHERE zone=? AND shift_date=? AND shift_id=?",
                arrayOf(zone, dateIso, shift)
            )
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
        Log.i(TAG, "submit zone=$zone date=$dateIso shift=$shift duplicate=$alreadyBooked")
        return if (alreadyBooked) null else Attempt(zone, dateIso, shift, SystemClock.elapsedRealtime(), get("run_id"))
    }

    /** Failure injection is per run, so the retry exercises the real automation recovery. */
    @Synchronized
    fun finishAttempt(attempt: Attempt): String {
        if (get("run_id") != attempt.runId) return "cancelled"
        val latency = (SystemClock.elapsedRealtime() - attempt.startedAt).coerceAtLeast(0)
        val outcome = when (get("scenario")) {
            "full" -> "full"
            "stolen" -> "stolen"
            "network_always" -> "network_error"
            "network_once" -> if (get("network_failures").toLong() == 0L) "network_error" else "booked"
            else -> "booked"
        }
        val db = writableDatabase
        val committed = if (outcome == "booked") committedAttempt(attempt) else attempt
        db.beginTransaction()
        try {
            if (committed != attempt) {
                db.execSQL("DELETE FROM bookings WHERE zone=? AND shift_date=? AND shift_id=? AND status='pending'",
                    arrayOf(attempt.zone, attempt.dateIso, attempt.shiftId))
                db.execSQL("INSERT OR IGNORE INTO bookings(zone,shift_date,shift_id,status,attempts) VALUES(?,?,?,?,1)",
                    arrayOf(committed.zone, committed.dateIso, committed.shiftId, "pending"))
            }
            db.execSQL(
                "UPDATE bookings SET status=?,latency_ms=?,booked_at_ms=? WHERE zone=? AND shift_date=? AND shift_id=?",
                arrayOf(
                    outcome,
                    latency,
                    if (outcome == "booked") System.currentTimeMillis() else null,
                    committed.zone,
                    committed.dateIso,
                    committed.shiftId
                )
            )
            increment(db, when (outcome) {
                "full", "stolen" -> "full_failures"
                "network_error" -> "network_failures"
                else -> "successes"
            })
            set(db, "last_latency_ms", latency.toString())
            increment(db, "total_latency_ms", latency)
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
        Log.i(TAG, "result=$outcome zone=${attempt.zone} date=${attempt.dateIso} shift=${attempt.shiftId} latency_ms=$latency")
        return outcome
    }

    @Synchronized
    fun cancelBooking(zone: String, dateIso: String, shift: String): Boolean {
        if (!isBooked(zone, dateIso, shift)) return false
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.execSQL(
                "UPDATE bookings SET status='cancelled', booked_at_ms=NULL WHERE zone=? AND shift_date=? AND shift_id=?",
                arrayOf(zone, dateIso, shift)
            )
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        Log.i(TAG, "cancelled zone=$zone date=$dateIso shift=$shift")
        return true
    }

    @Synchronized
    fun stats(projection: Array<out String>? = null): Cursor {
        val columns = projection?.toList() ?: STATS_COLUMNS
        require(columns.all { it in STATS_COLUMNS }) { "Unknown stats column" }
        val submissions = get("submissions").toLong()
        val duplicateCount = get("duplicates").toLong()
        val networkFailures = get("network_failures").toLong()
        val fullFailures = get("full_failures").toLong()
        val completed = get("successes").toLong() + networkFailures + fullFailures
        val values = STATS_COLUMNS.associateWith { column ->
            when (column) {
                "failures" -> (networkFailures + fullFailures).toString()
                "average_latency_ms" -> if (completed > 0) (get("total_latency_ms").toLong() / completed).toString() else "0"
                "pending" -> (submissions - duplicateCount - completed).coerceAtLeast(0).toString()
                else -> get(column)
            }
        }
        return MatrixCursor(columns.toTypedArray(), 1).apply {
            addRow(columns.map { values.getValue(it) })
        }
    }

    @Synchronized
    fun bookings(projection: Array<out String>? = null): Cursor {
        val columns = projection?.toList() ?: BOOKING_COLUMNS
        require(columns.all { it in ALL_BOOKING_COLUMNS }) { "Unknown booking column" }
        return readableDatabase.query(
            "bookings",
            columns.toTypedArray(),
            null,
            null,
            null,
            null,
            "zone, shift_date, shift_id"
        )
    }

    private fun get(key: String): String = readableDatabase.rawQuery(
        "SELECT value FROM state WHERE key=?", arrayOf(key)
    ).use { if (it.moveToFirst()) it.getString(0) else "" }

    private fun set(db: SQLiteDatabase, key: String, value: String) {
        db.execSQL("INSERT OR REPLACE INTO state(key,value) VALUES(?,?)", arrayOf(key, value))
    }

    private fun increment(db: SQLiteDatabase, key: String, amount: Long = 1L) {
        db.execSQL("UPDATE state SET value=CAST(value AS INTEGER)+? WHERE key=?", arrayOf(amount, key))
    }

    companion object {
        const val TAG = "ShiftSimulator"
        val VALID_SCENARIOS = setOf("normal", "loading", "network_once", "full", "stolen", "load_error", "rate_limited",
            "wrong_time", "wrong_zone", "preconfirm_wrong_zone", "network_always", "hang_detail", "hang_submit", "blocked_return", "balance_notice", "rate_limited_once")
        val BOOKING_COLUMNS = listOf("zone", "shift_date", "shift_id", "status", "attempts", "latency_ms", "booked_at_ms")
        val ALL_BOOKING_COLUMNS = BOOKING_COLUMNS
        val STATS_COLUMNS = listOf(
            "run_id", "scenario", "load_delay_ms", "booking_delay_ms", "submissions", "successes",
            "duplicates", "failures", "network_failures", "full_failures", "pending", "navigation_count",
            "last_latency_ms", "total_latency_ms", "average_latency_ms", "screen", "zone", "shift_id"
        )
        @Volatile private var instance: SimulatorStore? = null
        fun get(context: Context): SimulatorStore = instance ?: synchronized(this) {
            instance ?: SimulatorStore(context).also { instance = it }
        }
    }
}
