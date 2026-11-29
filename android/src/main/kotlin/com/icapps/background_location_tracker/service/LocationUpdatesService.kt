package com.icapps.background_location_tracker.service

import android.Manifest
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Location
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.os.Looper
import androidx.core.content.ContextCompat
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.icapps.background_location_tracker.flutter.FlutterBackgroundManager
import com.icapps.background_location_tracker.utils.ActiveTrackingMode
import com.icapps.background_location_tracker.utils.Logger
import com.icapps.background_location_tracker.utils.NotificationUtil
import com.icapps.background_location_tracker.utils.SharedPrefsUtil
import java.util.concurrent.atomic.AtomicBoolean

internal class LocationUpdatesService : Service() {
    private val binder: IBinder = LocalBinder()

    private var locationRequest: LocationRequest? = null
    private var fusedLocationClient: FusedLocationProviderClient? = null
    private var locationCallback: LocationCallback? = null
    private var location: Location? = null
    private var currentMode: ActiveTrackingMode = ActiveTrackingMode.NONE
    private var legacyUpdatesRequested = false

    override fun onCreate() {
        Logger.debug(TAG, "ON CREATE SERVICE")
        fusedLocationClient = LocationServices.getFusedLocationProviderClient(this)
        locationCallback = object : LocationCallback() {
            override fun onLocationResult(locationResult: LocationResult) {
                super.onLocationResult(locationResult)
                onNewLocation(locationResult.lastLocation)
            }
        }
        createLocationRequest()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Logger.debug(TAG, "Service onStartCommand")

        val startedFromNotification = intent?.getBooleanExtra(
            EXTRA_STARTED_FROM_NOTIFICATION,
            false
        ) ?: false
        if (startedFromNotification) {
            val activeMode = SharedPrefsUtil.getActiveMode(this)
            if (activeMode == ActiveTrackingMode.MANAGED) {
                managedNotificationCancelHandler?.invoke(applicationContext)
            } else {
                stopLegacyTrackingInternal()
            }
            stopSelf()
            return START_NOT_STICKY
        }

        val launchedAsForeground = intent?.getBooleanExtra(EXTRA_FOREGROUND_START, false) ?: false
        val requestedMode = intent?.getStringExtra(EXTRA_MODE)?.let {
            runCatching { ActiveTrackingMode.valueOf(it) }.getOrNull()
        } ?: SharedPrefsUtil.getActiveMode(this)

        val validSession = isModeSessionValid(requestedMode)
        val hasPermission = hasLocationPermissionForMode(this, requestedMode)

        if (!validSession || !hasPermission) {
            Logger.warning(
                TAG,
                "Stopping service: mode=$requestedMode validSession=$validSession hasPermission=$hasPermission"
            )
            if (launchedAsForeground) {
                // Satisfy Android's startForegroundService() contract before immediately stopping.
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

        currentMode = requestedMode
        if (requestedMode == ActiveTrackingMode.LEGACY) {
            createLocationRequest()
            requestLegacyLocationUpdates()
        } else {
            removeLegacyLocationUpdates()
        }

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
        removeLegacyLocationUpdates()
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
        Logger.debug(TAG, "Destroy (mode=$currentMode)")
        isRunning.set(false)
        removeLegacyLocationUpdates()
        if (currentMode == ActiveTrackingMode.LEGACY) {
            FlutterBackgroundManager.forceCleanup()
        }
        super.onDestroy()
    }

    fun startTracking() {
        startService(applicationContext, ActiveTrackingMode.LEGACY)
    }

    fun stopTracking() {
        stopLegacyTrackingInternal()
        stopSelf()
    }

    private fun isModeSessionValid(mode: ActiveTrackingMode): Boolean {
        return when (mode) {
            ActiveTrackingMode.LEGACY -> SharedPrefsUtil.isTracking(this)
            ActiveTrackingMode.MANAGED -> managedSessionValidator?.invoke(applicationContext) ?: false
            ActiveTrackingMode.NONE -> false
        }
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

    private fun requestLegacyLocationUpdates() {
        if (legacyUpdatesRequested) return
        val request = locationRequest ?: return
        val callback = locationCallback ?: return
        try {
            fusedLocationClient?.requestLocationUpdates(
                request,
                callback,
                Looper.getMainLooper()
            )
            legacyUpdatesRequested = true
        } catch (unlikely: SecurityException) {
            legacyUpdatesRequested = false
            SharedPrefsUtil.saveIsTracking(this, false)
            SharedPrefsUtil.saveActiveMode(this, ActiveTrackingMode.NONE)
            Logger.error(TAG, "Lost location permission. Could not request updates. $unlikely")
        }
    }

    private fun removeLegacyLocationUpdates() {
        val callback = locationCallback ?: return
        if (!legacyUpdatesRequested) return
        try {
            fusedLocationClient?.removeLocationUpdates(callback)
        } catch (unlikely: SecurityException) {
            Logger.error(TAG, "Lost location permission. Could not remove updates. $unlikely")
        } finally {
            legacyUpdatesRequested = false
        }
    }

    private fun stopLegacyTrackingInternal() {
        Logger.debug(TAG, "Removing legacy location updates")
        removeLegacyLocationUpdates()
        SharedPrefsUtil.saveIsTracking(this, false)
        if (SharedPrefsUtil.getActiveMode(this) == ActiveTrackingMode.LEGACY) {
            SharedPrefsUtil.saveActiveMode(this, ActiveTrackingMode.NONE)
        }
        isRunning.set(false)
        stopForegroundCompat()
    }

    private fun stopForegroundCompat() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
    }

    private fun onNewLocation(location: Location?) {
        if (location == null) return
        Logger.debug(TAG, "New location: $location")
        this.location = location

        if (SharedPrefsUtil.isNotificationLocationUpdatesEnabled(applicationContext)) {
            Logger.debug(
                TAG,
                "Notification location updates enabled; updating foreground notification"
            )
            NotificationUtil.showNotification(this, location)
        }
        FlutterBackgroundManager.sendLocation(applicationContext, location)
    }

    private fun createLocationRequest() {
        val interval = SharedPrefsUtil.trackingInterval(this)
        val distanceFilter = SharedPrefsUtil.distanceFilter(this)

        locationRequest = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, interval)
            .setWaitForAccurateLocation(false)
            .setMinUpdateIntervalMillis(interval / 2)
            .setMaxUpdateDelayMillis(interval)
            .setMinUpdateDistanceMeters(distanceFilter)
            .build()
    }

    inner class LocalBinder : Binder() {
        val service: LocationUpdatesService
            get() = this@LocationUpdatesService
    }

    companion object {
        private const val PACKAGE_NAME = "com.icapps.background_location_tracker"
        private val TAG = LocationUpdatesService::class.java.simpleName

        const val ACTION_BROADCAST = "$PACKAGE_NAME.broadcast"
        const val EXTRA_LOCATION = "$PACKAGE_NAME.location"
        const val EXTRA_STARTED_FROM_NOTIFICATION = "$PACKAGE_NAME.started_from_notification"
        const val EXTRA_MODE = "$PACKAGE_NAME.mode"
        const val EXTRA_FOREGROUND_START = "$PACKAGE_NAME.foreground_start"

        val isRunning = AtomicBoolean(false)

        @Volatile
        internal var managedSessionValidator: ((Context) -> Boolean)? = null

        @Volatile
        internal var managedNotificationCancelHandler: ((Context) -> Unit)? = null

        internal fun hasLocationPermissionForMode(
            ctx: Context,
            mode: ActiveTrackingMode
        ): Boolean {
            val fineGranted = ContextCompat.checkSelfPermission(
                ctx,
                Manifest.permission.ACCESS_FINE_LOCATION
            ) == PackageManager.PERMISSION_GRANTED
            if (mode == ActiveTrackingMode.MANAGED) {
                return fineGranted
            }
            val coarseGranted = ContextCompat.checkSelfPermission(
                ctx,
                Manifest.permission.ACCESS_COARSE_LOCATION
            ) == PackageManager.PERMISSION_GRANTED
            return fineGranted || coarseGranted
        }

        fun startService(ctx: Context, mode: ActiveTrackingMode): Boolean {
            val appCtx = ctx.applicationContext
            if (!hasLocationPermissionForMode(appCtx, mode)) {
                Logger.warning(TAG, "Cannot start LocationUpdatesService: missing location permission for $mode")
                return false
            }
            if (mode == ActiveTrackingMode.LEGACY) {
                SharedPrefsUtil.saveIsTracking(appCtx, true)
            }
            SharedPrefsUtil.saveActiveMode(appCtx, mode)
            val intent = Intent(appCtx, LocationUpdatesService::class.java).apply {
                putExtra(EXTRA_MODE, mode.name)
                putExtra(EXTRA_FOREGROUND_START, true)
            }
            return try {
                ContextCompat.startForegroundService(appCtx, intent)
                true
            } catch (e: Exception) {
                Logger.error(TAG, "startForegroundService failed for $mode: ${e.message}")
                isRunning.set(false)
                false
            }
        }

        fun stopService(ctx: Context) {
            val appCtx = ctx.applicationContext
            SharedPrefsUtil.saveIsTracking(appCtx, false)
            if (SharedPrefsUtil.getActiveMode(appCtx) == ActiveTrackingMode.LEGACY) {
                SharedPrefsUtil.saveActiveMode(appCtx, ActiveTrackingMode.NONE)
            }
            isRunning.set(false)
            appCtx.stopService(Intent(appCtx, LocationUpdatesService::class.java))
            NotificationUtil.cancelTrackingNotification(appCtx)
        }
    }
}
