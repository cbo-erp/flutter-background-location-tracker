# App-Agnostic Cross-Platform Background Isolate Delivery Queue

Status: Implemented · Owner: kshivam117 · Last updated: 2026-11-30 · EGM tier: T2

---

## Problem statement

`background_location_tracker` v1.7.0 (branch `upgrade-master-dec-2026`, commit `2845215`) ships a **Managed Tracking Mode** that is tightly coupled to a specific host app (`flutter_savera_staff`):

1. **Host-app business identifiers baked into the plugin** (`empId`, `routePlanId`, `attendanceId`, `punchDateYmd`) appear in `TrackingDatabase.kt`, `LocationUpdateReceiver.kt`, `ManagedTrackingController.kt`, and `TrackingSession`. Any Flutter app wanting background GPS would have to supply dummy shift-tracking IDs or fork the plugin.
2. **HTTP sync engine inside the plugin** (`LocationSyncEngine.kt`, `LocationSyncWorker.kt`, `OkHttpClient`) assumes the plugin owns server communication, auth tokens (`AuthStore.kt`), base URL, and endpoint path. This is host-app responsibility, not plugin responsibility.
3. **Dart managed API** (`startManagedTracking`, `stopManagedTracking`, `flushPendingLocations`, `syncAuthCredentials`, `ManagedTrackingConfig`, `FlushResult`) exposes managed-HTTP concepts in the public plugin surface that every host app sees.
4. **Single-slot in-memory delivery** in legacy (non-managed) mode: `FlutterBackgroundManager.kt` stores one `pendingLocation: Location?` (line 24). A new fix overwrites the pending slot before the Dart callback finishes; process kill or cold-boot loses all pending data.
5. **iOS has no persistent queue at all**: `SwiftBackgroundLocationTrackerPlugin.swift` stores one `locationData` slot in memory. Cold-boot, background engine restart, or callback exception loses the fix permanently.
6. **No ACK-based delivery**: `BackgroundChannel.handleLocationUpdate` calls `await callback(data); return true` unconditionally — an exception in the host app Dart callback silently drops the fix.
7. **`isTracking` state desync on iOS**: `ForegroundChannel.swift` initialises the `isTracking` property to `false` hardcoded instead of reading `SharedPrefsUtil.isTracking()`, causing incorrect state after process restart.

---

## Goals

- Remove all HTTP syncing, host-app business identifiers, and authentication from the plugin (Step 1 — cleanup).
- Replace in-memory single-slot caches on Android and iOS with persistent, ACK-guaranteed, 2000-row FIFO delivery queues (Step 2).
- Unify Android location capture onto the existing OS-managed FLP `PendingIntent → LocationUpdateReceiver` path so capture survives process death and Recents swipes (Step 2A).
- Add full iOS parity: interval throttling, accuracy/mock filtering, file-backed persistent delivery queue, ACK-delete only on `true` (Step 2B).
- Add `timestampMs` and `isMock` to `BackgroundLocationUpdateData`; wrap `BackgroundChannel.handleLocationUpdate` callback in try/catch returning bool (Step 3).
- Add optional `TrackingRule` (activeDateYmd, timezoneId, dailyCutoffHm, autoStopOnDateChange) so any app can enable auto-stop without host-app business identifiers (Step 3).
- Keep `CutoffWorker`, `TrackingWatchdogWorker`, `BootCompletedReceiver`, `OneShotLocationProvider`, `OemPowerHelper`, and all Android 10–16 FGS correctness work from v1.7.0.
- Ship as v1.8.0 on `upgrade-master-dec-2026`. Do not modify `master`.

## Non-goals

- HTTP syncing, auth, or server-side storage (host app responsibility).
- `empId`, `routePlanId`, `attendanceId`, `punchDateYmd` — host-app domain concepts.
- OkHttp dependency in the plugin.
- iOS SQLite (file-based JSON queue is sufficient and avoids a native SQLite dependency on iOS).
- Changing `minSdkVersion` (stays 21) or iOS deployment target.

---

## Constraints & assumptions

