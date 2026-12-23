import type * as admin from "firebase-admin";
import { createApp } from "./app";
import { initializeFirebaseServices, type BackendServices } from "./firebase";
import { processShuttleLocationUpdate, type ShuttleData } from "./provisioning";

const DEFAULT_ARRIVAL_COOLDOWN_MS = 120_000;

export function attachRtdbArrivalWatcher(services: BackendServices): () => void {
  const startedAtMillis = Date.now();
  const shuttlesRef = services.database.ref("shuttles");
  const lastUpdatedByShuttle = new Map<string, number>();
  const cooldownCache = new Map<string, number>();

  const onSnapshot = (snapshot: admin.database.DataSnapshot, isInitialAdd: boolean) => {
    const shuttleId = snapshot.key;
    if (!shuttleId) return;
    const data = snapshot.val() as ShuttleData | null;
    if (!data || typeof data.updatedAtMillis !== "number") return;

    // Avoid replaying stale RTDB coordinates present before server startup
    if (isInitialAdd && data.updatedAtMillis < startedAtMillis - 60_000) {
      return;
    }

    const previousUpdated = lastUpdatedByShuttle.get(shuttleId);
    if (previousUpdated !== undefined && data.updatedAtMillis <= previousUpdated) {
      return;
    }
    lastUpdatedByShuttle.set(shuttleId, data.updatedAtMillis);

    void processShuttleLocationUpdate(shuttleId, data, services, {
      cooldownMs: DEFAULT_ARRIVAL_COOLDOWN_MS,
      cooldownCache,
    }).catch((err) => {
      console.error("RTDB arrival watcher failed", {
        shuttleId,
        reason: err instanceof Error ? err.message : String(err),
      });
    });
  };

  const addedListener = (snapshot: admin.database.DataSnapshot) => onSnapshot(snapshot, true);
  const changedListener = (snapshot: admin.database.DataSnapshot) => onSnapshot(snapshot, false);

  shuttlesRef.on("child_added", addedListener);
  shuttlesRef.on("child_changed", changedListener);

  return () => {
    shuttlesRef.off("child_added", addedListener);
    shuttlesRef.off("child_changed", changedListener);
  };
}

function main(): void {
  const services = initializeFirebaseServices();
  const app = createApp(services);

  const detachWatcher =
    process.env.ENABLE_RTDB_ARRIVAL_LISTENER === "false"
      ? () => {}
      : attachRtdbArrivalWatcher(services);

  const port = Number(process.env.PORT) || 3000;
  const server = app.listen(port, "0.0.0.0", () => {
    console.info(
      `UniShuttle backend listening on port ${port} (emulatorMode=${services.isEmulator})`,
    );
  });

  const shutdown = (signal: string) => {
    console.info(`Received ${signal}, shutting down gracefully...`);
    detachWatcher();
    server.close(() => {
      void services.app.delete().finally(() => process.exit(0));
    });
  };

  process.on("SIGTERM", () => shutdown("SIGTERM"));
  process.on("SIGINT", () => shutdown("SIGINT"));
}

if (require.main === module) {
  main();
}
