import Flutter
import UIKit
import CoreLocation
import UserNotifications

public class SwiftBackgroundLocationTrackerPlugin: FlutterPluginAppLifeCycleDelegate {

    static let identifier = "com.icapps.background_location_tracker"

    private static let flutterThreadLabelPrefix = "\(identifier).BackgroundLocationTracker"
    private static let trackingNotificationId = "\(identifier).tracking_notification"
    private static let drainQueue = DispatchQueue(label: "\(identifier).drain_queue")
    private static var isDraining = false

    private static var foregroundChannel: ForegroundChannel? = nil
    private static var backgroundMethodChannel: FlutterMethodChannel? = nil

    private static var flutterEngine: FlutterEngine? = nil
    private static var initializedBackgroundCallbacks = false
    private static var initializedBackgroundCallbacksStarted = false

    private static var pluginRegistrants: [(FlutterEngine) -> Void] = []

    private let locationManager = LocationManager.shared()
}

extension SwiftBackgroundLocationTrackerPlugin: FlutterPlugin {

    @objc
    public static func setPluginRegistrantCallback(_ callback: @escaping FlutterPluginRegistrantCallback) {
        pluginRegistrants.append(callback)
    }

    public static func register(with registrar: FlutterPluginRegistrar) {
        foregroundChannel = ForegroundChannel()
        let methodChannel = ForegroundChannel.createMethodChannel(binaryMessenger: registrar.messenger())
        let instance = SwiftBackgroundLocationTrackerPlugin()
        registrar.addMethodCallDelegate(instance, channel: methodChannel)
        registrar.addApplicationDelegate(instance)

        if SharedPrefsUtil.isTracking() && SharedPrefsUtil.restartAfterKill() {
            instance.locationManager.delegate = instance
            instance.locationManager.startUpdatingLocation()
            if CLLocationManager.significantLocationChangeMonitoringAvailable() {
                instance.locationManager.startMonitoringSignificantLocationChanges()
            }
            postTrackingNotification()
        }
    }

    public func handle(_ call: FlutterMethodCall, result: @escaping FlutterResult) {
        if call.method == "initialize" || call.method == "startTracking" || call.method == "stopTracking" || call.method == "isTracking" {
            locationManager.delegate = self
        }
        SwiftBackgroundLocationTrackerPlugin.foregroundChannel?.handle(call, result: result)
    }

    public static func postTrackingNotification() {
        guard #available(iOS 10.0, *) else { return }
        let center = UNUserNotificationCenter.current()
        center.getNotificationSettings { settings in
            let allowed = settings.authorizationStatus == .authorized || settings.authorizationStatus == .provisional
            guard allowed else { return }
            let content = UNMutableNotificationContent()
            content.title = Bundle.main.object(forInfoDictionaryKey: "CFBundleDisplayName") as? String
                ?? Bundle.main.object(forInfoDictionaryKey: "CFBundleName") as? String
                ?? "Background Tracking"
            content.body = "Background location tracking active."
            content.sound = nil
            if #available(iOS 15.0, *) {
                content.interruptionLevel = .passive
            }
            let request = UNNotificationRequest(identifier: trackingNotificationId, content: content, trigger: nil)
            center.add(request, withCompletionHandler: nil)
        }
    }

    public static func cancelTrackingNotification() {
        guard #available(iOS 10.0, *) else { return }
        let center = UNUserNotificationCenter.current()
        center.removeDeliveredNotifications(withIdentifiers: [trackingNotificationId])
        center.removePendingNotificationRequests(withIdentifiers: [trackingNotificationId])
    }

    public static func getFlutterEngine() -> FlutterEngine? {
        if flutterEngine == nil {
            let flutterEngine = FlutterEngine(name: flutterThreadLabelPrefix, project: nil, allowHeadlessExecution: true)

            guard let callbackHandle = SharedPrefsUtil.getCallbackHandle(),
                  let flutterCallbackInformation = FlutterCallbackCache.lookupCallbackInformation(callbackHandle) else {
                CustomLogger.log(message: "No flutter callback cache ...")
                return nil
            }
            let success = flutterEngine.run(
                withEntrypoint: flutterCallbackInformation.callbackName,
                libraryURI: flutterCallbackInformation.callbackLibraryPath
            )

            CustomLogger.log(message: "FlutterEngine.run returned `\(success)`")
            if success {
                for registrant in pluginRegistrants {
                    registrant(flutterEngine)
                }
                self.flutterEngine = flutterEngine
            } else {
                CustomLogger.log(message: "FlutterEngine.run returned `false` we will cleanup the flutterEngine")
                flutterEngine.destroyContext()
            }
        }
        return flutterEngine
    }

    public static func initBackgroundMethodChannel(flutterEngine: FlutterEngine) {
        if backgroundMethodChannel == nil {
            let backgroundMethodChannel = FlutterMethodChannel(
                name: SwiftBackgroundLocationTrackerPlugin.BACKGROUND_CHANNEL_NAME,
                binaryMessenger: flutterEngine.binaryMessenger
            )
            backgroundMethodChannel.setMethodCallHandler { (call, result) in
                switch call.method {
                case BackgroundMethods.initialized.rawValue:
                    initializedBackgroundCallbacks = true
                    result(true)
                    triggerDrain()
                default:
                    CustomLogger.log(message: "Not implemented method -> \(call.method)")
                    result(FlutterMethodNotImplemented)
                }
            }
            self.backgroundMethodChannel = backgroundMethodChannel
        }
    }

    public static func triggerDrain() {
        drainQueue.async {
            guard !isDraining, initializedBackgroundCallbacks, backgroundMethodChannel != nil else {
                return
            }
            isDraining = true
            drainNextOnQueue()
        }
    }

    private static func drainNextOnQueue() {
        guard let item = PendingDeliveryStore.shared.oldestPending() else {
            isDraining = false
            return
        }
        guard let channel = backgroundMethodChannel, initializedBackgroundCallbacks else {
            isDraining = false
            return
        }

        let payload: [String: Any] = [
            "lat": item.lat,
            "lon": item.lon,
            "alt": item.alt,
            "vertical_accuracy": item.verticalAccuracy,
            "horizontal_accuracy": item.horizontalAccuracy,
            "course": item.course,
            "course_accuracy": item.courseAccuracy,
            "speed": item.speed,
            "speed_accuracy": item.speedAccuracy,
            "timestamp_ms": item.timestampMs,
            "is_mock": item.isMock,
            "logging_enabled": SharedPrefsUtil.isLoggingEnabled()
        ]

        DispatchQueue.main.async {
            channel.invokeMethod(BackgroundMethods.onLocationUpdate.rawValue, arguments: payload) { flutterResult in
                drainQueue.async {
                    if let acked = flutterResult as? Bool, acked {
                        PendingDeliveryStore.shared.ack(id: item.id)
                        drainNextOnQueue()
                    } else {
                        PendingDeliveryStore.shared.nack(id: item.id)
                        isDraining = false
                    }
                }
            }
        }
    }
}

