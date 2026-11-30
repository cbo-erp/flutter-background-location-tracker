package com.icapps.background_location_tracker.delivery

import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.icapps.background_location_tracker.utils.SharedPrefsUtil
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class BootCompletedReceiverTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        BootCompletedReceiver.resetTestHooks()
        SharedPrefsUtil.saveIsTracking(context, false)
        PendingDeliveryStore.getInstance(context).clearAll()
    }

    @After
    fun tearDown() {
        BootCompletedReceiver.resetTestHooks()
        SharedPrefsUtil.saveIsTracking(context, false)
        PendingDeliveryStore.getInstance(context).clearAll()
    }

    @Test
    fun `active tracking on boot re-registers FLP and posts recovery notification if FGS blocked`() {
        SharedPrefsUtil.saveIsTracking(context, true)
        var flpRegistered = false
        var watchdogScheduled = false
        var recoveryPosted = false

        BootCompletedReceiver.flpRegistrar = { flpRegistered = true }
        BootCompletedReceiver.watchdogScheduler = { watchdogScheduled = true }
        BootCompletedReceiver.deliveryEnqueuer = {}
        BootCompletedReceiver.fgsStarter = { throw SecurityException("FGS blocked on boot") }
        BootCompletedReceiver.recoveryNotifier = { _, _ -> recoveryPosted = true }

        BootCompletedReceiver.handleBoot(context, Intent.ACTION_BOOT_COMPLETED)

        assertTrue(flpRegistered)
        assertTrue(watchdogScheduled)
        assertTrue(recoveryPosted)
    }

    @Test
    fun `inactive tracking on boot ignores FGS start`() {
        var fgsAttempted = false
        BootCompletedReceiver.fgsStarter = {
            fgsAttempted = true
            true
        }
        BootCompletedReceiver.handleBoot(context, Intent.ACTION_MY_PACKAGE_REPLACED)
        assertFalse(fgsAttempted)
    }
}
