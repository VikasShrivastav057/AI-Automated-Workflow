"use strict";

const { test, before, after } = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs");
const os = require("node:os");
const path = require("node:path");
const http = require("node:http");

const { createAiflowServer } = require("../server");
const { callGroq } = require("../adapters/groq");
const { invokeConnector, isSafeParameterizedSql, CONNECTOR_SPECS } = require("../adapters/integrations");
const { runWorkflowExecution } = require("../engine");
const { tickScheduler } = require("../scheduler");

const ADMIN_EMAIL = "vikas.shrivastav524@gmail.com";
const ADMIN_PASS = "AdminV3Strong!2026";

let tmpDir;
let app;
let baseUrl;
let mockServer;
let mockBase;
let mockCalls = [];
let flakyCounter = 0;

async function api(urlBase, method, urlPath, { body, token, headers = {} } = {}) {
  const hdrs = { ...headers };
  if (token) hdrs.Authorization = `Bearer ${token}`;
  let payload;
  if (body !== undefined) {
    payload = typeof body === "string" ? body : JSON.stringify(body);
    if (!hdrs["Content-Type"]) hdrs["Content-Type"] = "application/json";
  }
  const r = await fetch(`${urlBase}${urlPath}`, { method, headers: hdrs, body: payload });
  const text = await r.text();
  let json = null;
  try { json = JSON.parse(text); } catch {}
  return { status: r.status, json, text, headers: r.headers };
}

before(async () => {
  tmpDir = fs.mkdtempSync(path.join(os.tmpdir(), "aiflow-v3-acc-"));
  mockServer = http.createServer((req, res) => {
    let raw = "";
    req.on("data", (c) => (raw += c));
    req.on("end", () => {
      mockCalls.push({ method: req.method, url: req.url, auth: req.headers.authorization || "", body: raw });
      if (req.url === "/groq/chat") {
        if (req.headers.authorization !== "Bearer mock-groq-key") {
          res.writeHead(401, { "Content-Type": "application/json" });
          res.end(JSON.stringify({ error: { message: "Invalid API Key" } }));
          return;
        }
        res.writeHead(200, { "Content-Type": "application/json" });
        res.end(JSON.stringify({
          model: "llama-3.3-70b-versatile",
          choices: [{ message: { content: JSON.stringify({ priority: "high", category: "incident", summary: "API outage" }) } }],
          usage: { prompt_tokens: 28, completion_tokens: 19, total_tokens: 47 },
        }));
        return;
      }
      if (req.url === "/groq/429-once") {
        flakyCounter++;
        if (flakyCounter === 1) {
          res.writeHead(429, { "Content-Type": "application/json", "Retry-After": "0" });
          res.end(JSON.stringify({ error: { message: "Rate limit exceeded" } }));
          return;
        }
        res.writeHead(200, { "Content-Type": "application/json" });
        res.end(JSON.stringify({
          model: "llama-3.3-70b-versatile",
          choices: [{ message: { content: "RETRY_OK" } }],
          usage: { prompt_tokens: 10, completion_tokens: 2, total_tokens: 12 },
        }));
        return;
      }
      if (req.url === "/groq/bad-json") {
        res.writeHead(200, { "Content-Type": "application/json" });
        res.end(JSON.stringify({
          model: "llama-3.3-70b-versatile",
          choices: [{ message: { content: "not valid json {{" } }],
          usage: { prompt_tokens: 10, completion_tokens: 5, total_tokens: 15 },
        }));
        return;
      }
      if (req.url === "/groq/slow") {
        setTimeout(() => {
          if (!res.writableEnded) {
            res.writeHead(200, { "Content-Type": "application/json" });
            res.end(JSON.stringify({ choices: [{ message: { content: "late" } }] }));
          }
        }, 600);
        return;
      }
      if (req.url === "/connector/auth-fail") {
        res.writeHead(401, { "Content-Type": "application/json" });
        res.end(JSON.stringify({ error: "Unauthorized" }));
        return;
      }
      if (req.url === "/connector/slow") {
        setTimeout(() => {
          if (!res.writableEnded) { res.writeHead(200); res.end('{"ok":true}'); }
        }, 500);
        return;
      }
      if (req.url.startsWith("/connector/")) {
        res.writeHead(200, { "Content-Type": "application/json" });
        res.end(JSON.stringify({ ok: true, endpoint: req.url, receivedBytes: raw.length }));
        return;
      }
      res.writeHead(404);
      res.end("not found");
    });
  });
  await new Promise((r) => mockServer.listen(0, "127.0.0.1", r));
  mockBase = `http://127.0.0.1:${mockServer.address().port}`;

  app = createAiflowServer({
    dataDir: path.join(tmpDir, "primary"),
    adminEmail: ADMIN_EMAIL,
    adminPassword: ADMIN_PASS,
    allowLocalMock: true,
    rateLimitMax: 500,
    authRateLimitMax: 100,
  });
  const addr = await app.start(0, "127.0.0.1");
  baseUrl = `http://127.0.0.1:${addr.port}`;
});

