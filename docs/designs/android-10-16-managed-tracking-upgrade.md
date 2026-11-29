# Android 10–16+ Core Fixes, Managed Native Tracking Mode, One-Shot GPS & OEM Helper

Status: Implemented · Owner: kshivam117 · Last updated: 2026-11-29 · EGM tier: T2

## Problem statement

`background_location_tracker` (forked from `icapps/flutter-background-location-tracker` `v1.6.1`, branch `upgrade-master-dec-2026`, branched from `upgrade-master-jan-2026`) exhibits reliability, security, battery-policy, and memory defects on Android 10–16 (API 29–36) and OEM ROMs with background-process restrictions (Samsung, Oppo/Realme, OnePlus, Vivo/iQOO, Nothing, Pixel, Xiaomi):

1. **Silent foreground service failure on Android 12–16 (P0):** `LocationUpdatesService.startTracking()` calls `startService()` while the app is foregrounded and defers `NotificationUtil.startForeground()` to `onUnbind()`. On Android 12+ (API 31+), promoting to foreground from background inside `onUnbind()` throws `ForegroundServiceStartNotAllowedException` (silently caught), leaving the service non-foreground so `onNewLocation()` broadcasts to an already-unregistered `LocalBroadcastManager` receiver and drops updates.
2. **24-hour continuous `PARTIAL_WAKE_LOCK` (P0):** `LocationUpdatesService.kt` acquires a 24-hour wake lock (`"mijnmooiestraat:location_updates"`), triggering Google Play Vitals (>2h wake-lock policy violations) and OEM background-process termination (Samsung Device Care, Oppo/OnePlus Battery Guard, Vivo ABE).
3. **Silent no-op start/stop when unbound (P0):** `MethodCallHelper.kt` calls `serviceConnection.service?.startTracking()` / `stopTracking()` and returns `true` even when `serviceConnection.service == null` (always true in headless isolates or during cold start).
4. **Manifest security, AGP 8 compatibility & Android 11+ package-visibility bugs (P1):** `android/src/main/AndroidManifest.xml` retains a legacy `package` attribute (invalid under AGP 8+), exports `LocationUpdatesService` (`android:exported="true"`), guards it with `android:permission="android.permission.ACCESS_BACKGROUND_LOCATION"`, duplicates `ACCESS_COARSE_LOCATION`, lacks `INTERNET`, and lacks `<queries>` blocks needed to resolve OEM battery/autostart intents on Android 11+ (API 30+).
5. **Engine teardown & notification bugs (P1):** `BackgroundLocationTrackerPlugin.onDetachedFromEngine()` invokes `FlutterBackgroundManager.cleanup()` even while tracking is active; `NotificationUtil.kt` passes the launcher icon (`context.getAppIcon()`) as the small notification icon (which renders as a solid white silhouette on Android 5+ monochrome status-bar notifications or fails when an adaptive icon resource cannot be rendered as a notification small icon), uses `PendingIntent.FLAG_IMMUTABLE` in the `< API 23` branch, passes a nullable `getLaunchIntentForPackage(...)` without null-checking, uses `PRIORITY_MAX` on API 21–25, and re-posts the persistent notification on every GPS fix even when live updates are disabled.
6. **Headless `FlutterEngine` memory overhead:** Field-work host apps (such as `flutter_savera_staff` / Savera Staff) that only need periodic GPS capture, offline queueing, and authenticated HTTP batch sync pay the estimated ~150 MB RAM footprint of a background `FlutterEngine`, increasing LMK termination frequency compared to a native-only Android background path (estimated ~15–25 MB RAM).

## Goals & non-goals

### Goals

- Keep `master` synced with upstream `icapps/flutter-background-location-tracker` (`3ebcc5b` / `v1.6.1`, verified zero commits behind `upstream/master` as of 2026-11-29).
- Preserve backward-compatible public Dart method signatures and return types on `BackgroundLocationTrackerManager` (`initialize`, `startTracking`, `stopTracking`, `isTracking`, `handleBackgroundUpdated`, `checkAutoStart`).
- Fix all P0/P1 core Android plugin defects for Android 10–16 (API 29–36).
- Add an opt-in native Android **Managed Tracking Mode** (zero background `FlutterEngine`) targeting daytime shift-based field tracking with configurable `baseUrl`, `endpointPath`, and HTTP headers: OS-managed FLP `PendingIntent` capture, atomic SQLite WAL queue, `WorkManager` + `OkHttp` batch sync engine with single-owner auth circuit breaker, timezone-anchored cutoff and 15-minute watchdog workers, API 35/36-safe `BootCompletedReceiver`, and updated `OemPowerHelper`.
- Add cross-platform one-shot `getCurrentLocation(timeoutMs, maxAgeMs)` (Android FLP + iOS `CLLocationManager`) so host apps can drop separate foreground location plugins without adding `geolocator`, plus deterministic non-throwing defaults on iOS for Android-only managed methods.
- Verify with Android JVM unit tests (Robolectric + MockWebServer + WorkManager Testing), Dart unit tests + `flutter analyze`, merged manifest inspection on the `example` debug APK, and live smoke testing on a connected physical Android device (`SM_J720F`, Samsung Galaxy J7 Duo).

### Non-goals

- Removing or breaking the legacy Flutter callback mode (`initialize` + `startTracking` + `FlutterBackgroundManager`).
- Storing or refreshing OAuth `refresh_token` values in native Kotlin code, or reading `FlutterSharedPreferences` from native code.
- Declaring `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` in the plugin source `AndroidManifest.xml` (restricted under Google Play policy).
- Supporting cross-midnight / overnight shifts inside the default daytime cutoff schedule (managed mode targets same-day shifts anchored to `punchDateYmd`).
- Implementing iOS native background SQLite/WorkManager managed sync (iOS implements one-shot `getCurrentLocation` and deterministic inactive/no-op defaults for Android-only managed calls).
- Modifying `master` branch history (all changes land on `upgrade-master-dec-2026`).

## Constraints & assumptions

- **Supported Android versions:** `minSdkVersion 21`, `compileSdk 36`, `targetSdkVersion 36`; primary reliability target Android 10–16 (API 29–36).
- **Toolchain:** Flutter `3.38.10`, Dart `3.10.9` (`sdk: ">=3.0.0 <4.0.0"` in both root `pubspec.yaml` and `example/pubspec.yaml`), AGP `8.13.1` (plugin) / `8.13.2` (example), Kotlin `2.1.0` (aligned across `android/build.gradle`, `example/android/settings.gradle`, and `example/android/build.gradle`), Java/JVM `17`, Gradle `8.13`.
- **Google Play policy compliance:** Plugin source `AndroidManifest.xml` omits `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` and `WAKE_LOCK` (note: `androidx.work:work-runtime-ktx` transitively merges `WAKE_LOCK` into host APKs for OS WorkManager scheduling; plugin code itself acquires zero `PowerManager.WakeLock` instances). `LocationUpdatesService` is `android:exported="false"` with `android:foregroundServiceType="location"`.
- **Single-owner auth:** The host Flutter app owns `refresh_token` and pushes updated short-lived `access_token` values via `syncAuthCredentials(...)`.
- **Branch policy:** `master` mirrors `upstream/master`. `upgrade-master-jan-2026` is the prior fork branch (`f16e551`); `upgrade-master-dec-2026` branches from `f16e551` and replaces `upgrade-master-jan-2026` once device testing passes.
- **Linter compliance:** All Dart files in root and `example/` must pass `flutter analyze` under `analysis_options.yaml`.

## Acronyms & terms

- **ABE:** Vivo Abnormal Behavior Engine (background process manager `com.vivo.abe`).
- **AGP:** Android Gradle Plugin.
- **ANR:** Application Not Responding.
- **FGS:** Foreground Service.
- **FIFO:** First-In, First-Out.
- **FLP:** Google Play Services Fused Location Provider (`FusedLocationProviderClient`).
- **LMK:** Android Low Memory Killer.
- **OEM:** Original Equipment Manufacturer (Samsung, Oppo, Realme, OnePlus, Vivo, iQOO, Nothing, Xiaomi).
- **Shift / Route Plan / Attendance / Punch Out:** Field-work session identifiers owned by the host application (`empId`, `routePlanId`, `attendanceId`, `punchDateYmd`) used to group queued GPS batches and scope same-day shift cutoffs.
- **WAL:** SQLite Write-Ahead Logging mode.

