import Foundation
import CoreLocation
import Flutter
import UserNotifications

fileprivate enum ForegroundMethods: String {
    case initialize = "initialize"
    case isTracking = "isTracking"
    case startTracking = "startTracking"
    case stopTracking = "stopTracking"
    case flushPendingUpdates = "flushPendingUpdates"
    case checkAutoStart = "checkAutoStart"
    case getTrackingStatus = "getTrackingStatus"
    case getCurrentLocation = "getCurrentLocation"
    case openOemBatterySettings = "openOemBatterySettings"
}

private final class OneShotLocationRequest: NSObject, CLLocationManagerDelegate {
    private let manager = CLLocationManager()
    private var completed = false
    private var timeoutWorkItem: DispatchWorkItem?
    private let completion: (Any?) -> Void

    init(timeoutMs: Int, maxAgeMs: Int, completion: @escaping (Any?) -> Void) {
        self.completion = completion
        super.init()
        manager.delegate = self
        manager.desiredAccuracy = kCLLocationAccuracyBest

        let authStatus: CLAuthorizationStatus
        if #available(iOS 14.0, *) {
            authStatus = manager.authorizationStatus
        } else {
            authStatus = CLLocationManager.authorizationStatus()
        }

        if authStatus == .denied || authStatus == .restricted {
            finish(with: FlutterError(
                code: "LOCATION_PERMISSION_DENIED",
                message: "Location permission denied on iOS",
                details: nil
            ))
            return
        }

        if let cached = manager.location, cached.horizontalAccuracy >= 0 && cached.horizontalAccuracy <= 50 {
            let ageMs = Int(Date().timeIntervalSince(cached.timestamp) * 1000.0)
            if ageMs >= 0 && ageMs <= maxAgeMs {
                finish(with: OneShotLocationRequest.locationToMap(cached))
                return
            }
        }

        let workItem = DispatchWorkItem { [weak self] in
            self?.finish(with: nil)
        }
        timeoutWorkItem = workItem
        let clampedSeconds = max(1.0, Double(timeoutMs) / 1000.0)
        DispatchQueue.main.asyncAfter(deadline: .now() + clampedSeconds, execute: workItem)

        if #available(iOS 9.0, *) {
            manager.requestLocation()
        } else {
            manager.startUpdatingLocation()
        }
    }

    private func finish(with value: Any?) {
        guard !completed else { return }
        completed = true
        timeoutWorkItem?.cancel()
        timeoutWorkItem = nil
        manager.stopUpdatingLocation()
        manager.delegate = nil
        completion(value)
    }

    func locationManager(_ manager: CLLocationManager, didUpdateLocations locations: [CLLocation]) {
        guard let latest = locations.last, latest.horizontalAccuracy >= 0 else {
            return
        }
        finish(with: OneShotLocationRequest.locationToMap(latest))
    }

    func locationManager(_ manager: CLLocationManager, didFailWithError error: Error) {
        if let clError = error as? CLError, clError.code == .denied {
            finish(with: FlutterError(
                code: "LOCATION_PERMISSION_DENIED",
                message: clError.localizedDescription,
                details: nil
            ))
        } else {
            finish(with: nil)
        }
    }

    private static func locationToMap(_ location: CLLocation) -> [String: Any] {
        var isMock = false
        if #available(iOS 15.0, *) {
            isMock = location.sourceInformation?.isSimulatedBySoftware ?? false
        }
        return [
            "latitude": location.coordinate.latitude,
            "longitude": location.coordinate.longitude,
            "accuracy": location.horizontalAccuracy,
            "altitude": location.altitude,
            "speed": location.speed,
            "heading": location.course,
            "timestamp_ms": Int64(location.timestamp.timeIntervalSince1970 * 1000.0),
            "is_mock": isMock
        ]
    }
}

public class ForegroundChannel: NSObject {

    private var isTracking = SharedPrefsUtil.isTracking()
    private static let FOREGROUND_CHANNEL_NAME = "com.icapps.background_location_tracker/foreground_channel"

    private let locationManager = LocationManager.shared()
    private var activeOneShotRequests: [UUID: OneShotLocationRequest] = [:]

    @available(*, deprecated, message: "Use createMethodChannel(binaryMessenger:) instead")
    public static func getMethodChannel(with registrar: FlutterPluginRegistrar) -> FlutterMethodChannel {
        return createMethodChannel(binaryMessenger: registrar.messenger())
    }