after(async () => {
  if (app) await app.close();
  if (mockServer) await new Promise((r) => mockServer.close(r));
  fs.rmSync(tmpDir, { recursive: true, force: true });
});

test("Groq adapter enforces no-fallback policy, handles missing key, 401, 429 retry, bad JSON, and timeout", async () => {
  const missing = await callGroq({ prompt: "hi", apiKey: "" });
  assert.equal(missing.ok, false);
  assert.equal(missing.executionMode, "CONFIGURATION_REQUIRED");

  const authFail = await callGroq({ prompt: "hi", apiKey: "wrong-key", endpoint: `${mockBase}/groq/chat`, maxRetries: 0 });
  assert.equal(authFail.ok, false);
  assert.equal(authFail.statusCode, 401);
  assert.match(authFail.error, /HTTP 401/);

  flakyCounter = 0;
  const retryOk = await callGroq({ prompt: "hi", apiKey: "mock-groq-key", endpoint: `${mockBase}/groq/429-once`, maxRetries: 2 });
  assert.equal(retryOk.ok, true);
  assert.equal(retryOk.attempts, 2);
  assert.equal(retryOk.text, "RETRY_OK");
  assert.equal(retryOk.usage.totalTokens, 12);

  const badJson = await callGroq({ prompt: "hi", jsonMode: true, apiKey: "mock-groq-key", endpoint: `${mockBase}/groq/bad-json`, maxRetries: 0 });
  assert.equal(badJson.ok, false);
  assert.match(badJson.error, /Structured JSON output invalid/);

  const timedOut = await callGroq({ prompt: "hi", apiKey: "mock-groq-key", endpoint: `${mockBase}/groq/slow`, timeoutMs: 120, maxRetries: 0 });
  assert.equal(timedOut.ok, false);
  assert.match(timedOut.error, /timed out/i);
});

