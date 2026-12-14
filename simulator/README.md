# Local shift-booking simulator

`:simulator` is an independent native Android app (`com.autoregistershift.simulator`) with fixed, fictional test data. It requests no network, location, storage or account permissions. The names Hải Châu, Sơn Trà and Thanh Khê are fixture labels; they are not a downloaded live zone catalog. A successful booking modifies only this app's local SQLite database.

For local emulator development, build and install the debug variant from the repository root with JDK 17 and Android SDK 35. Use the matching debug automation app so their signing certificates match:

```powershell
.\gradlew.bat :simulator:assembleDebug :simulator:installDebug
adb shell am start -n com.autoregistershift.simulator/.SimulatorActivity --ez reset true
```

In the automation app, enable Local Test / Dry-Run mode, synchronize zones, choose the desired fixture zones and shifts, then press Start. The automation target must be `com.autoregistershift.simulator` while testing. The simulator also works manually, so the screen contract can be checked without Accessibility permission.

## Signed device release

The simulator release is version `1.0.1` (`versionCode=2`) and is explicitly non-debuggable. It uses the existing AutoDkCa private signing configuration, so the release simulator and AutoDkCa can share the signature-protected metrics permission. It has a dedicated launcher icon, disables Android backup, and excludes all app data from cloud backup and device transfer.

Provide the existing ignored `keystore/autodkca.properties` file with `storeFile`, `storePassword`, `keyAlias`, and `keyPassword`, or the corresponding environment variables `AUTODKCA_STORE_FILE`, `AUTODKCA_STORE_PASSWORD`, `AUTODKCA_KEY_ALIAS`, and `AUTODKCA_KEY_PASSWORD`. Environment values take precedence. Reuse the existing key; do not create a replacement key for an already distributed app or commit signing credentials.

```powershell
.\gradlew.bat :simulator:assembleRelease
adb install -r .\simulator\build\outputs\apk\release\simulator-release.apk
```

Release packaging fails when the signing configuration or keystore is unavailable. It does not produce an unsigned release or silently use a debug certificate. Invalid passwords or aliases also fail the Android signing task.

Debug and release use the same simulator package name but different certificates. Android cannot update an installed debug simulator with the release APK, or vice versa. Use a separate emulator/device for debug tests, or deliberately uninstall only the simulator before switching certificate; that clears its local fixture data. Keep the release simulator paired with AutoDkCa, and the debug simulator paired with the debug automation app for metrics access.

Signing identifies the APK's signing key and allows certificate checks. It does not independently verify a developer's identity with a device vendor, guarantee installation on realme, or remove the vendor's “Unverified app” warning. If device policy blocks installation, use the device's normal supported review and distribution process; this project does not bypass that protection.

## Screen and Accessibility contract

All controls are ordinary Android Views with stable IDs in `src/main/res/values/ids.xml`. The namespace prefix is `com.autoregistershift.simulator:id/`.

| Screen | Visible markers and actions | Stable IDs |
| --- | --- | --- |
| Home | `Mô phỏng cục bộ` → `Lịch nhận cuốc` | `schedule_button` |
| Schedule | `Lịch nhận cuốc` → `Giờ vàng` | `peak_hours_button` |
| Zones | Heading `Khu vực giờ vàng`; each button has content description `Khu vực giờ vàng: <zone>` | `zone_hai_chau`, `zone_son_tra`, `zone_thanh_khe` |
| Slots | `Lịch nhận cuốc`, `Khu vực: <zone>`, today's selected date, one clickable card per exact time range | `shift_0700_1000`, `shift_1000_1400`, `shift_1400_1700`, `shift_1700_2100` |
| Detail | `Chi tiết`, `Khu vực: <zone>`, exact time range, button `Đăng ký` | `shift_time`, `registration_button` |
| Confirmed detail | `Đăng ký thành công`; disabled button `Đã đăng ký` | `registration_status`, `registration_button` |
| Simulated failure | Native dialog `Không thể kết nối` or `Ca đã đầy`; dismiss action `Đóng` | Android native dialog IDs |

`Quay lại` (`back_button`) and Android Back return to the preceding screen. Booked cards become disabled and retain `Đã đăng ký` after navigation. Launching the app again preserves the current screen; the explicit `reset` extra returns to Home and clears fixtures and metrics. Every page identifies itself as `SIMULATOR • DỮ LIỆU GIẢ`.

The four canonical shift IDs use an ASCII hyphen: `07:00-10:00`, `10:00-14:00`, `14:00-17:00`, `17:00-21:00`. Screen labels use an en dash, for example `07:00–10:00`.

## Deterministic failure and latency fixtures

Intent configuration applies only to this simulator. Reset before each independent test:

```powershell
# Successful registration; data loads after 350 ms and response after 120 ms.
adb shell am start -n com.autoregistershift.simulator/.SimulatorActivity --ez reset true --es scenario normal --ei load_delay_ms 350 --ei booking_delay_ms 120

# First submission in the entire run fails; dismissing and retrying succeeds.
adb shell am start -n com.autoregistershift.simulator/.SimulatorActivity --ez reset true --es scenario network_once --ei booking_delay_ms 100

# Every submission reports a full shift; no successful booking is created.
adb shell am start -n com.autoregistershift.simulator/.SimulatorActivity --ez reset true --es scenario full

# Loading fixture defaults to an 800 ms zone/slot loading delay.
adb shell am start -n com.autoregistershift.simulator/.SimulatorActivity --ez reset true --es scenario loading
```

