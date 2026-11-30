package com.icapps.background_location_tracker.utils

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.pm.PackageInfoCompat

internal data class OemSettingsOutcome(
    val opened: Boolean,
    val manufacturer: String,
    val componentOpened: String?,
    val usedFallback: Boolean,
    val acknowledged: Boolean
) {
    fun toMap(): Map<String, Any?> = mapOf(
        "opened" to opened,
        "manufacturer" to manufacturer,
        "component_opened" to componentOpened,
        "used_fallback" to usedFallback,
        "acknowledged" to acknowledged
    )
}

internal object OemPowerHelper {

    @Volatile
    internal var manufacturerProvider: () -> String = { Build.MANUFACTURER.orEmpty() }

    @Volatile
    internal var brandProvider: () -> String = { Build.BRAND.orEmpty() }

    @Volatile
    internal var activityStarter: (Context, Intent) -> Unit = { ctx, intent ->
        ctx.startActivity(intent)
    }

    internal fun resetTestHooks() {
        manufacturerProvider = { Build.MANUFACTURER.orEmpty() }
        brandProvider = { Build.BRAND.orEmpty() }
        activityStarter = { ctx, intent -> ctx.startActivity(intent) }
    }

    fun normalizedOemKey(
        manufacturer: String = manufacturerProvider(),
        brand: String = brandProvider()
    ): String {
        val m = manufacturer.trim().lowercase()
        val b = brand.trim().lowercase()
        return when {
            b.contains("iqoo") || m.contains("iqoo") -> "iqoo"
            b.contains("vivo") || m.contains("vivo") -> "vivo"
            b.contains("oneplus") || m.contains("oneplus") -> "oneplus"
            b.contains("realme") || m.contains("realme") -> "realme"
            b.contains("oppo") || m.contains("oppo") -> "oppo"
            b.contains("samsung") || m.contains("samsung") -> "samsung"
            b.contains("poco") || m.contains("poco") -> "poco"
            b.contains("redmi") || m.contains("redmi") -> "redmi"
            b.contains("xiaomi") || m.contains("xiaomi") -> "xiaomi"
            b.contains("motorola") || m.contains("motorola") || b.contains("moto") -> "motorola"
            b.contains("nothing") || m.contains("nothing") -> "nothing"
            b.contains("google") || m.contains("google") -> "google"
            m.isNotEmpty() -> m
            b.isNotEmpty() -> b
            else -> "unknown"
        }
    }

    fun isAggressiveOem(
        manufacturer: String = manufacturerProvider(),
        brand: String = brandProvider()
    ): Boolean {
        return when (normalizedOemKey(manufacturer, brand)) {
            "samsung", "oneplus", "oppo", "realme", "vivo", "iqoo", "xiaomi", "redmi", "poco" -> true
            else -> false
        }
    }

    internal fun candidateComponentsFor(oemKey: String): List<ComponentName> {
        return when (oemKey) {
            "samsung" -> listOf(
                ComponentName("com.samsung.android.lool", "com.samsung.android.sm.battery.ui.BatteryActivity"),
                ComponentName("com.samsung.android.lool", "com.samsung.android.sm.ui.battery.BatteryActivity"),
                ComponentName("com.samsung.android.sm", "com.samsung.android.sm.battery.ui.BatteryActivity"),
                ComponentName("com.samsung.android.sm_cn", "com.samsung.android.sm.ui.ram.AutoRunActivity")
            )

            // OnePlus OxygenOS 12-16 uses ColorOS/OPlus packages first, then legacy com.oneplus.security
            "oneplus" -> listOf(
                ComponentName("com.oplus.battery", "com.oplus.powermanager.fuelgaue.PowerUsageModelActivity"),
                ComponentName("com.oplus.safecenter", "com.oplus.safecenter.permission.startup.StartupAppListActivity"),
                ComponentName("com.oneplus.security", "com.oneplus.security.chainlaunch.view.ChainLaunchAppListActivity")
            )

            "oppo", "realme" -> listOf(
                ComponentName("com.oplus.battery", "com.oplus.powermanager.fuelgaue.PowerUsageModelActivity"),
                ComponentName("com.oplus.safecenter", "com.oplus.safecenter.permission.startup.StartupAppListActivity"),
                ComponentName("com.coloros.safecenter", "com.coloros.safecenter.permission.startup.StartupAppListActivity"),
                ComponentName("com.coloros.safecenter", "com.coloros.safecenter.startupapp.StartupAppListActivity"),
                ComponentName("com.coloros.oppoguardelf", "com.coloros.powermanager.fuelgaue.PowerUsageModelActivity")
            )

            "vivo", "iqoo" -> listOf(
                ComponentName("com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.AddWhiteListActivity"),
                ComponentName("com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.BgStartUpManager"),
                ComponentName("com.iqoo.powersaving", "com.iqoo.powersaving.PowerSavingManagerActivity"),
                ComponentName("com.vivo.permissionmanager", "com.vivo.permissionmanager.activity.BgStartUpManagerActivity"),
                ComponentName("com.vivo.abe", "com.vivo.applicationbehaviorengine.ui.ExcessivePowerManagerActivity")
            )

            "xiaomi", "redmi", "poco" -> listOf(
                ComponentName("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity"),
                ComponentName("com.miui.powerkeeper", "com.miui.powerkeeper.ui.HiddenAppsConfigActivity")
            )

            else -> emptyList()
        }
    }

