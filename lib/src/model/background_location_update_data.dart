import 'dart:convert';

/// BackgroundLocationUpdateData will contain all the data that is send when getting a background location update
///
/// latitude & longitude
class BackgroundLocationUpdateData {
  /// Latitude
  final double lat;

  /// Longitude
  final double lon;

  /// Accuracy of the location (meters)
  final double horizontalAccuracy;

  /// Altitude
  final double alt;

  /// Vertical Accuracy
  final double verticalAccuracy;

  /// Course
  final double course;

  /// Course Accuracy
  final double courseAccuracy;

  /// Speed
  final double speed;

  /// Speed Accuracy
  final double speedAccuracy;

  /// Fix capture timestamp in epoch milliseconds (0 if unavailable).
  final int timestampMs;

  /// Whether the OS flagged this fix as mock/simulated.
  final bool isMock;

  const BackgroundLocationUpdateData({
    required this.lat,
    required this.lon,
    this.horizontalAccuracy = -1,
    this.alt = 0,
    this.verticalAccuracy = -1,
    this.course = -1,
    this.courseAccuracy = -1,
    this.speed = -1,
    this.speedAccuracy = -1,
    this.timestampMs = 0,
    this.isMock = false,
  });

  Map<String, dynamic> toMap() {
    return {
      'lat': lat,
      'lon': lon,
      'horizontalAccuracy': horizontalAccuracy,
      'alt': alt,
      'verticalAccuracy': verticalAccuracy,
      'course': course,
      'courseAccuracy': courseAccuracy,
      'speed': speed,
      'speedAccuracy': speedAccuracy,
      'timestampMs': timestampMs,
      'isMock': isMock,
    };
  }

  factory BackgroundLocationUpdateData.fromMap(Map<String, dynamic> map) {
    return BackgroundLocationUpdateData(
      lat: (map['lat'] as num).toDouble(),
      lon: (map['lon'] as num).toDouble(),
      horizontalAccuracy: (map['horizontalAccuracy'] as num?)?.toDouble() ?? -1,
      alt: (map['alt'] as num?)?.toDouble() ?? 0,
      verticalAccuracy: (map['verticalAccuracy'] as num?)?.toDouble() ?? -1,
      course: (map['course'] as num?)?.toDouble() ?? -1,
      courseAccuracy: (map['courseAccuracy'] as num?)?.toDouble() ?? -1,
      speed: (map['speed'] as num?)?.toDouble() ?? -1,
      speedAccuracy: (map['speedAccuracy'] as num?)?.toDouble() ?? -1,
      timestampMs: (map['timestampMs'] as num?)?.toInt() ?? 0,
      isMock: map['isMock'] == true,
    );
  }

  String toJson() => json.encode(toMap());

  factory BackgroundLocationUpdateData.fromJson(String source) =>
      BackgroundLocationUpdateData.fromMap(json.decode(source));

  @override
  bool operator ==(Object other) {
    if (identical(this, other)) return true;

    return other is BackgroundLocationUpdateData &&
        other.lat == lat &&
        other.lon == lon &&
        other.horizontalAccuracy == horizontalAccuracy &&
        other.alt == alt &&
        other.verticalAccuracy == verticalAccuracy &&
        other.course == course &&
        other.courseAccuracy == courseAccuracy &&
        other.speed == speed &&
        other.speedAccuracy == speedAccuracy &&
        other.timestampMs == timestampMs &&
        other.isMock == isMock;
  }

  @override
  int get hashCode {
    return Object.hash(
      lat,
      lon,
      horizontalAccuracy,
      alt,
      verticalAccuracy,
      course,
      courseAccuracy,
      speed,
      speedAccuracy,
      timestampMs,
      isMock,
    );
  }

  @override
  String toString() {
    return 'BackgroundLocationUpdateData(lat: $lat, lon: $lon, horizontalAccuracy: $horizontalAccuracy, alt: $alt, verticalAccuracy: $verticalAccuracy, course: $course, courseAccuracy: $courseAccuracy, speed: $speed, speedAccuracy: $speedAccuracy, timestampMs: $timestampMs, isMock: $isMock)';
  }

  BackgroundLocationUpdateData copyWith({
    double? lat,
    double? lon,
    double? horizontalAccuracy,
    double? alt,
    double? verticalAccuracy,
    double? course,
    double? courseAccuracy,
    double? speed,
    double? speedAccuracy,
    int? timestampMs,
    bool? isMock,
  }) {
    return BackgroundLocationUpdateData(
      lat: lat ?? this.lat,
      lon: lon ?? this.lon,
      horizontalAccuracy: horizontalAccuracy ?? this.horizontalAccuracy,
      alt: alt ?? this.alt,
      verticalAccuracy: verticalAccuracy ?? this.verticalAccuracy,
      course: course ?? this.course,
      courseAccuracy: courseAccuracy ?? this.courseAccuracy,
      speed: speed ?? this.speed,
      speedAccuracy: speedAccuracy ?? this.speedAccuracy,
      timestampMs: timestampMs ?? this.timestampMs,
      isMock: isMock ?? this.isMock,
    );
  }
}
