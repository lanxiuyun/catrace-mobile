package com.catrace.mobile.core

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.time.Instant
import java.time.ZoneId

/**
 * Local SQLite store for minute activity records. Rows are keyed by
 * `(timestamp, device_id)` so the phone's own observations and synced peer
 * records live in one table; the merged view is `MAX(is_active) GROUP BY timestamp`.
 * Only the rolling 7-day window is kept to bound storage.
 */
class ActivityStore(context: Context, private val selfDeviceId: String) {
    private val helper = object : SQLiteOpenHelper(context.applicationContext, DB_NAME, null, 1) {
        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL(
                """CREATE TABLE minute_records (
                    timestamp INTEGER NOT NULL,
                    device_id TEXT NOT NULL,
                    is_active INTEGER NOT NULL,
                    PRIMARY KEY (timestamp, device_id)
                )""",
            )
            db.execSQL(
                "CREATE INDEX idx_minute_records_device ON minute_records(device_id, timestamp)",
            )
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
    }

    @Synchronized
    fun upsertLocalMinute(timestamp: Long, active: Boolean) {
        upsertMonotonic(helper.writableDatabase, selfDeviceId, timestamp, active)
    }

    @Synchronized
    fun importRecords(rows: List<MinuteRecord>) {
        if (rows.isEmpty()) return
        val db = helper.writableDatabase
        db.beginTransaction()
        try {
            for (row in rows) {
                val deviceId = row.deviceId.trim()
                if (deviceId.isEmpty() || deviceId == selfDeviceId) continue
                upsertMonotonic(db, deviceId, row.timestamp, row.active)
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    @Synchronized
    fun recordsInWindow(start: Long, end: Long): List<MinuteRecord> {
        val out = ArrayList<MinuteRecord>()
        helper.readableDatabase.rawQuery(
            """SELECT device_id, timestamp, is_active FROM minute_records
               WHERE timestamp >= ? AND timestamp < ? ORDER BY device_id, timestamp""",
            arrayOf(start.toString(), end.toString()),
        ).use { cursor ->
            while (cursor.moveToNext()) {
                out.add(
                    MinuteRecord(
                        deviceId = cursor.getString(0),
                        timestamp = cursor.getLong(1),
                        active = cursor.getInt(2) == 1,
                    ),
                )
            }
        }
        return out
    }

    @Synchronized
    fun encodeWindow(start: Long, end: Long): List<ActivityDeviceRecords> =
        ActivitySyncCodec.encode(recordsInWindow(start, end))

    /** Deletes every row older than [cutoff] (phone keeps at most the 7-day window). */
    @Synchronized
    fun pruneBefore(cutoff: Long): Int =
        helper.writableDatabase.delete("minute_records", "timestamp < ?", arrayOf(cutoff.toString()))

    @Synchronized
    fun todayStats(
        nowMs: Long = System.currentTimeMillis(),
        zone: ZoneId = ZoneId.systemDefault(),
    ): ActivityStats {
        val date = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
        val start = date.atStartOfDay(zone).toEpochSecond()
        val end = date.plusDays(1).atStartOfDay(zone).toEpochSecond()
        var activeMinutes = 0
        var restMinutes = 0
        var activeBlocks = 0
        var prevActive = false
        var prevTs: Long? = null
        helper.readableDatabase.rawQuery(
            """SELECT timestamp, MAX(is_active) AS active FROM minute_records
               WHERE timestamp >= ? AND timestamp < ?
               GROUP BY timestamp ORDER BY timestamp""",
            arrayOf(start.toString(), end.toString()),
        ).use { cursor ->
            while (cursor.moveToNext()) {
                val timestamp = cursor.getLong(0)
                val active = cursor.getInt(1) == 1
                if (active) {
                    activeMinutes++
                    val contiguous = prevTs != null && timestamp - prevTs!! <= 60L && prevActive
                    if (!contiguous) activeBlocks++
                } else {
                    restMinutes++
                }
                prevActive = active
                prevTs = timestamp
            }
        }
        return ActivityStats(activeMinutes, restMinutes, activeBlocks)
    }

    private fun upsertMonotonic(
        db: SQLiteDatabase,
        deviceId: String,
        timestamp: Long,
        active: Boolean,
    ) {
        val flag = if (active) 1 else 0
        db.insertWithOnConflict(
            "minute_records",
            null,
            ContentValues().apply {
                put("timestamp", timestamp)
                put("device_id", deviceId)
                put("is_active", flag)
            },
            SQLiteDatabase.CONFLICT_IGNORE,
        )
        db.execSQL(
            """UPDATE minute_records
               SET is_active = CASE WHEN is_active = 1 OR ? = 1 THEN 1 ELSE 0 END
               WHERE timestamp = ? AND device_id = ?""",
            arrayOf(flag, timestamp, deviceId),
        )
    }

    companion object {
        private const val DB_NAME = "catrace_activity.db"
    }
}
