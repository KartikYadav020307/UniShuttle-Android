import assert from "node:assert/strict";
import { readFile } from "node:fs/promises";
import { fileURLToPath } from "node:url";
import path from "node:path";
import { after, before, beforeEach, test } from "node:test";
import {
  assertFails,
  assertSucceeds,
  initializeTestEnvironment,
} from "@firebase/rules-unit-testing";
import { doc, getDoc, setDoc } from "firebase/firestore";
import { get, ref, set } from "firebase/database";

const PROJECT_ID = "demo-unishuttle";
const DATABASE_URL = "https://demo-unishuttle-default-rtdb.firebaseio.com";
const ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), "../..");
let environment;

before(async () => {
  environment = await initializeTestEnvironment({
    projectId: PROJECT_ID,
    firestore: {
      rules: await readFile(path.join(ROOT, "firestore.rules"), "utf8"),
    },
    database: {
      rules: await readFile(path.join(ROOT, "database.rules.json"), "utf8"),
    },
  });
});

beforeEach(async () => {
  await environment.clearFirestore();
  await environment.clearDatabase();
});

after(async () => {
  await environment?.cleanup();
});

async function setServerValue(databasePath, value) {
  await environment.withSecurityRulesDisabled(async (context) => {
    await set(ref(context.database(DATABASE_URL), databasePath), value);
  });
}

test("assigned driver can write only the shuttle authorized by current claims and server guard", async () => {
  await setServerValue("driverAssignments/driver-a", {
    shuttleId: "shuttle-a",
    active: true,
    operationId: "server-op-1",
  });
  const driver = environment.authenticatedContext("driver-a", {
    role: "driver",
    shuttleId: "shuttle-a",
  });
  await assertSucceeds(set(ref(driver.database(DATABASE_URL), "shuttles/shuttle-a"), {
    latitude: 12.9692,
    longitude: 79.1559,
    heading: 90,
    updatedAtMillis: Date.now(),
  }));
  await assertFails(set(ref(driver.database(DATABASE_URL), "shuttles/shuttle-b"), {
    latitude: 12.9692,
    longitude: 79.1559,
    updatedAtMillis: Date.now(),
  }));
});

test("revoked, inactive, mismatched, and student callers cannot write telemetry", async () => {
  await setServerValue("driverAssignments/driver-inactive", {
    shuttleId: "shuttle-a",
    active: false,
    operationId: "server-op-2",
  });
  await setServerValue("driverAssignments/driver-other", {
    shuttleId: "shuttle-b",
    active: true,
    operationId: "server-op-3",
  });

  const inactiveDriver = environment.authenticatedContext("driver-inactive", {
    role: "driver",
    shuttleId: "shuttle-a",
  });
  const mismatchedDriver = environment.authenticatedContext("driver-other", {
    role: "driver",
    shuttleId: "shuttle-a",
  });
  const student = environment.authenticatedContext("student-a", { role: "student" });
  const payload = { latitude: 12.97, longitude: 79.15, updatedAtMillis: Date.now() };

  await assertFails(set(ref(inactiveDriver.database(DATABASE_URL), "shuttles/shuttle-a"), payload));
  await assertFails(set(ref(mismatchedDriver.database(DATABASE_URL), "shuttles/shuttle-a"), payload));
  await assertFails(set(ref(student.database(DATABASE_URL), "shuttles/shuttle-a"), payload));
});

test("admins cannot write shuttle telemetry through RTDB client rules", async () => {
  const admin = environment.authenticatedContext("admin-a", { role: "admin", admin: true });
  await assertFails(set(ref(admin.database(DATABASE_URL), "shuttles/shuttle-a"), {
    latitude: 12.9692,
    longitude: 79.1559,
    updatedAtMillis: Date.now(),
  }));
});
test("clients cannot inspect or modify server-maintained assignment guards", async () => {
  await setServerValue("driverAssignments/driver-a", {
    shuttleId: "shuttle-a",
    active: true,
    operationId: "server-op-4",
  });
  const driver = environment.authenticatedContext("driver-a", {
    role: "driver",
    shuttleId: "shuttle-a",
  });
  const guardRef = ref(driver.database(DATABASE_URL), "driverAssignments/driver-a");
  await assertFails(get(guardRef));
  await assertFails(set(guardRef, { shuttleId: "shuttle-b", active: true }));
});

test("students can read telemetry but vehicle registry and registration keys stay private", async () => {
  await environment.withSecurityRulesDisabled(async (context) => {
    await setDoc(doc(context.firestore(), "shuttles", "shuttle-a"), {
      vehicleNumber: "TN 37 BT 1190",
      isActive: true,
      assignedDriverUid: "driver-a",
    });
    await setDoc(doc(context.firestore(), "vehicleRegistrationKeys", "TN37BT1190"), {
      shuttleId: "shuttle-a",
    });
  });
  await setServerValue("shuttles/shuttle-a", {
    latitude: 12.9692,
    longitude: 79.1559,
    updatedAtMillis: Date.now(),
  });

  const student = environment.authenticatedContext("student-a", { role: "student" });
  assert.equal((await get(ref(student.database(DATABASE_URL), "shuttles/shuttle-a"))).exists(), true);
  await assertFails(getDoc(doc(student.firestore(), "shuttles", "shuttle-a")));
  await assertFails(getDoc(doc(student.firestore(), "vehicleRegistrationKeys", "TN37BT1190")));
});

test("admins can read registry records but all client registry and key writes remain denied", async () => {
  await environment.withSecurityRulesDisabled(async (context) => {
    await setDoc(doc(context.firestore(), "shuttles", "shuttle-a"), {
      vehicleNumber: "TN 37 BT 1190",
      isActive: true,
      assignedDriverUid: null,
    });
  });
  const admin = environment.authenticatedContext("admin-a", { role: "admin" });
  const vehicleRef = doc(admin.firestore(), "shuttles", "shuttle-a");
  const keyRef = doc(admin.firestore(), "vehicleRegistrationKeys", "TN37BT1190");

  assert.equal((await assertSucceeds(getDoc(vehicleRef))).exists(), true);
  await assertFails(setDoc(vehicleRef, { vehicleNumber: "TN 37 BT 1190", isActive: false }));
  await assertFails(getDoc(keyRef));
  await assertFails(setDoc(keyRef, { shuttleId: "shuttle-a" }));
});
