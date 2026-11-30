package com.icapps.background_location_tracker.service

import android.Manifest
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Location
import android.os.Binder
import android.os.Build
import android.os.IBinder
import androidx.core.content.ContextCompat
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.icapps.background_location_tracker.delivery.LocationUpdateReceiver
import com.icapps.background_location_tracker.delivery.PendingDeliveryStore
import com.icapps.background_location_tracker.delivery.TrackingWatchdogWorker
import com.icapps.background_location_tracker.flutter.FlutterBackgroundManager
import com.icapps.background_location_tracker.utils.Logger
import com.icapps.background_location_tracker.utils.NotificationUtil
import com.icapps.background_location_tracker.utils.SharedPrefsUtil
import java.util.concurrent.atomic.AtomicBoolean

internal class LocationUpdatesService : Service() {
    private val binder: IBinder = LocalBinder()
    private var location: Location? = null

    override fun onCreate() {
        Logger.debug(TAG, "ON CREATE SERVICE")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Logger.debug(TAG, "Service onStartCommand")

        val startedFromNotification = intent?.getBooleanExtra(
            EXTRA_STARTED_FROM_NOTIFICATION,
            false
        ) ?: false
        if (startedFromNotification) {
            stopCaptureInternal(applicationContext, clearPending = false)
            FlutterBackgroundManager.forceCleanup()
            stopSelf()
            return START_NOT_STICKY
        }

        val launchedAsForeground = intent?.getBooleanExtra(EXTRA_FOREGROUND_START, false) ?: false
        val validSession = SharedPrefsUtil.isTracking(this)
        val hasPermission = hasLocationPermission(this)

        if (!validSession || !hasPermission) {
            Logger.warning(
                TAG,
                "Stopping service: validSession=$validSession hasPermission=$hasPermission"
            )
            if (launchedAsForeground) {
                runCatching { NotificationUtil.startForeground(this, location) }
            }
            isRunning.set(false)
            stopForegroundCompat()
            stopSelf()
            return START_NOT_STICKY
        }

        if (!promoteToForeground()) {
            stopSelf()
            return START_NOT_STICKY
        }

        registerFlpPendingIntent(applicationContext)
        return START_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        Logger.debug(TAG, "onTaskRemoved")
    }

    override fun onLowMemory() {
        super.onLowMemory()
        Logger.warning(TAG, "onLowMemory")
    }

    @Deprecated("Deprecated in API 35; kept for API 34 compatibility")
    override fun onTimeout(startId: Int) {
        handleForegroundTimeout("FGS_TIMEOUT")
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        handleForegroundTimeout("FGS_TIMEOUT")
    }

    private fun handleForegroundTimeout(reason: String) {
        Logger.warning(TAG, "Foreground service timeout triggered: $reason")
        isRunning.set(false)
        NotificationUtil.showTrackingRecoveryNotification(applicationContext, reason)
        stopForegroundCompat()
        stopSelf()
    }

    override fun onBind(intent: Intent): IBinder {
        Logger.debug(TAG, "OnBind")
        return binder
    }

    override fun onRebind(intent: Intent) {
        Logger.debug(TAG, "OnRebind")
        super.onRebind(intent)
    }

    override fun onUnbind(intent: Intent): Boolean {
        Logger.debug(TAG, "Last client unbound from service")
        return true
    }

    override fun onDestroy() {
        Logger.debug(TAG, "Destroy")
        isRunning.set(false)
        if (!SharedPrefsUtil.isTracking(this)) {
            FlutterBackgroundManager.forceCleanup()
        }
        super.onDestroy()
    }

    private fun promoteToForeground(): Boolean {
        return try {
            NotificationUtil.startForeground(this, location)
            isRunning.set(true)
            true
        } catch (e: Exception) {
            Logger.error(TAG, "Failed to promote LocationUpdatesService to foreground: ${e.message}")
            isRunning.set(false)
            NotificationUtil.showTrackingRecoveryNotification(applicationContext, "FGS_START_BLOCKED")
            false
        }
    }

