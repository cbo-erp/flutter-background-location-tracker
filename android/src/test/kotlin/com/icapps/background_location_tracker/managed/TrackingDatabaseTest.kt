package com.icapps.background_location_tracker.managed

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class TrackingDatabaseTest {

    private lateinit var context: Context
    private lateinit var db: TrackingDatabase

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        TrackingDatabase.resetInstanceForTesting()
        context.deleteDatabase(TrackingDatabase.DB_NAME)
        db = TrackingDatabase.getInstance(context)
    }

    @After
    fun tearDown() {
        TrackingDatabase.resetInstanceForTesting()
        context.deleteDatabase(TrackingDatabase.DB_NAME)
    }

    @Test
    fun walSessionCrudAndInactiveTransition() {
        val now = 1_700_000_000_000L
        db.upsertSession(
            TrackingSession(
                isActive = true,
                empId = "E1",
                routePlanId = "RP1",
                attendanceId = "ATT1",
                punchDateYmd = "2026-11-29",
                timezoneId = "Asia/Kolkata",
                intervalMs = 300_000L,
                lastCapturedMs = 0L,
                lastSyncedMs = 0L,
                syncCircuitState = TrackingDatabase.CIRCUIT_CLOSED,
                lastError = null,
                stopReason = null,
                updatedAtMs = now
            )
        )

        val session = db.getSession()
        assertNotNull(session)
        assertTrue(session!!.isActive)
        assertEquals("RP1", session.routePlanId)
        assertEquals(300_000L, session.intervalMs)

        db.updateIntervalMs(600_000L, now + 1000)
        db.updateSyncCircuit(TrackingDatabase.CIRCUIT_AUTH_REFRESH_NEEDED, "HTTP 401", now + 2000)
        db.markSessionInactive("SHIFT_CUTOFF", now + 3000)

        val updated = db.getSession()!!
        assertFalse(updated.isActive)
        assertEquals(600_000L, updated.intervalMs)
        assertEquals(TrackingDatabase.CIRCUIT_AUTH_REFRESH_NEEDED, updated.syncCircuitState)
        assertEquals("HTTP 401", updated.lastError)
        assertEquals("SHIFT_CUTOFF", updated.stopReason)
    }

    @Test
    fun dedupeWithin30sConflictIgnoreAndEmptyTableSessionCheck() {
        val base = 1_700_000_000_000L
        db.upsertSession(
            TrackingSession(
                isActive = true,
                empId = "E1",
                routePlanId = "RP1",
                attendanceId = "ATT1",
                punchDateYmd = "2026-11-29",
                timezoneId = "Asia/Kolkata",
                intervalMs = 300_000L,
                lastCapturedMs = 0L,
                lastSyncedMs = 0L,
                syncCircuitState = TrackingDatabase.CIRCUIT_CLOSED,
                lastError = null,
                stopReason = null,
                updatedAtMs = base
            )
        )

        assertEquals(
            InsertResult.INSERTED,
            db.insertPoint("RP1", "ATT1", 28.61, 77.20, base, nowMs = base)
        )
        // Within 30s -> skipped
        assertEquals(
            InsertResult.SKIPPED_DUPLICATE_INTERVAL,
            db.insertPoint("RP1", "ATT1", 28.62, 77.21, base + 29_999L, nowMs = base + 29_999L)
        )
        // Exact timestamp across different shift -> CONFLICT_IGNORE
        assertEquals(
            InsertResult.SKIPPED_CONFLICT,
            db.insertPoint("RP2", "ATT2", 28.62, 77.21, base, nowMs = base)
        )
        // Delete synced point, then test dedupe still respects session.lastCapturedMs
        val batch = db.nextPendingBatch(50)!!
        db.deletePointsByIds(batch.ids)
        assertEquals(0, db.countPending())

        assertEquals(
            InsertResult.SKIPPED_DUPLICATE_INTERVAL,
            db.insertPoint("RP1", "ATT1", 28.63, 77.22, base + 15_000L, nowMs = base + 15_000L)
        )
        // At 30s delta -> accepted
        assertEquals(
            InsertResult.INSERTED,
            db.insertPoint("RP1", "ATT1", 28.63, 77.22, base + 30_000L, nowMs = base + 30_000L)
        )
    }

    @Test
    fun enforces2000PendingRowFifoCap() {
        val base = 1_700_000_000_000L
        val total = 2_015
        for (i in 0 until total) {
            val ts = base + i * 60_000L
            assertEquals(
                InsertResult.INSERTED,
                db.insertPoint("RP1", "ATT1", 28.0 + i * 0.0001, 77.0, ts, nowMs = ts)
            )
        }
        assertEquals(TrackingDatabase.MAX_PENDING_ROWS, db.countPending())
        val firstBatch = db.nextPendingBatch(1)!!
        // Oldest 15 rows (indices 0..14) must have been evicted
        assertEquals(base + 15 * 60_000L, firstBatch.points.first().capturedAtMs)
    }

    @Test
    fun groupsByShiftSupportsExcludeGroupsImmediateDeleteAndQuarantinePruning() {
        val base = 1_700_000_000_000L
        db.insertPoint("RP_OLD", "ATT_OLD", 28.1, 77.1, base, nowMs = base)
        db.insertPoint("RP_OLD", "ATT_OLD", 28.2, 77.2, base + 60_000L, nowMs = base + 60_000L)
        db.insertPoint("RP_NEW", "ATT_NEW", 28.3, 77.3, base + 120_000L, nowMs = base + 120_000L)

        // Oldest shift returned first
        val oldBatch = db.nextPendingBatch(50)!!
        assertEquals("RP_OLD", oldBatch.routePlanId)
        assertEquals(2, oldBatch.points.size)

        // Excluding RP_OLD yields RP_NEW
        val newBatch = db.nextPendingBatch(50, excludeGroups = setOf("RP_OLD" to "ATT_OLD"))!!
        assertEquals("RP_NEW", newBatch.routePlanId)
        assertEquals(1, newBatch.points.size)

        // Immediate ACK delete on RP_NEW
        assertEquals(1, db.deletePointsByIds(newBatch.ids))
        assertEquals(2, db.countPending())

        // Quarantine RP_OLD after 3 retries
        db.incrementRetryOrQuarantine(oldBatch.ids, maxRetries = 3)
        assertEquals(2, db.countPending())
        assertEquals(0, db.countQuarantined())
        db.incrementRetryOrQuarantine(oldBatch.ids, maxRetries = 3)
        assertEquals(2, db.countPending())
        db.incrementRetryOrQuarantine(oldBatch.ids, maxRetries = 3)
        assertEquals(0, db.countPending())
        assertEquals(2, db.countQuarantined())
        assertNull(db.nextPendingBatch(50))

        // Insert a fresh pending row to test 48h pending vs 7d quarantined pruning
        val pendingTs = base + 240_000L
        db.insertPoint("RP_P", "ATT_P", 28.4, 77.4, pendingTs, nowMs = pendingTs)

        // At +49 hours: pending row pruned, quarantined rows remain
        val at49h = pendingTs + 49L * 60L * 60L * 1000L
        db.pruneExpired(at49h)
        assertEquals(0, db.countPending())
        assertEquals(2, db.countQuarantined())

        // At +8 days: quarantined rows pruned
        val at8d = base + 8L * 24L * 60L * 60L * 1000L
        db.pruneExpired(at8d)
        assertEquals(0, db.countQuarantined())
    }
}
