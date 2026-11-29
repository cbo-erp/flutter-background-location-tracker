import 'dart:async';

import 'package:background_location_tracker/background_location_tracker.dart';
import 'package:background_location_tracker/src/channel/background_channel.dart';
import 'package:background_location_tracker/src/channel/foreground_channel.dart';
import 'package:background_location_tracker/src/util/logger.dart';

typedef LocationUpdateCallback = Future<void> Function(
    BackgroundLocationUpdateData data);

class BackgroundLocationTrackerManager {
  static Future<void> initialize(
    Function callback, {
    BackgroundLocationTrackerConfig? config,
  }) {
    final pluginConfig = config ??= const BackgroundLocationTrackerConfig();
    BackgroundLocationTrackerLogger.enableLogging = pluginConfig.loggingEnabled;
    return ForegroundChannel.initialize(callback, config: pluginConfig);
  }

  static Future<bool> isTracking() => ForegroundChannel.isTracking();

  static Future<void> startTracking({AndroidConfig? config}) =>
      ForegroundChannel.startTracking(config: config);

  static Future<void> stopTracking() => ForegroundChannel.stopTracking();

  static Future<dynamic> checkAutoStart() => ForegroundChannel.checkAutoStart();

  static void handleBackgroundUpdated(LocationUpdateCallback callback) =>
      BackgroundChannel.handleBackgroundUpdated(callback);

  static Future<bool> startManagedTracking(ManagedTrackingConfig config) =>
      ForegroundChannel.startManagedTracking(config);

  static Future<FlushResult> stopManagedTracking({
    required String reason,
    bool flushFirst = false,
    int flushTimeoutMs = 5000,
  }) =>
      ForegroundChannel.stopManagedTracking(
        reason: reason,
        flushFirst: flushFirst,
        flushTimeoutMs: flushTimeoutMs,
      );

  static Future<FlushResult> flushPendingLocations({
    int timeoutMs = 5000,
  }) =>
      ForegroundChannel.flushPendingLocations(timeoutMs: timeoutMs);

  static Future<bool> syncAuthCredentials({
    required String accessToken,
    String? baseUrl,
    String? endpointPath,
    String? empId,
    Map<String, String>? headers,
  }) =>
      ForegroundChannel.syncAuthCredentials(
        accessToken: accessToken,
        baseUrl: baseUrl,
        endpointPath: endpointPath,
        empId: empId,
        headers: headers,
      );

  static Future<TrackingStatus> getTrackingStatus() =>
      ForegroundChannel.getTrackingStatus();

  static Future<FreshLocation?> getCurrentLocation({
    int timeoutMs = 12000,
    int maxAgeMs = 20000,
  }) =>
      ForegroundChannel.getCurrentLocation(
        timeoutMs: timeoutMs,
        maxAgeMs: maxAgeMs,
      );

  static Future<OemSettingsResult> openOemBatterySettings({
    bool markAcknowledged = false,
  }) =>
      ForegroundChannel.openOemBatterySettings(
        markAcknowledged: markAcknowledged,
      );
}
