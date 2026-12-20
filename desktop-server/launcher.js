#!/usr/bin/env node
"use strict";

/**
 * Portable AIFlow V3 Desktop Launcher (Zero external dependencies, Node.js >= 22.5).
 * Stores SQLite database and SHA-256 backups in an OS user-data directory separate
 * from application binaries so upgrades and uninstalls preserve user data.
 */

const os = require("node:os");
const path = require("node:path");
const fs = require("node:fs");
const { loadEnv } = require("./env");
loadEnv();
const { createAiflowServer } = require("./server");

function resolveUserDataDir() {
  if (process.env.AIFLOW_DATA_DIR) return path.resolve(process.env.AIFLOW_DATA_DIR);
  const home = os.homedir();
  switch (process.platform) {
    case "win32":
      return path.join(process.env.APPDATA || path.join(home, "AppData", "Roaming"), "AIFlow");
    case "darwin":
      return path.join(home, "Library", "Application Support", "AIFlow");
    default:
      return path.join(process.env.XDG_DATA_HOME || path.join(home, ".local", "share"), "aiflow");
  }
}

async function main() {
  const dataDir = resolveUserDataDir();
  fs.mkdirSync(dataDir, { recursive: true });
  const port = Number(process.env.PORT || 4321);
  const host = process.env.HOST || "127.0.0.1";

  const app = createAiflowServer({
    dataDir,
    allowedOrigins: process.env.AIFLOW_ALLOWED_ORIGINS || `http://127.0.0.1:${port},http://localhost:${port}`,
  });

  const addr = await app.start(port, host);
  console.log("AIFlow V3 Portable Desktop Host ready");
  console.log(`  URL       : http://${addr.address}:${addr.port}`);
  console.log(`  Data Dir  : ${dataDir} (preserved across upgrades & uninstalls)`);
  console.log(`  Groq Key  : ${process.env.GROQ_API_KEY ? "CONFIGURED" : "UNSET (CONFIGURATION_REQUIRED)"}`);
  console.log(`  Recovered : ${app.recoveredCount} interrupted execution(s)`);
  if (app.adminBoot.bootstrapToken) {
    console.log(`  First-Run Super Admin setup token (${app.adminBoot.email}): ${app.adminBoot.bootstrapToken}`);
  }

  const shutdown = async (signal) => {
    console.log(`\nReceived ${signal}; shutting down gracefully...`);
    await app.close();
    process.exit(0);
  };
  process.on("SIGINT", () => shutdown("SIGINT"));
  process.on("SIGTERM", () => shutdown("SIGTERM"));
}

main().catch((err) => {
  console.error("Failed to launch AIFlow Desktop Host:", err.message);
  process.exit(1);
});
