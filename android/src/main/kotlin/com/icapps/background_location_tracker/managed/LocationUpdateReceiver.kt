package com.icapps.background_location_tracker.managed

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.location.Location
import androidx.core.location.LocationCompat
import com.google.android.gms.location.LocationResult
import com.icapps.background_location_tracker.utils.Logger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean

internal class LocationUpdateReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        if (intent == null) return
        val locationResult = LocationResult.extractResult(intent) ?: return
        val locations = locationResult.locations
        if (locations.isEmpty()) return

        val appContext = context.applicationContext
        val pendingResult = goAsync()
        val finished = AtomicBoolean(false)
        fun finishOnce() {
            if (finished.compareAndSet(false, true)) {
                pendingResult.finish()
            }
        }

        receiverScope.launch {
            try {
                withTimeoutOrNull(RECEIVER_TIMEOUT_MS) {
                    processLocations(appContext, locations)
                }
            } catch (e: Exception) {
                Logger.error(TAG, "Error processing FLP location batch: ${e.message}")
            } finally {
                finishOnce()
            }
        }
    }

    companion object {
        private const val TAG = "LocationUpdateReceiver"
        private const val RECEIVER_TIMEOUT_MS = 8_000L

        const val FIRST_FIX_MAX_ACCURACY_METERS = 250f
        const val NORMAL_MAX_ACCURACY_METERS = 100f
        const val ADAPTIVE_PENDING_THRESHOLD = 3
        const val ADAPTIVE_AGE_THRESHOLD_MS = 10L * 60_000L

        private val receiverScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        internal fun isLocationValid(location: Location, isFirstFix: Boolean): Boolean {
            if (LocationCompat.isMock(location)) return false
            val lat = location.latitude
            val lon = location.longitude
            if (!lat.isFinite() || !lon.isFinite()) return false
            if (lat == 0.0 && lon == 0.0) return false
            if (lat < -90.0 || lat > 90.0 || lon < -180.0 || lon > 180.0) return false
            if (!location.hasAccuracy() || !location.accuracy.isFinite() || location.accuracy <= 0f) {
                return false
            }
            val maxAccuracy = if (isFirstFix) FIRST_FIX_MAX_ACCURACY_METERS else NORMAL_MAX_ACCURACY_METERS
            if (location.accuracy > maxAccuracy) return false
            return true
        }

        internal fun processLocations(
            context: Context,
            locations: List<Location>,
            nowMs: Long = System.currentTimeMillis(),
            db: TrackingDatabase = TrackingDatabase.getInstance(context),
            onStopCapture: (Context, String) -> Unit = { ctx, reason ->
                ManagedTrackingController.stopCaptureOnly(ctx, reason)
            },
            onEnqueueSync: (Context, Boolean) -> Unit = { ctx, immediate ->
                LocationSyncWorker.enqueue(ctx, immediate)
            }
        ): Int {
            val session = db.getSession() ?: return 0
            if (!session.isActive) return 0

            if (ShiftTimeUtil.isPastHardCutoff(nowMs, session.punchDateYmd, session.timezoneId)) {
                Logger.debug(TAG, "Past hard cutoff; stopping capture without saving post-cutoff fixes")
                onStopCapture(context, "SHIFT_CUTOFF")
                return 0
            }

            var currentLastCapturedMs = session.lastCapturedMs
            var insertedCount = 0

            val sorted = locations.sortedBy { it.time }
            for (loc in sorted) {
                val fixTimeMs = if (loc.time > 0L) loc.time else nowMs
                if (ShiftTimeUtil.isPastHardCutoff(fixTimeMs, session.punchDateYmd, session.timezoneId)) {
                    onStopCapture(context, "SHIFT_CUTOFF")
                    break
                }
                val isFirstFix = currentLastCapturedMs == 0L
                if (!isLocationValid(loc, isFirstFix)) continue

                val insertResult = db.insertPoint(
                    routePlanId = session.routePlanId,
                    attendanceId = session.attendanceId,
                    latitude = loc.latitude,
                    longitude = loc.longitude,
                    capturedAtMs = fixTimeMs,
                    nowMs = nowMs
                )
                if (insertResult == InsertResult.INSERTED) {
                    insertedCount++
                    if (fixTimeMs > currentLastCapturedMs) {
                        currentLastCapturedMs = fixTimeMs
                    }
                }
            }

            if (insertedCount > 0) {
                maybeTriggerAdaptiveSync(context, nowMs, db, onEnqueueSync)
            }
            return insertedCount
        }

        internal fun maybeTriggerAdaptiveSync(
            context: Context,
            nowMs: Long,
            db: TrackingDatabase,
            onEnqueueSync: (Context, Boolean) -> Unit = { ctx, immediate ->
                LocationSyncWorker.enqueue(ctx, immediate)
            }
        ): Boolean {
            val session = db.getSession() ?: return false
            if (session.syncCircuitState == TrackingDatabase.CIRCUIT_AUTH_REFRESH_NEEDED) {
                return false
            }
            val pendingCount = db.countPending()
            if (pendingCount <= 0) return false

            val oldestCreatedMs = db.oldestPendingCreatedAtMs()
            val oldestAgeMs = if (oldestCreatedMs != null) nowMs - oldestCreatedMs else 0L
            val isFirstSync = session.lastSyncedMs == 0L

            if (isFirstSync || pendingCount >= ADAPTIVE_PENDING_THRESHOLD || oldestAgeMs >= ADAPTIVE_AGE_THRESHOLD_MS) {
                onEnqueueSync(context, isFirstSync)
                return true
            }
            return false
        }
    }
}
