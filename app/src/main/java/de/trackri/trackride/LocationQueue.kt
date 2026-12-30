package de.trackri.trackride

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONObject

/**
 * Persistent FIFO queue for location payloads awaiting upload.
 *
 * Concept adapted from the Traccar Client SDK's SQLite-backed position
 * queue (Apache-2.0): positions survive process death and restarts, are
 * uploaded oldest-first, and are deleted only after the server accepts
 * them. Implemented here directly on SQLiteOpenHelper — no new
 * dependencies, and our JSON payload format is preserved end-to-end
 * (unlike the OsmAnd GET protocol used by Traccar's own server).
 */
class LocationQueue(context: Context) :
    SQLiteOpenHelper(context.applicationContext, DATABASE_NAME, null, DATABASE_VERSION) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE pending_locations (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                payload TEXT NOT NULL,
                created_at INTEGER NOT NULL
            )
            """.trimIndent()
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        db.execSQL("DROP TABLE IF EXISTS pending_locations")
        onCreate(db)
    }

    fun enqueue(payload: JSONObject) {
        val values = ContentValues().apply {
            put(COLUMN_PAYLOAD, payload.toString())
            put(COLUMN_CREATED_AT, System.currentTimeMillis())
        }
        writableDatabase.insert(TABLE, null, values)
        trimToMax()
    }

    /** Oldest queued payload, or null when empty. Pair of row id to payload. */
    fun peekOldest(): Pair<Long, JSONObject>? {
        val cursor = readableDatabase.query(
            TABLE,
            arrayOf(COLUMN_ID, COLUMN_PAYLOAD),
            null, null, null, null,
            "$COLUMN_ID ASC",
            "1",
        )
        cursor.use {
            if (!it.moveToFirst()) return null
            val id = it.getLong(0)
            val payload = try {
                JSONObject(it.getString(1))
            } catch (e: Exception) {
                return null
            }
            return id to payload
        }
    }

    fun delete(id: Long) {
        writableDatabase.delete(TABLE, "$COLUMN_ID = ?", arrayOf(id.toString()))
    }

    fun count(): Int {
        val cursor = readableDatabase.query(TABLE, arrayOf(COLUMN_ID), null, null, null, null, null)
        cursor.use { return it.count }
    }

    private fun trimToMax() {
        val excess = count() - MAX_ENTRIES
        if (excess > 0) {
            writableDatabase.execSQL(
                "DELETE FROM $TABLE WHERE $COLUMN_ID IN (SELECT $COLUMN_ID FROM $TABLE ORDER BY $COLUMN_ID ASC LIMIT ?)",
                arrayOf(excess.toString()),
            )
        }
    }

    companion object {
        private const val DATABASE_NAME = "trackride.db"
        private const val DATABASE_VERSION = 1
        private const val MAX_ENTRIES = 2000

        private const val TABLE = "pending_locations"
        private const val COLUMN_ID = "id"
        private const val COLUMN_PAYLOAD = "payload"
        private const val COLUMN_CREATED_AT = "created_at"
    }
}