    public static func createMethodChannel(binaryMessenger: FlutterBinaryMessenger) -> FlutterMethodChannel {
        return FlutterMethodChannel(name: FOREGROUND_CHANNEL_NAME, binaryMessenger: binaryMessenger)
    }

    public func handle(_ call: FlutterMethodCall, result: @escaping FlutterResult) {
        switch call.method {
        case ForegroundMethods.initialize.rawValue:
            initialize(call: call, result: result)
        case ForegroundMethods.isTracking.rawValue:
            isTracking(result)
        case ForegroundMethods.startTracking.rawValue:
            startTracking(call: call, result: result)
        case ForegroundMethods.stopTracking.rawValue:
            stopTracking(call: call, result: result)
        case ForegroundMethods.flushPendingUpdates.rawValue:
            let pendingCount = PendingDeliveryStore.shared.count()
            if pendingCount > 0 {
                SwiftBackgroundLocationTrackerPlugin.triggerDrain()
            }
            result(pendingCount)
        case ForegroundMethods.getCurrentLocation.rawValue:
            getCurrentLocation(call: call, result: result)
        case ForegroundMethods.checkAutoStart.rawValue:
            result(false)
        case ForegroundMethods.getTrackingStatus.rawValue:
            getTrackingStatus(result: result)
        case ForegroundMethods.openOemBatterySettings.rawValue:
            result([
                "opened": false,
                "manufacturer": "apple",
                "component_opened": NSNull(),
                "used_fallback": false,
                "acknowledged": false
            ])
        default:
            result(FlutterMethodNotImplemented)
        }
    }

    private func getCurrentLocation(call: FlutterMethodCall, result: @escaping FlutterResult) {
        let map = call.arguments as? [String: Any]
        let timeoutMs = (map?["timeout_ms"] as? NSNumber)?.intValue ?? 12000
        let maxAgeMs = (map?["max_age_ms"] as? NSNumber)?.intValue ?? 20000
        let requestId = UUID()

        DispatchQueue.main.async { [weak self] in
            guard let self = self else {
                result(nil)
                return
            }
            let req = OneShotLocationRequest(timeoutMs: timeoutMs, maxAgeMs: maxAgeMs) { [weak self] payload in
                self?.activeOneShotRequests.removeValue(forKey: requestId)
                result(payload)
            }
            self.activeOneShotRequests[requestId] = req
        }
    }

    private func getTrackingStatus(result: @escaping FlutterResult) {
        let authStatus: CLAuthorizationStatus
        if #available(iOS 14.0, *) {
            authStatus = locationManager.authorizationStatus
        } else {
            authStatus = CLLocationManager.authorizationStatus()
        }
        let hasFine = authStatus == .authorizedAlways || authStatus == .authorizedWhenInUse
        let hasBg = authStatus == .authorizedAlways

