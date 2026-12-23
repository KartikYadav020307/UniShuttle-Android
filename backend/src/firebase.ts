import * as admin from "firebase-admin";

export interface BackendServices {
  app: admin.app.App;
  auth: admin.auth.Auth;
  firestore: admin.firestore.Firestore;
  database: admin.database.Database;
  messaging: admin.messaging.Messaging;
  projectId: string;
  isEmulator: boolean;
  isDemoProject: boolean;
}

export function isEmulatorEnv(env: NodeJS.ProcessEnv = process.env): boolean {
  return Boolean(
    env.USE_FIREBASE_EMULATORS === "true" ||
      env.FIREBASE_AUTH_EMULATOR_HOST ||
      env.FIRESTORE_EMULATOR_HOST ||
      env.FIREBASE_DATABASE_EMULATOR_HOST ||
      env.GCLOUD_PROJECT === "demo-unishuttle" ||
      env.FIREBASE_PROJECT_ID === "demo-unishuttle",
  );
}

interface ServiceAccountShape {
  project_id?: unknown;
  client_email?: unknown;
  private_key?: unknown;
}

function parseServiceAccount(rawJson: string): admin.ServiceAccount {
  let parsed: ServiceAccountShape;
  try {
    parsed = JSON.parse(rawJson) as ServiceAccountShape;
  } catch {
    throw new Error("FIREBASE_SERVICE_ACCOUNT_JSON is not valid JSON.");
  }
  if (
    !parsed ||
    typeof parsed !== "object" ||
    typeof parsed.project_id !== "string" ||
    !parsed.project_id.trim() ||
    typeof parsed.client_email !== "string" ||
    !parsed.client_email.trim() ||
    typeof parsed.private_key !== "string" ||
    !parsed.private_key.trim()
  ) {
    throw new Error(
      "FIREBASE_SERVICE_ACCOUNT_JSON must contain project_id, client_email, and private_key.",
    );
  }
  return {
    projectId: parsed.project_id.trim(),
    clientEmail: parsed.client_email.trim(),
    privateKey: parsed.private_key.replace(/\\n/g, "\n"),
  };
}

export function initializeFirebaseServices(
  env: NodeJS.ProcessEnv = process.env,
): BackendServices {
  const emulator = isEmulatorEnv(env);

  if (emulator) {
    env.FIREBASE_AUTH_EMULATOR_HOST ||= "127.0.0.1:9099";
    env.FIRESTORE_EMULATOR_HOST ||= "127.0.0.1:8080";
    env.FIREBASE_DATABASE_EMULATOR_HOST ||= "127.0.0.1:9000";
  }

  let app: admin.app.App;
  let projectId: string;

  if (emulator) {
    projectId =
      env.FIREBASE_PROJECT_ID?.trim() ||
      env.GCLOUD_PROJECT?.trim() ||
      "demo-unishuttle";
    const databaseURL =
      env.FIREBASE_DATABASE_URL?.trim() ||
      `https://${projectId}-default-rtdb.firebaseio.com`;

    app =
      admin.apps.length > 0
        ? admin.app()
        : admin.initializeApp({ projectId, databaseURL });
  } else {
    const databaseURL = env.FIREBASE_DATABASE_URL?.trim();
    if (!databaseURL || !databaseURL.startsWith("https://")) {
      throw new Error(
        "FIREBASE_DATABASE_URL must be set to an https:// URL in production mode.",
      );
    }

    const serviceAccountRaw = env.FIREBASE_SERVICE_ACCOUNT_JSON?.trim();
    if (serviceAccountRaw) {
      const serviceAccount = parseServiceAccount(serviceAccountRaw);
      projectId =
        env.FIREBASE_PROJECT_ID?.trim() ||
        serviceAccount.projectId ||
        "";
      app =
        admin.apps.length > 0
          ? admin.app()
          : admin.initializeApp({
              credential: admin.credential.cert(serviceAccount),
              projectId: projectId || undefined,
              databaseURL,
            });
    } else if (env.GOOGLE_APPLICATION_CREDENTIALS?.trim()) {
      projectId = env.FIREBASE_PROJECT_ID?.trim() || env.GCLOUD_PROJECT?.trim() || "";
      app =
        admin.apps.length > 0
          ? admin.app()
          : admin.initializeApp({
              credential: admin.credential.applicationDefault(),
              projectId: projectId || undefined,
              databaseURL,
            });
    } else {
      throw new Error(
        "Missing FIREBASE_SERVICE_ACCOUNT_JSON (or GOOGLE_APPLICATION_CREDENTIALS) for production startup.",
      );
    }
  }

  const resolvedProjectId =
    projectId || app.options.projectId || env.GCLOUD_PROJECT || "";

  return createServicesFromApp(app, {
    projectId: resolvedProjectId,
    isEmulator: emulator,
  });
}

export function createServicesFromApp(
  app: admin.app.App,
  options?: { projectId?: string; isEmulator?: boolean },
): BackendServices {
  const projectId = options?.projectId || app.options.projectId || "";
  const isEmulator = options?.isEmulator ?? isEmulatorEnv();
  return {
    app,
    auth: app.auth(),
    firestore: app.firestore(),
    database: app.database(),
    messaging: app.messaging(),
    projectId,
    isEmulator,
    isDemoProject: projectId === "demo-unishuttle",
  };
}
