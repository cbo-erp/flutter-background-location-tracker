package com.icapps.background_location_tracker.managed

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
        val db = TrackingDatabase.getInstance(applicationContext)
        val session = db.getSession()

        if (session == null || !session.isActive) {
            cancel(applicationContext)
            return Result.success()
        }

        if (ShiftTimeUtil.isPastHardCutoff(nowMs, session.punchDateYmd, session.timezoneId)) {
            stopCaptureHandler(applicationContext, "SHIFT_CUTOFF")
            cancel(applicationContext)
            return Result.success()
        }

        if (db.countPending() > 0 &&
            session.syncCircuitState != TrackingDatabase.CIRCUIT_AUTH_REFRESH_NEEDED
        ) {
            enqueueSyncHandler(applicationContext, false)
        }

        // Decoupled FGS check: never attempt background startForegroundService() from WorkManager on API 31+.
        if (!LocationUpdatesService.isRunning.get()) {
            recoveryNotificationHandler(applicationContext, "WATCHDOG_FGS_STOPPED")
        }

        // Dynamic staleness threshold scales with server-configured interval (2..60 min).
        val staleThresholdMs = computeStaleThresholdMs(session.intervalMs)
        val captureIsStale = session.lastCapturedMs == 0L || (nowMs - session.lastCapturedMs) > staleThresholdMs

        if (captureIsStale) {
            reregisterFlpHandler(applicationContext, session.intervalMs)
            val fallbackFix = balancedLocationFetcher(applicationContext)
            if (fallbackFix != null) {
                val isFirstFix = session.lastCapturedMs == 0L
                if (LocationUpdateReceiver.isLocationValid(fallbackFix, isFirstFix)) {
                    val lastPoint = db.getLastPoint()
                    val isStationary = lastPoint != null &&
                        distanceMeters(
                            lastPoint.latitude,
                            lastPoint.longitude,
                            fallbackFix.latitude,
                            fallbackFix.longitude
                        ) < STATIONARY_THRESHOLD_METERS

                    if (!isStationary) {
                        val fixTimeMs = if (fallbackFix.time > 0L) fallbackFix.time else nowMs
                        val inserted = db.insertPoint(
                            routePlanId = session.routePlanId,
                            attendanceId = session.attendanceId,
                            latitude = fallbackFix.latitude,
                            longitude = fallbackFix.longitude,
                            capturedAtMs = fixTimeMs,
                            nowMs = nowMs
                        )
                        if (inserted == InsertResult.INSERTED) {
                            LocationUpdateReceiver.maybeTriggerAdaptiveSync(
                                applicationContext,
                                nowMs,
                                db,
                                enqueueSyncHandler
                            )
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
        internal var stopCaptureHandler: (Context, String) -> Unit = { ctx, reason ->
            ManagedTrackingController.stopCaptureOnly(ctx, reason)
        }

        @Volatile
        internal var enqueueSyncHandler: (Context, Boolean) -> Unit = { ctx, immediate ->
            LocationSyncWorker.enqueue(ctx, immediate)
        }

        @Volatile
        internal var reregisterFlpHandler: (Context, Long) -> Unit = { ctx, intervalMs ->
            ManagedTrackingController.registerFlpPendingIntent(ctx, intervalMs)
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
            stopCaptureHandler = { ctx, reason -> ManagedTrackingController.stopCaptureOnly(ctx, reason) }
            enqueueSyncHandler = { ctx, immediate -> LocationSyncWorker.enqueue(ctx, immediate) }
            reregisterFlpHandler = { ctx, intervalMs ->
                ManagedTrackingController.registerFlpPendingIntent(ctx, intervalMs)
            }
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
                                .addOnSuccessListener { loc ->
                                    if (cont.isActive) cont.resume(loc)
                                }
                                .addOnFailureListener {
                                    if (cont.isActive) cont.resume(null)
                                }
                                .addOnCanceledListener {
                                    if (cont.isActive) cont.resume(null)
                                }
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
            val request = PeriodicWorkRequestBuilder<TrackingWatchdogWorker>(15, TimeUnit.MINUTES)
                .build()
            runCatching {
                WorkManager.getInstance(context.applicationContext).enqueueUniquePeriodicWork(
                    UNIQUE_WORK_NAME,
                    ExistingPeriodicWorkPolicy.UPDATE,
                    request
                )
            }.onFailure { err ->
                Logger.warning(TAG, "Unable to schedule TrackingWatchdogWorker: ${err.message}")
            }
        }

        fun cancel(context: Context) {
            runCatching {
                WorkManager.getInstance(context.applicationContext).cancelUniqueWork(UNIQUE_WORK_NAME)
            }.onFailure { err ->
                Logger.warning(TAG, "Unable to cancel TrackingWatchdogWorker: ${err.message}")
            }
        }
    }
}
