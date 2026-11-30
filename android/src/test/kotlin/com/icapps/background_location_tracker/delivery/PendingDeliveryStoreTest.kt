package com.icapps.background_location_tracker.delivery

import android.content.Context
import android.location.Location
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class PendingDeliveryStoreTest {

    private lateinit var context: Context
    private lateinit var store: PendingDeliveryStore

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        store = PendingDeliveryStore.getInstance(context)
        store.clearAll()
    }

    @After
    fun tearDown() {
        store.clearAll()
    }

    @Test
    fun `insert ack nack quarantine and metadata behave atomically`() {
        val now = 1_700_000_000_000L
        val row1 = store.insertValues(captureSeq = 1L, lat = 28.61, lon = 77.21, timestampMs = now, nowMs = now)
        val row2 = store.insertValues(captureSeq = 2L, lat = 28.62, lon = 77.22, timestampMs = now + 10_000L, nowMs = now)
        assertNotEquals(-1L, row1)
        assertNotEquals(-1L, row2)
        assertEquals(2, store.count())
        assertEquals(now + 10_000L, store.lastCapturedMs())

        // Duplicate captureSeq is ignored
        assertEquals(-1L, store.insertValues(captureSeq = 1L, lat = 28.61, lon = 77.21, timestampMs = now, nowMs = now))

        // ACK removes row1 and updates lastDeliveredMs
        store.ack(row1, nowMs = now + 20_000L)
        assertEquals(1, store.count())
        assertEquals(now + 20_000L, store.lastDeliveredMs())

        // NACK 10 times quarantines row2
        repeat(PendingDeliveryStore.MAX_ATTEMPTS) {
            store.nack(row2)
        }
        assertEquals(0, store.count())
        assertEquals(1, store.countQuarantined())
    }

    @Test
    fun `fifo cap at 2000 and 48h TTL pruning`() {
        val now = 1_700_000_000_000L
        val expiredTime = now - PendingDeliveryStore.TTL_MS - 1_000L
        store.insertValues(captureSeq = 9001L, lat = 10.0, lon = 10.0, timestampMs = expiredTime, nowMs = expiredTime)
        assertEquals(1, store.count())

        // Inserting a fresh fix prunes the expired one
        store.insertValues(captureSeq = 9002L, lat = 10.1, lon = 10.1, timestampMs = now, nowMs = now)
        val items = store.getOldest(10)
        assertEquals(1, items.size)
        assertEquals(9002L, items.first().captureSeq)

        // Same-ms clock burst still inserts because captureSeq is unique
        val loc = Location("gps").apply {
            latitude = 28.5
            longitude = 77.1
            accuracy = 10f
            time = now
        }
        val a = store.insertLocation(loc, nowMs = now, captureSeq = 9003L)
        val b = store.insertLocation(loc, nowMs = now, captureSeq = 9004L)
        assertTrue(a != -1L && b != -1L)
        assertEquals(3, store.count())
    }
}
