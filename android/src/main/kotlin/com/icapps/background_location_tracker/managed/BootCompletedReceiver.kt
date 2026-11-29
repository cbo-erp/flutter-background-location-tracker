package com.icapps.background_location_tracker.managed

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import com.icapps.background_location_tracker.service.LocationUpdatesService
import com.icapps.background_location_tracker.utils.ActiveTrackingMode
import com.icapps.background_location_tracker.utils.Logger
import com.icapps.background_location_tracker.utils.NotificationUtil
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

internal class BootCompletedReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action
        if (!isAllowedAction(action)) {
            Logger.warning(TAG, "Ignoring disallowed boot receiver action: $action")
            return
        }

        val appContext = context.applicationContext
        val pendingResult = goAsync()
        val finished = AtomicBoolean(false)
        fun finishOnce() {
            if (finished.compareAndSet(false, true)) {
                pendingResult.finish()
            }
        }

        bootScope.launch {
            try {
                handleBoot(appContext, action!!, clockMs())
            } catch (e: Exception) {
                Logger.error(TAG, "Boot recovery failed: ${e.message}")
            } finally {
                finishOnce()
            }
        }
    }

    companion object {
        private const val TAG = "BootCompletedReceiver"
        private val bootScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        @Volatile
        internal var clockMs: () -> Long = { System.currentTimeMillis() }

        @Volatile
        internal var stopCaptureHandler: (Context, String) -> Unit = { ctx, reason ->
            ManagedTrackingController.stopCaptureOnly(ctx, reason)
        }

        @Volatile
        internal var flpRegistrar: (Context, Long) -> Unit = { ctx, intervalMs ->
            ManagedTrackingController.registerFlpPendingIntent(ctx, intervalMs)
        }

        @Volatile
        internal var workerScheduler: (Context, String, String, Long) -> Unit =
            { ctx, punchDate, tz, now ->
                CutoffWorker.schedule(ctx, punchDate, tz, now)
                TrackingWatchdogWorker.schedule(ctx)
            }

        @Volatile
        internal var fgsStarter: (Context) -> Boolean = { ctx ->
            startForegroundIfPermitted(ctx)
        }

        @Volatile
        internal var recoveryNotifier: (Context, String) -> Unit = { ctx, reason ->
            NotificationUtil.showTrackingRecoveryNotification(ctx, reason)
        }

        internal fun resetTestHooks() {
            clockMs = { System.currentTimeMillis() }
            stopCaptureHandler = { ctx, reason -> ManagedTrackingController.stopCaptureOnly(ctx, reason) }
            flpRegistrar = { ctx, intervalMs ->
                ManagedTrackingController.registerFlpPendingIntent(ctx, intervalMs)
            }
            workerScheduler = { ctx, punchDate, tz, now ->
                CutoffWorker.schedule(ctx, punchDate, tz, now)
                TrackingWatchdogWorker.schedule(ctx)
            }
            fgsStarter = { ctx -> startForegroundIfPermitted(ctx) }
            recoveryNotifier = { ctx, reason ->
                NotificationUtil.showTrackingRecoveryNotification(ctx, reason)
            }
        }

        internal fun isAllowedAction(action: String?): Boolean {
            return action == Intent.ACTION_BOOT_COMPLETED ||
                action == Intent.ACTION_MY_PACKAGE_REPLACED
        }

        internal fun handleBoot(
            context: Context,
            action: String,
            nowMs: Long = clockMs()
        ) {
            if (!isAllowedAction(action)) return
            ManagedTrackingController.ensureHooksRegistered()

            val db = TrackingDatabase.getInstance(context)
            val session = db.getSession() ?: return
            if (!session.isActive) return

            val todayYmd = ShiftTimeUtil.currentDateYmd(nowMs, session.timezoneId)
            val isStale = session.punchDateYmd != todayYmd ||
                ShiftTimeUtil.isPastHardCutoff(nowMs, session.punchDateYmd, session.timezoneId)

            if (isStale) {
                Logger.debug(TAG, "Clearing stale boot session from ${session.punchDateYmd}")
                // Keep LocationSyncWorker draining any unsynced points from prior shift.
                stopCaptureHandler(context, "BOOT_STALE_SESSION")
                if (db.countPending() > 0 &&
                    session.syncCircuitState != TrackingDatabase.CIRCUIT_AUTH_REFRESH_NEEDED
                ) {
                    LocationSyncWorker.enqueue(context, immediate = false)
                }
                return
            }

            // Active same-day session: re-register FLP PendingIntent, cutoffs, and watchdog.
            flpRegistrar(context, session.intervalMs)
            workerScheduler(context, session.punchDateYmd, session.timezoneId, nowMs)

            val started = try {
                fgsStarter(context)
            } catch (e: Exception) {
                Logger.warning(TAG, "FGS start blocked during boot recovery: ${e.message}")
                false
            }
            if (!started) {
                recoveryNotifier(context, "BOOT_RECOVERY")
            }
        }

        private fun startForegroundIfPermitted(context: Context): Boolean {
            val hasFine = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.ACCESS_FINE_LOCATION
            ) == PackageManager.PERMISSION_GRANTED
            val hasBg = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.ACCESS_BACKGROUND_LOCATION
                ) == PackageManager.PERMISSION_GRANTED
            } else {
                true
            }
            if (!hasFine || !hasBg) return false

            val intent = Intent(context, LocationUpdatesService::class.java).apply {
                putExtra(LocationUpdatesService.EXTRA_MODE, ActiveTrackingMode.MANAGED.name)
                putExtra(LocationUpdatesService.EXTRA_FOREGROUND_START, true)
            }
            ContextCompat.startForegroundService(context, intent)
            return true
        }
    }
}
