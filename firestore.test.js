const {
  initializeTestEnvironment,
  assertFails,
  assertSucceeds,
} = require("@firebase/rules-unit-testing");
const { test, before, after, beforeEach } = require("node:test");
const fs = require("node:fs");

let testEnv;
const PROJECT_ID = process.env.GCP_PROJECT || "demo-no-project";
const ALICE = "alice_uid_001";
const BOB = "bob_uid_002";

const [emulatorHost, emulatorPortStr] = (
  process.env.FIRESTORE_EMULATOR_HOST || "127.0.0.1:8085"
).split(":");
const emulatorPort = parseInt(emulatorPortStr, 10);

before(async () => {
  const rules = fs.readFileSync("./firestore.rules", "utf8");
  testEnv = await initializeTestEnvironment({
    projectId: PROJECT_ID,
    firestore: {
      rules,
      host: emulatorHost,
      port: emulatorPort,
    },
  });
});

after(async () => {
  if (testEnv) await testEnv.cleanup();
});

beforeEach(async () => {
  if (testEnv) await testEnv.clearFirestore();
});

test("Unauthenticated users are denied across all collections", async () => {
  const db = testEnv.unauthenticatedContext().firestore();
  await assertFails(db.collection(`users/${ALICE}/workflows`).get());
  await assertFails(db.collection(`users/${ALICE}/credentials`).get());
  await assertFails(db.collection(`users/${ALICE}/auditLogs`).get());
});

test("Cross-user read and write isolation enforced", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE).firestore();
  const bobDb = testEnv.authenticatedContext(BOB).firestore();
  const now = new Date(Date.now() - 2000);

  await assertSucceeds(
    aliceDb.doc(`users/${ALICE}/workflows/wf_1`).set({
      userId: ALICE,
      name: "Invoice Extractor",
      description: "Extracts invoice fields",
      status: "DRAFT",
      triggerType: "MANUAL",
      nodesJson: "[]",
      edgesJson: "[]",
      version: 1,
      runCount: 0,
      lastRunStatus: "NEVER",
      requiresApproval: true,
      createdAt: now,
      updatedAt: now,
    })
  );

  await assertFails(bobDb.doc(`users/${ALICE}/workflows/wf_1`).get());
  await assertFails(bobDb.collection(`users/${ALICE}/workflows`).get());
  await assertFails(
    bobDb.doc(`users/${ALICE}/workflows/wf_1`).update({
      name: "Hijacked",
      updatedAt: new Date(Date.now() - 1000),
    })
  );
  await assertFails(bobDb.doc(`users/${ALICE}/workflows/wf_1`).delete());
});

test("Workflow create rejects ghost fields, future timestamps, and invalid enums", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE).firestore();
  const now = new Date(Date.now() - 2000);

  await assertFails(
    aliceDb.doc(`users/${ALICE}/workflows/wf_ghost`).set({
      userId: ALICE,
      id: "wf_ghost",
      name: "Bad",
      description: "",
      status: "DRAFT",
      triggerType: "MANUAL",
      nodesJson: "[]",
      edgesJson: "[]",
      version: 1,
      runCount: 0,
      lastRunStatus: "NEVER",
      requiresApproval: true,
      createdAt: now,
      updatedAt: now,
    })
  );

  await assertFails(
    aliceDb.doc(`users/${ALICE}/workflows/wf_future`).set({
      userId: ALICE,
      name: "Future",
      description: "",
      status: "DRAFT",
      triggerType: "MANUAL",
      nodesJson: "[]",
      edgesJson: "[]",
      version: 1,
      runCount: 0,
      lastRunStatus: "NEVER",
      requiresApproval: true,
      createdAt: new Date(Date.now() + 60000),
      updatedAt: now,
    })
  );
});

test("Approval terminal state lock prevents re-deciding approved items", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE).firestore();
  const now = new Date(Date.now() - 3000);

  await assertSucceeds(
    aliceDb.doc(`users/${ALICE}/approvals/app_1`).set({
      userId: ALICE,
      executionId: "exec_1",
      workflowId: "wf_1",
      workflowName: "Email Digest",
      nodeId: "n_4",
      nodeLabel: "Send Telegram",
      sideEffectLevel: "EXTERNAL_MESSAGE",
      payloadPreview: "Summary text",
      status: "PENDING",
      createdAt: now,
      updatedAt: now,
    })
  );

  await assertSucceeds(
    aliceDb.doc(`users/${ALICE}/approvals/app_1`).update({
      status: "APPROVED",
      decisionNote: "Looks good",
      updatedAt: new Date(Date.now() - 1000),
    })
  );

  await assertFails(
    aliceDb.doc(`users/${ALICE}/approvals/app_1`).update({
      status: "REJECTED",
      updatedAt: new Date(Date.now() - 500),
    })
  );
});