## Design

### Architecture overview

The plugin coordinates two mutually exclusive Android tracking modes via a single persisted `ActiveTrackingMode` (`NONE | LEGACY | MANAGED`) behind `com.icapps.background_location_tracker/foreground_channel`:

1. **Legacy Callback Mode (`LEGACY`):** `initialize()` -> `startTracking()` -> `LocationUpdatesService` starts immediately via `ContextCompat.startForegroundService()` and calls `ServiceCompat.startForeground(...)` in `onStartCommand()`, receives FLP `LocationCallback` fixes, and forwards them to `FlutterBackgroundManager`.
2. **Managed Native Mode (`MANAGED`, opt-in, zero background `FlutterEngine`):** `startManagedTracking(config)` -> `ManagedTrackingController` persists session state in SQLite WAL (`TrackingDatabase`) and auth/endpoint config in `AuthStore`, starts `LocationUpdatesService` in `MANAGED` mode (holding the foreground-service OOM bucket and avoiding Android 8+ background location throttling without attaching legacy `LocationCallback` or booting Dart), registers an OS-managed FLP `PendingIntent` targeting `LocationUpdateReceiver`, schedules `CutoffWorker` (`23:40:00` pre-flush + `23:55:15` hard capture stop) and `TrackingWatchdogWorker` (15-min periodic reconciliation), and drains batches via `LocationSyncWorker` / `LocationSyncEngine` (`OkHttpClient`).

```text
Flutter UI (foreground)
  │ MethodChannel: com.icapps.background_location_tracker/foreground_channel
  ▼
BackgroundLocationTrackerPlugin ──► MethodCallHelper (Dispatchers.IO -> Main)
  ├─ Legacy API ──────────────────► LocationUpdatesService (mode=LEGACY, immediate FGS) ──► FlutterBackgroundManager
  ├─ Managed API ─────────────────► ManagedTrackingController (mode=MANAGED)
  │                                   ├─ AuthStore (MODE_PRIVATE SharedPrefs)
  │                                   ├─ TrackingDatabase (Singleton SQLite WAL)
  │                                   ├─ LocationUpdatesService (mode=MANAGED, FGS only, no Dart engine)
  │                                   ├─ FLP PendingIntent ──► LocationUpdateReceiver ──► TrackingDatabase ──► LocationSyncWorker
  │                                   ├─ LocationSyncEngine (Mutex + cancellable OkHttp) ◄── LocationSyncWorker / flushNow()
  │                                   ├─ CutoffWorker (23:40 pre-flush + 23:55:15 hard stop)
  │                                   ├─ TrackingWatchdogWorker (15-min periodic check + balanced fallback)
  │                                   └─ BootCompletedReceiver (BOOT_COMPLETED / MY_PACKAGE_REPLACED)
  ├─ One-Shot GPS ────────────────► OneShotLocationProvider (Android FLP) / OneShotLocationRequest (iOS CoreLocation)
  └─ OEM Power Helper ────────────► OemPowerHelper (Android <queries> + ordered OEM ComponentNames)
```

### Detailed component design

#### 1. Core P0/P1 fixes (`android/src/main/kotlin/com/icapps/background_location_tracker/`)

- **Mode Ownership & Mutual Exclusion (`SharedPrefsUtil.kt`, `MethodCallHelper.kt`, `LocationUpdatesService.kt`):**
  - Persist `ActiveTrackingMode` (`NONE`, `LEGACY`, `MANAGED`) alongside `KEY_IS_TRACKING` and `KEY_NOTIFICATION_TITLE`.
  - Starting `MANAGED` mode stops any active `LEGACY` tracking first; starting `LEGACY` mode stops any active `MANAGED` capture first (leaving pending points to drain).
  - `isTracking()` returns `true` if either `LEGACY` (`SharedPrefsUtil.isTracking`) or `MANAGED` (`TrackingDatabase.getSession()?.isActive == true`) is active.
  - `MethodCallHelper` uses a dedicated `CoroutineScope(SupervisorJob() + Dispatchers.IO)` for DB/HTTP calls, replying to `MethodChannel.Result` on `Dispatchers.Main`. Legacy `startTracking` / `stopTracking` route directly through `LocationUpdatesService.startService(ctx, LEGACY)` / `LocationUpdatesService.stopService(ctx)` (removing dependency on `serviceConnection.service != null` and obsolete `LocationServiceConnection` / `LocalBroadcastManager` start-stop coupling).
- **`LocationUpdatesService.kt`:**
  - Remove `PowerManager.WakeLock` and the 24-hour `timeOut` constant.
  - Replace deprecated `ActivityManager.getRunningServices` with companion `AtomicBoolean` `isRunning` (set `true` only after `ServiceCompat.startForeground(...)` succeeds; set `false` in `onDestroy()`, `onTimeout()`, and explicit stop paths).
  - Pre-validate active mode and `ACCESS_FINE_LOCATION` (or `ACCESS_COARSE_LOCATION` for legacy) **before** calling `ContextCompat.startForegroundService()`. Always use `context.stopService(Intent(ctx, LocationUpdatesService::class.java))` to stop the service — never `startForegroundService()` for stop actions (prevents `ForegroundServiceDidNotStartInTimeException`).
  - Inside `onStartCommand(intent, flags, startId)`:
    - If `EXTRA_STARTED_FROM_NOTIFICATION` is true: dispatch to active mode's stop path (`ManagedTrackingController.stopCaptureOnly(ctx, "NOTIFICATION_CANCEL")` if `MANAGED`, else legacy stop), call `stopSelf()`, return `START_NOT_STICKY`.
    - Determine mode from `EXTRA_MODE` or persisted `ActiveTrackingMode` (for `START_STICKY` null-intent restarts).
    - Verify active tracking state (and for `MANAGED`, non-expired shift before hard cutoff) + location permission. If invalid on a `START_STICKY` null-intent restart, call `stopSelf()` and return `START_NOT_STICKY`. If launched via explicit foreground-start intent and state became invalid mid-flight, call `ServiceCompat.startForeground(...)` inside `try/catch` before immediately calling `stopSelf()`.
    - Promote immediately via `ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)` (guarded against `ForegroundServiceStartNotAllowedException` / `SecurityException`; on failure set `isRunning = false`, post `showTrackingRecoveryNotification`, call `stopSelf()`).
    - Only attach FLP `LocationCallback` in `LEGACY` mode. In `MANAGED` mode, `LocationUpdateReceiver` owns FLP delivery so the service attaches no `LocationCallback`.
    - Remove `stopForeground()` from `onBind()` / `onRebind()` and remove `startForeground()` from `onUnbind()`.
    - Override `onTimeout(startId: Int, fgsType: Int)` (API 35+) and `onTimeout(startId: Int)` (API 34): set `isRunning = false`, post tap-to-resume recovery notification, call `stopSelf()`.
    - In `onDestroy()`: call `FlutterBackgroundManager.forceCleanup()` **only** when active/previous mode was `LEGACY` (never initialize `FlutterBackgroundManager` in `MANAGED` mode).
    - In `onNewLocation()` (`LEGACY` mode): remove debug `println` calls; only call `NotificationUtil.showNotification(this, location)` when `isNotificationLocationUpdatesEnabled` is `true`.
- **`BackgroundLocationTrackerPlugin.kt`:**
  - In `onDetachedFromEngine()`: detach `channel`, clear references, and skip `FlutterBackgroundManager.cleanup()` while `LEGACY` tracking is active.