test("End-to-end AI pipeline: Trigger -> Groq AI (JSON) -> JSON Parser -> IF -> Mock Google Sheets -> Execution Log", async () => {
  const adminLogin = await api(baseUrl, "POST", "/api/auth/login", { body: { email: ADMIN_EMAIL, password: ADMIN_PASS } });
  const adminRow = app.db.prepare("SELECT * FROM users WHERE email = ?").get(ADMIN_EMAIL);

  const wf = {
    id: "wf_groq_e2e",
    user_id: adminRow.id,
    name: "Groq Triage Pipeline",
    trigger_type: "MANUAL",
    requires_approval: 0,
    nodes_json: JSON.stringify([
      { id: "t", type: "MANUAL_TRIGGER", label: "Trigger", config: { samplePayload: "Production API outage" } },
      { id: "ai", type: "GROQ_PROMPT", label: "Groq Classify", config: { prompt: "Classify: {{last}}", jsonMode: true } },
      { id: "jp", type: "JSON_PARSE", label: "Parse Priority", config: { extractPath: "$.priority" } },
      { id: "if1", type: "IF_CONDITION", label: "Is High?", config: { left: "{{jp.priority}}", operator: "equals", right: "high" } },
      { id: "sh_hi", type: "SHEETS_APPEND", label: "Mock Sheets High", config: { row: "{{jp.category}}:{{jp.summary}}" } },
      { id: "sh_lo", type: "SHEETS_APPEND", label: "Mock Sheets Low", config: { row: "low" } },
    ]),
    edges_json: JSON.stringify([
      { id: "e1", fromNodeId: "t", toNodeId: "ai" },
      { id: "e2", fromNodeId: "ai", toNodeId: "jp" },
      { id: "e3", fromNodeId: "jp", toNodeId: "if1" },
      { id: "e4", fromNodeId: "if1", toNodeId: "sh_hi", conditionLabel: "true" },
      { id: "e5", fromNodeId: "if1", toNodeId: "sh_lo", conditionLabel: "false" },
    ]),
  };
  app.db.prepare(
    "INSERT OR REPLACE INTO workflows (id,user_id,name,status,trigger_type,requires_approval,nodes_json,edges_json,created_at,updated_at) VALUES (?,?,?,'ACTIVE','MANUAL',0,?,?,?,?)"
  ).run(wf.id, wf.user_id, wf.name, wf.nodes_json, wf.edges_json, Date.now(), Date.now());

  const run = await runWorkflowExecution(app.db, wf, {
    allowLocalMock: true,
    groqOpts: { apiKey: "mock-groq-key", endpoint: `${mockBase}/groq/chat` },
    mockEndpoints: { SHEETS_APPEND: `${mockBase}/connector/sheets` },
  });
  assert.equal(run.status, "SUCCESS");
  const byId = Object.fromEntries(run.logs.map((l) => [l.nodeId, l]));
  assert.equal(byId.ai.executionMode, "MOCK");
  assert.equal(byId.ai.usage.totalTokens, 47);
  assert.equal(byId.jp.outputPreview, "high");
  assert.equal(byId.sh_hi.status, "SUCCESS");
  assert.equal(byId.sh_hi.executionMode, "MOCK");
  assert.match(byId.sh_hi.outputPreview, /\[MOCK\] HTTP 200/);
  assert.equal(byId.sh_lo.status, "SKIPPED");
  assert.ok(adminLogin.status === 200);
});

test("All external connectors verified via mock servers + explicit CONFIGURATION_REQUIRED + SQL safety", async () => {
  for (const type of Object.keys(CONNECTOR_SPECS)) {
    const mockRes = await invokeConnector({
      type,
      payload: { test: true },
      mockEndpoints: { [type]: `${mockBase}/connector/${type.toLowerCase()}` },
      allowLocalMock: true,
    });
    assert.equal(mockRes.ok, true, `Mock failed for ${type}: ${mockRes.error}`);
    assert.equal(mockRes.executionMode, "MOCK");

    const uncfg = await invokeConnector({ type, payload: { test: true } });
    assert.equal(uncfg.executionMode, "CONFIGURATION_REQUIRED");
  }

  const authErr = await invokeConnector({
    type: "SLACK_POST",
    config: { mockUrl: `${mockBase}/connector/auth-fail` },
    allowLocalMock: true,
  });
  assert.equal(authErr.ok, false);
  assert.equal(authErr.statusCode, 401);

  const timeoutErr = await invokeConnector({
    type: "TELEGRAM_NOTIFY",
    config: { mockUrl: `${mockBase}/connector/slow` },
    allowLocalMock: true,
    timeoutMs: 100,
  });
  assert.equal(timeoutErr.ok, false);
  assert.match(timeoutErr.error, /Timed out/);

  assert.equal(isSafeParameterizedSql("SELECT id, name FROM test_items WHERE id = $1").ok, true);
  assert.equal(isSafeParameterizedSql("INSERT INTO test_items (name) VALUES (?)").ok, true);
  assert.equal(isSafeParameterizedSql("SELECT * FROM users; DROP TABLE users").ok, false);
  assert.equal(isSafeParameterizedSql("DROP TABLE users").ok, false);
});

