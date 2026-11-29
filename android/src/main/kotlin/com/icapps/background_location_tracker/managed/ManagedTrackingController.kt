package com.icapps.background_location_tracker.managed

import android.Manifest
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.icapps.background_location_tracker.service.LocationUpdatesService
import com.icapps.background_location_tracker.utils.ActiveTrackingMode
import com.icapps.background_location_tracker.utils.Logger
import com.icapps.background_location_tracker.utils.NotificationUtil
import com.icapps.background_location_tracker.utils.OemPowerHelper
import com.icapps.background_location_tracker.utils.SharedPrefsUtil

internal data class ManagedStartConfig(
    val baseUrl: String,
    val endpointPath: String,
    val accessToken: String,
    val empId: String,
    val routePlanId: String,
    val attendanceId: String,
    val punchDateYmd: String,
    val timezoneId: String,
    val intervalMinutes: Int,
    val headers: Map<String, String>,
    val channelName: String,
    val notificationTitle: String,
    val notificationBody: String,
    val notificationIcon: String?
)

internal object ManagedTrackingController {
    private const val TAG = "ManagedTrackingCtrl"
    private const val FLP_PENDING_INTENT_REQUEST_CODE = 7101

    @Volatile
    internal var oemStatusProvider: ((Context, Boolean) -> Pair<String, Boolean>)? = null

    fun ensureHooksRegistered() {
        LocationUpdatesService.managedSessionValidator = { ctx ->
            val session = TrackingDatabase.getInstance(ctx).getSession()
            session != null &&
                session.isActive &&
                !ShiftTimeUtil.isPastHardCutoff(
                    System.currentTimeMillis(),
                    session.punchDateYmd,
                    session.timezoneId
                )
        }
        LocationUpdatesService.managedNotificationCancelHandler = { ctx ->
            stopCaptureOnly(ctx, "NOTIFICATION_CANCEL")
        }
        LocationSyncWorker.intervalChangedCallback = { ctx, newIntervalMs ->
            val session = TrackingDatabase.getInstance(ctx).getSession()
            if (session != null && session.isActive) {
                registerFlpPendingIntent(ctx, newIntervalMs)
            }
        }
        LocationSyncWorker.stopCaptureCallback = { ctx, reason ->
            stopCaptureOnly(ctx, reason)
        }
    }

