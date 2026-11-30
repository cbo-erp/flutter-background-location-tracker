import 'package:background_location_tracker/background_location_tracker.dart';
import 'package:background_location_tracker/src/util/logger.dart';
import 'package:flutter/services.dart';
import 'package:flutter/widgets.dart';

class BackgroundChannel {
  static const _BACKGROUND_CHANNEL_NAME =
      'com.icapps.background_location_tracker/background_channel';
  static const _backgroundChannel = MethodChannel(_BACKGROUND_CHANNEL_NAME);

  static void handleBackgroundUpdated(LocationUpdateCallback callback,
      {bool enableLogging = false}) {
    WidgetsFlutterBinding.ensureInitialized();
    _backgroundChannel
      ..setMethodCallHandler((call) async {
        switch (call.method) {
          case 'onLocationUpdate':
            return handleLocationUpdate(call, callback,
                enableLogging: enableLogging);
          default:
            return false;
        }
      })
      ..invokeMethod<void>(
        'initialized',
      );
  }

  static Future<bool> handleLocationUpdate(
      MethodCall call, LocationUpdateCallback callback,
      {bool enableLogging = false}) async {
    final data = call.arguments as Map<dynamic, dynamic>; // ignore: avoid_as
    final isLoggingEnabled = data['logging_enabled'] == true || enableLogging;
    BackgroundLocationTrackerLogger.enableLogging = isLoggingEnabled;
    BackgroundLocationTrackerLogger.log('locationUpdate: ${call.arguments}');

    final lat = (data['lat'] as num).toDouble();
    final lon = (data['lon'] as num).toDouble();
    final alt = (data['alt'] as num?)?.toDouble() ?? 0.0;
    final verticalAccuracy =
        (data['vertical_accuracy'] as num?)?.toDouble() ?? -1.0;
    final horizontalAccuracy =
        (data['horizontal_accuracy'] as num?)?.toDouble() ?? -1.0;
    final course = (data['course'] as num?)?.toDouble() ?? -1.0;
    final courseAccuracy =
        (data['course_accuracy'] as num?)?.toDouble() ?? -1.0;
    final speed = (data['speed'] as num?)?.toDouble() ?? -1.0;
    final speedAccuracy =
        (data['speed_accuracy'] as num?)?.toDouble() ?? -1.0;
    final timestampMs = (data['timestamp_ms'] as num?)?.toInt() ?? 0;
    final isMock = data['is_mock'] == true;

    if (isMock) {
      BackgroundLocationTrackerLogger.log(
          'Warning: received mock/simulated location update');
    }

    try {
      await callback(BackgroundLocationUpdateData(
        lat: lat,
        lon: lon,
        horizontalAccuracy: horizontalAccuracy,
        alt: alt,
        verticalAccuracy: verticalAccuracy,
        course: course,
        courseAccuracy: courseAccuracy,
        speed: speed,
        speedAccuracy: speedAccuracy,
        timestampMs: timestampMs,
        isMock: isMock,
      ));
      return true;
    } catch (e) {
      BackgroundLocationTrackerLogger.log(
          'Host callback threw during onLocationUpdate; returning NACK: $e');
      return false;
    }
  }
}
