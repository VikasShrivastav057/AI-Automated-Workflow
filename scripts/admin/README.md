# AIFlow — Trusted Super Admin Custom Claim Setup

> **Security Rule:** NEVER place a Firebase Admin SDK service account JSON key inside the Android project, web UI, GitHub repository, or any public endpoint.

Designated administrator account: **`vikas.shrivastav524@gmail.com`**  
Firebase Project ID: **`gen-lang-client-0300587403`**

## 1. Prerequisites (Trusted Machine / Cloud Shell)
1. Ensure the user has signed in at least once via Google Sign-In so their Firebase Auth account exists and `emailVerified` is `true`.
2. Install `firebase-admin` temporarily (never bundled in Android):
   ```bash
   npm install --no-save firebase-admin
   ```
3. Authenticate using **Application Default Credentials (preferred)**:
   ```bash
   gcloud auth application-default login
   export GOOGLE_CLOUD_PROJECT=gen-lang-client-0300587403
   ```
   *(If running outside GCP/Cloud Shell, point `GOOGLE_APPLICATION_CREDENTIALS` to a local service account JSON stored outside this repository with `chmod 600`.)*

## 2. Dry Run & Activation
```bash
# Inspect without modifying anything
node scripts/admin/set-super-admin.js --dry-run

# Apply signed custom claim (preserves existing claims & revokes refresh tokens)
node scripts/admin/set-super-admin.js
```

## 3. Verification
```bash
node scripts/admin/verify-super-admin.js
```
Expected output shows `"superAdmin": true` and `"emailVerified": true`.

**Mandatory client refresh:** Sign out and sign back in on Android / Web (or call `Firebase.auth.currentUser?.getIdToken(true)`) so the client receives the newly signed ID token containing `superAdmin: true`.

Verify Firestore rules enforce the claim:
```bash
NODE_PATH=/usr/local/lib/node_modules firebase emulators:exec --only firestore --project demo-no-project \
  "NODE_PATH=/usr/local/lib/node_modules FIRESTORE_EMULATOR_HOST=127.0.0.1:8085 node --test firestore.test.js"
```

## 4. Rollback
```bash
node scripts/admin/rollback-super-admin.js
```
Removes only `superAdmin`, preserves all other custom claims, and revokes refresh tokens immediately.
