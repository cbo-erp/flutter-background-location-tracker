package com.icapps.background_location_tracker.managed

import android.content.Context
import com.icapps.background_location_tracker.utils.Logger
import com.icapps.background_location_tracker.utils.NotificationUtil
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal data class FlushOutcome(
    val success: Boolean,
    val syncedCount: Int,
    val pendingRemaining: Int,
    val syncCircuitState: String,
    val error: String?,
    val shouldRetry: Boolean
) {
    fun toMap(): Map<String, Any?> = mapOf(
        "success" to success,
        "synced_count" to syncedCount,
        "pending_remaining" to pendingRemaining,
        "sync_circuit_state" to syncCircuitState,
        "error" to error
    )
}

internal class LocationSyncEngine(
    private val context: Context,
    private val db: TrackingDatabase = TrackingDatabase.getInstance(context),
    private val authStore: AuthStore = AuthStore(context),
    private val client: OkHttpClient = defaultOkHttpClient,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val onIntervalChanged: (Long) -> Unit = { intervalMs ->
        LocationSyncWorker.intervalChangedCallback?.invoke(context.applicationContext, intervalMs)
    },
    private val onStopCapture: (String) -> Unit = { reason ->
        LocationSyncWorker.stopCaptureCallback?.invoke(context.applicationContext, reason)
    },
    private val onAuthFailureNotification: (String) -> Unit = { shiftDate ->
        NotificationUtil.showAuthRecoveryNotification(context.applicationContext, shiftDate)
    }
) {

    suspend fun drain(timeoutMs: Long? = null): FlushOutcome {
        return if (timeoutMs != null && timeoutMs > 0L) {
            val deadlineMs = clockMs() + timeoutMs
            try {
                withTimeout(timeoutMs) {
                    syncMutex.withLock { drainLocked(deadlineMs) }
                }
            } catch (_: TimeoutCancellationException) {
                val session = db.getSession()
                FlushOutcome(
                    success = false,
                    syncedCount = 0,
                    pendingRemaining = db.countPending(),
                    syncCircuitState = session?.syncCircuitState ?: TrackingDatabase.CIRCUIT_CLOSED,
                    error = "FLUSH_TIMEOUT",
                    shouldRetry = true
                )
            }
        } else {
            syncMutex.withLock { drainLocked(null) }
        }
    }

    private suspend fun drainLocked(deadlineMs: Long?): FlushOutcome {
        var syncedCount = 0
        var shouldRetry = false
        var lastError: String? = null
        val attemptedFailedGroups = mutableSetOf<Pair<String, String>>()
        var retriedAfterFreshToken = false

        try {
            val initialSession = db.getSession()
            if (initialSession?.syncCircuitState == TrackingDatabase.CIRCUIT_AUTH_REFRESH_NEEDED) {
                return FlushOutcome(
                    success = false,
                    syncedCount = 0,
                    pendingRemaining = db.countPending(),
                    syncCircuitState = TrackingDatabase.CIRCUIT_AUTH_REFRESH_NEEDED,
                    error = initialSession.lastError ?: "AUTH_REFRESH_NEEDED",
                    shouldRetry = false
                )
            }

            if (authStore.getCredentials() == null) {
                return FlushOutcome(
                    success = false,
                    syncedCount = 0,
                    pendingRemaining = db.countPending(),
                    syncCircuitState = initialSession?.syncCircuitState ?: TrackingDatabase.CIRCUIT_CLOSED,
                    error = "NO_CREDENTIALS",
                    shouldRetry = false
                )
            }

            while (true) {
                if (deadlineMs != null && clockMs() >= deadlineMs) {
                    lastError = "FLUSH_TIMEOUT"
                    shouldRetry = true
                    break
                }

                val batch = db.nextPendingBatch(
                    limit = TrackingDatabase.DEFAULT_BATCH_SIZE,
                    excludeGroups = attemptedFailedGroups
                ) ?: break

                val creds = authStore.getCredentials()
                if (creds == null) {
                    lastError = "NO_CREDENTIALS"
                    break
                }

                val request = buildRequest(creds, batch)
                val response = try {
                    executeCall(request)
                } catch (e: IOException) {
                    Logger.warning(TAG, "Sync IO failure: ${e.message}")
                    db.incrementRetryOrQuarantine(batch.ids, MAX_RETRIES_RETRYABLE)
                    lastError = "IO_ERROR: ${e.message ?: "network error"}"
                    db.updateLastError(lastError, clockMs())
                    shouldRetry = true
                    break
                }

                val httpCode: Int
                val contentType: String
                val bodyText: String
                response.use { resp ->
                    httpCode = resp.code
                    contentType = resp.header("Content-Type").orEmpty().lowercase()
                    bodyText = resp.body?.string()?.trim().orEmpty()
                }

                when {
                    httpCode == 401 -> {
                        // Guard against race where Dart already pushed a newer token while request was in flight.
                        val latestToken = authStore.getCredentials()?.accessToken
                        if (!retriedAfterFreshToken && latestToken != null && latestToken != creds.accessToken) {
                            retriedAfterFreshToken = true
                            continue
                        }
                        lastError = "HTTP 401"
                        db.updateSyncCircuit(
                            TrackingDatabase.CIRCUIT_AUTH_REFRESH_NEEDED,
                            lastError,
                            clockMs()
                        )
                        val session = db.getSession()
                        val shiftDate = session?.punchDateYmd
                            ?: ShiftTimeUtil.currentDateYmd(clockMs(), session?.timezoneId)
                        onAuthFailureNotification(shiftDate)
                        shouldRetry = false
                        break
                    }

                    httpCode in 200..299 -> {
                        if (httpCode == 204 || bodyText.isEmpty()) {
                            db.deletePointsByIds(batch.ids)
                            syncedCount += batch.points.size
                            db.updateLastSyncedMs(clockMs(), clockMs())
                            continue
                        }

                        val json = parseJsonOrNull(bodyText)
                        if (json == null || contentType.contains("text/html")) {
                            // Protect against captive portals returning 200 OK HTML pages.
                            db.incrementRetryOrQuarantine(batch.ids, MAX_RETRIES_RETRYABLE)
                            lastError = "UNEXPECTED_NON_JSON_2XX"
                            db.updateLastError(lastError, clockMs())
                            shouldRetry = true
                            break
                        }

                        val status = json.optString("status", "").trim().uppercase()
                        if (status.isEmpty() || status == "SUCCESS") {
                            db.deletePointsByIds(batch.ids)
                            syncedCount += batch.points.size
                            db.updateLastSyncedMs(clockMs(), clockMs())
                            applyServerDirectives(json.optJSONObject("data"))
                        } else {
                            val msg = json.optString("msg", "")
                            val msgLower = msg.lowercase()
                            when {
                                isLegacyAckMessage(msgLower) -> {
                                    db.deletePointsByIds(batch.ids)
                                    syncedCount += batch.points.size
                                    db.updateLastSyncedMs(clockMs(), clockMs())
                                }

                                isShiftEndedMessage(msgLower) -> {
                                    db.deletePointsByIds(batch.ids)
                                    val session = db.getSession()
                                    if (session != null &&
                                        session.isActive &&
                                        session.routePlanId == batch.routePlanId &&
                                        session.attendanceId == batch.attendanceId
                                    ) {
                                        onStopCapture("SERVER_SHIFT_ENDED")
                                    }
                                }

                                isRetryableServerMessage(msgLower) -> {
                                    db.incrementRetryOrQuarantine(batch.ids, MAX_RETRIES_RETRYABLE)
                                    lastError = "SERVER_CONFIG_NOT_FOUND"
                                    db.updateLastError(lastError, clockMs())
                                    shouldRetry = true
                                    break
                                }

                                else -> {
                                    db.incrementRetryOrQuarantine(batch.ids, MAX_RETRIES_NON_RETRYABLE)
                                    lastError = "SERVER_FAILED: $msg"
                                    db.updateLastError(lastError, clockMs())
                                    attemptedFailedGroups.add(batch.routePlanId to batch.attendanceId)
                                    shouldRetry = true
                                }
                            }
                        }
                    }

                    httpCode == 429 || httpCode in 500..599 -> {
                        db.incrementRetryOrQuarantine(batch.ids, MAX_RETRIES_RETRYABLE)
                        lastError = "HTTP $httpCode"
                        db.updateLastError(lastError, clockMs())
                        shouldRetry = true
                        break
                    }

                    else -> {
                        // Other 4xx (400, 403, 404, 422, etc.): quarantine after 3 attempts; keep draining other shifts.
                        db.incrementRetryOrQuarantine(batch.ids, MAX_RETRIES_NON_RETRYABLE)
                        lastError = "HTTP $httpCode"
                        db.updateLastError(lastError, clockMs())
                        attemptedFailedGroups.add(batch.routePlanId to batch.attendanceId)
                        shouldRetry = true
                    }
                }
            }
        } finally {
            db.pruneExpired(clockMs())
        }

        val finalSession = db.getSession()
        val pendingRemaining = db.countPending()
        val circuitState = finalSession?.syncCircuitState ?: TrackingDatabase.CIRCUIT_CLOSED
        val ok = lastError == null && circuitState != TrackingDatabase.CIRCUIT_AUTH_REFRESH_NEEDED
        return FlushOutcome(
            success = ok,
            syncedCount = syncedCount,
            pendingRemaining = pendingRemaining,
            syncCircuitState = circuitState,
            error = lastError,
            shouldRetry = shouldRetry
        )
    }

    private fun applyServerDirectives(data: JSONObject?) {
        if (data == null) return
        if (data.has("interval_in_minutes") && !data.isNull("interval_in_minutes")) {
            val rawMinutes = data.optInt("interval_in_minutes", -1)
            if (rawMinutes > 0) {
                val clampedMinutes = rawMinutes.coerceIn(MIN_INTERVAL_MINUTES, MAX_INTERVAL_MINUTES)
                val newIntervalMs = clampedMinutes * 60_000L
                val session = db.getSession()
                if (session != null && session.intervalMs != newIntervalMs) {
                    db.updateIntervalMs(newIntervalMs, clockMs())
                    onIntervalChanged(newIntervalMs)
                }
            }
        }
        if (data.has("tracking_active") && !data.isNull("tracking_active")) {
            if (!data.optBoolean("tracking_active", true)) {
                onStopCapture("SERVER_TRACKING_DISABLED")
            }
        }
    }

    private fun buildRequest(creds: StoredCredentials, batch: PointBatch): Request {
        val locationsJson = JSONArray()
        for (point in batch.points) {
            locationsJson.put(
                JSONObject().apply {
                    put("latitude", point.latitude)
                    put("longitude", point.longitude)
                    put("captured_at_ms", point.capturedAtMs)
                }
            )
        }
        val payload = JSONObject().apply {
            put("route_plan_id", batch.routePlanId)
            put("attendance_id", batch.attendanceId)
            put("locations", locationsJson)
        }

        val builder = Request.Builder()
            .url(creds.fullUrl())
            .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))

        creds.headers.forEach { (key, value) ->
            if (creds.accessToken.isNotBlank() && key.equals("authorization", ignoreCase = true)) {
                return@forEach
            }
            builder.header(key, value)
        }
        if (creds.accessToken.isNotBlank()) {
            builder.header("Authorization", "Bearer ${creds.accessToken}")
        }
        return builder.build()
    }

    private suspend fun executeCall(request: Request): Response {
        return suspendCancellableCoroutine { cont ->
            val call = client.newCall(request)
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (cont.isActive) {
                        cont.resumeWithException(e)
                    }
                }

                override fun onResponse(call: Call, response: Response) {
                    if (cont.isActive) {
                        cont.resume(response)
                    } else {
                        response.close()
                    }
                }
            })
        }
    }

    private fun parseJsonOrNull(body: String): JSONObject? {
        if (!body.startsWith("{")) return null
        return try {
            JSONObject(body)
        } catch (_: Exception) {
            null
        }
    }

    private fun isLegacyAckMessage(msgLower: String): Boolean {
        return msgLower.contains("no locations to save after filtering") ||
            msgLower.contains("duplicate locations received")
    }

    private fun isShiftEndedMessage(msgLower: String): Boolean {
        return msgLower.contains("no active route plan") ||
            msgLower.contains("route plan id mismatch") ||
            msgLower.contains("already punched out") ||
            msgLower.contains("tracking is disabled")
    }

    private fun isRetryableServerMessage(msgLower: String): Boolean {
        return msgLower.contains("no location tracking configuration found")
    }

    companion object {
        private const val TAG = "LocationSyncEngine"
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        const val MIN_INTERVAL_MINUTES = 2
        const val MAX_INTERVAL_MINUTES = 60
        const val MAX_RETRIES_RETRYABLE = 10
        const val MAX_RETRIES_NON_RETRYABLE = 3

        internal val syncMutex = Mutex()

        internal val defaultOkHttpClient: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(15, TimeUnit.SECONDS)
                .writeTimeout(15, TimeUnit.SECONDS)
                .build()
        }
    }
}
