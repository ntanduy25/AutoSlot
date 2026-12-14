# Booking storage contract

`SettingsRepository` remains the only editable source of user configuration, using the existing Preferences DataStore `auto_register_shift` (schema version 13). New keys are `selected_shift_ids` (string set), `selected_zone_ids` (string set), and `dry_run_mode` (boolean). Missing shift preferences migrate to the four supported windows; an explicitly empty selection stays empty. Missing zones remain empty so a new install cannot book an arbitrary area.

SQLite database: `booking_zones.db`, schema version 1. All operations run on `Dispatchers.IO`. UI and navigator repository instances share a database helper, transactional write mutex, and revision flow, so sync changes update the UI immediately.

```sql
CREATE TABLE zones (
  id TEXT PRIMARY KEY NOT NULL,
  target_package TEXT NOT NULL,
  label TEXT NOT NULL,
  normalized_label TEXT NOT NULL,
  last_seen_at_ms INTEGER NOT NULL,
  is_available INTEGER NOT NULL DEFAULT 1 CHECK(is_available IN (0, 1)),
  UNIQUE(target_package, normalized_label)
);
CREATE TABLE booking_runs (
  run_id TEXT PRIMARY KEY NOT NULL,
  target_package TEXT NOT NULL,
  selected_shift_ids TEXT NOT NULL,
  selected_zone_ids TEXT NOT NULL,
  refresh_interval_ms INTEGER NOT NULL CHECK(refresh_interval_ms > 0),
  dry_run INTEGER NOT NULL CHECK(dry_run IN (0, 1)),
  created_at_ms INTEGER NOT NULL
);
```

Zone IDs are `package:UUID`, derived deterministically from the target package and Unicode NFKC/case/whitespace-normalized label. Accents remain meaningful. Rediscovery updates a label and timestamp without changing its identity; other applications' catalogs are untouched. Selected IDs survive a sync. A successful complete discovery marks missing entries unavailable rather than deleting them. Failed/partial discovery must not invoke replacement. An empty replacement defensively preserves the previous catalog because empty accessibility output is ambiguous.

Selected zone IDs can include saved choices for multiple applications. At the run boundary, take the intersection of those IDs with the effective application's currently available catalog; validate and snapshot that effective set. This preserves each application's choices when switching local simulation on/off, while preventing a stale or foreign zone from becoming a live target. The simulator uses `com.autoregistershift.simulator` exclusively.

`booking_runs` stores JSON arrays of the effective shift and zone IDs and captures the initial interval, mode, effective package, and wall-clock timestamp. Reusing a run ID leaves its original snapshot unchanged. These records support reproducing a test; they do not compete with DataStore for current configuration. Live speed changes are applied by the controller and do not rewrite the original snapshot.

The UI supports all four shift windows, a saved-zone checklist, explicit local simulation, presets of 200/500/1000 ms, and a keyboard interval of 150–5000 ms. Scope changes stop a current session before persisting; speed changes apply live. A complete absence of selected shifts or an available selected zone prevents Start. Runtime status reports candidate matches, booking attempts, confirmations, and the most recent polling/booking timing.

Tests added: settings migration and round trips, exact shift windows, interval bounds, SQLite normalization/stable identities, multi-package isolation, incomplete-load preservation, cross-instance catalog updates, immutable run snapshots, and Compose multi-selection/custom-input interactions.

The default polling ceiling is 1000 ms only when no interval is stored; existing user intervals remain intact. Each refresh independently uses [max(150, ceiling - 200), ceiling] milliseconds, regardless of the gesture variation switch. Legacy scan_jitter_percent values may still be decoded but are no longer editable or used to calculate polling or its rate limit.
