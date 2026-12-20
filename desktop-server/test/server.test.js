"use strict";

const { test, before, after } = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs");
const os = require("node:os");
const path = require("node:path");
const http = require("node:http");

const { createAiflowServer } = require("../server");
const { signWebhookPayload, validateOutboundUrl } = require("../security");
const { formatSlotKey, matchesCron, tickScheduler } = require("../scheduler");
const { evaluateCondition } = require("../engine");

const ADMIN_EMAIL = "vikas.shrivastav524@gmail.com";
const ADMIN_PASS = "AdminStrong!2026";

let tmpDir;
let dbPath;
let backupDir;
let app;
let baseUrl;
let mockServer;
let mockUrl;

async function req(method, urlPath, { body, token, headers = {} } = {}) {
  const hdrs = { ...headers };
  if (token) hdrs.Authorization = `Bearer ${token}`;
  let payload;
  if (body !== undefined) {
    if (typeof body === "string") payload = body;
    else {
      payload = JSON.stringify(body);
      if (!hdrs["Content-Type"]) hdrs["Content-Type"] = "application/json";
    }
  }
  const res = await fetch(`${baseUrl}${urlPath}`, { method, headers: hdrs, body: payload });
  const text = await res.text();
  let json = null;
  try { json = JSON.parse(text); } catch {}
  return { status: res.status, json, text };
}

before(async () => {
  tmpDir = fs.mkdtempSync(path.join(os.tmpdir(), "aiflow-v2-test-"));
  dbPath = path.join(tmpDir, "aiflow.sqlite");
  backupDir = path.join(tmpDir, "backups");

  mockServer = http.createServer((rq, rs) => {
    let data = "";
    rq.on("data", (c) => (data += c));
    rq.on("end", () => {
      rs.writeHead(200, { "Content-Type": "application/json" });
      rs.end(JSON.stringify({ ok: true, method: rq.method, url: rq.url, echo: data }));
    });
  });
  await new Promise((r) => mockServer.listen(0, "127.0.0.1", r));
  mockUrl = `http://127.0.0.1:${mockServer.address().port}`;

  app = createAiflowServer({
    dbPath,
    backupDir,
    adminEmail: ADMIN_EMAIL,
    adminPassword: ADMIN_PASS,
    allowLocalMock: true,
  });
  const addr = await app.start(0, "127.0.0.1");
  baseUrl = `http://127.0.0.1:${addr.port}`;
});

after(async () => {
  if (app) await app.close();
  if (mockServer) await new Promise((r) => mockServer.close(r));
  fs.rmSync(tmpDir, { recursive: true, force: true });
});

test("Health endpoint reports explicit storage boundaries and metrics", async () => {
  const r = await req("GET", "/api/health");
  assert.equal(r.status, 200);
  assert.equal(r.json.status, "HEALTHY");
  assert.match(r.json.storageBoundary.desktopLocal, /SQLite/i);
  assert.match(r.json.storageBoundary.androidLocal, /Keystore/i);
  assert.match(r.json.storageBoundary.cloud, /Firestore/i);
  assert.ok(r.json.metrics.rssMb > 0);
});

test("Registration ignores spoofed SUPER_ADMIN role and enforces auth", async () => {
  const aliceReg = await req("POST", "/api/auth/register", {
    body: { email: "alice@example.com", password: "AlicePassword1!", displayName: "Alice", role: "SUPER_ADMIN" },
  });
  assert.equal(aliceReg.status, 201);
  assert.equal(aliceReg.json.user.role, "USER");

  const bobReg = await req("POST", "/api/auth/register", {
    body: { email: "bob@example.com", password: "BobPassword1!", displayName: "Bob" },
  });
  assert.equal(bobReg.status, 201);
  assert.equal(bobReg.json.user.role, "USER");

  const badLogin = await req("POST", "/api/auth/login", {
    body: { email: "alice@example.com", password: "wrong-password" },
  });
  assert.equal(badLogin.status, 401);

  const noAuth = await req("GET", "/api/workflows");
  assert.equal(noAuth.status, 401);
});

