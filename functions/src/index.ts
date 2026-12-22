import { randomUUID } from "node:crypto";
import * as admin from "firebase-admin";
import { FieldValue } from "firebase-admin/firestore";
import { onValueWritten } from "firebase-functions/v2/database";
import { logger } from "firebase-functions/v2";
import { HttpsError, onCall, type CallableRequest } from "firebase-functions/v2/https";

if (process.env.GCLOUD_PROJECT === "demo-unishuttle") {
  admin.initializeApp({
    projectId: "demo-unishuttle",
    databaseURL: "https://demo-unishuttle-default-rtdb.firebaseio.com",
  });
} else {
  admin.initializeApp();
}

const firestore = admin.firestore();
const messaging = admin.messaging();
const realtimeDatabase = admin.database();

const VEHICLES = "shuttles";
const REGISTRATION_KEYS = "vehicleRegistrationKeys";
const USERS = "users";
const ASSIGNMENTS = "driverAssignments";
const TELEMETRY_FIELDS = ["latitude", "longitude", "heading", "updatedAtMillis"] as const;

type CallablePayload = Record<string, unknown>;

function callableData(request: CallableRequest<unknown>): CallablePayload {
  return request.data && typeof request.data === "object"
    ? request.data as CallablePayload
    : {};
}

async function requireAdmin(request: CallableRequest<unknown>): Promise<string> {
  const uid = request.auth?.uid;
  if (!uid) throw new HttpsError("unauthenticated", "Sign in with an administrator account.");
  const profile = await firestore.collection(USERS).doc(uid).get();
  if (String(profile.get("role") ?? "").toLowerCase() !== "admin") {
    throw new HttpsError("permission-denied", "Administrator access is required.");
  }
  return uid;
}

function normalizeVehicleNumber(value: unknown): { display: string; key: string } {
  if (typeof value !== "string") {
    throw new HttpsError("invalid-argument", "Enter a vehicle registration number.");
  }
  const display = value.trim().replace(/\s+/g, " ").toUpperCase();
  const key = display.replace(/[\s-]/g, "");
  const standardRegistration = /^[A-Z]{2}\d{1,2}[A-Z]{0,3}\d{1,4}$/;
  const bharatRegistration = /^\d{2}BH\d{4}[A-Z]{1,2}$/;
  if (key.length < 6 || key.length > 12 || !(standardRegistration.test(key) || bharatRegistration.test(key))) {
    throw new HttpsError("invalid-argument", "Enter a valid Indian vehicle registration number.");
  }
  return { display, key };
}

function normalizeEmail(value: unknown): string {
  if (typeof value !== "string") {
    throw new HttpsError("invalid-argument", "Enter the driver's existing account email.");
  }
  const email = value.trim().toLowerCase();
  if (!/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(email)) {
    throw new HttpsError("invalid-argument", "Enter a valid email address.");
  }
  return email;
}

function isAuthUserNotFound(error: unknown): boolean {
  return typeof error === "object" && error !== null && "code" in error &&
    (error as { code?: unknown }).code === "auth/user-not-found";
}

async function getAuthUserOrNull(uid: string): Promise<admin.auth.UserRecord | null> {
  try {
    return await admin.auth().getUser(uid);
  } catch (error) {
    if (isAuthUserNotFound(error)) return null;
    throw error;
  }
}

async function clearDriverClaimsSafely(
  uid: string,
  authUser: admin.auth.UserRecord | null,
): Promise<void> {
  if (!authUser) {
    logger.warn("Auth user not found while revoking driver claims; guard remains disabled", { uid });
    return;
  }
  try {
    await admin.auth().setCustomUserClaims(uid, withoutDriverAssignment(authUser.customClaims ?? {}));
  } catch (error) {
    if (isAuthUserNotFound(error)) {
      logger.warn("Auth user disappeared before driver claims could be revoked", { uid });
      return;
    }
    throw error;
  }
}

