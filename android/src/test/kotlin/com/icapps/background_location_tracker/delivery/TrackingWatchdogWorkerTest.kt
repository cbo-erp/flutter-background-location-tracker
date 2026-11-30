package com.icapps.background_location_tracker.delivery

import android.content.Context
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker
import androidx.work.testing.TestListenableWorkerBuilder
import com.icapps.background_location_tracker.utils.SharedPrefsUtil
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class TrackingWatchdogWorkerTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        TrackingWatchdogWorker.resetTestHooks()
        SharedPrefsUtil.saveIsTracking(context, true)
    }

    @After
    fun tearDown() {
        TrackingWatchdogWorker.resetTestHooks()
        SharedPrefsUtil.saveIsTracking(context, false)
    }

    @Test
    fun `watchdog stops tracking when location permission is revoked`() = runBlocking {
        TrackingWatchdogWorker.permissionChecker = { false }
        var stopped = false
        TrackingWatchdogWorker.stopCaptureHandler = { stopped = true }

        val worker = TestListenableWorkerBuilder<TrackingWatchdogWorker>(context).build()
        assertEquals(ListenableWorker.Result.success(), worker.doWork())
        assertTrue(stopped)
    }

    @Test
    fun `watchdog notifies recovery when FGS is stopped while permission granted`() = runBlocking {
        val now = 1_700_000_000_000L
        TrackingWatchdogWorker.clockMs = { now }
        TrackingWatchdogWorker.permissionChecker = { true }
        var notified = false
        TrackingWatchdogWorker.recoveryNotificationHandler = { _, _ -> notified = true }
        TrackingWatchdogWorker.reregisterFlpHandler = {}
        TrackingWatchdogWorker.balancedLocationFetcher = { null }

        val worker = TestListenableWorkerBuilder<TrackingWatchdogWorker>(context).build()
        assertEquals(ListenableWorker.Result.success(), worker.doWork())
        assertTrue(notified)

        notified = false
        SharedPrefsUtil.saveIsTracking(context, false)
        val worker2 = TestListenableWorkerBuilder<TrackingWatchdogWorker>(context).build()
        assertEquals(ListenableWorker.Result.success(), worker2.doWork())
        assertFalse(notified)
    }
}
