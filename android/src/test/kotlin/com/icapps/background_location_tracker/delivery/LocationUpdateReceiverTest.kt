package com.icapps.background_location_tracker.delivery

import android.content.Context
import android.location.Location
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.icapps.background_location_tracker.utils.SharedPrefsUtil
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class LocationUpdateReceiverTest {

    private lateinit var context: Context
    private lateinit var store: PendingDeliveryStore

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        store = PendingDeliveryStore.getInstance(context)
        store.clearAll()
        SharedPrefsUtil.saveIsTracking(context, true)
        SharedPrefsUtil.saveTrackingInterval(context, 10_000L)
        SharedPrefsUtil.saveMaxAccuracyMeters(context, 100f)
    }

    @After
    fun tearDown() {
        SharedPrefsUtil.saveIsTracking(context, false)
        store.clearAll()
    }

    @Test
    fun `valid and mock fixes are persisted with isMock flag while invalid fixes are dropped`() {
        val baseTime = 1_700_000_000_000L
        val invalidZero = Location("gps").apply {
            latitude = 0.0
            longitude = 0.0
            accuracy = 10f
            time = baseTime
        }
        val poorAccuracy = Location("gps").apply {
            latitude = 28.61
            longitude = 77.21
            accuracy = 500f
            time = baseTime + 5_000L
        }
        val validFix = Location("gps").apply {
            latitude = 28.62
            longitude = 77.22
            accuracy = 15f
            time = baseTime + 10_000L
        }
        val mockFix = Location("gps").apply {
            latitude = 28.63
            longitude = 77.23
            accuracy = 12f
            time = baseTime + 20_000L
            isMock = true
        }

        var enqueued = 0
        val inserted = LocationUpdateReceiver.processLocations(
            context = context,
            locations = listOf(invalidZero, poorAccuracy, validFix, mockFix),
            nowMs = baseTime + 20_000L,
            store = store,
            onEnqueueDelivery = { enqueued++ },
            hasPermission = { true }
        )

        assertEquals(2, inserted)
        assertEquals(1, enqueued)
        val rows = store.getOldest(10)
        assertEquals(2, rows.size)
        assertEquals(false, rows[0].isMock)
        assertEquals(true, rows[1].isMock)
    }

    @Test
    fun `revoked permission stops capture without inserting`() {
        var stopped = false
        val loc = Location("gps").apply {
            latitude = 28.62
            longitude = 77.22
            accuracy = 10f
            time = System.currentTimeMillis()
        }
        val inserted = LocationUpdateReceiver.processLocations(
            context = context,
            locations = listOf(loc),
            nowMs = System.currentTimeMillis(),
            store = store,
            onStopCapture = { stopped = true },
            onEnqueueDelivery = {},
            hasPermission = { false }
        )
        assertTrue(stopped)
        assertEquals(0, inserted)
    }
}
