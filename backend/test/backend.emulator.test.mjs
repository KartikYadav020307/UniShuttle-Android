import assert from "node:assert/strict";
import { after, before, test } from "node:test";
import { createApp } from "../dist/app.js";
import { initializeFirebaseServices } from "../dist/firebase.js";

const PROJECT_ID = "demo-unishuttle";
const AUTH_EMULATOR = `http://${process.env.FIREBASE_AUTH_EMULATOR_HOST ?? "127.0.0.1:9099"}`;
const randomSuffix = Math.random().toString(36).slice(2, 10);

let services;
let server;
let baseUrl;

before(async () => {
  services = initializeFirebaseServices();
  const app = createApp(services);
  server = app.listen(0, "127.0.0.1");
  await new Promise((resolve) => server.once("listening", resolve));
  const { port } = server.address();
  baseUrl = `http://127.0.0.1:${port}`;
});

after(async () => {
  if (server) {
    server.closeAllConnections?.();
    await new Promise((resolve) => server.close(resolve));
  }
  if (services?.app) {
    await services.app.delete();
  }
});

async function createEmulatorAccount(email) {
  const password = `Emulator-${randomSuffix}-Pass9!`;
  const user = await services.auth.createUser({ email, password, emailVerified: true });
  const idToken = await freshToken(email, password);
  return { user, password, idToken };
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
  const result = await response.json();
  assert.equal(response.ok, true, `Auth Emulator sign-in failed: ${JSON.stringify(result)}`);
  return result.idToken;
}

async function callBackend(endpoint, idToken, data = {}, wrapData = true) {
  const response = await fetch(`${baseUrl}/${endpoint}`, {
    method: "POST",
    headers: {
      Authorization: `Bearer ${idToken}`,
      "Content-Type": "application/json",
    },
    body: JSON.stringify(wrapData ? { data } : data),
  });
  const payload = await response.json();
  if (!response.ok || payload.error) {
    const error = new Error(
      payload.error?.message ?? `Endpoint ${endpoint} failed with HTTP ${response.status}`,
    );
    error.httpStatus = response.status;
    error.code = payload.error?.status;
    error.details = payload.error?.details;
    throw error;
  }
  return payload.result;
}

test("standalone backend enforces auth, admin role, and full provisioning lifecycle against emulators", async () => {
  const adminEmail = `be-admin-${randomSuffix}@example.test`;
  const driverEmail = `be-driver-${randomSuffix}@example.test`;
  const studentEmail = `be-student-${randomSuffix}@vitstudent.ac.in`;

  const { user: adminUser, idToken: adminToken } = await createEmulatorAccount(adminEmail);
  const { user: driverUser, password: driverPassword } = await createEmulatorAccount(driverEmail);
  const { user: studentUser, idToken: studentToken } = await createEmulatorAccount(studentEmail);

  await services.firestore.collection("users").doc(adminUser.uid).set({
    uid: adminUser.uid,
    email: adminEmail,
    role: "admin",
  });
  await services.firestore.collection("users").doc(studentUser.uid).set({
    uid: studentUser.uid,
    email: studentEmail,
    role: "student",
  });
  await services.firestore.collection("users").doc(driverUser.uid).set({
    uid: driverUser.uid,
    email: driverEmail,
    role: "student",
    shuttleId: "untrusted-legacy-value",
  });

  // Non-admin rejected with 403 PERMISSION_DENIED across admin endpoints
  await assert.rejects(
    callBackend("registerVehicle", studentToken, { vehicleNumber: "TN 37 BE 1001" }),
    (err) => err.httpStatus === 403 && err.code === "PERMISSION_DENIED",
  );
  await assert.rejects(
    callBackend("listVehicles", studentToken),
    (err) => err.httpStatus === 403 && err.code === "PERMISSION_DENIED",
  );
  await assert.rejects(
    callBackend("assignDriver", studentToken, { email: driverEmail, shuttleId: "any" }),
    (err) => err.httpStatus === 403 && err.code === "PERMISSION_DENIED",
  );
  await assert.rejects(
    callBackend("unassignDriver", studentToken, { shuttleId: "any" }),
    (err) => err.httpStatus === 403 && err.code === "PERMISSION_DENIED",
  );
  await assert.rejects(
    callBackend("setVehicleActive", studentToken, { shuttleId: "any", isActive: false }),
    (err) => err.httpStatus === 403 && err.code === "PERMISSION_DENIED",
  );

  // Supports both callable envelope and flat JSON body + /api prefix
  const registered = await callBackend(
    "api/registerVehicle",
    adminToken,
    { vehicleNumber: "TN 37 BE 1190" },
    false,
  );
  assert.equal(registered.vehicleNumber, "TN 37 BE 1190");
  const shuttleId = registered.shuttleId;

  // Duplicate vehicle registration rejected with 409 ALREADY_EXISTS
  await assert.rejects(
    callBackend("registerVehicle", adminToken, { vehicleNumber: "tn37be-1190" }),
    (err) => err.httpStatus === 409 && err.code === "ALREADY_EXISTS",
  );

  const list = await callBackend("listVehicles", adminToken);
  assert.ok(list.vehicles.some((v) => v.shuttleId === shuttleId));

  await callBackend("assignDriver", adminToken, { email: driverEmail, shuttleId });

  const vehicle = await services.firestore.collection("shuttles").doc(shuttleId).get();
  const profile = await services.firestore.collection("users").doc(driverUser.uid).get();
  const claims = (await services.auth.getUser(driverUser.uid)).customClaims;
  const guard = await services.database.ref(`driverAssignments/${driverUser.uid}`).get();
  assert.equal(vehicle.get("assignedDriverUid"), driverUser.uid);
  assert.equal(profile.get("role"), "driver");
  assert.equal(profile.get("shuttleId"), shuttleId);
  assert.equal(claims.role, "driver");
  assert.equal(claims.shuttleId, shuttleId);
  assert.equal(guard.val().active, true);

  let driverToken = await freshToken(driverEmail, driverPassword);
  const validated = await callBackend("validateMyDriverAssignment", driverToken);
  assert.deepEqual(validated, { shuttleId });

  // Driver arrival check succeeds in demo mode without crashing
  await services.database.ref(`shuttles/${shuttleId}`).set({
    latitude: 12.97,
    longitude: 79.15,
    updatedAtMillis: Date.now(),
  });
  const arrivalRes = await callBackend("arrivalCheck", driverToken, { shuttleId });
  assert.equal(arrivalRes.skippedDemo, true);

  // Unassign revokes guard, clears telemetry, clears claims
  await callBackend("unassignDriver", adminToken, { shuttleId });
  const inactiveGuard = await services.database.ref(`driverAssignments/${driverUser.uid}`).get();
  assert.equal(inactiveGuard.val().active, false);
  assert.equal((await services.database.ref(`shuttles/${shuttleId}`).get()).exists(), false);
  driverToken = await freshToken(driverEmail, driverPassword);
  await assert.rejects(
    callBackend("validateMyDriverAssignment", driverToken),
    (err) => err.code === "FAILED_PRECONDITION",
  );

  // Deactivate and reactivate
  await callBackend("assignDriver", adminToken, { email: driverEmail, shuttleId });
  await callBackend("setVehicleActive", adminToken, { shuttleId, isActive: false });
  assert.equal((await services.firestore.collection("shuttles").doc(shuttleId).get()).get("isActive"), false);
  await callBackend("setVehicleActive", adminToken, { shuttleId, isActive: true });
  assert.equal((await services.firestore.collection("shuttles").doc(shuttleId).get()).get("isActive"), true);
});

