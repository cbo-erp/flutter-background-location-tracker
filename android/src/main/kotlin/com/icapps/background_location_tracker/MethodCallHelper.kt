package com.icapps.background_location_tracker

import android.content.Context
import android.location.Location
import androidx.lifecycle.LifecycleObserver
import com.icapps.background_location_tracker.ext.checkRequiredFields
import com.icapps.background_location_tracker.flutter.FlutterBackgroundManager
import com.icapps.background_location_tracker.managed.ManagedStartConfig
import com.icapps.background_location_tracker.managed.ManagedTrackingController
import com.icapps.background_location_tracker.managed.OneShotLocationProvider
import com.icapps.background_location_tracker.managed.ShiftTimeUtil
import com.icapps.background_location_tracker.managed.TrackingDatabase
import com.icapps.background_location_tracker.service.LocationUpdateListener
import com.icapps.background_location_tracker.service.LocationUpdatesService
import com.icapps.background_location_tracker.utils.ActiveTrackingMode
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
    LifecycleObserver,
    LocationUpdateListener {

    private val appContext: Context = ctx.applicationContext
    internal val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    init {
        ManagedTrackingController.ensureHooksRegistered()
    }

    fun handle(call: MethodCall, result: MethodChannel.Result) = when (call.method) {
        "initialize" -> initialize(appContext, call, result)
        "isTracking" -> isTracking(appContext, result)
        "startTracking" -> startTracking(appContext, call, result)
        "stopTracking" -> stopTracking(appContext, result)
        "checkAutoStart" -> result.success(OemPowerHelper.openBatterySettings(appContext).opened)
        "startManagedTracking" -> startManagedTracking(appContext, call, result)
        "stopManagedTracking" -> stopManagedTracking(appContext, call, result)
        "flushPendingLocations" -> flushPendingLocations(appContext, call, result)
        "syncAuthCredentials" -> syncAuthCredentials(appContext, call, result)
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
        val distanceFilter = (call.argument<Double>(distanceFilterKey) ?: 0.0).toFloat()
        SharedPrefsUtil.saveLoggingEnabled(ctx, loggingEnabled)
        SharedPrefsUtil.saveTrackingInterval(ctx, trackingInterval)
        SharedPrefsUtil.saveDistanceFilter(ctx, distanceFilter)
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
        ioScope.launch {
            val managedActive = TrackingDatabase.getInstance(ctx).getSession()?.isActive == true
            val active = SharedPrefsUtil.isTracking(ctx) || managedActive
            withContext(Dispatchers.Main) {
                result.success(active)
            }
        }
    }

    private fun startTracking(ctx: Context, call: MethodCall, result: MethodChannel.Result) {
        val notificationBodyKey = "android_config_notification_body"
        val notificationIconKey = "android_config_notification_icon"
        val enableNotificationLocationUpdatesKey =
            "android_config_enable_notification_location_updates"
        val enableCancelTrackingActionKey = "android_config_enable_cancel_tracking_action"
        val cancelTrackingActionTextKey = "android_config_cancel_tracking_action_text"

        val notificationBody = call.argument<String>(notificationBodyKey)
        val notificationIcon = call.argument<String>(notificationIconKey)
        val enableNotificationLocationUpdates =
            call.argument<Boolean>(enableNotificationLocationUpdatesKey)
        val cancelTrackingActionText = call.argument<String>(cancelTrackingActionTextKey)
        val enableCancelTrackingAction = call.argument<Boolean>(enableCancelTrackingActionKey)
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
        ioScope.launch {
            if (SharedPrefsUtil.getActiveMode(ctx) == ActiveTrackingMode.MANAGED) {
                ManagedTrackingController.stopCaptureOnly(ctx, "SWITCHED_TO_LEGACY")
            }
            val started = LocationUpdatesService.startService(ctx, ActiveTrackingMode.LEGACY)
            withContext(Dispatchers.Main) {
                result.success(started)
            }
        }
    }

    private fun stopTracking(ctx: Context, result: MethodChannel.Result) {
        LocationUpdatesService.stopService(ctx)
        FlutterBackgroundManager.cleanup()
        result.success(true)
    }

    private fun startManagedTracking(ctx: Context, call: MethodCall, result: MethodChannel.Result) {
        val baseUrl = call.argument<String>("base_url")?.trim()
        val endpointPath = call.argument<String>("endpoint_path") ?: ""
        val accessToken = call.argument<String>("access_token") ?: ""
        val empId = call.argument<String>("emp_id")?.trim()
        val routePlanId = call.argument<String>("route_plan_id")?.trim()
        val attendanceId = call.argument<String>("attendance_id")?.trim()
        val punchDateYmd = call.argument<String>("punch_date_ymd")?.trim()

        if (baseUrl.isNullOrEmpty() || empId.isNullOrEmpty() || routePlanId.isNullOrEmpty() ||
            attendanceId.isNullOrEmpty() || punchDateYmd.isNullOrEmpty()
        ) {
            result.error(
                "INVALID_ARGUMENTS",
                "base_url, emp_id, route_plan_id, attendance_id, and punch_date_ymd are required",
                null
            )
            return
        }

        val timezoneId = call.argument<String>("timezone_id")?.trim()
            ?.takeIf { it.isNotEmpty() } ?: ShiftTimeUtil.DEFAULT_TIMEZONE_ID
        val intervalMinutes = (call.argument<Number>("interval_minutes")?.toInt()) ?: 5
        val rawHeaders = call.argument<Map<*, *>>("headers")
        val headers = linkedMapOf<String, String>()
        rawHeaders?.forEach { (k, v) ->
            if (k != null && v != null) headers[k.toString()] = v.toString()
        }
        val config = ManagedStartConfig(
            baseUrl = baseUrl,
            endpointPath = endpointPath,
            accessToken = accessToken,
            empId = empId,
            routePlanId = routePlanId,
            attendanceId = attendanceId,
            punchDateYmd = punchDateYmd,
            timezoneId = timezoneId,
            intervalMinutes = intervalMinutes,
            headers = headers,
            channelName = call.argument<String>("channel_name") ?: "Background Tracking",
            notificationTitle = call.argument<String>("notification_title") ?: "Location Tracking Active",
            notificationBody = call.argument<String>("notification_body")
                ?: "Tracking your route in the background.",
            notificationIcon = call.argument<String>("notification_icon")
        )

        ioScope.launch {
            try {
                val started = ManagedTrackingController.startManagedTracking(ctx, config)
                withContext(Dispatchers.Main) {
                    result.success(started)
                }
            } catch (e: SecurityException) {
                withContext(Dispatchers.Main) {
                    result.error("LOCATION_PERMISSION_DENIED", e.message, null)
                }
            } catch (e: IllegalArgumentException) {
                withContext(Dispatchers.Main) {
                    result.error("INVALID_ARGUMENTS", e.message, null)
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    result.error("START_MANAGED_FAILED", e.message, null)
                }
            }
        }
    }

    private fun stopManagedTracking(ctx: Context, call: MethodCall, result: MethodChannel.Result) {
        val reason = call.argument<String>("reason")?.trim()
        if (reason.isNullOrEmpty()) {
            result.error("INVALID_ARGUMENTS", "reason is required", null)
            return
        }
        val flushFirst = call.argument<Boolean>("flush_first") ?: false
        val flushTimeoutMs = (call.argument<Number>("flush_timeout_ms")?.toLong()) ?: 5_000L

        ioScope.launch {
            try {
                val outcome = ManagedTrackingController.stopManagedTracking(
                    ctx,
                    reason = reason,
                    flushFirst = flushFirst,
                    flushTimeoutMs = flushTimeoutMs
                )
                withContext(Dispatchers.Main) {
                    result.success(outcome.toMap())
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    result.error("STOP_MANAGED_FAILED", e.message, null)
                }
            }
        }
    }

    private fun flushPendingLocations(ctx: Context, call: MethodCall, result: MethodChannel.Result) {
        val timeoutMs = (call.argument<Number>("timeout_ms")?.toLong()) ?: 5_000L
        ioScope.launch {
            try {
                val outcome = ManagedTrackingController.flushPendingLocations(ctx, timeoutMs)
                withContext(Dispatchers.Main) {
                    result.success(outcome.toMap())
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    result.error("FLUSH_FAILED", e.message, null)
                }
            }
        }
    }

    private fun syncAuthCredentials(ctx: Context, call: MethodCall, result: MethodChannel.Result) {
        val accessToken = call.argument<String>("access_token")
        if (accessToken == null) {
            result.error("INVALID_ARGUMENTS", "access_token is required", null)
            return
        }
        val baseUrl = call.argument<String>("base_url")
        val endpointPath = call.argument<String>("endpoint_path")
        val empId = call.argument<String>("emp_id")
        val rawHeaders = call.argument<Map<*, *>>("headers")
        val headers = if (rawHeaders != null) {
            linkedMapOf<String, String>().also { out ->
                rawHeaders.forEach { (k, v) ->
                    if (k != null && v != null) out[k.toString()] = v.toString()
                }
            }
        } else {
            null
        }

        ioScope.launch {
            try {
                val changed = ManagedTrackingController.syncAuthCredentials(
                    ctx,
                    accessToken = accessToken,
                    baseUrl = baseUrl,
                    endpointPath = endpointPath,
                    empId = empId,
                    headers = headers
                )
                withContext(Dispatchers.Main) {
                    result.success(changed)
                }
            } catch (e: IllegalArgumentException) {
                withContext(Dispatchers.Main) {
                    result.error("INVALID_ARGUMENTS", e.message, null)
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    result.error("SYNC_AUTH_FAILED", e.message, null)
                }
            }
        }
    }

    private fun getTrackingStatus(ctx: Context, result: MethodChannel.Result) {
        ioScope.launch {
            val status = ManagedTrackingController.getTrackingStatus(ctx)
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

    override fun onLocationUpdate(location: Location) =
        FlutterBackgroundManager.sendLocation(appContext, location)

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
