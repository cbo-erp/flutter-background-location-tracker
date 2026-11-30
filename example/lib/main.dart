import 'dart:async';
import 'dart:io';

import 'package:background_location_tracker/background_location_tracker.dart';
import 'package:flutter/material.dart';
import 'package:permission_handler/permission_handler.dart';

@pragma('vm:entry-point')
void backgroundCallback() {
  BackgroundLocationTrackerManager.handleBackgroundUpdated(
    (data) => LocationDao().saveLocation(data),
  );
}

Future<void> main() async {
  WidgetsFlutterBinding.ensureInitialized();
  await BackgroundLocationTrackerManager.initialize(
    backgroundCallback,
    config: const BackgroundLocationTrackerConfig(
      loggingEnabled: true,
      androidConfig: AndroidConfig(
        trackingInterval: Duration(minutes: 2),
        distanceFilterMeters: null,
        enableNotificationLocationUpdates: true,
        enableCancelTrackingAction: false,
      ),
      iOSConfig: IOSConfig(
        activityType: ActivityType.FITNESS,
        distanceFilterMeters: null,
        restartAfterKill: true,
      ),
    ),
  );

  runApp(const MyApp());
}

class MyApp extends StatefulWidget {
  const MyApp({super.key});

  @override
  MyAppState createState() => MyAppState();
}

class MyAppState extends State<MyApp> {
  bool isTracking = false;
  String _statusSummary = 'Tap "Get Tracking Status" to inspect.';
  String _oneShotSummary = 'No one-shot fix yet.';
  String _oemSummary = 'No OEM action yet.';

  Timer? _timer;
  List<String> _locations = <String>[];

  @override
  void initState() {
    super.initState();
    _refreshTrackingStatus();
    _startLocationsUpdatesStream();
  }

