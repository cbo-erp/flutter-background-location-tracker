import 'package:flutter/foundation.dart';

@immutable
class FlushResult {
  final bool success;
  final int syncedCount;
  final int pendingRemaining;
  final String syncCircuitState;
  final String? error;

  const FlushResult({
    required this.success,
    required this.syncedCount,
    required this.pendingRemaining,
    required this.syncCircuitState,
    this.error,
  });

  factory FlushResult.empty() => const FlushResult(
        success: true,
        syncedCount: 0,
        pendingRemaining: 0,
        syncCircuitState: 'CLOSED',
      );

  factory FlushResult.fromMap(Map<Object?, Object?> map) => FlushResult(
        success: map['success'] == true,
        syncedCount: (map['synced_count'] as num?)?.toInt() ?? 0,
        pendingRemaining: (map['pending_remaining'] as num?)?.toInt() ?? 0,
        syncCircuitState: map['sync_circuit_state'] as String? ?? 'CLOSED',
        error: map['error'] as String?,
      );

  Map<String, dynamic> toMap() => <String, dynamic>{
        'success': success,
        'synced_count': syncedCount,
        'pending_remaining': pendingRemaining,
        'sync_circuit_state': syncCircuitState,
        'error': error,
      };

  @override
  bool operator ==(Object other) {
    if (identical(this, other)) return true;
    return other is FlushResult &&
        other.success == success &&
        other.syncedCount == syncedCount &&
        other.pendingRemaining == pendingRemaining &&
        other.syncCircuitState == syncCircuitState &&
        other.error == error;
  }

  @override
  int get hashCode => Object.hash(
        success,
        syncedCount,
        pendingRemaining,
        syncCircuitState,
        error,
      );
}
