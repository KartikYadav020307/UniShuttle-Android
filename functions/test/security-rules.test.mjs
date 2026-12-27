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
import { deleteDoc, doc, getDoc, serverTimestamp, setDoc, updateDoc } from "firebase/firestore";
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
  const unauthenticated = environment.unauthenticatedContext();
  assert.equal((await assertSucceeds(get(ref(student.database(DATABASE_URL), "shuttles")))).exists(), true);
  assert.equal((await get(ref(student.database(DATABASE_URL), "shuttles/shuttle-a"))).exists(), true);
  await assertFails(get(ref(unauthenticated.database(DATABASE_URL), "shuttles")));
  await assertFails(get(ref(unauthenticated.database(DATABASE_URL), "shuttles/shuttle-a")));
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

test("student self-registration allows only lowercase student role without shuttleId", async () => {
  const student = environment.authenticatedContext("student-new");
  const studentRef = doc(student.firestore(), "users", "student-new");

  await assertSucceeds(setDoc(studentRef, {
    uid: "student-new",
    email: "student-new@example.test",
    displayName: "New Student",
    photoUrl: "https://example.test/photo.png",
    role: "student",
    createdAt: serverTimestamp(),
  }));

  for (const [id, payload] of [
    ["student-driver", { uid: "student-driver", email: "d@example.test", displayName: "D", role: "driver" }],
    ["student-admin", { uid: "student-admin", email: "a@example.test", displayName: "A", role: "admin" }],
    ["student-upper", { uid: "student-upper", email: "u@example.test", displayName: "U", role: "STUDENT" }],
    ["student-shuttle", { uid: "student-shuttle", email: "s@example.test", displayName: "S", role: "student", shuttleId: "shuttle-1" }],
  ]) {
    const ctx = environment.authenticatedContext(id);
    await assertFails(setDoc(doc(ctx.firestore(), "users", id), payload));
  }
});

test("owners can update only displayName and photoUrl; protected fields are denied for all clients", async () => {
  await environment.withSecurityRulesDisabled(async (context) => {
    const db = context.firestore();
    await setDoc(doc(db, "users", "student-a"), {
      uid: "student-a",
      email: "student-a@example.test",
      displayName: "Student A",
      photoUrl: "",
      role: "student",
      createdAt: serverTimestamp(),
    });
    await setDoc(doc(db, "users", "driver-a"), {
      uid: "driver-a",
      email: "driver-a@example.test",
      displayName: "Driver A",
      photoUrl: "",
      role: "driver",
      shuttleId: "shuttle-a",
      createdAt: serverTimestamp(),
    });
    await setDoc(doc(db, "users", "admin-a"), {
      uid: "admin-a",
      email: "admin-a@example.test",
      displayName: "Admin A",
      photoUrl: "",
      role: "admin",
      createdAt: serverTimestamp(),
    });
  });

  const student = environment.authenticatedContext("student-a");
  const studentRef = doc(student.firestore(), "users", "student-a");
  await assertSucceeds(updateDoc(studentRef, {
    displayName: "Updated Student",
    photoUrl: "https://example.test/avatar.png",
  }));

  for (const [uid, claims, attemptedRole] of [
    ["student-a", {}, "admin"],
    ["driver-a", { role: "driver", shuttleId: "shuttle-a" }, "admin"],
    ["admin-a", { role: "admin", admin: true }, "student"],
  ]) {
    const ctx = environment.authenticatedContext(uid, claims);
    const refDoc = doc(ctx.firestore(), "users", uid);
    for (const patch of [
      { role: attemptedRole },
      { shuttleId: "shuttle-x" },
      { uid: "other-uid" },
      { email: "changed@example.test" },
      { createdAt: serverTimestamp() },
    ]) {
      await assertFails(updateDoc(refDoc, patch));
    }
  }
});

test("admin and driver clients cannot create, modify protected fields, or delete user profiles", async () => {
  await environment.withSecurityRulesDisabled(async (context) => {
    const db = context.firestore();
    await setDoc(doc(db, "users", "target-user"), {
      uid: "target-user",
      email: "target@example.test",
      displayName: "Target User",
      photoUrl: "",
      role: "student",
    });
  });

  const admin = environment.authenticatedContext("admin-a", { role: "admin", admin: true });
  const driver = environment.authenticatedContext("driver-a", { role: "driver", shuttleId: "shuttle-a" });

  // Admin client cannot create, update, or delete another user's profile
  await assertFails(setDoc(doc(admin.firestore(), "users", "new-by-admin"), {
    uid: "new-by-admin",
    email: "new@example.test",
    displayName: "Created By Admin",
    role: "driver",
  }));
  await assertFails(updateDoc(doc(admin.firestore(), "users", "target-user"), { role: "driver" }));
  await assertFails(updateDoc(doc(admin.firestore(), "users", "target-user"), { shuttleId: "shuttle-a" }));
  await assertFails(updateDoc(doc(admin.firestore(), "users", "target-user"), { displayName: "Admin Edit" }));
  await assertFails(deleteDoc(doc(admin.firestore(), "users", "target-user")));

  // Driver client cannot create another user, update another user, or delete any user
  await assertFails(setDoc(doc(driver.firestore(), "users", "new-by-driver"), {
    uid: "new-by-driver",
    email: "d2@example.test",
    displayName: "Created By Driver",
    role: "student",
  }));
  await assertFails(updateDoc(doc(driver.firestore(), "users", "target-user"), { role: "driver" }));
  await assertFails(deleteDoc(doc(driver.firestore(), "users", "target-user")));
  await assertFails(deleteDoc(doc(driver.firestore(), "users", "driver-a")));
});

test("legacy Firestore admin role without custom claim does not grant admin read access", async () => {
  await environment.withSecurityRulesDisabled(async (context) => {
    const db = context.firestore();
    await setDoc(doc(db, "users", "spoofed-admin"), {
      uid: "spoofed-admin",
      email: "spoofed@example.test",
      displayName: "Legacy Admin Doc",
      role: "admin",
    });
    await setDoc(doc(db, "shuttles", "shuttle-a"), {
      vehicleNumber: "TN 37 BT 1190",
      isActive: true,
      assignedDriverUid: null,
    });
  });

  const noClaimAdmin = environment.authenticatedContext("spoofed-admin");
  await assertFails(getDoc(doc(noClaimAdmin.firestore(), "shuttles", "shuttle-a")));
});