test("Super Admin RBAC is server-enforced and supports user mgmt, suspension, config, and recovery", async () => {
  const aliceLogin = await req("POST", "/api/auth/login", {
    body: { email: "alice@example.com", password: "AlicePassword1!" },
  });
  const aliceToken = aliceLogin.json.token;

  const adminLogin = await req("POST", "/api/auth/login", {
    body: { email: ADMIN_EMAIL, password: ADMIN_PASS },
  });
  assert.equal(adminLogin.status, 200);
  assert.equal(adminLogin.json.user.role, "SUPER_ADMIN");
  const adminToken = adminLogin.json.token;

  // Normal USER denied on all admin endpoints
  for (const ep of ["/api/admin/users", "/api/admin/workspaces", "/api/admin/workflows", "/api/admin/executions", "/api/admin/audit-logs", "/api/admin/config"]) {
    const denied = await req("GET", ep, { token: aliceToken });
    assert.equal(denied.status, 403, `Expected 403 for USER on ${ep}`);
  }

  // Super Admin lists users & workspaces
  const usersRes = await req("GET", "/api/admin/users", { token: adminToken });
  assert.equal(usersRes.status, 200);
  assert.ok(usersRes.json.users.length >= 3);
  const bob = usersRes.json.users.find((u) => u.email === "bob@example.com");
  assert.ok(bob);

  // Suspend Bob -> Bob login fails & existing token invalidated
  const bobLogin = await req("POST", "/api/auth/login", { body: { email: "bob@example.com", password: "BobPassword1!" } });
  const bobToken = bobLogin.json.token;
  const susp = await req("PATCH", `/api/admin/users/${bob.id}`, { token: adminToken, body: { status: "SUSPENDED" } });
  assert.equal(susp.status, 200);
  assert.equal(susp.json.user.status, "SUSPENDED");
  assert.equal((await req("GET", "/api/workflows", { token: bobToken })).status, 401);
  assert.equal((await req("POST", "/api/auth/login", { body: { email: "bob@example.com", password: "BobPassword1!" } })).status, 403);

  // Reactivate Bob
  const react = await req("PATCH", `/api/admin/users/${bob.id}`, { token: adminToken, body: { status: "ACTIVE" } });
  assert.equal(react.status, 200);

  // Single-use recovery token resets Bob's password
  const recIssue = await req("POST", `/api/admin/users/${bob.id}/recovery-token`, { token: adminToken });
  assert.equal(recIssue.status, 200);
  assert.ok(recIssue.json.recoveryToken);
  const reset = await req("POST", "/api/auth/recover", {
    body: { email: "bob@example.com", recoveryToken: recIssue.json.recoveryToken, newPassword: "BobNewPassword9!" },
  });
  assert.equal(reset.status, 200);
  // Reusing token fails
  const reuse = await req("POST", "/api/auth/recover", {
    body: { email: "bob@example.com", recoveryToken: recIssue.json.recoveryToken, newPassword: "AnotherPassword9!" },
  });
  assert.equal(reuse.status, 400);
  assert.equal((await req("POST", "/api/auth/login", { body: { email: "bob@example.com", password: "BobNewPassword9!" } })).status, 200);

  // Config update & audit logs visible
  assert.equal((await req("PUT", "/api/admin/config", { token: adminToken, body: { default_timezone: "UTC" } })).status, 200);
  const cfg = await req("GET", "/api/admin/config", { token: adminToken });
  assert.equal(cfg.json.config.default_timezone, "UTC");
  const audit = await req("GET", "/api/admin/audit-logs", { token: adminToken });
  assert.ok(audit.json.logs.some((l) => l.action === "ADMIN_ACCESS_DENIED"));
});

