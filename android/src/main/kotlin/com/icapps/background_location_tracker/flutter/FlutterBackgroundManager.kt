package com.icapps.background_location_tracker.flutter

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.icapps.background_location_tracker.BackgroundLocationTrackerPlugin
import com.icapps.background_location_tracker.delivery.PendingDelivery
import com.icapps.background_location_tracker.utils.Logger
import com.icapps.background_location_tracker.utils.SharedPrefsUtil
import io.flutter.embedding.engine.FlutterEngine
import io.flutter.embedding.engine.dart.DartExecutor
import io.flutter.embedding.engine.loader.FlutterLoader
import io.flutter.plugin.common.MethodChannel
import io.flutter.view.FlutterCallbackInformation
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal enum class DeliveryResult {
    ACKED,
    NACKED,
    ENGINE_UNAVAILABLE
}

internal object FlutterBackgroundManager {
    private const val TAG = "BackgroundManager"
    private const val BACKGROUND_CHANNEL_NAME =
        "com.icapps.background_location_tracker/background_channel"
    private const val INIT_TIMEOUT_MS = 15_000L
    private const val ACK_TIMEOUT_MS = 30_000L

    private val flutterLoader = FlutterLoader()
    private var backgroundChannel: MethodChannel? = null
    private var isInitialized = false
    private var isSettingUp = false
    private var initDeferred: CompletableDeferred<Boolean>? = null
    private var activeAckDeferred: CompletableDeferred<DeliveryResult>? = null

    private fun getInitializedFlutterEngine(ctx: Context): FlutterEngine {
        Logger.debug(TAG, "Getting Flutter engine")
        return BackgroundLocationTrackerPlugin.getFlutterEngine(ctx.applicationContext)
    }

    suspend fun sendLocationToChannel(ctx: Context, delivery: PendingDelivery): DeliveryResult {
        val appCtx = ctx.applicationContext
        if (!SharedPrefsUtil.hasCallbackHandle(appCtx)) {
            Logger.warning(TAG, "No callback handle registered; cannot deliver update")
            return DeliveryResult.ENGINE_UNAVAILABLE
        }

        val ready = withContext(Dispatchers.Main) {
            ensureInitializedOnMain(appCtx)
        }
        if (!ready) {
            return DeliveryResult.ENGINE_UNAVAILABLE
        }

        val data = hashMapOf<String, Any>(
            "lat" to delivery.lat,
            "lon" to delivery.lon,
            "alt" to delivery.alt,
            "vertical_accuracy" to delivery.verticalAccuracy,
            "horizontal_accuracy" to delivery.horizontalAccuracy,
            "course" to delivery.course,
            "course_accuracy" to delivery.courseAccuracy,
            "speed" to delivery.speed,
            "speed_accuracy" to delivery.speedAccuracy,
            "timestamp_ms" to delivery.timestampMs,
            "is_mock" to delivery.isMock,
            "logging_enabled" to SharedPrefsUtil.isLoggingEnabled(appCtx)
        )

        val ackDeferred = CompletableDeferred<DeliveryResult>()
        val sent = withContext(Dispatchers.Main) {
            val channel = backgroundChannel
            if (channel == null || !isInitialized) {
                false
            } else {
                activeAckDeferred = ackDeferred
                try {
                    channel.invokeMethod("onLocationUpdate", data, object : MethodChannel.Result {
                        override fun success(result: Any?) {
                            val acked = result == true
                            ackDeferred.complete(if (acked) DeliveryResult.ACKED else DeliveryResult.NACKED)
                        }

                        override fun error(
                            errorCode: String,
                            errorMessage: String?,
                            errorDetails: Any?
                        ) {
                            Logger.warning(
                                TAG,
                                "Dart callback error: $errorCode - $errorMessage"
                            )
                            ackDeferred.complete(DeliveryResult.NACKED)
                        }

                        override fun notImplemented() {
                            Logger.warning(TAG, "onLocationUpdate not implemented on Dart channel")
                            ackDeferred.complete(DeliveryResult.NACKED)
                        }
                    })
                    true
                } catch (e: Exception) {
                    Logger.warning(TAG, "Failed invoking onLocationUpdate: ${e.message}")
                    false
                }
            }
        }
        if (!sent) {
            activeAckDeferred = null
            return DeliveryResult.ENGINE_UNAVAILABLE
        }

        val outcome = withTimeoutOrNull(ACK_TIMEOUT_MS) {
            ackDeferred.await()
        } ?: DeliveryResult.ENGINE_UNAVAILABLE
        if (activeAckDeferred === ackDeferred) {
            activeAckDeferred = null
        }
        return outcome
    }

