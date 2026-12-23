import express, { type NextFunction, type Request, type Response } from "express";
import type { BackendServices } from "./firebase";
import {
  ApiError,
  assignDriver,
  listVehicles,
  registerVehicle,
  setVehicleActive,
  triggerArrivalCheck,
  unassignDriver,
  validateMyDriverAssignment,
  type AuthContext,
  type Payload,
} from "./provisioning";

interface AuthenticatedRequest extends Request {
  authContext?: AuthContext;
}

function extractPayload(body: unknown): Payload {
  if (!body || typeof body !== "object" || Array.isArray(body)) return {};
  const record = body as Record<string, unknown>;
  if ("data" in record && record.data && typeof record.data === "object" && !Array.isArray(record.data)) {
    return record.data as Payload;
  }
  return record;
}

function sendError(res: Response, error: ApiError): void {
  res.status(error.httpStatus).json({
    error: {
      status: error.wireStatus,
      message: error.message,
      ...(error.details !== undefined ? { details: error.details } : {}),
    },
  });
}

export function createApp(services: BackendServices): express.Express {
  const app = express();
  app.disable("x-powered-by");
  app.use(express.json({ limit: "32kb" }));

  app.get("/health", (_req: Request, res: Response) => {
    res.status(200).json({
      status: "ok",
      service: "unishuttle-backend",
      emulatorMode: services.isEmulator,
      uptimeSeconds: Math.floor(process.uptime()),
    });
  });

  const requireAuth = async (
    req: AuthenticatedRequest,
    _res: Response,
    next: NextFunction,
  ): Promise<void> => {
    try {
      const authHeader = req.header("authorization") ?? "";
      const match = /^Bearer\s+(.+)$/i.exec(authHeader.trim());
      if (!match || !match[1].trim()) {
        throw new ApiError("unauthenticated", "Sign in to continue.");
      }
      const token = await services.auth.verifyIdToken(match[1].trim(), true);
      req.authContext = { uid: token.uid, token };
      next();
    } catch (error) {
      if (error instanceof ApiError) {
        next(error);
        return;
      }
      next(new ApiError("unauthenticated", "Invalid or expired authentication token."));
    }
  };

  const apiRouter = express.Router();

  const handle =
    (fn: (req: AuthenticatedRequest) => Promise<unknown>) =>
    (req: AuthenticatedRequest, res: Response, next: NextFunction): void => {
      Promise.resolve(fn(req))
        .then((result) => {
          res.status(200).json({ result });
        })
        .catch(next);
    };

  apiRouter.post(
    "/registerVehicle",
    requireAuth,
    handle((req) => registerVehicle(req.authContext, extractPayload(req.body), services)),
  );
  apiRouter.post(
    "/listVehicles",
    requireAuth,
    handle((req) => listVehicles(req.authContext, services)),
  );
  apiRouter.post(
    "/assignDriver",
    requireAuth,
    handle((req) => assignDriver(req.authContext, extractPayload(req.body), services)),
  );
  apiRouter.post(
    "/unassignDriver",
    requireAuth,
    handle((req) => unassignDriver(req.authContext, extractPayload(req.body), services)),
  );
  apiRouter.post(
    "/setVehicleActive",
    requireAuth,
    handle((req) => setVehicleActive(req.authContext, extractPayload(req.body), services)),
  );
  apiRouter.post(
    "/validateMyDriverAssignment",
    requireAuth,
    handle((req) => validateMyDriverAssignment(req.authContext, services)),
  );
  apiRouter.post(
    "/arrivalCheck",
    requireAuth,
    handle((req) => triggerArrivalCheck(req.authContext, extractPayload(req.body), services)),
  );

  // Mount at both root (wire-compatible with Firebase Functions callable base URLs) and /api
  app.use("/api", apiRouter);
  app.use("/", apiRouter);

  app.use((_req: Request, res: Response) => {
    sendError(res, new ApiError("not-found", "Endpoint not found."));
  });

  app.use((err: unknown, _req: Request, res: Response, _next: NextFunction) => {
    if (err instanceof ApiError) {
      sendError(res, err);
      return;
    }
    if (
      err instanceof SyntaxError &&
      "status" in err &&
      (err as SyntaxError & { status?: unknown }).status === 400
    ) {
      sendError(res, new ApiError("invalid-argument", "Invalid JSON request body."));
      return;
    }
    console.error("Unhandled backend error", {
      reason: err instanceof Error ? err.message : String(err),
    });
    sendError(res, new ApiError("internal", "Internal server error."));
  });

  return app;
}
