package com.icapps.background_location_tracker.utils

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.location.Location
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.icapps.background_location_tracker.R
import com.icapps.background_location_tracker.ext.getAppName
import com.icapps.background_location_tracker.ext.notificationManager
import com.icapps.background_location_tracker.service.LocationUpdatesService
import java.text.DateFormat
import java.util.Date

internal object NotificationUtil {

    internal const val CHANNEL_ID = "com_icapps_background_tracking_notification_channel"
    internal const val RECOVERY_CHANNEL_ID = "com_icapps_background_tracking_recovery_channel"

    internal const val NOTIFICATION_ID = 879848645
    internal const val AUTH_RECOVERY_NOTIFICATION_ID = 879848646
    internal const val TRACKING_RECOVERY_NOTIFICATION_ID = 879848647

    private const val DEFAULT_CHANNEL_NAME = "Background Tracking"
    private const val RECOVERY_CHANNEL_NAME = "Tracking Alerts"

    fun createNotificationChannels(context: Context, channelName: String = DEFAULT_CHANNEL_NAME) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val trackingChannel = NotificationChannel(
                CHANNEL_ID,
                channelName.ifBlank { DEFAULT_CHANNEL_NAME },
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                enableVibration(false)
                setSound(null, null)
            }
            val recoveryChannel = NotificationChannel(
                RECOVERY_CHANNEL_ID,
                RECOVERY_CHANNEL_NAME,
                NotificationManager.IMPORTANCE_DEFAULT
            )
            val manager = context.notificationManager()
            manager.createNotificationChannel(trackingChannel)
            manager.createNotificationChannel(recoveryChannel)
        }
    }

    internal fun resolveSmallIcon(context: Context): Int {
        val savedIconName = SharedPrefsUtil.getNotificationIcon(context)?.trim()
        if (!savedIconName.isNullOrEmpty()) {
            val resId = context.resources.getIdentifier(savedIconName, "drawable", context.packageName)
            if (resId != 0) {
                return resId
            }
        }
        return R.drawable.ic_stat_location_tracker
    }

    private fun buildLaunchPendingIntent(context: Context, requestCode: Int): PendingIntent? {
        val launchIntent = context.packageManager?.getLaunchIntentForPackage(context.packageName)
            ?: return null
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }
        return PendingIntent.getActivity(context, requestCode, launchIntent, flags)
    }

    internal fun buildForegroundNotification(context: Context, location: Location?): Notification {
        createNotificationChannels(context)

        val cancelIntent = Intent(context, LocationUpdatesService::class.java).apply {
            putExtra(LocationUpdatesService.EXTRA_STARTED_FROM_NOTIFICATION, true)
        }
        val cancelFlags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }
        val cancelTrackingIntent = PendingIntent.getService(context, 0, cancelIntent, cancelFlags)
        val clickPendingIntent = buildLaunchPendingIntent(context, 1)

        val title: String
        val body: String
        if (SharedPrefsUtil.isNotificationLocationUpdatesEnabled(context) && location != null) {
            title = String.format(
                "Location Update: %s",
                DateFormat.getDateTimeInstance().format(Date())
            )
            body = "(${location.latitude}, ${location.longitude})"
        } else {
            title = SharedPrefsUtil.getNotificationTitle(context)?.takeIf { it.isNotBlank() }
                ?: runCatching { context.getAppName() }.getOrDefault(DEFAULT_CHANNEL_NAME)
            body = SharedPrefsUtil.getNotificationBody(context)
        }

        val builder = NotificationCompat.Builder(context, CHANNEL_ID)
            .setContentTitle(title)
            .setContentText(body)
            .setAutoCancel(false)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setSmallIcon(resolveSmallIcon(context))
            .setTicker(body)
            .setVibrate(null)
            .setDefaults(0)
            .setSound(null)
            .setWhen(System.currentTimeMillis())
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)

        if (clickPendingIntent != null) {
            builder.setContentIntent(clickPendingIntent)
        }

        if (SharedPrefsUtil.isCancelTrackingActionEnabled(context)) {
            builder.addAction(
                0,
                SharedPrefsUtil.getCancelTrackingActionText(context),
                cancelTrackingIntent
            )
        }

        return builder.build()
    }

    fun showNotification(context: Context, location: Location?) {
        val notification = buildForegroundNotification(context, location)
        context.notificationManager().notify(NOTIFICATION_ID, notification)
    }

    fun startForeground(service: Service, location: Location?) {
        val notification = buildForegroundNotification(service, location)
        val serviceType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
        } else {
            0
        }
        ServiceCompat.startForeground(service, NOTIFICATION_ID, notification, serviceType)
    }

    /**
     * Posts an authentication-recovery notification at most once per [shiftDateYmd].
     * Returns true if posted, false if already posted for the same shift date.
     */
    fun showAuthRecoveryNotification(context: Context, shiftDateYmd: String): Boolean {
        val lastNotified = SharedPrefsUtil.getAuthRecoveryNotifiedDate(context)
        if (lastNotified == shiftDateYmd) {
            return false
        }
        createNotificationChannels(context)
        val clickPendingIntent = buildLaunchPendingIntent(context, 2)
        val title = runCatching { context.getAppName() }.getOrDefault(DEFAULT_CHANNEL_NAME)
        val body = "Session expired. Tap to reopen and resume location sync."
        val builder = NotificationCompat.Builder(context, RECOVERY_CHANNEL_ID)
            .setContentTitle(title)
            .setContentText(body)
            .setSmallIcon(resolveSmallIcon(context))
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
        if (clickPendingIntent != null) {
            builder.setContentIntent(clickPendingIntent)
        }
        context.notificationManager().notify(AUTH_RECOVERY_NOTIFICATION_ID, builder.build())
        SharedPrefsUtil.saveAuthRecoveryNotifiedDate(context, shiftDateYmd)
        return true
    }

    fun clearAuthRecoveryNotification(context: Context) {
        context.notificationManager().cancel(AUTH_RECOVERY_NOTIFICATION_ID)
        SharedPrefsUtil.saveAuthRecoveryNotifiedDate(context, null)
    }

    fun showTrackingRecoveryNotification(context: Context, reason: String) {
        createNotificationChannels(context)
        val clickPendingIntent = buildLaunchPendingIntent(context, 3)
        val title = runCatching { context.getAppName() }.getOrDefault(DEFAULT_CHANNEL_NAME)
        val body = "Background location tracking paused ($reason). Tap to resume."
        val builder = NotificationCompat.Builder(context, RECOVERY_CHANNEL_ID)
            .setContentTitle(title)
            .setContentText(body)
            .setSmallIcon(resolveSmallIcon(context))
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
        if (clickPendingIntent != null) {
            builder.setContentIntent(clickPendingIntent)
        }
        context.notificationManager().notify(TRACKING_RECOVERY_NOTIFICATION_ID, builder.build())
    }

    fun cancelTrackingNotification(context: Context) {
        context.notificationManager().cancel(NOTIFICATION_ID)
    }

    fun cancelRecoveryNotifications(context: Context) {
        val manager = context.notificationManager()
        manager.cancel(AUTH_RECOVERY_NOTIFICATION_ID)
        manager.cancel(TRACKING_RECOVERY_NOTIFICATION_ID)
        SharedPrefsUtil.saveAuthRecoveryNotifiedDate(context, null)
    }
}
