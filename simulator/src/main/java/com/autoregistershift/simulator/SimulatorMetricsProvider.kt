package com.autoregistershift.simulator

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri

/** Signature-protected read-only fixture metrics for the matching automation app and tests. */
class SimulatorMetricsProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?
    ): Cursor {
        require(uri.authority == AUTHORITY) { "Unknown metrics authority" }
        require(selection == null && selectionArgs == null && sortOrder == null) {
            "Metrics expose a complete read-only snapshot; filtering is performed by the test client"
        }
        val store = SimulatorStore.get(requireNotNull(context))
        return when (uri.path) {
            "/stats", "/summary" -> store.stats(projection)
            "/bookings" -> store.bookings(projection)
            else -> throw IllegalArgumentException("Unknown simulator metrics path")
        }
    }

    override fun getType(uri: Uri): String = when (uri.path) {
        "/stats", "/summary" -> "vnd.android.cursor.item/vnd.$AUTHORITY.stats"
        "/bookings" -> "vnd.android.cursor.dir/vnd.$AUTHORITY.bookings"
        else -> throw IllegalArgumentException("Unknown simulator metrics path")
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri = readOnly()
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = readOnly()
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = readOnly()

    private fun readOnly(): Nothing = throw UnsupportedOperationException("Simulator metrics are read-only")

    companion object { const val AUTHORITY = "com.autoregistershift.simulator.metrics" }
}