async function disableAssignmentGuard(
  uid: string,
  shuttleId: string,
  operationId: string,
  expectedMinSequence?: number,
): Promise<number> {
  const guardRef = realtimeDatabase.ref(ASSIGNMENTS + "/" + uid);
  let assignedSequence = 0;
  const result = await guardRef.transaction((current: { sequence?: number } | null) => {
    const currentSeq = typeof current?.sequence === "number" ? current.sequence : 0;
    if (expectedMinSequence !== undefined && currentSeq > expectedMinSequence) {
      return;
    }
    assignedSequence = currentSeq + 1;
    return {
      shuttleId,
      active: false,
      operationId,
      sequence: assignedSequence,
      updatedAtMillis: Date.now(),
    };
  });
  if (!result.committed) {
    throw new HttpsError("aborted", "A newer assignment operation superseded this request. Refresh and retry.");
  }
  return assignedSequence;
}

async function activateAssignmentGuard(uid: string, shuttleId: string, operationId: string): Promise<void> {
  const [profile, vehicle, authUser] = await Promise.all([
    firestore.collection(USERS).doc(uid).get(),
    firestore.collection(VEHICLES).doc(shuttleId).get(),
    admin.auth().getUser(uid),
  ]);
  const claims = authUser.customClaims ?? {};
  if (
    String(profile.get("role") ?? "").toLowerCase() !== "driver" ||
    profile.get("shuttleId") !== shuttleId ||
    vehicle.get("isActive") !== true ||
    vehicle.get("assignedDriverUid") !== uid ||
    claims.role !== "driver" ||
    claims.shuttleId !== shuttleId
  ) {
    throw new HttpsError("failed-precondition", "The current driver assignment could not be verified.");
  }

  const guardRef = realtimeDatabase.ref(ASSIGNMENTS + "/" + uid);
  let resolveInitialGuard: ((snapshot: admin.database.DataSnapshot) => void) | undefined;
  let rejectInitialGuard: ((error: Error) => void) | undefined;
  const initialGuardValue = new Promise<admin.database.DataSnapshot>((resolve, reject) => {
    resolveInitialGuard = resolve;
    rejectInitialGuard = reject;
  });
  const guardListener = (snapshot: admin.database.DataSnapshot) => resolveInitialGuard?.(snapshot);
  const guardCancelListener = (error: Error) => rejectInitialGuard?.(error);
  guardRef.on("value", guardListener, guardCancelListener);
  try {
    const currentGuard = (await initialGuardValue).val() as {
      shuttleId?: string;
      active?: boolean;
      operationId?: string;
    } | null;
    if (
      !currentGuard ||
      currentGuard.operationId !== operationId ||
      currentGuard.shuttleId !== shuttleId ||
      currentGuard.active !== false
    ) {
      throw new HttpsError("aborted", "Assignment guard changed before activation. Refresh and retry.");
    }
    const result = await guardRef.transaction((current) => {
      if (
        !current ||
        current.operationId !== operationId ||
        current.shuttleId !== shuttleId ||
        current.active !== false
      ) {
        return;
      }
      return { ...current, active: true };
    });
    if (!result.committed) {
      throw new HttpsError("aborted", "Assignment guard changed during activation. Refresh and retry.");
    }
  } finally {
    guardRef.off("value", guardListener);
  }
}

async function clearTelemetry(shuttleId: string): Promise<void> {
  await realtimeDatabase.ref(VEHICLES + "/" + shuttleId).update(
    Object.fromEntries(TELEMETRY_FIELDS.map((field) => [field, null])),
  );
}

function withoutDriverAssignment(existing: Record<string, any>): Record<string, any> {
  const claims: Record<string, any> = { ...existing, role: "driver" };
  delete claims.shuttleId;
  delete claims.admin;
  return claims;
}

function withDriverAssignment(existing: Record<string, any>, shuttleId: string): Record<string, any> {
  const claims: Record<string, any> = { ...existing, role: "driver", shuttleId };
  delete claims.admin;
  return claims;
}