test("standalone backend enforces reassignment confirmation and deleted-user revocation", async () => {
  const adminEmail = `be-admin2-${randomSuffix}@example.test`;
  const driverAEmail = `be-driver-a-${randomSuffix}@example.test`;
  const driverBEmail = `be-driver-b-${randomSuffix}@example.test`;
  const { user: adminUser, idToken: adminToken } = await createEmulatorAccount(adminEmail);
  const { user: driverA } = await createEmulatorAccount(driverAEmail);
  const { user: driverB } = await createEmulatorAccount(driverBEmail);

  await services.firestore.collection("users").doc(adminUser.uid).set({
    uid: adminUser.uid,
    email: adminEmail,
    role: "admin",
  });

  const v1 = await callBackend("registerVehicle", adminToken, { vehicleNumber: "TN 37 BF 2201" });
  const v2 = await callBackend("registerVehicle", adminToken, { vehicleNumber: "TN 37 BF 2202" });
  await callBackend("assignDriver", adminToken, { email: driverAEmail, shuttleId: v1.shuttleId });

  await assert.rejects(
    callBackend("assignDriver", adminToken, { email: driverBEmail, shuttleId: v1.shuttleId }),
    (err) =>
      err.code === "FAILED_PRECONDITION" &&
      err.details?.code === "REASSIGNMENT_CONFIRMATION_REQUIRED" &&
      err.details?.displacedDriverUid === driverA.uid &&
      err.details?.displacedDriverEmail === driverAEmail,
  );

  await assert.rejects(
    callBackend("assignDriver", adminToken, { email: driverAEmail, shuttleId: v2.shuttleId }),
    (err) =>
      err.code === "FAILED_PRECONDITION" &&
      err.details?.code === "REASSIGNMENT_CONFIRMATION_REQUIRED" &&
      err.details?.previousShuttleId === v1.shuttleId &&
      err.details?.previousVehicleNumber === "TN 37 BF 2201",
  );

  await assert.rejects(
    callBackend("assignDriver", adminToken, {
      email: driverBEmail,
      shuttleId: v1.shuttleId,
      confirmReassignment: true,
      expectedDisplacedDriverUid: "stale",
      expectedPreviousShuttleId: null,
    }),
    (err) => err.httpStatus === 409 && err.code === "ABORTED",
  );

  await callBackend("assignDriver", adminToken, {
    email: driverBEmail,
    shuttleId: v1.shuttleId,
    confirmReassignment: true,
    expectedDisplacedDriverUid: driverA.uid,
    expectedPreviousShuttleId: null,
  });
  assert.equal(
    (await services.firestore.collection("shuttles").doc(v1.shuttleId).get()).get("assignedDriverUid"),
    driverB.uid,
  );
  assert.equal((await services.database.ref(`driverAssignments/${driverA.uid}`).get()).val().active, false);
  assert.equal((await services.database.ref(`driverAssignments/${driverB.uid}`).get()).val().active, true);

  // Deleted Auth user revocation still succeeds cleanly
  await services.auth.deleteUser(driverB.uid);
  await callBackend("unassignDriver", adminToken, { shuttleId: v1.shuttleId });
  assert.equal((await services.database.ref(`driverAssignments/${driverB.uid}`).get()).val().active, false);
});