    private fun stopForegroundCompat() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
    }

    inner class LocalBinder : Binder() {
        val service: LocationUpdatesService
            get() = this@LocationUpdatesService
    }

    companion object {
        private const val PACKAGE_NAME = "com.icapps.background_location_tracker"
        private val TAG = LocationUpdatesService::class.java.simpleName
        private const val FLP_PENDING_INTENT_REQUEST_CODE = 4201

        const val ACTION_BROADCAST = "$PACKAGE_NAME.broadcast"
        const val EXTRA_LOCATION = "$PACKAGE_NAME.location"
        const val EXTRA_STARTED_FROM_NOTIFICATION = "$PACKAGE_NAME.started_from_notification"
        const val EXTRA_FOREGROUND_START = "$PACKAGE_NAME.foreground_start"

        val isRunning = AtomicBoolean(false)

        internal fun hasLocationPermission(ctx: Context): Boolean {
            val fineGranted = ContextCompat.checkSelfPermission(
                ctx,
                Manifest.permission.ACCESS_FINE_LOCATION
            ) == PackageManager.PERMISSION_GRANTED
            val coarseGranted = ContextCompat.checkSelfPermission(
                ctx,
                Manifest.permission.ACCESS_COARSE_LOCATION
            ) == PackageManager.PERMISSION_GRANTED
            return fineGranted || coarseGranted
        }

        internal fun buildFlpPendingIntent(context: Context): PendingIntent {
            val appCtx = context.applicationContext
            val intent = Intent(appCtx, LocationUpdateReceiver::class.java)
            var flags = PendingIntent.FLAG_UPDATE_CURRENT
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                flags = flags or PendingIntent.FLAG_MUTABLE
            }
            return PendingIntent.getBroadcast(appCtx, FLP_PENDING_INTENT_REQUEST_CODE, intent, flags)
        }

        fun registerFlpPendingIntent(context: Context) {
            val appCtx = context.applicationContext
            if (!hasLocationPermission(appCtx)) return
            val interval = SharedPrefsUtil.trackingInterval(appCtx).coerceAtLeast(1_000L)
            val distanceFilter = SharedPrefsUtil.distanceFilter(appCtx)
            val request = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, interval)
                .setWaitForAccurateLocation(false)
                .setMinUpdateIntervalMillis(interval / 2)
                .setMaxUpdateDelayMillis(interval)
                .setMinUpdateDistanceMeters(distanceFilter)
                .build()
            try {
                LocationServices.getFusedLocationProviderClient(appCtx)
                    .requestLocationUpdates(request, buildFlpPendingIntent(appCtx))
            } catch (unlikely: SecurityException) {
                Logger.error(TAG, "Lost location permission; could not register PendingIntent: $unlikely")
            }
        }

        fun removeFlpPendingIntent(context: Context) {
            val appCtx = context.applicationContext
            runCatching {
                LocationServices.getFusedLocationProviderClient(appCtx)
                    .removeLocationUpdates(buildFlpPendingIntent(appCtx))
            }.onFailure { err ->
                Logger.warning(TAG, "Failed removing FLP PendingIntent: ${err.message}")
            }
        }

        fun startService(ctx: Context): Boolean {
            val appCtx = ctx.applicationContext
            if (!hasLocationPermission(appCtx)) {
                Logger.warning(TAG, "Cannot start LocationUpdatesService: missing location permission")
                return false
            }
            SharedPrefsUtil.saveIsTracking(appCtx, true)
            val intent = Intent(appCtx, LocationUpdatesService::class.java).apply {
                putExtra(EXTRA_FOREGROUND_START, true)
            }
            ContextCompat.startForegroundService(appCtx, intent)
            return true
        }

        fun stopCaptureInternal(ctx: Context, clearPending: Boolean = false) {
            val appCtx = ctx.applicationContext
            SharedPrefsUtil.saveIsTracking(appCtx, false)
            removeFlpPendingIntent(appCtx)
            TrackingWatchdogWorker.cancel(appCtx)
            NotificationUtil.cancelTrackingNotification(appCtx)
            if (clearPending) {
                PendingDeliveryStore.getInstance(appCtx).clearAll()
            }
            isRunning.set(false)
            runCatching {
                appCtx.stopService(Intent(appCtx, LocationUpdatesService::class.java))
            }
        }

        fun stopService(ctx: Context, clearPending: Boolean = false) {
            stopCaptureInternal(ctx, clearPending)
        }
    }
}
