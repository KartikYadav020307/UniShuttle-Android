import { spawnSync } from "node:child_process";
import { existsSync } from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";

const dir = path.dirname(fileURLToPath(import.meta.url));
const backendDir = path.resolve(dir, "..");
const root = path.resolve(backendDir, "..");
const localFirebase = path.join(
  root,
  "functions",
  "node_modules",
  ".bin",
  process.platform === "win32" ? "firebase.cmd" : "firebase",
);
const bin = existsSync(localFirebase) ? localFirebase : "firebase";
const quotedBin = bin.includes(" ") ? `"${bin}"` : bin;
const quotedConfig = path.join(root, "firebase.json").includes(" ")
  ? `"${path.join(root, "firebase.json")}"`
  : path.join(root, "firebase.json");

const res = spawnSync(
  quotedBin,
  [
    "--config",
    quotedConfig,
    "--project",
    "demo-unishuttle",
    "emulators:exec",
    "--only",
    "auth,firestore,database",
    "\"node --test --test-concurrency=1 test/*.emulator.test.mjs\"",
  ],
  {
    cwd: backendDir,
    stdio: "inherit",
    shell: true,
  },
);
process.exit(res.status ?? 1);