Supported extras:

| Extra | Type | Default / behavior |
| --- | --- | --- |
| `reset` | Boolean (`--ez`) | `false`; `true` atomically clears records, counters and prior configuration |
| `scenario` | String (`--es`) | `normal`, `loading`, `network_once`, `full`, or `rate_limited` |
| `network_failure_once` | Boolean (`--ez`) | Alias for scenario `network_once` when `true` |
| `load_delay_ms` | Integer or Long (`--ei` / `--el`) | `0`; range 0–10000; applied when entering Zones or Slots |
| `booking_delay_ms` | Integer or Long (`--ei` / `--el`) | `80`; range 0–10000; response latency after a submit |

Invalid configuration is rejected and displayed, with the configuration transaction rolled back. The pending request disables further submits. A request delivered after an explicit reset is discarded using the run ID. Simulated responses continue across Activity recreation; this is a local scheduled callback, not a network request. Force-stopping the simulator also stops pending callbacks; reset before the next test after a force-stop.

The `rate_limited` fixture keeps an inline `kiểm tra cuốc xe quá thường xuyên` notice on the selected zone's Slots screen. It retains `Lịch nhận cuốc` and `Khu vực: <zone>` markers, offers no shift cards, and does not alter configuration or dismiss itself. Its ordinary `Quay lại` control is navigation, not a dialog dismissal action. While staying on this screen, `navigation_count` remains constant and `submissions` remains zero; instrumentation can observe the automation agent's cycle metrics without creating bookings.

```powershell
adb shell am start -n com.autoregistershift.simulator/.SimulatorActivity --ez reset true --es scenario rate_limited
```
## Read-only result API

A ContentProvider exposes only generated fixture metrics. Reads require the custom signature permission `com.autoregistershift.simulator.permission.READ_METRICS`: the calling app must request the permission and be signed with the same certificate as the simulator. The debug simulator and debug automation app share the local Android debug certificate; the release simulator and AutoDkCa share the configured distribution certificate. Writes, updates and deletes remain rejected. The provider never exposes the automation app's settings, logs or credentials.

The calling app's manifest declares:

```xml
<uses-permission android:name="com.autoregistershift.simulator.permission.READ_METRICS" />
```

Read the fixture results from the matching application's `ContentResolver`, including when running instrumentation in that app:

```kotlin
val statsUri = android.net.Uri.parse("content://com.autoregistershift.simulator.metrics/stats")
context.contentResolver.query(statsUri, null, null, null, null)?.use { cursor ->
    if (cursor.moveToFirst()) {
        val successes = cursor.getInt(cursor.getColumnIndexOrThrow("successes"))
        // Assert successes against the selected fixture zones and shifts.
    }
}
```

Use `content://com.autoregistershift.simulator.metrics/bookings` for per-shift results. A plain `adb shell content query` does not hold the signature permission and is denied; use the application's instrumentation tests to inspect these results. Simulator-only diagnostic messages remain available during a local development session:

```powershell
adb logcat -s ShiftSimulator
```

`/stats` (also available as `/summary`) returns one row:

- `run_id`, `scenario`, `load_delay_ms`, `booking_delay_ms`
- `submissions`, `successes`, `duplicates`, `failures`, `network_failures`, `full_failures`, `pending`
- `navigation_count`, `last_latency_ms`, `total_latency_ms`, `average_latency_ms`
- `screen` (`HOME`, `SCHEDULE`, `ZONES`, `SLOTS`, `DETAIL`), `zone`, `shift_id`

`/bookings` returns one row per attempted `(zone, shift_id)`, sorted by zone and shift:

| Column | Meaning |
| --- | --- |
| `zone` | Exact fixture zone label |
| `shift_id` | Canonical ASCII shift ID |
| `status` | `pending`, `booked`, `network_error`, or `full` |
| `attempts` | Total submit attempts for this pair, including retries |
| `latency_ms` | Most recent response latency measured using the monotonic clock |
| `booked_at_ms` | Wall-clock timestamp of success, otherwise null |

Projection is supported for these documented columns. Selection, selection arguments, and custom sort order are intentionally unsupported: read the small snapshot and filter in the test client. A normal successful 2-zone × 2-shift run should have four `booked` rows, four submissions, four successes, zero failures and zero duplicates. A `network_once` run that eventually books those four pairs should have five submissions, four successes, one network failure and zero duplicates. A `full` run should have zero successes.

`latency_ms` measures the simulator response, while the automation app's own event timestamps measure discovery, selector matching, and total booking time. Compare the two when tuning refresh intervals. These fixture results validate the local UI contract; real target-app selectors, release variants and network behavior still require separate validation.

## SQLite schema

The local `shift_simulator.db` database contains:

```sql
CREATE TABLE state (
  key TEXT PRIMARY KEY NOT NULL,
  value TEXT NOT NULL
);
CREATE TABLE bookings (
  zone TEXT NOT NULL,
  shift_id TEXT NOT NULL,
  status TEXT NOT NULL,
  attempts INTEGER NOT NULL DEFAULT 0 CHECK (attempts >= 0),
  latency_ms INTEGER NOT NULL DEFAULT 0,
  booked_at_ms INTEGER,
  PRIMARY KEY(zone, shift_id)
);
```

Registration results and counters commit together in a transaction. The unique `(zone, shift_id)` key prevents multiple committed fixture bookings for the same pair. The simulator's database is separate from the automation app's zone and configuration database.