        if #available(iOS 10.0, *) {
            UNUserNotificationCenter.current().getNotificationSettings { [weak self] settings in
                guard let self = self else { return }
                let hasNotifications = settings.authorizationStatus == .authorized || settings.authorizationStatus == .provisional
                DispatchQueue.main.async {
                    result(self.buildIosTrackingStatus(hasFine: hasFine, hasBg: hasBg, hasNotifications: hasNotifications))
                }
            }
        } else {
            result(buildIosTrackingStatus(hasFine: hasFine, hasBg: hasBg, hasNotifications: false))
        }
    }

    private func buildIosTrackingStatus(hasFine: Bool, hasBg: Bool, hasNotifications: Bool) -> [String: Any] {
        return [
            "is_active": isTracking,
            "service_running": isTracking,
            "pending_delivery_count": PendingDeliveryStore.shared.count(),
            "quarantined_count": PendingDeliveryStore.shared.countQuarantined(),
            "last_captured_ms": PendingDeliveryStore.shared.lastCapturedMs(),
            "last_delivered_ms": PendingDeliveryStore.shared.lastDeliveredMs(),
            "last_error": NSNull(),
            "has_fine_location": hasFine,
            "has_background_location": hasBg,
            "has_notifications": hasNotifications,
            "ignoring_battery_opt": true,
            "oem_manufacturer": "apple",
            "oem_needs_manual_setup": false
        ]
    }

    private func initialize(call: FlutterMethodCall, result: @escaping FlutterResult) {
        let callBackHandleKey = "callback_handle"
        let loggingEnabledKey = "logging_enabled"
        let activityTypeKey = "ios_activity_type"
        let distanceFilterKey = "ios_distance_filter"
        let restartAfterKillKey = "ios_restart_after_kill"
        let trackingIntervalKey = "ios_tracking_interval_ms"
        let maxAccuracyKey = "ios_max_accuracy_meters"
        let map = call.arguments as? [String: Any]
        guard let callbackDispatcherHandle = map?[callBackHandleKey] else {
            result(false)
            return
        }

        let loggingEnabled: Bool = map?[loggingEnabledKey] as? Bool ?? false
        SharedPrefsUtil.saveLoggingEnabled(loggingEnabled)
        SharedPrefsUtil.saveRestartAfterKillEnabled(map?[restartAfterKillKey] as? Bool ?? false)

        if let intervalMs = (map?[trackingIntervalKey] as? NSNumber)?.int64Value, intervalMs > 0 {
            SharedPrefsUtil.saveTrackingIntervalMs(intervalMs)
        }
        if let maxAccuracy = (map?[maxAccuracyKey] as? NSNumber)?.doubleValue, maxAccuracy > 0 {
            SharedPrefsUtil.saveMaxAccuracyMeters(maxAccuracy)
        }

        let activityType: CLActivityType
        switch (map?[activityTypeKey] as? String ?? "AUTOMOTIVE") {
        case "OTHER":
            activityType = .other
        case "FITNESS":
            activityType = .fitness
        case "NAVIGATION":
            activityType = .otherNavigation
        case "AIRBORNE":
            if #available(iOS 12.0, *) {
                activityType = .airborne
            } else {
                activityType = .automotiveNavigation
            }
        case "AUTOMOTIVE":
            activityType = .automotiveNavigation
        default:
            activityType = .automotiveNavigation
        }

        SharedPrefsUtil.saveActivityType(activityType)
        SharedPrefsUtil.saveDistanceFilter(map?[distanceFilterKey] as? Double ?? kCLDistanceFilterNone)
        SharedPrefsUtil.saveCallBackDispatcherHandleKey(callBackHandle: callbackDispatcherHandle as? Int64)
        SharedPrefsUtil.saveIsTracking(isTracking)
        result(true)
    }

    private func startTracking(call: FlutterMethodCall, result: @escaping FlutterResult) {
        let map = call.arguments as? [String: Any]
        if let maxAccuracy = (map?["ios_max_accuracy_meters"] as? NSNumber)?.doubleValue, maxAccuracy > 0 {
            SharedPrefsUtil.saveMaxAccuracyMeters(maxAccuracy)
        }

        locationManager.desiredAccuracy = kCLLocationAccuracyBest
        locationManager.pausesLocationUpdatesAutomatically = false
        if #available(iOS 9.0, *) {
            locationManager.allowsBackgroundLocationUpdates = true
        }
        if #available(iOS 11.0, *) {
            locationManager.showsBackgroundLocationIndicator = true
        }

        locationManager.startUpdatingLocation()
        if CLLocationManager.significantLocationChangeMonitoringAvailable() {
            locationManager.startMonitoringSignificantLocationChanges()
        }
        isTracking = true
        SharedPrefsUtil.saveIsTracking(isTracking)
        SwiftBackgroundLocationTrackerPlugin.postTrackingNotification()
        result(true)
    }

    private func stopTracking(call: FlutterMethodCall, result: @escaping FlutterResult) {
        let map = call.arguments as? [String: Any]
        let clearPending = map?["clear_pending"] as? Bool ?? false

        locationManager.stopUpdatingLocation()
        if CLLocationManager.significantLocationChangeMonitoringAvailable() {
            locationManager.stopMonitoringSignificantLocationChanges()
        }
        isTracking = false
        SharedPrefsUtil.saveIsTracking(isTracking)
        SwiftBackgroundLocationTrackerPlugin.cancelTrackingNotification()
        if clearPending {
            PendingDeliveryStore.shared.clearAll()
        }
        result(true)
    }

    private func isTracking(_ result: @escaping FlutterResult) {
        isTracking = SharedPrefsUtil.isTracking()
        return result(isTracking)
    }
}
