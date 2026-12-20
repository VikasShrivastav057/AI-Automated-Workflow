"use strict";

const { describe, it, before, after } = require("node:test");
const assert = require("node:assert/strict");
const http = require("node:http");
const os = require("node:os");
const path = require("node:path");
const fs = require("node:fs");
const { createAiflowServer } = require("../server");
const { loadEnv } = require("../env");

loadEnv();

const ADMIN_EMAIL = "vikas.shrivastav524@gmail.com";
const ADMIN_PASS = "AdminPass!1234";
const USER_A_EMAIL = "alice@example.com";
const USER_A_PASS = "AlicePass!1234";
const USER_B_EMAIL = "bob@example.com";
const USER_B_PASS = "BobPass!1234";
const MOCK_SECRET = "gsk_mock_test_secret_value_never_leak_99999";

async function reqJson(baseUrl, method, route, { token, body } = {}) {
  const res = await fetch(`${baseUrl}${route}`, {
    method,
    headers: {
      "Content-Type": "application/json",
      ...(token ? { Authorization: `Bearer ${token}` } : {}),
    },
    body: body !== undefined ? JSON.stringify(body) : undefined,
  });
  const text = await res.text();
  let json = {};
  try { json = JSON.parse(text); } catch {}
  return { status: res.status, json, raw: text };
}