- **`NotificationUtil.kt` & `android/src/main/res/drawable/ic_stat_location_tracker.xml`:**
  - Bundle a 24dp monochrome white vector drawable `ic_stat_location_tracker.xml`.
  - Resolve small icon from `savedIconName` (stored in `SharedPrefsUtil`) if non-empty and `resId != 0`, else fallback to `R.drawable.ic_stat_location_tracker`.
  - Render title from `SharedPrefsUtil.getNotificationTitle(ctx)` (falling back to `context.getAppName()`).
  - Fix pre-existing bugs: guard `getLaunchIntentForPackage(context.packageName)` against `null`, use `0` (not `FLAG_IMMUTABLE`) in the `< API 23` branch, use `NotificationCompat.PRIORITY_LOW` pre-Oreo (matching `IMPORTANCE_LOW` channel), and remove debug `println`.
  - Add distinct recovery notification channel (`com_icapps_background_tracking_recovery_channel`, `IMPORTANCE_DEFAULT`) and distinct IDs (`AUTH_RECOVERY_NOTIFICATION_ID = 879848646`, `TRACKING_RECOVERY_NOTIFICATION_ID = 879848647`):
    - `showAuthRecoveryNotification(ctx, shiftDateYmd)` — deduplicated once per shift date via `SharedPrefsUtil`, opens app launcher activity on tap.
    - `showTrackingRecoveryNotification(ctx, reason)` — tap-to-resume recovery notification for FGS timeout or boot FGS block.
    - `cancelTrackingNotification(ctx)` and `cancelRecoveryNotifications(ctx)`.
- **`AndroidManifest.xml`:**
  - Remove legacy `package="com.icapps.background_location_tracker"` attribute (AGP 8+ requirement; `namespace` is set in `android/build.gradle`).
  - Remove duplicate `ACCESS_COARSE_LOCATION` and remove `<uses-permission android:name="android.permission.WAKE_LOCK" />`.
  - Declare `INTERNET`, `RECEIVE_BOOT_COMPLETED`, `POST_NOTIFICATIONS`, `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_LOCATION`, `ACCESS_FINE_LOCATION`, `ACCESS_COARSE_LOCATION`, `ACCESS_BACKGROUND_LOCATION`.
  - Omit `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`.
  - `<service android:name=".service.LocationUpdatesService" android:enabled="true" android:exported="false" android:foregroundServiceType="location" android:stopWithTask="false" />`.
  - `<receiver android:name=".managed.LocationUpdateReceiver" android:exported="false" />`.
  - `<receiver android:name=".managed.BootCompletedReceiver" android:enabled="true" android:exported="true">` with `<intent-filter>` containing strictly `android.intent.action.BOOT_COMPLETED` and `android.intent.action.MY_PACKAGE_REPLACED` (no `LOCKED_BOOT_COMPLETED`).
  - `<queries>` listing all 14 OEM power/autostart packages (`com.samsung.android.lool`, `com.samsung.android.sm`, `com.samsung.android.sm_cn`, `com.oplus.battery`, `com.oplus.safecenter`, `com.coloros.safecenter`, `com.coloros.oppoguardelf`, `com.oneplus.security`, `com.iqoo.secure`, `com.iqoo.powersaving`, `com.vivo.permissionmanager`, `com.vivo.abe`, `com.miui.securitycenter`, `com.miui.powerkeeper`).

#### 2. Managed Native Mode (`android/src/main/kotlin/com/icapps/background_location_tracker/managed/`)

- **`TrackingDatabase.kt` (process-wide singleton `SQLiteOpenHelper`, WAL enabled in `onConfigure`):**
  - Enforces transactional point insertion (`InsertResult`: `INSERTED`, `SKIPPED_DUPLICATE_INTERVAL`, `SKIPPED_CONFLICT`), `< 30_000L` dedupe checking `max(latestPendingOrStoredPointMs, session.lastCapturedMs)` with backward clock-skew protection (if `capturedAtMs <= lastMs` within tolerance or exact duplicate, reject; if clock jumped backward > 30s, allow insert only on unique `captured_at_ms`), FIFO cap of `2_000` pending rows (`quarantined = 0`), FIFO cap of `500` quarantined rows (`quarantined = 1`), and pruning of pending rows > 48h and quarantined rows > 7d.
  - `nextPendingBatch(limit = 50, excludeGroups: Set<Pair<String, String>> = emptySet())` selects the oldest non-excluded `(route_plan_id, attendance_id)` group with `quarantined = 0`, returning up to `limit` points ordered by `captured_at_ms ASC`.
  - `getLastPoint()` returns the latest non-quarantined point (`quarantined = 0`).
- **`AuthStore.kt`:**
  - Dedicated `MODE_PRIVATE` `SharedPreferences` (`background_location_tracker_auth`). Never stores `refresh_token`, never reads `FlutterSharedPreferences`, never logs tokens or headers.
  - Sanitizes `baseUrl` (`trim().trimEnd('/')`) and `endpointPath` (empty or leading `/`). Enforces `https://` by default, allowing `http://` only for `localhost` / `127.0.0.1` (for `MockWebServer` and local dev).
  - `syncCredentials(accessToken, baseUrl?, endpointPath?, empId?, headers?): Boolean` preserves existing values for nullable omitted parameters and returns `true` if `accessToken`, `empId`, `baseUrl`, `endpointPath`, or `headers` changed.
  - Custom headers merge cleanly without overwriting `Content-Type` or duplicating `Authorization` when `accessToken` is non-empty.
- **`ShiftTimeUtil.kt`:**
  - Uses `java.util.TimeZone` + `Calendar` (native API 21+, no desugaring). Falls back to `TimeZone.getDefault()` if `timezoneId` is unrecognized (validating against `TimeZone.getAvailableIDs()`).
  - Computes `currentDateYmd`, `isPastHardCutoff` (past `23:55:15` on `punchDateYmd` or `currentDateYmd > punchDateYmd`; malformed `punchDateYmd` fails closed as past cutoff), `millisUntilPreCutoff` (`23:40:00`, `null` if past), and `millisUntilHardCutoff` (`23:55:15`, `0L` if past).
- **`ManagedTrackingController.kt`:**
  - Central orchestrator for `startManagedTracking`, `stopManagedTracking`, `stopCaptureOnly`, `syncAuthCredentials`, `getTrackingStatus`, FLP `PendingIntent` registration/cancellation, and worker scheduling.
  - **FLP `PendingIntent`:** Explicit `Intent(ctx, LocationUpdateReceiver::class.java)` with request code `7101` and flags `PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE` (API 31+, `FLAG_UPDATE_CURRENT` below API 31). `LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, intervalMs)` with `minUpdateIntervalMillis = intervalMs / 2`, `maxUpdateDelayMillis = intervalMs`, `minUpdateDistanceMeters = 0f`, `setWaitForAccurateLocation(false)`.
  - **`startManagedTracking(config)`:**
    - Stops `LEGACY` mode if active.
    - If same `(empId, routePlanId, attendanceId, punchDateYmd)` is already active: idempotently updates `AuthStore` credentials, updates interval if changed, ensures FGS + FLP + workers are running, and returns `true`.
    - If a *different* shift is active: overwrites single-row `tracking_session` (`lastCapturedMs = 0`, `syncCircuitState = CLOSED`), retains prior shift's pending `tracking_points` for ordered drain, and starts FGS + FLP + workers.
    - If `punchDateYmd` is already past hard cutoff: marks inactive (`SHIFT_CUTOFF`), returns `false`.
  - **`stopCaptureOnly(ctx, reason)`:** Marks `tracking_session` inactive with `stop_reason = reason`, cancels FLP `PendingIntent`, stops `LocationUpdatesService` (`context.stopService`), cancels `CutoffWorker` and `TrackingWatchdogWorker`, cancels tracking & recovery notifications, and **keeps `LocationSyncWorker` active** to drain any remaining pending rows.
  - **`stopManagedTracking(reason, flushFirst, flushTimeoutMs)`:** If `flushFirst && reason != "LOGOUT" && reason != "CLEAR_SESSION"` (or flush before clear if `flushFirst` requested on logout): runs `flushNow(flushTimeoutMs)` first, then calls `stopCaptureOnly(ctx, reason)`. When `reason == "LOGOUT" || reason == "CLEAR_SESSION"`, also cancels `LocationSyncWorker`, calls `db.clearAll()`, and calls `authStore.clear()`.
  - **`syncAuthCredentials(...)`:** Calls `AuthStore.syncCredentials(...)`. Only if changed (`true`): resets `sync_circuit_state = "CLOSED"`, clears auth recovery notification, and enqueues immediate `LocationSyncWorker`. Returns the `Boolean` change indicator (`true` = updated & sync triggered, `false` = unchanged no-op).
  - Wraps `WorkManager.getInstance(ctx)` defensively (`runCatching`) in case a host app disables default `androidx.startup` initialization.