test("Advanced DAG: LOOP bounds, JSON_PARSE errors, APPROVAL_GATE pause/resume, and cancel", async () => {
  const adminRow = app.db.prepare("SELECT * FROM users WHERE email = ?").get(ADMIN_EMAIL);

  const loopWf = {
    id: "wf_loop_ok", user_id: adminRow.id, name: "Loop Test", trigger_type: "MANUAL", requires_approval: 0,
    nodes_json: JSON.stringify([
      { id: "t", type: "MANUAL_TRIGGER", label: "Start", config: { samplePayload: '["a","b","c"]' } },
      { id: "lp", type: "LOOP", label: "Each", config: { maxIterations: 5, template: "{{index}}:{{item}}" } },
      { id: "bad", type: "JSON_PARSE", label: "ParseBad", config: { source: "{oops" } },
    ]),
    edges_json: JSON.stringify([{ id: "e1", fromNodeId: "t", toNodeId: "lp" }]),
  };
  const r1 = await runWorkflowExecution(app.db, loopWf, {});
  assert.equal(r1.logs.find((l) => l.nodeId === "lp").outputPreview, '["0:a","1:b","2:c"]');
  assert.equal(r1.logs.find((l) => l.nodeId === "bad").status, "FAILED");

  const overCapWf = {
    ...loopWf, id: "wf_loop_cap",
    nodes_json: JSON.stringify([{ id: "lp", type: "LOOP", label: "Cap", config: { maxIterations: 2, items: [1, 2, 3] } }]),
    edges_json: "[]",
  };
  assert.equal((await runWorkflowExecution(app.db, overCapWf, {})).status, "FAILED");

  // Approval pause + resume
  const gateWf = {
    id: "wf_gate", user_id: adminRow.id, name: "Gate WF", trigger_type: "MANUAL", requires_approval: 1,
    nodes_json: JSON.stringify([
      { id: "t", type: "MANUAL_TRIGGER", label: "Start" },
      { id: "g", type: "APPROVAL_GATE", label: "Approve" },
      { id: "out", type: "TRANSFORM_JSON", label: "After", config: { template: "APPROVED_DONE" } },
    ]),
    edges_json: JSON.stringify([
      { id: "e1", fromNodeId: "t", toNodeId: "g" },
      { id: "e2", fromNodeId: "g", toNodeId: "out" },
    ]),
  };
  app.db.prepare("INSERT OR REPLACE INTO workflows (id,user_id,name,status,trigger_type,requires_approval,nodes_json,edges_json,created_at,updated_at) VALUES (?,?,?,'ACTIVE','MANUAL',1,?,?,?,?)")
    .run(gateWf.id, gateWf.user_id, gateWf.name, gateWf.nodes_json, gateWf.edges_json, Date.now(), Date.now());
  const paused = await runWorkflowExecution(app.db, gateWf, {});
  assert.equal(paused.status, "AWAITING_APPROVAL");
  const resumed = await runWorkflowExecution(app.db, gateWf, { existingExecutionId: paused.executionId, bypassApprovalOnce: true });
  assert.equal(resumed.status, "SUCCESS");

  // Cancellation
  const cancelled = await runWorkflowExecution(app.db, gateWf, { isCancelled: () => true });
  assert.equal(cancelled.status, "CANCELLED");
});

