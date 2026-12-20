#!/usr/bin/env node
"use strict";

/**
 * TRUSTED SERVER / LOCAL ADMIN SCRIPT — VERIFY SUPER ADMIN CLAIM
 * Checks the signed Firebase custom claim without mutating any state or printing credentials.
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

  const user = await admin.auth().getUserByEmail(DESIGNATED_ADMIN_EMAIL);
  const claims = user.customClaims || {};
  const isSuper = claims.superAdmin === true;

  console.log(JSON.stringify({
    uid: user.uid,
    email: user.email,
    emailVerified: user.emailVerified,
    disabled: user.disabled,
    superAdmin: isSuper,
    claimKeys: Object.keys(claims),
    tokensValidAfterTime: user.tokensValidAfterTime,
  }, null, 2));

  if (!isSuper) {
    console.error("FAIL: superAdmin custom claim is NOT set to true.");
    process.exit(2);
  }
  console.log("VERIFIED: superAdmin=true custom claim is active.");
}

main().catch((err) => {
  console.error("FAILED:", err && err.message ? err.message : "Unknown error");
  process.exit(1);
});