- **`LocationUpdateReceiver.kt` (`BroadcastReceiver`, `exported="false"`):**
  - Uses `goAsync()` with `AtomicBoolean` single-`finish()` guard and an 8-second coroutine timeout on `Dispatchers.IO`.
  - Validates active session and shift cutoff; stops capture (`SHIFT_CUTOFF`) without saving post-cutoff fixes.
  - Iterates `locationResult.locations.sortedBy { it.time }`: rejects mock (`LocationCompat.isMock`), non-finite, `(0.0, 0.0)`, out-of-bounds, missing/zero accuracy, and poor accuracy (`> 250f` m when `lastCapturedMs == 0L`, tightening immediately to `> 100f` m once the first fix is accepted within the batch).
  - Triggers adaptive `LocationSyncWorker` (`ExistingWorkPolicy.KEEP`, `0..30s` jitter on non-first fixes, `0s` delay when `lastSyncedMs == 0L`) when `syncCircuitState != "AUTH_REFRESH_NEEDED"` and (`pendingCount >= 3 || oldestPendingAge >= 10 min || lastSyncedMs == 0L`).
- **`LocationSyncEngine.kt` & `LocationSyncWorker.kt`:**
  - Process-wide Kotlin `Mutex` (`syncMutex`) shared by `LocationSyncWorker` and `flushNow(timeoutMs)`.
  - Injectable test seams (`okHttpClient`, `clockMs`, `onIntervalChanged`, `onStopCapture`, `onAuthFailureNotification`).
  - `LocationSyncWorker`: unique work `"blt_managed_location_sync"`, `ExistingWorkPolicy.KEEP`, `NetworkType.CONNECTED`, `BackoffPolicy.EXPONENTIAL` (`30s` initial).
  - Uses cancellable `OkHttp` `Call.enqueue` wrapped in `suspendCancellableCoroutine` (`invokeOnCancellation { call.cancel() }`) so `flushNow(timeoutMs)` strictly honors its deadline.
  - Drain loop tracks `attemptedFailedGroups: MutableSet<Pair<String, String>>` per pass (preventing tight retry thrashing) and runs `db.pruneExpired(nowMs)` at the **end** of the pass (so recovered points get one transmission attempt before 48h expiry).
  - Only `baseUrl` is required to send (empty `accessToken` omits `Authorization` header, enabling tokenless test endpoints like `webhook.site`).
  - **Response classification table:**

| HTTP / Response Condition | Action | Retry / Quarantine Policy |
| --- | --- | --- |
| `401` (token matches current `AuthStore`) | Keep rows, set `sync_circuit_state = "AUTH_REFRESH_NEEDED"`, post once-per-shift auth recovery notification, stop loop | Return `Result.success()` (circuit open; no retries until `syncAuthCredentials`) |
| `401` (newer token already in `AuthStore`) | Do not trip circuit; retry batch with newer token | Immediate retry inside pass (max 1 per pass) |
| `204` or genuinely empty `200` | Delete batch rows, update `last_synced_ms` | ACK |
| `2xx` `application/json` with `status == "SUCCESS"` (or valid JSON without `"status"`) | Delete batch rows, update `last_synced_ms`; apply optional `data.interval_in_minutes` (`2..60`, re-register FLP if changed); if `data.tracking_active == false`, call `stopCaptureOnly` | ACK |
| `2xx` `application/json` `FAILED` + `msg` contains `"no locations to save after filtering"` / `"duplicate locations received"` | Delete batch rows, keep tracking | ACK |
| `2xx` `application/json` `FAILED` + `msg` contains `"no active route plan"` / `"route plan id mismatch"` / `"already punched out"` / `"tracking is disabled"` | Delete batch rows; if batch matches active shift, call `stopCaptureOnly("SERVER_SHIFT_ENDED")` | Terminal for batch |
| `2xx` `application/json` `FAILED` + `msg` contains `"no location tracking configuration found"` | Add group to `attemptedFailedGroups` | Retryable (`maxRetries = 10` before quarantine), return `Result.retry()` |
| `2xx` `application/json` unrecognized `FAILED` | Add group to `attemptedFailedGroups` | Non-retryable (`maxRetries = 3` before quarantine), continue draining other shift groups, then `Result.retry()` |
| `2xx` non-empty non-JSON (e.g., captive portal `text/html`) | Keep rows, record `last_error = "UNEXPECTED_NON_JSON_2XX"` | Retryable (`maxRetries = 10`), break and return `Result.retry()` |
| `429` / `5xx` / `IOException` | Keep rows, record `last_error` | Retryable (`maxRetries = 10` before quarantine), break and return `Result.retry()` |
| Other `4xx` (`400`/`403`/`404`/`422`) | Add group to `attemptedFailedGroups`, record `last_error` | Non-retryable (`maxRetries = 3` before quarantine), continue draining other shift groups, then `Result.retry()` |

- **`CutoffWorker.kt` & `TrackingWatchdogWorker.kt`:**
  - `CutoffWorker`: unique work `"blt_cutoff_pre_flush"` (`23:40:00`, input `cutoff_action = "PRE_FLUSH"`) and `"blt_cutoff_hard_stop"` (`23:55:15`, input `cutoff_action = "HARD_STOP"`), enqueued with `ExistingWorkPolicy.REPLACE`.
  - `TrackingWatchdogWorker`: 15-min `PeriodicWorkRequest` (`"blt_tracking_watchdog"`, `ExistingPeriodicWorkPolicy.UPDATE`).
    - Cancels itself if session inactive; calls `stopCaptureOnly("SHIFT_CUTOFF")` and cancels itself if past cutoff.
    - Enqueues `LocationSyncWorker` (`KEEP`) if `pendingCount > 0` and circuit != `AUTH_REFRESH_NEEDED`.
    - **Decoupled health checks:**
      - If `!LocationUpdatesService.isRunning.get()`: posts `showTrackingRecoveryNotification` (never calls `startForegroundService()` from background WorkManager on API 31+).
      - Dynamic capture-staleness threshold: `staleThresholdMs = max(20 * 60_000L, session.intervalMs * 2)`. Only if `lastCapturedMs == 0L || (nowMs - lastCapturedMs) > staleThresholdMs`: re-registers FLP `PendingIntent` and fetches one `PRIORITY_BALANCED_POWER_ACCURACY` fix (10s timeout via `suspendCancellableCoroutine` + `CancellationTokenSource`), applying identical mock/accuracy filters and skipping insert if `< 10f` meters from `db.getLastPoint()`.
- **`BootCompletedReceiver.kt` (`exported="true"`):**
  - Strictly validates `intent?.action == Intent.ACTION_BOOT_COMPLETED || intent?.action == Intent.ACTION_MY_PACKAGE_REPLACED`.
  - Uses `goAsync()` + `Dispatchers.IO` with guarded `finish()`.
  - Inactive session -> no-op. Stale prior-day / post-cutoff session -> calls `stopCaptureOnly(ctx, "BOOT_STALE_SESSION")` (preserving `LocationSyncWorker` drain for unsynced points).
  - Active same-day session -> re-registers FLP `PendingIntent`, reschedules `CutoffWorker` and `TrackingWatchdogWorker`, and invokes injectable FGS starter (default: `ContextCompat.startForegroundService()` when both `ACCESS_FINE_LOCATION` and API 29+ `ACCESS_BACKGROUND_LOCATION` are granted) wrapped in `try/catch`; on `ForegroundServiceStartNotAllowedException` / `SecurityException` / missing background permission, posts `showTrackingRecoveryNotification(ctx, "BOOT_RECOVERY")`.