async function profileForDriver(email: string): Promise<{
  uid: string;
  user: admin.auth.UserRecord;
  ref: FirebaseFirestore.DocumentReference;
  baseData: FirebaseFirestore.DocumentData;
}> {
  let user: admin.auth.UserRecord;
  try {
    user = await admin.auth().getUserByEmail(email);
  } catch {
    throw new HttpsError("not-found", "No existing Firebase account uses that email.");
  }
  if (!user.emailVerified) {
    throw new HttpsError("failed-precondition", "The driver's account email must be verified.");
  }
  const ref = firestore.collection(USERS).doc(user.uid);
  const snapshot = await ref.get();
  const baseData = snapshot.data() ?? {};
  if (String(baseData.role ?? "student").toLowerCase() === "admin") {
    throw new HttpsError("failed-precondition", "Administrator accounts cannot be assigned as drivers.");
  }
  return { uid: user.uid, user, ref, baseData };
}

function profileWithoutShuttle(
  profile: FirebaseFirestore.DocumentData | undefined,
  uid: string,
  email: string,
): FirebaseFirestore.DocumentData {
  const result: FirebaseFirestore.DocumentData = { ...(profile ?? {}), uid, email, role: "driver" };
  result.shuttleId = FieldValue.delete();
  if (!result.createdAt) result.createdAt = FieldValue.serverTimestamp();
  return result;
}

export const registerVehicle = onCall({ region: "us-central1" }, async (request) => {
  const adminUid = await requireAdmin(request);
  const { display, key } = normalizeVehicleNumber(callableData(request).vehicleNumber);
  const vehicleRef = firestore.collection(VEHICLES).doc();
  const keyRef = firestore.collection(REGISTRATION_KEYS).doc(key);
  try {
    await firestore.runTransaction(async (transaction) => {
      const existing = await transaction.get(keyRef);
      if (existing.exists) {
        throw new HttpsError("already-exists", "A vehicle with that registration is already registered.");
      }
      const now = FieldValue.serverTimestamp();
      transaction.create(vehicleRef, {
        vehicleNumber: display,
        normalizedVehicleNumber: key,
        isActive: true,
        assignedDriverUid: null,
        createdAt: now,
        updatedAt: now,
      });
      transaction.create(keyRef, { shuttleId: vehicleRef.id, createdAt: now });
    });
  } catch (error) {
    if (error instanceof HttpsError) throw error;
    logger.error("Vehicle registration failed", {
      adminUid,
      reason: error instanceof Error ? error.message : String(error),
    });
    throw new HttpsError("internal", "Vehicle registration could not be completed.");
  }
  logger.info("Admin registered a shuttle", { adminUid, shuttleId: vehicleRef.id });
  return { shuttleId: vehicleRef.id, vehicleNumber: display };
});

export const listVehicles = onCall({ region: "us-central1" }, async (request) => {
  await requireAdmin(request);
  const snapshot = await firestore.collection(VEHICLES).orderBy("createdAt", "desc").get();
  return {
    vehicles: snapshot.docs.map((doc) => ({
      shuttleId: doc.id,
      vehicleNumber: doc.get("vehicleNumber"),
      isActive: doc.get("isActive") === true,
      assignedDriverUid: typeof doc.get("assignedDriverUid") === "string" ? doc.get("assignedDriverUid") : null,
    })),
  };
});

