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
    error.details = payload.error?.details;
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

test("unassignDriver and setVehicleActive(false) revoke guard and succeed when Auth user is deleted", async () => {
  const adminEmail = `admin-del-${randomSuffix}@example.test`;
  const driverEmail = `driver-del-${randomSuffix}@example.test`;
  const { user: adminUser, idToken: adminToken } = await createEmulatorAccount(adminEmail);
  const { user: driverUser } = await createEmulatorAccount(driverEmail);
  await firestore.collection("users").doc(adminUser.uid).set({
    uid: adminUser.uid,
    email: adminEmail,
    role: "admin",
  });
  const registered = await callFunction("registerVehicle", adminToken, {
    vehicleNumber: "TN 37 BX 2201",
  });
  const shuttleId = registered.shuttleId;
  await callFunction("assignDriver", adminToken, { email: driverEmail, shuttleId });
  await database.ref(`shuttles/${shuttleId}`).set({
    latitude: 12.97,
    longitude: 79.15,
    updatedAtMillis: Date.now(),
  });

  // Delete Auth user before unassigning to simulate auth/user-not-found.
  await auth.deleteUser(driverUser.uid);
  await callFunction("unassignDriver", adminToken, { shuttleId });
  assert.equal((await database.ref(`driverAssignments/${driverUser.uid}`).get()).val().active, false);
  assert.equal((await database.ref(`shuttles/${shuttleId}`).get()).exists(), false);
  assert.equal((await firestore.collection("shuttles").doc(shuttleId).get()).get("assignedDriverUid"), null);
  assert.equal((await firestore.collection("users").doc(driverUser.uid).get()).get("shuttleId"), undefined);

  // Repeat for setVehicleActive(false) with another deleted driver.
  const driver2Email = `driver-del2-${randomSuffix}@example.test`;
  const { user: driver2 } = await createEmulatorAccount(driver2Email);
  await callFunction("assignDriver", adminToken, { email: driver2Email, shuttleId });
  await database.ref(`shuttles/${shuttleId}`).set({
    latitude: 12.97,
    longitude: 79.15,
    updatedAtMillis: Date.now(),
  });
  await auth.deleteUser(driver2.uid);
  await callFunction("setVehicleActive", adminToken, { shuttleId, isActive: false });
  assert.equal((await database.ref(`driverAssignments/${driver2.uid}`).get()).val().active, false);
  assert.equal((await database.ref(`shuttles/${shuttleId}`).get()).exists(), false);
  assert.equal((await firestore.collection("shuttles").doc(shuttleId).get()).get("isActive"), false);
  assert.equal((await firestore.collection("shuttles").doc(shuttleId).get()).get("assignedDriverUid"), null);
});

test("assignDriver enforces backend reassignment confirmation and stale precondition rejection", async () => {
  const adminEmail = `admin-re-${randomSuffix}@example.test`;
  const driverAEmail = `driver-a-${randomSuffix}@example.test`;
  const driverBEmail = `driver-b-${randomSuffix}@example.test`;
  const { user: adminUser, idToken: adminToken } = await createEmulatorAccount(adminEmail);
  const { user: driverA } = await createEmulatorAccount(driverAEmail);
  const { user: driverB } = await createEmulatorAccount(driverBEmail);
  await firestore.collection("users").doc(adminUser.uid).set({
    uid: adminUser.uid,
    email: adminEmail,
    role: "admin",
  });

  const v1 = await callFunction("registerVehicle", adminToken, { vehicleNumber: "TN 37 CA 3301" });
  const v2 = await callFunction("registerVehicle", adminToken, { vehicleNumber: "TN 37 CA 3302" });
  await callFunction("assignDriver", adminToken, { email: driverAEmail, shuttleId: v1.shuttleId });

  // 1. Occupied vehicle requires confirmation with ZERO side effects.
  let occupiedError;
  try {
    await callFunction("assignDriver", adminToken, { email: driverBEmail, shuttleId: v1.shuttleId });
  } catch (err) {
    occupiedError = err;
  }
  assert.equal(occupiedError?.code, "FAILED_PRECONDITION");
  assert.equal(occupiedError?.details?.code, "REASSIGNMENT_CONFIRMATION_REQUIRED");
  assert.equal(occupiedError?.details?.displacedDriverUid, driverA.uid);
  assert.equal(occupiedError?.details?.displacedDriverEmail, driverAEmail);
  assert.equal((await firestore.collection("shuttles").doc(v1.shuttleId).get()).get("assignedDriverUid"), driverA.uid);
  assert.equal((await database.ref(`driverAssignments/${driverA.uid}`).get()).val().active, true);

  // 2. Already-assigned driver moving to another vehicle requires confirmation with ZERO side effects.
  let moveError;
  try {
    await callFunction("assignDriver", adminToken, { email: driverAEmail, shuttleId: v2.shuttleId });
  } catch (err) {
    moveError = err;
  }
  assert.equal(moveError?.code, "FAILED_PRECONDITION");
  assert.equal(moveError?.details?.code, "REASSIGNMENT_CONFIRMATION_REQUIRED");
  assert.equal(moveError?.details?.previousShuttleId, v1.shuttleId);
  assert.equal(moveError?.details?.previousVehicleNumber, "TN 37 CA 3301");
  assert.equal((await firestore.collection("shuttles").doc(v1.shuttleId).get()).get("assignedDriverUid"), driverA.uid);
  assert.equal((await firestore.collection("shuttles").doc(v2.shuttleId).get()).get("assignedDriverUid"), null);

  // 3. Stale precondition rejected with ABORTED.
  let staleError;
  try {
    await callFunction("assignDriver", adminToken, {
      email: driverBEmail,
      shuttleId: v1.shuttleId,
      confirmReassignment: true,
      expectedDisplacedDriverUid: "stale-uid",
      expectedPreviousShuttleId: null,
    });
  } catch (err) {
    staleError = err;
  }
  assert.equal(staleError?.code, "ABORTED");

  // 4. Matching precondition succeeds cleanly.
  await callFunction("assignDriver", adminToken, {
    email: driverBEmail,
    shuttleId: v1.shuttleId,
    confirmReassignment: true,
    expectedDisplacedDriverUid: driverA.uid,
    expectedPreviousShuttleId: null,
  });
  assert.equal((await firestore.collection("shuttles").doc(v1.shuttleId).get()).get("assignedDriverUid"), driverB.uid);
  assert.equal((await database.ref(`driverAssignments/${driverA.uid}`).get()).val().active, false);
  assert.equal((await database.ref(`driverAssignments/${driverB.uid}`).get()).val().active, true);
  assert.equal((await firestore.collection("users").doc(driverA.uid).get()).get("shuttleId"), undefined);

  // 5. Partial failure recovery: retry repairs disabled guard + diverged claims cleanly.
  await database.ref(`driverAssignments/${driverB.uid}`).update({ active: false });
  await auth.setCustomUserClaims(driverB.uid, { role: "driver" });
  await callFunction("assignDriver", adminToken, { email: driverBEmail, shuttleId: v1.shuttleId });
  assert.equal((await database.ref(`driverAssignments/${driverB.uid}`).get()).val().active, true);
  assert.equal((await auth.getUser(driverB.uid)).customClaims.shuttleId, v1.shuttleId);
});