#### 3. Cross-platform One-Shot `getCurrentLocation(timeoutMs, maxAgeMs)`

- **Android (`OneShotLocationProvider.kt`):**
  - Checks fine or coarse location permission; rejects with `PlatformException(code = "LOCATION_PERMISSION_DENIED")` if neither is granted.
  - Guards reply with `AtomicBoolean` and uses `suspendCancellableCoroutine` + `CancellationTokenSource`.
  - Checks `fusedLocationClient.lastLocation`: returns immediately if non-null, not mock, age via `elapsedRealtimeNanos` (falling back to wall clock if unavailable) `<= maxAgeMs`, and `accuracy <= 50f`.
  - Otherwise runs `getCurrentLocation(PRIORITY_HIGH_ACCURACY)` for `70%` of `timeoutMs`, then falls back to `PRIORITY_BALANCED_POWER_ACCURACY` for remaining `30%` (rejects mock/invalid fixes; allows coarse accuracy on fallback). Returns `null` on timeout.
- **iOS (`ios/Classes/ForegroundChannel.swift` & `SwiftBackgroundLocationTrackerPlugin.swift`):**
  - `OneShotLocationRequest` uses its own dedicated `CLLocationManager` instance on the main thread (never interfering with the shared background `LocationManager.shared()` delegate). Coalesces/guards single reply with a `completed` flag + `DispatchWorkItem` timeout.
  - Fast-fails with `FlutterError(code: "LOCATION_PERMISSION_DENIED", ...)` when authorization status is `.denied` or `.restricted`.
  - Returns cached `location` if fresh (`<= maxAgeMs`), `horizontalAccuracy >= 0 && <= 50`, else calls `requestLocation()` (`#available(iOS 9.0, *)`). Sets `isMock` using `#available(iOS 15.0, *)` `location.sourceInformation?.isSimulatedBySoftware ?? false`. Returns `nil` on timeout.
  - Note: Android-only managed methods are gated in Dart (`Platform.isAndroid`) AND also return matching default maps in Swift `ForegroundChannel.swift` so neither Dart callers nor direct native invocations receive `MissingPluginException`.

#### 4. OEM Power Helper (`android/src/main/kotlin/com/icapps/background_location_tracker/utils/OemPowerHelper.kt`)

- Deletes legacy `AutoStartHelper.kt` and `AutoStartHelperV2.kt`; `checkAutoStart` delegates to `OemPowerHelper.openBatterySettings(ctx)`.
- Matches normalized `Build.MANUFACTURER` / `Build.BRAND` (lowercase) against ordered `ComponentName` candidates (each verified via `packageManager.resolveActivity(intent, MATCH_DEFAULT_ONLY)` before `startActivity` with `FLAG_ACTIVITY_NEW_TASK`):
  - **Samsung (`samsung`):** `com.samsung.android.lool/com.samsung.android.sm.battery.ui.BatteryActivity`, `com.samsung.android.lool/com.samsung.android.sm.ui.battery.BatteryActivity`, `com.samsung.android.sm/com.samsung.android.sm.battery.ui.BatteryActivity`, `com.samsung.android.sm_cn/com.samsung.android.sm.ui.ram.AutoRunActivity`.
  - **OnePlus (`oneplus`) — `com.oplus.*` FIRST:** `com.oplus.battery/com.oplus.powermanager.fuelgaue.PowerUsageModelActivity`, `com.oplus.safecenter/com.oplus.safecenter.permission.startup.StartupAppListActivity`, `com.oneplus.security/com.oneplus.security.chainlaunch.view.ChainLaunchAppListActivity`.
  - **Oppo / Realme (`oppo`, `realme`):** `com.oplus.battery/com.oplus.powermanager.fuelgaue.PowerUsageModelActivity`, `com.oplus.safecenter/com.oplus.safecenter.permission.startup.StartupAppListActivity`, `com.coloros.safecenter/com.coloros.safecenter.permission.startup.StartupAppListActivity`, `com.coloros.safecenter/com.coloros.safecenter.startupapp.StartupAppListActivity`, `com.coloros.oppoguardelf/com.coloros.powermanager.fuelgaue.PowerUsageModelActivity`.
  - **Vivo / iQOO (`vivo`, `iqoo`):** `com.iqoo.secure/com.iqoo.secure.ui.phoneoptimize.AddWhiteListActivity`, `com.iqoo.secure/com.iqoo.secure.ui.phoneoptimize.BgStartUpManager`, `com.iqoo.powersaving/com.iqoo.powersaving.PowerSavingManagerActivity`, `com.vivo.permissionmanager/com.vivo.permissionmanager.activity.BgStartUpManagerActivity`, `com.vivo.abe/com.vivo.applicationbehaviorengine.ui.ExcessivePowerManagerActivity`.
  - **Xiaomi / Redmi / Poco (`xiaomi`, `redmi`, `poco`):** `com.miui.securitycenter/com.miui.permcenter.autostart.AutoStartManagementActivity`, `com.miui.powerkeeper/com.miui.powerkeeper.ui.HiddenAppsConfigActivity`.
  - **Fallback chain (all OEMs + Nothing/Pixel/others):** `Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS` -> `Settings.ACTION_APPLICATION_DETAILS_SETTINGS` (`package:<pkg>`).
- **Per-app-version acknowledgment flag:** Persisted in `SharedPrefsUtil` as `oem_setup_acknowledged_<versionCode>`.
- **`oemNeedsManualSetup` formula:** `isAggressiveOem(manufacturer, brand) && !ignoringBatteryOpt && !isAcknowledged(ctx)` where `isAggressiveOem` is `true` for Samsung, Oppo, Realme, OnePlus, Vivo, iQOO, Xiaomi, Redmi, Poco, and `false` for Google Pixel, Nothing, and unknown stock OEMs.

## Alternatives considered

1. **Raw `SQLiteOpenHelper` (WAL) vs Room + Hilt:** Although `work-runtime-ktx` transitively bundles `room-runtime`, writing plugin storage directly with `SQLiteOpenHelper` avoids `kapt`/KSP annotation processing, generated schema migration boilerplate, and DI conflicts inside a Flutter plugin library.
2. **`MODE_PRIVATE` `SharedPreferences` vs `EncryptedSharedPreferences` (`security-crypto`):** `androidx.security:security-crypto` is deprecated by Google and can throw `AEADBadTagException` when Android Keystore state fails across OEM background/boot restarts. `AuthStore` stores only short-lived `access_token` (never `refresh_token`) in app-private `MODE_PRIVATE` storage.
3. **`java.util.TimeZone` + `Calendar` vs `java.time` desugaring:** Avoids requiring host Flutter apps to enable `isCoreLibraryDesugaringEnabled` for `minSdkVersion 21`.
4. **FGS + FLP `PendingIntent` hybrid vs pure `PendingIntent` without FGS:** Pure `PendingIntent` without an FGS is throttled by Android 8+ background location limits (only a few updates per hour) and killed aggressively by OEM ROMs. Running `LocationUpdatesService` as a lightweight FGS preserves foreground location-priority status while `PendingIntent` survives brief process restarts.
5. **`OkHttp 4.12.0` vs `HttpURLConnection`:** Chosen for clean cancellable async calls (`Call.enqueue`), clean connection pooling/timeouts, and direct `MockWebServer` test parity required by the test plan.
6. **Opt-in Managed Mode vs replacing Legacy Callback Mode:** Preserves existing `BackgroundLocationTrackerManager.initialize` / `startTracking` consumers without breaking upgrades.

## Risks & mitigations