fileprivate enum BackgroundMethods: String {
    case initialized = "initialized"
    case onLocationUpdate = "onLocationUpdate"
}

extension SwiftBackgroundLocationTrackerPlugin: CLLocationManagerDelegate {
    private static let BACKGROUND_CHANNEL_NAME = "com.icapps.background_location_tracker/background_channel"

    @available(iOS 14.0, *)
    public func locationManagerDidChangeAuthorization(_ manager: CLLocationManager) {
        handleAuthorizationChange(manager.authorizationStatus)
    }

    public func locationManager(_ manager: CLLocationManager, didChangeAuthorization status: CLAuthorizationStatus) {
        handleAuthorizationChange(status)
    }

    private func handleAuthorizationChange(_ status: CLAuthorizationStatus) {
        if status == .denied || status == .restricted {
            CustomLogger.log(message: "Location permission revoked on iOS; stopping tracking")
            locationManager.stopUpdatingLocation()
            if CLLocationManager.significantLocationChangeMonitoringAvailable() {
                locationManager.stopMonitoringSignificantLocationChanges()
            }
            SharedPrefsUtil.saveIsTracking(false)
            SwiftBackgroundLocationTrackerPlugin.cancelTrackingNotification()
        }
    }

    public func locationManager(_ manager: CLLocationManager, didUpdateLocations locations: [CLLocation]) {
        guard SharedPrefsUtil.isTracking() else { return }

        let nowMs = Int64(Date().timeIntervalSince1970 * 1000.0)
        let maxAccuracy = SharedPrefsUtil.maxAccuracyMeters()
        let intervalMs = SharedPrefsUtil.trackingIntervalMs()
        var lastAcceptedMs = SharedPrefsUtil.lastAcceptedTimestampMs()
        var insertedAny = false

        for location in locations {
            guard location.horizontalAccuracy >= 0 && location.horizontalAccuracy <= maxAccuracy else {
                continue
            }
            let fixMs = Int64(location.timestamp.timeIntervalSince1970 * 1000.0)
            let effectiveMs = fixMs > 0 ? fixMs : nowMs
            if lastAcceptedMs > 0 && effectiveMs >= lastAcceptedMs && (effectiveMs - lastAcceptedMs) < intervalMs {
                continue
            }
            PendingDeliveryStore.shared.insert(location: location, nowMs: nowMs)
            lastAcceptedMs = effectiveMs
            SharedPrefsUtil.saveLastAcceptedTimestampMs(effectiveMs)
            insertedAny = true
        }

        guard insertedAny || PendingDeliveryStore.shared.count() > 0 else { return }

        if SwiftBackgroundLocationTrackerPlugin.initializedBackgroundCallbacks {
            SwiftBackgroundLocationTrackerPlugin.triggerDrain()
        } else if !SwiftBackgroundLocationTrackerPlugin.initializedBackgroundCallbacksStarted {
            SwiftBackgroundLocationTrackerPlugin.initializedBackgroundCallbacksStarted = true
            guard let flutterEngine = SwiftBackgroundLocationTrackerPlugin.getFlutterEngine() else {
                CustomLogger.log(message: "No Flutter engine available ...")
                return
            }
            SwiftBackgroundLocationTrackerPlugin.initBackgroundMethodChannel(flutterEngine: flutterEngine)
        }
    }
}
