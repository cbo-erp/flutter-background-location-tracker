package com.icapps.background_location_tracker.managed

import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class BootCompletedReceiverTest {

    private lateinit var context: Context
    private lateinit var db: TrackingDatabase

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        TrackingDatabase.resetInstanceForTesting()
        context.deleteDatabase(TrackingDatabase.DB_NAME)
        db = TrackingDatabase.getInstance(context)
        BootCompletedReceiver.resetTestHooks()
    }

    @After
    fun tearDown() {
        BootCompletedReceiver.resetTestHooks()
        TrackingDatabase.resetInstanceForTesting()
        context.deleteDatabase(TrackingDatabase.DB_NAME)
    }

    private fun seedActiveSession(punchDateYmd: String) {
        db.upsertSession(
            TrackingSession(
                isActive = true,
                empId = "E1",
                routePlanId = "RP1",
                attendanceId = "ATT1",
                punchDateYmd = punchDateYmd,
                timezoneId = "Asia/Kolkata",
                intervalMs = 5 * 60_000L,
                lastCapturedMs = 0L,
                lastSyncedMs = 0L,
                syncCircuitState = TrackingDatabase.CIRCUIT_CLOSED,
                lastError = null,
                stopReason = null,
                updatedAtMs = 1_700_000_000_000L
            )
        )
    }

    @Test
    fun spoofedActionIsIgnored() {
        assertFalse(BootCompletedReceiver.isAllowedAction("android.intent.action.LOCKED_BOOT_COMPLETED"))
        assertFalse(BootCompletedReceiver.isAllowedAction("com.evil.SPOOFED_ACTION"))
        assertTrue(BootCompletedReceiver.isAllowedAction(Intent.ACTION_BOOT_COMPLETED))
        assertTrue(BootCompletedReceiver.isAllowedAction(Intent.ACTION_MY_PACKAGE_REPLACED))

        seedActiveSession("2026-11-29")
        var flpCalled = false
        BootCompletedReceiver.flpRegistrar = { _, _ -> flpCalled = true }

        val now = ShiftTimeUtil.epochAtTime("2026-11-29", "Asia/Kolkata", 10, 0, 0)!!
        BootCompletedReceiver.handleBoot(context, "com.evil.SPOOFED_ACTION", nowMs = now)
        assertFalse(flpCalled)
    }

    @Test
    fun priorDaySessionIsClearedWithoutDeletingPendingPoints() {
        seedActiveSession("2026-11-28")
        val yesterdayTs = ShiftTimeUtil.epochAtTime("2026-11-28", "Asia/Kolkata", 18, 0, 0)!!
        db.insertPoint("RP1", "ATT1", 28.61, 77.20, yesterdayTs, nowMs = yesterdayTs)

        var stopReason: String? = null
        BootCompletedReceiver.stopCaptureHandler = { _, reason ->
            stopReason = reason
            db.markSessionInactive(reason)
        }

        val todayMorning = ShiftTimeUtil.epochAtTime("2026-11-29", "Asia/Kolkata", 8, 0, 0)!!
        BootCompletedReceiver.handleBoot(context, Intent.ACTION_BOOT_COMPLETED, nowMs = todayMorning)

        assertEquals("BOOT_STALE_SESSION", stopReason)
        assertFalse(db.getSession()!!.isActive)
        // Pending rows from yesterday remain queued for sync drain
        assertEquals(1, db.countPending())
    }

    @Test
    fun activeSameDaySessionHandlesApi35FgsExceptionGracefullyWithRecoveryNotification() {
        seedActiveSession("2026-11-29")
        val todayMorning = ShiftTimeUtil.epochAtTime("2026-11-29", "Asia/Kolkata", 10, 0, 0)!!

        var flpInterval: Long? = null
        var workersScheduled = false
        var recoveryReason: String? = null

        BootCompletedReceiver.flpRegistrar = { _, interval -> flpInterval = interval }
        BootCompletedReceiver.workerScheduler = { _, _, _, _ -> workersScheduled = true }
        BootCompletedReceiver.fgsStarter = {
            throw SecurityException("Simulated Android 15 ForegroundServiceStartNotAllowedException")
        }
        BootCompletedReceiver.recoveryNotifier = { _, reason -> recoveryReason = reason }

        BootCompletedReceiver.handleBoot(context, Intent.ACTION_BOOT_COMPLETED, nowMs = todayMorning)

        assertEquals(5 * 60_000L, flpInterval)
        assertTrue(workersScheduled)
        assertEquals("BOOT_RECOVERY", recoveryReason)
    }

    @Test
    fun activeSameDaySessionWithPermittedFgsDoesNotPostRecoveryNotification() {
        seedActiveSession("2026-11-29")
        val todayMorning = ShiftTimeUtil.epochAtTime("2026-11-29", "Asia/Kolkata", 10, 0, 0)!!

        var recoveryReason: String? = null
        BootCompletedReceiver.flpRegistrar = { _, _ -> }
        BootCompletedReceiver.workerScheduler = { _, _, _, _ -> }
        BootCompletedReceiver.fgsStarter = { true }
        BootCompletedReceiver.recoveryNotifier = { _, reason -> recoveryReason = reason }

        BootCompletedReceiver.handleBoot(context, Intent.ACTION_MY_PACKAGE_REPLACED, nowMs = todayMorning)
        assertNull(recoveryReason)
    }
}