| Risk | Impact | Mitigation |
| --- | --- | --- |
| OEM Force-Stop or Recents swipe kills process & cancels FLP | Capture pauses until app reopens | `OemPowerHelper` guides users to disable OEM restrictions; `TrackingWatchdogWorker` + `BootCompletedReceiver` reconcile recovery and post tap-to-resume notification. |
| Android Auto Backup backs up plaintext `access_token` or GPS SQLite DB | Token/PII leakage across devices | Plugin omits `<application>` backup attrs to prevent Gradle manifest-merger conflicts; host apps should exclude `background_location_tracker_auth.xml` and `background_location_tracker_managed.db` via their own `dataExtractionRules`/`fullBackupContent` (or `android:allowBackup="false"`). `AuthStore` enforces `https://` by default and never logs secrets. |
| Host app disables default `WorkManager` `androidx.startup` initializer | `WorkManager.getInstance(ctx)` throws `IllegalStateException` | Wrap `WorkManager.getInstance(ctx)` defensively (`runCatching`) and document `Configuration.Provider` compatibility. |
| Android 14–16 FGS timeout (`onTimeout`) or boot FGS start restriction | FGS cannot run from background | Handle `onTimeout` cleanly (`stopSelf()` + recovery notification); `BootCompletedReceiver` catches `ForegroundServiceStartNotAllowedException`, keeps FLP `PendingIntent` active, and posts tap-to-resume notification. |
| Backend prose change or overnight shift past `23:55:15` | Misclassified server response or early cutoff | Isolate response parsing in `LocationSyncEngine` with explicit unit tests; document daytime-shift scope clearly in `ManagedTrackingConfig`. |
| Short-lived `access_token` expires during unattended shift | Sync pauses in `AUTH_REFRESH_NEEDED` until user opens app | Points remain safely buffered in SQLite (up to 2,000 rows / 48h) and a deduplicated recovery notification prompts the user to open the app; calling `syncAuthCredentials` with a new token resumes draining immediately. |

## Interfaces & data

### SQLite schema (`background_location_tracker_managed.db`, WAL)

| Table | Columns & Constraints |
| --- | --- |
| `tracking_session` | `id INTEGER PRIMARY KEY CHECK (id = 1)`, `is_active INTEGER NOT NULL`, `emp_id TEXT NOT NULL`, `route_plan_id TEXT NOT NULL`, `attendance_id TEXT NOT NULL`, `punch_date_ymd TEXT NOT NULL`, `timezone_id TEXT NOT NULL`, `interval_ms INTEGER NOT NULL`, `last_captured_ms INTEGER NOT NULL DEFAULT 0`, `last_synced_ms INTEGER NOT NULL DEFAULT 0`, `sync_circuit_state TEXT NOT NULL DEFAULT 'CLOSED'` (`CLOSED` \| `AUTH_REFRESH_NEEDED`), `last_error TEXT`, `stop_reason TEXT`, `updated_at_ms INTEGER NOT NULL` |
| `tracking_points` | `id INTEGER PRIMARY KEY AUTOINCREMENT`, `route_plan_id TEXT NOT NULL`, `attendance_id TEXT NOT NULL`, `latitude REAL NOT NULL`, `longitude REAL NOT NULL`, `captured_at_ms INTEGER NOT NULL UNIQUE`, `quarantined INTEGER NOT NULL DEFAULT 0`, `retry_count INTEGER NOT NULL DEFAULT 0`, `created_at_ms INTEGER NOT NULL`; index `idx_tracking_points_pending ON tracking_points(quarantined, route_plan_id, attendance_id, captured_at_ms)` |

### Dart public API & MethodChannel wire contract

All existing methods on `BackgroundLocationTrackerManager` remain unchanged. New typed models (`const` constructors, `toMap()`, `fromMap()`, `==`/`hashCode`) live under `lib/src/model/managed/`:

| Model | Fields (`snake_case` wire keys) |
| --- | --- |
| `ManagedTrackingConfig` | `baseUrl` (`base_url`), `endpointPath` (`endpoint_path`), `accessToken` (`access_token`), `empId` (`emp_id`), `routePlanId` (`route_plan_id`), `attendanceId` (`attendance_id`), `punchDateYmd` (`punch_date_ymd`), `timezoneId` (`timezone_id`, default `'Asia/Kolkata'`), `intervalMinutes` (`interval_minutes`, default `5`, clamped `2..60`), `headers` (`headers`, default `{}`), `channelName` (`channel_name`, default `'Background Tracking'`), `notificationTitle` (`notification_title`, default `'Location Tracking Active'`), `notificationBody` (`notification_body`, default `'Tracking your route in the background.'`), `notificationIcon` (`notification_icon`, nullable) |
| `TrackingStatus` | `isActive` (`is_active`), `fgsRunning` (`fgs_running`), `pendingCount` (`pending_count`), `quarantinedCount` (`quarantined_count`), `lastCapturedMs` (`last_captured_ms`), `lastSyncedMs` (`last_synced_ms`), `syncCircuitState` (`sync_circuit_state`), `lastError` (`last_error`), `hasFineLocation` (`has_fine_location`), `hasBackgroundLocation` (`has_background_location`), `hasNotifications` (`has_notifications`), `ignoringBatteryOpt` (`ignoring_battery_opt`), `oemManufacturer` (`oem_manufacturer`), `oemNeedsManualSetup` (`oem_needs_manual_setup`) |
| `FreshLocation` | `latitude` (`latitude`), `longitude` (`longitude`), `accuracy` (`accuracy`), `altitude` (`altitude`, default `0.0`), `speed` (`speed`, default `-1.0`), `heading` (`heading`, default `-1.0`), `timestampMs` (`timestamp_ms`), `isMock` (`is_mock`, default `false`) |
| `FlushResult` | `success` (`success`), `syncedCount` (`synced_count`), `pendingRemaining` (`pending_remaining`), `syncCircuitState` (`sync_circuit_state`), `error` (`error`) |
| `OemSettingsResult` | `opened` (`opened`), `manufacturer` (`manufacturer`), `componentOpened` (`component_opened`), `usedFallback` (`used_fallback`), `acknowledged` (`acknowledged`) |

| MethodChannel Name | Request Args | Android Return | iOS / Non-Android Return | Error Codes |
| --- | --- | --- | --- | --- |
| `startManagedTracking` | `ManagedTrackingConfig.toMap()` | `bool` | `false` | `INVALID_ARGUMENTS`, `LOCATION_PERMISSION_DENIED` |
| `stopManagedTracking` | `{reason, flush_first, flush_timeout_ms}` | `FlushResult` map | `{success: true, synced_count: 0, pending_remaining: 0, sync_circuit_state: 'CLOSED', error: null}` | `INVALID_ARGUMENTS` |
| `flushPendingLocations` | `{timeout_ms}` | `FlushResult` map | `{success: true, synced_count: 0, pending_remaining: 0, sync_circuit_state: 'CLOSED', error: null}` | — |
| `syncAuthCredentials` | `{access_token, base_url?, endpoint_path?, emp_id?, headers?}` | `bool` (changed?) | `false` | `INVALID_ARGUMENTS` |
| `getTrackingStatus` | `null` | `TrackingStatus` map | Default inactive `TrackingStatus` map (`oem_manufacturer: 'apple'`, `oem_needs_manual_setup: false`, `sync_circuit_state: 'CLOSED'`) | — |
| `getCurrentLocation` | `{timeout_ms, max_age_ms}` | `FreshLocation` map or `null` on timeout | `FreshLocation` map or `null` on timeout | `LOCATION_PERMISSION_DENIED` |
| `openOemBatterySettings` | `{mark_acknowledged}` | `OemSettingsResult` map | `{opened: false, manufacturer: 'apple', component_opened: null, used_fallback: false, acknowledged: false}` | — |

### Sync HTTP wire contract

- **Method & URL:** `POST ${baseUrl.trimEnd('/')}${endpointPath}` (if `endpointPath` is empty, POST directly to `baseUrl`).
- **Headers:** `Authorization: Bearer <accessToken>` (omitted if `accessToken` is blank), `Content-Type: application/json`, plus custom headers (excluding conflicting `Content-Type` / duplicate `Authorization`).
- **Request JSON body:**
  ```json
  {
    "route_plan_id": "123",
    "attendance_id": "456",
    "locations": [
      {
        "latitude": 28.6139,
        "longitude": 77.2090,
        "captured_at_ms": 1764436200000
      }
    ]
  }
  ```

## Implementation plan

