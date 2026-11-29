package com.icapps.background_location_tracker.managed

import android.content.Context
import android.location.Location
import androidx.core.location.LocationCompat
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class LocationUpdateReceiverTest {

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

    private fun seedSession(
        punchDateYmd: String = "2026-11-29",
        lastCapturedMs: Long = 0L,
        lastSyncedMs: Long = 0L
    ) {
        db.upsertSession(
            TrackingSession(
                isActive = true,
                empId = "E1",
                routePlanId = "RP1",
                attendanceId = "ATT1",
                punchDateYmd = punchDateYmd,
                timezoneId = "Asia/Kolkata",
                intervalMs = 5 * 60_000L,
                lastCapturedMs = lastCapturedMs,
                lastSyncedMs = lastSyncedMs,
                syncCircuitState = TrackingDatabase.CIRCUIT_CLOSED,
                lastError = null,
                stopReason = null,
                updatedAtMs = 1_700_000_000_000L
            )
        )
    }

    private fun makeLocation(
        lat: Double,
        lon: Double,
        accuracy: Float?,
        timeMs: Long,
        mock: Boolean = false
    ): Location {
        return Location("gps").apply {
            latitude = lat
            longitude = lon
            time = timeMs
            if (accuracy != null) {
                this.accuracy = accuracy
            }
            if (mock) {
                LocationCompat.setMock(this, true)
            }
        }
    }

    @Test
    fun rejectsMockZeroAccuracyNonFiniteZeroZeroAndPoorAccuracyFixes() {
        val t0 = ShiftTimeUtil.epochAtTime("2026-11-29", "Asia/Kolkata", 10, 0, 0)!!
        seedSession(punchDateYmd = "2026-11-29", lastCapturedMs = 0L, lastSyncedMs = t0)

        val fixes = listOf(
            makeLocation(28.61, 77.20, 15f, t0, mock = true), // mock -> rejected
            makeLocation(Double.NaN, 77.20, 15f, t0 + 60_000L), // non-finite -> rejected
            makeLocation(0.0, 0.0, 10f, t0 + 120_000L), // (0,0) -> rejected
            makeLocation(28.61, 77.20, null, t0 + 180_000L), // missing accuracy -> rejected
            makeLocation(28.61, 77.20, 0f, t0 + 240_000L), // zero accuracy -> rejected
            makeLocation(28.61, 77.20, 300f, t0 + 300_000L), // > 250m on first fix -> rejected
            makeLocation(28.61, 77.20, 200f, t0 + 360_000L), // <= 250m first fix -> ACCEPTED
            makeLocation(28.62, 77.21, 150f, t0 + 420_000L), // > 100m after first fix -> rejected
            makeLocation(28.63, 77.22, 50f, t0 + 480_000L) // <= 100m -> ACCEPTED
        )

        var enqueueCalls = 0
        val inserted = LocationUpdateReceiver.processLocations(
            context = context,
            locations = fixes,
            nowMs = t0 + 480_000L,
            db = db,
            onStopCapture = { _, _ -> },
            onEnqueueSync = { _, _ -> enqueueCalls++ }
        )

        assertEquals(2, inserted)
        assertEquals(2, db.countPending())
        // 2 points < 3 and age < 10 min and lastSyncedMs != 0 -> no enqueue yet
        assertEquals(0, enqueueCalls)

        // Third point triggers adaptive enqueue
        val thirdInserted = LocationUpdateReceiver.processLocations(
            context = context,
            locations = listOf(makeLocation(28.64, 77.23, 25f, t0 + 540_000L)),
            nowMs = t0 + 540_000L,
            db = db,
            onStopCapture = { _, _ -> },
            onEnqueueSync = { _, _ -> enqueueCalls++ }
        )
        assertEquals(1, thirdInserted)
        assertEquals(1, enqueueCalls)
    }

    @Test
    fun stopsWithoutSavingWhenPastHardCutoff() {
        val postCutoff = ShiftTimeUtil.epochAtTime("2026-11-29", "Asia/Kolkata", 23, 56, 0)!!
        seedSession(punchDateYmd = "2026-11-29")

        var stoppedReason: String? = null
        val inserted = LocationUpdateReceiver.processLocations(
            context = context,
            locations = listOf(makeLocation(28.61, 77.20, 10f, postCutoff)),
            nowMs = postCutoff,
            db = db,
            onStopCapture = { _, reason -> stoppedReason = reason },
            onEnqueueSync = { _, _ -> }
        )

        assertEquals(0, inserted)
        assertEquals(0, db.countPending())
        assertEquals("SHIFT_CUTOFF", stoppedReason)
    }

    @Test
    fun firstFixWithZeroLastSyncedTriggersImmediateSync() {
        val t0 = ShiftTimeUtil.epochAtTime("2026-11-29", "Asia/Kolkata", 9, 0, 0)!!
        seedSession(punchDateYmd = "2026-11-29", lastCapturedMs = 0L, lastSyncedMs = 0L)

        var enqueueImmediate: Boolean? = null
        val inserted = LocationUpdateReceiver.processLocations(
            context = context,
            locations = listOf(makeLocation(28.61, 77.20, 20f, t0)),
            nowMs = t0,
            db = db,
            onStopCapture = { _, _ -> },
            onEnqueueSync = { _, immediate -> enqueueImmediate = immediate }
        )
        assertEquals(1, inserted)
        assertTrue(enqueueImmediate == true)
    }
}
