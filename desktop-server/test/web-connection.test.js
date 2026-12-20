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