describe("Multi-Provider AI Management, Routing & Analytics (Deterministic)", () => {
  let tmpDir;
  let mockGroqServer;
  let mockGroqUrl;
  let mockModelsUrl;
  let app;
  let baseUrl;
  let adminToken;
  let userAToken;
  let userBToken;
  let groqChatCalls = 0;

  before(async () => {
    tmpDir = fs.mkdtempSync(path.join(os.tmpdir(), "aiflow-ai-mgr-"));
    mockGroqServer = http.createServer(async (req, res) => {
      if (req.method === "GET" && req.url === "/openai/v1/models") {
        assert.equal(req.headers.authorization, `Bearer ${MOCK_SECRET}`);
        res.writeHead(200, { "Content-Type": "application/json" });
        res.end(JSON.stringify({
          data: [
            { id: "openai/gpt-oss-20b", active: true },
            { id: "openai/gpt-oss-120b", active: true },
            { id: "deprecated-model", active: false },
          ],
        }));
        return;
      }
      if (req.method === "POST" && req.url === "/openai/v1/chat/completions") {
        groqChatCalls++;
        const chunks = [];
        for await (const c of req) chunks.push(c);
        const body = JSON.parse(Buffer.concat(chunks).toString("utf8"));
        if (body.messages?.some((m) => String(m.content).includes("FORCE_ERROR"))) {
          res.writeHead(500, { "Content-Type": "application/json" });
          res.end(JSON.stringify({ error: { message: `Upstream error with ${MOCK_SECRET}` } }));
          return;
        }
        res.writeHead(200, { "Content-Type": "application/json" });
        res.end(JSON.stringify({
          model: body.model,
          choices: [{ message: { content: `MOCK_GROQ_OK:${body.model}` } }],
          usage: { prompt_tokens: 12, completion_tokens: 8, total_tokens: 20 },
        }));
        return;
      }
      res.writeHead(404);
      res.end();
    });
    await new Promise((r) => mockGroqServer.listen(0, "127.0.0.1", r));
    const mAddr = mockGroqServer.address();
    mockGroqUrl = `http://127.0.0.1:${mAddr.port}/openai/v1/chat/completions`;
    mockModelsUrl = `http://127.0.0.1:${mAddr.port}/openai/v1/models`;

    app = createAiflowServer({
      dataDir: tmpDir,
      adminEmail: ADMIN_EMAIL,
      adminPassword: ADMIN_PASS,
      allowLocalMock: true,
      groqOpts: {
        apiKey: MOCK_SECRET,
        endpoint: mockGroqUrl,
      },
    });
    const addr = await app.start(0, "127.0.0.1");
    baseUrl = `http://127.0.0.1:${addr.port}`;

    const aLogin = await reqJson(baseUrl, "POST", "/api/auth/login", { body: { email: ADMIN_EMAIL, password: ADMIN_PASS } });
    assert.equal(aLogin.status, 200);
    adminToken = aLogin.json.token;

    const uAReg = await reqJson(baseUrl, "POST", "/api/auth/register", { body: { email: USER_A_EMAIL, password: USER_A_PASS } });
    assert.equal(uAReg.status, 201);
    userAToken = uAReg.json.token;

    const uBReg = await reqJson(baseUrl, "POST", "/api/auth/register", { body: { email: USER_B_EMAIL, password: USER_B_PASS } });
    assert.equal(uBReg.status, 201);
    userBToken = uBReg.json.token;
  });

  after(async () => {
    await app.close();
    await new Promise((r) => mockGroqServer.close(r));
    fs.rmSync(tmpDir, { recursive: true, force: true });
  });

  it("enforces authentication and hides API keys on /api/ai/providers", async () => {
    const unauth = await reqJson(baseUrl, "GET", "/api/ai/providers");
    assert.equal(unauth.status, 401);

    const probed = await reqJson(baseUrl, "GET", "/api/ai/providers?probe=true", { token: userAToken });
    assert.equal(probed.status, 200);
    assert.equal(probed.raw.includes(MOCK_SECRET), false);
    assert.equal(probed.json.autoSwitch, false);
    const groq = probed.json.providers.find((p) => p.id === "GROQ");
    const gemini = probed.json.providers.find((p) => p.id === "GEMINI");
    assert.equal(groq.defaultModel, "openai/gpt-oss-20b");
    assert.equal(groq.reachable, true);
    assert.equal(groq.executionMode, "MOCK");
    assert.equal(gemini.defaultModel, "gemini-4-hydrogen");
    assert.equal(gemini.fallbackModel, "gemini-3.5-flash-lite");
    assert.equal(gemini.executionMode, "ON_DEVICE_ANDROID");
  });

  it("returns real active models from Groq /models and preserved Gemini models without inventing IDs", async () => {
    const groqModels = await reqJson(baseUrl, "GET", "/api/ai/providers/groq/models", { token: userAToken });
    assert.equal(groqModels.status, 200);
    assert.deepEqual(groqModels.json.models, ["openai/gpt-oss-120b", "openai/gpt-oss-20b"]);
    assert.equal(groqModels.raw.includes(MOCK_SECRET), false);

    const geminiModels = await reqJson(baseUrl, "GET", "/api/ai/providers/gemini/models", { token: userAToken });
    assert.equal(geminiModels.status, 200);
    assert.deepEqual(geminiModels.json.models, ["gemini-4-hydrogen", "gemini-3.5-flash-lite"]);

    const bad = await reqJson(baseUrl, "GET", "/api/ai/providers/unknown/models", { token: userAToken });
    assert.equal(bad.status, 400);
  });

  it("protects PUT /api/ai/providers strictly for SUPER_ADMIN and validates model names", async () => {
    const forbidden = await reqJson(baseUrl, "PUT", "/api/ai/providers", {
      token: userAToken,
      body: { providers: { GROQ: { enabled: false } } },
    });
    assert.equal(forbidden.status, 403);

    const badGemini = await reqJson(baseUrl, "PUT", "/api/ai/providers", {
      token: adminToken,
      body: { providers: { GEMINI: { defaultModel: "invented-gemini-99" } } },
    });
    assert.equal(badGemini.status, 400);

    const ok = await reqJson(baseUrl, "PUT", "/api/ai/providers", {
      token: adminToken,
      body: { providers: { GROQ: { defaultModel: "openai/gpt-oss-120b" } } },
    });
    assert.equal(ok.status, 200);
    assert.equal(ok.json.providers.find((p) => p.id === "GROQ").defaultModel, "openai/gpt-oss-120b");

    // Restore default openai/gpt-oss-20b
    const restore = await reqJson(baseUrl, "PUT", "/api/ai/providers", {
      token: adminToken,
      body: { providers: { GROQ: { defaultModel: "openai/gpt-oss-20b" } } },
    });
    assert.equal(restore.status, 200);
  });

  it("routes per-agent requests strictly without silent fallback between Groq and Gemini", async () => {
    const groqAgent = await reqJson(baseUrl, "POST", "/api/agents", {
      token: userAToken,
      body: { name: "Alice Groq", provider: "GROQ", modelName: "openai/gpt-oss-20b" },
    });
    assert.equal(groqAgent.status, 201);

    const geminiAgent = await reqJson(baseUrl, "POST", "/api/agents", {
      token: userAToken,
      body: { name: "Alice Gemini", provider: "GEMINI", modelName: "gemini-4-hydrogen" },
    });
    assert.equal(geminiAgent.status, 201);

    // User A routes via Groq agent -> succeeds
    const rGroq = await reqJson(baseUrl, "POST", "/api/ai/route", {
      token: userAToken,
      body: { agentId: groqAgent.json.agent.id, prompt: "Hello Groq" },
    });
    assert.equal(rGroq.status, 200);
    assert.equal(rGroq.json.provider, "GROQ");
    assert.equal(rGroq.json.autoSwitched, false);
    assert.equal(rGroq.json.usage.promptTokens, 12);
    assert.equal(rGroq.json.usage.completionTokens, 8);
    assert.equal(rGroq.json.text, "MOCK_GROQ_OK:openai/gpt-oss-20b");

    // User A routes via Gemini agent -> explicit ON_DEVICE_ANDROID, ZERO Groq call!
    const callsBefore = groqChatCalls;
    const rGem = await reqJson(baseUrl, "POST", "/api/ai/route", {
      token: userAToken,
      body: { agentId: geminiAgent.json.agent.id, prompt: "Hello Gemini" },
    });
    assert.equal(rGem.status, 422);
    assert.equal(rGem.json.provider, "GEMINI");
    assert.equal(rGem.json.executionMode, "ON_DEVICE_ANDROID");
    assert.equal(rGem.json.autoSwitched, false);
    assert.equal(groqChatCalls, callsBefore);

    // User B cannot route using User A's agent
    const crossUser = await reqJson(baseUrl, "POST", "/api/ai/route", {
      token: userBToken,
      body: { agentId: groqAgent.json.agent.id, prompt: "Hijack" },
    });
    assert.equal(crossUser.status, 403);
  });

  it("blocks disabled providers on both /api/ai/route and /api/ai/groq/generate with no fallback", async () => {
    const disGroq = await reqJson(baseUrl, "PUT", "/api/ai/providers", {
      token: adminToken,
      body: { providers: { GROQ: { enabled: false }, GEMINI: { enabled: false } } },
    });
    assert.equal(disGroq.status, 200);

    const callsBefore = groqChatCalls;
    const r1 = await reqJson(baseUrl, "POST", "/api/ai/groq/generate", {
      token: userAToken,
      body: { prompt: "Should be blocked" },
    });
    assert.equal(r1.status, 403);
    assert.equal(r1.json.executionMode, "DISABLED");

    const r2 = await reqJson(baseUrl, "POST", "/api/ai/route", {
      token: userAToken,
      body: { provider: "GROQ", prompt: "Should be blocked" },
    });
    assert.equal(r2.status, 403);
    assert.equal(r2.json.autoSwitched, false);

    const r3 = await reqJson(baseUrl, "POST", "/api/ai/route", {
      token: userAToken,
      body: { provider: "GEMINI", prompt: "Should be blocked" },
    });
    assert.equal(r3.status, 403);
    assert.equal(r3.json.executionMode, "DISABLED");
    assert.equal(groqChatCalls, callsBefore);

    // Re-enable both
    await reqJson(baseUrl, "PUT", "/api/ai/providers", {
      token: adminToken,
      body: { providers: { GROQ: { enabled: true }, GEMINI: { enabled: true } } },
    });
  });

  it("records real failures with secret redaction and isolates analytics per user", async () => {
    const failRes = await reqJson(baseUrl, "POST", "/api/ai/route", {
      token: userBToken,
      body: { provider: "GROQ", prompt: "FORCE_ERROR" },
    });
    assert.equal(failRes.status, 500);
    assert.equal(failRes.raw.includes(MOCK_SECRET), false);

    // User A sees only User A's records and cannot request scope=all
    const denyAll = await reqJson(baseUrl, "GET", "/api/ai/analytics?scope=all", { token: userAToken });
    assert.equal(denyAll.status, 403);

    const aAnalytics = await reqJson(baseUrl, "GET", "/api/ai/analytics", { token: userAToken });
    assert.equal(aAnalytics.status, 200);
    assert.equal(aAnalytics.json.scope, "USER_SCOPED");
    assert.equal(aAnalytics.json.totals.successCount, 1);
    assert.equal(aAnalytics.json.totals.promptTokens, 12);
    assert.equal(aAnalytics.json.totals.completionTokens, 8);
    assert.equal(aAnalytics.json.totals.totalTokens, 20);
    assert.ok(aAnalytics.json.totals.failureCount >= 3); // gemini + disabled calls
    assert.equal(aAnalytics.raw.includes(MOCK_SECRET), false);

    // Super Admin with scope=all sees both Alice and Bob
    const admAll = await reqJson(baseUrl, "GET", "/api/ai/analytics?scope=all", { token: adminToken });
    assert.equal(admAll.status, 200);
    assert.equal(admAll.json.scope, "ALL_USERS");
    assert.ok(admAll.json.totals.totalRequests > aAnalytics.json.totals.totalRequests);
    assert.ok(admAll.json.history.some((h) => h.ownerEmail === USER_B_EMAIL));
    assert.ok(admAll.json.providers.some((p) => p.provider === "GROQ"));
    assert.ok(admAll.json.providers.some((p) => p.provider === "GEMINI"));
  });
});

