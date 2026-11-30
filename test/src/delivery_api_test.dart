import 'package:background_location_tracker/background_location_tracker.dart';
import 'package:background_location_tracker/src/channel/background_channel.dart';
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
        case 'startTracking':
          return null;
        case 'stopTracking':
          return null;
        case 'flushPendingUpdates':
          return 4;
        case 'getTrackingStatus':
          return <String, dynamic>{
            'is_active': true,
            'service_running': true,
            'pending_delivery_count': 3,
            'quarantined_count': 1,
            'last_captured_ms': 1700000000000,
            'last_delivered_ms': 1700000060000,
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

  test('startTracking sends maxAccuracy and stopTracking sends clear_pending',
      () async {
    await BackgroundLocationTrackerManager.startTracking(
      config: const AndroidConfig(maxAccuracyMeters: 75),
    );
    expect(recordedCalls.last.method, 'startTracking');
    final startArgs = recordedCalls.last.arguments as Map<Object?, Object?>;
    expect(startArgs['android_max_accuracy_meters'], 75.0);

    await BackgroundLocationTrackerManager.stopTracking(clearPending: true);
    expect(recordedCalls.last.method, 'stopTracking');
    expect((recordedCalls.last.arguments as Map<Object?, Object?>)['clear_pending'],
        true);

    final pending = await BackgroundLocationTrackerManager.flushPendingUpdates();
    expect(pending, 4);
  });

  test('TrackingStatus parses v1.8.0 delivery fields', () async {
    final status = await BackgroundLocationTrackerManager.getTrackingStatus();
    expect(status.isActive, true);
    expect(status.serviceRunning, true);
    expect(status.pendingDeliveryCount, 3);
    expect(status.quarantinedCount, 1);
    expect(status.lastCapturedMs, 1700000000000);
    expect(status.lastDeliveredMs, 1700000060000);
    expect(status.oemManufacturer, 'samsung');
    expect(status.oemNeedsManualSetup, true);
  });

  test('BackgroundLocationUpdateData supports timestampMs & isMock with defaults',
      () {
    final legacyDecoded = BackgroundLocationUpdateData.fromMap(<String, dynamic>{
      'lat': 28.6,
      'lon': 77.2,
    });
    expect(legacyDecoded.timestampMs, 0);
    expect(legacyDecoded.isMock, false);

    final full = legacyDecoded.copyWith(timestampMs: 1700000000000, isMock: true);
    expect(BackgroundLocationUpdateData.fromJson(full.toJson()), full);
  });

  test('BackgroundChannel.handleLocationUpdate returns true on ACK, false on throw',
      () async {
    const call = MethodCall('onLocationUpdate', <String, dynamic>{
      'lat': 28.6139,
      'lon': 77.2090,
      'alt': 200.0,
      'horizontal_accuracy': 10.0,
      'vertical_accuracy': 5.0,
      'course': 90.0,
      'course_accuracy': 2.0,
      'speed': 1.2,
      'speed_accuracy': 0.5,
      'timestamp_ms': 1700000000123,
      'is_mock': true,
      'logging_enabled': false,
    });

    BackgroundLocationUpdateData? received;
    final acked = await BackgroundChannel.handleLocationUpdate(call, (data) async {
      received = data;
    });
    expect(acked, true);
    expect(received?.timestampMs, 1700000000123);
    expect(received?.isMock, true);

    final nacked = await BackgroundChannel.handleLocationUpdate(call, (data) async {
      throw StateError('db write failed');
    });
    expect(nacked, false);
  });

  test('getCurrentLocation and openOemBatterySettings decode cleanly', () async {
    final loc = await BackgroundLocationTrackerManager.getCurrentLocation();
    expect(loc?.latitude, 28.6139);
    expect(loc?.isMock, false);

    final oem = await BackgroundLocationTrackerManager.openOemBatterySettings(
        markAcknowledged: true);
    expect(oem.opened, true);
    expect(oem.acknowledged, true);
  });
}