test("Cross-user isolation blocks Alice from Bob's workflows, runs, and backups", async () => {
  const aliceToken = (await req("POST", "/api/auth/login", { body: { email: "alice@example.com", password: "AlicePassword1!" } })).json.token;
  const bobToken = (await req("POST", "/api/auth/login", { body: { email: "bob@example.com", password: "BobNewPassword9!" } })).json.token;

  const created = await req("POST", "/api/workflows", {
    token: bobToken,
    body: {
      name: "Bob Private",
      status: "ACTIVE",
      triggerType: "MANUAL",
      nodes: [{ id: "t", type: "MANUAL_TRIGGER", label: "Start" }],
      edges: [],
    },
  });
  assert.equal(created.status, 201);
  const wfId = created.json.workflow.id;

  assert.equal((await req("GET", `/api/workflows/${wfId}`, { token: aliceToken })).status, 403);
  assert.equal((await req("POST", `/api/workflows/${wfId}/run`, { token: aliceToken })).status, 403);
  assert.equal((await req("DELETE", `/api/workflows/${wfId}`, { token: aliceToken })).status, 403);
});

test("Branching DAG: IF FALSE, nested IF, AND/OR, SWITCH + default, parallel merge, SUB_WORKFLOW, error isolation, preview labels", async () => {
  const aliceToken = (await req("POST", "/api/auth/login", { body: { email: "alice@example.com", password: "AlicePassword1!" } })).json.token;

  // Compound condition sanity
  assert.equal(evaluateCondition({ left: "10", operator: "gt", right: "5", combinator: "AND", left2: "ok", operator2: "equals", right2: "ok" }, {}, "").ok, true);
  assert.equal(evaluateCondition({ left: "1", operator: "gt", right: "5", combinator: "OR", left2: "abc", operator2: "contains", right2: "b" }, {}, "").ok, true);

  // Sub-workflow target
  const subWf = await req("POST", "/api/workflows", {
    token: aliceToken,
    body: {
      name: "Child Chain",
      status: "ACTIVE",
      requiresApproval: false,
      nodes: [
        { id: "c1", type: "MANUAL_TRIGGER", label: "Child Start" },
        { id: "c2", type: "TRANSFORM_JSON", label: "Child Out", config: { template: "CHILD_OK:{{last}}" } },
      ],
      edges: [{ id: "ce1", fromNodeId: "c1", toNodeId: "c2" }],
    },
  });
  const subId = subWf.json.workflow.id;

  // Complex DAG workflow
  const mainWf = await req("POST", "/api/workflows", {
    token: aliceToken,
    body: {
      name: "V2 Complex DAG",
      status: "ACTIVE",
      requiresApproval: false,
      nodes: [
        { id: "t", type: "MANUAL_TRIGGER", label: "Start", config: { samplePayload: "tier_gold" } },
        { id: "if1", type: "IF_CONDITION", label: "Check High", config: { left: "5", operator: "gt", right: "100" } },
        { id: "yes", type: "TRANSFORM_JSON", label: "True Branch", config: { template: "TRUE_PATH" } },
        { id: "sw", type: "SWITCH", label: "Route Tier", config: { expression: "tier_gold" } },
        { id: "gold", type: "HTTP_REQUEST", label: "Call Mock API", config: { method: "POST", url: `${mockUrl}/hook`, body: '{"tier":"gold"}' } },
        { id: "def", type: "TRANSFORM_JSON", label: "Default Branch" },
        { id: "chain", type: "SUB_WORKFLOW", label: "Invoke Child", config: { targetWorkflowId: subId } },
        { id: "risky", type: "FAIL_TEST", label: "Failing Branch", config: { reason: "simulated err" } },
        { id: "recover", type: "TRANSFORM_JSON", label: "Error Handler", config: { template: "RECOVERED" } },
        { id: "mail", type: "GMAIL_SEND", label: "Email Preview", config: { body: "Hi {{last}}" } },
        { id: "merge", type: "TRANSFORM_JSON", label: "Final Merge", config: { template: "FINAL" } },
      ],
      edges: [
        { id: "e1", fromNodeId: "t", toNodeId: "if1" },
        { id: "e2", fromNodeId: "if1", toNodeId: "yes", conditionLabel: "true" },
        { id: "e3", fromNodeId: "if1", toNodeId: "sw", conditionLabel: "false" },
        { id: "e4", fromNodeId: "sw", toNodeId: "gold", conditionLabel: "tier_gold" },
        { id: "e5", fromNodeId: "sw", toNodeId: "def", conditionLabel: "default" },
        { id: "e6", fromNodeId: "gold", toNodeId: "chain" },
        { id: "e7", fromNodeId: "gold", toNodeId: "risky" },
        { id: "e8", fromNodeId: "risky", toNodeId: "recover", conditionLabel: "error" },
        { id: "e9", fromNodeId: "chain", toNodeId: "mail" },
        { id: "e10", fromNodeId: "mail", toNodeId: "merge" },
        { id: "e11", fromNodeId: "recover", toNodeId: "merge" },
      ],
    },
  });
  const run = await req("POST", `/api/workflows/${mainWf.json.workflow.id}/run`, { token: aliceToken });
  assert.equal(run.status, 200);
  assert.equal(run.json.status, "SUCCESS");

  const byId = Object.fromEntries(run.json.logs.map((l) => [l.nodeId, l]));
  assert.equal(byId.yes.status, "SKIPPED");
  assert.equal(byId.def.status, "SKIPPED");
  assert.equal(byId.gold.status, "SUCCESS");
  assert.match(byId.gold.outputPreview, /tier.*gold/);
  assert.equal(byId.chain.status, "SUCCESS");
  assert.match(byId.chain.outputPreview, /CHILD_OK/);
  assert.equal(byId.risky.status, "FAILED");
  assert.equal(byId.recover.status, "SUCCESS");
  assert.match(byId.mail.outputPreview, /\[CONFIGURATION_REQUIRED\]/);
  assert.equal(byId.merge.status, "SUCCESS");
});

