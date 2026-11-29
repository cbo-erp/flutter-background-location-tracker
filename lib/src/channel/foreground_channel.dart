import 'dart:ui';

import 'package:background_location_tracker/src/model/config/android_config.dart';
import 'package:background_location_tracker/src/model/config/background_location_tracker_config.dart';
import 'package:background_location_tracker/src/model/config/ios_config.dart';
import 'package:background_location_tracker/src/model/managed/flush_result.dart';
import 'package:background_location_tracker/src/model/managed/fresh_location.dart';
import 'package:background_location_tracker/src/model/managed/managed_tracking_config.dart';
import 'package:background_location_tracker/src/model/managed/oem_settings_result.dart';
import 'package:background_location_tracker/src/model/managed/tracking_status.dart';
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
        'ios_activity_type': _activityTypeString(config.iOSConfig.activityType),
        'ios_distance_filter': config.iOSConfig.distanceFilterMeters,
        'ios_restart_after_kill': config.iOSConfig.restartAfterKill,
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
      },
    );
  }

  static Future<void> stopTracking() =>
      _foregroundChannel.invokeMethod('stopTracking');

  static Future<dynamic> checkAutoStart() =>
      _foregroundChannel.invokeMethod('checkAutoStart');

  static Future<bool> startManagedTracking(ManagedTrackingConfig config) async {
    try {
      final result = await _foregroundChannel.invokeMethod<bool>(
        'startManagedTracking',
        config.toMap(),
      );
      return result == true;
    } on MissingPluginException {
      return false;
    }
  }

  static Future<FlushResult> stopManagedTracking({
    required String reason,
    bool flushFirst = false,
    int flushTimeoutMs = 5000,
  }) async {
    try {
      final result = await _foregroundChannel.invokeMethod<Map<Object?, Object?>>(
        'stopManagedTracking',
        <String, dynamic>{
          'reason': reason,
          'flush_first': flushFirst,
          'flush_timeout_ms': flushTimeoutMs,
        },
      );
      if (result == null) return FlushResult.empty();
      return FlushResult.fromMap(result);
    } on MissingPluginException {
      return FlushResult.empty();
    }
  }

  static Future<FlushResult> flushPendingLocations({
    int timeoutMs = 5000,
  }) async {
    try {
      final result = await _foregroundChannel.invokeMethod<Map<Object?, Object?>>(
        'flushPendingLocations',
        <String, dynamic>{'timeout_ms': timeoutMs},
      );
      if (result == null) return FlushResult.empty();
      return FlushResult.fromMap(result);
    } on MissingPluginException {
      return FlushResult.empty();
    }
  }

  static Future<bool> syncAuthCredentials({
    required String accessToken,
    String? baseUrl,
    String? endpointPath,
    String? empId,
    Map<String, String>? headers,
  }) async {
    try {
      final args = <String, dynamic>{'access_token': accessToken};
      if (baseUrl != null) args['base_url'] = baseUrl;
      if (endpointPath != null) args['endpoint_path'] = endpointPath;
      if (empId != null) args['emp_id'] = empId;
      if (headers != null) args['headers'] = headers;
      final result = await _foregroundChannel.invokeMethod<bool>(
        'syncAuthCredentials',
        args,
      );
      return result == true;
    } on MissingPluginException {
      return false;
    }
  }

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