    private suspend fun ensureInitializedOnMain(ctx: Context): Boolean {
        if (isInitialized && backgroundChannel != null) {
            return true
        }

        val existingDeferred = initDeferred
        val deferred = if (isSettingUp && existingDeferred != null) {
            existingDeferred
        } else {
            val created = CompletableDeferred<Boolean>()
            initDeferred = created
            startSetupOnMain(ctx, created)
            created
        }

        return withTimeoutOrNull(INIT_TIMEOUT_MS) {
            deferred.await()
        } ?: run {
            Logger.warning(TAG, "Timed out waiting for background Dart isolate initialization")
            isSettingUp = false
            false
        }
    }

    private fun startSetupOnMain(ctx: Context, deferred: CompletableDeferred<Boolean>) {
        isSettingUp = true
        Logger.debug(TAG, "Setting up background channel and dart executor")
        val engine = getInitializedFlutterEngine(ctx)

        backgroundChannel = MethodChannel(engine.dartExecutor, BACKGROUND_CHANNEL_NAME).apply {
            setMethodCallHandler { call, result ->
                when (call.method) {
                    "initialized" -> {
                        Logger.debug(TAG, "Dart background isolate initialized")
                        isInitialized = true
                        isSettingUp = false
                        result.success(true)
                        deferred.complete(true)
                    }
                    else -> result.notImplemented()
                }
            }
        }

        if (engine.dartExecutor.isExecutingDart) {
            Logger.debug(TAG, "DartExecutor already running, reusing existing executor")
            isInitialized = true
            isSettingUp = false
            deferred.complete(true)
            return
        }

        if (!flutterLoader.initialized()) {
            Logger.debug(TAG, "Initializing FlutterLoader")
            flutterLoader.startInitialization(ctx)
        }

        flutterLoader.ensureInitializationCompleteAsync(ctx, null, Handler(Looper.getMainLooper())) {
            val callbackHandle = SharedPrefsUtil.getCallbackHandle(ctx)
            val callbackInfo = FlutterCallbackInformation.lookupCallbackInformation(callbackHandle)
            if (callbackInfo == null) {
                Logger.error(TAG, "Unable to resolve FlutterCallbackInformation for handle=$callbackHandle")
                isSettingUp = false
                deferred.complete(false)
                return@ensureInitializationCompleteAsync
            }
            val dartBundlePath = flutterLoader.findAppBundlePath()
            try {
                engine.dartExecutor.executeDartCallback(
                    DartExecutor.DartCallback(ctx.assets, dartBundlePath, callbackInfo)
                )
            } catch (e: Exception) {
                Logger.error(TAG, "Error executing Dart callback: ${e.message}")
                isSettingUp = false
                deferred.complete(false)
            }
        }
    }

    fun cleanup() {
        Logger.debug(TAG, "Cleaning up background resources")
        isInitialized = false
        isSettingUp = false
        initDeferred?.complete(false)
        initDeferred = null
        activeAckDeferred?.complete(DeliveryResult.ENGINE_UNAVAILABLE)
        activeAckDeferred = null
        backgroundChannel?.setMethodCallHandler(null)
        backgroundChannel = null
    }

    fun forceCleanup() {
        Logger.debug(TAG, "Force cleaning up all background resources")
        cleanup()
        BackgroundLocationTrackerPlugin.cleanupFlutterEngine()
    }
}
