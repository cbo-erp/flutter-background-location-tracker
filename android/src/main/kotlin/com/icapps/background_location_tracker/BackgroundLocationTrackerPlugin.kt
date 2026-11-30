package com.icapps.background_location_tracker

import android.content.Context
import androidx.lifecycle.Lifecycle
import com.icapps.background_location_tracker.flutter.FlutterBackgroundManager
import com.icapps.background_location_tracker.flutter.FlutterLifecycleAdapter
import com.icapps.background_location_tracker.utils.ActivityCounter
import com.icapps.background_location_tracker.utils.Logger
import com.icapps.background_location_tracker.utils.SharedPrefsUtil
import io.flutter.embedding.engine.FlutterEngine
import io.flutter.embedding.engine.plugins.FlutterPlugin
import io.flutter.embedding.engine.plugins.FlutterPlugin.FlutterPluginBinding
import io.flutter.embedding.engine.plugins.activity.ActivityAware
import io.flutter.embedding.engine.plugins.activity.ActivityPluginBinding
import io.flutter.plugin.common.MethodCall
import io.flutter.plugin.common.MethodChannel
import io.flutter.plugin.common.MethodChannel.MethodCallHandler
import io.flutter.plugin.common.MethodChannel.Result

class BackgroundLocationTrackerPlugin : FlutterPlugin, MethodCallHandler, ActivityAware {
    private var lifecycle: Lifecycle? = null
    private var methodCallHelper: MethodCallHelper? = null
    private var channel: MethodChannel? = null
    private var applicationContext: Context? = null

    override fun onAttachedToEngine(binding: FlutterPluginBinding) {
        applicationContext = binding.applicationContext
        channel = MethodChannel(binding.binaryMessenger, FOREGROUND_CHANNEL_NAME)
        channel?.setMethodCallHandler(this)

        if (methodCallHelper == null) {
            methodCallHelper = MethodCallHelper.getInstance(binding.applicationContext)
        }
    }

    override fun onDetachedFromEngine(binding: FlutterPluginBinding) {
        val ctx = applicationContext ?: binding.applicationContext
        channel?.setMethodCallHandler(null)
        channel = null
        applicationContext = null

        // Do not wipe the shared static background channel while legacy tracking is active.
        if (!SharedPrefsUtil.isTracking(ctx)) {
            FlutterBackgroundManager.cleanup()
        }
    }

    override fun onMethodCall(call: MethodCall, result: Result) {
        methodCallHelper?.handle(call, result)
    }

    override fun onAttachedToActivity(binding: ActivityPluginBinding) {
        lifecycle = FlutterLifecycleAdapter.getActivityLifecycle(binding)
        ActivityCounter.attach(binding.activity)
        if (methodCallHelper == null) {
            methodCallHelper = MethodCallHelper.getInstance(binding.activity.applicationContext)
        }
        methodCallHelper?.let {
            lifecycle?.removeObserver(it)
            lifecycle?.addObserver(it)
        }
    }

    override fun onDetachedFromActivity() {}

    override fun onReattachedToActivityForConfigChanges(binding: ActivityPluginBinding) {
        onAttachedToActivity(binding)
    }

    override fun onDetachedFromActivityForConfigChanges() {
        onDetachedFromActivity()
    }

    companion object {
        private const val TAG = "FBLTPlugin"
        private const val FOREGROUND_CHANNEL_NAME =
            "com.icapps.background_location_tracker/foreground_channel"

        private var flutterEngine: FlutterEngine? = null
        private var isEngineInitialized = false

        @Deprecated("Use FlutterEngine's plugin registry instead")
        private var pluginRegistrantCallback: ((FlutterEngine) -> Unit)? = null

        @JvmStatic
        @Deprecated("Use the Android embedding v2 instead")
        fun setPluginRegistrantCallback(callback: ((FlutterEngine) -> Unit)) {
            pluginRegistrantCallback = callback
        }

        @JvmStatic
        fun getFlutterEngine(context: Context): FlutterEngine {
            synchronized(this) {
                if (flutterEngine == null || !isEngineInitialized) {
                    Logger.debug(TAG, "Creating new Flutter engine for background execution")
                    flutterEngine = FlutterEngine(context).also { engine ->
                        @Suppress("DEPRECATION")
                        pluginRegistrantCallback?.invoke(engine)
                        isEngineInitialized = true
                        Logger.debug(TAG, "Flutter engine created and initialized")
                    }
                } else {
                    Logger.debug(TAG, "Reusing existing Flutter engine")
                }
                return flutterEngine!!
            }
        }

        @JvmStatic
        fun cleanupFlutterEngine() {
            synchronized(this) {
                flutterEngine?.let { engine ->
                    try {
                        Logger.debug(TAG, "Cleaning up Flutter engine")
                        if (engine.dartExecutor.isExecutingDart) {
                            engine.dartExecutor.onDetachedFromJNI()
                        }
                        engine.destroy()
                        Logger.debug(TAG, "Flutter engine destroyed")
                    } catch (e: Exception) {
                        Logger.debug(TAG, "Error during Flutter engine cleanup: ${e.message}")
                    }
                    flutterEngine = null
                    isEngineInitialized = false
                }
            }
        }
    }
}
