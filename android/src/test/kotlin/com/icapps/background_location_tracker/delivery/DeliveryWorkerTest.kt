package com.icapps.background_location_tracker.delivery

import android.content.Context
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker
import androidx.work.testing.TestListenableWorkerBuilder
import com.icapps.background_location_tracker.flutter.DeliveryResult
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class DeliveryWorkerTest {

    private lateinit var context: Context
    private lateinit var store: PendingDeliveryStore

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        store = PendingDeliveryStore.getInstance(context)
        store.clearAll()
        DeliveryWorker.resetTestHooks()
    }

    @After
    fun tearDown() {
        DeliveryWorker.resetTestHooks()
        store.clearAll()
    }

    @Test
    fun `acks delete rows, nacks increment attempts, engine unavailable returns retry without nack`() = runBlocking {
        val now = 1_700_000_000_000L
        DeliveryWorker.clockMs = { now }
        val r1 = store.insertValues(captureSeq = 1L, lat = 28.6, lon = 77.2, timestampMs = now, nowMs = now)
        val r2 = store.insertValues(captureSeq = 2L, lat = 28.7, lon = 77.3, timestampMs = now + 10_000L, nowMs = now)

        DeliveryWorker.deliverHandler = { _, row ->
            if (row.id == r1) DeliveryResult.ACKED else DeliveryResult.NACKED
        }
        val worker1 = TestListenableWorkerBuilder<DeliveryWorker>(context).build()
        assertEquals(ListenableWorker.Result.success(), worker1.doWork())
        assertEquals(1, store.count())
        assertEquals(1, store.getOldest(10).first().attempts)

        // Engine unavailable returns Result.retry() and does NOT increment attempts on r2
        DeliveryWorker.deliverHandler = { _, _ -> DeliveryResult.ENGINE_UNAVAILABLE }
        val worker2 = TestListenableWorkerBuilder<DeliveryWorker>(context).build()
        assertEquals(ListenableWorker.Result.retry(), worker2.doWork())
        assertEquals(1, store.getOldest(10).first().attempts)
        assertEquals(r2, store.getOldest(10).first().id)
    }
}