export const assignDriver = onCall({ region: "us-central1" }, async (request) => {
  const adminUid = await requireAdmin(request);
  const data = callableData(request);
  const email = normalizeEmail(data.email);
  const shuttleId = typeof data.shuttleId === "string" ? data.shuttleId.trim() : "";
  if (!shuttleId) throw new HttpsError("invalid-argument", "Select a registered vehicle.");

  const driver = await profileForDriver(email);
  const vehicleRef = firestore.collection(VEHICLES).doc(shuttleId);
  const initialVehicle = await vehicleRef.get();
  if (!initialVehicle.exists || initialVehicle.get("isActive") !== true) {
    throw new HttpsError("failed-precondition", "Select an active registered vehicle.");
  }
  const initialVehicleDriver = typeof initialVehicle.get("assignedDriverUid") === "string"
    ? initialVehicle.get("assignedDriverUid") as string
    : null;
  const displacedUid = initialVehicleDriver && initialVehicleDriver !== driver.uid
    ? initialVehicleDriver
    : null;
  // A student may have created their own profile with a legacy shuttleId
  // field. Only a trusted DRIVER profile represents an assignment to unwind.
  const oldShuttleId = String(driver.baseData.role ?? "").toLowerCase() === "driver" &&
    typeof driver.baseData.shuttleId === "string"
    ? driver.baseData.shuttleId
    : "";
  const previousShuttleId = oldShuttleId && oldShuttleId !== shuttleId ? oldShuttleId : null;
  const needsConfirmation = displacedUid !== null || previousShuttleId !== null;
  const oldVehicleRef = previousShuttleId
    ? firestore.collection(VEHICLES).doc(previousShuttleId)
    : null;
  const displacedUserRef = displacedUid ? firestore.collection(USERS).doc(displacedUid) : null;

  if (needsConfirmation && data.confirmReassignment !== true) {
    const [displacedAuthPreview, oldVehiclePreview] = await Promise.all([
      displacedUid ? getAuthUserOrNull(displacedUid) : Promise.resolve(null),
      oldVehicleRef ? oldVehicleRef.get() : Promise.resolve(null),
    ]);
    const previousVehicleNumber = oldVehiclePreview?.exists &&
      typeof oldVehiclePreview.get("vehicleNumber") === "string"
      ? oldVehiclePreview.get("vehicleNumber") as string
      : null;
    throw new HttpsError(
      "failed-precondition",
      "Confirm reassignment before changing existing driver or vehicle assignments.",
      {
        code: "REASSIGNMENT_CONFIRMATION_REQUIRED",
        displacedDriverUid: displacedUid,
        displacedDriverEmail: displacedAuthPreview?.email ?? null,
        previousShuttleId,
        previousVehicleNumber,
      },
    );
  }

  const expectedDisplacedDriverUid = data.confirmReassignment === true
    ? (typeof data.expectedDisplacedDriverUid === "string" && data.expectedDisplacedDriverUid.trim()
      ? data.expectedDisplacedDriverUid.trim()
      : null)
    : null;
  const expectedPreviousShuttleId = data.confirmReassignment === true
    ? (typeof data.expectedPreviousShuttleId === "string" && data.expectedPreviousShuttleId.trim()
      ? data.expectedPreviousShuttleId.trim()
      : null)
    : null;

  if (
    needsConfirmation &&
    (displacedUid !== expectedDisplacedDriverUid || previousShuttleId !== expectedPreviousShuttleId)
  ) {
    throw new HttpsError("aborted", "Assignments changed before confirmation. Refresh and retry.");
  }

  const operationId = randomUUID();
  const displacedOperationId = displacedUid ? randomUUID() : null;

  try {
    await disableAssignmentGuard(driver.uid, oldShuttleId || shuttleId, operationId);
    if (displacedUid && displacedOperationId) {
      await disableAssignmentGuard(displacedUid, shuttleId, displacedOperationId);
    }
    await Promise.all(
      [...new Set([shuttleId, ...(previousShuttleId ? [previousShuttleId] : [])])]
        .map(clearTelemetry),
    );

    const displacedAuthUser = displacedUid ? await getAuthUserOrNull(displacedUid) : null;
    await firestore.runTransaction(async (transaction) => {
      const [vehicle, newDriverProfile, oldVehicle, displacedProfile] = await Promise.all([
        transaction.get(vehicleRef),
        transaction.get(driver.ref),
        oldVehicleRef ? transaction.get(oldVehicleRef) : Promise.resolve(null),
        displacedUserRef ? transaction.get(displacedUserRef) : Promise.resolve(null),
      ]);

      if (!vehicle.exists || vehicle.get("isActive") !== true) {
        throw new HttpsError("failed-precondition", "Vehicle is no longer active.");
      }
      const liveVehicleDriver = typeof vehicle.get("assignedDriverUid") === "string"
        ? vehicle.get("assignedDriverUid") as string
        : null;
      if (liveVehicleDriver !== initialVehicleDriver) {
        throw new HttpsError("aborted", "Vehicle assignment changed. Refresh and retry.");
      }
      const currentRole = String(newDriverProfile.get("role") ?? "").toLowerCase();
      const currentShuttleId = currentRole === "driver" && typeof newDriverProfile.get("shuttleId") === "string"
        ? newDriverProfile.get("shuttleId") as string
        : "";
      if (currentShuttleId !== oldShuttleId) {
        throw new HttpsError("aborted", "Driver assignment changed. Refresh and retry.");
      }
      const liveDisplacedUid = liveVehicleDriver && liveVehicleDriver !== driver.uid ? liveVehicleDriver : null;
      const livePreviousShuttleId = currentShuttleId && currentShuttleId !== shuttleId ? currentShuttleId : null;
      if (
        needsConfirmation &&
        (liveDisplacedUid !== expectedDisplacedDriverUid || livePreviousShuttleId !== expectedPreviousShuttleId)
      ) {
        throw new HttpsError("aborted", "Assignments changed before confirmation. Refresh and retry.");
      }
      if (oldVehicleRef && (!oldVehicle?.exists || oldVehicle.get("assignedDriverUid") !== driver.uid)) {
        throw new HttpsError("failed-precondition", "The driver's current vehicle assignment is inconsistent.");
      }
      if (
        displacedProfile?.exists &&
        typeof displacedProfile.get("shuttleId") === "string" &&
        displacedProfile.get("shuttleId") !== shuttleId
      ) {
        throw new HttpsError("failed-precondition", "The vehicle's current driver assignment is inconsistent.");
      }

      if (oldVehicleRef && oldVehicle?.exists) {
        transaction.update(oldVehicleRef, {
          assignedDriverUid: null,
          updatedAt: FieldValue.serverTimestamp(),
        });
      }
      if (displacedUid && displacedUserRef) {
        transaction.set(
          displacedUserRef,
          profileWithoutShuttle(displacedProfile?.data(), displacedUid, displacedAuthUser?.email ?? ""),
          { merge: true },
        );
      }

      const newProfileData = newDriverProfile.data() ?? {};
      transaction.set(driver.ref, {
        ...newProfileData,
        uid: driver.uid,
        email: driver.user.email ?? email,
        displayName: typeof newProfileData.displayName === "string" ? newProfileData.displayName : driver.user.displayName ?? "",
        photoUrl: typeof newProfileData.photoUrl === "string" ? newProfileData.photoUrl : driver.user.photoURL ?? "",
        role: "driver",
        shuttleId,
        ...(newProfileData.createdAt ? {} : { createdAt: FieldValue.serverTimestamp() }),
      }, { merge: true });
      transaction.update(vehicleRef, {
        assignedDriverUid: driver.uid,
        updatedAt: FieldValue.serverTimestamp(),
      });
    });

    if (displacedUid) {
      await clearDriverClaimsSafely(displacedUid, displacedAuthUser);
    }
    const currentAuth = await admin.auth().getUser(driver.uid);
    await admin.auth().setCustomUserClaims(
      driver.uid,
      withDriverAssignment(currentAuth.customClaims ?? {}, shuttleId),
    );
    await activateAssignmentGuard(driver.uid, shuttleId, operationId);
  } catch (error) {
    logger.error("Driver assignment did not complete; affected guards remain disabled", {
      adminUid,
      driverUid: driver.uid,
      shuttleId,
      error,
    });
    if (error instanceof HttpsError) throw error;
    throw new HttpsError("internal", "Assignment could not be completed safely. Retry or contact support.");
  }

  logger.info("Admin assigned driver to shuttle", { adminUid, driverUid: driver.uid, shuttleId });
  return { success: true, shuttleId };
});

