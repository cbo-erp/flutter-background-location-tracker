package com.icapps.background_location_tracker.managed

import android.content.Context
import android.location.Location
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import com.icapps.background_location_tracker.service.LocationUpdatesService
import kotlinx.coroutines.runBlocking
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
class CutoffAndWatchdogTest {

    private lateinit var context: Context
    private lateinit var db: TrackingDatabase

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        val config = Configuration.Builder()
            .setExecutor(SynchronousExecutor())
            .build()
        WorkManagerTestInitHelper.initializeTestWorkManager(context, config)
        TrackingDatabase.resetInstanceForTesting()
        context.deleteDatabase(TrackingDatabase.DB_NAME)
        db = TrackingDatabase.getInstance(context)
        TrackingWatchdogWorker.resetTestHooks()
        LocationUpdatesService.isRunning.set(true)
    }

    @After
    fun tearDown() {
        TrackingWatchdogWorker.resetTestHooks()
        TrackingDatabase.resetInstanceForTesting()
        context.deleteDatabase(TrackingDatabase.DB_NAME)
        LocationUpdatesService.isRunning.set(false)
    }

    @Test
    fun schedulesPreCutoff2340AndHardCutoff235515InIst() {
        val morningIst = ShiftTimeUtil.epochAtTime("2026-11-29", "Asia/Kolkata", 10, 0, 0)!!
        val preDelay = ShiftTimeUtil.millisUntilPreCutoff(morningIst, "2026-11-29", "Asia/Kolkata")
        val hardDelay = ShiftTimeUtil.millisUntilHardCutoff(morningIst, "2026-11-29", "Asia/Kolkata")

        // 10:00:00 -> 23:40:00 = 13h 40m = 49,200,000 ms
        assertEquals((13 * 3600L + 40 * 60L) * 1000L, preDelay)
        // 10:00:00 -> 23:55:15 = 13h 55m 15s = 50,115,000 ms
        assertEquals((13 * 3600L + 55 * 60L + 15L) * 1000L, hardDelay)

        CutoffWorker.schedule(context, "2026-11-29", "Asia/Kolkata", nowMs = morningIst)
        val wm = WorkManager.getInstance(context)
        val preInfos = wm.getWorkInfosForUniqueWork(CutoffWorker.PRE_FLUSH_WORK_NAME).get()
        val hardInfos = wm.getWorkInfosForUniqueWork(CutoffWorker.HARD_STOP_WORK_NAME).get()
        assertEquals(1, preInfos.size)
        assertEquals(WorkInfo.State.ENQUEUED, preInfos[0].state)
        assertEquals(1, hardInfos.size)
        assertEquals(WorkInfo.State.ENQUEUED, hardInfos[0].state)

        // Starting after 23:40 skips pre-cutoff flush but still schedules hard stop
        val lateIst = ShiftTimeUtil.epochAtTime("2026-11-29", "Asia/Kolkata", 23, 45, 0)!!
        assertNull(ShiftTimeUtil.millisUntilPreCutoff(lateIst, "2026-11-29", "Asia/Kolkata"))
        assertEquals((10 * 60L + 15L) * 1000L, ShiftTimeUtil.millisUntilHardCutoff(lateIst, "2026-11-29", "Asia/Kolkata"))
    }

    @Test
    fun watchdogSkipsStationaryFallbackFixUnder10MetersAndAcceptsMovedFix() = runBlocking {
        val t0 = ShiftTimeUtil.epochAtTime("2026-11-29", "Asia/Kolkata", 11, 0, 0)!!
        db.upsertSession(
            TrackingSession(
                isActive = true,
                empId = "E1",
                routePlanId = "RP1",
                attendanceId = "ATT1",
                punchDateYmd = "2026-11-29",
                timezoneId = "Asia/Kolkata",
                intervalMs = 5 * 60_000L,
                lastCapturedMs = 0L,
                lastSyncedMs = t0,
                syncCircuitState = TrackingDatabase.CIRCUIT_CLOSED,
                lastError = null,
                stopReason = null,
                updatedAtMs = t0
            )
        )
        db.insertPoint("RP1", "ATT1", 28.613900, 77.209000, t0, nowMs = t0)

        // 25 minutes later (stale > 20 min)
        val tStale = t0 + 25 * 60_000L
        var flpReregistered = 0
        var recoveryNotified = 0
        LocationUpdatesService.isRunning.set(false)

        TrackingWatchdogWorker.clockMs = { tStale }
        TrackingWatchdogWorker.reregisterFlpHandler = { _, _ -> flpReregistered++ }
        TrackingWatchdogWorker.enqueueSyncHandler = { _, _ -> }
        TrackingWatchdogWorker.recoveryNotificationHandler = { _, _ -> recoveryNotified++ }
        // Stationary fix (~2m away) -> should NOT be inserted
        TrackingWatchdogWorker.balancedLocationFetcher = {
            Location("fused").apply {
                latitude = 28.613915
                longitude = 77.209000
                accuracy = 15f
                time = tStale
            }
        }

        val worker1 = TestListenableWorkerBuilder<TrackingWatchdogWorker>(context).build()
        worker1.doWork()
        assertEquals(1, flpReregistered)
        assertEquals(1, recoveryNotified)
        assertEquals(1, db.countPending())

        // Moved fix (~150m away) -> SHOULD be inserted
        TrackingWatchdogWorker.balancedLocationFetcher = {
            Location("fused").apply {
                latitude = 28.615200
                longitude = 77.209000
                accuracy = 20f
                time = tStale + 60_000L
            }
        }
        val worker2 = TestListenableWorkerBuilder<TrackingWatchdogWorker>(context).build()
        worker2.doWork()
        assertEquals(2, db.countPending())
    }

    @Test
    fun watchdogScalesStaleThresholdForLongIntervals() = runBlocking {
        // 30-minute interval -> threshold should be 60 minutes, so 25 minutes is NOT stale
        assertEquals(60L * 60_000L, TrackingWatchdogWorker.computeStaleThresholdMs(30L * 60_000L))
        assertEquals(20L * 60_000L, TrackingWatchdogWorker.computeStaleThresholdMs(5L * 60_000L))

        val t0 = ShiftTimeUtil.epochAtTime("2026-11-29", "Asia/Kolkata", 11, 0, 0)!!
        db.upsertSession(
            TrackingSession(
                isActive = true,
                empId = "E1",
                routePlanId = "RP1",
                attendanceId = "ATT1",
                punchDateYmd = "2026-11-29",
                timezoneId = "Asia/Kolkata",
                intervalMs = 30 * 60_000L,
                lastCapturedMs = t0,
                lastSyncedMs = t0,
                syncCircuitState = TrackingDatabase.CIRCUIT_CLOSED,
                lastError = null,
                stopReason = null,
                updatedAtMs = t0
            )
        )
        var flpReregistered = 0
        TrackingWatchdogWorker.clockMs = { t0 + 25 * 60_000L }
        TrackingWatchdogWorker.reregisterFlpHandler = { _, _ -> flpReregistered++ }
        TrackingWatchdogWorker.enqueueSyncHandler = { _, _ -> }
        TrackingWatchdogWorker.recoveryNotificationHandler = { _, _ -> }

        val worker = TestListenableWorkerBuilder<TrackingWatchdogWorker>(context).build()
        worker.doWork()
        assertEquals(0, flpReregistered)
    }
}
