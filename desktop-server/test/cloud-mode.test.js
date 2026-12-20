"use strict";

const { test } = require("node:test");
const assert = require("node:assert/strict");
const { DatabaseSync } = require("node:sqlite");
const fs = require("node:fs");
const os = require("node:os");
const path = require("node:path");
const { initializeCloudDatabase } = require("../cloud-db");
const { createAiflowServer } = require("../server");

// Local SQL-backed protocol double, exercising all async query paths without
// claiming a connection to a real Turso service or incurring any costs.
function testClient(filename) {
  const native = new DatabaseSync(filename);
  native.exec("PRAGMA foreign_keys=ON;");
  const client = {
    async execute({sql, args}) {
      const stmt = native.prepare(sql);
      if (stmt.columns().length) {
        const rows = stmt.all(...args);
        const columns = stmt.columns().map(c => c.name);
        return { columns, rows: rows.map(r => columns.map(c => r[c])), rowsAffected: 0 };
      }
      const r = stmt.run(...args);
      return { columns: [], rows: [], rowsAffected: Number(r.changes), lastInsertRowid: r.lastInsertRowid };
    },
    async batch(stmts) {
      native.exec("BEGIN");
      try { for (const stmt of stmts) await client.execute(stmt); native.exec("COMMIT"); }
      catch (error) { native.exec("ROLLBACK"); throw error; }
    },
    close() { native.close(); },
  };
  return client;
}

test("cloud SQL mode: secure bootstrap, direct sign-in, isolation, workflow run, backups and restart persistence", async () => {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), "aiflow-cloud-test-"));
  const filename = path.join(dir, "cloud.sqlite");
  const config = { adminEmail: "cloud-admin@example.test", adminPassword: "CloudTestOnly123!" };
  let app;
  async function launch() {
    const client = testClient(filename);
    const {db, adminBoot} = await initializeCloudDatabase(client, config);
    app = createAiflowServer({db, adminBoot, cloud: true, dataDir: path.join(dir, "must-not-exist"), allowedOrigins: "", allowLocalMock: false});
    const a = await app.start(0);
    return "http://127.0.0.1:" + a.port;
  }
  try {
    let base = await launch();
    async function call(method, route, body, token) {
      const r = await fetch(base + route, {method, headers: {"Content-Type":"application/json", ...(token ? {Authorization:"Bearer "+token} : {})}, ...(body === undefined ? {} : {body:JSON.stringify(body)})});
      return {status:r.status, json:await r.json()};
    }
    const health = await call("GET", "/api/health");
    assert.deepEqual(health.json, {status:"HEALTHY", storageMode:"cloud"});
    assert.equal((await call("POST","/api/auth/register",{email:"other@example.test",password:"TestPassword!1"})).status,403);
    const login = await call("POST","/api/auth/login",{email:config.adminEmail,password:config.adminPassword});
    assert.equal(login.status,200);
    assert.equal(login.json.user.role,"SUPER_ADMIN");
    const token=login.json.token;
    assert.equal((await call("GET","/api/workflows")).status,401);
    const created=await call("POST","/api/workflows",{name:"Cloud Test Workflow",nodes:[{id:"t",type:"MANUAL_TRIGGER",config:{samplePayload:"ok"}}],edges:[]},token);
    assert.equal(created.status,201,JSON.stringify(created.json));
    const run=await call("POST","/api/workflows/"+created.json.workflow.id+"/run",{},token);
    assert.equal(run.status,200,JSON.stringify(run.json));
    assert.equal(run.json.status,"SUCCESS");
    const history=await call("GET","/api/executions",undefined,token);
    assert.equal(history.json.executions[0].logs.length,1);
    const backup=await call("POST","/api/backups",undefined,token);
    assert.equal(backup.status,201,JSON.stringify(backup.json));
    assert.equal(fs.existsSync(path.join(dir,"must-not-exist")),false);
    await app.close(); app=null;
    base=await launch();
    // Session survives a cold start, unlike an in-memory backend.
    assert.equal((await call("GET","/api/workflows",undefined,token)).json.workflows[0].name,"Cloud Test Workflow");
    const restore=await call("POST","/api/backups/"+backup.json.id+"/restore",{},token);
    assert.equal(restore.status,200,JSON.stringify(restore.json));
    assert.equal((await call("GET","/api/executions",undefined,token)).json.executions[0].status,"SUCCESS");
  } finally {
    if(app) await app.close();
    fs.rmSync(dir,{recursive:true,force:true});
  }
});

