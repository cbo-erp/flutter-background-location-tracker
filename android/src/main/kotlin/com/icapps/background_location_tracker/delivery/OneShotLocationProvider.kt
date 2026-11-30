package com.icapps.background_location_tracker.delivery

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.os.SystemClock
import androidx.core.content.ContextCompat
import androidx.core.location.LocationCompat
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.android.gms.tasks.CancellationTokenSource
import com.google.android.gms.tasks.Task
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

internal object OneShotLocationProvider {

    private const val CACHED_MAX_ACCURACY_METERS = 50f

    suspend fun getCurrentLocation(
        context: Context,
        timeoutMs: Long = 12_000L,
        maxAgeMs: Long = 20_000L
    ): Map<String, Any?>? {
        val appCtx = context.applicationContext
        val hasFine = ContextCompat.checkSelfPermission(
            appCtx,
            Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        val hasCoarse = ContextCompat.checkSelfPermission(
            appCtx,
            Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasFine && !hasCoarse) {
            throw SecurityException("Location permission denied")
        }

        val client = LocationServices.getFusedLocationProviderClient(appCtx)

        // 1. Check cached lastLocation if fresh & accurate enough (<= 50m, not mock)
        val cached = awaitTaskOrNull(client.lastLocation, 1_500L)
        if (cached != null && isUsableLocation(cached)) {
            val ageMs = computeAgeMs(cached)
            if (ageMs in 0L..maxAgeMs && cached.hasAccuracy() && cached.accuracy <= CACHED_MAX_ACCURACY_METERS) {
                return locationToMap(cached)
            }
        }

        val safeTimeout = timeoutMs.coerceAtLeast(1_000L)
        val highBudgetMs = (safeTimeout * 70L) / 100L
        val balancedBudgetMs = (safeTimeout - highBudgetMs).coerceAtLeast(500L)

        // 2. High accuracy (70% timeout)
        if (hasFine) {
            val highFix = requestFreshFix(client, Priority.PRIORITY_HIGH_ACCURACY, highBudgetMs)
            if (highFix != null && isUsableLocation(highFix)) {
                return locationToMap(highFix)
            }
        }

        // 3. Balanced power fallback (30% timeout — indoor reliability)
        val balancedFix = requestFreshFix(client, Priority.PRIORITY_BALANCED_POWER_ACCURACY, balancedBudgetMs)
        if (balancedFix != null && isUsableLocation(balancedFix)) {
            return locationToMap(balancedFix)
        }

        return null
    }

    private suspend fun requestFreshFix(
        client: FusedLocationProviderClient,
        priority: Int,
        timeoutMs: Long
    ): Location? {
        val cts = CancellationTokenSource()
        return try {
            withTimeoutOrNull(timeoutMs) {
                suspendCancellableCoroutine<Location?> { cont ->
                    cont.invokeOnCancellation { cts.cancel() }
                    try {
                        client.getCurrentLocation(priority, cts.token)
                            .addOnSuccessListener { loc ->
                                if (cont.isActive) cont.resume(loc)
                            }
                            .addOnFailureListener {
                                if (cont.isActive) cont.resume(null)
                            }
                            .addOnCanceledListener {
                                if (cont.isActive) cont.resume(null)
                            }
                    } catch (_: SecurityException) {
                        if (cont.isActive) cont.resume(null)
                    }
                }
            }
        } finally {
            cts.cancel()
        }
    }

    private suspend fun <T> awaitTaskOrNull(task: Task<T>, timeoutMs: Long): T? {
        return withTimeoutOrNull(timeoutMs) {
            suspendCancellableCoroutine { cont ->
                task.addOnSuccessListener { result ->
                    if (cont.isActive) cont.resume(result)
                }.addOnFailureListener {
                    if (cont.isActive) cont.resume(null)
                }.addOnCanceledListener {
                    if (cont.isActive) cont.resume(null)
                }
            }
        }
    }

    private fun isUsableLocation(location: Location): Boolean {
        if (LocationCompat.isMock(location)) return false
        val lat = location.latitude
        val lon = location.longitude
        if (!lat.isFinite() || !lon.isFinite()) return false
        if (lat == 0.0 && lon == 0.0) return false
        if (lat < -90.0 || lat > 90.0 || lon < -180.0 || lon > 180.0) return false
        return true
    }

    private fun computeAgeMs(location: Location): Long {
        val elapsedNanos = location.elapsedRealtimeNanos
        if (elapsedNanos > 0L) {
            val nowNanos = SystemClock.elapsedRealtimeNanos()
            return ((nowNanos - elapsedNanos) / 1_000_000L).coerceAtLeast(0L)
        }
        return (System.currentTimeMillis() - location.time).coerceAtLeast(0L)
    }

    internal fun locationToMap(location: Location): Map<String, Any?> {
        return mapOf(
            "latitude" to location.latitude,
            "longitude" to location.longitude,
            "accuracy" to (if (location.hasAccuracy()) location.accuracy.toDouble() else -1.0),
            "altitude" to (if (location.hasAltitude()) location.altitude else 0.0),
            "speed" to (if (location.hasSpeed()) location.speed.toDouble() else -1.0),
            "heading" to (if (location.hasBearing()) location.bearing.toDouble() else -1.0),
            "timestamp_ms" to (if (location.time > 0L) location.time else System.currentTimeMillis()),
            "is_mock" to LocationCompat.isMock(location)
        )
    }
}
