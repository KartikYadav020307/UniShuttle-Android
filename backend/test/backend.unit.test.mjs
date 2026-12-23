import assert from "node:assert/strict";
import test from "node:test";
import { createApp } from "../dist/app.js";
import { initializeFirebaseServices, isEmulatorEnv } from "../dist/firebase.js";
import { attachRtdbArrivalWatcher } from "../dist/server.js";
import {
  ApiError,
  haversineDistance,
  normalizeEmail,
  normalizeVehicleNumber,
  processShuttleLocationUpdate,
} from "../dist/provisioning.js";

test("normalizeVehicleNumber normalizes valid standard and BH plates and rejects invalid inputs", () => {
  assert.deepEqual(normalizeVehicleNumber("  tn 37 bt 1190 "), {
    display: "TN 37 BT 1190",
    key: "TN37BT1190",
  });
  assert.deepEqual(normalizeVehicleNumber("24bh1234ab"), {
    display: "24BH1234AB",
    key: "24BH1234AB",
  });

  for (const invalid of ["", "   ", "ABC", "1234567890123", null, 123]) {
    assert.throws(
      () => normalizeVehicleNumber(invalid),
      (err) => err instanceof ApiError && err.code === "invalid-argument",
    );
  }
});

test("normalizeEmail trims and lowercases valid emails and rejects invalid ones", () => {
  assert.equal(normalizeEmail("  Driver@VitStudent.ac.in "), "driver@vitstudent.ac.in");
  for (const invalid of ["", "not-an-email", "a@b", null]) {
    assert.throws(
      () => normalizeEmail(invalid),
      (err) => err instanceof ApiError && err.code === "invalid-argument",
    );
  }
});

test("haversineDistance computes accurate campus distances", () => {
  assert.equal(haversineDistance(12.9692, 79.1559, 12.9692, 79.1559), 0);
  const meters = haversineDistance(12.9692, 79.1559, 12.9737, 79.1559);
  assert.ok(meters > 450 && meters < 550, `Expected ~500m, got ${meters}`);
});

test("isEmulatorEnv and initializeFirebaseServices validate required production configuration", () => {
  assert.equal(isEmulatorEnv({}), false);
  assert.equal(isEmulatorEnv({ USE_FIREBASE_EMULATORS: "true" }), true);
  assert.equal(isEmulatorEnv({ FIRESTORE_EMULATOR_HOST: "127.0.0.1:8080" }), true);

  assert.throws(
    () => initializeFirebaseServices({ NODE_ENV: "production" }),
    /FIREBASE_DATABASE_URL/,
  );
  assert.throws(
    () =>
      initializeFirebaseServices({
        NODE_ENV: "production",
        FIREBASE_DATABASE_URL: "https://example-default-rtdb.firebaseio.com",
      }),
    /FIREBASE_SERVICE_ACCOUNT_JSON/,
  );
  assert.throws(
    () =>
      initializeFirebaseServices({
        NODE_ENV: "production",
        FIREBASE_DATABASE_URL: "https://example-default-rtdb.firebaseio.com",
        FIREBASE_SERVICE_ACCOUNT_JSON: "{not-json",
      }),
    /not valid JSON/,
  );
});

test("processShuttleLocationUpdate evaluates proximity thresholds, seat text, demo guard, and cooldown", async () => {
  const sentMessages = [];
  const fakeServices = {
    isDemoProject: false,
    firestore: {
      collection(name) {
        if (name === "stops") {
          return {
            async get() {
              return {
                empty: false,
                docs: [
                  {
                    id: "main_gate",
                    data: () => ({ name: "Main Gate", latitude: 12.9692, longitude: 79.1559 }),
                  },
                  {
                    id: "far_stop",
                    data: () => ({ name: "Far Stop", latitude: 13.5, longitude: 79.5 }),
                  },
                ],
              };
            },
          };
        }
        if (name === "seatAvailability") {
          return {
            doc() {
              return {
                async get() {
                  return {
                    exists: true,
                    data: () => ({ availableSeats: 4, totalSeats: 20 }),
                  };
                },
              };
            },
          };
        }
        throw new Error(`Unexpected collection: ${name}`);
      },
    },
    messaging: {
      async send(msg) {
        sentMessages.push(msg);
        return `msg-${sentMessages.length}`;
      },
    },
  };

  const cooldownCache = new Map();
  const res1 = await processShuttleLocationUpdate(
    "shuttle_1",
    { latitude: 12.9692, longitude: 79.1559, updatedAtMillis: 1000 },
    fakeServices,
    { cooldownMs: 60_000, cooldownCache, nowMs: 10_000 },
  );
  assert.equal(res1.skippedDemo, false);
  assert.equal(res1.sent, 3);
  assert.deepEqual(res1.matchedTopics.sort(), [
    "stop_main_gate_10min",
    "stop_main_gate_2min",
    "stop_main_gate_5min",
  ]);
  assert.ok(sentMessages.every((m) => m.notification.body.includes("4 seats left")));

  // Cooldown suppresses immediate repeat
  const res2 = await processShuttleLocationUpdate(
    "shuttle_1",
    { latitude: 12.9692, longitude: 79.1559, updatedAtMillis: 2000 },
    fakeServices,
    { cooldownMs: 60_000, cooldownCache, nowMs: 20_000 },
  );
  assert.equal(res2.sent, 0);

  // Demo project skips external FCM delivery
  const resDemo = await processShuttleLocationUpdate(
    "shuttle_1",
    { latitude: 12.9692, longitude: 79.1559, updatedAtMillis: 3000 },
    { ...fakeServices, isDemoProject: true },
  );
  assert.equal(resDemo.skippedDemo, true);
  assert.equal(resDemo.sent, 0);
});

