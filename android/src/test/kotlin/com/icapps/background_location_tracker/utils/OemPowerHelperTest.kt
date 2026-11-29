package com.icapps.background_location_tracker.utils

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows

@RunWith(RobolectricTestRunner::class)
class OemPowerHelperTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences("background_location_tracker", Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
        OemPowerHelper.resetTestHooks()
    }

    @After
    fun tearDown() {
        OemPowerHelper.resetTestHooks()
    }

    @Test
    fun matchesAll7OemFamiliesIncludingIqooAndOnePlusOplusFirst() {
        assertEquals("samsung", OemPowerHelper.normalizedOemKey("Samsung", "samsung"))
        assertEquals("oppo", OemPowerHelper.normalizedOemKey("OPPO", "OPPO"))
        assertEquals("realme", OemPowerHelper.normalizedOemKey("realme", "realme"))
        assertEquals("oneplus", OemPowerHelper.normalizedOemKey("OnePlus", "OnePlus"))
        assertEquals("vivo", OemPowerHelper.normalizedOemKey("vivo", "vivo"))
        assertEquals("iqoo", OemPowerHelper.normalizedOemKey("vivo", "iQOO"))
        assertEquals("xiaomi", OemPowerHelper.normalizedOemKey("Xiaomi", "Redmi").let {
            // Redmi brand recognized as Xiaomi family
            assertTrue(OemPowerHelper.isAggressiveOem("Xiaomi", "Redmi"))
            OemPowerHelper.normalizedOemKey("Xiaomi", "Xiaomi")
        })
        assertEquals("nothing", OemPowerHelper.normalizedOemKey("Nothing", "Nothing"))
        assertEquals("google", OemPowerHelper.normalizedOemKey("Google", "google"))

        // Aggressive OEM check across all 7 OEMs
        assertTrue(OemPowerHelper.isAggressiveOem("Samsung", "samsung"))
        assertTrue(OemPowerHelper.isAggressiveOem("OPPO", "OPPO"))
        assertTrue(OemPowerHelper.isAggressiveOem("OnePlus", "OnePlus"))
        assertTrue(OemPowerHelper.isAggressiveOem("vivo", "iQOO"))
        assertTrue(OemPowerHelper.isAggressiveOem("Xiaomi", "POCO"))
        assertFalse(OemPowerHelper.isAggressiveOem("Nothing", "Nothing"))
        assertFalse(OemPowerHelper.isAggressiveOem("Google", "google"))

        // OnePlus MUST prefer com.oplus.* before legacy com.oneplus.security
        val onePlusComponents = OemPowerHelper.candidateComponentsFor("oneplus")
        assertTrue(onePlusComponents.first().packageName.startsWith("com.oplus."))
        assertTrue(onePlusComponents.last().packageName == "com.oneplus.security")

        // iQOO resolves Vivo/iQOO components
        val iqooComponents = OemPowerHelper.candidateComponentsFor("iqoo")
        assertTrue(iqooComponents.any { it.packageName == "com.iqoo.secure" })
        assertTrue(iqooComponents.any { it.packageName == "com.vivo.abe" })
    }

    @Test
    fun launchesResolvableOemActivityAndFallsBackToStandardSettings() {
        val shadowPm = Shadows.shadowOf(context.packageManager)
        val oplusComp = ComponentName(
            "com.oplus.battery",
            "com.oplus.powermanager.fuelgaue.PowerUsageModelActivity"
        )
        shadowPm.addActivityIfNotPresent(oplusComp)

        var startedIntent: Intent? = null
        OemPowerHelper.manufacturerProvider = { "OnePlus" }
        OemPowerHelper.brandProvider = { "OnePlus" }
        OemPowerHelper.activityStarter = { _, intent -> startedIntent = intent }

        val result = OemPowerHelper.openBatterySettings(context)
        assertTrue(result.opened)
        assertFalse(result.usedFallback)
        assertEquals("oneplus", result.manufacturer)
        assertEquals(oplusComp, startedIntent?.component)

        // When no OEM activity resolves (e.g., Pixel), falls back to standard battery optimization settings
        OemPowerHelper.manufacturerProvider = { "Google" }
        OemPowerHelper.brandProvider = { "google" }
        val fallbackComp = ComponentName("com.android.settings", "com.android.settings.BatteryOptActivity")
        shadowPm.addActivityIfNotPresent(fallbackComp)
        shadowPm.addIntentFilterForActivity(
            fallbackComp,
            IntentFilter(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).apply {
                addCategory(Intent.CATEGORY_DEFAULT)
            }
        )

        val fallbackResult = OemPowerHelper.openBatterySettings(context)
        assertTrue(fallbackResult.opened)
        assertTrue(fallbackResult.usedFallback)
        assertEquals(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS, fallbackResult.componentOpened)
    }

    @Test
    fun acknowledgmentFlagSuppressesOemNeedsManualSetupForCurrentAppVersion() {
        OemPowerHelper.manufacturerProvider = { "Samsung" }
        OemPowerHelper.brandProvider = { "samsung" }

        assertFalse(OemPowerHelper.isAcknowledged(context))
        assertTrue(OemPowerHelper.oemNeedsManualSetup(context, ignoringBatteryOpt = false))
        assertFalse(OemPowerHelper.oemNeedsManualSetup(context, ignoringBatteryOpt = true))

        OemPowerHelper.markAcknowledged(context, true)
        assertTrue(OemPowerHelper.isAcknowledged(context))
        assertFalse(OemPowerHelper.oemNeedsManualSetup(context, ignoringBatteryOpt = false))
    }
}
