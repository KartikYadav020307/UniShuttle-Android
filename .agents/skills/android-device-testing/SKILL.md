---
name: android-device-testing
description: >-
  Step-by-step methodology for real-device ADB testing of UniShuttle on a
  HyperOS (Xiaomi/POCO) phone, including demo-unishuttle Firebase Emulator
  session-owned adb reverse bridging, driver duty/student live-map E2E
  verification, privacy-safe Room DB inspection, Logcat capture, and HyperOS
  input limitations. Use when testing physical Android hardware, validating
  Room persistence, verifying FCM topics, or testing live emulator-backed
  driver/student flows.
---

# Android Real-Device Testing — UniShuttle

## Privacy & Artifact Safety

- Never include physical device serials, private account emails, FCM registration tokens, Auth tokens, or production UIDs in scripts, captured logs, terminal transcripts, screenshots, PRs, or reports.
- Store all temporary SQLite dumps (`.db`, `.db-wal`) and device screenshots inside a dedicated `scratch/` directory **outside** the Git repository.
- Before executing any helper script (`.py`, `.ps1`, `.sh`), inspect its complete source code first.

## Device & ADB Setup

```powershell
$adb = "C:\Users\yamle\AppData\Local\Android\Sdk\platform-tools\adb.exe"
& $adb devices -l                                           # Identify <authorized-device-serial>
& $adb shell dumpsys power | Select-String "mWakefulness="  # Expect: Awake
```

## Local `demo-unishuttle` Emulator Bridge (Session-Owned `adb reverse`)

Debug builds connect to `127.0.0.1` (`USE_FIREBASE_EMULATORS=true`). On a USB physical phone, bridge host ports via `adb reverse` (do **not** use `10.0.2.2` and never fall back to production).

**Session-owned mapping rules:**
- Record existing reverse mappings **before** creating new ones.
- Track **only** the mappings created by the current testing session.
- Remove **only** those session-owned mappings during teardown.
- **NEVER** run `adb reverse --remove-all`.

1. Start local emulators in `functions/`: `npm run serve` (`--project demo-unishuttle`).
2. Snapshot existing mappings and add only missing emulator ports (`9099`, `5001`, `8080`, `9000`):
   ```powershell
   $serial = "<authorized-device-serial>"
   $existing = @(& $adb -s $serial reverse --list)
   $sessionOwnedPorts = @()

   foreach ($port in 9099, 5001, 8080, 9000) {
       $rule = "tcp:$port"
       $alreadyPresent = $existing | Where-Object { $_ -match "(^|\s)$([regex]::Escape($rule))(\s|$)" }
       if (-not $alreadyPresent) {
           & $adb -s $serial reverse $rule $rule
           if ($LASTEXITCODE -eq 0) { $sessionOwnedPorts += $port }
       }
   }
   ```
   *(Review `$existing` and `$sessionOwnedPorts` so pre-existing developer forwards are left untouched.)*
3. Install the debug APK (`.\gradlew.bat installDebug --console=plain`) and sign in using the normal Credential Manager / Google flow (never add fake-login bypasses).
4. During teardown, remove **only** the mappings recorded in `$sessionOwnedPorts`:
   ```powershell
   foreach ($port in $sessionOwnedPorts) {
       & $adb -s $serial reverse --remove "tcp:$port"
   }
   ```

## HyperOS Limitations

**CRITICAL:** `adb shell input tap` and `adb shell input keyevent` throw
`SecurityException: Injecting input events requires INJECT_EVENTS` on HyperOS.

**Workaround:** Instruct the user to perform touch interactions manually on the
physical screen. Verify outcomes via sanitized Logcat, external privacy-safe Room DB inspection, and the local Emulator UI (`http://127.0.0.1:4000`) instead of automated input injection.

## Logcat Workflow

```powershell
& $adb logcat -c                                    # Clear buffer before each test stage
& $adb logcat -d -s NotificationRepo:V              # Dump tagged logs after interaction
& $adb logcat -d | Select-String "Subscribed","Unsubscribed","FCM","Exception"
```

Review Logcat output before pasting or saving so no private email, Auth token, FCM token, UID, or device identifier is exposed.

## Privacy-Safe Room Database Inspection (Python + ADB `exec-out`)

Use `run-as` via `exec-out` — NOT `adb shell run-as` with `sqlite3`, which requires root or a device-side `sqlite3` binary.

**Database privacy rules:**
- Default to anonymized **counts and summaries**.
- Query **only explicitly required, non-sensitive fields**.
- **NEVER** run `SELECT *` or dump complete database rows indiscriminately.
- Redact emails, UIDs, tokens, and any other personal information before printing or saving.

Inspect the script before saving it to `<external-scratch-dir>\inspect_room_summary.py` outside the Git repo:

```python
import os, re, sqlite3, subprocess, tempfile

adb = r"C:\Users\yamle\AppData\Local\Android\Sdk\platform-tools\adb.exe"
pkg = "com.unishuttle.app.debug"
scratch_dir = r"<external-scratch-dir>"
os.makedirs(scratch_dir, exist_ok=True)

def redact(text: str) -> str:
    text = re.sub(r"[^\s@]+@[^\s@]+\.[^\s@]+", "[REDACTED_EMAIL]", text)
    text = re.sub(r"\b[A-Za-z0-9_-]{24,}\b", "[REDACTED_TOKEN_OR_UID]", text)
    return text

# Isolated per-run directory so pre-existing user files are never overwritten or deleted.
temp_dir = tempfile.mkdtemp(prefix="unishuttle_db_", dir=scratch_dir)
out_db = os.path.join(temp_dir, "unishuttle_clean.db")
out_wal = out_db + "-wal"
out_shm = out_db + "-shm"
conn = None

try:
    with open(out_db, "wb") as f:
        subprocess.run([adb, "exec-out", "run-as", pkg, "cat", "databases/unishuttle.db"], stdout=f, check=True)
    with open(out_wal, "wb") as f:
        subprocess.run([adb, "exec-out", "run-as", pkg, "cat", "databases/unishuttle.db-wal"], stdout=f)

    conn = sqlite3.connect(out_db)
    cur = conn.cursor()

    # Default: anonymized table counts and non-sensitive aggregate summaries only.
    for table in ["stop_alerts", "notification_preferences", "notifications", "cached_route_geometries"]:
        count = cur.execute(f"SELECT COUNT(*) FROM {table}").fetchone()[0]
        print(f"{table}: count={count}")

    # Targeted, non-sensitive columns only (adjust to the specific check being performed).
    for stop_id, threshold in cur.execute(
        "SELECT stopId, thresholdMinutes FROM stop_alerts ORDER BY stopId"
    ):
        print(f"  stop_alert: stopId={redact(str(stop_id))}, thresholdMinutes={threshold}")

    enabled, disabled = cur.execute(
        "SELECT SUM(CASE WHEN enabled = 1 THEN 1 ELSE 0 END), "
        "SUM(CASE WHEN enabled = 0 THEN 1 ELSE 0 END) FROM notification_preferences"
    ).fetchone()
    print(f"  notification_preferences: enabled={enabled or 0}, disabled={disabled or 0}")

    for notif_type, n_count in cur.execute(
        "SELECT type, COUNT(*) FROM notifications GROUP BY type ORDER BY type"
    ):
        print(f"  notifications[type={redact(str(notif_type))}]: count={n_count}")

    for route_id, version, point_count, is_fallback in cur.execute(
        "SELECT routeId, routeVersion, pointCount, isFallback FROM cached_route_geometries ORDER BY routeId"
    ):
        print(
            f"  cached_route: routeId={redact(str(route_id))}, version={version}, "
            f"points={point_count}, fallback={bool(is_fallback)}"
        )
finally:
    if conn is not None:
        conn.close()
    for temp_file in (out_db, out_wal, out_shm):
        if os.path.exists(temp_file):
            os.remove(temp_file)
    if os.path.isdir(temp_dir):
        os.rmdir(temp_dir)
```

*(Never print `notifications.title`, `notifications.body`, `cached_route_geometries.pointsJson`, or full rows unless explicitly required and redacted first.)*

## Verification Checklists

### Stop Alert Sequence (Arm / Change / Cancel)
1. `& $adb logcat -c` — flush buffer.
2. Instruct user to perform touch action.
3. `& $adb logcat -d -s NotificationRepo:V` — capture FCM topic log (review for privacy before saving).
4. Run `inspect_room_summary.py` writing dumps to `<external-scratch-dir>` — verify counts and targeted non-sensitive fields (`stopId`, `thresholdMinutes`).
5. **Never infer success from UI state alone.** Confirm via both Logcat and privacy-safe Room inspection.

### Driver Duty & Student Live-Map E2E (Against `demo-unishuttle`)
1. Confirm unassigned driver login is rejected fail-closed.
2. Assign existing verified driver account via Admin Panel, then sign in as Driver and tap **Start Duty**.
3. Verify persistent foreground tracking notification and RTDB `shuttles/{shuttleId}` updates.
4. On Student map client, verify:
   - Bare moving marker appears and rotates with heading (no plate, shuttle ID, driver info, label, or card).
   - Marker stays visible across route filter chip switches.
   - Marker disappears after **End Duty**, notification **Stop**, guard revocation, or 5-minute freshness expiry.
5. Remove only the session-owned `adb reverse` mappings from `$sessionOwnedPorts`.

## Screenshot

```powershell
& $adb shell screencap -p /sdcard/screen.png
& $adb pull /sdcard/screen.png "<external-scratch-dir>\screen.png"
```

Verify captured screenshots do not expose private account emails, tokens, or sensitive identifiers before sharing, and check `mWakefulness=Awake` first if a capture is black.