    fun startManagedTracking(
        context: Context,
        config: ManagedStartConfig,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean {
        ensureHooksRegistered()
        val appCtx = context.applicationContext

        val hasFine = ContextCompat.checkSelfPermission(
            appCtx,
            Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasFine) {
            throw SecurityException("ACCESS_FINE_LOCATION permission is required for managed tracking")
        }

        // Stop legacy tracking if active (mutual exclusion).
        if (SharedPrefsUtil.getActiveMode(appCtx) == ActiveTrackingMode.LEGACY ||
            SharedPrefsUtil.isTracking(appCtx)
        ) {
            LocationUpdatesService.stopService(appCtx)
        }

        val authStore = AuthStore(appCtx)
        authStore.syncCredentials(
            accessToken = config.accessToken,
            baseUrl = config.baseUrl,
            endpointPath = config.endpointPath,
            empId = config.empId,
            headers = config.headers
        )

        val db = TrackingDatabase.getInstance(appCtx)
        val clampedMinutes = config.intervalMinutes.coerceIn(
            LocationSyncEngine.MIN_INTERVAL_MINUTES,
            LocationSyncEngine.MAX_INTERVAL_MINUTES
        )
        val intervalMs = clampedMinutes * 60_000L

        if (ShiftTimeUtil.isPastHardCutoff(nowMs, config.punchDateYmd, config.timezoneId)) {
            db.upsertSession(
                TrackingSession(
                    isActive = false,
                    empId = config.empId,
                    routePlanId = config.routePlanId,
                    attendanceId = config.attendanceId,
                    punchDateYmd = config.punchDateYmd,
                    timezoneId = config.timezoneId,
                    intervalMs = intervalMs,
                    lastCapturedMs = 0L,
                    lastSyncedMs = 0L,
                    syncCircuitState = TrackingDatabase.CIRCUIT_CLOSED,
                    lastError = null,
                    stopReason = "SHIFT_CUTOFF",
                    updatedAtMs = nowMs
                )
            )
            return false
        }

        val existing = db.getSession()
        val isSameShift = existing != null &&
            existing.isActive &&
            existing.empId == config.empId &&
            existing.routePlanId == config.routePlanId &&
            existing.attendanceId == config.attendanceId &&
            existing.punchDateYmd == config.punchDateYmd

        if (isSameShift) {
            db.upsertSession(
                existing!!.copy(
                    timezoneId = config.timezoneId,
                    intervalMs = intervalMs,
                    syncCircuitState = TrackingDatabase.CIRCUIT_CLOSED,
                    lastError = null,
                    stopReason = null,
                    updatedAtMs = nowMs
                )
            )
        } else {
            db.upsertSession(
                TrackingSession(
                    isActive = true,
                    empId = config.empId,
                    routePlanId = config.routePlanId,
                    attendanceId = config.attendanceId,
                    punchDateYmd = config.punchDateYmd,
                    timezoneId = config.timezoneId,
                    intervalMs = intervalMs,
                    lastCapturedMs = 0L,
                    lastSyncedMs = 0L,
                    syncCircuitState = TrackingDatabase.CIRCUIT_CLOSED,
                    lastError = null,
                    stopReason = null,
                    updatedAtMs = nowMs
                )
            )
        }

        NotificationUtil.createNotificationChannels(appCtx, config.channelName)
        NotificationUtil.clearAuthRecoveryNotification(appCtx)
        SharedPrefsUtil.saveNotificationConfig(
            ctx = appCtx,
            notificationBody = config.notificationBody,
            notificationIcon = config.notificationIcon,
            cancelTrackingActionText = SharedPrefsUtil.getCancelTrackingActionText(appCtx),
            enableNotificationLocationUpdates = false,
            enableCancelTrackingAction = false,
            notificationTitle = config.notificationTitle
        )
        SharedPrefsUtil.saveActiveMode(appCtx, ActiveTrackingMode.MANAGED)

        LocationUpdatesService.startService(appCtx, ActiveTrackingMode.MANAGED)
        registerFlpPendingIntent(appCtx, intervalMs)
        CutoffWorker.schedule(appCtx, config.punchDateYmd, config.timezoneId, nowMs)
        TrackingWatchdogWorker.schedule(appCtx)
        return true
    }

    fun stopCaptureOnly(context: Context, reason: String) {
        val appCtx = context.applicationContext
        val db = TrackingDatabase.getInstance(appCtx)
        db.markSessionInactive(reason)
        if (SharedPrefsUtil.getActiveMode(appCtx) == ActiveTrackingMode.MANAGED) {
            SharedPrefsUtil.saveActiveMode(appCtx, ActiveTrackingMode.NONE)
        }
        cancelFlpPendingIntent(appCtx)
        LocationUpdatesService.stopService(appCtx)
        CutoffWorker.cancel(appCtx)
        TrackingWatchdogWorker.cancel(appCtx)
        NotificationUtil.cancelTrackingNotification(appCtx)
        NotificationUtil.cancelRecoveryNotifications(appCtx)
    }

    suspend fun stopManagedTracking(
        context: Context,
        reason: String,
        flushFirst: Boolean,
        flushTimeoutMs: Long
    ): FlushOutcome {
        val appCtx = context.applicationContext
        val db = TrackingDatabase.getInstance(appCtx)
        var outcome: FlushOutcome? = null

        if (flushFirst) {
            outcome = LocationSyncEngine(appCtx).drain(flushTimeoutMs)
        }

        stopCaptureOnly(appCtx, reason)

        val isClearSession = reason.equals("LOGOUT", ignoreCase = true) ||
            reason.equals("CLEAR_SESSION", ignoreCase = true)
        if (isClearSession) {
            LocationSyncWorker.cancel(appCtx)
            db.clearAll()
            AuthStore(appCtx).clear()
        }

        val session = db.getSession()
        return outcome?.copy(
            pendingRemaining = db.countPending(),
            syncCircuitState = session?.syncCircuitState ?: TrackingDatabase.CIRCUIT_CLOSED
        ) ?: FlushOutcome(
            success = true,
            syncedCount = 0,
            pendingRemaining = db.countPending(),
            syncCircuitState = session?.syncCircuitState ?: TrackingDatabase.CIRCUIT_CLOSED,
            error = null,
            shouldRetry = false
        )
    }

    suspend fun flushPendingLocations(context: Context, timeoutMs: Long): FlushOutcome {
        ensureHooksRegistered()
        return LocationSyncEngine(context.applicationContext).drain(timeoutMs)
    }

    fun syncAuthCredentials(
        context: Context,
        accessToken: String,
        baseUrl: String? = null,
        endpointPath: String? = null,
        empId: String? = null,
        headers: Map<String, String>? = null
    ): Boolean {
        ensureHooksRegistered()
        val appCtx = context.applicationContext
        val changed = AuthStore(appCtx).syncCredentials(
            accessToken = accessToken,
            baseUrl = baseUrl,
            endpointPath = endpointPath,
            empId = empId,
            headers = headers
        )
        if (changed) {
            val db = TrackingDatabase.getInstance(appCtx)
            db.updateSyncCircuit(TrackingDatabase.CIRCUIT_CLOSED, null)
            NotificationUtil.clearAuthRecoveryNotification(appCtx)
            if (db.countPending() > 0) {
                LocationSyncWorker.enqueue(appCtx, immediate = true)
            }
        }
        return changed
    }

    fun getTrackingStatus(context: Context): Map<String, Any?> {
        val appCtx = context.applicationContext
        val db = TrackingDatabase.getInstance(appCtx)
        val session = db.getSession()

        val hasFine = ContextCompat.checkSelfPermission(
            appCtx,
            Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        val hasBg = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ContextCompat.checkSelfPermission(
                appCtx,
                Manifest.permission.ACCESS_BACKGROUND_LOCATION
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            hasFine
        }
        val hasNotifications = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                appCtx,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            NotificationManagerCompat.from(appCtx).areNotificationsEnabled()
        }
        val ignoringBatteryOpt = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val pm = appCtx.getSystemService(Context.POWER_SERVICE) as? PowerManager
            pm?.isIgnoringBatteryOptimizations(appCtx.packageName) ?: true
        } else {
            true
        }

        val (oemManufacturer, oemNeedsManualSetup) = oemStatusProvider?.invoke(appCtx, ignoringBatteryOpt)
            ?: (OemPowerHelper.normalizedOemKey() to OemPowerHelper.oemNeedsManualSetup(appCtx, ignoringBatteryOpt))

        return mapOf(
            "is_active" to (session?.isActive ?: false),
            "fgs_running" to LocationUpdatesService.isRunning.get(),
            "pending_count" to db.countPending(),
            "quarantined_count" to db.countQuarantined(),
            "last_captured_ms" to (session?.lastCapturedMs ?: 0L),
            "last_synced_ms" to (session?.lastSyncedMs ?: 0L),
            "sync_circuit_state" to (session?.syncCircuitState ?: TrackingDatabase.CIRCUIT_CLOSED),
            "last_error" to session?.lastError,
            "has_fine_location" to hasFine,
            "has_background_location" to hasBg,
            "has_notifications" to hasNotifications,
            "ignoring_battery_opt" to ignoringBatteryOpt,
            "oem_manufacturer" to oemManufacturer,
            "oem_needs_manual_setup" to oemNeedsManualSetup
        )
    }