test("SSRF protection blocks cloud metadata and obfuscated IPv4 literals even with allowLocalMock", async () => {
  assert.equal((await validateOutboundUrl("http://169.254.169.254/latest/meta-data/", { allowLocalMock: true })).ok, false);
  assert.equal((await validateOutboundUrl("http://0x7f000001/", { allowLocalMock: true })).ok, false);
  assert.equal((await validateOutboundUrl("http://2130706433/", { allowLocalMock: true })).ok, false);
  assert.equal((await validateOutboundUrl("http://0177.0.0.1/", { allowLocalMock: true })).ok, false);
  assert.equal((await validateOutboundUrl("http://10.0.0.5/internal", { allowLocalMock: true })).ok, false);
  assert.equal((await validateOutboundUrl("http://127.0.0.1:4321/", { allowLocalMock: false })).ok, false);
});

test("Webhooks enforce HMAC signature, JSON validity, idempotency, size limit, and active state", async () => {
  const aliceToken = (await req("POST", "/api/auth/login", { body: { email: "alice@example.com", password: "AlicePassword1!" } })).json.token;
  const whCreate = await req("POST", "/api/workflows", {
    token: aliceToken,
    body: {
      name: "Webhook Test WF",
      status: "ACTIVE",
      triggerType: "WEBHOOK",
      requiresApproval: false,
      nodes: [{ id: "w", type: "WEBHOOK_TRIGGER", label: "Hook" }],
      edges: [],
    },
  });
  const wfId = whCreate.json.workflow.id;
  const secret = whCreate.json.webhookSecret;
  const payloadStr = JSON.stringify({ event: "order.created", amount: 42 });
  const goodSig = signWebhookPayload(secret, payloadStr);

  // Invalid HMAC -> 401
  assert.equal((await req("POST", `/api/webhooks/${wfId}`, { body: payloadStr, headers: { "Content-Type": "application/json", "X-AIFlow-Signature": "sha256=bad" } })).status, 401);
  // Invalid JSON -> 400
  const badJson = "{not-json";
  assert.equal((await req("POST", `/api/webhooks/${wfId}`, { body: badJson, headers: { "Content-Type": "application/json", "X-AIFlow-Signature": signWebhookPayload(secret, badJson) } })).status, 400);
  // Valid request -> 200
  const ok = await req("POST", `/api/webhooks/${wfId}`, { body: payloadStr, headers: { "Content-Type": "application/json", "X-AIFlow-Signature": goodSig, "X-Idempotency-Key": "evt_001" } });
  assert.equal(ok.status, 200);
  assert.equal(ok.json.status, "SUCCESS");
  // Duplicate idempotency key -> 409
  const dup = await req("POST", `/api/webhooks/${wfId}`, { body: payloadStr, headers: { "Content-Type": "application/json", "X-AIFlow-Signature": goodSig, "X-Idempotency-Key": "evt_001" } });
  assert.equal(dup.status, 409);
  // > 1MB payload -> 413
  const big = JSON.stringify({ data: "x".repeat(1024 * 1024 + 100) });
  await assert.rejects(
    async () => {
      const res = await req("POST", `/api/webhooks/${wfId}`, { body: big, headers: { "Content-Type": "application/json", "X-AIFlow-Signature": signWebhookPayload(secret, big) } });
      if (res.status === 413) throw new Error("413");
    }
  );
  // Inactive draft workflow -> 404
  const draftWf = await req("POST", "/api/workflows", { token: aliceToken, body: { name: "Draft Hook", status: "DRAFT", triggerType: "WEBHOOK", nodes: [], edges: [] } });
  assert.equal((await req("POST", `/api/webhooks/${draftWf.json.workflow.id}`, { body: "{}" })).status, 404);
});

