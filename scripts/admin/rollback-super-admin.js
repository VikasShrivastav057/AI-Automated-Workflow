#!/usr/bin/env node
"use strict";

/**
 * TRUSTED SERVER / LOCAL ADMIN SCRIPT — ROLLBACK SUPER ADMIN CLAIM
 * Removes ONLY the `superAdmin` custom claim while preserving all other claims,
 * and revokes refresh tokens so the demotion takes effect immediately on next token refresh.
 */

const DESIGNATED_ADMIN_EMAIL = "vikas.shrivastav524@gmail.com";

async function main() {
  let admin;
  try {
    admin = require("firebase-admin");
  } catch {
    console.error("Missing 'firebase-admin' package. Run inside a trusted admin environment: npm install --no-save firebase-admin");
    process.exit(1);
  }

  const projectId = process.env.GOOGLE_CLOUD_PROJECT || process.env.GCLOUD_PROJECT || "gen-lang-client-0300587403";
  if (admin.apps.length === 0) {
    admin.initializeApp({
      credential: admin.credential.applicationDefault(),
      projectId,
    });
  }

  const auth = admin.auth();
  const user = await auth.getUserByEmail(DESIGNATED_ADMIN_EMAIL);
  const existing = { ...(user.customClaims || {}) };
  delete existing.superAdmin;

  await auth.setCustomUserClaims(user.uid, existing);
  await auth.revokeRefreshTokens(user.uid);

  console.log(`ROLLBACK COMPLETE: Removed superAdmin claim from uid=${user.uid} (${user.email}).`);
  console.log(`Preserved claim keys: ${Object.keys(existing).join(", ") || "(none)"}`);
  console.log("Refresh tokens revoked — user must re-authenticate to update active sessions.");
}

main().catch((err) => {
  console.error("FAILED:", err && err.message ? err.message : "Unknown error");
  process.exit(1);
});
