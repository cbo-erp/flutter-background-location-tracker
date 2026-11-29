package com.icapps.background_location_tracker.utils

import android.content.Context

internal enum class ActiveTrackingMode {
    NONE,
    LEGACY,
    MANAGED
}

internal object SharedPrefsUtil {
    private const val SHARED_PREFS_FILE_NAME = "background_location_tracker"

    private const val KEY_CALBACK_HANDLER =
        "background.location.tracker.manager.CALLBACK_DISPATCHER_HANDLE_KEY"
    private const val KEY_IS_TRACKING = "background.location.tracker.manager.IS_TRACKING"
    private const val KEY_ACTIVE_MODE = "background.location.tracker.manager.ACTIVE_MODE"
    private const val KEY_LOGGING_ENABED = "background.location.tracker.manager.LOGGIN_ENABLED"
    private const val KEY_TRACKING_INTERVAL =
        "background.location.tracker.manager.TRACKING_INTERVAL"
    private const val KEY_DISTANCE_FILTER = "background.location.tracker.manager.DISTANCE_FILTER"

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
    private const val KEY_AUTH_RECOVERY_NOTIFIED_DATE =
        "background.location.tracker.manager.AUTH_RECOVERY_NOTIFIED_DATE"
    private const val KEY_OEM_SETUP_ACK_PREFIX =
        "background.location.tracker.manager.OEM_SETUP_ACK_"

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

    fun saveAuthRecoveryNotifiedDate(ctx: Context, shiftDateYmd: String?) {
        val editor = ctx.prefs().edit()
        if (shiftDateYmd == null) {
            editor.remove(KEY_AUTH_RECOVERY_NOTIFIED_DATE)
        } else {
            editor.putString(KEY_AUTH_RECOVERY_NOTIFIED_DATE, shiftDateYmd)
        }
        editor.apply()
    }

    fun getAuthRecoveryNotifiedDate(ctx: Context): String? =
        ctx.prefs().getString(KEY_AUTH_RECOVERY_NOTIFIED_DATE, null)

    fun saveActiveMode(ctx: Context, mode: ActiveTrackingMode) {
        ctx.prefs().edit().putString(KEY_ACTIVE_MODE, mode.name).apply()
    }

    fun getActiveMode(ctx: Context): ActiveTrackingMode {
        val raw = ctx.prefs().getString(KEY_ACTIVE_MODE, null)
        if (raw != null) {
            return runCatching { ActiveTrackingMode.valueOf(raw) }.getOrDefault(ActiveTrackingMode.NONE)
        }
        return if (isTracking(ctx)) ActiveTrackingMode.LEGACY else ActiveTrackingMode.NONE
    }

    fun saveCallbackDispatcherHandleKey(ctx: Context, callbackHandle: Long) {
        ctx.prefs()
            .edit()
            .putLong(KEY_CALBACK_HANDLER, callbackHandle)
            .apply()
    }

    fun getCallbackHandle(ctx: Context): Long = ctx.prefs().getLong(KEY_CALBACK_HANDLER, -1L)

    fun hasCallbackHandle(ctx: Context) = ctx.prefs().contains(KEY_CALBACK_HANDLER)

    fun saveIsTracking(ctx: Context, isTracking: Boolean) {
        ctx.prefs()
            .edit()
            .putBoolean(KEY_IS_TRACKING, isTracking)
            .apply()
    }

    fun isTracking(ctx: Context): Boolean = ctx.prefs().getBoolean(KEY_IS_TRACKING, false)

    fun saveLoggingEnabled(ctx: Context, isTracking: Boolean) {
        ctx.prefs()
            .edit()
            .putBoolean(KEY_LOGGING_ENABED, isTracking)
            .apply()
    }

    fun saveTrackingInterval(ctx: Context, interval: Long) {
        ctx.prefs()
            .edit()
            .putLong(KEY_TRACKING_INTERVAL, interval)
            .apply()
    }

    fun saveDistanceFilter(ctx: Context, filter: Float) {
        ctx.prefs()
            .edit()
            .putFloat(KEY_DISTANCE_FILTER, filter)
            .apply()
    }

    fun isLoggingEnabled(ctx: Context): Boolean = ctx.prefs().getBoolean(KEY_LOGGING_ENABED, false)

    fun trackingInterval(ctx: Context): Long = ctx.prefs().getLong(KEY_TRACKING_INTERVAL, 10000)

    fun distanceFilter(ctx: Context): Float = ctx.prefs().getFloat(KEY_DISTANCE_FILTER, 0.0f)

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
