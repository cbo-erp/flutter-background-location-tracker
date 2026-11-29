package com.icapps.background_location_tracker.managed

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import kotlin.math.abs

internal data class TrackingSession(
    val isActive: Boolean,
    val empId: String,
    val routePlanId: String,
    val attendanceId: String,
    val punchDateYmd: String,
    val timezoneId: String,
    val intervalMs: Long,
    val lastCapturedMs: Long,
    val lastSyncedMs: Long,
    val syncCircuitState: String,
    val lastError: String?,
    val stopReason: String?,
    val updatedAtMs: Long
)

internal data class TrackingPoint(
    val id: Long,
    val routePlanId: String,
    val attendanceId: String,
    val latitude: Double,
    val longitude: Double,
    val capturedAtMs: Long,
    val quarantined: Boolean,
    val retryCount: Int,
    val createdAtMs: Long
)

internal data class PointBatch(
    val routePlanId: String,
    val attendanceId: String,
    val points: List<TrackingPoint>
) {
    val ids: List<Long> get() = points.map { it.id }
}

internal enum class InsertResult {
    INSERTED,
    SKIPPED_DUPLICATE_INTERVAL,
    SKIPPED_CONFLICT
}

internal class TrackingDatabase private constructor(context: Context) :
    SQLiteOpenHelper(context.applicationContext, DB_NAME, null, DB_VERSION) {

    override fun onConfigure(db: SQLiteDatabase) {
        super.onConfigure(db)
        db.enableWriteAheadLogging()
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE $TABLE_SESSION (
                id INTEGER PRIMARY KEY CHECK (id = 1),
                is_active INTEGER NOT NULL,
                emp_id TEXT NOT NULL,
                route_plan_id TEXT NOT NULL,
                attendance_id TEXT NOT NULL,
                punch_date_ymd TEXT NOT NULL,
                timezone_id TEXT NOT NULL,
                interval_ms INTEGER NOT NULL,
                last_captured_ms INTEGER NOT NULL DEFAULT 0,
                last_synced_ms INTEGER NOT NULL DEFAULT 0,
                sync_circuit_state TEXT NOT NULL DEFAULT '$CIRCUIT_CLOSED',
                last_error TEXT,
                stop_reason TEXT,
                updated_at_ms INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE $TABLE_POINTS (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                route_plan_id TEXT NOT NULL,
                attendance_id TEXT NOT NULL,
                latitude REAL NOT NULL,
                longitude REAL NOT NULL,
                captured_at_ms INTEGER NOT NULL UNIQUE,
                quarantined INTEGER NOT NULL DEFAULT 0,
                retry_count INTEGER NOT NULL DEFAULT 0,
                created_at_ms INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE INDEX idx_tracking_points_pending
            ON $TABLE_POINTS (quarantined, route_plan_id, attendance_id, captured_at_ms)
            """.trimIndent()
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // v1 initial schema
    }

    @Synchronized
    fun upsertSession(session: TrackingSession) {
        val db = writableDatabase
        val values = ContentValues().apply {
            put("id", 1)
            put("is_active", if (session.isActive) 1 else 0)
            put("emp_id", session.empId)
            put("route_plan_id", session.routePlanId)
            put("attendance_id", session.attendanceId)
            put("punch_date_ymd", session.punchDateYmd)
            put("timezone_id", session.timezoneId)
            put("interval_ms", session.intervalMs)
            put("last_captured_ms", session.lastCapturedMs)
            put("last_synced_ms", session.lastSyncedMs)
            put("sync_circuit_state", session.syncCircuitState)
            put("last_error", session.lastError)
            put("stop_reason", session.stopReason)
            put("updated_at_ms", session.updatedAtMs)
        }
        db.insertWithOnConflict(TABLE_SESSION, null, values, SQLiteDatabase.CONFLICT_REPLACE)
    }

    @Synchronized
    fun getSession(): TrackingSession? {
        val db = readableDatabase
        db.rawQuery("SELECT * FROM $TABLE_SESSION WHERE id = 1 LIMIT 1", null).use { cursor ->
            if (!cursor.moveToFirst()) return null
            return TrackingSession(
                isActive = cursor.getInt(cursor.getColumnIndexOrThrow("is_active")) == 1,
                empId = cursor.getString(cursor.getColumnIndexOrThrow("emp_id")),
                routePlanId = cursor.getString(cursor.getColumnIndexOrThrow("route_plan_id")),
                attendanceId = cursor.getString(cursor.getColumnIndexOrThrow("attendance_id")),
                punchDateYmd = cursor.getString(cursor.getColumnIndexOrThrow("punch_date_ymd")),
                timezoneId = cursor.getString(cursor.getColumnIndexOrThrow("timezone_id")),
                intervalMs = cursor.getLong(cursor.getColumnIndexOrThrow("interval_ms")),
                lastCapturedMs = cursor.getLong(cursor.getColumnIndexOrThrow("last_captured_ms")),
                lastSyncedMs = cursor.getLong(cursor.getColumnIndexOrThrow("last_synced_ms")),
                syncCircuitState = cursor.getString(cursor.getColumnIndexOrThrow("sync_circuit_state")),
                lastError = cursor.getStringOrNull("last_error"),
                stopReason = cursor.getStringOrNull("stop_reason"),
                updatedAtMs = cursor.getLong(cursor.getColumnIndexOrThrow("updated_at_ms"))
            )
        }
    }

    @Synchronized
    fun markSessionInactive(stopReason: String, nowMs: Long = System.currentTimeMillis()) {
        val values = ContentValues().apply {
            put("is_active", 0)
            put("stop_reason", stopReason)
            put("updated_at_ms", nowMs)
        }
        writableDatabase.update(TABLE_SESSION, values, "id = 1", null)
    }

    @Synchronized
    fun updateIntervalMs(intervalMs: Long, nowMs: Long = System.currentTimeMillis()) {
        val values = ContentValues().apply {
            put("interval_ms", intervalMs)
            put("updated_at_ms", nowMs)
        }
        writableDatabase.update(TABLE_SESSION, values, "id = 1", null)
    }

    @Synchronized
    fun updateLastCapturedMs(capturedMs: Long, nowMs: Long = System.currentTimeMillis()) {
        val values = ContentValues().apply {
            put("last_captured_ms", capturedMs)
            put("updated_at_ms", nowMs)
        }
        writableDatabase.update(TABLE_SESSION, values, "id = 1", null)
    }

    @Synchronized
    fun updateLastSyncedMs(syncedMs: Long, nowMs: Long = System.currentTimeMillis()) {
        val values = ContentValues().apply {
            put("last_synced_ms", syncedMs)
            put("last_error", null as String?)
            put("updated_at_ms", nowMs)
        }
        writableDatabase.update(TABLE_SESSION, values, "id = 1", null)
    }

    @Synchronized
    fun updateSyncCircuit(
        state: String,
        lastError: String?,
        nowMs: Long = System.currentTimeMillis()
    ) {
        val values = ContentValues().apply {
            put("sync_circuit_state", state)
            put("last_error", lastError)
            put("updated_at_ms", nowMs)
        }
        writableDatabase.update(TABLE_SESSION, values, "id = 1", null)
    }

    @Synchronized
    fun updateLastError(lastError: String?, nowMs: Long = System.currentTimeMillis()) {
        val values = ContentValues().apply {
            put("last_error", lastError)
            put("updated_at_ms", nowMs)
        }
        writableDatabase.update(TABLE_SESSION, values, "id = 1", null)
    }

    @Synchronized
    fun insertPoint(
        routePlanId: String,
        attendanceId: String,
        latitude: Double,
        longitude: Double,
        capturedAtMs: Long,
        nowMs: Long = System.currentTimeMillis(),
        minIntervalMs: Long = DEFAULT_DEDUPE_INTERVAL_MS
    ): InsertResult {
        val db = writableDatabase
        db.beginTransaction()
        try {
            val latestPointMs = queryMaxCapturedAtMs(db, routePlanId, attendanceId)
            val session = getSessionInternal(db)
            val sessionLastMs = if (
                session != null &&
                session.routePlanId == routePlanId &&
                session.attendanceId == attendanceId
            ) {
                session.lastCapturedMs
            } else {
                0L
            }
            val referenceMs = maxOf(latestPointMs, sessionLastMs)
            if (referenceMs > 0L && abs(capturedAtMs - referenceMs) < minIntervalMs) {
                db.setTransactionSuccessful()
                return InsertResult.SKIPPED_DUPLICATE_INTERVAL
            }

            val values = ContentValues().apply {
                put("route_plan_id", routePlanId)
                put("attendance_id", attendanceId)
                put("latitude", latitude)
                put("longitude", longitude)
                put("captured_at_ms", capturedAtMs)
                put("quarantined", 0)
                put("retry_count", 0)
                put("created_at_ms", nowMs)
            }
            val rowId = db.insertWithOnConflict(
                TABLE_POINTS,
                null,
                values,
                SQLiteDatabase.CONFLICT_IGNORE
            )
            if (rowId == -1L) {
                db.setTransactionSuccessful()
                return InsertResult.SKIPPED_CONFLICT
            }

            if (session != null &&
                session.routePlanId == routePlanId &&
                session.attendanceId == attendanceId &&
                capturedAtMs > session.lastCapturedMs
            ) {
                val sessionUpdate = ContentValues().apply {
                    put("last_captured_ms", capturedAtMs)
                    put("updated_at_ms", nowMs)
                }
                db.update(TABLE_SESSION, sessionUpdate, "id = 1", null)
            }

            enforceFifoCap(db, quarantined = 0, maxRows = MAX_PENDING_ROWS)
            db.setTransactionSuccessful()
            return InsertResult.INSERTED
        } finally {
            db.endTransaction()
        }
    }

    @Synchronized
    fun pruneExpired(nowMs: Long = System.currentTimeMillis()): Int {
        val db = writableDatabase
        val pendingCutoff = nowMs - PENDING_TTL_MS
        val quarantinedCutoff = nowMs - QUARANTINED_TTL_MS
        db.beginTransaction()
        try {
            val deletedPending = db.delete(
                TABLE_POINTS,
                "quarantined = 0 AND created_at_ms < ?",
                arrayOf(pendingCutoff.toString())
            )
            val deletedQuarantined = db.delete(
                TABLE_POINTS,
                "quarantined = 1 AND created_at_ms < ?",
                arrayOf(quarantinedCutoff.toString())
            )
            db.setTransactionSuccessful()
            return deletedPending + deletedQuarantined
        } finally {
            db.endTransaction()
        }
    }

    @Synchronized
    fun nextPendingBatch(
        limit: Int = DEFAULT_BATCH_SIZE,
        excludeGroups: Set<Pair<String, String>> = emptySet()
    ): PointBatch? {
        val db = readableDatabase
        var targetGroup: Pair<String, String>? = null
        db.rawQuery(
            """
            SELECT route_plan_id, attendance_id, MIN(captured_at_ms) AS oldest_ts
            FROM $TABLE_POINTS
            WHERE quarantined = 0
            GROUP BY route_plan_id, attendance_id
            ORDER BY oldest_ts ASC
            """.trimIndent(),
            null
        ).use { cursor ->
            while (cursor.moveToNext()) {
                val rp = cursor.getString(0)
                val att = cursor.getString(1)
                val pair = rp to att
                if (pair !in excludeGroups) {
                    targetGroup = pair
                    break
                }
            }
        }
        val group = targetGroup ?: return null
        val points = mutableListOf<TrackingPoint>()
        db.rawQuery(
            """
            SELECT * FROM $TABLE_POINTS
            WHERE quarantined = 0 AND route_plan_id = ? AND attendance_id = ?
            ORDER BY captured_at_ms ASC, id ASC
            LIMIT ?
            """.trimIndent(),
            arrayOf(group.first, group.second, limit.toString())
        ).use { cursor ->
            while (cursor.moveToNext()) {
                points.add(cursor.toTrackingPoint())
            }
        }
        if (points.isEmpty()) return null
        return PointBatch(group.first, group.second, points)
    }

    @Synchronized
    fun deletePointsByIds(ids: List<Long>): Int {
        if (ids.isEmpty()) return 0
        val placeholders = ids.joinToString(",") { "?" }
        val args = ids.map { it.toString() }.toTypedArray()
        return writableDatabase.delete(TABLE_POINTS, "id IN ($placeholders)", args)
    }

    @Synchronized
    fun incrementRetryOrQuarantine(ids: List<Long>, maxRetries: Int) {
        if (ids.isEmpty()) return
        val db = writableDatabase
        val placeholders = ids.joinToString(",") { "?" }
        val args = ids.map { it.toString() }.toTypedArray()
        db.beginTransaction()
        try {
            db.execSQL(
                """
                UPDATE $TABLE_POINTS
                SET retry_count = retry_count + 1,
                    quarantined = CASE WHEN retry_count + 1 >= $maxRetries THEN 1 ELSE quarantined END
                WHERE id IN ($placeholders)
                """.trimIndent(),
                args
            )
            enforceFifoCap(db, quarantined = 1, maxRows = MAX_QUARANTINED_ROWS)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    @Synchronized
    fun countPending(): Int = countByQuarantined(0)

    @Synchronized
    fun countQuarantined(): Int = countByQuarantined(1)

    @Synchronized
    fun oldestPendingCreatedAtMs(): Long? {
        readableDatabase.rawQuery(
            "SELECT MIN(created_at_ms) FROM $TABLE_POINTS WHERE quarantined = 0",
            null
        ).use { cursor ->
            if (!cursor.moveToFirst() || cursor.isNull(0)) return null
            return cursor.getLong(0)
        }
    }

    @Synchronized
    fun getLastPoint(): TrackingPoint? {
        readableDatabase.rawQuery(
            "SELECT * FROM $TABLE_POINTS WHERE quarantined = 0 ORDER BY captured_at_ms DESC, id DESC LIMIT 1",
            null
        ).use { cursor ->
            if (!cursor.moveToFirst()) return null
            return cursor.toTrackingPoint()
        }
    }

    @Synchronized
    fun clearAll() {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.delete(TABLE_POINTS, null, null)
            db.delete(TABLE_SESSION, null, null)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    private fun countByQuarantined(quarantined: Int): Int {
        readableDatabase.rawQuery(
            "SELECT COUNT(*) FROM $TABLE_POINTS WHERE quarantined = ?",
            arrayOf(quarantined.toString())
        ).use { cursor ->
            return if (cursor.moveToFirst()) cursor.getInt(0) else 0
        }
    }

    private fun queryMaxCapturedAtMs(
        db: SQLiteDatabase,
        routePlanId: String,
        attendanceId: String
    ): Long {
        db.rawQuery(
            """
            SELECT MAX(captured_at_ms) FROM $TABLE_POINTS
            WHERE route_plan_id = ? AND attendance_id = ?
            """.trimIndent(),
            arrayOf(routePlanId, attendanceId)
        ).use { cursor ->
            if (!cursor.moveToFirst() || cursor.isNull(0)) return 0L
            return cursor.getLong(0)
        }
    }

    private fun getSessionInternal(db: SQLiteDatabase): TrackingSession? {
        db.rawQuery("SELECT * FROM $TABLE_SESSION WHERE id = 1 LIMIT 1", null).use { cursor ->
            if (!cursor.moveToFirst()) return null
            return TrackingSession(
                isActive = cursor.getInt(cursor.getColumnIndexOrThrow("is_active")) == 1,
                empId = cursor.getString(cursor.getColumnIndexOrThrow("emp_id")),
                routePlanId = cursor.getString(cursor.getColumnIndexOrThrow("route_plan_id")),
                attendanceId = cursor.getString(cursor.getColumnIndexOrThrow("attendance_id")),
                punchDateYmd = cursor.getString(cursor.getColumnIndexOrThrow("punch_date_ymd")),
                timezoneId = cursor.getString(cursor.getColumnIndexOrThrow("timezone_id")),
                intervalMs = cursor.getLong(cursor.getColumnIndexOrThrow("interval_ms")),
                lastCapturedMs = cursor.getLong(cursor.getColumnIndexOrThrow("last_captured_ms")),
                lastSyncedMs = cursor.getLong(cursor.getColumnIndexOrThrow("last_synced_ms")),
                syncCircuitState = cursor.getString(cursor.getColumnIndexOrThrow("sync_circuit_state")),
                lastError = cursor.getStringOrNull("last_error"),
                stopReason = cursor.getStringOrNull("stop_reason"),
                updatedAtMs = cursor.getLong(cursor.getColumnIndexOrThrow("updated_at_ms"))
            )
        }
    }

    private fun enforceFifoCap(db: SQLiteDatabase, quarantined: Int, maxRows: Int) {
        db.rawQuery(
            "SELECT COUNT(*) FROM $TABLE_POINTS WHERE quarantined = ?",
            arrayOf(quarantined.toString())
        ).use { cursor ->
            val count = if (cursor.moveToFirst()) cursor.getInt(0) else 0
            val excess = count - maxRows
            if (excess > 0) {
                db.execSQL(
                    """
                    DELETE FROM $TABLE_POINTS
                    WHERE id IN (
                        SELECT id FROM $TABLE_POINTS
                        WHERE quarantined = $quarantined
                        ORDER BY captured_at_ms ASC, id ASC
                        LIMIT $excess
                    )
                    """.trimIndent()
                )
            }
        }
    }

    private fun android.database.Cursor.getStringOrNull(column: String): String? {
        val idx = getColumnIndexOrThrow(column)
        return if (isNull(idx)) null else getString(idx)
    }

    private fun android.database.Cursor.toTrackingPoint(): TrackingPoint {
        return TrackingPoint(
            id = getLong(getColumnIndexOrThrow("id")),
            routePlanId = getString(getColumnIndexOrThrow("route_plan_id")),
            attendanceId = getString(getColumnIndexOrThrow("attendance_id")),
            latitude = getDouble(getColumnIndexOrThrow("latitude")),
            longitude = getDouble(getColumnIndexOrThrow("longitude")),
            capturedAtMs = getLong(getColumnIndexOrThrow("captured_at_ms")),
            quarantined = getInt(getColumnIndexOrThrow("quarantined")) == 1,
            retryCount = getInt(getColumnIndexOrThrow("retry_count")),
            createdAtMs = getLong(getColumnIndexOrThrow("created_at_ms"))
        )
    }

    companion object {
        const val DB_NAME = "background_location_tracker_managed.db"
        const val DB_VERSION = 1
        const val TABLE_SESSION = "tracking_session"
        const val TABLE_POINTS = "tracking_points"

        const val CIRCUIT_CLOSED = "CLOSED"
        const val CIRCUIT_AUTH_REFRESH_NEEDED = "AUTH_REFRESH_NEEDED"

        const val DEFAULT_DEDUPE_INTERVAL_MS = 30_000L
        const val MAX_PENDING_ROWS = 2_000
        const val MAX_QUARANTINED_ROWS = 500
        const val DEFAULT_BATCH_SIZE = 50
        const val PENDING_TTL_MS = 48L * 60L * 60L * 1000L
        const val QUARANTINED_TTL_MS = 7L * 24L * 60L * 60L * 1000L

        @Volatile
        private var instance: TrackingDatabase? = null

        fun getInstance(context: Context): TrackingDatabase {
            return instance ?: synchronized(this) {
                instance ?: TrackingDatabase(context.applicationContext).also { instance = it }
            }
        }

        internal fun resetInstanceForTesting() {
            synchronized(this) {
                instance?.close()
                instance = null
            }
        }
    }
}