test("HTTP app handles /health, auth errors, malformed JSON, and 404 without leaking stack traces", async () => {
  const fakeServices = {
    isEmulator: true,
    isDemoProject: true,
    auth: {
      async verifyIdToken() {
        throw new Error("bad token");
      },
    },
  };
  const app = createApp(fakeServices);
  const server = app.listen(0, "127.0.0.1");
  await new Promise((resolve) => server.once("listening", resolve));
  const { port } = server.address();
  const baseUrl = `http://127.0.0.1:${port}`;

  try {
    const healthRes = await fetch(`${baseUrl}/health`);
    assert.equal(healthRes.status, 200);
    const healthJson = await healthRes.json();
    assert.equal(healthJson.status, "ok");
    assert.equal(healthJson.emulatorMode, true);

    const missingAuth = await fetch(`${baseUrl}/listVehicles`, { method: "POST" });
    assert.equal(missingAuth.status, 401);
    assert.equal((await missingAuth.json()).error.status, "UNAUTHENTICATED");

    const invalidAuth = await fetch(`${baseUrl}/listVehicles`, {
      method: "POST",
      headers: { Authorization: "Bearer invalid-token", "Content-Type": "application/json" },
      body: "{}",
    });
    assert.equal(invalidAuth.status, 401);
    assert.equal((await invalidAuth.json()).error.status, "UNAUTHENTICATED");

    const badJson = await fetch(`${baseUrl}/listVehicles`, {
      method: "POST",
      headers: { Authorization: "Bearer any", "Content-Type": "application/json" },
      body: "{bad-json",
    });
    assert.equal(badJson.status, 400);
    assert.equal((await badJson.json()).error.status, "INVALID_ARGUMENT");

    const notFound = await fetch(`${baseUrl}/doesNotExist`, { method: "GET" });
    assert.equal(notFound.status, 404);
    assert.equal((await notFound.json()).error.status, "NOT_FOUND");
  } finally {
    server.closeAllConnections?.();
    await new Promise((resolve) => server.close(resolve));
  }
});

test("attachRtdbArrivalWatcher skips stale boot snapshots, deduplicates updates, and detaches cleanly", async () => {
  const listeners = new Map();
  const offCalls = [];
  const sentMessages = [];
  const fakeServices = {
    isDemoProject: false,
    database: {
      ref(path) {
        assert.equal(path, "shuttles");
        return {
          on(event, fn) {
            listeners.set(event, fn);
          },
          off(event, fn) {
            offCalls.push({ event, fn });
          },
        };
      },
    },
    firestore: {
      collection(name) {
        if (name === "stops") {
          return {
            async get() {
              return {
                empty: false,
                docs: [
                  {
                    id: "stop_gate",
                    data: () => ({ name: "Gate", latitude: 12.9692, longitude: 79.1559 }),
                  },
                ],
              };
            },
          };
        }
        return {
          doc() {
            return {
              async get() {
                return { exists: false };
              },
            };
          },
        };
      },
    },
    messaging: {
      async send(msg) {
        sentMessages.push(msg);
        return `id-${sentMessages.length}`;
      },
    },
  };

  const detach = attachRtdbArrivalWatcher(fakeServices);
  const now = Date.now();

  // Stale child_added (>60s before server boot) must be ignored
  listeners.get("child_added")({
    key: "shuttle_old",
    val: () => ({ latitude: 12.9692, longitude: 79.1559, updatedAtMillis: now - 120_000 }),
  });
  await new Promise((r) => setTimeout(r, 20));
  assert.equal(sentMessages.length, 0);

  // Fresh child_added triggers arrival check
  listeners.get("child_added")({
    key: "shuttle_live",
    val: () => ({ latitude: 12.9692, longitude: 79.1559, updatedAtMillis: now }),
  });
  await new Promise((r) => setTimeout(r, 30));
  assert.equal(sentMessages.length, 3);

  // Duplicate child_changed with same updatedAtMillis is ignored
  listeners.get("child_changed")({
    key: "shuttle_live",
    val: () => ({ latitude: 12.9692, longitude: 79.1559, updatedAtMillis: now }),
  });
  await new Promise((r) => setTimeout(r, 20));
  assert.equal(sentMessages.length, 3);

  detach();
  assert.equal(offCalls.length, 2);
});
