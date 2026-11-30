import 'dart:ui';

import 'package:background_location_tracker/src/model/config/android_config.dart';
import 'package:background_location_tracker/src/model/config/background_location_tracker_config.dart';
import 'package:background_location_tracker/src/model/config/ios_config.dart';
import 'package:background_location_tracker/src/model/fresh_location.dart';
import 'package:background_location_tracker/src/model/oem_settings_result.dart';
import 'package:background_location_tracker/src/model/tracking_status.dart';
import 'package:flutter/services.dart';

class ForegroundChannel {
  static const _FOREGROUND_CHANNEL_NAME =
      'com.icapps.background_location_tracker/foreground_channel';

  static const MethodChannel _foregroundChannel =
      MethodChannel(_FOREGROUND_CHANNEL_NAME);

  static Future<void> initialize(Function callbackDispatcher,
      {required BackgroundLocationTrackerConfig config}) async {
    final callback = PluginUtilities.getCallbackHandle(callbackDispatcher);
    if (callback == null) {
      throw ArgumentError(
          'The callbackDispatcher needs to be either a static function or a top level function to be accessible as a Flutter entry point.');
    }
    final handle = callback.toRawHandle();
    await _foregroundChannel.invokeMethod<void>(
      'initialize',
      {
        'callback_handle': handle,
        'logging_enabled': config.loggingEnabled,
        'android_update_interval_msec':
            config.androidConfig.trackingInterval.inMilliseconds,
        'android_config_channel_name': config.androidConfig.channelName,
        'android_config_notification_body':
            config.androidConfig.notificationBody,
        'android_config_notification_icon':
            config.androidConfig.notificationIcon,
        'android_config_enable_notification_location_updates':
            config.androidConfig.enableNotificationLocationUpdates,
        'android_config_cancel_tracking_action_text':
            config.androidConfig.cancelTrackingActionText,
        'android_config_enable_cancel_tracking_action':
            config.androidConfig.enableCancelTrackingAction,
        'android_distance_filter': config.androidConfig.distanceFilterMeters,
        'android_max_accuracy_meters': config.androidConfig.maxAccuracyMeters,
        'ios_activity_type': _activityTypeString(config.iOSConfig.activityType),
        'ios_distance_filter': config.iOSConfig.distanceFilterMeters,
        'ios_restart_after_kill': config.iOSConfig.restartAfterKill,
        'ios_tracking_interval_ms': config.iOSConfig.trackingIntervalMs,
        'ios_max_accuracy_meters': config.iOSConfig.maxAccuracyMeters,
      },
    );
  }

  static Future<bool> isTracking() async {
    final result = await _foregroundChannel.invokeMethod<bool>('isTracking');
    return result == true;
  }

  static Future<void> startTracking({AndroidConfig? config}) {
    return _foregroundChannel.invokeMethod(
      'startTracking',
      {
        'android_config_notification_body': config?.notificationBody,
        'android_config_notification_icon': config?.notificationIcon,
        'android_config_enable_notification_location_updates':
            config?.enableNotificationLocationUpdates,
        'android_config_cancel_tracking_action_text':
            config?.cancelTrackingActionText,
        'android_config_enable_cancel_tracking_action':
            config?.enableCancelTrackingAction,
        'android_max_accuracy_meters': config?.maxAccuracyMeters,
      },
    );
  }

  static Future<void> stopTracking({bool clearPending = false}) =>
      _foregroundChannel.invokeMethod(
        'stopTracking',
        <String, dynamic>{'clear_pending': clearPending},
      );

  static Future<int> flushPendingUpdates() async {
    try {
      final result =
          await _foregroundChannel.invokeMethod<int>('flushPendingUpdates');
      return result ?? 0;
    } on MissingPluginException {
      return 0;
    }
  }

  static Future<dynamic> checkAutoStart() =>
      _foregroundChannel.invokeMethod('checkAutoStart');

  static Future<TrackingStatus> getTrackingStatus() async {
    try {
      final result = await _foregroundChannel
          .invokeMethod<Map<Object?, Object?>>('getTrackingStatus');
      if (result == null) return TrackingStatus.inactive();
      return TrackingStatus.fromMap(result);
    } on MissingPluginException {
      return TrackingStatus.inactive();
    }
  }

  static Future<FreshLocation?> getCurrentLocation({
    int timeoutMs = 12000,
    int maxAgeMs = 20000,
  }) async {
    final result = await _foregroundChannel.invokeMethod<Map<Object?, Object?>>(
      'getCurrentLocation',
      <String, dynamic>{
        'timeout_ms': timeoutMs,
        'max_age_ms': maxAgeMs,
      },
    );
    if (result == null) return null;
    return FreshLocation.fromMap(result);
  }

  static Future<OemSettingsResult> openOemBatterySettings({
    bool markAcknowledged = false,
  }) async {
    try {
      final result = await _foregroundChannel.invokeMethod<Map<Object?, Object?>>(
        'openOemBatterySettings',
        <String, dynamic>{'mark_acknowledged': markAcknowledged},
      );
      if (result == null) return OemSettingsResult.unsupported();
      return OemSettingsResult.fromMap(result);
    } on MissingPluginException {
      return OemSettingsResult.unsupported();
    }
  }
}

String _activityTypeString(ActivityType activityType) {
  switch (activityType) {
    case ActivityType.OTHER:
      return 'OTHER';
    case ActivityType.AUTOMOTIVE:
      return 'AUTOMOTIVE';
    case ActivityType.FITNESS:
      return 'FITNESS';
    case ActivityType.NAVIGATION:
      return 'NAVIGATION';
    case ActivityType.AIRBORNE:
      return 'AIRBORNE';
  }
}
