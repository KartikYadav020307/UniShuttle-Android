# UniShuttle Android — Project Rules

## Git, Worktree, Branch & Artifact Safety

- Git workflow uses **feature branches and direct pushes to GitHub** (`origin`); **do NOT create new Pull Requests by default**.
- NEVER run `git add .` blindly. Always stage files explicitly by path.
- NEVER stage, commit, push, merge, reset, or discard uncommitted changes without explicit user approval. Present a full file list first.
- NEVER merge into `main`, delete or rename existing branches, delete Git worktrees, or remove backups without explicit user approval.
- **Generalized Worktree Isolation:** Never modify any sibling Git worktree unless explicitly authorized for that specific worktree.
- **Preserve Existing Work & Artifacts:** Preserve all existing M4, UI refinement, and Driver Experience work (including uncommitted files), as well as `graphify-out/`, `.agents/teamwork/`, `.kotlin/`, and local skill/diagnostic artifacts; never clean, delete, or regenerate Graphify output without explicit instruction.
- Before proposing any commit, verify the relevant build/test checks pass:
  - Android: `testDebugUnitTest`, `lintDebug`, `assembleDebug` (and `assembleRelease` when manifest/debug-isolation changes).
  - Firebase Functions/Rules (when modified): `npm run build` and `npm run test:emulators` against `demo-unishuttle`.

## Sensitive File Exclusions & Privacy Redaction

The following files must NEVER be staged or committed:
- `app/google-services.json` and any production Firebase config — Production Firebase configuration
- `local.properties` — SDK paths and secrets
- `*.jks`, `*.keystore`, `*.p12`, `*.pem`, `*.key` — Signing credentials
- `*.db`, `*.db-wal`, `*.db-shm` — Device SQLite dumps from ADB
- `*.env` — Environment variable files
- Root-level `*.png` files — ADB device screenshots
- `*.code-workspace` — Local editor settings
- Any file containing Firebase service account JSON (`"type": "service_account"`)

**Permitted Emulator Fixture Exception:**
- `app/src/debug/google-services.json` is permitted to stay tracked ONLY while verified to be a sanitized, emulator-only `demo-unishuttle` fixture (`com.unishuttle.app.debug`, placeholder project number/dummy key) with zero production credentials or sensitive configuration.

**Privacy & Log Hygiene:**
- Never log, print, or commit raw device FCM registration tokens (`[REDACTED_DEVICE_FCM_TOKEN]`), API keys, private account emails, physical device serials, or production UIDs in source code, logs, screenshots, PRs, or handoffs.

## Targeted Secrets Scan (Limited Coverage)

Before proposing a commit, run a **targeted secrets scan** (`-l` filenames only or `-c` counts only so matched values are **never** printed to stdout):

```powershell
git grep -I --untracked -l -E "(AIzaSy|PRIVATE KEY|service_account)" -- app/ functions/ firestore.rules database.rules.json firebase.json ":!app/google-services.json"
```

*(Also run `-l` / `-c` against any known redacted token fragment when verifying token absence.)*

**Coverage & Limitations:**
- This is a **targeted pattern check with limited coverage**, NOT a comprehensive secret-detection guarantee.
- **Does scan:** Tracked and non-ignored untracked text files (`-I` skips binaries) matching those literal patterns under `app/`, `functions/`, `firestore.rules`, `database.rules.json`, and `firebase.json` (including `app/src/debug/google-services.json`).
- **Does NOT scan:** Arbitrary high-entropy secrets/other vendor token formats, Gitignored local files (`app/google-services.json`, `local.properties`, `functions/node_modules/`, `functions/lib/`, `functions/*-debug.log`, `build/`, `.gradle/`), binary files (`-I`), or excluded non-code directories (`graphify-out/`, `.agents/`, `.kotlin/`).

## Production, Emulator & Security Boundaries

- Use ONLY the isolated `demo-unishuttle` Firebase Emulator Suite (`Auth: 9099`, `Functions: 5001`, `Firestore: 8080`, `RTDB: 9000`) for local testing. Never silently fall back to production Firebase if emulators fail.
- NEVER inject fake telemetry or artificial events into production Firebase RTDB.
- NEVER enable Firestore "Test Mode" security rules — always use authenticated, fail-closed rules.
- A new user may create their own constrained student profile with lowercase `role = "student"` (preserving existing student self-registration, without `shuttleId`), but clients cannot subsequently modify `role`. All `driver` / `admin` roles and all `shuttleId` assignments remain backend-managed via Cloud Functions Admin SDK; roles and driver custom claims use lowercase (`student`, `driver`, `admin`).
- RTDB telemetry writes must fail closed behind matching driver claims and server-maintained `driverAssignments/{uid}` guards.
- Local development in `functions/src/index.ts`, `firestore.rules`, and `database.rules.json` is permitted when scoped to the task, but NEVER deploy Cloud Functions, deploy security rules, create production databases, modify production Firestore rules, seed production data, or push to `main` without explicit product owner approval.
- Database and Cloud Functions regions are explicit infrastructure decisions made by the product owner, not hardcoded rule defaults.

## Map Platform, Product Scope & Toolchain Guardrails

- **Map Platform Lock:** **MapLibre is the only active map implementation.** **Google Maps development is postponed** — do NOT create Google Maps branches, install the Google Maps SDK, or start Google Maps implementation until explicitly authorized by the user.
- Keep student live shuttle tracking minimal: bare moving RTDB markers on the existing map (coordinates + heading only — no vehicle registration numbers, shuttle IDs, driver details, labels, or cards).
- Keep Admin provisioning minimal (single `vehicleNumber` input; assign/unassign existing verified Firebase Auth accounts by email).
- Do NOT start Milestone 5 features (e.g., driver route assignment, shared-roadway offsets) or upgrade Gradle/AGP/Kotlin/dependency versions without explicit user approval.
