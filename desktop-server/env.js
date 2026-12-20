"use strict";

const fs = require("node:fs");
const path = require("node:path");

let loaded = false;

/**
 * Loads environment variables from project root .env (and desktop-server/.env if present).
 * Uses `dotenv` when installed, with a zero-dependency Node.js fallback parser so the server
 * works even without node_modules. Never overrides already-set process.env variables and
 * never logs secret values.
 */
function loadEnv(customPaths = null) {
  if (loaded && !customPaths) return { loaded: true, files: [] };

  const candidates = customPaths || [
    path.resolve(__dirname, "..", ".env"),
    path.resolve(__dirname, ".env"),
  ];

  let dotenv = null;
  try {
    dotenv = require("dotenv");
  } catch {
    dotenv = null;
  }

  const files = [];
  for (const filePath of candidates) {
    if (!fs.existsSync(filePath)) continue;
    if (dotenv && typeof dotenv.config === "function") {
      dotenv.config({ path: filePath, override: false, quiet: true });
    } else {
      parseAndApplyEnvFile(filePath);
    }
    files.push(filePath);
  }

  if (!customPaths) loaded = true;
  return { loaded: true, usedDotenvPackage: Boolean(dotenv), files };
}

function parseAndApplyEnvFile(filePath) {
  const content = fs.readFileSync(filePath, "utf8");
  for (const rawLine of content.split(/\r?\n/)) {
    const line = rawLine.trim();
    if (!line || line.startsWith("#")) continue;
    const eq = line.indexOf("=");
    if (eq <= 0) continue;
    const key = line.slice(0, eq).replace(/^export\s+/, "").trim();
    if (!/^[A-Za-z_][A-Za-z0-9_]*$/.test(key)) continue;
    if (Object.prototype.hasOwnProperty.call(process.env, key) && process.env[key] !== "") {
      continue;
    }
    let val = line.slice(eq + 1).trim();
    if (
      (val.startsWith('"') && val.endsWith('"') && val.length >= 2) ||
      (val.startsWith("'") && val.endsWith("'") && val.length >= 2)
    ) {
      val = val.slice(1, -1);
    } else {
      const hashIdx = val.indexOf(" #");
      if (hashIdx >= 0) val = val.slice(0, hashIdx).trim();
    }
    process.env[key] = val;
  }
}

module.exports = { loadEnv };
