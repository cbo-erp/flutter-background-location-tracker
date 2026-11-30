import 'package:flutter/foundation.dart';

/// iOS configuration that will only be used by the iOS implementation
@immutable
class IOSConfig {
  /// The type of activity, default to [ActivityType.AUTOMOTIVE]
  final ActivityType activityType;

  /// Restart the location tracker when the app is recreated
  /// after it has been killed by the user. Defaults to false
  final bool restartAfterKill;

  /// The distance in meters that should be moved before updates are sent.
  /// Defaults to no filter (null)
  final int? distanceFilterMeters;

  /// Minimum interval in milliseconds between accepted fixes (defaults to 10000ms).
  final int? trackingIntervalMs;

  /// Maximum acceptable horizontal accuracy in meters (defaults to 100.0m).
  final double? maxAccuracyMeters;

  const IOSConfig({
    this.activityType = ActivityType.AUTOMOTIVE,
    this.distanceFilterMeters,
    this.restartAfterKill = false,
    this.trackingIntervalMs,
    this.maxAccuracyMeters,
  });
}

enum ActivityType {
  OTHER,
  AUTOMOTIVE,
  FITNESS,
  NAVIGATION,
  AIRBORNE,
}