export const unassignDriver = onCall({ region: "us-central1" }, async (request) => {
  await requireAdmin(request);
  const shuttleId = typeof callableData(request).shuttleId === "string"
    ? String(callableData(request).shuttleId).trim()
    : "";
  if (!shuttleId) throw new HttpsError("invalid-argument", "Select a registered vehicle.");

  const vehicleRef = firestore.collection(VEHICLES).doc(shuttleId);
  const initialVehicle = await vehicleRef.get();
  if (!initialVehicle.exists) throw new HttpsError("not-found", "Vehicle not found.");
  const uid = typeof initialVehicle.get("assignedDriverUid") === "string"
    ? initialVehicle.get("assignedDriverUid") as string
    : null;
  if (!uid) return { success: true };

  const operationId = randomUUID();
  const userRef = firestore.collection(USERS).doc(uid);
  try {
    // Guard-first revocation: disable RTDB guard and clear telemetry BEFORE any Auth lookup.
    await disableAssignmentGuard(uid, shuttleId, operationId);
    await clearTelemetry(shuttleId);
    const authUser = await getAuthUserOrNull(uid);
    await firestore.runTransaction(async (transaction) => {
      const [vehicle, user] = await Promise.all([
        transaction.get(vehicleRef),
        transaction.get(userRef),
      ]);
      if (!vehicle.exists || vehicle.get("assignedDriverUid") !== uid) {
        throw new HttpsError("aborted", "Vehicle assignment changed. Refresh and retry.");
      }
      const profileShuttle = user.get("shuttleId");
      if (typeof profileShuttle === "string" && profileShuttle !== shuttleId) {
        throw new HttpsError("failed-precondition", "The driver's current assignment is inconsistent.");
      }

      transaction.update(vehicleRef, {
        assignedDriverUid: null,
        updatedAt: FieldValue.serverTimestamp(),
      });
      transaction.set(
        userRef,
        profileWithoutShuttle(user.data(), uid, authUser?.email ?? ""),
        { merge: true },
      );
    });
    await clearDriverClaimsSafely(uid, authUser);
  } catch (error) {
    logger.error("Driver unassignment did not complete; guard remains disabled", { uid, shuttleId, error });
    if (error instanceof HttpsError) throw error;
    throw new HttpsError("internal", "Unassignment could not be completed safely. Retry or contact support.");
  }
  return { success: true };
});

