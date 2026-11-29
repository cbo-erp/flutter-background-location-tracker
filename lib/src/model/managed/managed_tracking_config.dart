import 'package:flutter/foundation.dart';

@immutable
class ManagedTrackingConfig {
  final String baseUrl;
  final String endpointPath;
  final String accessToken;
  final String empId;
  final String routePlanId;
  final String attendanceId;
  final String punchDateYmd;
  final String timezoneId;
  final int intervalMinutes;
  final Map<String, String> headers;
  final String channelName;
  final String notificationTitle;
  final String notificationBody;
  final String? notificationIcon;

  const ManagedTrackingConfig({
    required this.baseUrl,
    required this.endpointPath,
    required this.accessToken,
    required this.empId,
    required this.routePlanId,
    required this.attendanceId,
    required this.punchDateYmd,
    this.timezoneId = 'Asia/Kolkata',
    this.intervalMinutes = 5,
    this.headers = const <String, String>{},
    this.channelName = 'Background Tracking',
    this.notificationTitle = 'Location Tracking Active',
    this.notificationBody = 'Tracking your route in the background.',
    this.notificationIcon,
  });

  Map<String, dynamic> toMap() => <String, dynamic>{
        'base_url': baseUrl,
        'endpoint_path': endpointPath,
        'access_token': accessToken,
        'emp_id': empId,
        'route_plan_id': routePlanId,
        'attendance_id': attendanceId,
        'punch_date_ymd': punchDateYmd,
        'timezone_id': timezoneId,
        'interval_minutes': intervalMinutes.clamp(2, 60),
        'headers': headers,
        'channel_name': channelName,
        'notification_title': notificationTitle,
        'notification_body': notificationBody,
        'notification_icon': notificationIcon,
      };

  @override
  bool operator ==(Object other) {
    if (identical(this, other)) return true;
    return other is ManagedTrackingConfig &&
        other.baseUrl == baseUrl &&
        other.endpointPath == endpointPath &&
        other.accessToken == accessToken &&
        other.empId == empId &&
        other.routePlanId == routePlanId &&
        other.attendanceId == attendanceId &&
        other.punchDateYmd == punchDateYmd &&
        other.timezoneId == timezoneId &&
        other.intervalMinutes == intervalMinutes &&
        mapEquals(other.headers, headers) &&
        other.channelName == channelName &&
        other.notificationTitle == notificationTitle &&
        other.notificationBody == notificationBody &&
        other.notificationIcon == notificationIcon;
  }

  @override
  int get hashCode => Object.hash(
        baseUrl,
        endpointPath,
        accessToken,
        empId,
        routePlanId,
        attendanceId,
        punchDateYmd,
        timezoneId,
        intervalMinutes,
        Object.hashAll(headers.entries.map((e) => Object.hash(e.key, e.value))),
        channelName,
        notificationTitle,
        notificationBody,
        notificationIcon,
      );
}
