package com.icapps.background_location_tracker.utils

import android.content.Context
import androidx.core.app.NotificationCompat
import androidx.test.core.app.ApplicationProvider
import com.icapps.background_location_tracker.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class NotificationUtilTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences("background_location_tracker", Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
    }

    @Test
    fun defaultSmallIconUsesBundledMonochromeVectorDrawable() {
        val icon = NotificationUtil.resolveSmallIcon(context)
        assertEquals(R.drawable.ic_stat_location_tracker, icon)
    }

    @Test
    fun unknownCustomIconNameFallsBackToMonochromeVectorDrawable() {
        SharedPrefsUtil.saveNotificationConfig(
            ctx = context,
            notificationBody = "Tracking active",
            notificationIcon = "non_existent_icon_xyz",
            cancelTrackingActionText = "Stop",
            enableNotificationLocationUpdates = false,
            enableCancelTrackingAction = false
        )
        assertEquals(R.drawable.ic_stat_location_tracker, NotificationUtil.resolveSmallIcon(context))
    }

    @Test
    fun buildForegroundNotificationHandlesNullLaunchIntentAndUsesConfiguredTitle() {
        SharedPrefsUtil.saveNotificationConfig(
            ctx = context,
            notificationBody = "Shift active",
            notificationIcon = null,
            cancelTrackingActionText = "Stop",
            enableNotificationLocationUpdates = false,
            enableCancelTrackingAction = false,
            notificationTitle = "Managed Route Tracking"
        )

        val notification = NotificationUtil.buildForegroundNotification(context, null)
        assertNotNull(notification)
        assertEquals(
            "Managed Route Tracking",
            notification.extras.getString(NotificationCompat.EXTRA_TITLE)
        )
        assertEquals(
            "Shift active",
            notification.extras.getString(NotificationCompat.EXTRA_TEXT)
        )
        assertEquals(R.drawable.ic_stat_location_tracker, notification.smallIcon.resId)
    }

    @Test
    fun authRecoveryNotificationIsDeduplicatedOncePerShiftDate() {
        assertTrue(NotificationUtil.showAuthRecoveryNotification(context, "2026-11-29"))
        assertFalse(NotificationUtil.showAuthRecoveryNotification(context, "2026-11-29"))

        // Next day's shift can post again.
        assertTrue(NotificationUtil.showAuthRecoveryNotification(context, "2026-11-30"))

        // Clearing resets deduplication for the same date.
        NotificationUtil.clearAuthRecoveryNotification(context)
        assertTrue(NotificationUtil.showAuthRecoveryNotification(context, "2026-11-30"))
    }
}
