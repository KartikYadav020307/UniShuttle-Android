import { randomUUID } from "node:crypto";
import type * as admin from "firebase-admin";
import { FieldValue } from "firebase-admin/firestore";
import type { BackendServices } from "./firebase";

const VEHICLES = "shuttles";
const REGISTRATION_KEYS = "vehicleRegistrationKeys";
const USERS = "users";
const ASSIGNMENTS = "driverAssignments";
const TELEMETRY_FIELDS = ["latitude", "longitude", "heading", "updatedAtMillis"] as const;

export const THRESHOLD_MAP: Record<number, number> = {
  10: 2500, // 10 min -> ~2.5 km
  5: 1200,  // 5 min  -> ~1.2 km
  2: 500,   // 2 min  -> ~500 m
};

export type ApiErrorCode =
  | "unauthenticated"
  | "permission-denied"
  | "invalid-argument"
  | "not-found"
  | "already-exists"
  | "aborted"
  | "failed-precondition"
  | "internal";

const HTTP_STATUS_MAP: Record<ApiErrorCode, number> = {
  "invalid-argument": 400,
  "failed-precondition": 400,
  unauthenticated: 401,
  "permission-denied": 403,
  "not-found": 404,
  "already-exists": 409,
  aborted: 409,
  internal: 500,
};

const WIRE_STATUS_MAP: Record<ApiErrorCode, string> = {
  "invalid-argument": "INVALID_ARGUMENT",
  "failed-precondition": "FAILED_PRECONDITION",
  unauthenticated: "UNAUTHENTICATED",
  "permission-denied": "PERMISSION_DENIED",
  "not-found": "NOT_FOUND",
  "already-exists": "ALREADY_EXISTS",
  aborted: "ABORTED",
  internal: "INTERNAL",
};

export class ApiError extends Error {
  readonly code: ApiErrorCode;
  readonly httpStatus: number;
  readonly wireStatus: string;
  readonly details?: Record<string, unknown>;

  constructor(
    code: ApiErrorCode,
    message: string,
    details?: Record<string, unknown>,
  ) {
    super(message);
    this.name = "ApiError";
    this.code = code;
    this.httpStatus = HTTP_STATUS_MAP[code];
    this.wireStatus = WIRE_STATUS_MAP[code];
    this.details = details;
  }
}

export interface AuthContext {
  uid: string;
  token: admin.auth.DecodedIdToken;
}

export type Payload = Record<string, unknown>;

