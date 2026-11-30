package com.icapps.background_location_tracker

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleObserver
import com.icapps.background_location_tracker.delivery.DeliveryWorker
import com.icapps.background_location_tracker.delivery.OneShotLocationProvider
import com.icapps.background_location_tracker.delivery.PendingDeliveryStore
import com.icapps.background_location_tracker.delivery.TrackingWatchdogWorker
import com.icapps.background_location_tracker.ext.checkRequiredFields
import com.icapps.background_location_tracker.flutter.FlutterBackgroundManager
import com.icapps.background_location_tracker.service.LocationUpdatesService
import com.icapps.background_location_tracker.utils.Logger
import com.icapps.background_location_tracker.utils.NotificationUtil
import com.icapps.background_location_tracker.utils.OemPowerHelper
import com.icapps.background_location_tracker.utils.SharedPrefsUtil
import io.flutter.plugin.common.MethodCall
import io.flutter.plugin.common.MethodChannel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class MethodCallHelper(private val ctx: Context) :
    MethodChannel.MethodCallHandler,
    LifecycleObserver {

    private val appContext: Context = ctx.applicationContext
    internal val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun handle(call: MethodCall, result: MethodChannel.Result) = when (call.method) {
        "initialize" -> initialize(appContext, call, result)
        "isTracking" -> isTracking(appContext, result)
        "startTracking" -> startTracking(appContext, call, result)
        "stopTracking" -> stopTracking(appContext, call, result)
        "flushPendingUpdates" -> flushPendingUpdates(appContext, result)
        "checkAutoStart" -> result.success(OemPowerHelper.openBatterySettings(appContext).opened)
        "getTrackingStatus" -> getTrackingStatus(appContext, result)
        "getCurrentLocation" -> getCurrentLocation(appContext, call, result)
        "openOemBatterySettings" -> openOemBatterySettings(appContext, call, result)
        else -> result.error("404", "${call.method} is not supported", null)
    }

    private fun initialize(ctx: Context, call: MethodCall, result: MethodChannel.Result) {
        val callbackHandleKey = "callback_handle"
        val loggingEnabledKey = "logging_enabled"
        val trackingIntervalKey = "android_update_interval_msec"
        val channelNameKey = "android_config_channel_name"
        val notificationBodyKey = "android_config_notification_body"
        val notificationIconKey = "android_config_notification_icon"
        val enableNotificationLocationUpdatesKey =
            "android_config_enable_notification_location_updates"
        val enableCancelTrackingActionKey = "android_config_enable_cancel_tracking_action"
        val cancelTrackingActionTextKey = "android_config_cancel_tracking_action_text"
        val distanceFilterKey = "android_distance_filter"
        val maxAccuracyKey = "android_max_accuracy_meters"
        val keys = listOf(
            callbackHandleKey,
            loggingEnabledKey,
            channelNameKey,
            notificationBodyKey,
            enableNotificationLocationUpdatesKey,
            cancelTrackingActionTextKey,
            enableCancelTrackingActionKey,
            trackingIntervalKey
        )
        if (!call.checkRequiredFields(keys, result)) return
        val callbackHandle = getLongArgumentByKey(call, callbackHandleKey)!!
        val loggingEnabled = call.argument<Boolean>(loggingEnabledKey)!!
        val channelName = call.argument<String>(channelNameKey)!!
        val notificationBody = call.argument<String>(notificationBodyKey)!!
        val notificationIcon = call.argument<String>(notificationIconKey)
        val enableNotificationLocationUpdates =
            call.argument<Boolean>(enableNotificationLocationUpdatesKey)!!
        val cancelTrackingActionText = call.argument<String>(cancelTrackingActionTextKey)!!
        val enableCancelTrackingAction = call.argument<Boolean>(enableCancelTrackingActionKey)!!
        val trackingInterval = getLongArgumentByKey(call, trackingIntervalKey)!!
        val distanceFilter = (call.argument<Number>(distanceFilterKey)?.toFloat()) ?: 0.0f
        val maxAccuracy = (call.argument<Number>(maxAccuracyKey)?.toFloat())
            ?: SharedPrefsUtil.DEFAULT_MAX_ACCURACY_METERS

        SharedPrefsUtil.saveLoggingEnabled(ctx, loggingEnabled)
        SharedPrefsUtil.saveTrackingInterval(ctx, trackingInterval)
        SharedPrefsUtil.saveDistanceFilter(ctx, distanceFilter)
        SharedPrefsUtil.saveMaxAccuracyMeters(ctx, maxAccuracy)
        Logger.enabled = loggingEnabled
        NotificationUtil.createNotificationChannels(ctx, channelName)
        SharedPrefsUtil.saveCallbackDispatcherHandleKey(ctx, callbackHandle)
        SharedPrefsUtil.saveNotificationConfig(
            ctx,
            notificationBody,
            notificationIcon,
            cancelTrackingActionText,
            enableNotificationLocationUpdates,
            enableCancelTrackingAction
        )
        result.success(true)
    }

    private fun getLongArgumentByKey(call: MethodCall, key: String): Long? {
        return try {
            call.argument<Number>(key)!!.toLong()
        } catch (exception: ClassCastException) {
            call.argument(key)
        }
    }

    private fun isTracking(ctx: Context, result: MethodChannel.Result) {
        result.success(SharedPrefsUtil.isTracking(ctx))
    }

    private fun startTracking(ctx: Context, call: MethodCall, result: MethodChannel.Result) {
        val notificationBody = call.argument<String>("android_config_notification_body")
        val notificationIcon = call.argument<String>("android_config_notification_icon")
        val enableNotificationLocationUpdates =
            call.argument<Boolean>("android_config_enable_notification_location_updates")
        val cancelTrackingActionText = call.argument<String>("android_config_cancel_tracking_action_text")
        val enableCancelTrackingAction =
            call.argument<Boolean>("android_config_enable_cancel_tracking_action")
        if (notificationBody != null || notificationIcon != null || cancelTrackingActionText != null
            || enableNotificationLocationUpdates != null || enableCancelTrackingAction != null
        ) {
            SharedPrefsUtil.saveNotificationConfig(
                ctx,
                notificationBody ?: SharedPrefsUtil.getNotificationBody(ctx),
                notificationIcon ?: SharedPrefsUtil.getNotificationIcon(ctx),
                cancelTrackingActionText ?: SharedPrefsUtil.getCancelTrackingActionText(ctx),
                enableNotificationLocationUpdates
                    ?: SharedPrefsUtil.isNotificationLocationUpdatesEnabled(ctx),
                enableCancelTrackingAction ?: SharedPrefsUtil.isCancelTrackingActionEnabled(ctx)
            )
        }

        val maxAccuracy = call.argument<Number>("android_max_accuracy_meters")?.toFloat()
        if (maxAccuracy != null && maxAccuracy > 0f) {
            SharedPrefsUtil.saveMaxAccuracyMeters(ctx, maxAccuracy)
        }

        ioScope.launch {
            val started = LocationUpdatesService.startService(ctx)
            if (started) {
                TrackingWatchdogWorker.schedule(ctx)
            }
            withContext(Dispatchers.Main) {
                result.success(started)
            }
        }
    }

    private fun stopTracking(ctx: Context, call: MethodCall, result: MethodChannel.Result) {
        val clearPending = call.argument<Boolean>("clear_pending") ?: false
        ioScope.launch {
            LocationUpdatesService.stopService(ctx, clearPending = clearPending)
            withContext(Dispatchers.Main) {
                FlutterBackgroundManager.forceCleanup()
                result.success(true)
            }
        }
    }

    private fun flushPendingUpdates(ctx: Context, result: MethodChannel.Result) {
        ioScope.launch {
            val count = PendingDeliveryStore.getInstance(ctx).count()
            if (count > 0) {
                DeliveryWorker.enqueue(ctx, immediate = true, replaceExisting = true)
            }
            withContext(Dispatchers.Main) {
                result.success(count)
            }
        }
    }

    private fun getTrackingStatus(ctx: Context, result: MethodChannel.Result) {
        ioScope.launch {
            val store = PendingDeliveryStore.getInstance(ctx)
            val hasFine = ContextCompat.checkSelfPermission(
                ctx,
                Manifest.permission.ACCESS_FINE_LOCATION
            ) == PackageManager.PERMISSION_GRANTED
            val hasBg = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ContextCompat.checkSelfPermission(
                    ctx,
                    Manifest.permission.ACCESS_BACKGROUND_LOCATION
                ) == PackageManager.PERMISSION_GRANTED
            } else {
                true
            }
            val hasNotifications = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                ContextCompat.checkSelfPermission(
                    ctx,
                    Manifest.permission.POST_NOTIFICATIONS
                ) == PackageManager.PERMISSION_GRANTED
            } else {
                NotificationManagerCompat.from(ctx).areNotificationsEnabled()
            }
            val ignoringBattery = OemPowerHelper.isIgnoringBatteryOptimizations(ctx)
            val manufacturer = OemPowerHelper.normalizedOemKey()
            val oemNeedsManual = OemPowerHelper.oemNeedsManualSetup(ctx, ignoringBattery)

            val status = mapOf(
                "is_active" to SharedPrefsUtil.isTracking(ctx),
                "service_running" to LocationUpdatesService.isRunning.get(),
                "pending_delivery_count" to store.count(),
                "quarantined_count" to store.countQuarantined(),
                "last_captured_ms" to store.lastCapturedMs(),
                "last_delivered_ms" to store.lastDeliveredMs(),
                "has_fine_location" to hasFine,
                "has_background_location" to hasBg,
                "has_notifications" to hasNotifications,
                "ignoring_battery_opt" to ignoringBattery,
                "oem_manufacturer" to manufacturer,
                "oem_needs_manual_setup" to oemNeedsManual
            )
            withContext(Dispatchers.Main) {
                result.success(status)
            }
        }
    }

    private fun getCurrentLocation(ctx: Context, call: MethodCall, result: MethodChannel.Result) {
        val timeoutMs = (call.argument<Number>("timeout_ms")?.toLong()) ?: 12_000L
        val maxAgeMs = (call.argument<Number>("max_age_ms")?.toLong()) ?: 20_000L
        ioScope.launch {
            try {
                val locMap = OneShotLocationProvider.getCurrentLocation(
                    context = ctx,
                    timeoutMs = timeoutMs,
                    maxAgeMs = maxAgeMs
                )
                withContext(Dispatchers.Main) {
                    result.success(locMap)
                }
            } catch (e: SecurityException) {
                withContext(Dispatchers.Main) {
                    result.error("LOCATION_PERMISSION_DENIED", e.message, null)
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    result.error("GET_LOCATION_FAILED", e.message, null)
                }
            }
        }
    }

    private fun openOemBatterySettings(ctx: Context, call: MethodCall, result: MethodChannel.Result) {
        val markAck = call.argument<Boolean>("mark_acknowledged") ?: false
        val outcome = OemPowerHelper.openBatterySettings(ctx, markAcknowledgedFlag = markAck)
        result.success(outcome.toMap())
    }

    override fun onMethodCall(call: MethodCall, result: MethodChannel.Result) {
        handle(call, result)
    }

    companion object {
        @Volatile
        private var instance: MethodCallHelper? = null

        fun getInstance(ctx: Context): MethodCallHelper {
            return instance ?: synchronized(this) {
                instance ?: MethodCallHelper(ctx.applicationContext).also { instance = it }
            }
        }
    }
}