- [x] 1. **Gradle, Build Alignment & Manifest Foundation** — files: `Modify` `android/build.gradle` (add `work-runtime-ktx:2.10.0`, `okhttp:4.12.0`, `kotlinx-coroutines-android:1.9.0`, `junit:4.13.2`, `robolectric:4.13`, `mockwebserver:4.12.0`, `work-testing:2.10.0`, `androidx.test:core:1.6.1`, `kotlinx-coroutines-test:1.9.0`, `testOptions { unitTests { includeAndroidResources = true } }`, `test.java.srcDirs += 'src/test/kotlin'`), `Modify` `android/gradle/wrapper/gradle-wrapper.properties` (`gradle-8.13-all.zip`), `Modify` `example/pubspec.yaml` (`sdk: ">=3.0.0 <4.0.0"`), `Modify` `example/android/build.gradle` (align `ext.kotlin_version = '2.1.0'`, remove deprecated `jcenter()`), `Modify` `android/src/main/AndroidManifest.xml` (remove `package` attr, remove duplicate `ACCESS_COARSE_LOCATION` & `WAKE_LOCK`, add `INTERNET`, `RECEIVE_BOOT_COMPLETED`, `POST_NOTIFICATIONS`, set `exported="false"` & `stopWithTask="false"` on service, remove `ACCESS_BACKGROUND_LOCATION` permission attr on service, declare receivers & 14 OEM `<queries>`), `Create` `android/src/main/res/drawable/ic_stat_location_tracker.xml`, `Create` `android/src/test/resources/robolectric.properties` (`sdk=34`) — tests: `cd example && flutter pub get && cd android && ./gradlew :background_location_tracker:testDebugUnitTest` — done when: plugin source `AndroidManifest.xml` matches all manifest rules and `:background_location_tracker:testDebugUnitTest` passes with zero failures.
- [x] 2. **Core P0/P1 Legacy Fixes (Immediate FGS, No WakeLock, Unbound Start/Stop, Notification, Detach)** — files: `Modify` `android/src/main/kotlin/com/icapps/background_location_tracker/service/LocationUpdatesService.kt` (legacy-only FGS promotion in `onStartCommand`, remove `WakeLock`, `AtomicBoolean isRunning`, `onTimeout`, static `startService`/`stopService`, no `stopForeground` in `onBind`/`onRebind`), `Modify` `android/src/main/kotlin/com/icapps/background_location_tracker/MethodCallHelper.kt` (unbound start/stop via static `LocationUpdatesService` helpers + IO coroutine scope), `Modify` `android/src/main/kotlin/com/icapps/background_location_tracker/BackgroundLocationTrackerPlugin.kt` (preserve background manager when tracking active on detach), `Modify` `android/src/main/kotlin/com/icapps/background_location_tracker/utils/NotificationUtil.kt` (monochrome vector default icon, title support, null-safe launch intent, API < 23 PendingIntent fix, `PRIORITY_LOW`, recovery channel/helpers), `Modify` `android/src/main/kotlin/com/icapps/background_location_tracker/utils/SharedPrefsUtil.kt` (`ActiveTrackingMode`, `KEY_NOTIFICATION_TITLE`, auth recovery dedupe key, OEM ack key), `Create` `android/src/test/kotlin/com/icapps/background_location_tracker/utils/NotificationUtilTest.kt` — tests: `cd example/android && ./gradlew :background_location_tracker:testDebugUnitTest` — done when: zero `WakeLock`, zero `getRunningServices`, `NotificationUtilTest` passes (vector icon fallback, null launch intent safety, auth recovery deduplication).
- [x] 3. **Managed Storage, AuthStore & ShiftTimeUtil** — files: `Create` `android/src/main/kotlin/com/icapps/background_location_tracker/managed/TrackingDatabase.kt`, `Create` `android/src/main/kotlin/com/icapps/background_location_tracker/managed/AuthStore.kt`, `Create` `android/src/main/kotlin/com/icapps/background_location_tracker/managed/ShiftTimeUtil.kt`, `Create` `android/src/test/kotlin/com/icapps/background_location_tracker/managed/TrackingDatabaseTest.kt`, `Create` `android/src/test/kotlin/com/icapps/background_location_tracker/managed/AuthStoreTest.kt` — tests: `cd example/android && ./gradlew :background_location_tracker:testDebugUnitTest` — done when: WAL CRUD, `CONFLICT_IGNORE`, `<30s` dedupe (including empty-table & clock-skew), 2,000-pending / 500-quarantine FIFO caps, shift grouping with `excludeGroups`, immediate ACK delete, 48h/7d pruning, and `AuthStore` URL sanitization/change-detection tests all pass.
- [x] 4. **Native Sync Engine & Worker** — files: `Create` `android/src/main/kotlin/com/icapps/background_location_tracker/managed/LocationSyncEngine.kt`, `Create` `android/src/main/kotlin/com/icapps/background_location_tracker/managed/LocationSyncWorker.kt`, `Create` `android/src/test/kotlin/com/icapps/background_location_tracker/managed/LocationSyncEngineTest.kt` — tests: `cd example/android && ./gradlew :background_location_tracker:testDebugUnitTest` (real `MockWebServer` via `runBlocking`) — done when: `SUCCESS` delete + interval clamp `2..60`, `tracking_active: false` stop, empty `200`/`204` ACK, captive-portal HTML retry, legacy message handling, `401` circuit breaker + race check against newer token, `429`/`500` retry (max 10), `422`/unknown `FAILED` quarantine (max 3) with `excludeGroups`, and cancellable `flushTimeoutMs` all pass.
- [x] 5. **FLP PendingIntent Capture, Cutoff, Watchdog, Boot Receiver, Controller & Service/Channel Wiring** — files: `Create` `android/src/main/kotlin/com/icapps/background_location_tracker/managed/LocationUpdateReceiver.kt`, `Create` `android/src/main/kotlin/com/icapps/background_location_tracker/managed/CutoffWorker.kt`, `Create` `android/src/main/kotlin/com/icapps/background_location_tracker/managed/TrackingWatchdogWorker.kt`, `Create` `android/src/main/kotlin/com/icapps/background_location_tracker/managed/BootCompletedReceiver.kt`, `Create` `android/src/main/kotlin/com/icapps/background_location_tracker/managed/ManagedTrackingController.kt`, `Modify` `android/src/main/kotlin/com/icapps/background_location_tracker/service/LocationUpdatesService.kt` (wire `MANAGED` mode verification & `EXTRA_STARTED_FROM_NOTIFICATION` delegation; gate `FlutterBackgroundManager.forceCleanup()` to `LEGACY` only), `Modify` `android/src/main/kotlin/com/icapps/background_location_tracker/MethodCallHelper.kt` (wire `startManagedTracking`, `stopManagedTracking`, `flushPendingLocations`, `syncAuthCredentials`, `getTrackingStatus`), `Create` `android/src/test/kotlin/com/icapps/background_location_tracker/managed/LocationUpdateReceiverTest.kt`, `Create` `android/src/test/kotlin/com/icapps/background_location_tracker/managed/CutoffAndWatchdogTest.kt`, `Create` `android/src/test/kotlin/com/icapps/background_location_tracker/managed/BootCompletedReceiverTest.kt` — tests: `cd example/android && ./gradlew :background_location_tracker:testDebugUnitTest` — done when: accuracy/mock/post-cutoff filtering, intra-batch `250f -> 100f` tightening, adaptive `KEEP` enqueue, `23:40`/`23:55:15` IST scheduling, dynamic staleness + `<10m` stationary watchdog dedupe, and spoofed-action/prior-day/API-35 boot tests all pass.
- [x] 6. **OEM Power Helper & Cross-Platform One-Shot GPS** — files: `Create` `android/src/main/kotlin/com/icapps/background_location_tracker/utils/OemPowerHelper.kt`, `Delete` `android/src/main/kotlin/com/icapps/background_location_tracker/utils/AutoStartHelper.kt`, `Delete` `android/src/main/kotlin/com/icapps/background_location_tracker/utils/AutoStartHelperV2.kt`, `Create` `android/src/main/kotlin/com/icapps/background_location_tracker/managed/OneShotLocationProvider.kt`, `Modify` `android/src/main/kotlin/com/icapps/background_location_tracker/MethodCallHelper.kt` (wire `openOemBatterySettings`, `getCurrentLocation`, delegate `checkAutoStart` to `OemPowerHelper`), `Modify` `ios/Classes/ForegroundChannel.swift` (add `OneShotLocationRequest` + safe defaults for managed methods), `Modify` `ios/Classes/SwiftBackgroundLocationTrackerPlugin.swift` (avoid clobbering delegate on non-tracking calls), `Create` `android/src/test/kotlin/com/icapps/background_location_tracker/utils/OemPowerHelperTest.kt` — tests: `cd example/android && ./gradlew :background_location_tracker:testDebugUnitTest` — done when: all 7 OEMs (including `iQOO` and OnePlus `com.oplus.*`-first), fallback chain, acknowledgment flag, Android 70/30 fallback, and iOS handlers are implemented and tested.
- [x] 7. **Typed Dart API, Unit Tests & Version Bump** — files: `Create` `lib/src/model/managed/managed_tracking_config.dart`, `Create` `lib/src/model/managed/tracking_status.dart`, `Create` `lib/src/model/managed/fresh_location.dart`, `Create` `lib/src/model/managed/flush_result.dart`, `Create` `lib/src/model/managed/oem_settings_result.dart`, `Modify` `lib/background_location_tracker.dart`, `Modify` `lib/src/background_location_tracker_manager.dart`, `Modify` `lib/src/channel/foreground_channel.dart` (wire all 7 methods + `Platform.isAndroid` defaults for non-Android), `Modify` `pubspec.yaml` (`1.6.1 -> 1.7.0`), `Create` `test/src/managed_api_test.dart` — tests: `flutter analyze` and `flutter test` — done when: zero analyzer warnings, Dart model serialization & MethodChannel contract tests pass, and version is `1.7.0`.
- [x] 8. **Example App Integration, Merged Manifest Check & Physical Device Smoke Test** — files: `Modify` `example/lib/main.dart` (clean pre-existing analyzer warnings, add controls for one-shot GPS, OEM battery settings, tracking status, managed tracking start/flush/stop using test webhook URL `https://webhook.site/2977e9b1-8ee2-4875-b5d9-ff5ad3131c14`) — tests: `flutter analyze`, `flutter test`, `cd example/android && ./gradlew :background_location_tracker:testDebugUnitTest`, `cd example && flutter build apk --debug`, merged `AndroidManifest.xml` inspection, and live install/run on connected `SM_J720F` — done when: all unit tests pass, merged manifest assertions pass, and device `logcat` shows zero uncaught exceptions, ANRs, or `ForegroundServiceStartNotAllowedException` during FGS notification, one-shot GPS, and start/stop/flush flows.