export const setVehicleActive = onCall({ region: "us-central1" }, async (request) => {
  await requireAdmin(request);
  const data = callableData(request);
  const shuttleId = typeof data.shuttleId === "string" ? data.shuttleId.trim() : "";
  if (!shuttleId || typeof data.isActive !== "boolean") {
    throw new HttpsError("invalid-argument", "Vehicle and active status are required.");
  }

  const vehicleRef = firestore.collection(VEHICLES).doc(shuttleId);
  const initialVehicle = await vehicleRef.get();
  if (!initialVehicle.exists) throw new HttpsError("not-found", "Vehicle not found.");
  if (data.isActive) {
    await firestore.runTransaction(async (transaction) => {
      const vehicle = await transaction.get(vehicleRef);
      if (!vehicle.exists) throw new HttpsError("not-found", "Vehicle not found.");
      if (vehicle.get("assignedDriverUid")) {
        throw new HttpsError("failed-precondition", "Unassign the driver before reactivating this vehicle.");
      }
      transaction.update(vehicleRef, {
        isActive: true,
        updatedAt: FieldValue.serverTimestamp(),
      });
    });
    return { success: true };
  }

  const uid = typeof initialVehicle.get("assignedDriverUid") === "string"
    ? initialVehicle.get("assignedDriverUid") as string
    : null;
  const operationId = uid ? randomUUID() : null;
  const userRef = uid ? firestore.collection(USERS).doc(uid) : null;

  try {
    // Guard-first revocation: disable RTDB guard and clear telemetry BEFORE any Auth lookup.
    if (uid && operationId) await disableAssignmentGuard(uid, shuttleId, operationId);
    await clearTelemetry(shuttleId);
    const authUser = uid ? await getAuthUserOrNull(uid) : null;
    await firestore.runTransaction(async (transaction) => {
      const [vehicle, user] = await Promise.all([
        transaction.get(vehicleRef),
        userRef ? transaction.get(userRef) : Promise.resolve(null),
      ]);
      if (!vehicle.exists) throw new HttpsError("not-found", "Vehicle not found.");
      const currentUid = typeof vehicle.get("assignedDriverUid") === "string"
        ? vehicle.get("assignedDriverUid") as string
        : null;
      if (currentUid !== uid) {
        throw new HttpsError("aborted", "Vehicle assignment changed. Retry deactivation.");
      }
      if (user?.exists) {
        const profileShuttle = user.get("shuttleId");
        if (typeof profileShuttle === "string" && profileShuttle !== shuttleId) {
          throw new HttpsError("failed-precondition", "The driver's current assignment is inconsistent.");
        }
      }

      transaction.update(vehicleRef, {
        isActive: false,
        assignedDriverUid: null,
        updatedAt: FieldValue.serverTimestamp(),
      });
      if (uid && userRef) {
        transaction.set(
          userRef,
          profileWithoutShuttle(user?.data(), uid, authUser?.email ?? ""),
          { merge: true },
        );
      }
    });
    if (uid) {
      await clearDriverClaimsSafely(uid, authUser);
    }
  } catch (error) {
    logger.error("Vehicle deactivation did not complete; guard remains disabled", { uid, shuttleId, error });
    if (error instanceof HttpsError) throw error;
    throw new HttpsError("internal", "Vehicle deactivation could not be completed safely. Retry or contact support.");
  }
  return { success: true };
});

