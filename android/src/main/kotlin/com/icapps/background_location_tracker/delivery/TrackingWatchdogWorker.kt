package com.icapps.background_location_tracker.delivery

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import androidx.core.content.ContextCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.android.gms.tasks.CancellationTokenSource
import com.icapps.background_location_tracker.service.LocationUpdatesService
import com.icapps.background_location_tracker.utils.Logger
import com.icapps.background_location_tracker.utils.NotificationUtil
import com.icapps.background_location_tracker.utils.SharedPrefsUtil
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

internal class TrackingWatchdogWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val nowMs = clockMs()
        val store = PendingDeliveryStore.getInstance(applicationContext)

        if (!SharedPrefsUtil.isTracking(applicationContext)) {
            if (store.count() > 0) {
                enqueueDeliveryHandler(applicationContext)
            }
            cancel(applicationContext)
            return Result.success()
        }

        if (!permissionChecker(applicationContext)) {
            Logger.warning(TAG, "Location permission revoked; stopping tracking")
            stopCaptureHandler(applicationContext)
            cancel(applicationContext)
            return Result.success()
        }

        if (store.count() > 0) {
            enqueueDeliveryHandler(applicationContext)
        }

        if (!LocationUpdatesService.isRunning.get()) {
            recoveryNotificationHandler(applicationContext, "WATCHDOG_FGS_STOPPED")
        } else if (!NotificationUtil.isTrackingNotificationActive(applicationContext)) {
            NotificationUtil.showNotification(applicationContext, null)
        }

        val intervalMs = SharedPrefsUtil.trackingInterval(applicationContext)
        val lastCapturedMs = store.lastCapturedMs()
        val staleThresholdMs = computeStaleThresholdMs(intervalMs)
        val captureIsStale = lastCapturedMs == 0L || (nowMs - lastCapturedMs) > staleThresholdMs

        if (captureIsStale) {
            reregisterFlpHandler(applicationContext)
            val fallbackFix = balancedLocationFetcher(applicationContext)
            if (fallbackFix != null) {
                val isFirstFix = lastCapturedMs == 0L
                val maxAcc = SharedPrefsUtil.maxAccuracyMeters(applicationContext)
                if (LocationUpdateReceiver.isLocationValid(fallbackFix, isFirstFix, maxAcc)) {
                    val lastPoint = store.getOldest(1).lastOrNull()
                    val isStationary = lastPoint != null &&
                        distanceMeters(
                            lastPoint.lat,
                            lastPoint.lon,
                            fallbackFix.latitude,
                            fallbackFix.longitude
                        ) < STATIONARY_THRESHOLD_METERS

                    if (!isStationary) {
                        val rowId = store.insertLocation(fallbackFix, nowMs = nowMs)
                        if (rowId != -1L) {
                            enqueueDeliveryHandler(applicationContext)
                        }
                    }
                }
            }
        }

        return Result.success()
    }

    companion object {
        private const val TAG = "TrackingWatchdogWorker"
        const val UNIQUE_WORK_NAME = "blt_tracking_watchdog"
        const val MIN_STALE_THRESHOLD_MS = 20L * 60_000L
        const val STATIONARY_THRESHOLD_METERS = 10f
        private const val FALLBACK_TIMEOUT_MS = 10_000L

        @Volatile
        internal var clockMs: () -> Long = { System.currentTimeMillis() }

        @Volatile
        internal var permissionChecker: (Context) -> Boolean = { ctx ->
            LocationUpdatesService.hasLocationPermission(ctx)
        }

        @Volatile
        internal var stopCaptureHandler: (Context) -> Unit = { ctx ->
            LocationUpdatesService.stopCaptureInternal(ctx, clearPending = false)
        }

        @Volatile
        internal var enqueueDeliveryHandler: (Context) -> Unit = { ctx ->
            DeliveryWorker.enqueue(ctx, immediate = false)
        }

        @Volatile
        internal var reregisterFlpHandler: (Context) -> Unit = { ctx ->
            LocationUpdatesService.registerFlpPendingIntent(ctx)
        }

        @Volatile
        internal var recoveryNotificationHandler: (Context, String) -> Unit = { ctx, reason ->
            NotificationUtil.showTrackingRecoveryNotification(ctx, reason)
        }

        @Volatile
        internal var balancedLocationFetcher: suspend (Context) -> Location? = { ctx ->
            fetchBalancedLocation(ctx)
        }

        internal fun resetTestHooks() {
            clockMs = { System.currentTimeMillis() }
            permissionChecker = { ctx -> LocationUpdatesService.hasLocationPermission(ctx) }
            stopCaptureHandler = { ctx -> LocationUpdatesService.stopCaptureInternal(ctx, clearPending = false) }
            enqueueDeliveryHandler = { ctx -> DeliveryWorker.enqueue(ctx, immediate = false) }
            reregisterFlpHandler = { ctx -> LocationUpdatesService.registerFlpPendingIntent(ctx) }
            recoveryNotificationHandler = { ctx, reason ->
                NotificationUtil.showTrackingRecoveryNotification(ctx, reason)
            }
            balancedLocationFetcher = { ctx -> fetchBalancedLocation(ctx) }
        }

        internal fun computeStaleThresholdMs(intervalMs: Long): Long {
            return maxOf(MIN_STALE_THRESHOLD_MS, intervalMs * 2L)
        }

        internal fun distanceMeters(
            lat1: Double,
            lon1: Double,
            lat2: Double,
            lon2: Double
        ): Float {
            val results = FloatArray(1)
            Location.distanceBetween(lat1, lon1, lat2, lon2, results)
            return results[0]
        }

        private suspend fun fetchBalancedLocation(context: Context): Location? {
            val fineGranted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.ACCESS_FINE_LOCATION
            ) == PackageManager.PERMISSION_GRANTED
            val coarseGranted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.ACCESS_COARSE_LOCATION
            ) == PackageManager.PERMISSION_GRANTED
            if (!fineGranted && !coarseGranted) return null

            val client = LocationServices.getFusedLocationProviderClient(context)
            val cts = CancellationTokenSource()
            return try {
                withTimeoutOrNull(FALLBACK_TIMEOUT_MS) {
                    suspendCancellableCoroutine<Location?> { cont ->
                        cont.invokeOnCancellation { cts.cancel() }
                        try {
                            client.getCurrentLocation(Priority.PRIORITY_BALANCED_POWER_ACCURACY, cts.token)
                                .addOnSuccessListener { loc -> if (cont.isActive) cont.resume(loc) }
                                .addOnFailureListener { if (cont.isActive) cont.resume(null) }
                                .addOnCanceledListener { if (cont.isActive) cont.resume(null) }
                        } catch (_: SecurityException) {
                            if (cont.isActive) cont.resume(null)
                        }
                    }
                }
            } finally {
                cts.cancel()
            }
        }

        fun schedule(context: Context) {
            runCatching {
                val request = PeriodicWorkRequestBuilder<TrackingWatchdogWorker>(
                    15L,
                    TimeUnit.MINUTES
                ).build()
                WorkManager.getInstance(context.applicationContext)
                    .enqueueUniquePeriodicWork(
                        UNIQUE_WORK_NAME,
                        ExistingPeriodicWorkPolicy.KEEP,
                        request
                    )
            }.onFailure { err ->
                Logger.warning(TAG, "Unable to schedule TrackingWatchdogWorker: ${err.message}")
            }
        }

        fun cancel(context: Context) {
            runCatching {
                WorkManager.getInstance(context.applicationContext)
                    .cancelUniqueWork(UNIQUE_WORK_NAME)
            }.onFailure { err ->
                Logger.warning(TAG, "Unable to cancel TrackingWatchdogWorker: ${err.message}")
            }
        }
    }
}
