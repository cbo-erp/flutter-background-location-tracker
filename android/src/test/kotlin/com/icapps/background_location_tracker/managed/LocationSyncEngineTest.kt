package com.icapps.background_location_tracker.managed

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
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
class LocationSyncEngineTest {

    private lateinit var context: Context
    private lateinit var db: TrackingDatabase
    private lateinit var authStore: AuthStore
    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        TrackingDatabase.resetInstanceForTesting()
        context.deleteDatabase(TrackingDatabase.DB_NAME)
        db = TrackingDatabase.getInstance(context)
        authStore = AuthStore(context)
        authStore.clear()
        server = MockWebServer()
        server.start()
        authStore.syncCredentials(
            accessToken = "token-1",
            baseUrl = server.url("/").toString(),
            endpointPath = "/api/locations",
            empId = "EMP1"
        )
    }

    @After
    fun tearDown() {
        server.shutdown()
        TrackingDatabase.resetInstanceForTesting()
        context.deleteDatabase(TrackingDatabase.DB_NAME)
        authStore.clear()
    }

    private fun seedActiveSession(now: Long = 1_700_000_000_000L) {
        db.upsertSession(
            TrackingSession(
                isActive = true,
                empId = "EMP1",
                routePlanId = "RP1",
                attendanceId = "ATT1",
                punchDateYmd = "2026-11-29",
                timezoneId = "Asia/Kolkata",
                intervalMs = 5 * 60_000L,
                lastCapturedMs = 0L,
                lastSyncedMs = 0L,
                syncCircuitState = TrackingDatabase.CIRCUIT_CLOSED,
                lastError = null,
                stopReason = null,
                updatedAtMs = now
            )
        )
    }

    @Test
    fun successDeletesBatchClampsInterval2To60AndStopsWhenTrackingActiveFalse() = runBlocking {
        val now = 1_700_000_000_000L
        seedActiveSession(now)
        db.insertPoint("RP1", "ATT1", 28.61, 77.20, now, nowMs = now)
        db.insertPoint("RP1", "ATT1", 28.62, 77.21, now + 60_000L, nowMs = now + 60_000L)

        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "application/json")
                .setBody("""{"status":"SUCCESS","msg":"Saved","data":{"interval_in_minutes":1,"tracking_active":false}}""")
        )

        var newIntervalMs: Long? = null
        var stopReason: String? = null
        val engine = LocationSyncEngine(
            context = context,
            db = db,
            authStore = authStore,
            clockMs = { now + 120_000L },
            onIntervalChanged = { newIntervalMs = it },
            onStopCapture = { stopReason = it }
        )

        val result = engine.drain()
        assertTrue(result.success)
        assertEquals(2, result.syncedCount)
        assertEquals(0, db.countPending())
        // Clamped 1 -> 2 minutes (120_000 ms)
        assertEquals(2 * 60_000L, newIntervalMs)
        assertEquals(2 * 60_000L, db.getSession()!!.intervalMs)
        assertEquals("SERVER_TRACKING_DISABLED", stopReason)

        val recorded = server.takeRequest()
        assertEquals("Bearer token-1", recorded.getHeader("Authorization"))
        assertEquals("/api/locations", recorded.path)

        // Upper clamp check: 120 -> 60 minutes
        db.insertPoint("RP1", "ATT1", 28.63, 77.22, now + 180_000L, nowMs = now + 180_000L)
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "application/json")
                .setBody("""{"status":"SUCCESS","msg":"Saved","data":{"interval_in_minutes":120}}""")
        )
        engine.drain()
        assertEquals(60 * 60_000L, newIntervalMs)
    }

    @Test
    fun empty200WithBlankTokenAcksAndHtmlCaptivePortalRetries() = runBlocking {
        val now = 1_700_000_000_000L
        seedActiveSession(now)
        authStore.syncCredentials(
            accessToken = "",
            baseUrl = server.url("/").toString(),
            endpointPath = ""
        )
        db.insertPoint("RP1", "ATT1", 28.61, 77.20, now, nowMs = now)

        // First: captive portal HTML 200 should NOT delete rows
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "text/html")
                .setBody("<html><body>Login Required</body></html>")
        )
        val engine = LocationSyncEngine(context = context, db = db, authStore = authStore, clockMs = { now + 60_000L })
        val portalResult = engine.drain()
        assertFalse(portalResult.success)
        assertTrue(portalResult.shouldRetry)
        assertEquals(1, db.countPending())

        // Second: empty 200 (like webhook.site) deletes rows & omits Authorization header
        server.enqueue(MockResponse().setResponseCode(200).setBody(""))
        val ackResult = engine.drain()
        assertTrue(ackResult.success)
        assertEquals(0, db.countPending())
        val req1 = server.takeRequest()
        val req2 = server.takeRequest()
        assertNull(req1.getHeader("Authorization"))
        assertNull(req2.getHeader("Authorization"))
    }

    @Test
    fun handlesLegacyFilteredDuplicateAndShiftEndedMessages() = runBlocking {
        val now = 1_700_000_000_000L
        seedActiveSession(now)
        db.insertPoint("RP1", "ATT1", 28.61, 77.20, now, nowMs = now)

        var stopReason: String? = null
        val engine = LocationSyncEngine(
            context = context,
            db = db,
            authStore = authStore,
            clockMs = { now + 120_000L },
            onStopCapture = { stopReason = it }
        )

        // Legacy filtered ACK -> deletes rows, keeps tracking
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"status":"FAILED","msg":"No locations to save after filtering"}""")
        )
        val res1 = engine.drain()
        assertTrue(res1.success)
        assertEquals(0, db.countPending())
        assertNull(stopReason)

        // Legacy shift ended -> deletes rows and stops capture
        db.insertPoint("RP1", "ATT1", 28.62, 77.21, now + 60_000L, nowMs = now + 60_000L)
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"status":"FAILED","msg":"Already punched out for today"}""")
        )
        engine.drain()
        assertEquals(0, db.countPending())
        assertEquals("SERVER_SHIFT_ENDED", stopReason)
    }

    @Test
    fun http401TripsCircuitBreakerWithoutDeletingRowsAndPreventsRetries() = runBlocking {
        val now = 1_700_000_000_000L
        seedActiveSession(now)
        db.insertPoint("RP1", "ATT1", 28.61, 77.20, now, nowMs = now)

        server.enqueue(MockResponse().setResponseCode(401))
        var notifiedDate: String? = null
        val engine = LocationSyncEngine(
            context = context,
            db = db,
            authStore = authStore,
            clockMs = { now + 60_000L },
            onAuthFailureNotification = { notifiedDate = it }
        )

        val result = engine.drain()
        assertFalse(result.success)
        assertFalse(result.shouldRetry)
        assertEquals(TrackingDatabase.CIRCUIT_AUTH_REFRESH_NEEDED, result.syncCircuitState)
        assertEquals(1, db.countPending())
        assertEquals("2026-11-29", notifiedDate)

        // Subsequent drain while circuit is open does not hit server
        val second = engine.drain()
        assertFalse(second.shouldRetry)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun http500RetriesAndHttp422QuarantinesAfter3WhileContinuingNextShift() = runBlocking {
        val now = 1_700_000_000_000L
        seedActiveSession(now)
        db.insertPoint("RP_BAD", "ATT_BAD", 28.61, 77.20, now, nowMs = now)
        db.insertPoint("RP_GOOD", "ATT_GOOD", 28.62, 77.21, now + 60_000L, nowMs = now + 60_000L)

        val engine = LocationSyncEngine(
            context = context,
            db = db,
            authStore = authStore,
            clockMs = { now + 120_000L }
        )

        // Pass 1: RP_BAD -> 422 (retry 1, NOT quarantined yet, excluded for rest of pass), RP_GOOD -> 200 SUCCESS!
        server.enqueue(MockResponse().setResponseCode(422).setBody("""{"status":"FAILED","msg":"invalid"}"""))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"status":"SUCCESS","msg":"ok"}"""))
        val pass1 = engine.drain()
        assertTrue(pass1.shouldRetry)
        assertEquals(1, pass1.syncedCount)
        assertEquals(1, db.countPending())
        assertEquals(0, db.countQuarantined())

        // Pass 2 & Pass 3: RP_BAD gets 422 twice more -> quarantined after 3rd attempt
        server.enqueue(MockResponse().setResponseCode(422))
        engine.drain()
        assertEquals(1, db.countPending())
        assertEquals(0, db.countQuarantined())

        server.enqueue(MockResponse().setResponseCode(422))
        engine.drain()
        assertEquals(0, db.countPending())
        assertEquals(1, db.countQuarantined())

        // HTTP 500 on new point increments retry without immediate quarantine
        db.insertPoint("RP_500", "ATT_500", 28.63, 77.22, now + 180_000L, nowMs = now + 180_000L)
        server.enqueue(MockResponse().setResponseCode(500))
        val res500 = engine.drain()
        assertFalse(res500.success)
        assertTrue(res500.shouldRetry)
        assertEquals(1, db.countPending())
        assertEquals(1, db.countQuarantined())
    }
}