describe("Groq Live Multi-Provider Verification (controlled 1 models + 1 generate)", () => {
  it("lists real Groq models, runs 1 live openai/gpt-oss-20b call, and stores real SQLite analytics", async (t) => {
    const liveKey = (process.env.GROQ_API_KEY || "").trim();
    if (!liveKey) {
      t.skip("GROQ_API_KEY not configured in environment");
      return;
    }
    const tmpDir = fs.mkdtempSync(path.join(os.tmpdir(), "aiflow-ai-live-"));
    const app = createAiflowServer({
      dataDir: tmpDir,
      adminEmail: ADMIN_EMAIL,
      adminPassword: ADMIN_PASS,
    });
    try {
      const addr = await app.start(0, "127.0.0.1");
      const baseUrl = `http://127.0.0.1:${addr.port}`;
      const login = await reqJson(baseUrl, "POST", "/api/auth/login", { body: { email: ADMIN_EMAIL, password: ADMIN_PASS } });
      assert.equal(login.status, 200);
      const token = login.json.token;

      const modelsRes = await reqJson(baseUrl, "GET", "/api/ai/providers/groq/models", { token });
      assert.equal(modelsRes.status, 200);
      assert.equal(modelsRes.json.executionMode, "LIVE");
      assert.ok(modelsRes.json.models.includes("openai/gpt-oss-20b"), "Expected active openai/gpt-oss-20b in live Groq /models");
      assert.equal(modelsRes.raw.includes(liveKey), false);

      const routeRes = await reqJson(baseUrl, "POST", "/api/ai/route", {
        token,
        body: { provider: "GROQ", model: "openai/gpt-oss-20b", prompt: "Reply with the exact word: LIVE_OK", maxTokens: 256 },
      });
      assert.equal(routeRes.status, 200);
      assert.equal(routeRes.json.executionMode, "LIVE");
      assert.equal(routeRes.json.model, "openai/gpt-oss-20b");
      assert.ok(routeRes.json.text.length > 0);
      assert.ok(routeRes.json.usage.totalTokens > 0);
      assert.equal(routeRes.raw.includes(liveKey), false);

      const analytics = await reqJson(baseUrl, "GET", "/api/ai/analytics", { token });
      assert.equal(analytics.status, 200);
      assert.equal(analytics.json.totals.successCount, 1);
      assert.equal(analytics.json.totals.totalTokens, routeRes.json.usage.totalTokens);
      assert.equal(analytics.raw.includes(liveKey), false);
    } finally {
      await app.close();
      fs.rmSync(tmpDir, { recursive: true, force: true });
    }
  });
});