test("Scheduler acceptance tests: separate SKIP, RUN_ON_RESUME, and ALERT policies with IST/UTC", async () => {
  const adminRow = app.db.prepare("SELECT * FROM users WHERE email = ?").get(ADMIN_EMAIL);
  const now = Date.now();
  const insertSched = (id, tz, policy) => {
    app.db.prepare(
      "INSERT OR REPLACE INTO workflows (id,user_id,name,status,trigger_type,schedule_expr,schedule_timezone,missed_run_policy,last_scheduled_slot,requires_approval,nodes_json,edges_json,created_at,updated_at) VALUES (?,?,?,'ACTIVE','SCHEDULE','0 9 * * *',?,?,'2026-12-18T09:00',0,?,?,?,?)"
    ).run(id, adminRow.id, `Sched ${policy}`, tz, policy, JSON.stringify([{ id: "s", type: "SCHEDULE_TRIGGER", label: "Tick" }]), "[]", now, now);
  };
  insertSched("wf_pol_skip", "Asia/Kolkata", "SKIP");
  insertSched("wf_pol_resume", "UTC", "RUN_ON_RESUME");
  insertSched("wf_pol_alert", "Asia/Kolkata", "ALERT");

  // Missed slot at 03:31Z -> 09:01 IST (missed 09:00 IST)
  const istOutcomes = await tickScheduler(app.db, new Date("2026-12-19T03:31:00Z"), { checkMissed: true });
  assert.equal(istOutcomes.find((o) => o.workflowId === "wf_pol_skip").outcome, "MISSED_SKIPPED");
  assert.equal(istOutcomes.find((o) => o.workflowId === "wf_pol_alert").outcome, "MISSED_ALERTED");
  const alertLog = app.db.prepare("SELECT COUNT(*) AS c FROM audit_logs WHERE action = 'SCHEDULE_MISSED_ALERT' AND target = 'wf_pol_alert'").get().c;
  assert.ok(alertLog >= 1);

  // Missed slot at 09:01Z -> 09:01 UTC (missed 09:00 UTC) -> RUN_ON_RESUME executes!
  const utcOutcomes = await tickScheduler(app.db, new Date("2026-12-19T09:01:00Z"), { checkMissed: true });
  const resumedSched = utcOutcomes.find((o) => o.workflowId === "wf_pol_resume");
  assert.equal(resumedSched.outcome, "SUCCESS");
  const execRow = app.db.prepare("SELECT mode, status FROM executions WHERE id = ?").get(resumedSched.executionId);
  assert.equal(execRow.mode, "MISSED_RECOVERY");
  assert.equal(execRow.status, "SUCCESS");

  // Duplicate check on same slot
  const dupOutcomes = await tickScheduler(app.db, new Date("2026-12-19T09:01:00Z"), { checkMissed: true });
  assert.equal(dupOutcomes.find((o) => o.workflowId === "wf_pol_resume").outcome, "DUPLICATE_SKIPPED");
});

test("Security: CSRF Origin rejection, rate limit 429, malicious SSRF workflow blocked, SQLi inert", async () => {
  // CSRFOrigin block
  const csrf = await api(baseUrl, "POST", "/api/auth/login", {
    body: { email: ADMIN_EMAIL, password: ADMIN_PASS },
    headers: { Origin: "https://evil-attacker.example" },
  });
  assert.equal(csrf.status, 403);

  // Rate limiting on a tightly-capped instance
  const rlApp = createAiflowServer({
    dataDir: path.join(tmpDir, "rl"),
    adminEmail: ADMIN_EMAIL,
    adminPassword: ADMIN_PASS,
    rateLimitMax: 3,
    authRateLimitMax: 3,
  });
  const rlAddr = await rlApp.start(0, "127.0.0.1");
  const rlUrl = `http://127.0.0.1:${rlAddr.port}`;
  try {
    const statuses = [];
    for (let i = 0; i < 5; i++) {
      statuses.push((await api(rlUrl, "GET", "/api/health")).status);
    }
    assert.ok(statuses.includes(429), `Expected 429 in ${statuses}`);
  } finally {
    await rlApp.close();
  }

  // Malicious workflow attempting metadata SSRF & file:// scheme
  const adminRow = app.db.prepare("SELECT * FROM users WHERE email = ?").get(ADMIN_EMAIL);
  const malWf = {
    id: "wf_mal", user_id: adminRow.id, name: "Mal'; DROP TABLE users;--", trigger_type: "MANUAL", requires_approval: 0,
    nodes_json: JSON.stringify([
      { id: "s1", type: "HTTP_REQUEST", label: "Meta", config: { url: "http://169.254.169.254/latest/meta-data/" } },
      { id: "s2", type: "HTTP_REQUEST", label: "Hex", config: { url: "http://0x7f000001/" } },
      { id: "s3", type: "HTTP_REQUEST", label: "File", config: { url: "file:///etc/passwd" } },
    ]),
    edges_json: "[]",
  };
  const malRun = await runWorkflowExecution(app.db, malWf, { allowLocalMock: true });
  assert.equal(malRun.status, "FAILED");
  for (const nid of ["s1", "s2", "s3"]) {
    assert.match(malRun.logs.find((l) => l.nodeId === nid).error, /SSRF blocked/);
  }
  assert.ok(app.db.prepare("SELECT COUNT(*) AS c FROM users").get().c >= 1);
});