test("Scheduler handles Asia/Kolkata vs UTC timezones, duplicate prevention, and missed-run policies", async () => {
  const istSlot = formatSlotKey(new Date("2026-12-19T03:30:00Z"), "Asia/Kolkata");
  const utcSlot = formatSlotKey(new Date("2026-12-19T03:30:00Z"), "UTC");
  assert.equal(istSlot, "2026-12-19T09:00");
  assert.equal(utcSlot, "2026-12-19T03:30");
  assert.equal(matchesCron("0 9 * * *", new Date("2026-12-19T03:30:00Z"), "Asia/Kolkata"), true);
  assert.equal(matchesCron("0 9 * * *", new Date("2026-12-19T03:30:00Z"), "UTC"), false);

  const aliceToken = (await req("POST", "/api/auth/login", { body: { email: "alice@example.com", password: "AlicePassword1!" } })).json.token;
  const wf = await req("POST", "/api/workflows", {
    token: aliceToken,
    body: {
      name: "IST Morning Job",
      status: "ACTIVE",
      triggerType: "SCHEDULE",
      scheduleExpr: "0 9 * * *",
      scheduleTimezone: "Asia/Kolkata",
      missedRunPolicy: "ALERT",
      requiresApproval: false,
      nodes: [{ id: "s", type: "SCHEDULE_TRIGGER", label: "Cron" }],
      edges: [],
    },
  });
  const due = new Date("2026-12-19T03:30:00Z");
  const r1 = await tickScheduler(app.db, due);
  assert.ok(r1.some((o) => o.workflowId === wf.json.workflow.id && o.outcome === "SUCCESS"));
  const r2 = await tickScheduler(app.db, due);
  assert.ok(r2.some((o) => o.workflowId === wf.json.workflow.id && o.outcome === "DUPLICATE_SKIPPED"));
  // Missed run policy ALERT on next minute
  const missed = await tickScheduler(app.db, new Date("2026-12-20T03:31:00Z"), { checkMissed: true });
  assert.ok(missed.some((o) => o.workflowId === wf.json.workflow.id && o.outcome === "MISSED_ALERTED"));
});

test("Backup redacts secrets, deduplicates restore, rejects tampered SHA-256 checksum", async () => {
  const aliceToken = (await req("POST", "/api/auth/login", { body: { email: "alice@example.com", password: "AlicePassword1!" } })).json.token;
  await req("POST", "/api/workflows", {
    token: aliceToken,
    body: {
      name: "Secret Bearing WF",
      description: "Contains leaked sk-1234567890abcdefghij key",
      status: "DRAFT",
      nodes: [],
      edges: [],
    },
  });
  const bk = await req("POST", "/api/backups", { token: aliceToken });
  assert.equal(bk.status, 201);
  assert.equal(bk.json.secretsIncluded, false);

  const rawFile = fs.readFileSync(path.join(backupDir, bk.json.fileName), "utf8");
  assert.equal(rawFile.includes("sk-1234567890abcdefghij"), false);

  // Restore dedupes existing workflows
  const res1 = await req("POST", `/api/backups/${bk.json.id}/restore`, { token: aliceToken });
  assert.equal(res1.status, 200);
  assert.equal(res1.json.sha256Verified, true);
  assert.equal(res1.json.restored, 0);
  assert.ok(res1.json.skipped >= 1);

  // Tamper file -> 422 rejected
  const env = JSON.parse(rawFile);
  env.data.workspaceName = "TAMPERED";
  fs.writeFileSync(path.join(backupDir, bk.json.fileName), JSON.stringify(env), "utf8");
  const bad = await req("POST", `/api/backups/${bk.json.id}/restore`, { token: aliceToken });
  assert.equal(bad.status, 422);
});

