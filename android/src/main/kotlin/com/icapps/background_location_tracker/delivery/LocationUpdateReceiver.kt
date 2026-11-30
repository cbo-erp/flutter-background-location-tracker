package com.icapps.background_location_tracker.delivery

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.location.Location
import com.google.android.gms.location.LocationResult
import com.icapps.background_location_tracker.service.LocationUpdatesService
import com.icapps.background_location_tracker.utils.Logger
import com.icapps.background_location_tracker.utils.SharedPrefsUtil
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

        private val receiverScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        internal fun isLocationValid(
            location: Location,
            isFirstFix: Boolean,
            configuredMaxAccuracy: Float = SharedPrefsUtil.DEFAULT_MAX_ACCURACY_METERS
        ): Boolean {
            val lat = location.latitude
            val lon = location.longitude
            if (!lat.isFinite() || !lon.isFinite()) return false
            if (lat == 0.0 && lon == 0.0) return false
            if (lat < -90.0 || lat > 90.0 || lon < -180.0 || lon > 180.0) return false
            if (!location.hasAccuracy() || !location.accuracy.isFinite() || location.accuracy <= 0f) {
                return false
            }
            val limit = if (isFirstFix) maxOf(FIRST_FIX_MAX_ACCURACY_METERS, configuredMaxAccuracy) else configuredMaxAccuracy
            return location.accuracy <= limit
        }

        internal fun processLocations(
            context: Context,
            locations: List<Location>,
            nowMs: Long = System.currentTimeMillis(),
            store: PendingDeliveryStore = PendingDeliveryStore.getInstance(context),
            onStopCapture: (Context) -> Unit = { ctx ->
                LocationUpdatesService.stopCaptureInternal(ctx, clearPending = false)
            },
            onEnqueueDelivery: (Context) -> Unit = { ctx ->
                DeliveryWorker.enqueue(ctx, immediate = true)
            },
            hasPermission: (Context) -> Boolean = { ctx ->
                LocationUpdatesService.hasLocationPermission(ctx)
            }
        ): Int {
            if (!SharedPrefsUtil.isTracking(context)) return 0

            if (!hasPermission(context)) {
                Logger.warning(TAG, "Location permission revoked; stopping capture")
                onStopCapture(context)
                return 0
            }

            val maxAccuracy = SharedPrefsUtil.maxAccuracyMeters(context)
            val minDedupeIntervalMs = (SharedPrefsUtil.trackingInterval(context) / 2L).coerceAtLeast(1_000L)
            var lastCapturedMs = store.lastCapturedMs()
            var insertedCount = 0

            val sorted = locations.sortedBy { it.time }
            for (loc in sorted) {
                val fixTimeMs = if (loc.time > 0L) loc.time else nowMs
                val isFirstFix = lastCapturedMs == 0L
                if (!isLocationValid(loc, isFirstFix, maxAccuracy)) continue

                if (lastCapturedMs > 0L && fixTimeMs >= lastCapturedMs && (fixTimeMs - lastCapturedMs) < minDedupeIntervalMs) {
                    continue
                }

                val rowId = store.insertLocation(loc, nowMs = nowMs)
                if (rowId != -1L) {
                    insertedCount++
                    if (fixTimeMs > lastCapturedMs) {
                        lastCapturedMs = fixTimeMs
                    }
                }
            }

            if (insertedCount > 0 || store.count() > 0) {
                onEnqueueDelivery(context)
            }
            return insertedCount
        }
    }
}