test("Full workspace backup restores cleanly onto a brand-new server installation with zero secrets", async () => {
  const login = await api(baseUrl, "POST", "/api/auth/login", { body: { email: ADMIN_EMAIL, password: ADMIN_PASS } });
  const token = login.json.token;
  const adminRow = app.db.prepare("SELECT * FROM users WHERE email = ?").get(ADMIN_EMAIL);
  const now = Date.now();
  app.db.prepare("UPDATE users SET workspace_name = 'V3 Prod Test Workspace' WHERE id = ?").run(adminRow.id);
  app.db.prepare("INSERT OR REPLACE INTO agents (id,user_id,name,description,objective,provider,model_name,requires_approval,created_at,updated_at) VALUES (?,?,?,?,?,?,?,?,?,?)")
    .run("ag_v3", adminRow.id, "Groq Analyst", "Primary triage", "Classify JSON", "GROQ", "llama-3.3-70b-versatile", 1, now, now);
  app.db.prepare("INSERT OR REPLACE INTO connectors (id,user_id,connector_key,name,category,base_url,auth_type,status,mode_label,created_at,updated_at) VALUES (?,?,?,?,?,?,?,?,?,?,?)")
    .run("cn_v3", adminRow.id, "google_sheets", "Google Sheets", "PRODUCTIVITY", "https://sheets.googleapis.com", "OAUTH2", "AVAILABLE", "CONFIG_REQUIRED", now, now);

  const createdBk = await api(baseUrl, "POST", "/api/backups", { token });
  assert.equal(createdBk.status, 201);
  assert.equal(createdBk.json.secretsIncluded, false);
  const bkFile = fs.readFileSync(path.join(tmpDir, "primary", "backups", createdBk.json.fileName), "utf8");
  assert.equal(bkFile.includes(ADMIN_PASS), false);

  // Spin up clean new installation
  const cleanApp = createAiflowServer({
    dataDir: path.join(tmpDir, "clean-install"),
    adminEmail: ADMIN_EMAIL,
    adminPassword: ADMIN_PASS,
  });
  const cleanAddr = await cleanApp.start(0, "127.0.0.1");
  const cleanUrl = `http://127.0.0.1:${cleanAddr.port}`;
  try {
    const cLogin = await api(cleanUrl, "POST", "/api/auth/login", { body: { email: ADMIN_EMAIL, password: ADMIN_PASS } });
    const imported = await api(cleanUrl, "POST", "/api/backups/import", {
      token: cLogin.json.token,
      body: JSON.parse(bkFile),
    });
    assert.equal(imported.status, 200);
    assert.equal(imported.json.sha256Verified, true);
    assert.ok(imported.json.restored >= 4);
    assert.ok(imported.json.executionsRestored >= 1);
    assert.equal(imported.json.agentsRestored, 1);
    assert.equal(imported.json.connectorsRestored, 1);

    const me = await api(cleanUrl, "GET", "/api/auth/me", { token: cLogin.json.token });
    assert.equal(me.json.user.workspaceName, "V3 Prod Test Workspace");
  } finally {
    await cleanApp.close();
  }
});