export interface ShuttleData {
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

async function requireAdmin(
  authContext: AuthContext | undefined,
  services: BackendServices,
): Promise<string> {
  const uid = authContext?.uid;
  if (!uid) {
    throw new ApiError("unauthenticated", "Sign in with an administrator account.");
  }
  const profile = await services.firestore.collection(USERS).doc(uid).get();
  if (String(profile.get("role") ?? "").toLowerCase() !== "admin") {
    throw new ApiError("permission-denied", "Administrator access is required.");
  }
  return uid;
}

export function normalizeVehicleNumber(value: unknown): { display: string; key: string } {
  if (typeof value !== "string") {
    throw new ApiError("invalid-argument", "Enter a vehicle registration number.");
  }
  const display = value.trim().replace(/\s+/g, " ").toUpperCase();
  const key = display.replace(/[\s-]/g, "");
  const standardRegistration = /^[A-Z]{2}\d{1,2}[A-Z]{0,3}\d{1,4}$/;
  const bharatRegistration = /^\d{2}BH\d{4}[A-Z]{1,2}$/;
  if (
    key.length < 6 ||
    key.length > 12 ||
    !(standardRegistration.test(key) || bharatRegistration.test(key))
  ) {
    throw new ApiError("invalid-argument", "Enter a valid Indian vehicle registration number.");
  }
  return { display, key };
}

export function normalizeEmail(value: unknown): string {
  if (typeof value !== "string") {
    throw new ApiError("invalid-argument", "Enter the driver's existing account email.");
  }
  const email = value.trim().toLowerCase();
  if (!/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(email)) {
    throw new ApiError("invalid-argument", "Enter a valid email address.");
  }
  return email;
}

function isAuthUserNotFound(error: unknown): boolean {
  return (
    typeof error === "object" &&
    error !== null &&
    "code" in error &&
    (error as { code?: unknown }).code === "auth/user-not-found"
  );
}

async function getAuthUserOrNull(
  services: BackendServices,
  uid: string,
): Promise<admin.auth.UserRecord | null> {
  try {
    return await services.auth.getUser(uid);
  } catch (error) {
    if (isAuthUserNotFound(error)) return null;
    throw error;
  }
}

function withoutDriverAssignment(existing: Record<string, unknown>): Record<string, unknown> {
  const claims: Record<string, unknown> = { ...existing, role: "driver" };
  delete claims.shuttleId;
  delete claims.admin;
  return claims;
}

function withDriverAssignment(
  existing: Record<string, unknown>,
  shuttleId: string,
): Record<string, unknown> {
  const claims: Record<string, unknown> = { ...existing, role: "driver", shuttleId };
  delete claims.admin;
  return claims;
}

async function clearDriverClaimsSafely(
  services: BackendServices,
  uid: string,
  authUser: admin.auth.UserRecord | null,
): Promise<void> {
  if (!authUser) {
    console.warn("Auth user not found while revoking driver claims; guard remains disabled", { uid });
    return;
  }
  try {
    await services.auth.setCustomUserClaims(
      uid,
      withoutDriverAssignment(authUser.customClaims ?? {}),
    );
  } catch (error) {
    if (isAuthUserNotFound(error)) {
      console.warn("Auth user disappeared before driver claims could be revoked", { uid });
      return;
    }
    throw error;
  }
}

async function disableAssignmentGuard(
  services: BackendServices,
  uid: string,
  shuttleId: string,
  operationId: string,
  expectedMinSequence?: number,
): Promise<number> {
  const guardRef = services.database.ref(ASSIGNMENTS + "/" + uid);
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
    throw new ApiError(
      "aborted",
      "A newer assignment operation superseded this request. Refresh and retry.",
    );
  }
  return assignedSequence;
}

async function activateAssignmentGuard(
  services: BackendServices,
  uid: string,
  shuttleId: string,
  operationId: string,
): Promise<void> {
  const [profile, vehicle, authUser] = await Promise.all([
    services.firestore.collection(USERS).doc(uid).get(),
    services.firestore.collection(VEHICLES).doc(shuttleId).get(),
    services.auth.getUser(uid),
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
    throw new ApiError(
      "failed-precondition",
      "The current driver assignment could not be verified.",
    );
  }

  const guardRef = services.database.ref(ASSIGNMENTS + "/" + uid);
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
      throw new ApiError(
        "aborted",
        "Assignment guard changed before activation. Refresh and retry.",
      );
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
      throw new ApiError(
        "aborted",
        "Assignment guard changed during activation. Refresh and retry.",
      );
    }
  } finally {
    guardRef.off("value", guardListener);
  }
}

async function clearTelemetry(services: BackendServices, shuttleId: string): Promise<void> {
  await services.database
    .ref(VEHICLES + "/" + shuttleId)
    .update(Object.fromEntries(TELEMETRY_FIELDS.map((field) => [field, null])));
}

async function profileForDriver(
  services: BackendServices,
  email: string,
): Promise<{
  uid: string;
  user: admin.auth.UserRecord;
  ref: FirebaseFirestore.DocumentReference;
  baseData: FirebaseFirestore.DocumentData;
}> {
  let user: admin.auth.UserRecord;
  try {
    user = await services.auth.getUserByEmail(email);
  } catch {
    throw new ApiError("not-found", "No existing Firebase account uses that email.");
  }
  if (!user.emailVerified) {
    throw new ApiError("failed-precondition", "The driver's account email must be verified.");
  }
  const ref = services.firestore.collection(USERS).doc(user.uid);
  const snapshot = await ref.get();
  const baseData = snapshot.data() ?? {};
  if (String(baseData.role ?? "student").toLowerCase() === "admin") {
    throw new ApiError(
      "failed-precondition",
      "Administrator accounts cannot be assigned as drivers.",
    );
  }
  return { uid: user.uid, user, ref, baseData };
}