    internal fun buildFlpPendingIntent(context: Context): PendingIntent {
        val intent = Intent(context.applicationContext, LocationUpdateReceiver::class.java)
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }
        return PendingIntent.getBroadcast(
            context.applicationContext,
            FLP_PENDING_INTENT_REQUEST_CODE,
            intent,
            flags
        )
    }

    internal fun buildManagedLocationRequest(intervalMs: Long): LocationRequest {
        val safeInterval = intervalMs.coerceAtLeast(LocationSyncEngine.MIN_INTERVAL_MINUTES * 60_000L)
        return LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, safeInterval)
            .setMinUpdateIntervalMillis(safeInterval / 2L)
            .setMaxUpdateDelayMillis(safeInterval)
            .setMinUpdateDistanceMeters(0f)
            .setWaitForAccurateLocation(false)
            .build()
    }

    fun registerFlpPendingIntent(context: Context, intervalMs: Long) {
        val appCtx = context.applicationContext
        val hasFine = ContextCompat.checkSelfPermission(
            appCtx,
            Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasFine) return

        val client = LocationServices.getFusedLocationProviderClient(appCtx)
        val request = buildManagedLocationRequest(intervalMs)
        val pendingIntent = buildFlpPendingIntent(appCtx)
        try {
            client.requestLocationUpdates(request, pendingIntent)
        } catch (e: SecurityException) {
            Logger.error(TAG, "SecurityException registering FLP PendingIntent: ${e.message}")
        }
    }

    fun cancelFlpPendingIntent(context: Context) {
        val appCtx = context.applicationContext
        val client = LocationServices.getFusedLocationProviderClient(appCtx)
        val pendingIntent = buildFlpPendingIntent(appCtx)
        runCatching {
            client.removeLocationUpdates(pendingIntent)
        }.onFailure { err ->
            Logger.warning(TAG, "Error removing FLP PendingIntent updates: ${err.message}")
        }
    }
}
