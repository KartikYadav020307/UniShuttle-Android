# UniShuttle Deployment Guide — Firebase Spark ($0) + Render Free Node Backend

This guide covers deploying UniShuttle end-to-end without upgrading Firebase to the Blaze plan:

- **Firebase Spark ($0):** Firebase Authentication (Google Sign-In), Cloud Firestore, Firebase Realtime Database (RTDB), Firebase Cloud Messaging (FCM), and Security Rules (`firestore.rules`, `database.rules.json`).
- **Render Free Node Web Service ($0):** Runs `backend/` (`Node + Express + TypeScript + firebase-admin`) for admin vehicle/driver provisioning, driver assignment validation, and shuttle arrival FCM topic pushes.

---

## 1. Firebase Spark Setup

1. Create or open your Firebase project in the Firebase Console (Spark plan).
2. Enable **Authentication → Sign-in method → Google**.
3. Create **Cloud Firestore** in **production mode** (recommended region: `asia-south1` / Mumbai for Indian campus latency).
4. Create **Firebase Realtime Database** in **locked mode**.
5. Deploy only the security rules (never deploy `functions` on Spark):
   ```bash
   firebase use <YOUR_FIREBASE_PROJECT_ID>
   firebase deploy --only firestore:rules,database
   ```
6. Seed initial campus data in Firestore:
   - `stops` documents (document IDs prefixed with `stop_`, e.g., `stop_main_gate`, matching the FCM topic convention `stop_{stopDocId}_{minutes}min`)
   - `routes` documents
   - Initial admin user document at `users/<ADMIN_UID>` with `{ "uid": "<ADMIN_UID>", "email": "...", "role": "admin" }`.
7. Generate a Firebase Admin SDK Service Account JSON in **Project Settings → Service accounts → Generate new private key**.
   - Keep this JSON strictly secret. **Never** commit it to git.

---

## 2. Render Backend Deployment (`backend/`)

The repository includes `render.yaml` configured for Render's Free Node runtime (`rootDir: backend`, `buildCommand: npm ci && npm run build`, `startCommand: npm start`, `healthCheckPath: /health`).

1. Connect the repository in Render (**New → Blueprint** or **New → Web Service** pointing to `backend/`).
2. Set the required environment variables in Render:
   - `NODE_ENV=production`
   - `FIREBASE_DATABASE_URL=https://<YOUR_FIREBASE_PROJECT_ID>-default-rtdb.firebaseio.com` (copy the exact RTDB URL from Firebase Console)
   - `FIREBASE_SERVICE_ACCOUNT_JSON=<paste the full single-line JSON of your service account key>`
3. Verify the deployed service responds `200 OK` on `GET https://<your-service>.onrender.com/health`.

### Render Free Tier Note for Arrival Notifications
Render Free Web Services spin down after ~15 minutes with no inbound HTTP traffic. While the backend is awake, `backend/src/server.ts` maintains an RTDB listener on `shuttles/` and pushes arrival notifications via FCM (`stop_{stopId}_{10|5|2}min`).
- Driver login/validation wakes the service automatically via `POST /validateMyDriverAssignment`.
- During active campus shuttle hours, you can keep the arrival listener warm by pinging `GET https://<your-service>.onrender.com/health` every 10–14 minutes using a free uptime monitor.

---

## 3. Android Release Build Readiness

### 3.1 Firebase Android App & `app/google-services.json`
1. In Firebase Console → Project Settings, register the release Android app with package name `com.unishuttle.app`.
2. Add the **SHA-1** (and SHA-256) fingerprint of your release signing keystore (and Play App Signing key if publishing via Google Play).
3. Download `google-services.json` and save it at:
   ```text
   app/google-services.json
   ```
   (`app/google-services.json` is gitignored and must never be committed.)

### 3.2 Release Signing Keystore
Generate a release keystore outside the repository (or in a gitignored path):
```bash
keytool -genkeypair -v -keystore unishuttle-release.jks -keyalg RSA -keysize 2048 -validity 10000 -alias unishuttle
```
`app/build.gradle.kts` reads release signing credentials from `local.properties` or environment variables without breaking debug builds when absent:
- `RELEASE_STORE_FILE` (or `RELEASE_KEYSTORE_PATH`)
- `RELEASE_STORE_PASSWORD`
- `RELEASE_KEY_ALIAS`
- `RELEASE_KEY_PASSWORD`

### 3.3 Configure `local.properties` for Release
Add the following to your gitignored `local.properties`:
```properties
GOOGLE_WEB_CLIENT_ID=<your-web-oauth-client-id-from-firebase-google-signin>
BACKEND_BASE_URL=https://<your-service>.onrender.com
RELEASE_STORE_FILE=C:/path/to/unishuttle-release.jks
RELEASE_STORE_PASSWORD=...
RELEASE_KEY_ALIAS=unishuttle
RELEASE_KEY_PASSWORD=...
```
Then build the signed release APK/AAB:
```bash
./gradlew assembleRelease
# or
./gradlew bundleRelease
```

---

## 4. Local Debug & Emulator Testing

Debug builds (`USE_FIREBASE_EMULATORS = true`) **never** read or fall back to production `BACKEND_BASE_URL`.
- By default, debug builds point to `EMULATOR_BACKEND_BASE_URL=http://127.0.0.1:5001/demo-unishuttle/us-central1` (Firebase Functions Emulator).
- To test the Android debug app against the local `backend/` server instead:
  1. Start emulators: `firebase --project demo-unishuttle emulators:start --only auth,firestore,database`
  2. Start local backend:
     ```bash
     cd backend
     USE_FIREBASE_EMULATORS=true npm run build && node dist/server.js
     ```
  3. Set `EMULATOR_BACKEND_BASE_URL=http://127.0.0.1:3000` in `local.properties` (and run `adb reverse tcp:3000 tcp:3000` if testing on a physical device).