export const validateMyDriverAssignment = onCall({ region: "us-central1" }, async (request) => {
  const uid = request.auth?.uid;
  if (!uid) throw new HttpsError("unauthenticated", "Sign in to validate your driver assignment.");
  const requestClaims = request.auth?.token;
  const profile = await firestore.collection(USERS).doc(uid).get();
  const shuttleId = profile.get("shuttleId");
  if (String(profile.get("role") ?? "").toLowerCase() !== "driver" || typeof shuttleId !== "string" || !shuttleId) {
    throw new HttpsError("failed-precondition", "No active driver assignment is available.");
  }
  if (
    requestClaims?.role !== "driver" ||
    requestClaims.shuttleId !== shuttleId
  ) {
    throw new HttpsError("failed-precondition", "Refresh your sign-in to update your driver assignment.");
  }

  const [vehicle, guard, authUser] = await Promise.all([
    firestore.collection(VEHICLES).doc(shuttleId).get(),
    realtimeDatabase.ref(ASSIGNMENTS + "/" + uid).get(),
    admin.auth().getUser(uid),
  ]);
  const claims = authUser.customClaims ?? {};
  const guardValue = guard.val() as { shuttleId?: string; active?: boolean } | null;
  if (
    claims.role !== "driver" ||
    claims.shuttleId !== shuttleId ||
    !vehicle.exists ||
    vehicle.get("isActive") !== true ||
    vehicle.get("assignedDriverUid") !== uid ||
    guardValue?.active !== true ||
    guardValue.shuttleId !== shuttleId
  ) {
    throw new HttpsError("failed-precondition", "Your vehicle assignment is inactive. Contact an administrator.");
  }
  return { shuttleId };
});

// ── Distance thresholds (meters) mapped to alert minutes ──
// These approximate how far a shuttle might be at campus speeds (≈15–20 km/h).
const THRESHOLD_MAP: Record<number, number> = {
  10: 2500, // 10 min → ~2.5 km
  5: 1200,  // 5 min  → ~1.2 km
  2: 500,   // 2 min  → ~500 m
};

interface ShuttleData {
  latitude?: number;
  longitude?: number;
  heading?: number;
  updatedAtMillis?: number;
}

interface SeatData {
  availableSeats?: number;
  totalSeats?: number;
}

interface StopDoc {
  name?: string;
  latitude?: number;
  longitude?: number;
  order?: number;
}

/**
 * Triggers every time a shuttle's location is written to RTDB at
 * `shuttles/{shuttleId}`. For each stop within a threshold distance,
 * sends an FCM push to the matching topic.
 */