test("new cloud database refuses weak/missing administrator password", async () => {
  const client=testClient(":memory:");
  try {
    await assert.rejects(initializeCloudDatabase(client,{adminEmail:"admin@example.test"}), /at least 12 characters/);
  } finally { client.close(); }
});

test("cloud operator password rotation is one-use and revokes prior sessions", async () => {
  const client=testClient(":memory:");
  const original={adminEmail:"admin@example.test",adminPassword:"OriginalTest!123"};
  const reset={...original,adminPassword:"NewTestPassword!123",adminPasswordRotationId:"a".repeat(32)};
  let db;
  try {
    ({db}=await initializeCloudDatabase(client, original));
    const {verifyPassword}=require("../security");
    const admin=await db.prepare("SELECT * FROM users WHERE email=?").get(original.adminEmail);
    await db.prepare("INSERT INTO sessions (token_hash,user_id,expires_at,created_at) VALUES (?,?,?,?)").run("old",admin.id,Date.now()+60000,Date.now());
    await initializeCloudDatabase(client,reset);
    const updated=await db.prepare("SELECT * FROM users WHERE id=?").get(admin.id);
    assert.equal(verifyPassword(reset.adminPassword,updated.password_hash),true);
    assert.equal(verifyPassword(original.adminPassword,updated.password_hash),false);
    assert.equal(await db.prepare("SELECT * FROM sessions WHERE token_hash=?").get("old"),undefined);
    await db.prepare("INSERT INTO sessions (token_hash,user_id,expires_at,created_at) VALUES (?,?,?,?)").run("new",admin.id,Date.now()+60000,Date.now());
    await initializeCloudDatabase(client,reset);
    assert.ok(await db.prepare("SELECT * FROM sessions WHERE token_hash=?").get("new"));
    const logs=await db.prepare("SELECT * FROM audit_logs WHERE action='ADMIN_PASSWORD_ROTATED'").all();
    assert.equal(logs.length,1);
    assert.equal((await db.prepare("SELECT password_hash FROM users WHERE id=?").get(admin.id)).password_hash,updated.password_hash);
  } finally { client.close(); }
});

test("serverless JSON request parsing accepts pre-parsed bodies without consuming the stream", async () => {
  const {readJsonBody}=require("../server");
  const payload={email:"qa@example.test",password:"TestPassword123!"};
  assert.deepEqual(await readJsonBody({headers:{},body:payload,readableEnded:true}),payload);
  assert.deepEqual(await readJsonBody({headers:{},body:JSON.stringify(payload),readableEnded:true}),payload);
  await assert.rejects(readJsonBody({headers:{},body:payload,readableEnded:true},8), /Payload too large/);
  await assert.rejects(readJsonBody({headers:{},body:[],readableEnded:true}), /Expected a JSON object/);
  assert.deepEqual(await readJsonBody({headers:{},readableEnded:true}),{});
});

test("operator smoke verifies auth, two connected nodes, persistence, admin and logout exactly once", async () => {
  const client=testClient(":memory:");
  try {
    const {runCloudSmokeTest}=require("../cloud-smoke");
    const config={adminEmail:"qa@example.test",adminPassword:"QATestPassword!123"};
    const {db,adminBoot}=await initializeCloudDatabase(client, config);
    const app=createAiflowServer({db,adminBoot,cloud:true});
    const input={id:"c".repeat(32),email:config.adminEmail,password:config.adminPassword};
    assert.equal((await runCloudSmokeTest(app,input)).status,"PASS");
    assert.equal(await runCloudSmokeTest(app,input),null);
    assert.equal((await db.prepare("SELECT COUNT(*) AS count FROM workflows").get()).count,1);
    assert.equal((await db.prepare("SELECT COUNT(*) AS count FROM sessions").get()).count,0);
  } finally { client.close(); }
});
