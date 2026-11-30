package com.icapps.background_location_tracker.utils

import android.content.Context
import java.util.concurrent.atomic.AtomicLong

internal object SharedPrefsUtil {
    private const val SHARED_PREFS_FILE_NAME = "background_location_tracker"

    private const val KEY_CALBACK_HANDLER =
        "background.location.tracker.manager.CALLBACK_DISPATCHER_HANDLE_KEY"
    private const val KEY_IS_TRACKING = "background.location.tracker.manager.IS_TRACKING"
    private const val KEY_LOGGING_ENABED = "background.location.tracker.manager.LOGGIN_ENABLED"
    private const val KEY_TRACKING_INTERVAL =
        "background.location.tracker.manager.TRACKING_INTERVAL"
    private const val KEY_DISTANCE_FILTER = "background.location.tracker.manager.DISTANCE_FILTER"
    private const val KEY_MAX_ACCURACY_METERS =
        "background.location.tracker.manager.MAX_ACCURACY_METERS"

    private const val KEY_NOTIFICATION_TITLE =
        "background.location.tracker.manager.NOTIFICATION_TITLE"
    private const val KEY_NOTIFICATION_BODY =
        "background.location.tracker.manager.NOTIFICATION_BODY"
    private const val KEY_NOTIFICATION_ICON =
        "background.location.tracker.manager.NOTIFICATION_ICON"
    private const val KEY_NOTIFICATION_LOCATION_UPDATES_ENABLED =
        "background.location.tracker.manager.ENABLE_NOTIFICATION_LOCATION_UPDATES"
    private const val KEY_CANCEL_TRACKING_ACTION_TEXT =
        "background.location.tracker.manager.ENABLE_CANCEL_TRACKING_TEXT"
    private const val KEY_CANCEL_TRACKING_ACTION_ENABLED =
        "background.location.tracker.manager.ENABLE_CANCEL_TRACKING_ACTION"

    private const val PREF_KEY_APP_AUTO_START =
        "background.location.tracker.manager.PREF_KEY_APP_AUTO_START"
    private const val KEY_OEM_SETUP_ACK_PREFIX =
        "background.location.tracker.manager.OEM_SETUP_ACK_"
    private const val KEY_CAPTURE_SEQ = "blt_capture_seq"

    const val DEFAULT_MAX_ACCURACY_METERS = 100f

    private val seqLock = Any()
    private var captureSeqCounter: AtomicLong? = null

    private fun Context.prefs() = getSharedPreferences(SHARED_PREFS_FILE_NAME, Context.MODE_PRIVATE)

    fun saveAutoStart(ctx: Context, value: Boolean) {
        ctx.prefs().edit().putBoolean(PREF_KEY_APP_AUTO_START, value).apply()
    }

    fun getAutoStart(ctx: Context): Boolean = ctx.prefs().getBoolean(PREF_KEY_APP_AUTO_START, false)

    fun saveOemSetupAcknowledged(ctx: Context, versionCode: Long, acknowledged: Boolean) {
        ctx.prefs().edit().putBoolean("$KEY_OEM_SETUP_ACK_PREFIX$versionCode", acknowledged).apply()
    }

    fun isOemSetupAcknowledged(ctx: Context, versionCode: Long): Boolean =
        ctx.prefs().getBoolean("$KEY_OEM_SETUP_ACK_PREFIX$versionCode", false)

    fun saveCallbackDispatcherHandleKey(ctx: Context, callbackHandle: Long) {
        ctx.prefs().edit().putLong(KEY_CALBACK_HANDLER, callbackHandle).apply()
    }

    fun getCallbackHandle(ctx: Context): Long = ctx.prefs().getLong(KEY_CALBACK_HANDLER, -1L)

    fun hasCallbackHandle(ctx: Context) = ctx.prefs().contains(KEY_CALBACK_HANDLER)

    fun saveIsTracking(ctx: Context, isTracking: Boolean) {
        ctx.prefs().edit().putBoolean(KEY_IS_TRACKING, isTracking).apply()
    }

    fun isTracking(ctx: Context): Boolean = ctx.prefs().getBoolean(KEY_IS_TRACKING, false)

    fun saveLoggingEnabled(ctx: Context, enabled: Boolean) {
        ctx.prefs().edit().putBoolean(KEY_LOGGING_ENABED, enabled).apply()
    }

