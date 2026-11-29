import 'package:flutter/foundation.dart';

@immutable
class TrackingStatus {
  final bool isActive;
  final bool fgsRunning;
  final int pendingCount;
  final int quarantinedCount;
  final int lastCapturedMs;
  final int lastSyncedMs;
  final String syncCircuitState;
  final String? lastError;
  final bool hasFineLocation;
  final bool hasBackgroundLocation;
  final bool hasNotifications;
  final bool ignoringBatteryOpt;
  final String oemManufacturer;
  final bool oemNeedsManualSetup;

  const TrackingStatus({
    required this.isActive,
    required this.fgsRunning,
    required this.pendingCount,
    required this.quarantinedCount,
    required this.lastCapturedMs,
    required this.lastSyncedMs,
    required this.syncCircuitState,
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
        fgsRunning: false,
        pendingCount: 0,
        quarantinedCount: 0,
        lastCapturedMs: 0,
        lastSyncedMs: 0,
        syncCircuitState: 'CLOSED',
        hasFineLocation: false,
        hasBackgroundLocation: false,
        hasNotifications: false,
        ignoringBatteryOpt: true,
        oemManufacturer: oemManufacturer,
        oemNeedsManualSetup: false,
      );

  factory TrackingStatus.fromMap(Map<Object?, Object?> map) => TrackingStatus(
        isActive: map['is_active'] == true,
        fgsRunning: map['fgs_running'] == true,
        pendingCount: (map['pending_count'] as num?)?.toInt() ?? 0,
        quarantinedCount: (map['quarantined_count'] as num?)?.toInt() ?? 0,
        lastCapturedMs: (map['last_captured_ms'] as num?)?.toInt() ?? 0,
        lastSyncedMs: (map['last_synced_ms'] as num?)?.toInt() ?? 0,
        syncCircuitState: map['sync_circuit_state'] as String? ?? 'CLOSED',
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
        'fgs_running': fgsRunning,
        'pending_count': pendingCount,
        'quarantined_count': quarantinedCount,
        'last_captured_ms': lastCapturedMs,
        'last_synced_ms': lastSyncedMs,
        'sync_circuit_state': syncCircuitState,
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
        other.fgsRunning == fgsRunning &&
        other.pendingCount == pendingCount &&
        other.quarantinedCount == quarantinedCount &&
        other.lastCapturedMs == lastCapturedMs &&
        other.lastSyncedMs == lastSyncedMs &&
        other.syncCircuitState == syncCircuitState &&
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
        fgsRunning,
        pendingCount,
        quarantinedCount,
        lastCapturedMs,
        lastSyncedMs,
        syncCircuitState,
        lastError,
        hasFineLocation,
        hasBackgroundLocation,
        hasNotifications,
        ignoringBatteryOpt,
        oemManufacturer,
        oemNeedsManualSetup,
      );
}
