#!/usr/bin/env node
"use strict";

/**
 * TRUSTED SERVER / LOCAL ADMIN SCRIPT — ONE-TIME SUPER ADMIN CLAIM ACTIVATION
 * NEVER bundle this script or any service account private key inside Android, frontend, or public endpoints.
 *
 * Usage:
 *   npm install firebase-admin   (in trusted admin environment only)
 *   GOOGLE_APPLICATION_CREDENTIALS=/secure/path/sa.json node scripts/admin/set-super-admin.js
 *   (or with gcloud Application Default Credentials configured)
 *
 * Optional flags:
 *   --email=vikas.shrivastav524@gmail.com   (must match designated admin email unless explicitly overridden)
 *   --dry-run                               (inspect user & claims without writing)
 */

const DESIGNATED_ADMIN_EMAIL = "vikas.shrivastav524@gmail.com";

function parseArgs(argv) {
  const args = { email: DESIGNATED_ADMIN_EMAIL, dryRun: false };
  for (const a of argv.slice(2)) {
    if (a === "--dry-run") args.dryRun = true;
    else if (a.startsWith("--email=")) args.email = a.slice(8).trim().toLowerCase();
  }
  return args;
}

async function main() {
  const args = parseArgs(process.argv);
  if (args.email !== DESIGNATED_ADMIN_EMAIL) {
    console.error(`Refusing to elevate non-designated email. Expected: ${DESIGNATED_ADMIN_EMAIL}`);
    process.exit(2);
  }

  let admin;
  try {
    admin = require("firebase-admin");
  } catch {
    console.error("Missing 'firebase-admin' package. Run inside a trusted admin environment: npm install --no-save firebase-admin");
    process.exit(1);
  }

  // Prefer Google Cloud Application Default Credentials (no hardcoded keys!)
  const projectId = process.env.GOOGLE_CLOUD_PROJECT || process.env.GCLOUD_PROJECT || "gen-lang-client-0300587403";
  if (admin.apps.length === 0) {
    admin.initializeApp({
      credential: admin.credential.applicationDefault(),
      projectId,
    });
  }

  const auth = admin.auth();
  const user = await auth.getUserByEmail(args.email);

  if (!user.emailVerified) {
    console.error(`ABORT: Account '${args.email}' exists (uid=${user.uid}) but email is NOT verified.`);
    process.exit(3);
  }

  const existingClaims = user.customClaims || {};
  const nextClaims = { ...existingClaims, superAdmin: true };

  console.log(`Resolved verified account: uid=${user.uid}, email=${user.email}`);
  console.log(`Existing claim keys: ${Object.keys(existingClaims).join(", ") || "(none)"}`);

  if (args.dryRun) {
    console.log("DRY RUN: Would set custom claim keys:", Object.keys(nextClaims).join(", "));
    return;
  }

  await auth.setCustomUserClaims(user.uid, nextClaims);
  // Revoke refresh tokens so the user is forced to refresh / re-authenticate to receive the signed claim
  await auth.revokeRefreshTokens(user.uid);
  console.log("SUCCESS: Set signed custom claim superAdmin=true (existing claims preserved).");
  console.log("ACTION REQUIRED: Sign out and sign back in (or call user.getIdToken(true)) to receive the updated token.");
}

main().catch((err) => {
  // Never dump credential objects or environment variables
  console.error("FAILED:", err && err.message ? err.message : "Unknown error");
  process.exit(1);
});