- Branch: `upgrade-master-dec-2026`; HEAD = `2845215` (v1.7.0, fully pushed).
- Toolchain: Flutter 3.38.10, Dart 3.10.9, AGP 8.13.1, Kotlin 2.1.0, Java 17, Gradle 8.13, `compileSdk 36`, `targetSdkVersion 36`, `minSdkVersion 21`.
- `master` mirrors upstream `icapps/flutter-background-location-tracker` v1.6.1 — do not touch it.
- `flutter analyze` must report 0 issues; `flutter test` and `./gradlew :background_location_tracker:testDebugUnitTest` must stay green.
- `upgrade-master-jan-2026` remains alive until EOD staging verification; do not delete it here.
- Google Play policy: no `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` or `WAKE_LOCK` in plugin `AndroidManifest.xml` (WorkManager's transitive `WAKE_LOCK` is acceptable); `LocationUpdatesService` must stay `android:exported="false"`.
- `docs/designs/SITEMAP.md` must be updated.

---

## Acronyms & terms

- **ACK:** Acknowledgement — Dart callback returned `true`.
- **AGP:** Android Gradle Plugin.
- **FGS:** Foreground Service.
- **FIFO:** First-In, First-Out.
- **FLP:** Fused Location Provider (`FusedLocationProviderClient`, Google Play Services).
- **LMK:** Android Low Memory Killer.
- **OEM:** Original Equipment Manufacturer.
- **TTL:** Time-to-live (48 hours in this spec).
- **WAL:** SQLite Write-Ahead Logging.

---

## Design

### Architecture overview

```
Flutter UI (foreground)
  │  MethodChannel: com.icapps.background_location_tracker/foreground_channel
  ▼
BackgroundLocationTrackerPlugin ──► MethodCallHelper (Dispatchers.IO → Main)
  ├─ startTracking({rule?}) ──────► LocationUpdatesService (immediate FGS, PendingIntent registration)
  │                                      │
  │            OS delivers fix via FLP   │
  │                                      ▼
  │                              LocationUpdateReceiver (BroadcastReceiver)
  │                                │  - validate (mock, accuracy, coords, dedup interval)
  │                                │  - check TrackingRule cutoff
  │                                │  - insert into PendingDeliveryStore (SQLite WAL)
  │                                │  - cap at 2000 FIFO rows; prune 48h TTL
  │                                │  - enqueue DeliveryWorker (WorkManager)
  │                                ▼
  │                        DeliveryWorker (CoroutineWorker)
  │                                │  - wake/reuse FlutterBackgroundManager engine
  │                                │  - drain oldest rows via sendLocationToChannel()
  │                                │  - ACK → delete row (Dart returned true)
  │                                │  - NACK/exception → increment attempts; quarantine after 10
  │                                ▼
  │                        BackgroundChannel (Dart isolate)
  │                                │  'onLocationUpdate' → try { await callback(data); return true }
  │                                │                       catch → return false
  │                                ▼
  │                        Host App Dart Callback
  │                                │  Owns: local DB, auth, HTTP sync
  │                                └─ returns true (ACK) / throws (NACK)
  │
  ├─ stopTracking({clearPending}) ► LocationUpdatesService.stop()
  │                                  if clearPending: PendingDeliveryStore.clearAll()
  │                                  release FlutterEngine on stopTracking only
  │
  ├─ flushPendingUpdates() ───────► DeliveryWorker.enqueue(immediate=true)
  ├─ getTrackingStatus() ─────────► TrackingStatus (updated fields)
  ├─ getCurrentLocation() ────────► OneShotLocationProvider (unchanged)
  └─ openOemBatterySettings() ────► OemPowerHelper (unchanged)
```

**iOS architecture (parity):**

```
CLLocationManager (significant changes + standard updates)
  │  didUpdateLocations
  ▼
SwiftBackgroundLocationTrackerPlugin
  │  - interval throttle (trackingIntervalMs via SharedPrefsUtil)
  │  - accuracy filter (maxAccuracyMeters)
  │  - mock detection (CLLocation.isSimulatedBySoftware on iOS 15+)
  │  - check TrackingRule cutoff (activeDateYmd / dailyCutoffHm)
  │  - insert into PendingDeliveryStore.swift (file-backed JSON, 2000 FIFO, 48h TTL)
  │  - excludeFromBackup = true
  ▼
FlutterEngine (background)
  │  'onLocationUpdate' on background_channel
  ▼
BackgroundChannel (Dart isolate) → host callback → ACK/NACK → delete/retain row
```

---

## `PendingDeliveryStore` — Android (SQLite WAL)

**File:** `android/src/main/kotlin/com/icapps/background_location_tracker/delivery/PendingDeliveryStore.kt`  
**DB name:** `blt_delivery.db` (renamed from `managed.db` to avoid collisions with host-app databases)  
**Table:** `pending_deliveries`

```sql
CREATE TABLE IF NOT EXISTS pending_deliveries (
    id              INTEGER PRIMARY KEY AUTOINCREMENT,
    lat             REAL    NOT NULL,
    lon             REAL    NOT NULL,
    alt             REAL    NOT NULL DEFAULT 0.0,
    horizontal_accuracy REAL NOT NULL DEFAULT -1.0,
    vertical_accuracy   REAL NOT NULL DEFAULT -1.0,
    course          REAL    NOT NULL DEFAULT -1.0,
    course_accuracy REAL    NOT NULL DEFAULT -1.0,
    speed           REAL    NOT NULL DEFAULT -1.0,
    speed_accuracy  REAL    NOT NULL DEFAULT -1.0,
    timestamp_ms    INTEGER NOT NULL,
    is_mock         INTEGER NOT NULL DEFAULT 0,
    captured_at_ms  INTEGER NOT NULL UNIQUE,
    attempts        INTEGER NOT NULL DEFAULT 0,
    quarantined     INTEGER NOT NULL DEFAULT 0,
    created_at_ms   INTEGER NOT NULL
);
```

**Prefs table** (single-row for delivery metadata):

```sql
CREATE TABLE IF NOT EXISTS delivery_meta (
    id              INTEGER PRIMARY KEY CHECK (id = 1),
    last_delivered_ms INTEGER NOT NULL DEFAULT 0,
    last_captured_ms  INTEGER NOT NULL DEFAULT 0
);
```

**Key operations (all on `Dispatchers.IO`, WAL enabled):**

| Method | Behaviour |
|---|---|
| `insert(fix, nowMs)` | Insert or ignore (`UNIQUE` on `captured_at_ms`). After insert: if `count() > 2000`, delete oldest non-quarantined row. Prune rows where `created_at_ms < nowMs - 48h`. Update `last_captured_ms`. |
| `getOldest(limit, excludeQuarantined)` | `SELECT … WHERE quarantined=0 ORDER BY id ASC LIMIT ?` |
| `ack(id)` | `DELETE FROM pending_deliveries WHERE id=?`; update `last_delivered_ms`. |
| `nack(id)` | `UPDATE … SET attempts=attempts+1 WHERE id=?`; if `attempts >= 10` set `quarantined=1`. |
| `clearAll()` | `DELETE FROM pending_deliveries`. |
| `count()` | Count non-quarantined. |
| `countQuarantined()` | Count quarantined. |
| `lastCapturedMs()` / `lastDeliveredMs()` | Read from `delivery_meta`. |
| `pruneExpired(cutoffMs)` | Delete rows where `created_at_ms < cutoffMs`. |

**Singleton pattern:** `PendingDeliveryStore.getInstance(context: Context)` — `@Volatile` + double-checked locking.

---

## `PendingDeliveryStore` — iOS (file-backed JSON)

**File:** `ios/Classes/PendingDeliveryStore.swift`  
**Storage:** `applicationSupportDirectory/blt_pending_deliveries.json`  
**Backup exclusion:** `URLResourceValues.isExcludedFromBackup = true` after first write.

**On-disk format:** JSON array of delivery objects, newest appended. Max 2000 entries (oldest pruned on insert), 48h TTL.

```swift
struct PendingDelivery: Codable {
    let id: Int64        // monotonic counter (UserDefaults key: blt_delivery_counter)
    let lat: Double
    let lon: Double
    let alt: Double
    let horizontalAccuracy: Double
    let verticalAccuracy: Double
    let course: Double
    let courseAccuracy: Double
    let speed: Double
    let speedAccuracy: Double
    let timestampMs: Int64
    let isMock: Bool
    let capturedAtMs: Int64  // UNIQUE guard: reject if already in queue
    let attempts: Int
    let createdAtMs: Int64
}
```

**Key operations** (file-lock via `NSLock` or serial `DispatchQueue`):

| Method | Behaviour |
|---|---|
| `insert(_:)` | Reject if `capturedAtMs` duplicate. Append. Prune if count > 2000 (remove oldest). Prune TTL. |
| `oldest(limit:)` | Return first N non-quarantined entries by array order (chronological). |
| `ack(id:)` | Remove entry with matching `id`; update `lastDeliveredMs` in `UserDefaults`. |
| `nack(id:)` | Increment `attempts`; if `attempts >= 10`, mark `quarantined = true`. |
| `clearAll()` | Delete file. Reset counter. |
| `count()` | Non-quarantined count. |

---

## `TrackingRule` model

**Dart:** `lib/src/model/tracking_rule.dart`

```dart
@immutable
class TrackingRule {
  /// ISO date string "YYYY-MM-DD" for the active tracking day.
  /// null means no date-based auto-stop.
  final String? activeDateYmd;

  /// IANA timezone identifier (e.g. "Asia/Kolkata").
  /// Used to interpret dailyCutoffHm in local time.
  /// null means UTC.
  final String? timezoneId;

  /// "HH:mm" 24-hour time after which tracking auto-stops.
  /// null means no daily cutoff.
  final String? dailyCutoffHm;

  /// If true, tracking also auto-stops when the wall-clock date in
  /// [timezoneId] advances past [activeDateYmd].
  final bool autoStopOnDateChange;

  const TrackingRule({
    this.activeDateYmd,
    this.timezoneId,
    this.dailyCutoffHm,
    this.autoStopOnDateChange = false,
  });

  Map<String, dynamic> toMap() => {
    'active_date_ymd': activeDateYmd,
    'timezone_id': timezoneId,
    'daily_cutoff_hm': dailyCutoffHm,
    'auto_stop_on_date_change': autoStopOnDateChange,
  };
}
```

**Android:** `SharedPrefsUtil` stores `TrackingRule` fields under keys:  
`blt_rule_active_date_ymd`, `blt_rule_timezone_id`, `blt_rule_daily_cutoff_hm`, `blt_rule_auto_stop_on_date_change`.

`CutoffWorker` and `TrackingWatchdogWorker` read these prefs (replacing current `ShiftTimeUtil.isPastHardCutoff` which reads from `TrackingSession` — after refactor reads from `SharedPrefsUtil`).

---

## Breaking API changes (v1.7.0 → v1.8.0)

| Category | v1.7.0 (removed) | v1.8.0 (added/renamed) |
|---|---|---|
| **Removed Dart methods** | `startManagedTracking(config)` | — |
| | `stopManagedTracking()` | — |
| | `flushPendingLocations()` | — |
| | `syncAuthCredentials(token)` | — |
| **Removed Dart models** | `ManagedTrackingConfig` | — |
| | `FlushResult` | — |
| **Added Dart methods** | — | `startTracking({TrackingRule? rule})` |
| | — | `stopTracking({bool clearPending = false})` |
| | — | `flushPendingUpdates()` |
| **Updated Dart methods** | `getTrackingStatus()` → `TrackingStatus` | same name, different fields |
| **TrackingStatus fields** | `fgsRunning` | `serviceRunning` |
| | `pendingCount` | `pendingDeliveryCount` |
| | `lastSyncedMs` | `lastDeliveredMs` |
| | `syncCircuitState` | _(removed)_ |
| | — | `lastCapturedMs` (was absent) |
| | — | `quarantinedCount` (stays) |
| **BackgroundLocationUpdateData** | — | `+timestampMs` (default `0`) |
| | — | `+isMock` (default `false`) |
| **Config additions** | `AndroidConfig`: no `maxAccuracyMeters` | `+maxAccuracyMeters` (default `100f`) |
| | `IOSConfig`: no `trackingIntervalMs`, no `maxAccuracyMeters` | `+trackingIntervalMs`, `+maxAccuracyMeters` |
| **Removed Android files** | `AuthStore.kt` | — |
| | `LocationSyncEngine.kt` | — |
| | `LocationSyncWorker.kt` | — |
| | `ManagedTrackingController.kt` | — |
| | `ShiftTimeUtil.kt` | — |
| | `TrackingDatabase.kt` (replaced) | `PendingDeliveryStore.kt` |
| **Added Android files** | — | `delivery/PendingDeliveryStore.kt` |
| | — | `delivery/DeliveryWorker.kt` |
| **Removed Dart files** | `lib/src/model/managed/managed_tracking_config.dart` | — |
| | `lib/src/model/managed/flush_result.dart` | — |
| **Added Dart files** | — | `lib/src/model/tracking_rule.dart` |
| **Kept Dart files** | `lib/src/model/managed/fresh_location.dart` | (unchanged) |
| | `lib/src/model/managed/oem_settings_result.dart` | (unchanged) |
| | `lib/src/model/managed/tracking_status.dart` | (fields updated) |

---

## MethodChannel wire contracts

### `foreground_channel` → `startTracking`

Dart sends:
```dart
{
  'android_config_notification_body': String?,
  'android_config_notification_icon': String?,
  'android_config_enable_notification_location_updates': bool?,
  'android_config_cancel_tracking_action_text': String?,
  'android_config_enable_cancel_tracking_action': bool?,
  'android_max_accuracy_meters': double?,   // new
  'rule_active_date_ymd': String?,          // new (TrackingRule fields, all nullable)
  'rule_timezone_id': String?,
  'rule_daily_cutoff_hm': String?,
  'rule_auto_stop_on_date_change': bool?,
}
```

Android returns: `void` (success) / throws `PlatformException` on permission missing.  
iOS returns: `void`.

### `foreground_channel` → `stopTracking`

Dart sends:
```dart
{ 'clear_pending': bool }
```

Returns: `void`.

### `foreground_channel` → `flushPendingUpdates`

Dart sends: `{}` (no args).  
Android returns: `int` (rows enqueued for delivery).  
iOS returns: `int`.

### `foreground_channel` → `getTrackingStatus`

Returns map:
```
{
  'is_active': bool,
  'service_running': bool,          // renamed from fgs_running
  'pending_delivery_count': int,    // renamed from pending_count
  'quarantined_count': int,
  'last_captured_ms': int,
  'last_delivered_ms': int,         // renamed from last_synced_ms
  'has_fine_location': bool,
  'has_background_location': bool,
  'has_notifications': bool,
  'ignoring_battery_opt': bool,
  'oem_manufacturer': String,
  'oem_needs_manual_setup': bool,
}
```

### `background_channel` → `onLocationUpdate`

Native sends:
```
{
  'logging_enabled': bool,
  'lat': double,
  'lon': double,
  'alt': double,
  'vertical_accuracy': double,
  'horizontal_accuracy': double,
  'course': double,
  'course_accuracy': double,
  'speed': double,
  'speed_accuracy': double,
  'timestamp_ms': int,         // new
  'is_mock': bool,             // new
}
```

Dart returns: `bool` — `true` = ACK (delete row), `false` = NACK (retain row).

---

## ACK delivery loop (Android)

```
DeliveryWorker.doWork():
  rows = PendingDeliveryStore.getOldest(limit=50)
  for each row:
    result = FlutterBackgroundManager.sendLocationToChannel(ctx, row)  // suspending
    if result == true:
      PendingDeliveryStore.ack(row.id)
    else:
      PendingDeliveryStore.nack(row.id)
  if still rows remain after drain: re-enqueue self
  return Result.success()
```

`FlutterBackgroundManager.sendLocationToChannel()`:
- Calls `backgroundChannel.invokeMethod("onLocationUpdate", args)` with a `MethodChannel.Result` callback.
- Suspends on a `CompletableDeferred<Boolean>`.
- On `result.success(true)` → resolves `true`; on `success(false)` / `error` / engine detach → resolves `false`.
- Does NOT clear `backgroundChannel` in `onDetachedFromEngine()` while tracking active.
- Releases `FlutterEngine` only when `stopTracking()` is called.

---

## `LocationUpdatesService` changes (Android)

- **Remove** `LocationCallback` and `fusedLocationClient.requestLocationUpdates(request, callback, looper)`.
- **Keep** `PendingIntent` path: `fusedLocationClient.requestLocationUpdates(request, pendingIntent)` where `pendingIntent = PendingIntent.getBroadcast(ctx, 0, Intent(ctx, LocationUpdateReceiver::class.java), FLAG_UPDATE_CURRENT or FLAG_MUTABLE)`.
- `LocationUpdateReceiver` receives all fixes (both legacy and new unified path).
- Remove `ActiveTrackingMode` enum (`NONE/LEGACY/MANAGED`) — there is now only one mode.
- `startTracking()` and `stopTracking()` work via static `Context` only; no `Activity` binding required.

**`LocationUpdateReceiver.processLocations()` simplified:**

```
for each sorted fix:
  if rule != null && isPastCutoff(fix.time, rule): stop capture; break
  if !isLocationValid(fix, isFirstFix, maxAccuracyMeters): continue
  if dedup(fix.time, lastCapturedMs, intervalMs): continue
  store.insert(fix)
  if fix.time > lastCapturedMs: update SharedPrefsUtil.lastCapturedMs
enqueue DeliveryWorker
```

The `isLocationValid` function now accepts `isMockAllowed: Boolean` (from `SharedPrefsUtil`) and `maxAccuracyMeters: Float` (from `SharedPrefsUtil`, default `100f`). If `isMockAllowed=false` and `LocationCompat.isMock(location)=true`, **still insert with `is_mock=1`** (do not reject — host app decides what to do with mock fixes; the host callback can filter). This is a change from the v1.7.0 behaviour which silently dropped mock fixes.

> **Rationale:** Removing mock fixes silently surprised testers using emulator GPS. The host app is better positioned to decide (they may want to allow mocks in debug builds). Filtering is now advisory via the `isMock` field on `BackgroundLocationUpdateData`.

---

## iOS changes (`ForegroundChannel.swift`, `SwiftBackgroundLocationTrackerPlugin.swift`)

1. **Fix `isTracking` desync:** `ForegroundChannel.isTracking` initialized from `SharedPrefsUtil.isTracking()` on plugin registration, not hardcoded `false`.
2. **Interval throttling:** `lastDeliveredTimestampMs` stored in `SharedPrefsUtil`; skip fix if `fix.timestampMs - lastDeliveredTimestampMs < trackingIntervalMs`.
3. **Accuracy filter:** Skip fix if `fix.horizontalAccuracy > maxAccuracyMeters` (default: `100.0`).
4. **Mock detection:** `fix.isSimulatedBySoftware` on iOS 15+; older: always `false`.
5. **Remove** `locationData: CLLocation?` single slot.
6. **Insert** into `PendingDeliveryStore.swift`.
7. **Drain** via `BackgroundChannel` on `'initialized'` event from Dart isolate.
8. **ACK loop:** Identical to Android — delete on `true`, increment attempts on `false`/exception, quarantine after 10.
9. **Notification permission:** Use `UNUserNotificationCenter.current().requestAuthorization` for `has_notifications`; remove `UIApplication.shared.isRegisteredForRemoteNotifications` fallback.

---

## Alternatives considered

| Alternative | Rejected reason |
|---|---|
| **Keep managed HTTP inside plugin; just make `empId`/etc optional** | Does not achieve the goal of making the plugin API-agnostic. Host apps would still see the HTTP surface; the OkHttp dependency and auth circuit breaker remain. |
| **Room + LiveData instead of raw SQLite** | Room adds ~300 KB to plugin AAR and requires annotation processing. Raw `SQLiteOpenHelper` is simpler, already used in v1.7.0, and WAL mode provides sufficient crash safety. |
| **iOS SQLite instead of file-backed JSON** | Requires bridging `libsqlite3` or adding `sqlite3.swift`. JSON file + `NSLock` is sufficient for ≤2000 entries and avoids native dependency. Performance is acceptable (< 20ms read/write for 2000 rows on modern devices). |
| **WorkManager `ListenableWorker` with `ProgressUpdater` for ACK** | Overly complex. `CoroutineWorker` with direct channel invocation is simpler and already in the project. |
| **Stream-based Dart delivery instead of polling DeliveryWorker** | EventChannel streams cannot be reliably read from a background isolate that may be cold-started by WorkManager. `MethodChannel` with explicit `invokeMethod` is the established pattern in this plugin. |
| **Remove `CutoffWorker`/`TrackingWatchdogWorker` entirely** | They serve as OEM-kill recovery and auto-stop infrastructure. Any host app can benefit from time-based auto-stop without knowing the host app's shift concept. Keeping them agnostic (reading `TrackingRule` from prefs) is a net value add. |

---

## Risks & mitigations

| Risk | Likelihood | Impact | Mitigation |
|---|---|---|---|
| **SQLite WAL `blt_delivery.db` conflicts with host-app databases** | Low | Medium | Unique DB name `blt_delivery.db`; stored in plugin's own `getDatabasePath` context; host app cannot access it without `run-as`. |
| **DeliveryWorker tight-retry thrashing** (loop of NACK rows) | Medium | Medium | `nack()` increments `attempts`; quarantine after 10. `DeliveryWorker` skips quarantined rows. `TrackingWatchdogWorker` logs quarantine count for host-app diagnostics via `getTrackingStatus()`. |
| **FlutterEngine startup latency blocks first ACK** | Medium | Low | `DeliveryWorker` queues fixes; engine boots once per WorkManager invocation (not per fix). Existing `FlutterBackgroundManager` reuse logic avoids redundant engine starts. |
| **iOS `PendingDeliveryStore.swift` file corruption on crash-during-write** | Low | Medium | Write atomically via temp file + `FileManager.replaceItem(at:withItemAt:)`. On decode error, log and reset the queue (lose unflushed fixes rather than crash). |
| **`captured_at_ms UNIQUE` collisions** when device clock jumps backward | Low | Low | `INSERT OR IGNORE` — duplicate fix is silently dropped; at worst one fix is lost per clock event. |
| **Android Auto Backup including plugin prefs/DB** | Medium | Low | Plugin SQLite DB in `getDatabasePath` path: add `<exclude domain="database" path="blt_delivery.db" />` to `res/xml/blt_backup_rules.xml`; reference in `AndroidManifest.xml` via `android:dataExtractionRules` and `android:fullBackupContent`. SharedPrefs already use `MODE_PRIVATE` and are excluded by default on API 31+. |
| **`ForegroundServiceStartNotAllowedException` on boot** | Medium | Medium | `BootCompletedReceiver` already catches this (from v1.7.0) and posts a tap-to-resume notification. `DeliveryWorker` can still drain the queue without the FGS being active, via WorkManager. |
| **iOS background app refresh disabled by user** | Medium | Medium | Significant location changes (`startMonitoringSignificantLocationChanges`) continue to work even when app refresh is off. PendingDeliveryStore drains on next foreground or significant-change event. |
| **v1.7.0 → v1.8.0 breaking API change** | High | High (host apps) | Document migration guide in `CHANGELOG.md`. `flutter_savera_staff` is the only known consumer; migration steps: replace `startManagedTracking(config)` → `startTracking(rule: TrackingRule(...))`, move HTTP sync to host callback. |
| **`is_mock` field confusing host apps that use emulator** | Low | Low | Document clearly: `isMock=true` does not block delivery; host app decides to filter or allow. |

---

## Implementation plan

Each step must be verified before the next begins.

---

### Step 1 — Remove managed HTTP / host-app components

**Files to delete:**
- `android/src/main/kotlin/com/icapps/background_location_tracker/managed/AuthStore.kt`
- `android/src/main/kotlin/com/icapps/background_location_tracker/managed/LocationSyncEngine.kt`
- `android/src/main/kotlin/com/icapps/background_location_tracker/managed/LocationSyncWorker.kt`
- `android/src/main/kotlin/com/icapps/background_location_tracker/managed/ManagedTrackingController.kt`
- `android/src/main/kotlin/com/icapps/background_location_tracker/managed/ShiftTimeUtil.kt`
- `android/src/main/kotlin/com/icapps/background_location_tracker/managed/TrackingDatabase.kt`
- `lib/src/model/managed/managed_tracking_config.dart`
- `lib/src/model/managed/flush_result.dart`

**Files to modify:**

| File | Change |
|---|---|
| `android/build.gradle` | Remove `implementation "com.squareup.okhttp3:okhttp:..."` and `implementation "com.squareup.okhttp3:mockwebserver:..."` (test). Keep `implementation "androidx.work:work-runtime-ktx:..."`. |
| `android/src/main/kotlin/.../MethodCallHelper.kt` | Remove method handlers: `startManagedTracking`, `stopManagedTracking`, `flushPendingLocations`, `syncAuthCredentials`. Keep: `startTracking`, `stopTracking`, `isTracking`, `initialize`, `checkAutoStart`, `getCurrentLocation`, `openOemBatterySettings`, `getTrackingStatus`. |
| `android/src/main/kotlin/.../service/LocationUpdatesService.kt` | Remove `ActiveTrackingMode`, managed-mode branches, `LocationCallback`. Unify onto `PendingIntent` path only (see Step 2A). |
| `android/src/main/kotlin/.../managed/LocationUpdateReceiver.kt` | Remove `ManagedTrackingController`, `AuthStore`, `TrackingSession`, `LocationSyncWorker` references. Keep `processLocations` logic, simplified (see Step 2A). Keep file; rename package to `delivery` → move to `delivery/LocationUpdateReceiver.kt`. |
| `android/src/main/kotlin/.../managed/BootCompletedReceiver.kt` | Remove `ManagedTrackingController` reference. On boot: restart FGS if `SharedPrefsUtil.isTracking()`. Enqueue `DeliveryWorker`. Move to `delivery/BootCompletedReceiver.kt`. |
| `android/src/main/kotlin/.../managed/CutoffWorker.kt` | Replace `ShiftTimeUtil`/`ManagedTrackingController` with `SharedPrefsUtil` reads of `TrackingRule` fields. Move to `delivery/CutoffWorker.kt`. |
| `android/src/main/kotlin/.../managed/TrackingWatchdogWorker.kt` | Same: replace managed deps with `SharedPrefsUtil` + `PendingDeliveryStore`. Move to `delivery/TrackingWatchdogWorker.kt`. |
| `android/src/main/kotlin/.../managed/OneShotLocationProvider.kt` | Move to `delivery/OneShotLocationProvider.kt` (no logic change). |
| `android/src/main/AndroidManifest.xml` | Update receiver/worker package paths to `delivery`. Remove `LocationSyncWorker` WorkManager worker declaration. |
| `ios/Classes/ForegroundChannel.swift` | Remove managed method stubs (`startManagedTracking`, `stopManagedTracking`, `flushPendingLocations`, `syncAuthCredentials`). |
| `lib/src/channel/foreground_channel.dart` | Remove `startManagedTracking`, `stopManagedTracking`, `flushPendingLocations`, `syncAuthCredentials`, imports of `ManagedTrackingConfig`, `FlushResult`. |
| `lib/src/background_location_tracker_manager.dart` | Remove managed public API methods. Update `startTracking` to accept optional `TrackingRule`. Add `flushPendingUpdates()`. |
| `lib/background_location_tracker.dart` | Remove exports of `ManagedTrackingConfig`, `FlushResult`. Add export of `TrackingRule`. |

**JVM tests to delete:** `AuthStoreTest.kt`, `LocationSyncEngineTest.kt`.  
**JVM tests to update:** `LocationUpdateReceiverTest.kt`, `CutoffAndWatchdogTest.kt`, `BootCompletedReceiverTest.kt` — remove managed deps; use new package paths.  
**Dart tests to update:** `test/src/managed_api_test.dart` → remove managed API tests.

**Acceptance check:**
```bash
flutter analyze                          # 0 issues
flutter test                             # green
cd example/android && ./gradlew :background_location_tracker:testDebugUnitTest  # green (fewer tests now OK)
cd example && flutter build apk --debug  # builds without OkHttp
```

---

### Step 2A — Android: `PendingDeliveryStore` + `DeliveryWorker` + unified `PendingIntent` capture

**New files:**
- `android/src/main/kotlin/com/icapps/background_location_tracker/delivery/PendingDeliveryStore.kt`
- `android/src/main/kotlin/com/icapps/background_location_tracker/delivery/DeliveryWorker.kt`

**`PendingDeliveryStore.kt`:**
- Singleton `getInstance(ctx)`.
- WAL mode via `onConfigure`.
- Schema: `pending_deliveries` + `delivery_meta` as above.
- All public methods are `@WorkerThread`; callers must dispatch on `Dispatchers.IO`.

**`DeliveryWorker.kt`:**
```kotlin
class DeliveryWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val store = PendingDeliveryStore.getInstance(applicationContext)
        store.pruneExpired(System.currentTimeMillis() - TTL_MS)
        val rows = store.getOldest(BATCH_SIZE)
        if (rows.isEmpty()) return Result.success()
        for (row in rows) {
            val acked = FlutterBackgroundManager.sendLocationToChannel(applicationContext, row)
            if (acked) store.ack(row.id) else store.nack(row.id)
        }
        if (store.count() > 0) enqueueImmediate(applicationContext) // drain remainder
        return Result.success()
    }
    companion object {
        const val BATCH_SIZE = 50
        const val TTL_MS = 48 * 3600 * 1000L
        fun enqueue(ctx: Context, immediate: Boolean) { /* WorkManager OneTimeWorkRequest */ }
    }
}
```

**`FlutterBackgroundManager.kt` changes:**
- Remove `pendingLocation: Location?` field.
- `sendLocation(ctx, location)` → insert into `PendingDeliveryStore`; enqueue `DeliveryWorker`.
- Add `sendLocationToChannel(ctx, row: PendingDelivery): Boolean` (suspending) using `CompletableDeferred<Boolean>` + `MethodChannel.Result` callback. Returns `false` on exception or engine detach.
- Do NOT null `backgroundChannel` in `onDetachedFromEngine()` while `SharedPrefsUtil.isTracking()` is true.
- Release engine and null `backgroundChannel` only in `stopTracking()`.

**`LocationUpdatesService.kt` changes:**
- Remove `LocationCallback`, `fusedLocationClient.requestLocationUpdates(request, callback, Looper)`.
- In `onStartCommand`: register `PendingIntent` → `LocationUpdateReceiver` via `fusedLocationClient.requestLocationUpdates(request, pendingIntent)`.
- `LocationRequest.Builder(priority, intervalMs).setMinUpdateIntervalMillis(minIntervalMs).setMaxUpdateDelayMillis(maxDelayMs).build()`.
- `PendingIntent.getBroadcast(ctx, 0, Intent(ctx, LocationUpdateReceiver::class.java), FLAG_UPDATE_CURRENT or FLAG_MUTABLE)`.
- Keep all v1.7.0 correctness: `startForeground` in `onStartCommand`, `START_STICKY` null-intent check, `onTimeout` recovery notification, zero wake lock.

**`LocationUpdateReceiver.processLocations()` simplified signature:**
```kotlin
internal fun processLocations(
    context: Context,
    locations: List<Location>,
    nowMs: Long = System.currentTimeMillis(),
    store: PendingDeliveryStore = PendingDeliveryStore.getInstance(context),
    onStopCapture: (Context, String) -> Unit = { ctx, _ -> LocationUpdatesService.stopCapture(ctx) }
): Int
```

No `ManagedTrackingController`, no `LocationSyncWorker`. Reads `TrackingRule` fields from `SharedPrefsUtil`; calls `DeliveryWorker.enqueue`.

**New `SharedPrefsUtil` keys:**
```
blt_max_accuracy_meters   (Float, default 100f)
blt_rule_active_date_ymd  (String, nullable)
blt_rule_timezone_id      (String, nullable)
blt_rule_daily_cutoff_hm  (String, nullable)
blt_rule_auto_stop_on_date_change (Boolean, default false)
blt_last_captured_ms      (Long, default 0)
blt_last_delivered_ms     (Long, default 0)
```

**`AndroidManifest.xml` additions:**
```xml
<receiver android:name=".delivery.LocationUpdateReceiver" android:exported="false" />
<receiver android:name=".delivery.BootCompletedReceiver" android:exported="false">
    <intent-filter>
        <action android:name="android.intent.action.BOOT_COMPLETED" />
        <action android:name="android.intent.action.MY_PACKAGE_REPLACED" />
    </intent-filter>
</receiver>
<provider android:name="androidx.startup.InitializationProvider" ... /> <!-- WorkManager init -->
<service android:name="androidx.work.impl.foreground.SystemForegroundService" ... />
```

**Backup exclusion:** Add `res/xml/blt_backup_rules.xml`:
```xml
<?xml version="1.0" encoding="utf-8"?>
<data-extraction-rules>
    <cloud-backup>
        <exclude domain="database" path="blt_delivery.db" />
        <exclude domain="sharedpref" path="FlutterSharedPreferences.xml" />
    </cloud-backup>
    <device-transfer>
        <exclude domain="database" path="blt_delivery.db" />
    </device-transfer>
</data-extraction-rules>
```

Reference in `AndroidManifest.xml` `<application>`:
```xml
android:dataExtractionRules="@xml/blt_backup_rules"
android:fullBackupContent="@xml/blt_backup_rules"
```

**JVM tests (new/updated in `delivery/` package):**
- `PendingDeliveryStoreTest.kt`: insert, FIFO cap, TTL prune, ack, nack/quarantine, clearAll, duplicate `captured_at_ms` guard, `delivery_meta` updates.
- `DeliveryWorkerTest.kt`: WorkManager TestDriver; ACK path deletes row; NACK path increments attempts; engine-unavailable path retains row.
- `LocationUpdateReceiverTest.kt`: valid fix → inserted; mock fix → inserted with `is_mock=1`; out-of-range → skipped; past cutoff → skipped, `stopCapture` called.
- `CutoffAndWatchdogTest.kt`: reads `TrackingRule` from `SharedPrefsUtil`; triggers stop at cutoff.
- `BootCompletedReceiverTest.kt`: on boot with `isTracking=true` → enqueues `DeliveryWorker`.

**Acceptance check:**
```bash
cd example/android && ./gradlew :background_location_tracker:testDebugUnitTest --rerun-tasks  # green
cd example && flutter build apk --debug
adb install -r build/app/outputs/flutter-apk/app-debug.apk
# startTracking → move → verify logcat "DeliveryWorker: acked row" → stopTracking
```

---

### Step 2B — iOS: `PendingDeliveryStore.swift` + accuracy/interval/mock filtering

**New file:** `ios/Classes/PendingDeliveryStore.swift`  
**Modified files:** `ios/Classes/SwiftBackgroundLocationTrackerPlugin.swift`, `ios/Classes/ForegroundChannel.swift`, `ios/Classes/SharedPrefsUtil.swift`

**`SharedPrefsUtil.swift` additions:**
```swift
static func trackingIntervalMs() -> Int64  // key: blt_tracking_interval_ms, default: 10_000
static func maxAccuracyMeters() -> Double  // key: blt_max_accuracy_meters, default: 100.0
static func lastDeliveredTimestampMs() -> Int64 // key: blt_last_delivered_ts_ms
static func saveLastDeliveredTimestampMs(_ ms: Int64)
static func ruleActiveDateYmd() -> String?
static func ruleTimezoneId() -> String?
static func ruleDailyCutoffHm() -> String?
static func ruleAutoStopOnDateChange() -> Bool
```

**`SwiftBackgroundLocationTrackerPlugin.swift` changes:**
- Remove `locationData: CLLocation?` field.
- `locationManager(_:didUpdateLocations:)`: for each location:
  1. Interval throttle: skip if `fix.timestampMs - lastDeliveredTimestampMs < trackingIntervalMs`.
  2. Accuracy filter: skip if `fix.horizontalAccuracy < 0 || fix.horizontalAccuracy > maxAccuracyMeters`.
  3. Rule cutoff check: skip if past `dailyCutoffHm` in `timezoneId`.
  4. `PendingDeliveryStore.shared.insert(fix)`.
  5. `SharedPrefsUtil.saveLastCapturedMs(fix.timestampMs)`.
  6. If Dart isolate initialized: drain queue.
- On `'initialized'` from Dart: drain queue via `sendNextPending()`.
- `sendNextPending()`: get oldest non-quarantined fix; `invokeMethod("onLocationUpdate", args)` with result callback:
  - `true` → `store.ack(id)`; `SharedPrefsUtil.saveLastDeliveredTimestampMs(fix.timestampMs)`; call `sendNextPending()` again.
  - `false`/error → `store.nack(id)`.

**`ForegroundChannel.swift` changes:**
- `isTracking` property: `SharedPrefsUtil.isTracking()` on init.
- Remove managed method stubs.
- Add `startTracking(rule:)` parsing and saving `TrackingRule` fields to `SharedPrefsUtil`.
- Add `stopTracking(clearPending:)`: if `clearPending`, call `PendingDeliveryStore.shared.clearAll()`.
- Add `flushPendingUpdates()`: return `PendingDeliveryStore.shared.count()` and trigger drain.
- `getTrackingStatus()`: return updated map with new field names; add `pending_delivery_count`, `last_captured_ms`, `last_delivered_ms`; remove `sync_circuit_state`.

**Acceptance check:**
```bash
cd example && flutter build ios --no-codesign
# (manual test in Simulator or physical device)
```

---

### Step 3 — Models, `TrackingRule`, public API, `BackgroundChannel` ACK

**Files to create:**
- `lib/src/model/tracking_rule.dart`

**Files to modify:**

| File | Change |
|---|---|
| `lib/src/model/background_location_update_data.dart` | Add `final int timestampMs` (default `0`), `final bool isMock` (default `false`). Update `fromMap`, `toMap`, `==`, `hashCode`, `toString`, `copyWith`. |
| `lib/src/channel/background_channel.dart` | Wrap `await callback(data)` in try/catch: `try { await callback(data); return true; } catch (_) { return false; }`. Parse `timestamp_ms` and `is_mock` from args. |
| `lib/src/model/managed/tracking_status.dart` | Rename fields: `fgsRunning→serviceRunning`, `pendingCount→pendingDeliveryCount`, `lastSyncedMs→lastDeliveredMs`. Remove `syncCircuitState`. Add `lastCapturedMs`. Update `fromMap`, `toMap`, `inactive`, `==`, `hashCode`. |
| `lib/src/channel/foreground_channel.dart` | `startTracking({AndroidConfig? config, TrackingRule? rule})` — serialize `rule` fields into map. `stopTracking({bool clearPending = false})` — pass `clear_pending`. `flushPendingUpdates() → Future<int>`. |
| `lib/src/background_location_tracker_manager.dart` | Update public API to match above. |
| `lib/src/model/config/ios_config.dart` | Add `final int? trackingIntervalMs`, `final double? maxAccuracyMeters`. |
| `lib/src/model/config/android_config.dart` | Add `final double? maxAccuracyMeters` (sent as `android_max_accuracy_meters`). |
| `lib/background_location_tracker.dart` | Export `TrackingRule`. Remove exports of `ManagedTrackingConfig`, `FlushResult`. |

**`MethodCallHelper.kt` changes:**
- `startTracking` handler: read `rule_*` keys; persist to `SharedPrefsUtil`; register `CutoffWorker` if `daily_cutoff_hm != null`.
- `stopTracking` handler: if `clear_pending == true`, call `PendingDeliveryStore.getInstance(ctx).clearAll()`.
- `flushPendingUpdates` handler: `DeliveryWorker.enqueue(ctx, immediate=true)`; return `store.count()`.
- `getTrackingStatus` handler: build updated map with new field names.

**Acceptance check:**
```bash
flutter analyze   # 0 issues
flutter test      # green (updated tests)
```

---

### Step 4 — Tests (Dart + JVM)

**Dart tests — update `test/src/managed_api_test.dart` → `test/src/delivery_api_test.dart`:**
- `TrackingRule` serialization/deserialization.
- `TrackingStatus.fromMap` with new field names; `TrackingStatus.inactive()` defaults.
- `BackgroundLocationUpdateData` with `timestampMs`, `isMock`; backward-compat `fromMap` without those keys.
- `BackgroundChannel.handleLocationUpdate` returns `false` when callback throws.
- `IOSConfig` and `AndroidConfig` new fields round-trip.

**JVM tests — keep:**
- `NotificationUtilTest.kt`
- `OemPowerHelperTest.kt`
- `BootCompletedReceiverTest.kt` (updated for new package)

**JVM tests — new:**
- `PendingDeliveryStoreTest.kt` (see Step 2A)
- `DeliveryWorkerTest.kt` (see Step 2A)
- `LocationUpdateReceiverTest.kt` (updated: no managed deps, mock fix → `is_mock=1`)

**Acceptance check:**
```bash
flutter test
cd example/android && ./gradlew :background_location_tracker:testDebugUnitTest --rerun-tasks
```

---

### Step 5 — Example app + version bump

**`example/lib/main.dart`:**
- Replace `startManagedTracking(ManagedTrackingConfig(...))` with:
  ```dart
  BackgroundLocationTrackerManager.startTracking(
    rule: TrackingRule(
      activeDateYmd: '2026-11-30',
      timezoneId: 'Asia/Kolkata',
      dailyCutoffHm: '23:55',
      autoStopOnDateChange: true,
    ),
  );
  ```
- Replace `stopManagedTracking()` with `stopTracking(clearPending: false)`.
- Add a `Flush` button: `BackgroundLocationTrackerManager.flushPendingUpdates()`.
- Remove `syncAuthCredentials`, `flushPendingLocations` calls.
- `handleBackgroundUpdated` callback: log `data.timestampMs` and `data.isMock`.

**`pubspec.yaml`:** Bump version to `1.8.0`.  
**`CHANGELOG.md`:** Add `1.8.0` migration guide (removed APIs → replacement).  
**`docs/designs/agnostic-delivery-queue-refactor.md`:** Update `Status: Approved → Implemented`.  
**`docs/designs/SITEMAP.md`:** Add entry for this doc.

**Acceptance check:**
```bash
flutter analyze && flutter test
cd example && flutter build apk --debug
adb install -r build/app/outputs/flutter-apk/app-debug.apk
```

---

### Step 6 — Device verification

**Order: SM_J720F (Android 10 / API 29) first, then Pixel_9_Pro_Fold_API36 (Android 16 / API 36).**

**SM_J720F checklist:**
- [ ] `startTracking()` → FGS notification appears.
- [ ] GPS fixes reach host callback (logcat "DeliveryWorker: acked row N").
- [ ] Swipe app from Recents → tracking continues (PendingIntent path).
- [ ] `stopTracking(clearPending: false)` → notification gone; buffered fixes survive.
- [ ] `flushPendingUpdates()` → DeliveryWorker drains queue.
- [ ] `getTrackingStatus()` → `serviceRunning: true`, `pendingDeliveryCount: N`.
- [ ] Reboot device → BootCompletedReceiver restarts FGS; DeliveryWorker enqueued.

**Pixel_9_Pro_Fold_API36 checklist:**
- [ ] All SM_J720F checks above.
- [ ] Fold/Unfold while tracking → no crash, fixes continue.
- [ ] `adb shell am send-trim-memory ... RUNNING_CRITICAL` → FGS survives or restarts via `START_STICKY`.
- [ ] `onTimeout` triggered (force via WorkManager test driver) → recovery notification shown.

---

### Step 7 — Git commit & push

```bash
git add -A
git commit -m "Refactor: app-agnostic ACK-guaranteed delivery queue; remove managed HTTP (v1.8.0)"
git push origin upgrade-master-dec-2026
```

---

## Post-implementation

- Suggest `/egm-drift-report docs/designs/agnostic-delivery-queue-refactor.md` (T2 requirement).
- Wire `flutter_savera_staff` to `ref: upgrade-master-dec-2026` and update its `handleBackgroundUpdated` callback to own HTTP sync.
- Delete `upgrade-master-jan-2026` after EOD staging tests pass (user confirmation required).

## Implementation notes

- **Monotonic `capture_seq` UNIQUE key:** Used `SharedPrefsUtil.nextCaptureSequence(ctx)` as the `UNIQUE` key in `pending_deliveries` instead of `captured_at_ms` so backward clock jumps and same-millisecond FLP batches never silently drop fixes.
- **Engine-unavailability separation:** `FlutterBackgroundManager.sendLocationToChannel()` returns `DeliveryResult` (`ACKED`, `NACKED`, `ENGINE_UNAVAILABLE`); `DeliveryWorker` returns `Result.retry()` on `ENGINE_UNAVAILABLE` so cold-start delays do not increment `attempts` or prematurely quarantine healthy rows. `invokeMethod` is dispatched on `Dispatchers.Main` with a 15 s init timeout and 30 s ACK timeout.
- **WorkManager deduplication & NACK backoff:** `DeliveryWorker.enqueue()` uses `ExistingWorkPolicy.KEEP` (or `REPLACE` on explicit flush / continuation) on `"blt_delivery_work"`, with a 500 ms initial delay when a batch contains NACKs.
- **iOS serial drain trampoline:** `SwiftBackgroundLocationTrackerPlugin.triggerDrain()` uses a serial `DispatchQueue` (`isDraining` guard) and async callback chaining instead of unbounded stack recursion.
- **`clearAll()` metadata reset:** `PendingDeliveryStore.clearAll()` resets `delivery_meta` (`last_delivered_ms = 0`, `last_captured_ms = 0`) so subsequent sessions do not dedupe against a cleared session.
- **Library manifest merge safety:** Kept Android Auto Backup exclusion guidance in `MIGRATION.md` rather than adding `android:fullBackupContent` / `android:dataExtractionRules` to the plugin `<application>` tag, avoiding host-app manifest merger conflicts.
