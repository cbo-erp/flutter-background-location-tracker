package com.icapps.background_location_tracker.delivery

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import com.icapps.background_location_tracker.service.LocationUpdatesService
import com.icapps.background_location_tracker.utils.Logger
import com.icapps.background_location_tracker.utils.NotificationUtil
import com.icapps.background_location_tracker.utils.SharedPrefsUtil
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
                handleBoot(appContext, action!!)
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
        internal var flpRegistrar: (Context) -> Unit = { ctx ->
            LocationUpdatesService.registerFlpPendingIntent(ctx)
        }

        @Volatile
        internal var watchdogScheduler: (Context) -> Unit = { ctx ->
            TrackingWatchdogWorker.schedule(ctx)
        }

        @Volatile
        internal var deliveryEnqueuer: (Context) -> Unit = { ctx ->
            DeliveryWorker.enqueue(ctx, immediate = false)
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
            flpRegistrar = { ctx -> LocationUpdatesService.registerFlpPendingIntent(ctx) }
            watchdogScheduler = { ctx -> TrackingWatchdogWorker.schedule(ctx) }
            deliveryEnqueuer = { ctx -> DeliveryWorker.enqueue(ctx, immediate = false) }
            fgsStarter = { ctx -> startForegroundIfPermitted(ctx) }
            recoveryNotifier = { ctx, reason ->
                NotificationUtil.showTrackingRecoveryNotification(ctx, reason)
            }
        }

        internal fun isAllowedAction(action: String?): Boolean {
            return action == Intent.ACTION_BOOT_COMPLETED ||
                action == Intent.ACTION_MY_PACKAGE_REPLACED
        }

        internal fun handleBoot(context: Context, action: String) {
            if (!isAllowedAction(action)) return
            val store = PendingDeliveryStore.getInstance(context)

            if (!SharedPrefsUtil.isTracking(context)) {
                if (store.count() > 0) {
                    deliveryEnqueuer(context)
                }
                return
            }

            flpRegistrar(context)
            watchdogScheduler(context)
            if (store.count() > 0) {
                deliveryEnqueuer(context)
            }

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
                putExtra(LocationUpdatesService.EXTRA_FOREGROUND_START, true)
            }
            ContextCompat.startForegroundService(context, intent)
            return true
        }
    }
}