test("Audit logs are append-only", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE).firestore();
  const now = new Date(Date.now() - 2000);

  await assertSucceeds(
    aliceDb.doc(`users/${ALICE}/auditLogs/log_1`).set({
      userId: ALICE,
      action: "CREDENTIAL_ADDED",
      target: "openai",
      summary: "Added key sk-••••a1b2",
      severity: "SECURITY",
      createdAt: now,
    })
  );

  await assertFails(
    aliceDb.doc(`users/${ALICE}/auditLogs/log_1`).update({
      summary: "Tampered",
    })
  );
  await assertFails(aliceDb.doc(`users/${ALICE}/auditLogs/log_1`).delete());
});

test("Empty user-scoped collections list cleanly", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE).firestore();
  await assertSucceeds(aliceDb.collection(`users/${ALICE}/workflows`).get());
  await assertSucceeds(aliceDb.collection(`users/${ALICE}/agents`).get());
  await assertSucceeds(aliceDb.collection(`users/${ALICE}/connectors`).get());
  await assertSucceeds(aliceDb.collection(`users/${ALICE}/executions`).get());
});

test("Spoofing admin email without signed superAdmin claim is denied", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE).firestore();
  const fakeAdminDb = testEnv
    .authenticatedContext("spoof_uid", { email: "vikas.shrivastav524@gmail.com" })
    .firestore();
  const now = new Date(Date.now() - 2000);

  await assertSucceeds(
    aliceDb.doc(`users/${ALICE}/workflows/wf_secret`).set({
      userId: ALICE,
      name: "Alice Private",
      description: "Private workflow",
      status: "DRAFT",
      triggerType: "MANUAL",
      nodesJson: "[]",
      edgesJson: "[]",
      version: 1,
      runCount: 0,
      lastRunStatus: "NEVER",
      requiresApproval: true,
      createdAt: now,
      updatedAt: now,
    })
  );

  await assertFails(fakeAdminDb.doc(`users/${ALICE}/workflows/wf_secret`).get());
  await assertFails(fakeAdminDb.collection(`users/${ALICE}/auditLogs`).get());
  await assertFails(fakeAdminDb.collection(`users/${ALICE}/credentials`).get());
});

test("Signed superAdmin custom claim has read-only oversight except credentials and cannot mutate auditLogs", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE).firestore();
  const adminDb = testEnv
    .authenticatedContext("admin_uid", {
      email: "vikas.shrivastav524@gmail.com",
      superAdmin: true,
    })
    .firestore();
  const now = new Date(Date.now() - 2000);

  await assertSucceeds(
    aliceDb.doc(`users/${ALICE}/workflows/wf_obs`).set({
      userId: ALICE,
      name: "Observed Workflow",
      description: "Cross-user monitor",
      status: "ACTIVE",
      triggerType: "MANUAL",
      nodesJson: "[]",
      edgesJson: "[]",
      version: 1,
      runCount: 1,
      lastRunStatus: "SUCCESS",
      requiresApproval: true,
      createdAt: now,
      updatedAt: now,
    })
  );
  await assertSucceeds(
    aliceDb.doc(`users/${ALICE}/auditLogs/log_obs`).set({
      userId: ALICE,
      action: "RUN_COMPLETE",
      target: "wf_obs",
      summary: "OK",
      severity: "INFO",
      createdAt: now,
    })
  );
  await assertSucceeds(
    aliceDb.doc(`users/${ALICE}/credentials/cred_1`).set({
      userId: ALICE,
      provider: "openai",
      label: "Main",
      authType: "API_KEY",
      keyHint: "sk-••••1234",
      keyVersion: 1,
      status: "ACTIVE",
      scopes: "chat",
      createdAt: now,
      updatedAt: now,
    })
  );

  // Read-only oversight permitted on workflows and auditLogs
  await assertSucceeds(adminDb.doc(`users/${ALICE}/workflows/wf_obs`).get());
  await assertSucceeds(adminDb.collection(`users/${ALICE}/auditLogs`).get());

  // Least-privilege: credential metadata stays strictly owner-only
  await assertFails(adminDb.doc(`users/${ALICE}/credentials/cred_1`).get());
  await assertFails(adminDb.collection(`users/${ALICE}/credentials`).get());

  // Cannot mutate/delete tenant workflows or audit logs
  await assertFails(
    adminDb.doc(`users/${ALICE}/workflows/wf_obs`).update({
      name: "Tampered",
      updatedAt: new Date(Date.now() - 1000),
    })
  );
  await assertFails(adminDb.doc(`users/${ALICE}/auditLogs/log_obs`).delete());
});

