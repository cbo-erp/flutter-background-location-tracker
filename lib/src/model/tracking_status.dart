import 'package:flutter/foundation.dart';

@immutable
class TrackingStatus {
  final bool isActive;
  final bool serviceRunning;
  final int pendingDeliveryCount;
  final int quarantinedCount;
  final int lastCapturedMs;
  final int lastDeliveredMs;
  final String? lastError;
  final bool hasFineLocation;
  final bool hasBackgroundLocation;
  final bool hasNotifications;
  final bool ignoringBatteryOpt;
  final String oemManufacturer;
  final bool oemNeedsManualSetup;

  const TrackingStatus({
    required this.isActive,
    required this.serviceRunning,
    required this.pendingDeliveryCount,
    required this.quarantinedCount,
    required this.lastCapturedMs,
    required this.lastDeliveredMs,
    required this.hasFineLocation,
    required this.hasBackgroundLocation,
    required this.hasNotifications,
    required this.ignoringBatteryOpt,
    required this.oemManufacturer,
    required this.oemNeedsManualSetup,
    this.lastError,
  });

  factory TrackingStatus.inactive({String oemManufacturer = 'unknown'}) =>
      TrackingStatus(
        isActive: false,
        serviceRunning: false,
        pendingDeliveryCount: 0,
        quarantinedCount: 0,
        lastCapturedMs: 0,
        lastDeliveredMs: 0,
        hasFineLocation: false,
        hasBackgroundLocation: false,
        hasNotifications: false,
        ignoringBatteryOpt: true,
        oemManufacturer: oemManufacturer,
        oemNeedsManualSetup: false,
      );

  factory TrackingStatus.fromMap(Map<Object?, Object?> map) => TrackingStatus(
        isActive: map['is_active'] == true,
        serviceRunning: map['service_running'] == true,
        pendingDeliveryCount:
            (map['pending_delivery_count'] as num?)?.toInt() ?? 0,
        quarantinedCount: (map['quarantined_count'] as num?)?.toInt() ?? 0,
        lastCapturedMs: (map['last_captured_ms'] as num?)?.toInt() ?? 0,
        lastDeliveredMs: (map['last_delivered_ms'] as num?)?.toInt() ?? 0,
        lastError: map['last_error'] as String?,
        hasFineLocation: map['has_fine_location'] == true,
        hasBackgroundLocation: map['has_background_location'] == true,
        hasNotifications: map['has_notifications'] == true,
        ignoringBatteryOpt: map['ignoring_battery_opt'] == true,
        oemManufacturer: map['oem_manufacturer'] as String? ?? 'unknown',
        oemNeedsManualSetup: map['oem_needs_manual_setup'] == true,
      );

  Map<String, dynamic> toMap() => <String, dynamic>{
        'is_active': isActive,
        'service_running': serviceRunning,
        'pending_delivery_count': pendingDeliveryCount,
        'quarantined_count': quarantinedCount,
        'last_captured_ms': lastCapturedMs,
        'last_delivered_ms': lastDeliveredMs,
        'last_error': lastError,
        'has_fine_location': hasFineLocation,
        'has_background_location': hasBackgroundLocation,
        'has_notifications': hasNotifications,
        'ignoring_battery_opt': ignoringBatteryOpt,
        'oem_manufacturer': oemManufacturer,
        'oem_needs_manual_setup': oemNeedsManualSetup,
      };

  @override
  bool operator ==(Object other) {
    if (identical(this, other)) return true;
    return other is TrackingStatus &&
        other.isActive == isActive &&
        other.serviceRunning == serviceRunning &&
        other.pendingDeliveryCount == pendingDeliveryCount &&
        other.quarantinedCount == quarantinedCount &&
        other.lastCapturedMs == lastCapturedMs &&
        other.lastDeliveredMs == lastDeliveredMs &&
        other.lastError == lastError &&
        other.hasFineLocation == hasFineLocation &&
        other.hasBackgroundLocation == hasBackgroundLocation &&
        other.hasNotifications == hasNotifications &&
        other.ignoringBatteryOpt == ignoringBatteryOpt &&
        other.oemManufacturer == oemManufacturer &&
        other.oemNeedsManualSetup == oemNeedsManualSetup;
  }

  @override
  int get hashCode => Object.hash(
        isActive,
        serviceRunning,
        pendingDeliveryCount,
        quarantinedCount,
        lastCapturedMs,
        lastDeliveredMs,
        lastError,
        hasFineLocation,
        hasBackgroundLocation,
        hasNotifications,
        ignoringBatteryOpt,
        oemManufacturer,
        oemNeedsManualSetup,
      );
}
