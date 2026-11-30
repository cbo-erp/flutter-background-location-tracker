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

  static Future<void> stopTracking({bool clearPending = false}) =>
      ForegroundChannel.stopTracking(clearPending: clearPending);

  static Future<int> flushPendingUpdates() =>
      ForegroundChannel.flushPendingUpdates();

  static Future<dynamic> checkAutoStart() => ForegroundChannel.checkAutoStart();

  static void handleBackgroundUpdated(LocationUpdateCallback callback) =>
      BackgroundChannel.handleBackgroundUpdated(callback);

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
