"use strict";

const { test } = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs");
const os = require("node:os");
const path = require("node:path");
const { createAiflowServer } = require("../server");

test("desktop web connection allows only the configured origin and keeps authenticated state local", async () => {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), "aiflow-web-"));
  const origin = "https://desktop-server-zeta.vercel.app";
  const app = createAiflowServer({ dataDir: dir, allowedOrigins: origin, adminEmail: "admin@example.test", adminPassword: "TestOnly123!" });
  const address = await app.start(0);
  const base = 'http://127.0.0.1:' + address.port;
  try {
    const preflight = (from) => fetch(base + "/api/auth/login", { method: "OPTIONS", headers: { Origin: from, "Access-Control-Request-Method": "POST", "Access-Control-Request-Private-Network": "true" } });
    const allowed = await preflight(origin);
    assert.equal(allowed.status, 204);
    assert.equal(allowed.headers.get("access-control-allow-origin"), origin);
    assert.equal(allowed.headers.get("access-control-allow-private-network"), "true");
    const denied = await preflight("https://untrusted.example");
    assert.equal(denied.headers.get("access-control-allow-origin"), null);
    assert.equal(denied.headers.get("access-control-allow-private-network"), null);
    const health = await fetch(base + "/api/health", { headers: { Origin: origin } });
    assert.equal(health.headers.get("access-control-allow-origin"), origin);
    assert.equal((await health.json()).status, "HEALTHY");
    const login = await fetch(base + "/api/auth/login", { method: "POST", headers: { Origin: origin, "Content-Type": "application/json" }, body: JSON.stringify({ email: "admin@example.test", password: "TestOnly123!" }) });
    assert.equal(login.status, 200);
    const { token, user } = await login.json();
    assert.equal(user.role, "SUPER_ADMIN");
    assert.ok(token);
    const workflows = await fetch(base + "/api/workflows", { headers: { Origin: origin, Authorization: "Bearer " + token } });
    assert.equal(workflows.status, 200);
    assert.deepEqual((await workflows.json()).workflows, []);
    assert.ok(fs.existsSync(path.join(dir, "aiflow.sqlite")));
  } finally {
    await app.close();
    fs.rmSync(dir, { recursive: true, force: true });
  }
});

test("unlabelled starter workflow nodes run, branch, and write valid logs", async () => {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), "aiflow-unlabelled-"));
  const app = createAiflowServer({ dataDir: dir, adminEmail: "admin@example.test", adminPassword: "TestOnly123!" });
  const addr = await app.start(0);
  const base = "http://127.0.0.1:" + addr.port;
  try {
    const login = await fetch(base + "/api/auth/login", {
      method: "POST", headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ email: "admin@example.test", password: "TestOnly123!" }),
    });
    const auth = { Authorization: "Bearer " + (await login.json()).token, "Content-Type": "application/json" };
    const create = await fetch(base + "/api/workflows", {
      method: "POST", headers: auth, body: JSON.stringify({
        name: "Unlabelled starter", triggerType: "MANUAL", requiresApproval: false,
        nodes: [
          { id: "t1", type: "MANUAL_TRIGGER", config: { samplePayload: "ok" } },
          { id: "c1", type: "IF_CONDITION", config: { left: "{{t1.output}}", operator: "equals", right: "ok" } },
          { id: "y1", type: "TRANSFORM_JSON", config: { template: "TRUE branch" } },
          { id: "n1", type: "TRANSFORM_JSON", config: { template: "FALSE branch" } },
        ],
        edges: [
          { id: "e1", fromNodeId: "t1", toNodeId: "c1" },
          { id: "e2", fromNodeId: "c1", toNodeId: "y1", conditionLabel: "true" },
          { id: "e3", fromNodeId: "c1", toNodeId: "n1", conditionLabel: "false" },
        ],
      }),
    });
    assert.equal(create.status, 201);
    const {workflow} = await create.json();
    const run = await fetch(base + "/api/workflows/" + workflow.id + "/run", { method: "POST", headers: auth, body: "{}" });
    const result = await run.json();
    assert.equal(run.status, 200, JSON.stringify(result));
    assert.equal(result.status, "SUCCESS");
    assert.equal(result.logs.length, 4);
    assert.equal(result.logs.find(l => l.nodeId === "n1").status, "SKIPPED");
    assert.ok(result.logs.every(l => typeof l.label === "string" && l.label.length > 0));
  } finally {
    await app.close();
    fs.rmSync(dir, { recursive: true, force: true });
  }
});

test("hosted sign-in shows cloud first and keeps advanced desktop settings collapsed",async()=>{
  const vm=require("node:vm");
  const html=fs.readFileSync(path.join(__dirname,"../public/index.html"),"utf8");
  assert.ok(html.indexOf('id="authCard"')<html.indexOf('id="connectionCard"'));
  assert.match(html,/<details id="connectionCard" class="card hide"[^>]*>/);
  assert.doesNotMatch(html,/<details id="connectionCard"[^>]*\bopen\b/);
  const script=html.match(/<script>([\s\S]*?)<\/script>/)[1].split("    function el(")[0];
  const nodes=new Map(),calls=[];
  function get(id){
    if(!nodes.has(id)) nodes.set(id,{disabled:false,value:id==="backendUrl"?"http://127.0.0.1:4321":"",open:false,textContent:"",classList:{remove(){}},listeners:{},addEventListener(event,cb){this.listeners[event]=cb;}});
    return nodes.get(id);
  }
  const origin="https://desktop-server-zeta.vercel.app";
  const ctx=vm.createContext({document:{getElementById:get},location:{hostname:"desktop-server-zeta.vercel.app",origin},URL,AbortSignal,fetch:async(url)=>{
    calls.push(url);
    if(url===origin+"/api/health")return {ok:true,json:async()=>({status:"HEALTHY",storageMode:"cloud"})};
    throw new Error("Failed to fetch");
  }});
  vm.runInContext(script,ctx);
  await new Promise(resolve=>setImmediate(resolve));
  assert.deepEqual(calls,[origin+"/api/health"]);
  assert.equal(get("loginBtn").disabled,false);
  assert.equal(get("connectionCard").open,false);
  assert.match(get("backendState").textContent,/Cloud connected/);
  get("backendUrl").listeners.input();
  assert.equal(get("loginBtn").disabled,false);
  await get("connectBtn").listeners.click();
  assert.equal(get("loginBtn").disabled,false);
  assert.match(get("backendState").textContent,/Cloud connected/);
  assert.equal(vm.runInContext("backendOrigin",ctx),origin);
  assert.match(get("connectionStatus").textContent,/Connection failed/);
});