function profileWithoutShuttle(
  profile: FirebaseFirestore.DocumentData | undefined,
  uid: string,
  email: string,
): FirebaseFirestore.DocumentData {
  const result: FirebaseFirestore.DocumentData = {
    ...(profile ?? {}),
    uid,
    email,
    role: "driver",
  };
  result.shuttleId = FieldValue.delete();
  if (!result.createdAt) result.createdAt = FieldValue.serverTimestamp();
  return result;
}

export async function registerVehicle(
  authContext: AuthContext | undefined,
  data: Payload,
  services: BackendServices,
): Promise<{ shuttleId: string; vehicleNumber: string }> {
  const adminUid = await requireAdmin(authContext, services);
  const { display, key } = normalizeVehicleNumber(data.vehicleNumber);
  const vehicleRef = services.firestore.collection(VEHICLES).doc();
  const keyRef = services.firestore.collection(REGISTRATION_KEYS).doc(key);
  try {
    await services.firestore.runTransaction(async (transaction) => {
      const existing = await transaction.get(keyRef);
      if (existing.exists) {
        throw new ApiError(
          "already-exists",
          "A vehicle with that registration is already registered.",
        );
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
    if (error instanceof ApiError) throw error;
    console.error("Vehicle registration failed", {
      adminUid,
      reason: error instanceof Error ? error.message : String(error),
    });
    throw new ApiError("internal", "Vehicle registration could not be completed.");
  }
  console.info("Admin registered a shuttle", { adminUid, shuttleId: vehicleRef.id });
  return { shuttleId: vehicleRef.id, vehicleNumber: display };
}

export async function listVehicles(
  authContext: AuthContext | undefined,
  services: BackendServices,
): Promise<{
  vehicles: Array<{
    shuttleId: string;
    vehicleNumber: unknown;
    isActive: boolean;
    assignedDriverUid: string | null;
  }>;
}> {
  await requireAdmin(authContext, services);
  const snapshot = await services.firestore
    .collection(VEHICLES)
    .orderBy("createdAt", "desc")
    .get();
  return {
    vehicles: snapshot.docs.map((doc) => ({
      shuttleId: doc.id,
      vehicleNumber: doc.get("vehicleNumber"),
      isActive: doc.get("isActive") === true,
      assignedDriverUid:
        typeof doc.get("assignedDriverUid") === "string"
          ? (doc.get("assignedDriverUid") as string)
          : null,
    })),
  };
}

export async function assignDriver(
  authContext: AuthContext | undefined,
  data: Payload,
  services: BackendServices,
): Promise<{ success: true; shuttleId: string }> {
  const adminUid = await requireAdmin(authContext, services);
  const email = normalizeEmail(data.email);
  const shuttleId = typeof data.shuttleId === "string" ? data.shuttleId.trim() : "";
  if (!shuttleId) {
    throw new ApiError("invalid-argument", "Select a registered vehicle.");
  }

  const driver = await profileForDriver(services, email);
  const vehicleRef = services.firestore.collection(VEHICLES).doc(shuttleId);
  const initialVehicle = await vehicleRef.get();
  if (!initialVehicle.exists || initialVehicle.get("isActive") !== true) {
    throw new ApiError("failed-precondition", "Select an active registered vehicle.");
  }
  const initialVehicleDriver =
    typeof initialVehicle.get("assignedDriverUid") === "string"
      ? (initialVehicle.get("assignedDriverUid") as string)
      : null;
  const displacedUid =
    initialVehicleDriver && initialVehicleDriver !== driver.uid
      ? initialVehicleDriver
      : null;
  const oldShuttleId =
    String(driver.baseData.role ?? "").toLowerCase() === "driver" &&
    typeof driver.baseData.shuttleId === "string"
      ? driver.baseData.shuttleId
      : "";
  const previousShuttleId = oldShuttleId && oldShuttleId !== shuttleId ? oldShuttleId : null;
  const needsConfirmation = displacedUid !== null || previousShuttleId !== null;
  const oldVehicleRef = previousShuttleId
    ? services.firestore.collection(VEHICLES).doc(previousShuttleId)
    : null;
  const displacedUserRef = displacedUid
    ? services.firestore.collection(USERS).doc(displacedUid)
    : null;

  if (needsConfirmation && data.confirmReassignment !== true) {
    const [displacedAuthPreview, oldVehiclePreview] = await Promise.all([
      displacedUid ? getAuthUserOrNull(services, displacedUid) : Promise.resolve(null),
      oldVehicleRef ? oldVehicleRef.get() : Promise.resolve(null),
    ]);
    const previousVehicleNumber =
      oldVehiclePreview?.exists && typeof oldVehiclePreview.get("vehicleNumber") === "string"
        ? (oldVehiclePreview.get("vehicleNumber") as string)
        : null;
    throw new ApiError(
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

  const expectedDisplacedDriverUid =
    data.confirmReassignment === true
      ? typeof data.expectedDisplacedDriverUid === "string" &&
        data.expectedDisplacedDriverUid.trim()
        ? data.expectedDisplacedDriverUid.trim()
        : null
      : null;
  const expectedPreviousShuttleId =
    data.confirmReassignment === true
      ? typeof data.expectedPreviousShuttleId === "string" &&
        data.expectedPreviousShuttleId.trim()
        ? data.expectedPreviousShuttleId.trim()
        : null
      : null;

  if (
    needsConfirmation &&
    (displacedUid !== expectedDisplacedDriverUid ||
      previousShuttleId !== expectedPreviousShuttleId)
  ) {
    throw new ApiError(
      "aborted",
      "Assignments changed before confirmation. Refresh and retry.",
    );
  }

  const operationId = randomUUID();
  const displacedOperationId = displacedUid ? randomUUID() : null;

  try {
    await disableAssignmentGuard(
      services,
      driver.uid,
      oldShuttleId || shuttleId,
      operationId,
    );
    if (displacedUid && displacedOperationId) {
      await disableAssignmentGuard(services, displacedUid, shuttleId, displacedOperationId);
    }
    await Promise.all(
      [...new Set([shuttleId, ...(previousShuttleId ? [previousShuttleId] : [])])].map(
        (id) => clearTelemetry(services, id),
      ),
    );

    const displacedAuthUser = displacedUid
      ? await getAuthUserOrNull(services, displacedUid)
      : null;
    await services.firestore.runTransaction(async (transaction) => {
      const [vehicle, newDriverProfile, oldVehicle, displacedProfile] = await Promise.all([
        transaction.get(vehicleRef),
        transaction.get(driver.ref),
        oldVehicleRef ? transaction.get(oldVehicleRef) : Promise.resolve(null),
        displacedUserRef ? transaction.get(displacedUserRef) : Promise.resolve(null),
      ]);

      if (!vehicle.exists || vehicle.get("isActive") !== true) {
        throw new ApiError("failed-precondition", "Vehicle is no longer active.");
      }
      const liveVehicleDriver =
        typeof vehicle.get("assignedDriverUid") === "string"
          ? (vehicle.get("assignedDriverUid") as string)
          : null;
      if (liveVehicleDriver !== initialVehicleDriver) {
        throw new ApiError("aborted", "Vehicle assignment changed. Refresh and retry.");
      }
      const currentRole = String(newDriverProfile.get("role") ?? "").toLowerCase();
      const currentShuttleId =
        currentRole === "driver" && typeof newDriverProfile.get("shuttleId") === "string"
          ? (newDriverProfile.get("shuttleId") as string)
          : "";
      if (currentShuttleId !== oldShuttleId) {
        throw new ApiError("aborted", "Driver assignment changed. Refresh and retry.");
      }
      const liveDisplacedUid =
        liveVehicleDriver && liveVehicleDriver !== driver.uid ? liveVehicleDriver : null;
      const livePreviousShuttleId =
        currentShuttleId && currentShuttleId !== shuttleId ? currentShuttleId : null;
      if (
        needsConfirmation &&
        (liveDisplacedUid !== expectedDisplacedDriverUid ||
          livePreviousShuttleId !== expectedPreviousShuttleId)
      ) {
        throw new ApiError(
          "aborted",
          "Assignments changed before confirmation. Refresh and retry.",
        );
      }
      if (oldVehicleRef && (!oldVehicle?.exists || oldVehicle.get("assignedDriverUid") !== driver.uid)) {
        throw new ApiError(
          "failed-precondition",
          "The driver's current vehicle assignment is inconsistent.",
        );
      }
      if (
        displacedProfile?.exists &&
        typeof displacedProfile.get("shuttleId") === "string" &&
        displacedProfile.get("shuttleId") !== shuttleId
      ) {
        throw new ApiError(
          "failed-precondition",
          "The vehicle's current driver assignment is inconsistent.",
        );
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
          profileWithoutShuttle(
            displacedProfile?.data(),
            displacedUid,
            displacedAuthUser?.email ?? "",
          ),
          { merge: true },
        );
      }

      const newProfileData = newDriverProfile.data() ?? {};
      transaction.set(
        driver.ref,
        {
          ...newProfileData,
          uid: driver.uid,
          email: driver.user.email ?? email,
          displayName:
            typeof newProfileData.displayName === "string"
              ? newProfileData.displayName
              : driver.user.displayName ?? "",
          photoUrl:
            typeof newProfileData.photoUrl === "string"
              ? newProfileData.photoUrl
              : driver.user.photoURL ?? "",
          role: "driver",
          shuttleId,
          ...(newProfileData.createdAt ? {} : { createdAt: FieldValue.serverTimestamp() }),
        },
        { merge: true },
      );
      transaction.update(vehicleRef, {
        assignedDriverUid: driver.uid,
        updatedAt: FieldValue.serverTimestamp(),
      });
    });

    if (displacedUid) {
      await clearDriverClaimsSafely(services, displacedUid, displacedAuthUser);
    }
    const currentAuth = await services.auth.getUser(driver.uid);
    await services.auth.setCustomUserClaims(
      driver.uid,
      withDriverAssignment(currentAuth.customClaims ?? {}, shuttleId),
    );
    await activateAssignmentGuard(services, driver.uid, shuttleId, operationId);
  } catch (error) {
    console.error("Driver assignment did not complete; affected guards remain disabled", {
      adminUid,
      driverUid: driver.uid,
      shuttleId,
      reason: error instanceof Error ? error.message : String(error),
    });
    if (error instanceof ApiError) throw error;
    throw new ApiError(
      "internal",
      "Assignment could not be completed safely. Retry or contact support.",
    );
  }

  console.info("Admin assigned driver to shuttle", {
    adminUid,
    driverUid: driver.uid,
    shuttleId,
  });
  return { success: true, shuttleId };
}

export async function unassignDriver(
  authContext: AuthContext | undefined,
  data: Payload,
  services: BackendServices,
): Promise<{ success: true }> {
  await requireAdmin(authContext, services);
  const shuttleId = typeof data.shuttleId === "string" ? data.shuttleId.trim() : "";
  if (!shuttleId) {
    throw new ApiError("invalid-argument", "Select a registered vehicle.");
  }

  const vehicleRef = services.firestore.collection(VEHICLES).doc(shuttleId);
  const initialVehicle = await vehicleRef.get();
  if (!initialVehicle.exists) {
    throw new ApiError("not-found", "Vehicle not found.");
  }
  const uid =
    typeof initialVehicle.get("assignedDriverUid") === "string"
      ? (initialVehicle.get("assignedDriverUid") as string)
      : null;
  if (!uid) return { success: true };

  const operationId = randomUUID();
  const userRef = services.firestore.collection(USERS).doc(uid);
  try {
    await disableAssignmentGuard(services, uid, shuttleId, operationId);
    await clearTelemetry(services, shuttleId);
    const authUser = await getAuthUserOrNull(services, uid);
    await services.firestore.runTransaction(async (transaction) => {
      const [vehicle, user] = await Promise.all([
        transaction.get(vehicleRef),
        transaction.get(userRef),
      ]);
      if (!vehicle.exists || vehicle.get("assignedDriverUid") !== uid) {
        throw new ApiError("aborted", "Vehicle assignment changed. Refresh and retry.");
      }
      const profileShuttle = user.get("shuttleId");
      if (typeof profileShuttle === "string" && profileShuttle !== shuttleId) {
        throw new ApiError(
          "failed-precondition",
          "The driver's current assignment is inconsistent.",
        );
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
    await clearDriverClaimsSafely(services, uid, authUser);
  } catch (error) {
    console.error("Driver unassignment did not complete; guard remains disabled", {
      uid,
      shuttleId,
      reason: error instanceof Error ? error.message : String(error),
    });
    if (error instanceof ApiError) throw error;
    throw new ApiError(
      "internal",
      "Unassignment could not be completed safely. Retry or contact support.",
    );
  }
  return { success: true };
}

export async function setVehicleActive(
  authContext: AuthContext | undefined,
  data: Payload,
  services: BackendServices,
): Promise<{ success: true }> {
  await requireAdmin(authContext, services);
  const shuttleId = typeof data.shuttleId === "string" ? data.shuttleId.trim() : "";
  if (!shuttleId || typeof data.isActive !== "boolean") {
    throw new ApiError("invalid-argument", "Vehicle and active status are required.");
  }

  const vehicleRef = services.firestore.collection(VEHICLES).doc(shuttleId);
  const initialVehicle = await vehicleRef.get();
  if (!initialVehicle.exists) {
    throw new ApiError("not-found", "Vehicle not found.");
  }
  if (data.isActive) {
    await services.firestore.runTransaction(async (transaction) => {
      const vehicle = await transaction.get(vehicleRef);
      if (!vehicle.exists) throw new ApiError("not-found", "Vehicle not found.");
      if (vehicle.get("assignedDriverUid")) {
        throw new ApiError(
          "failed-precondition",
          "Unassign the driver before reactivating this vehicle.",
        );
      }
      transaction.update(vehicleRef, {
        isActive: true,
        updatedAt: FieldValue.serverTimestamp(),
      });
    });
    return { success: true };
  }

  const uid =
    typeof initialVehicle.get("assignedDriverUid") === "string"
      ? (initialVehicle.get("assignedDriverUid") as string)
      : null;
  const operationId = uid ? randomUUID() : null;
  const userRef = uid ? services.firestore.collection(USERS).doc(uid) : null;

  try {
    if (uid && operationId) {
      await disableAssignmentGuard(services, uid, shuttleId, operationId);
    }
    await clearTelemetry(services, shuttleId);
    const authUser = uid ? await getAuthUserOrNull(services, uid) : null;
    await services.firestore.runTransaction(async (transaction) => {
      const [vehicle, user] = await Promise.all([
        transaction.get(vehicleRef),
        userRef ? transaction.get(userRef) : Promise.resolve(null),
      ]);
      if (!vehicle.exists) throw new ApiError("not-found", "Vehicle not found.");
      const currentUid =
        typeof vehicle.get("assignedDriverUid") === "string"
          ? (vehicle.get("assignedDriverUid") as string)
          : null;
      if (currentUid !== uid) {
        throw new ApiError("aborted", "Vehicle assignment changed. Retry deactivation.");
      }
      if (user?.exists) {
        const profileShuttle = user.get("shuttleId");
        if (typeof profileShuttle === "string" && profileShuttle !== shuttleId) {
          throw new ApiError(
            "failed-precondition",
            "The driver's current assignment is inconsistent.",
          );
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
      await clearDriverClaimsSafely(services, uid, authUser);
    }
  } catch (error) {
    console.error("Vehicle deactivation did not complete; guard remains disabled", {
      uid,
      shuttleId,
      reason: error instanceof Error ? error.message : String(error),
    });
    if (error instanceof ApiError) throw error;
    throw new ApiError(
      "internal",
      "Vehicle deactivation could not be completed safely. Retry or contact support.",
    );
  }
  return { success: true };
}

export async function validateMyDriverAssignment(
  authContext: AuthContext | undefined,
  services: BackendServices,
): Promise<{ shuttleId: string }> {
  const uid = authContext?.uid;
  if (!uid) {
    throw new ApiError("unauthenticated", "Sign in to validate your driver assignment.");
  }
  const requestClaims = authContext.token;
  const profile = await services.firestore.collection(USERS).doc(uid).get();
  const shuttleId = profile.get("shuttleId");
  if (
    String(profile.get("role") ?? "").toLowerCase() !== "driver" ||
    typeof shuttleId !== "string" ||
    !shuttleId
  ) {
    throw new ApiError("failed-precondition", "No active driver assignment is available.");
  }
  if (requestClaims.role !== "driver" || requestClaims.shuttleId !== shuttleId) {
    throw new ApiError(
      "failed-precondition",
      "Refresh your sign-in to update your driver assignment.",
    );
  }

  const [vehicle, guard, authUser] = await Promise.all([
    services.firestore.collection(VEHICLES).doc(shuttleId).get(),
    services.database.ref(ASSIGNMENTS + "/" + uid).get(),
    services.auth.getUser(uid),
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
    throw new ApiError(
      "failed-precondition",
      "Your vehicle assignment is inactive. Contact an administrator.",
    );
  }
  return { shuttleId };
}

export interface ArrivalCheckOptions {
  cooldownMs?: number;
  cooldownCache?: Map<string, number>;
  nowMs?: number;
}

export async function processShuttleLocationUpdate(
  shuttleId: string,
  data: ShuttleData | null,
  services: BackendServices,
  options: ArrivalCheckOptions = {},
): Promise<{ skippedDemo: boolean; sent: number; matchedTopics: string[] }> {
  if (services.isDemoProject) {
    console.info("Demo emulator project: skipping external FCM delivery.");
    return { skippedDemo: true, sent: 0, matchedTopics: [] };
  }

  if (
    !data ||
    typeof data.latitude !== "number" ||
    !Number.isFinite(data.latitude) ||
    typeof data.longitude !== "number" ||
    !Number.isFinite(data.longitude)
  ) {
    console.warn(`Shuttle ${shuttleId}: missing lat/lng, skipping.`);
    return { skippedDemo: false, sent: 0, matchedTopics: [] };
  }

  const shuttleLat = data.latitude;
  const shuttleLng = data.longitude;

  const stopsSnapshot = await services.firestore.collection("stops").get();
  if (stopsSnapshot.empty) {
    return { skippedDemo: false, sent: 0, matchedTopics: [] };
  }

  let seatText = "";
  try {
    const seatDoc = await services.firestore
      .collection("seatAvailability")
      .doc(shuttleId)
      .get();
    if (seatDoc.exists) {
      const seatData = seatDoc.data() as SeatData;
      const available = seatData.availableSeats ?? 0;
      seatText = `${available} seat${available !== 1 ? "s" : ""} left`;
    }
  } catch (err) {
    console.warn(`Could not read seat availability for ${shuttleId}`, err);
  }

  const cooldownMs = options.cooldownMs ?? 0;
  const cooldownCache = options.cooldownCache;
  const nowMs = options.nowMs ?? Date.now();
  const matchedTopics: string[] = [];
  const sendPromises: Promise<string>[] = [];

  for (const stopDoc of stopsSnapshot.docs) {
    const stop = stopDoc.data() as StopDoc;
    if (
      typeof stop.latitude !== "number" ||
      !Number.isFinite(stop.latitude) ||
      typeof stop.longitude !== "number" ||
      !Number.isFinite(stop.longitude)
    ) {
      continue;
    }

    const distanceMeters = haversineDistance(
      shuttleLat,
      shuttleLng,
      stop.latitude,
      stop.longitude,
    );

    const stopName = stop.name || stopDoc.id;
    const stopId = stopDoc.id;

    for (const [minutes, thresholdMeters] of Object.entries(THRESHOLD_MAP)) {
      if (distanceMeters <= thresholdMeters) {
        const topic = `stop_${stopId}_${minutes}min`;
        const cacheKey = `${shuttleId}:${topic}`;
        if (cooldownMs > 0 && cooldownCache) {
          const lastSent = cooldownCache.get(cacheKey);
          if (lastSent !== undefined && nowMs - lastSent < cooldownMs) {
            continue;
          }
          cooldownCache.set(cacheKey, nowMs);
        }
        matchedTopics.push(topic);
        const title = `🚐 Shuttle approaching ${stopName}`;
        const body = seatText
          ? `Shuttle ${shuttleId} is ~${minutes} min away – ${seatText}`
          : `Shuttle ${shuttleId} is ~${minutes} min away`;

        const promise = services.messaging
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
            console.error(`Failed to send to topic "${topic}"`, err);
            if (cooldownCache) cooldownCache.delete(cacheKey);
            return "";
          });

        sendPromises.push(promise);
      }
    }
  }

  const results = await Promise.all(sendPromises);
  const sent = results.filter((r) => r !== "").length;
  return { skippedDemo: false, sent, matchedTopics };
}

export async function triggerArrivalCheck(
  authContext: AuthContext | undefined,
  data: Payload,
  services: BackendServices,
  options: ArrivalCheckOptions = {},
): Promise<{ skippedDemo: boolean; sent: number; matchedTopics: string[] }> {
  const uid = authContext?.uid;
  if (!uid) {
    throw new ApiError("unauthenticated", "Sign in to trigger arrival checks.");
  }

  const requestedShuttleId =
    typeof data.shuttleId === "string" ? data.shuttleId.trim() : "";

  const profile = await services.firestore.collection(USERS).doc(uid).get();
  const isAdmin = String(profile.get("role") ?? "").toLowerCase() === "admin";

  let targetShuttleId = requestedShuttleId;
  if (!isAdmin) {
    const validated = await validateMyDriverAssignment(authContext, services);
    if (requestedShuttleId && requestedShuttleId !== validated.shuttleId) {
      throw new ApiError(
        "permission-denied",
        "Drivers can only trigger arrival checks for their assigned shuttle.",
      );
    }
    targetShuttleId = validated.shuttleId;
  }

  if (!targetShuttleId) {
    throw new ApiError("invalid-argument", "Shuttle ID is required.");
  }

  const snapshot = await services.database.ref(`${VEHICLES}/${targetShuttleId}`).get();
  const telemetry = snapshot.val() as ShuttleData | null;
  return processShuttleLocationUpdate(targetShuttleId, telemetry, services, options);
}

export function haversineDistance(
  lat1: number,
  lng1: number,
  lat2: number,
  lng2: number,
): number {
  const R = 6_371_000;
  const toRad = (deg: number) => (deg * Math.PI) / 180;

  const dLat = toRad(lat2 - lat1);
  const dLng = toRad(lng2 - lng1);

  const a =
    Math.sin(dLat / 2) ** 2 +
    Math.cos(toRad(lat1)) * Math.cos(toRad(lat2)) * Math.sin(dLng / 2) ** 2;

  const c = 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a));

  return R * c;
}
