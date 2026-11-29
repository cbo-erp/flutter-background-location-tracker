import 'package:background_location_tracker/background_location_tracker.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  const channel =
      MethodChannel('com.icapps.background_location_tracker/foreground_channel');

  final recordedCalls = <MethodCall>[];

  setUp(() {
    recordedCalls.clear();
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockMethodCallHandler(channel, (call) async {
      recordedCalls.add(call);
      switch (call.method) {
        case 'startManagedTracking':
          return true;
        case 'stopManagedTracking':
          return <String, dynamic>{
            'success': true,
            'synced_count': 4,
            'pending_remaining': 0,
            'sync_circuit_state': 'CLOSED',
            'error': null,
          };
        case 'flushPendingLocations':
          return <String, dynamic>{
            'success': true,
            'synced_count': 2,
            'pending_remaining': 1,
            'sync_circuit_state': 'CLOSED',
            'error': null,
          };
        case 'syncAuthCredentials':
          return true;
        case 'getTrackingStatus':
          return <String, dynamic>{
            'is_active': true,
            'fgs_running': true,
            'pending_count': 3,
            'quarantined_count': 1,
            'last_captured_ms': 1700000000000,
            'last_synced_ms': 1700000060000,
            'sync_circuit_state': 'CLOSED',
            'last_error': null,
            'has_fine_location': true,
            'has_background_location': true,
            'has_notifications': true,
            'ignoring_battery_opt': false,
            'oem_manufacturer': 'samsung',
            'oem_needs_manual_setup': true,
          };
        case 'getCurrentLocation':
          return <String, dynamic>{
            'latitude': 28.6139,
            'longitude': 77.2090,
            'accuracy': 12.5,
            'altitude': 210.0,
            'speed': 1.5,
            'heading': 90.0,
            'timestamp_ms': 1700000000000,
            'is_mock': false,
          };
        case 'openOemBatterySettings':
          return <String, dynamic>{
            'opened': true,
            'manufacturer': 'oneplus',
            'component_opened': 'com.oplus.battery/.PowerUsageModelActivity',
            'used_fallback': false,
            'acknowledged': true,
          };
        default:
          return null;
      }
    });
  });

  tearDown(() {
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockMethodCallHandler(channel, null);
  });

  test('ManagedTrackingConfig serializes and clamps intervalMinutes 2..60', () {
    const config = ManagedTrackingConfig(
      baseUrl: 'https://api.example.com',
      endpointPath: '/v1/locations',
      accessToken: 'tok-123',
      empId: 'E1',
      routePlanId: 'RP1',
      attendanceId: 'ATT1',
      punchDateYmd: '2026-11-29',
      intervalMinutes: 1,
      headers: <String, String>{'X-Tenant': 'savera'},
    );

    final map = config.toMap();
    expect(map['base_url'], 'https://api.example.com');
    expect(map['endpoint_path'], '/v1/locations');
    expect(map['interval_minutes'], 2);
    expect(map['timezone_id'], 'Asia/Kolkata');
    expect(map['headers'], <String, String>{'X-Tenant': 'savera'});
  });

  test('startManagedTracking, stopManagedTracking, flush and syncAuth wire contract',
      () async {
    const config = ManagedTrackingConfig(
      baseUrl: 'https://api.example.com',
      endpointPath: '/v1/locations',
      accessToken: 'tok-1',
      empId: 'E1',
      routePlanId: 'RP1',
      attendanceId: 'ATT1',
      punchDateYmd: '2026-11-29',
    );

    final started = await BackgroundLocationTrackerManager.startManagedTracking(config);
    expect(started, isTrue);

    final synced = await BackgroundLocationTrackerManager.syncAuthCredentials(
      accessToken: 'tok-2',
      empId: 'E1',
    );
    expect(synced, isTrue);

    final flushed = await BackgroundLocationTrackerManager.flushPendingLocations(
      timeoutMs: 3000,
    );
    expect(flushed.success, isTrue);
    expect(flushed.syncedCount, 2);
    expect(flushed.pendingRemaining, 1);

    final stopped = await BackgroundLocationTrackerManager.stopManagedTracking(
      reason: 'PUNCH_OUT',
      flushFirst: true,
      flushTimeoutMs: 4000,
    );
    expect(stopped.success, isTrue);
    expect(stopped.syncedCount, 4);

    expect(recordedCalls.map((c) => c.method).toList(), <String>[
      'startManagedTracking',
      'syncAuthCredentials',
      'flushPendingLocations',
      'stopManagedTracking',
    ]);
  });

  test('getTrackingStatus, getCurrentLocation, and openOemBatterySettings deserialize',
      () async {
    final status = await BackgroundLocationTrackerManager.getTrackingStatus();
    expect(status.isActive, isTrue);
    expect(status.fgsRunning, isTrue);
    expect(status.pendingCount, 3);
    expect(status.quarantinedCount, 1);
    expect(status.oemManufacturer, 'samsung');
    expect(status.oemNeedsManualSetup, isTrue);

    final location = await BackgroundLocationTrackerManager.getCurrentLocation(
      timeoutMs: 10000,
      maxAgeMs: 15000,
    );
    expect(location, isNotNull);
    expect(location!.latitude, 28.6139);
    expect(location.longitude, 77.2090);
    expect(location.accuracy, 12.5);
    expect(location.isMock, isFalse);

    final oem = await BackgroundLocationTrackerManager.openOemBatterySettings(
      markAcknowledged: true,
    );
    expect(oem.opened, isTrue);
    expect(oem.manufacturer, 'oneplus');
    expect(oem.usedFallback, isFalse);
    expect(oem.acknowledged, isTrue);
  });
}