    fun getAppVersionCode(context: Context): Long {
        return try {
            val info = context.packageManager.getPackageInfo(context.packageName, 0)
            PackageInfoCompat.getLongVersionCode(info)
        } catch (_: Exception) {
            0L
        }
    }

    fun isAcknowledged(context: Context): Boolean {
        return SharedPrefsUtil.isOemSetupAcknowledged(context, getAppVersionCode(context))
    }

    fun markAcknowledged(context: Context, acknowledged: Boolean = true) {
        SharedPrefsUtil.saveOemSetupAcknowledged(context, getAppVersionCode(context), acknowledged)
    }

    fun isIgnoringBatteryOptimizations(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return true
        val pm = context.applicationContext.getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager
            ?: return true
        return pm.isIgnoringBatteryOptimizations(context.packageName)
    }

    fun oemNeedsManualSetup(context: Context, ignoringBatteryOpt: Boolean): Boolean {
        return isAggressiveOem() && !ignoringBatteryOpt && !isAcknowledged(context)
    }

    fun openBatterySettings(
        context: Context,
        markAcknowledgedFlag: Boolean = false
    ): OemSettingsOutcome {
        val appCtx = context.applicationContext
        val oemKey = normalizedOemKey()
        val pm = appCtx.packageManager

        if (markAcknowledgedFlag) {
            markAcknowledged(appCtx, true)
        }

        for (component in candidateComponentsFor(oemKey)) {
            val intent = Intent().apply {
                this.component = component
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (isResolvable(pm, intent)) {
                val started = runCatching { activityStarter(appCtx, intent) }.isSuccess
                if (started) {
                    return OemSettingsOutcome(
                        opened = true,
                        manufacturer = oemKey,
                        componentOpened = component.flattenToShortString(),
                        usedFallback = false,
                        acknowledged = isAcknowledged(appCtx)
                    )
                }
            }
        }

        // Fallback 1: Standard Android battery optimization settings list
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val batteryOptIntent = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (isResolvable(pm, batteryOptIntent)) {
                val started = runCatching { activityStarter(appCtx, batteryOptIntent) }.isSuccess
                if (started) {
                    return OemSettingsOutcome(
                        opened = true,
                        manufacturer = oemKey,
                        componentOpened = Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS,
                        usedFallback = true,
                        acknowledged = isAcknowledged(appCtx)
                    )
                }
            }
        }

        // Fallback 2: App details settings page
        val appDetailsIntent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.fromParts("package", appCtx.packageName, null)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val detailsOpened = if (isResolvable(pm, appDetailsIntent)) {
            runCatching { activityStarter(appCtx, appDetailsIntent) }.isSuccess
        } else {
            false
        }
        return OemSettingsOutcome(
            opened = detailsOpened,
            manufacturer = oemKey,
            componentOpened = if (detailsOpened) Settings.ACTION_APPLICATION_DETAILS_SETTINGS else null,
            usedFallback = true,
            acknowledged = isAcknowledged(appCtx)
        )
    }

    @Suppress("DEPRECATION")
    private fun isResolvable(pm: PackageManager, intent: Intent): Boolean {
        return pm.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY) != null
    }
}
