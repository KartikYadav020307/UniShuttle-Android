import assert from "node:assert/strict";
import { after, test } from "node:test";
import { initializeApp } from "firebase-admin/app";
import { getAuth } from "firebase-admin/auth";
import { getDatabase } from "firebase-admin/database";
import { getFirestore } from "firebase-admin/firestore";

const PROJECT_ID = "demo-unishuttle";
const DATABASE_URL = "https://demo-unishuttle-default-rtdb.firebaseio.com";
const AUTH_EMULATOR = `http://${process.env.FIREBASE_AUTH_EMULATOR_HOST ?? "127.0.0.1:9099"}`;
const FUNCTIONS_EMULATOR = "http://127.0.0.1:5001";
const app = initializeApp({ projectId: PROJECT_ID, databaseURL: DATABASE_URL }, "driver-callable-tests");
const auth = getAuth(app);
const firestore = getFirestore(app);
const database = getDatabase(app);
const randomSuffix = Math.random().toString(36).slice(2, 10);

after(async () => {
  await app.delete();
});

async function createEmulatorAccount(email) {
  const password = `Emulator-${randomSuffix}-Pass9!`;
  const user = await auth.createUser({ email, password, emailVerified: true });
  const response = await fetch(
    `${AUTH_EMULATOR}/identitytoolkit.googleapis.com/v1/accounts:signInWithPassword?key=demo-api-key`,
    {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ email, password, returnSecureToken: true }),
    },
  );
  const result = await response.json();
  assert.equal(response.ok, true, `Auth Emulator sign-in failed: ${JSON.stringify(result)}`);
  return { user, idToken: result.idToken };
}

async function callFunction(name, idToken, data = {}) {
  const response = await fetch(
    `${FUNCTIONS_EMULATOR}/${PROJECT_ID}/us-central1/${name}`,
    {
      method: "POST",
      headers: {
        Authorization: `Bearer ${idToken}`,
        "Content-Type": "application/json",
      },
      body: JSON.stringify({ data }),
    },
  );
  const payload = await response.json();
  if (!response.ok || payload.error) {
    const error = new Error(payload.error?.message ?? `Callable ${name} failed with HTTP ${response.status}`);
    error.code = payload.error?.status;
    throw error;
  }
  return payload.result ?? payload.data;
}

async function freshToken(email, password) {
  const response = await fetch(
    `${AUTH_EMULATOR}/identitytoolkit.googleapis.com/v1/accounts:signInWithPassword?key=demo-api-key`,
    {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ email, password, returnSecureToken: true }),
    },
  );
  assert.equal(response.ok, true, "Could not refresh token from Auth Emulator.");
  return (await response.json()).idToken;
}

test("trusted callables create and revoke assignment guards fail closed", async () => {
  const adminEmail = `admin-${randomSuffix}@example.test`;
  const driverEmail = `driver-${randomSuffix}@example.test`;
  const { user: adminUser, idToken: adminToken } = await createEmulatorAccount(adminEmail);
  const { user: driverUser } = await createEmulatorAccount(driverEmail);
  await firestore.collection("users").doc(adminUser.uid).set({
    uid: adminUser.uid,
    email: adminEmail,
    role: "admin",
  });
  // A student's self-created legacy field must not be mistaken for a trusted assignment.
  await firestore.collection("users").doc(driverUser.uid).set({
    uid: driverUser.uid,
    email: driverEmail,
    role: "student",
    shuttleId: "untrusted-client-value",
  });

  const registered = await callFunction("registerVehicle", adminToken, {
    vehicleNumber: "TN 37 BT 1190",
  });
  assert.equal(registered.vehicleNumber, "TN 37 BT 1190");
  assert.equal(typeof registered.shuttleId, "string");
  const shuttleId = registered.shuttleId;

  await callFunction("assignDriver", adminToken, { email: driverEmail, shuttleId });
  const vehicle = await firestore.collection("shuttles").doc(shuttleId).get();
  const profile = await firestore.collection("users").doc(driverUser.uid).get();
  const claims = (await auth.getUser(driverUser.uid)).customClaims;
  const guard = await database.ref(`driverAssignments/${driverUser.uid}`).get();
  assert.equal(vehicle.get("assignedDriverUid"), driverUser.uid);
  assert.equal(profile.get("role"), "driver");
  assert.equal(profile.get("shuttleId"), shuttleId);
  assert.equal(claims.role, "driver");
  assert.equal(claims.shuttleId, shuttleId);
  assert.deepEqual(guard.val().active, true);
  assert.equal(guard.val().shuttleId, shuttleId);

  let driverToken = await freshToken(driverEmail, `Emulator-${randomSuffix}-Pass9!`);
  const validation = await callFunction("validateMyDriverAssignment", driverToken);
  assert.deepEqual(Object.keys(validation).sort(), ["shuttleId"]);
  assert.equal(validation.shuttleId, shuttleId);

  await database.ref(`shuttles/${shuttleId}`).set({
    latitude: 12.97,
    longitude: 79.15,
    heading: 90,
    updatedAtMillis: Date.now(),
  });
  await callFunction("unassignDriver", adminToken, { shuttleId });
  const unassignedProfile = await firestore.collection("users").doc(driverUser.uid).get();
  const unassignedClaims = (await auth.getUser(driverUser.uid)).customClaims;
  const inactiveGuard = await database.ref(`driverAssignments/${driverUser.uid}`).get();
  const clearedTelemetry = await database.ref(`shuttles/${shuttleId}`).get();
  assert.equal(unassignedProfile.get("role"), "driver");
  assert.equal(unassignedProfile.get("shuttleId"), undefined);
  assert.equal(unassignedClaims.role, "driver");
  assert.equal(unassignedClaims.shuttleId, undefined);
  assert.equal(inactiveGuard.val().active, false);
  assert.equal(clearedTelemetry.exists(), false);
  driverToken = await freshToken(driverEmail, `Emulator-${randomSuffix}-Pass9!`);
  await assert.rejects(callFunction("validateMyDriverAssignment", driverToken));

  await callFunction("assignDriver", adminToken, { email: driverEmail, shuttleId });
  await database.ref(`shuttles/${shuttleId}`).set({
    latitude: 12.97,
    longitude: 79.15,
    updatedAtMillis: Date.now(),
  });
  await callFunction("setVehicleActive", adminToken, { shuttleId, isActive: false });
  const deactivatedVehicle = await firestore.collection("shuttles").doc(shuttleId).get();
  const deactivatedProfile = await firestore.collection("users").doc(driverUser.uid).get();
  const deactivatedClaims = (await auth.getUser(driverUser.uid)).customClaims;
  const deactivatedGuard = await database.ref(`driverAssignments/${driverUser.uid}`).get();
  assert.equal(deactivatedVehicle.get("isActive"), false);
  assert.equal(deactivatedVehicle.get("assignedDriverUid"), null);
  assert.equal(deactivatedProfile.get("role"), "driver");
  assert.equal(deactivatedProfile.get("shuttleId"), undefined);
  assert.equal(deactivatedClaims.role, "driver");
  assert.equal(deactivatedClaims.shuttleId, undefined);
  assert.equal(deactivatedGuard.val().active, false);
  assert.equal((await database.ref(`shuttles/${shuttleId}`).get()).exists(), false);

  await callFunction("setVehicleActive", adminToken, { shuttleId, isActive: true });
  const reactivatedVehicle = await firestore.collection("shuttles").doc(shuttleId).get();
  assert.equal(reactivatedVehicle.get("isActive"), true);
  assert.equal(reactivatedVehicle.get("assignedDriverUid"), null);
});