export const onShuttleLocationUpdate = onValueWritten(
  {
    ref: "shuttles/{shuttleId}",
    region: "us-central1",
  },
  async (event) => {
    const shuttleId = event.params.shuttleId;
    if (process.env.GCLOUD_PROJECT === "demo-unishuttle") {
      logger.info("Demo emulator project: skipping external FCM delivery.");
      return;
    }
    const data = event.data.after.val() as ShuttleData | null;

    if (!data?.latitude || !data?.longitude) {
      logger.warn(`Shuttle ${shuttleId}: missing lat/lng, skipping.`);
      return;
    }

    const shuttleLat = data.latitude;
    const shuttleLng = data.longitude;

    // 1. Read all stops from Firestore
    const stopsSnapshot = await firestore.collection("stops").get();
    if (stopsSnapshot.empty) {
      logger.info("No stops in Firestore, skipping.");
      return;
    }

    // 2. Read seat availability for this shuttle
    let seatText = "";
    try {
      const seatDoc = await firestore
        .collection("seatAvailability")
        .doc(shuttleId)
        .get();
      if (seatDoc.exists) {
        const seatData = seatDoc.data() as SeatData;
        const available = seatData.availableSeats ?? 0;
        seatText = `${available} seat${available !== 1 ? "s" : ""} left`;
      }
    } catch (err) {
      logger.warn(`Could not read seat availability for ${shuttleId}`, err);
    }

    // 3. For each stop, check distance and send notifications
    const sendPromises: Promise<string>[] = [];

    for (const stopDoc of stopsSnapshot.docs) {
      const stop = stopDoc.data() as StopDoc;
      if (!stop.latitude || !stop.longitude) continue;

      const distanceMeters = haversineDistance(
        shuttleLat,
        shuttleLng,
        stop.latitude,
        stop.longitude
      );

      const stopName = stop.name || stopDoc.id;
      const stopId = stopDoc.id;

      // Check each threshold
      for (const [minutes, thresholdMeters] of Object.entries(THRESHOLD_MAP)) {
        if (distanceMeters <= thresholdMeters) {
          const topic = `stop_${stopId}_${minutes}min`;
          const title = `🚐 Shuttle approaching ${stopName}`;
          const body = seatText
            ? `Shuttle ${shuttleId} is ~${minutes} min away – ${seatText}`
            : `Shuttle ${shuttleId} is ~${minutes} min away`;

          logger.info(
            `Sending to topic "${topic}": ${body} (distance: ${Math.round(distanceMeters)}m)`
          );

          const promise = messaging
            .send({
              topic,
              notification: { title, body },
              data: {
                type: "SHUTTLE_ARRIVAL",
                shuttleId,
                stopId,
                stopName,
                minutesAway: String(minutes),
              },
              android: {
                priority: "high",
                notification: {
                  channelId: "shuttle_alerts",
                  sound: "default",
                },
              },
            })
            .catch((err) => {
              logger.error(`Failed to send to topic "${topic}"`, err);
              return "";
            });

          sendPromises.push(promise);
        }
      }
    }

    const results = await Promise.all(sendPromises);
    const sent = results.filter((r) => r !== "").length;
    if (sent > 0) {
      logger.info(`Sent ${sent} notification(s) for shuttle ${shuttleId}.`);
    }
  }
);

/**
 * Calculates the distance in meters between two lat/lng pairs
 * using the Haversine formula.
 */
function haversineDistance(
  lat1: number,
  lng1: number,
  lat2: number,
  lng2: number
): number {
  const R = 6_371_000; // Earth radius in meters
  const toRad = (deg: number) => (deg * Math.PI) / 180;

  const dLat = toRad(lat2 - lat1);
  const dLng = toRad(lng2 - lng1);

  const a =
    Math.sin(dLat / 2) ** 2 +
    Math.cos(toRad(lat1)) * Math.cos(toRad(lat2)) * Math.sin(dLng / 2) ** 2;

  const c = 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a));

  return R * c;
}