## Testing strategy

- **Android JVM unit tests (`cd example/android && ./gradlew :background_location_tracker:testDebugUnitTest`):**
  - `NotificationUtilTest`: monochrome vector icon fallback, null launch intent safety, auth recovery deduplication per shift date.
  - `TrackingDatabaseTest`: WAL CRUD, `CONFLICT_IGNORE`, `<30s` dedupe (empty table + clock skew), 2,000 pending & 500 quarantined FIFO caps, shift grouping with `excludeGroups`, immediate ACK delete, 48h/7d pruning.
  - `AuthStoreTest`: URL trailing-slash sanitization, HTTPS enforcement + localhost allowance, identical vs changed credential detection, partial update preservation, clear.
  - `LocationSyncEngineTest` (real `MockWebServer` with `runBlocking`): `SUCCESS` delete + interval clamp `2..60`, `tracking_active: false` stop, empty `200`/`204` ACK, captive-portal HTML retry, legacy filtered/duplicate/shift-ended/config-missing handling, `401` circuit breaker without deleting rows + newer-token race recovery, `429`/`500` retry, `422`/unknown `FAILED` quarantine + draining next shift group.
  - `LocationUpdateReceiverTest`: mock/zero-accuracy/`>100m`/first-fix `250m` -> `100m`/non-finite rejection, post-cutoff stop without saving, adaptive `KEEP` enqueue.
  - `CutoffAndWatchdogTest` (`WorkManagerTestInitHelper` + `TestListenableWorkerBuilder`): `23:40` & `23:55:15` IST scheduling, dynamic staleness scaling (`intervalMinutes = 30`), `<10m` stationary dedupe, dead-FGS recovery notification without background `startForegroundService()`.
  - `BootCompletedReceiverTest`: spoofed action ignored, prior-day session stopped while preserving sync drain, API 35 FGS exception simulated via injectable seam caught cleanly with recovery notification.
  - `OemPowerHelperTest`: `iQOO`, OnePlus `com.oplus.*`-first, all 7 OEMs, fallback chain, `oemNeedsManualSetup` formula & versioned acknowledgment flag.
- **Dart tests & static analysis:** `flutter analyze` and `flutter test` in repo root (including `test/src/managed_api_test.dart`).
- **Merged manifest & APK check:** `cd example && flutter build apk --debug` and inspect merged debug `AndroidManifest.xml` for `exported="false"` on `<service>`, `foregroundServiceType="location"`, `stopWithTask="false"`, zero `ACCESS_BACKGROUND_LOCATION` permission attr on `<service>`, `BootCompletedReceiver` without `LOCKED_BOOT_COMPLETED`, all 14 OEM `<queries>`, and zero `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`.
- **Physical device smoke test (`SM_J720F`, Samsung Galaxy J7 Duo):** Install debug APK, verify permissions, one-shot `getCurrentLocation`, OEM battery settings launcher, immediate foreground service notification with monochrome vector icon, managed tracking capture/flush to test webhook, and `logcat` verification (zero crashes/ANRs/`ForegroundServiceStartNotAllowedException`).

## Rollout / rollback

- **Rollout:** All changes land on `upgrade-master-dec-2026`. Host app (`flutter_savera_staff`) wires its Git dependency to `upgrade-master-dec-2026` for OEM matrix validation. Once validated, delete `upgrade-master-jan-2026` locally and on `origin`.
- **Rollback:** `master` stays synced with upstream `v1.6.1`, and `upgrade-master-jan-2026` stays intact until post-testing deletion; host apps can revert their Git dependency ref to `upgrade-master-jan-2026` and rebuild without schema or API migration.

## Open questions

None.

## Implementation notes

- All EGM Goldfish review Stages 5–9 completed on 2026-11-29; all Blockers and high-impact Majors resolved prior to Step 1 execution.
- Updated `example/android/app/build.gradle` `ndkVersion` to `28.2.13676358` per user request (removed `27.3.13750724` from local SDK).
- Verification results on `upgrade-master-dec-2026`:
  - `flutter analyze`: 0 issues.
  - `flutter test`: 10/10 passed.
  - `cd example/android && ./gradlew :background_location_tracker:testDebugUnitTest --rerun-tasks`: 30/30 passed across 8 JVM test suites (`AuthStoreTest`, `BootCompletedReceiverTest`, `CutoffAndWatchdogTest`, `LocationSyncEngineTest`, `LocationUpdateReceiverTest`, `TrackingDatabaseTest`, `NotificationUtilTest`, `OemPowerHelperTest`).
  - `cd example && flutter build apk --debug`: succeeded; merged `AndroidManifest.xml` verified (`exported="false"`, `foregroundServiceType="location"`, `stopWithTask="false"`, no `ACCESS_BACKGROUND_LOCATION` permission attr on `<service>`, `BootCompletedReceiver` without `LOCKED_BOOT_COMPLETED`, all 14 OEM `<queries>`, zero `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`).
  - Physical device smoke test on `SM_J720F` (Samsung Galaxy J7 Duo, Android 10 / API 29): verified one-shot `getCurrentLocation` (`28.624667, 77.034384, acc=16.2m, mock=false`), immediate FGS (`isForeground=true`, `foregroundId=879848645`, `PRIORITY_LOW`), native FLP `PendingIntent` capture (`pending=1`), live HTTP POST to `webhook.site` (with captive-portal non-JSON HTML safeguard working as expected), and clean FGS teardown (`No running services`, zero crashes/exceptions in `logcat`).
