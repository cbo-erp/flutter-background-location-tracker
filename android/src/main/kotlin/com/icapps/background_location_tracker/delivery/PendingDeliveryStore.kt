package com.icapps.background_location_tracker.delivery

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.location.Location
import android.os.Build
import androidx.core.location.LocationCompat
import com.icapps.background_location_tracker.utils.SharedPrefsUtil

internal data class PendingDelivery(
    val id: Long,
    val captureSeq: Long,
    val lat: Double,
    val lon: Double,
    val alt: Double,
    val horizontalAccuracy: Double,
    val verticalAccuracy: Double,
    val course: Double,
    val courseAccuracy: Double,
    val speed: Double,
    val speedAccuracy: Double,
    val timestampMs: Long,
    val isMock: Boolean,
    val capturedAtMs: Long,
    val attempts: Int,
    val quarantined: Boolean,
    val createdAtMs: Long
)

internal class PendingDeliveryStore private constructor(context: Context) :
    SQLiteOpenHelper(context.applicationContext, DB_NAME, null, DB_VERSION) {

    private val appContext: Context = context.applicationContext

    override fun onConfigure(db: SQLiteDatabase) {
        super.onConfigure(db)
        db.enableWriteAheadLogging()
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_DELIVERIES (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                capture_seq INTEGER NOT NULL UNIQUE,
                lat REAL NOT NULL,
                lon REAL NOT NULL,
                alt REAL NOT NULL DEFAULT 0.0,
                horizontal_accuracy REAL NOT NULL DEFAULT -1.0,
                vertical_accuracy REAL NOT NULL DEFAULT -1.0,
                course REAL NOT NULL DEFAULT -1.0,
                course_accuracy REAL NOT NULL DEFAULT -1.0,
                speed REAL NOT NULL DEFAULT -1.0,
                speed_accuracy REAL NOT NULL DEFAULT -1.0,
                timestamp_ms INTEGER NOT NULL,
                is_mock INTEGER NOT NULL DEFAULT 0,
                captured_at_ms INTEGER NOT NULL,
                attempts INTEGER NOT NULL DEFAULT 0,
                quarantined INTEGER NOT NULL DEFAULT 0,
                created_at_ms INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS idx_deliveries_pending ON $TABLE_DELIVERIES(quarantined, id)"
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_META (
                id INTEGER PRIMARY KEY CHECK (id = 1),
                last_delivered_ms INTEGER NOT NULL DEFAULT 0,
                last_captured_ms INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent()
        )
        db.execSQL(
            "INSERT OR IGNORE INTO $TABLE_META (id, last_delivered_ms, last_captured_ms) VALUES (1, 0, 0)"
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        db.execSQL("DROP TABLE IF EXISTS $TABLE_DELIVERIES")
        db.execSQL("DROP TABLE IF EXISTS $TABLE_META")
        onCreate(db)
    }

    @Synchronized
    fun insertLocation(
        location: Location,
        nowMs: Long = System.currentTimeMillis(),
        captureSeq: Long = SharedPrefsUtil.nextCaptureSequence(appContext)
    ): Long {
        val fixTimeMs = if (location.time > 0L) location.time else nowMs
        val verticalAcc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && location.hasVerticalAccuracy()) {
            location.verticalAccuracyMeters.toDouble()
        } else {
            -1.0
        }
        val courseAcc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && location.hasBearingAccuracy()) {
            location.bearingAccuracyDegrees.toDouble()
        } else {
            -1.0
        }
        val speedAcc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && location.hasSpeedAccuracy()) {
            location.speedAccuracyMetersPerSecond.toDouble()
        } else {
            -1.0
        }
        return insertValues(
            captureSeq = captureSeq,
            lat = location.latitude,
            lon = location.longitude,
            alt = if (location.hasAltitude()) location.altitude else 0.0,
            horizontalAccuracy = if (location.hasAccuracy()) location.accuracy.toDouble() else -1.0,
            verticalAccuracy = verticalAcc,
            course = if (location.hasBearing()) location.bearing.toDouble() else -1.0,
            courseAccuracy = courseAcc,
            speed = if (location.hasSpeed()) location.speed.toDouble() else -1.0,
            speedAccuracy = speedAcc,
            timestampMs = fixTimeMs,
            isMock = LocationCompat.isMock(location),
            capturedAtMs = fixTimeMs,
            nowMs = nowMs
        )
    }

    @Synchronized
    fun insertValues(
        captureSeq: Long,
        lat: Double,
        lon: Double,
        alt: Double = 0.0,
        horizontalAccuracy: Double = -1.0,
        verticalAccuracy: Double = -1.0,
        course: Double = -1.0,
        courseAccuracy: Double = -1.0,
        speed: Double = -1.0,
        speedAccuracy: Double = -1.0,
        timestampMs: Long,
        isMock: Boolean = false,
        capturedAtMs: Long = timestampMs,
        nowMs: Long = System.currentTimeMillis()
    ): Long {
        val db = writableDatabase
        var rowId = -1L
        db.beginTransaction()
        try {
            val cv = ContentValues().apply {
                put("capture_seq", captureSeq)
                put("lat", lat)
                put("lon", lon)
                put("alt", alt)
                put("horizontal_accuracy", horizontalAccuracy)
                put("vertical_accuracy", verticalAccuracy)
                put("course", course)
                put("course_accuracy", courseAccuracy)
                put("speed", speed)
                put("speed_accuracy", speedAccuracy)
                put("timestamp_ms", timestampMs)
                put("is_mock", if (isMock) 1 else 0)
                put("captured_at_ms", capturedAtMs)
                put("attempts", 0)
                put("quarantined", 0)
                put("created_at_ms", nowMs)
            }
            rowId = db.insertWithOnConflict(TABLE_DELIVERIES, null, cv, SQLiteDatabase.CONFLICT_IGNORE)
            if (rowId != -1L) {
                db.execSQL(
                    "UPDATE $TABLE_META SET last_captured_ms = MAX(last_captured_ms, ?) WHERE id = 1",
                    arrayOf(capturedAtMs)
                )
                pruneExpiredInternal(db, nowMs - TTL_MS)
                enforceFifoCapInternal(db, quarantined = 0, maxRows = MAX_PENDING_ROWS)
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        return rowId
    }

    @Synchronized
    fun getOldest(limit: Int = 50): List<PendingDelivery> {
        val db = readableDatabase
        val out = ArrayList<PendingDelivery>()
        db.rawQuery(
            "SELECT id, capture_seq, lat, lon, alt, horizontal_accuracy, vertical_accuracy, " +
                "course, course_accuracy, speed, speed_accuracy, timestamp_ms, is_mock, " +
                "captured_at_ms, attempts, quarantined, created_at_ms " +
                "FROM $TABLE_DELIVERIES WHERE quarantined = 0 ORDER BY id ASC LIMIT ?",
            arrayOf(limit.toString())
        ).use { cursor ->
            while (cursor.moveToNext()) {
                out.add(
                    PendingDelivery(
                        id = cursor.getLong(0),
                        captureSeq = cursor.getLong(1),
                        lat = cursor.getDouble(2),
                        lon = cursor.getDouble(3),
                        alt = cursor.getDouble(4),
                        horizontalAccuracy = cursor.getDouble(5),
                        verticalAccuracy = cursor.getDouble(6),
                        course = cursor.getDouble(7),
                        courseAccuracy = cursor.getDouble(8),
                        speed = cursor.getDouble(9),
                        speedAccuracy = cursor.getDouble(10),
                        timestampMs = cursor.getLong(11),
                        isMock = cursor.getInt(12) == 1,
                        capturedAtMs = cursor.getLong(13),
                        attempts = cursor.getInt(14),
                        quarantined = cursor.getInt(15) == 1,
                        createdAtMs = cursor.getLong(16)
                    )
                )
            }
        }
        return out
    }

    @Synchronized
    fun ack(id: Long, nowMs: Long = System.currentTimeMillis()) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            val deleted = db.delete(TABLE_DELIVERIES, "id = ?", arrayOf(id.toString()))
            if (deleted > 0) {
                db.execSQL(
                    "UPDATE $TABLE_META SET last_delivered_ms = MAX(last_delivered_ms, ?) WHERE id = 1",
                    arrayOf(nowMs)
                )
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    @Synchronized
    fun nack(id: Long) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.execSQL(
                "UPDATE $TABLE_DELIVERIES SET attempts = attempts + 1, " +
                    "quarantined = CASE WHEN attempts + 1 >= ? THEN 1 ELSE quarantined END " +
                    "WHERE id = ?",
                arrayOf(MAX_ATTEMPTS, id)
            )
            enforceFifoCapInternal(db, quarantined = 1, maxRows = MAX_QUARANTINED_ROWS)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    @Synchronized
    fun clearAll() {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.delete(TABLE_DELIVERIES, null, null)
            db.execSQL("UPDATE $TABLE_META SET last_delivered_ms = 0, last_captured_ms = 0 WHERE id = 1")
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    @Synchronized
    fun count(): Int = queryCount("SELECT COUNT(*) FROM $TABLE_DELIVERIES WHERE quarantined = 0")

    @Synchronized
    fun countQuarantined(): Int = queryCount("SELECT COUNT(*) FROM $TABLE_DELIVERIES WHERE quarantined = 1")

    @Synchronized
    fun lastCapturedMs(): Long = queryMetaLong("last_captured_ms")

    @Synchronized
    fun lastDeliveredMs(): Long = queryMetaLong("last_delivered_ms")

    @Synchronized
    fun pruneExpired(cutoffMs: Long = System.currentTimeMillis() - TTL_MS): Int {
        val db = writableDatabase
        return pruneExpiredInternal(db, cutoffMs)
    }

    private fun pruneExpiredInternal(db: SQLiteDatabase, cutoffMs: Long): Int {
        return db.delete(TABLE_DELIVERIES, "created_at_ms < ?", arrayOf(cutoffMs.toString()))
    }

    private fun enforceFifoCapInternal(db: SQLiteDatabase, quarantined: Int, maxRows: Int) {
        val count = db.rawQuery(
            "SELECT COUNT(*) FROM $TABLE_DELIVERIES WHERE quarantined = ?",
            arrayOf(quarantined.toString())
        ).use { c -> if (c.moveToFirst()) c.getInt(0) else 0 }

        val excess = count - maxRows
        if (excess > 0) {
            db.execSQL(
                "DELETE FROM $TABLE_DELIVERIES WHERE id IN (" +
                    "SELECT id FROM $TABLE_DELIVERIES WHERE quarantined = ? ORDER BY id ASC LIMIT ?" +
                    ")",
                arrayOf(quarantined, excess)
            )
        }
    }

    private fun queryCount(sql: String): Int {
        return readableDatabase.rawQuery(sql, null).use { c ->
            if (c.moveToFirst()) c.getInt(0) else 0
        }
    }

    private fun queryMetaLong(column: String): Long {
        return readableDatabase.rawQuery(
            "SELECT $column FROM $TABLE_META WHERE id = 1",
            null
        ).use { c ->
            if (c.moveToFirst()) c.getLong(0) else 0L
        }
    }

    companion object {
        const val DB_NAME = "blt_delivery.db"
        const val DB_VERSION = 1
        const val TABLE_DELIVERIES = "pending_deliveries"
        const val TABLE_META = "delivery_meta"
        const val MAX_PENDING_ROWS = 2000
        const val MAX_QUARANTINED_ROWS = 500
        const val MAX_ATTEMPTS = 10
        const val TTL_MS = 48L * 3600L * 1000L

        @Volatile
        private var instance: PendingDeliveryStore? = null

        fun getInstance(context: Context): PendingDeliveryStore {
            return instance ?: synchronized(this) {
                instance ?: PendingDeliveryStore(context.applicationContext).also { instance = it }
            }
        }
    }
}
