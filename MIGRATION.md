# Migration Guide: v1.7.0 -> v1.8.0 (Zero Business Logic, Cross-Platform Background Isolate Delivery)

`v1.8.0` removes **all** HTTP syncing, auth credential storage, shift/cutoff business rules, and host-app identifiers (`empId`, `routePlanId`, `attendanceId`, `baseUrl`, `accessToken`) from `background_location_tracker`.

The plugin's sole responsibility is **reliable background & foreground GPS capture across Android (API 29-36, Samsung/Oppo/Vivo/Moto/Pixel/Nothing/Xiaomi) and iOS**, with **persistent ACK-guaranteed delivery** to your app's `handleBackgroundUpdated` background isolate callback. Your implementing app owns when to start/stop tracking, local storage, auth refresh, filtering (e.g. `isMock`), and HTTP sync.

---

## 1. API Changes

| v1.7.0 | v1.8.0 Replacement |
| --- | --- |
| `startManagedTracking(ManagedTrackingConfig(...))` | `startTracking()` |
| `stopManagedTracking(reason: ...)` | `stopTracking(clearPending: false)` |
| `flushPendingLocations()` | `flushPendingUpdates()` |
| `syncAuthCredentials(...)` | Removed (host app owns auth in its background isolate) |
| `ManagedTrackingConfig`, `FlushResult` | Removed |
| `TrackingStatus.fgsRunning` | `TrackingStatus.serviceRunning` |
| `TrackingStatus.pendingCount` | `TrackingStatus.pendingDeliveryCount` |
| `TrackingStatus.lastSyncedMs` | `TrackingStatus.lastDeliveredMs` |
| `TrackingStatus.syncCircuitState` | Removed |
| `AndroidConfig.enableCancelTrackingAction` default `true` | Default `false` (uncancellable notification while tracking) |

---

## 2. Host App Migration (`handleBackgroundUpdated`)

### Mock Location Handling & ACK Guarantee
In `v1.7.0`, mock fixes were silently dropped on Android. In `v1.8.0`, mock fixes are delivered with `data.isMock == true` so your app can filter or allow them per environment:

```dart
@pragma('vm:entry-point')
void backgroundCallback() {
  BackgroundLocationTrackerManager.handleBackgroundUpdated((data) async {
    if (data.isMock) {
      // Skip simulated/mock GPS in production builds
      return;
    }

    // Save to host app local DB and/or sync to your API.
    // Throw an exception if persistence/sync fails -> plugin retains the row
    // in PendingDeliveryStore and retries automatically.
    await HostLocationRepository.instance.saveAndSync(
      lat: data.lat,
      lon: data.lon,
      accuracy: data.horizontalAccuracy,
      timestampMs: data.timestampMs > 0
          ? data.timestampMs
          : DateTime.now().millisecondsSinceEpoch,
    );
  });
}
```

### Start & Stop Lifecycle

```dart
// Start background + in-app location capture
await BackgroundLocationTrackerManager.startTracking();

// Trigger immediate delivery of any queued fixes
await BackgroundLocationTrackerManager.flushPendingUpdates();

// Stop tracking while keeping undelivered fixes in queue:
await BackgroundLocationTrackerManager.stopTracking(clearPending: false);

// Or stop and wipe queued fixes (e.g., on user logout):
await BackgroundLocationTrackerManager.stopTracking(clearPending: true);
```

---

## 3. Notification & Permission Behaviour

- **Uncancellable notification while active:** Both Android (ongoing FGS notification, `enableCancelTrackingAction: false` by default) and iOS (persistent local tracking notification + background location indicator) keep the tracking notification active until `stopTracking(...)` is called or the user revokes location permission in device settings.
- **Permission revocation:** If location permission is revoked while tracking is active, the plugin automatically stops capture and cancels the tracking notification.

---

## 4. Android Auto Backup Note

If your host app enables Android Auto Backup (`android:allowBackup="true"`), exclude `blt_delivery.db` and `FlutterSharedPreferences.xml` in your app's `backup_rules.xml` / `data_extraction_rules.xml` if you do not want pending location queues restored onto another device.
