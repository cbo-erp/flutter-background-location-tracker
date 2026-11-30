import 'package:flutter/foundation.dart';

@immutable
class FreshLocation {
  final double latitude;
  final double longitude;
  final double accuracy;
  final double altitude;
  final double speed;
  final double heading;
  final int timestampMs;
  final bool isMock;

  const FreshLocation({
    required this.latitude,
    required this.longitude,
    required this.accuracy,
    required this.timestampMs,
    this.altitude = 0.0,
    this.speed = -1.0,
    this.heading = -1.0,
    this.isMock = false,
  });

  factory FreshLocation.fromMap(Map<Object?, Object?> map) => FreshLocation(
        latitude: (map['latitude'] as num).toDouble(),
        longitude: (map['longitude'] as num).toDouble(),
        accuracy: (map['accuracy'] as num?)?.toDouble() ?? -1.0,
        altitude: (map['altitude'] as num?)?.toDouble() ?? 0.0,
        speed: (map['speed'] as num?)?.toDouble() ?? -1.0,
        heading: (map['heading'] as num?)?.toDouble() ?? -1.0,
        timestampMs: (map['timestamp_ms'] as num?)?.toInt() ?? 0,
        isMock: map['is_mock'] == true,
      );

  Map<String, dynamic> toMap() => <String, dynamic>{
        'latitude': latitude,
        'longitude': longitude,
        'accuracy': accuracy,
        'altitude': altitude,
        'speed': speed,
        'heading': heading,
        'timestamp_ms': timestampMs,
        'is_mock': isMock,
      };

  @override
  bool operator ==(Object other) {
    if (identical(this, other)) return true;
    return other is FreshLocation &&
        other.latitude == latitude &&
        other.longitude == longitude &&
        other.accuracy == accuracy &&
        other.altitude == altitude &&
        other.speed == speed &&
        other.heading == heading &&
        other.timestampMs == timestampMs &&
        other.isMock == isMock;
  }

  @override
  int get hashCode => Object.hash(
        latitude,
        longitude,
        accuracy,
        altitude,
        speed,
        heading,
        timestampMs,
        isMock,
      );
}