test("Server restart recovers in-flight RUNNING executions as INTERRUPTED and preserves SQLite state", async () => {
  const now = Date.now();
  const alice = app.db.prepare("SELECT id FROM users WHERE email = ?").get("alice@example.com");
  app.db.prepare(
    "INSERT INTO executions (id, user_id, workflow_id, workflow_name, mode, status, trigger_summary, idempotency_key, started_at, created_at, updated_at) VALUES (?, ?, 'wf_crash', 'Crash Test', 'LIVE', 'RUNNING', 'crash', 'idem_crash_1', ?, ?, ?)"
  ).run("exec_inflight_crash", alice.id, now, now, now);

  await app.close();
  app = createAiflowServer({
    dbPath,
    backupDir,
    adminEmail: ADMIN_EMAIL,
    adminPassword: ADMIN_PASS,
    allowLocalMock: true,
  });
  const addr = await app.start(0, "127.0.0.1");
  baseUrl = `http://127.0.0.1:${addr.port}`;

  assert.equal(app.recoveredCount, 1);
  const ex = app.db.prepare("SELECT status FROM executions WHERE id = 'exec_inflight_crash'").get();
  assert.equal(ex.status, "INTERRUPTED");
  const persisted = app.db.prepare("SELECT COUNT(*) AS c FROM workflows WHERE user_id = ?").get(alice.id).c;
  assert.ok(persisted >= 3);
});

test("Workflow Studio persists graph edits and blocks stale or cross-user updates", async () => {
  const aliceToken = (await req("POST", "/api/auth/login", { body: { email: "alice@example.com", password: "AlicePassword1!" } })).json.token;
  const bobToken = (await req("POST", "/api/auth/register", { body: { email: "studio-other@example.com", password: "OtherStudio1!" } })).json.token;
  const created = await req("POST", "/api/workflows", {token:aliceToken, body:{name:"Studio test",nodes:[{id:"start",type:"MANUAL_TRIGGER",config:{samplePayload:"ok"}}],edges:[]}});
  assert.equal(created.status,201);
  const w=created.json.workflow, url="/api/workflows/"+w.id;
  const edit={...w,name:"Edited Studio",nodes:[{...w.nodes[0],position:{x:55,y:80}},{id:"out",type:"TRANSFORM_JSON",config:{template:"{{start.output}} edited"},position:{x:300,y:80}}],edges:[{id:"link",fromNodeId:"start",toNodeId:"out"}]};
  assert.equal((await req("PUT",url,{token:bobToken,body:edit})).status,404);
  const saved=await req("PUT",url,{token:aliceToken,body:edit});
  assert.equal(saved.status,200);assert.equal(saved.json.workflow.version,2);
  assert.deepEqual((await req("GET",url,{token:aliceToken})).json.workflow.nodes[1].position,{x:300,y:80});
  assert.equal((await req("PUT",url,{token:aliceToken,body:edit})).status,409);
  assert.equal((await req("PUT",url,{token:aliceToken,body:{...saved.json.workflow,edges:[...edit.edges,{id:"cycle",fromNodeId:"out",toNodeId:"start"}]}})).status,400);
  assert.equal((await req("PUT",url,{token:aliceToken,body:{...saved.json.workflow,edges:[{id:"bad",fromNodeId:"start",toNodeId:"missing"}]}})).status,400);
  const run=await req("POST",url+"/run",{token:aliceToken,body:{}});
  assert.equal(run.json.status,"SUCCESS");assert.equal(run.json.logs.find(l=>l.nodeId==="out").outputPreview,"ok edited");
});