    fun isLoggingEnabled(ctx: Context): Boolean = ctx.prefs().getBoolean(KEY_LOGGING_ENABED, false)

    fun saveTrackingInterval(ctx: Context, interval: Long) {
        ctx.prefs().edit().putLong(KEY_TRACKING_INTERVAL, interval).apply()
    }

    fun trackingInterval(ctx: Context): Long = ctx.prefs().getLong(KEY_TRACKING_INTERVAL, 10000L)

    fun saveDistanceFilter(ctx: Context, filter: Float) {
        ctx.prefs().edit().putFloat(KEY_DISTANCE_FILTER, filter).apply()
    }

    fun distanceFilter(ctx: Context): Float = ctx.prefs().getFloat(KEY_DISTANCE_FILTER, 0.0f)

    fun saveMaxAccuracyMeters(ctx: Context, maxAccuracy: Float) {
        ctx.prefs().edit().putFloat(KEY_MAX_ACCURACY_METERS, maxAccuracy).apply()
    }

    fun maxAccuracyMeters(ctx: Context): Float =
        ctx.prefs().getFloat(KEY_MAX_ACCURACY_METERS, DEFAULT_MAX_ACCURACY_METERS)

    fun nextCaptureSequence(ctx: Context): Long {
        synchronized(seqLock) {
            val counter = captureSeqCounter ?: AtomicLong(ctx.prefs().getLong(KEY_CAPTURE_SEQ, 0L)).also {
                captureSeqCounter = it
            }
            val next = counter.incrementAndGet()
            ctx.prefs().edit().putLong(KEY_CAPTURE_SEQ, next).apply()
            return next
        }
    }

    fun saveNotificationTitle(ctx: Context, notificationTitle: String?) {
        val editor = ctx.prefs().edit()
        if (notificationTitle.isNullOrBlank()) {
            editor.remove(KEY_NOTIFICATION_TITLE)
        } else {
            editor.putString(KEY_NOTIFICATION_TITLE, notificationTitle)
        }
        editor.apply()
    }

    fun getNotificationTitle(ctx: Context): String? =
        ctx.prefs().getString(KEY_NOTIFICATION_TITLE, null)

    fun saveNotificationConfig(
        ctx: Context,
        notificationBody: String,
        notificationIcon: String?,
        cancelTrackingActionText: String,
        enableNotificationLocationUpdates: Boolean,
        enableCancelTrackingAction: Boolean,
        notificationTitle: String? = null
    ) {
        val editor = ctx.prefs()
            .edit()
            .putString(KEY_NOTIFICATION_BODY, notificationBody)
            .putString(KEY_NOTIFICATION_ICON, notificationIcon)
            .putString(KEY_CANCEL_TRACKING_ACTION_TEXT, cancelTrackingActionText)
            .putBoolean(
                KEY_NOTIFICATION_LOCATION_UPDATES_ENABLED,
                enableNotificationLocationUpdates
            )
            .putBoolean(KEY_CANCEL_TRACKING_ACTION_ENABLED, enableCancelTrackingAction)
        if (notificationTitle != null) {
            if (notificationTitle.isBlank()) {
                editor.remove(KEY_NOTIFICATION_TITLE)
            } else {
                editor.putString(KEY_NOTIFICATION_TITLE, notificationTitle)
            }
        }
        editor.apply()
    }

    fun getNotificationBody(ctx: Context): String =
        ctx.prefs().getString(KEY_NOTIFICATION_BODY, "Background tracking active. Tap to open.")!!

    fun getNotificationIcon(ctx: Context): String? =
        ctx.prefs().getString(KEY_NOTIFICATION_ICON, null)

    fun getCancelTrackingActionText(ctx: Context): String =
        ctx.prefs().getString(KEY_CANCEL_TRACKING_ACTION_TEXT, "Stop Tracking")!!

    fun isNotificationLocationUpdatesEnabled(ctx: Context): Boolean =
        ctx.prefs().getBoolean(KEY_NOTIFICATION_LOCATION_UPDATES_ENABLED, false)

    fun isCancelTrackingActionEnabled(ctx: Context): Boolean =
        ctx.prefs().getBoolean(KEY_CANCEL_TRACKING_ACTION_ENABLED, false)
}