  @override
  void dispose() {
    _timer?.cancel();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    return MaterialApp(
      home: Scaffold(
        appBar: AppBar(
          title: const Text('Plugin example app'),
        ),
        body: SingleChildScrollView(
          padding: const EdgeInsets.all(12),
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.stretch,
            children: [
              const Text(
                'Permissions & Device Setup',
                style: TextStyle(fontWeight: FontWeight.bold),
              ),
              Wrap(
                spacing: 8,
                runSpacing: 4,
                children: [
                  ElevatedButton(
                    onPressed: _requestLocationPermission,
                    child: const Text('Location Permission'),
                  ),
                  if (Platform.isAndroid)
                    ElevatedButton(
                      onPressed: _requestNotificationPermission,
                      child: const Text('Notification Permission'),
                    ),
                  ElevatedButton(
                    onPressed: _openOemSettings,
                    child: const Text('OEM Battery Settings'),
                  ),
                ],
              ),
              Text(_oemSummary, style: const TextStyle(fontSize: 12)),
              const Divider(),
              const Text(
                'One-Shot GPS (getCurrentLocation)',
                style: TextStyle(fontWeight: FontWeight.bold),
              ),
              ElevatedButton(
                onPressed: _fetchOneShotLocation,
                child: const Text('Get Current Location'),
              ),
              Text(_oneShotSummary, style: const TextStyle(fontSize: 12)),
              const Divider(),
              const Text(
                'Background Isolate Delivery (v1.8.0)',
                style: TextStyle(fontWeight: FontWeight.bold),
              ),
              Wrap(
                spacing: 8,
                runSpacing: 4,
                children: [
                  ElevatedButton(
                    onPressed: isTracking ? null : _startTracking,
                    child: const Text('Start Tracking'),
                  ),
                  ElevatedButton(
                    onPressed: _flushPending,
                    child: const Text('Flush Pending'),
                  ),
                  ElevatedButton(
                    onPressed: isTracking
                        ? () => _stopTracking(clearPending: false)
                        : null,
                    child: const Text('Stop (Keep Queue)'),
                  ),
                  ElevatedButton(
                    onPressed: () => _stopTracking(clearPending: true),
                    child: const Text('Stop & Clear'),
                  ),
                  ElevatedButton(
                    onPressed: _refreshTrackingStatus,
                    child: const Text('Get Tracking Status'),
                  ),
                ],
              ),
              Text(_statusSummary, style: const TextStyle(fontSize: 12)),
              const Divider(),
              const Text(
                'Simple Start / Stop (No Rule)',
                style: TextStyle(fontWeight: FontWeight.bold),
              ),
              Wrap(
                spacing: 8,
                children: [
                  ElevatedButton(
                    onPressed: isTracking
                        ? null
                        : () async {
                            await BackgroundLocationTrackerManager
                                .startTracking();
                            await _refreshTrackingStatus();
                          },
                    child: const Text('Start Tracking'),
                  ),
                  ElevatedButton(
                    onPressed: isTracking
                        ? () async {
                            await LocationDao().clear();
                            await _getLocations();
                            await BackgroundLocationTrackerManager
                                .stopTracking();
                            await _refreshTrackingStatus();
                          }
                        : null,
                    child: const Text('Stop Tracking'),
                  ),
                ],
              ),
              const SizedBox(height: 8),
              Text('Received callback locations (${_locations.length}):'),
              for (final loc in _locations.take(10))
                Padding(
                  padding: const EdgeInsets.symmetric(vertical: 2),
                  child: Text(loc, style: const TextStyle(fontSize: 11)),
                ),
            ],
          ),
        ),
      ),
    );
  }

  Future<void> _refreshTrackingStatus() async {
    try {
      final tracking = await BackgroundLocationTrackerManager.isTracking();
      final status = await BackgroundLocationTrackerManager.getTrackingStatus();
      setState(() {
        isTracking = tracking;
        _statusSummary = 'active=${status.isActive} service=${status.serviceRunning} '
            'pending=${status.pendingDeliveryCount} quarantined=${status.quarantinedCount} '
            'lastCap=${status.lastCapturedMs} lastDel=${status.lastDeliveredMs} '
            'oem=${status.oemManufacturer} manualSetup=${status.oemNeedsManualSetup} '
            'fine=${status.hasFineLocation} bg=${status.hasBackgroundLocation} '
            'notif=${status.hasNotifications} ignoreOpt=${status.ignoringBatteryOpt} '
            'err=${status.lastError}';
      });
    } catch (e) {
      setState(() => _statusSummary = 'Status error: $e');
    }
  }

  Future<void> _startTracking() async {
    try {
      await BackgroundLocationTrackerManager.startTracking();
      setState(() => _statusSummary = 'startTracking -> started');
      await _refreshTrackingStatus();
    } catch (e) {
      setState(() => _statusSummary = 'startTracking error: $e');
    }
  }

  Future<void> _flushPending() async {
    try {
      final queued = await BackgroundLocationTrackerManager.flushPendingUpdates();
      setState(() => _statusSummary = 'flushPendingUpdates -> queued=$queued');
      await _refreshTrackingStatus();
    } catch (e) {
      setState(() => _statusSummary = 'flush error: $e');
    }
  }

  Future<void> _stopTracking({required bool clearPending}) async {
    try {
      await BackgroundLocationTrackerManager.stopTracking(
        clearPending: clearPending,
      );
      setState(() => _statusSummary = 'stopTracking(clearPending: $clearPending)');
      await _refreshTrackingStatus();
    } catch (e) {
      setState(() => _statusSummary = 'stop error: $e');
    }
  }

  Future<void> _fetchOneShotLocation() async {
    setState(() => _oneShotSummary = 'Fetching...');
    try {
      final loc = await BackgroundLocationTrackerManager.getCurrentLocation(
        timeoutMs: 12000,
        maxAgeMs: 20000,
      );
      setState(() {
        _oneShotSummary = loc == null
            ? 'Timed out (null)'
            : 'lat=${loc.latitude.toStringAsFixed(6)}, '
                'lon=${loc.longitude.toStringAsFixed(6)}, '
                'acc=${loc.accuracy.toStringAsFixed(1)}m, mock=${loc.isMock}';
      });
    } catch (e) {
      setState(() => _oneShotSummary = 'Error: $e');
    }
  }

  Future<void> _openOemSettings() async {
    try {
      final res = await BackgroundLocationTrackerManager.openOemBatterySettings(
        markAcknowledged: false,
      );
      setState(
        () => _oemSummary = 'opened=${res.opened} oem=${res.manufacturer} '
            'comp=${res.componentOpened} fallback=${res.usedFallback} '
            'ack=${res.acknowledged}',
      );
    } catch (e) {
      setState(() => _oemSummary = 'Error: $e');
    }
  }

  Future<void> _requestLocationPermission() async {
    await Permission.locationWhenInUse.request();
    if (Platform.isAndroid) {
      await Permission.locationAlways.request();
    }
    await _refreshTrackingStatus();
  }

  Future<void> _requestNotificationPermission() async {
    await Permission.notification.request();
    await _refreshTrackingStatus();
  }

  Future<void> _getLocations() async {
    final locations = await LocationDao().getLocations();
    if (!mounted) return;
    setState(() {
      _locations = locations;
    });
  }

  void _startLocationsUpdatesStream() {
    _timer?.cancel();
    _timer = Timer.periodic(
      const Duration(seconds: 1),
      (_) => _getLocations(),
    );
  }
}

class LocationDao {
  static LocationDao? _instance;
  static final List<String> locationsMain = <String>[];

  LocationDao._();

  factory LocationDao() => _instance ??= LocationDao._();

  Future<void> saveLocation(BackgroundLocationUpdateData data) async {
    locationsMain.add(
      '${DateTime.now().toIso8601String()} ${data.lat},${data.lon}',
    );
  }

  Future<List<String>> getLocations() async => locationsMain;

  Future<void> clear() async => locationsMain.clear();
}
