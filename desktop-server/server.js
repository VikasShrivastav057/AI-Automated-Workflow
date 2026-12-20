"use strict";

const http = require("node:http");
const fs = require("node:fs");
const path = require("node:path");
const os = require("node:os");
const crypto = require("node:crypto");
const { loadEnv } = require("./env");
loadEnv();
const { openDatabase, logAudit, bootstrapSuperAdmin, recoverInterruptedExecutions } = require("./db");
const {
  hashPassword, verifyPassword, sha256Hex, generateToken,
  verifyWebhookSignature, redactSecrets,
} = require("./security");
const { runWorkflowExecution, topologicalSort } = require("./engine");
const { tickScheduler, tickCloudDaily } = require("./scheduler");
const browserJobs = require("./browser-jobs");
const { callGroq, DEFAULT_GROQ_MODEL } = require("./adapters/groq");
const {
  getProviderConfig,
  updateProviderConfig,
  getProviderStatus,
  listProviderModels,
  recordAiUsage,
  getAiAnalytics,
  routeAiRequest,
} = require("./aiProviderService");

const SESSION_TTL_MS = 24 * 3600_000;
const MAX_JSON_BYTES = 1024 * 1024; // 1 MB hard request limit

function readBody(req, maxBytes = MAX_JSON_BYTES) {
  return new Promise((resolve, reject) => {
    let size = 0;
    const chunks = [];
    req.on("data", (chunk) => {
      size += chunk.length;
      if (size > maxBytes) {
        reject(Object.assign(new Error("Payload too large"), { statusCode: 413 }));
        req.destroy();
        return;
      }
      chunks.push(chunk);
    });
    req.on("end", () => resolve(Buffer.concat(chunks).toString("utf8")));
    req.on("error", reject);
  });
}

// A Vercel Node request may already have a parsed JSON body. Preserve raw
// stream handling for signed webhooks, which must verify the exact bytes.
async function readJsonBody(req, maxBytes = MAX_JSON_BYTES) {
  const declaredLength = Number(req.headers?.["content-length"] || 0);
  if (declaredLength > maxBytes) throw Object.assign(new Error("Payload too large"), { statusCode: 413 });
  let parsed = req.body;
  if (parsed === undefined) {
    const raw = req.readableEnded ? "" : await readBody(req, maxBytes);
    parsed = JSON.parse(raw || "{}");
  } else {
    const raw = Buffer.isBuffer(parsed) ? parsed.toString("utf8") :
      typeof parsed === "string" ? parsed : JSON.stringify(parsed);
    if (Buffer.byteLength(raw) > maxBytes) throw Object.assign(new Error("Payload too large"), { statusCode: 413 });
    if (typeof parsed === "string" || Buffer.isBuffer(parsed)) parsed = JSON.parse(raw || "{}");
  }
  if (!parsed || typeof parsed !== "object" || Array.isArray(parsed)) throw Object.assign(new Error("Expected a JSON object."), { statusCode: 400 });
  return parsed;
}

function sendJson(res, status, data, origin) {
  const body = JSON.stringify(data);
  const headers = {
    "Content-Type": "application/json; charset=utf-8",
    "X-Content-Type-Options": "nosniff",
    "X-Frame-Options": "DENY",
    "Referrer-Policy": "no-referrer",
    "Cache-Control": "no-store",
  };
  if (origin) headers["Access-Control-Allow-Origin"] = origin;
  res.writeHead(status, headers);
  res.end(body);
}

function safeUser(row) {
  if (!row) return null;
  return {
    id: row.id,
    email: row.email,
    displayName: row.display_name,
    workspaceName: row.workspace_name,
    role: row.role,
    status: row.status,
    permissions: JSON.parse(row.permissions_json || "[]"),
    createdAt: row.created_at,
    updatedAt: row.updated_at,
  };
}

function createAiflowServer(opts = {}) {
  const defaultDataRoot = opts.dataDir || process.env.AIFLOW_DATA_DIR || path.join(__dirname, "data");
  const dbPath = opts.dbPath || process.env.AIFLOW_DB_PATH || path.join(defaultDataRoot, "aiflow.sqlite");
  const backupDir = path.resolve(opts.backupDir || process.env.AIFLOW_BACKUP_DIR || path.join(defaultDataRoot, "backups"));
  if (!opts.cloud) fs.mkdirSync(backupDir, { recursive: true });
  const allowedOrigins = (opts.allowedOrigins ?? process.env.AIFLOW_ALLOWED_ORIGINS ?? "http://127.0.0.1:4321,http://localhost:4321")
    .split(",").map((s) => s.trim()).filter(Boolean);
  const allowLocalMock = opts.allowLocalMock ?? (process.env.AIFLOW_ALLOW_LOCAL_HTTP_MOCKS === "true");
  const groqOpts = opts.groqOpts || {};
  const rateLimitMax = Number(opts.rateLimitMax ?? process.env.AIFLOW_RATE_LIMIT_MAX ?? 300);
  const authRateLimitMax = Number(opts.authRateLimitMax ?? process.env.AIFLOW_AUTH_RATE_LIMIT_MAX ?? 30);
  const rateBuckets = new Map();

  async function checkRateLimit(key, maxPerMin) {
    if (!maxPerMin || maxPerMin <= 0) return true;
    const now = Date.now();
    if (opts.cloud) {
      const minute = Math.floor(now / 60000);
      const row = await db.prepare(
        "INSERT INTO cloud_rate_limits (bucket,minute_slot,hits) VALUES (?,?,1) ON CONFLICT(bucket) DO UPDATE SET hits=CASE WHEN minute_slot=excluded.minute_slot THEN hits+1 ELSE 1 END, minute_slot=excluded.minute_slot RETURNING hits"
      ).get(sha256Hex(key), minute);
      return Number(row.hits) <= maxPerMin;
    }
    const winStart = now - 60_000;
    const arr = (rateBuckets.get(key) || []).filter((t) => t > winStart);
    if (arr.length >= maxPerMin) {
      rateBuckets.set(key, arr);
      return false;
    }
    arr.push(now);
    rateBuckets.set(key, arr);
    return true;
  }

  const db = opts.db || openDatabase(dbPath);
  const adminBoot = opts.adminBoot || bootstrapSuperAdmin(db, {
    adminEmail: opts.adminEmail || process.env.AIFLOW_ADMIN_EMAIL || "vikas.shrivastav524@gmail.com",
    adminPassword: opts.adminPassword || process.env.AIFLOW_ADMIN_PASSWORD,
  });
  const recoveredCount = opts.cloud ? 0 : recoverInterruptedExecutions(db);
  const activeControllers = new Map();
  const cancelledExecs = new Set();

  async function getSessionUser(req) {
    const auth = req.headers.authorization || "";
    if (!auth.startsWith("Bearer ")) return null;
    const token = auth.slice(7).trim();
    if (!token) return null;
    const tokenHash = sha256Hex(token);
    const row = (await db.prepare(
      `SELECT u.*, s.expires_at FROM sessions s JOIN users u ON u.id = s.user_id WHERE s.token_hash = ?`
    ).get(tokenHash));
    if (!row) return null;
    if (row.expires_at < Date.now()) {
      (await db.prepare("DELETE FROM sessions WHERE token_hash = ?").run(tokenHash));
      return null;
    }
    if (row.status !== "ACTIVE") return null;
    return row;
  }

  async function requireAuth(req, res, origin) {
    const user = (await getSessionUser(req));
    if (!user) {
      sendJson(res, 401, { error: "Authentication required." }, origin);
      return null;
    }
    return user;
  }

  async function requireSuperAdmin(req, res, origin) {
    const user = (await requireAuth(req, res, origin));
    if (!user) return null;
    if (user.role !== "SUPER_ADMIN") {
      (await logAudit(db, { userId: user.id, actorEmail: user.email, action: "ADMIN_ACCESS_DENIED", target: req.url, summary: "Non-admin attempted Super Admin endpoint", severity: "SECURITY" }));
      sendJson(res, 403, { error: "Forbidden: SUPER_ADMIN role required (server-enforced)." }, origin);
      return null;
    }
    return user;
  }

  async function createSession(userId) {
    const token = generateToken(32);
    const now = Date.now();
    (await db.prepare("INSERT INTO sessions (token_hash, user_id, expires_at, created_at) VALUES (?, ?, ?, ?)")
      .run(sha256Hex(token), userId, now + SESSION_TTL_MS, now));
    return token;
  }

  const server = http.createServer(async (req, res) => {
    const reqOrigin = req.headers.origin;
    const workerRoute = /^\/api\/browser\/worker\/(?:jobs(?:\/[A-Za-z0-9_-]+\/(?:claim|check|finish))?)$/.test(new URL(req.url||"/","http://localhost").pathname);
    const workerExtensionOrigin=workerRoute && /^chrome-extension:\/\/[a-p]{32}$/.test(reqOrigin||"");
    const corsOrigin = reqOrigin && (allowedOrigins.includes(reqOrigin)||workerExtensionOrigin) ? reqOrigin : null;

    if (req.method === "OPTIONS") {
      res.writeHead(204, {
        ...(corsOrigin ? { "Access-Control-Allow-Origin": corsOrigin } : {}),
        ...(corsOrigin && req.headers["access-control-request-private-network"] === "true"
          ? { "Access-Control-Allow-Private-Network": "true" } : {}),
        "Vary": "Origin, Access-Control-Request-Private-Network",
        "Access-Control-Allow-Methods": "GET,POST,PUT,PATCH,DELETE,OPTIONS",
        "Access-Control-Allow-Headers": "Content-Type,Authorization,X-AIFlow-Signature,X-Idempotency-Key",
      });
      res.end();
      return;
    }

    const urlObj = new URL(req.url || "/", `http://${req.headers.host || "127.0.0.1"}`);
    const pathname = urlObj.pathname;
    const forwardedIp = opts.cloud && process.env.VERCEL ? String(req.headers["x-vercel-forwarded-for"] || "").split(",")[0].trim() : "";
    const clientIp = forwardedIp || req.socket?.remoteAddress || "127.0.0.1";

    // Strict CSRF/Origin guard on state-changing requests when an Origin header is present
    if (reqOrigin && ["POST", "PUT", "PATCH", "DELETE"].includes(req.method) && !pathname.startsWith("/api/webhooks/")) {
      const hostOrigin = `http://${req.headers.host || "127.0.0.1"}`;
      const hostOriginHttps = `https://${req.headers.host || "127.0.0.1"}`;
      if (!workerExtensionOrigin && !allowedOrigins.includes(reqOrigin) && reqOrigin !== hostOrigin && reqOrigin !== hostOriginHttps) {
        return sendJson(res, 403, { error: "Cross-origin state-changing request rejected." }, null);
      }
    }

    try {
    // Per-IP rate limiting (shared database in cloud mode).
    if (pathname.startsWith("/api/")) {
      const isAuthPath = pathname.startsWith("/api/auth/");
      const bucketKey = `${clientIp}:${isAuthPath ? "auth" : "api"}`;
      const limit = isAuthPath ? authRateLimitMax : rateLimitMax;
      if (!(await checkRateLimit(bucketKey, limit))) {
        res.setHeader("Retry-After", "60");
        return sendJson(res, 429, { error: "Rate limit exceeded. Retry later." }, corsOrigin);
      }
    }

      // ── Static Responsive Desktop/Web UI ──────────────────────────
      if (req.method === "GET" && (pathname === "/" || pathname === "/index.html")) {
        const htmlPath = path.join(__dirname, "public", "index.html");
        if (fs.existsSync(htmlPath)) {
          res.writeHead(200, { "Content-Type": "text/html; charset=utf-8", "X-Content-Type-Options": "nosniff" });
          res.end(fs.readFileSync(htmlPath, "utf8"));
          return;
        }
      }

      // ── Public Health & Storage Boundary Map ──────────────────────
      if (req.method === "GET" && pathname === "/api/health") {
        const storageMode = opts.cloud ? "cloud" : "desktop";
        if (opts.cloud && !(await getSessionUser(req))) {
          // Public readiness must not expose cross-user counts or infrastructure details.
          return sendJson(res, 200, { status: "HEALTHY", storageMode }, corsOrigin);
        }
        const mem = process.memoryUsage();
        const wfCount = (await db.prepare("SELECT COUNT(*) AS c FROM workflows").get()).c;
        const execCount = (await db.prepare("SELECT COUNT(*) AS c FROM executions").get()).c;
        const userCount = (await db.prepare("SELECT COUNT(*) AS c FROM users").get()).c;
        return sendJson(res, 200, {
          status: "HEALTHY",
          storageMode,
          runtime: `Node.js ${process.version}`,
          storageBoundary: {
            desktopLocal: "SQLite (node:sqlite DatabaseSync WAL)",
            androidLocal: "Android Keystore AES-256-GCM + app-private filesDir",
            cloud: opts.cloud ? "Turso SQLite (persistent, owner-scoped web data)" : "Firebase Firestore (separate owner-isolated sync)",
          },
          metrics: {
            rssMb: Math.round(mem.rss / 1048576),
            heapUsedMb: Math.round(mem.heapUsed / 1048576),
            cpuCores: os.cpus().length,
            uptimeSec: Math.round(process.uptime()),
            recoveredOnBoot: recoveredCount,
            workflows: wfCount,
            executions: execCount,
            users: userCount,
          },
        }, corsOrigin);
      }

      // ── Auth Routes ───────────────────────────────────────────────
      if (req.method === "POST" && pathname === "/api/auth/register") {
        const regCfg = (await db.prepare("SELECT value_json FROM app_config WHERE key = 'registration_enabled'").get());
        if (regCfg && JSON.parse(regCfg.value_json) === false) {
          return sendJson(res, 403, { error: "Self-registration is disabled by Super Admin." }, corsOrigin);
        }
        const body = await readJsonBody(req);
        const email = String(body.email || "").trim().toLowerCase();
        const password = String(body.password || "");
        const displayName = String(body.displayName || "").trim().slice(0, 80);
        if (!/^[^@\s]+@[^@\s]+\.[^@\s]+$/.test(email)) return sendJson(res, 400, { error: "Valid email required." }, corsOrigin);
        if (password.length < 8) return sendJson(res, 400, { error: "Password must be at least 8 characters." }, corsOrigin);
        if ((await db.prepare("SELECT id FROM users WHERE email = ?").get(email))) {
          return sendJson(res, 409, { error: "Email already registered." }, corsOrigin);
        }
        const id = `usr_${generateToken(8)}`;
        const now = Date.now();
        // Always register as least-privilege USER regardless of email or client-supplied role!
        (await db.prepare(
          "INSERT INTO users (id, email, display_name, workspace_name, password_hash, role, status, created_at, updated_at) VALUES (?, ?, ?, ?, ?, 'USER', 'ACTIVE', ?, ?)"
        ).run(id, email, displayName || email.split("@")[0], String(body.workspaceName || "Personal Workspace").slice(0, 80), hashPassword(password), now, now));
        const token = (await createSession(id));
        (await logAudit(db, { userId: id, actorEmail: email, action: "USER_REGISTERED", target: id, summary: "Registered new USER account", severity: "INFO" }));
        const userRow = (await db.prepare("SELECT * FROM users WHERE id = ?").get(id));
        return sendJson(res, 201, { token, user: safeUser(userRow) }, corsOrigin);
      }

      if (req.method === "POST" && pathname === "/api/auth/login") {
        const body = await readJsonBody(req);
        const email = String(body.email || "").trim().toLowerCase();
        const password = String(body.password || "");
        if (!email || !password) {
          if (opts.cloud) console.warn("AIFlow sign-in request missing required fields", { emailPresent: Boolean(email), passwordPresent: Boolean(password) });
          return sendJson(res, 400, { error: "Enter both your email and password." }, corsOrigin);
        }
        const userRow = (await db.prepare("SELECT * FROM users WHERE email = ?").get(email));
        if (!userRow || !verifyPassword(password, userRow.password_hash)) {
          if (opts.cloud) console.warn("AIFlow sign-in rejected", { accountFound: Boolean(userRow), designatedAdmin: email === adminBoot.email });
          (await logAudit(db, { actorEmail: email || "unknown", action: "LOGIN_FAILED", target: email || "unknown", summary: "Invalid credentials", severity: "SECURITY" }));
          return sendJson(res, 401, { error: "Invalid email or password." }, corsOrigin);
        }
        if (userRow.status !== "ACTIVE") {
          return sendJson(res, 403, { error: "Account is suspended. Contact Super Admin." }, corsOrigin);
        }
        const token = (await createSession(userRow.id));
        (await logAudit(db, { userId: userRow.id, actorEmail: userRow.email, action: "LOGIN_SUCCESS", target: userRow.id, summary: "Authenticated session created", severity: "INFO" }));
        return sendJson(res, 200, { token, user: safeUser(userRow) }, corsOrigin);
      }

      if (req.method === "POST" && pathname === "/api/auth/recover") {
        const body = await readJsonBody(req);
        const email = String(body.email || "").trim().toLowerCase();
        const recToken = String(body.recoveryToken || "").trim();
        const newPassword = String(body.newPassword || "");
        if (newPassword.length < 8) return sendJson(res, 400, { error: "New password must be >= 8 characters." }, corsOrigin);
        const userRow = (await db.prepare("SELECT * FROM users WHERE email = ?").get(email));
        if (!userRow || !userRow.recovery_token_hash || !userRow.recovery_expires_at || userRow.recovery_expires_at < Date.now()) {
          return sendJson(res, 400, { error: "Invalid or expired recovery token." }, corsOrigin);
        }
        const providedBuf = Buffer.from(sha256Hex(recToken), "utf8");
        const storedBuf = Buffer.from(String(userRow.recovery_token_hash), "utf8");
        if (providedBuf.length !== storedBuf.length || !crypto.timingSafeEqual(providedBuf, storedBuf)) {
          return sendJson(res, 400, { error: "Invalid recovery token." }, corsOrigin);
        }
        (await db.prepare("UPDATE users SET password_hash = ?, recovery_token_hash = NULL, recovery_expires_at = NULL, updated_at = ? WHERE id = ?")
          .run(hashPassword(newPassword), Date.now(), userRow.id));
        (await db.prepare("DELETE FROM sessions WHERE user_id = ?").run(userRow.id));
        (await logAudit(db, { userId: userRow.id, actorEmail: userRow.email, action: "PASSWORD_RECOVERED", target: userRow.id, summary: "Password reset via single-use recovery token", severity: "SECURITY" }));
        return sendJson(res, 200, { ok: true }, corsOrigin);
      }

      if (req.method === "POST" && pathname === "/api/auth/logout") {
        const auth = req.headers.authorization || "";
        if (auth.startsWith("Bearer ")) {
          (await db.prepare("DELETE FROM sessions WHERE token_hash = ?").run(sha256Hex(auth.slice(7).trim())));
        }
        return sendJson(res, 200, { ok: true }, corsOrigin);
      }

      if (req.method === "GET" && pathname === "/api/auth/me") {
        const user = (await requireAuth(req, res, corsOrigin));
        if (!user) return;
        return sendJson(res, 200, { user: safeUser(user) }, corsOrigin);
      }

      // Gmail OAuth state is bound to the authenticated user and consumed once.
      if (pathname === "/api/integrations/gmail/callback" && req.method === "GET") {
        try {
          await require("./adapters/gmail").finish(db,urlObj.searchParams.get("state"),urlObj.searchParams.get("code"));
          return sendJson(res,200,{ok:true,message:"Gmail connected. Close this tab and refresh Integrations."},corsOrigin);
        } catch {
          return sendJson(res,400,{ok:false,error:"Gmail connection failed or was cancelled. Reconnect from AIFlow."},corsOrigin);
        }
      }
      if (pathname === "/api/integrations/api-credentials" && req.method === "GET") {
        const user=await requireAuth(req,res,corsOrigin); if(!user)return;
        const credentials=await db.prepare("SELECT id,name,origin,updated_at FROM api_credentials WHERE user_id=? ORDER BY updated_at DESC").all(user.id);
        return sendJson(res,200,{credentials,configured:/^[a-f0-9]{64}$/i.test(process.env.AIFLOW_CONNECTOR_KEY||"")},corsOrigin);
      }
      if (pathname === "/api/integrations/api-credentials" && req.method === "POST") {
        const user=await requireAuth(req,res,corsOrigin); if(!user)return;
        const b=await readJsonBody(req), name=String(b.name||"").trim().slice(0,80), token=String(b.token||"");
        if(!name||token.length<8||token.length>8192||/[^\x21-\x7e]/.test(token))return sendJson(res,400,{error:"Name and a valid bearer token are required."},corsOrigin);
        const {originOf,seal}=require("./adapters/web-api");
        let origin,encrypted;const id="cred_"+generateToken(10);
        try{origin=originOf(String(b.origin||""));encrypted=seal(token,id,user.id);}catch(e){return sendJson(res,400,{error:e.message},corsOrigin);}
        await db.prepare("INSERT INTO api_credentials(id,user_id,name,origin,token_encrypted,updated_at) VALUES(?,?,?,?,?,?)").run(id,user.id,name,origin,encrypted,Date.now());
        return sendJson(res,201,{credential:{id,name,origin}},corsOrigin);
      }
      const credentialMatch=pathname.match(/^\/api\/integrations\/api-credentials\/([A-Za-z0-9_-]+)$/);
      if(credentialMatch&&req.method==="DELETE"){
        const user=await requireAuth(req,res,corsOrigin);if(!user)return;
        const result=await db.prepare("DELETE FROM api_credentials WHERE id=? AND user_id=?").run(credentialMatch[1],user.id);
        return sendJson(res,result.changes?200:404,result.changes?{ok:true}:{error:"Credential not found."},corsOrigin);
      }

      if (pathname === "/api/integrations/gmail" && req.method === "GET") {
        const user = await requireAuth(req,res,corsOrigin); if (!user) return;
        return sendJson(res,200,await require("./adapters/gmail").status(db,user.id),corsOrigin);
      }
      if (pathname === "/api/integrations/gmail/connect" && req.method === "POST") {
        const user = await requireAuth(req,res,corsOrigin); if (!user) return;
        const gmail = require("./adapters/gmail");
        const bridge = require("./adapters/mail-bridge");
        if ((await bridge.status(db,user.id)).configured) {
          try {return sendJson(res,200,await bridge.connect(db,user.id),corsOrigin);}
          catch {return sendJson(res,503,{error:"Google mail bridge authorization could not be verified."},corsOrigin);}
        }
        if (!gmail.settings().configured) return sendJson(res,503,{error:"Gmail OAuth client ID, client secret and encryption key are required."},corsOrigin);
        return sendJson(res,200,{authorizationUrl:await gmail.begin(db,user.id)},corsOrigin);
      }
      if (pathname === "/api/integrations/gmail/test" && req.method === "POST") {
        const user = await requireAuth(req,res,corsOrigin); if (!user) return;
        const body=await readJsonBody(req);
        if(body.confirm!==true) return sendJson(res,400,{error:"Confirm sending one test message to your own account."},corsOrigin);
        const result=await require("./adapters/gmail").send(db,user.id,{to:user.email,subject:"AIFlow connection test",body:"AIFlow Gmail integration test. No action is required."});
        return sendJson(res,result.ok?200:503,result,corsOrigin);
      }
      if (["/api/integrations/gmail/search","/api/integrations/gmail/preview","/api/integrations/gmail/send-approved"].includes(pathname) && req.method === "POST") {
        const user=await requireAuth(req,res,corsOrigin); if(!user)return;
        const bridge=require("./adapters/mail-bridge");
        const body=await readJsonBody(req);
        try{
          if(pathname.endsWith("/search")){
            const messages=await bridge.search(db,user.id,body.query??"",body.limit??10);
            return sendJson(res,200,{messages},corsOrigin);
          }
          if(pathname.endsWith("/preview"))return sendJson(res,200,await bridge.preview(db,user.id,body),corsOrigin);
          const result=await bridge.approvedSend(db,user.id,body);
          return sendJson(res,result.ok?200:502,result,corsOrigin);
        }catch{return sendJson(res,400,{error:"Gmail request failed. Check connection, input and approval; do not retry an unconfirmed send until you check Gmail."},corsOrigin);}
      }
      if (pathname === "/api/integrations/gmail/disconnect" && req.method === "POST") {
        const user=await requireAuth(req,res,corsOrigin); if (!user) return;
        await require("./adapters/mail-bridge").disconnect(db,user.id);
        await db.prepare("DELETE FROM gmail_credentials WHERE user_id=?").run(user.id);
        await db.prepare("DELETE FROM gmail_oauth_states WHERE user_id=?").run(user.id);
        return sendJson(res,200,{ok:true},corsOrigin);
      }

      // ── Groq Primary AI Backend Service (Key stays server-side) ──
      if (req.method === "GET" && pathname === "/api/ai/groq/status") {
        const user = (await requireAuth(req, res, corsOrigin));
        if (!user) return;
        const cfg = (await getProviderConfig(db));
        const effKey = groqOpts.apiKey !== undefined ? String(groqOpts.apiKey || "").trim() : String(process.env.GROQ_API_KEY || "").trim();
        const configured = Boolean(effKey);
        const enabled = cfg.providers.GROQ.enabled;
        return sendJson(res, 200, {
          provider: "GROQ",
          enabled,
          configured,
          model: cfg.providers.GROQ.defaultModel || DEFAULT_GROQ_MODEL,
          executionMode: !enabled ? "DISABLED" : (configured ? "LIVE" : "CONFIGURATION_REQUIRED"),
        }, corsOrigin);
      }

      if (req.method === "POST" && pathname === "/api/ai/groq/generate") {
        const user = (await requireAuth(req, res, corsOrigin));
        if (!user) return;
        const cfg = (await getProviderConfig(db));
        const body = await readJsonBody(req);
        const prompt = String(body.prompt || "").trim();
        if (!prompt || prompt.length > 16_000) {
          return sendJson(res, 400, { error: "Prompt is required and must be under 16,000 characters." }, corsOrigin);
        }
        const chosenModel = body.model ? String(body.model).slice(0, 80) : cfg.providers.GROQ.defaultModel;
        if (!cfg.providers.GROQ.enabled) {
          const msg = "Provider 'GROQ' is disabled by Super Admin. Automatic provider switching is disabled.";
          (await recordAiUsage(db, {
            userId: user.id,
            provider: "GROQ",
            model: chosenModel,
            executionMode: "DISABLED",
            durationMs: 0,
            success: false,
            errorMessage: msg,
          }));
          (await logAudit(db, {
            userId: user.id,
            actorEmail: user.email,
            action: "GROQ_CALL_DISABLED",
            target: chosenModel,
            summary: "Blocked Groq generate call while provider disabled",
            severity: "WARN",
          }));
          return sendJson(res, 403, {
            ok: false,
            provider: "GROQ",
            model: chosenModel,
            executionMode: "DISABLED",
            text: "",
            parsedJson: null,
            usage: { promptTokens: 0, completionTokens: 0, totalTokens: 0 },
            durationMs: 0,
            error: msg,
          }, corsOrigin);
        }
        const groqRes = await callGroq({
          prompt,
          systemPrompt: body.systemPrompt ? String(body.systemPrompt).slice(0, 4000) : undefined,
          model: chosenModel,
          jsonMode: Boolean(body.jsonMode),
          temperature: body.temperature,
          maxTokens: body.maxTokens,
          timeoutMs: body.timeoutMs,
          maxRetries: 1,
          ...groqOpts,
        });
        (await recordAiUsage(db, {
          userId: user.id,
          provider: "GROQ",
          model: groqRes.model || chosenModel,
          executionMode: groqRes.executionMode,
          promptTokens: groqRes.usage?.promptTokens || 0,
          completionTokens: groqRes.usage?.completionTokens || 0,
          totalTokens: groqRes.usage?.totalTokens || 0,
          durationMs: groqRes.durationMs,
          success: groqRes.ok,
          errorMessage: groqRes.error,
        }));
        (await logAudit(db, {
          userId: user.id,
          actorEmail: user.email,
          action: groqRes.ok ? "GROQ_CALL_OK" : "GROQ_CALL_FAILED",
          target: groqRes.model,
          summary: `${groqRes.executionMode} tokens=${groqRes.usage?.totalTokens || 0} status=${groqRes.statusCode}`,
          severity: groqRes.ok ? "INFO" : "WARN",
        }));
        const status = groqRes.ok ? 200 : (groqRes.executionMode === "CONFIGURATION_REQUIRED" ? 503 : (groqRes.statusCode || 502));
        return sendJson(res, status, {
          ok: groqRes.ok,
          provider: groqRes.provider,
          model: groqRes.model,
          executionMode: groqRes.executionMode,
          text: groqRes.text,
          parsedJson: groqRes.parsedJson,
          usage: groqRes.usage,
          durationMs: groqRes.durationMs,
          error: groqRes.error,
        }, corsOrigin);
      }

      // ── Centralized Multi-Provider AI Management & Analytics ─────
      if (req.method === "GET" && pathname === "/api/ai/providers") {
        const user = (await requireAuth(req, res, corsOrigin));
        if (!user) return;
        const probe = urlObj.searchParams.get("probe") === "true";
        const statusObj = await getProviderStatus(db, { probe, groqOpts });
        return sendJson(res, 200, statusObj, corsOrigin);
      }

      if (req.method === "PUT" && pathname === "/api/ai/providers") {
        const admin = (await requireSuperAdmin(req, res, corsOrigin));
        if (!admin) return;
        const body = await readJsonBody(req);
        const outcome = (await updateProviderConfig(db, body, admin));
        if (!outcome.ok) {
          return sendJson(res, outcome.statusCode || 400, { error: outcome.error }, corsOrigin);
        }
        const statusObj = await getProviderStatus(db, { probe: false, groqOpts });
        return sendJson(res, 200, statusObj, corsOrigin);
      }

      const aiModelsMatch = pathname.match(/^\/api\/ai\/providers\/([A-Za-z0-9_\-]+)\/models$/);
      if (req.method === "GET" && aiModelsMatch) {
        const user = (await requireAuth(req, res, corsOrigin));
        if (!user) return;
        const modelsRes = await listProviderModels(aiModelsMatch[1], groqOpts);
        const status = modelsRes.ok
          ? 200
          : (modelsRes.executionMode === "CONFIGURATION_REQUIRED" ? 503 : (modelsRes.statusCode || 502));
        return sendJson(res, status, modelsRes, corsOrigin);
      }

      if (req.method === "POST" && pathname === "/api/ai/route") {
        const user = (await requireAuth(req, res, corsOrigin));
        if (!user) return;
        const body = await readJsonBody(req);
        const prompt = String(body.prompt || "").trim();
        if (!prompt || prompt.length > 16_000) {
          return sendJson(res, 400, { error: "Prompt is required and must be under 16,000 characters." }, corsOrigin);
        }
        const result = await routeAiRequest(db, {
          user,
          agentId: body.agentId || null,
          provider: body.provider || null,
          model: body.model || null,
          prompt,
          systemPrompt: body.systemPrompt ? String(body.systemPrompt).slice(0, 4000) : undefined,
          jsonMode: Boolean(body.jsonMode),
          temperature: body.temperature,
          maxTokens: body.maxTokens,
          timeoutMs: body.timeoutMs,
          groqOpts,
        });
        const httpStatus = result.statusCode || (result.ok ? 200 : 502);
        return sendJson(res, httpStatus, result, corsOrigin);
      }

      if (req.method === "GET" && pathname === "/api/ai/analytics") {
        const user = (await requireAuth(req, res, corsOrigin));
        if (!user) return;
        const wantsAll = urlObj.searchParams.get("scope") === "all";
        if (wantsAll && user.role !== "SUPER_ADMIN") {
          (await logAudit(db, { userId: user.id, actorEmail: user.email, action: "ADMIN_ACCESS_DENIED", target: req.url, summary: "Non-admin attempted cross-user AI analytics", severity: "SECURITY" }));
          return sendJson(res, 403, { error: "Forbidden: SUPER_ADMIN role required for cross-user analytics." }, corsOrigin);
        }
        const analytics = (await getAiAnalytics(db, {
          userId: user.id,
          isSuperAdmin: user.role === "SUPER_ADMIN",
          scopeAll: wantsAll,
          limit: urlObj.searchParams.get("limit"),
        }));
        return sendJson(res, 200, analytics, corsOrigin);
      }

      // ── Owner-Scoped AI Agents (per-agent provider selection) ────
      if (pathname === "/api/agents" && req.method === "GET") {
        const user = (await requireAuth(req, res, corsOrigin));
        if (!user) return;
        const rows = (await db.prepare("SELECT * FROM agents WHERE user_id = ? ORDER BY updated_at DESC").all(user.id));
        return sendJson(res, 200, { agents: rows.map(formatAgentRow) }, corsOrigin);
      }

      if (pathname === "/api/agents" && req.method === "POST") {
        const user = (await requireAuth(req, res, corsOrigin));
        if (!user) return;
        const body = await readJsonBody(req);
        const name = String(body.name || "").trim().slice(0, 100);
        if (!name) return sendJson(res, 400, { error: "Agent name is required." }, corsOrigin);
        const provider = String(body.provider || (await getProviderConfig(db)).defaultProvider).trim().toUpperCase();
        if (!["GROQ", "GEMINI"].includes(provider)) {
          return sendJson(res, 400, { error: "Unsupported provider. Allowed: GROQ, GEMINI." }, corsOrigin);
        }
        const cfg = (await getProviderConfig(db));
        const modelName = String(body.modelName || cfg.providers[provider].defaultModel).trim().slice(0, 120);
        const id = `ag_${generateToken(6)}`;
        const now = Date.now();
        (await db.prepare(
          "INSERT INTO agents (id, user_id, name, description, objective, provider, model_name, requires_approval, created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)"
        ).run(
          id, user.id, name, String(body.description || "").slice(0, 400),
          String(body.objective || "").slice(0, 1000), provider, modelName,
          body.requiresApproval === false ? 0 : 1, now, now
        ));
        (await logAudit(db, { userId: user.id, actorEmail: user.email, action: "AGENT_CREATED", target: id, summary: `Created '${name}' (${provider}/${modelName})` }));
        return sendJson(res, 201, { agent: formatAgentRow((await db.prepare("SELECT * FROM agents WHERE id = ?").get(id))) }, corsOrigin);
      }

      // ── Inbound Webhook Trigger (HMAC + Idempotency + Size Limit) ─
      const whMatch = pathname.match(/^\/api\/webhooks\/([A-Za-z0-9_\-]+)$/);
      if (req.method === "POST" && whMatch) {
        const workflowId = whMatch[1];
        const raw = await readBody(req, MAX_JSON_BYTES);
        const wf = (await db.prepare("SELECT * FROM workflows WHERE id = ?").get(workflowId));
        if (!wf || wf.status !== "ACTIVE" || wf.trigger_type !== "WEBHOOK") {
          return sendJson(res, 404, { error: "Active webhook workflow not found." }, corsOrigin);
        }
        const secret = wf.webhook_secret || process.env.AIFLOW_WEBHOOK_SECRET || "";
        if (secret) {
          const sig = req.headers["x-aiflow-signature"];
          if (!verifyWebhookSignature(secret, raw, sig)) {
            (await logAudit(db, { userId: wf.user_id, actorEmail: "webhook", action: "WEBHOOK_SIG_INVALID", target: workflowId, summary: "Rejected webhook with invalid HMAC signature", severity: "SECURITY" }));
            return sendJson(res, 401, { error: "Invalid webhook HMAC signature." }, corsOrigin);
          }
        }
        let payload;
        try {
          payload = raw ? JSON.parse(raw) : {};
        } catch {
          return sendJson(res, 400, { error: "Invalid JSON payload." }, corsOrigin);
        }
        const idemKey = String(req.headers["x-idempotency-key"] || sha256Hex(raw)).slice(0, 128);
        const seen = (await db.prepare("INSERT OR IGNORE INTO webhooks_seen (workflow_id, idempotency_key, received_at) VALUES (?, ?, ?)")
          .run(workflowId, idemKey, Date.now()));
        if (seen.changes === 0) {
          return sendJson(res, 409, { error: "Duplicate webhook request rejected.", idempotencyKey: idemKey }, corsOrigin);
        }
        const result = await runWorkflowExecution(db, wf, {
          mode: "WEBHOOK",
          triggerSummary: `Webhook POST (${raw.length} bytes)`,
          triggerPayload: payload,
          idempotencyKey: `wh_${idemKey}`,
          allowLocalMock,
          activeControllers,
        });
        return sendJson(res, 200, result, corsOrigin);
      }

      // Browser worker: pairing grants only scoped browser-job permissions.
      if(pathname==="/api/browser/demo"&&req.method==="GET"){
        res.writeHead(200,{"Content-Type":"text/html; charset=utf-8","Cache-Control":"no-store","X-Content-Type-Options":"nosniff"});
        return res.end(fs.readFileSync(path.join(__dirname,"public","browser-demo.html"),"utf8"));
      }
      if(pathname==="/api/browser/download"&&req.method==="GET"){
        const archive=Buffer.from(fs.readFileSync(path.join(__dirname,"public","browser-worker.zip.b64"),"utf8"),"base64");
        res.writeHead(200,{"Content-Type":"application/zip","Content-Disposition":"attachment; filename=AIFlow-browser-worker.zip","Cache-Control":"no-store","X-Content-Type-Options":"nosniff"});
        return res.end(archive);
      }
      if(pathname==="/api/browser/workers"&&["GET","POST"].includes(req.method)){
        const user=await requireAuth(req,res,corsOrigin);if(!user)return;
        if(req.method==="GET"){
          const workers=await db.prepare("SELECT id,name,created_at,expires_at,revoked_at FROM browser_workers WHERE user_id=? ORDER BY created_at DESC LIMIT 30").all(user.id);
          return sendJson(res,200,{workers},corsOrigin);
        }
        const b=await readJsonBody(req);
        try{return sendJson(res,201,await browserJobs.pairWorker(db,user.id,b.name),corsOrigin);}
        catch(e){return sendJson(res,400,{error:String(e.message)},corsOrigin);}
      }
      const workerRevoke=pathname.match(/^\/api\/browser\/workers\/([A-Za-z0-9_-]+)\/revoke$/);
      if(workerRevoke&&req.method==="POST"){
        const user=await requireAuth(req,res,corsOrigin);if(!user)return;
        const r=await db.prepare("UPDATE browser_workers SET revoked_at=? WHERE id=? AND user_id=? AND revoked_at IS NULL").run(Date.now(),workerRevoke[1],user.id);
        if(!r.changes)return sendJson(res,404,{error:"Worker unavailable."},corsOrigin);
        const active=await db.prepare("SELECT id FROM browser_jobs WHERE worker_id=? AND user_id=? AND status='RUNNING'").all(workerRevoke[1],user.id);
        for(const j of active)await browserJobs.cancelJob(db,user.id,j.id);
        return sendJson(res,200,{ok:true},corsOrigin);
      }
      if(pathname==="/api/browser/jobs"&&req.method==="GET"){
        const user=await requireAuth(req,res,corsOrigin);if(!user)return;
        return sendJson(res,200,{jobs:await browserJobs.listJobs(db,user.id)},corsOrigin);
      }
      const browserCancel=pathname.match(/^\/api\/browser\/jobs\/([A-Za-z0-9_-]+)\/cancel$/);
      if(browserCancel&&req.method==="POST"){
        const user=await requireAuth(req,res,corsOrigin);if(!user)return;
        const ok=await browserJobs.cancelJob(db,user.id,browserCancel[1]);
        return sendJson(res,ok?200:409,ok?{ok:true}:{error:"Job unavailable or already finished."},corsOrigin);
      }
      if(workerRoute){
        const worker=await browserJobs.authenticateWorker(db,req.headers.authorization);
        if(!worker)return sendJson(res,401,{error:"Browser worker authorization required."},corsOrigin);
        if(pathname==="/api/browser/worker/jobs"&&req.method==="GET")return sendJson(res,200,{jobs:await browserJobs.listJobs(db,worker.user_id,worker.id)},corsOrigin);
        const match=pathname.match(/^\/api\/browser\/worker\/jobs\/([A-Za-z0-9_-]+)\/(claim|check|finish)$/);
        if(match&&req.method==="POST"){
          const b=await readJsonBody(req);
          let job;
          try{
            if(match[2]==="claim")job=await browserJobs.claimJob(db,worker,match[1]);
            if(match[2]==="check")job=await browserJobs.checkJob(db,worker,match[1]);
            if(match[2]==="finish")job=await browserJobs.finishJob(db,worker,match[1],b);
          }catch(e){return sendJson(res,400,{error:String(e.message)},corsOrigin);}
          return sendJson(res,job?200:409,job?{job}:{error:"Job not available, expired, or claimed by another worker."},corsOrigin);
        }
        return sendJson(res,404,{error:"Worker endpoint not found."},corsOrigin);
      }

      // ── User-Scoped Workflows ─────────────────────────────────────
      if (pathname === "/api/workflows" && req.method === "GET") {
        const user = (await requireAuth(req, res, corsOrigin));
        if (!user) return;
        const rows = (await db.prepare("SELECT * FROM workflows WHERE user_id = ? ORDER BY updated_at DESC").all(user.id));
        return sendJson(res, 200, { workflows: rows.map(formatWorkflowRow) }, corsOrigin);
      }

      if (pathname === "/api/workflows" && req.method === "POST") {
        const user = (await requireAuth(req, res, corsOrigin));
        if (!user) return;
        const body = await readJsonBody(req);
        const nodes = Array.isArray(body.nodes) ? body.nodes : [];
        const edges = Array.isArray(body.edges) ? body.edges : [];
        const graphError = workflowGraphError(nodes, edges);
        if (graphError) return sendJson(res, 400, { error: graphError }, corsOrigin);
        const id = `wf_${generateToken(6)}`;
        const now = Date.now();
        const triggerType = String(body.triggerType || "MANUAL").toUpperCase();
        if(nodes.some(n=>n.type==="BROWSER_TASK")&&triggerType!=="MANUAL")return sendJson(res,400,{error:"Browser tasks use a manual trigger."},corsOrigin);
        const webhookSecret = triggerType === "WEBHOOK" ? (body.webhookSecret || generateToken(16)) : null;
        const status = ["DRAFT", "ACTIVE", "PAUSED"].includes(body.status) ? body.status : "DRAFT";
        if(opts.cloud&&status==="ACTIVE"&&nodes.some(n=>n.type==="SCHEDULE_TRIGGER"&&n.config?.cloudDaily===true)&&(!require("./scheduler").dailyEligible({nodes_json:JSON.stringify(nodes)})||triggerType!=="SCHEDULE"))return sendJson(res,400,{error:"Cloud daily workflow must use a schedule trigger and only eligible read-only nodes (max 10)."},corsOrigin);
        const policy = ["SKIP", "RUN_ON_RESUME", "ALERT"].includes(body.missedRunPolicy) ? body.missedRunPolicy : "SKIP";
        (await db.prepare(
          `INSERT INTO workflows (id, user_id, name, description, status, trigger_type, schedule_expr, schedule_timezone, missed_run_policy, webhook_secret, requires_approval, nodes_json, edges_json, version, created_at, updated_at)
           VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 1, ?, ?)`
        ).run(
          id, user.id, String(body.name || "Untitled Workflow").slice(0, 100), String(body.description || "").slice(0, 500),
          status, triggerType, body.scheduleExpr || null, body.scheduleTimezone || "Asia/Kolkata",
          policy, webhookSecret, body.requiresApproval === false ? 0 : 1,
          JSON.stringify(nodes), JSON.stringify(edges), now, now
        ));
        (await logAudit(db, { userId: user.id, actorEmail: user.email, action: "WORKFLOW_CREATED", target: id, summary: `Created '${body.name || "Untitled"}'` }));
        const row = (await db.prepare("SELECT * FROM workflows WHERE id = ?").get(id));
        return sendJson(res, 201, { workflow: formatWorkflowRow(row), webhookSecret }, corsOrigin);
      }

      const wfIdMatch = pathname.match(/^\/api\/workflows\/([A-Za-z0-9_\-]+)$/);
      if (wfIdMatch && req.method === "GET") {
        const user = (await requireAuth(req, res, corsOrigin));
        if (!user) return;
        const row = (await db.prepare("SELECT * FROM workflows WHERE id = ?").get(wfIdMatch[1]));
        if (!row) return sendJson(res, 404, { error: "Workflow not found." }, corsOrigin);
        if (row.user_id !== user.id && user.role !== "SUPER_ADMIN") return sendJson(res, 403, { error: "Forbidden." }, corsOrigin);
        return sendJson(res, 200, { workflow: formatWorkflowRow(row) }, corsOrigin);
      }

      if (wfIdMatch && req.method === "PUT") {
        const user = await requireAuth(req, res, corsOrigin);
        if (!user) return;
        const row = await db.prepare("SELECT * FROM workflows WHERE id = ? AND user_id = ?").get(wfIdMatch[1], user.id);
        if (!row) return sendJson(res, 404, { error: "Workflow not found." }, corsOrigin);
        const body = await readJsonBody(req);
        if (body.version !== row.version) return sendJson(res, 409, { error: "Workflow changed. Reopen the latest version before saving." }, corsOrigin);
        const graphError = workflowGraphError(body.nodes, body.edges);
        if (graphError) return sendJson(res, 400, { error: graphError }, corsOrigin);
        const triggerType = String(body.triggerType || row.trigger_type).toUpperCase();
        if(body.nodes.some(n=>n.type==="BROWSER_TASK")&&triggerType!=="MANUAL")return sendJson(res,400,{error:"Browser tasks use a manual trigger."},corsOrigin);
        if (!["MANUAL", "WEBHOOK", "SCHEDULE", "API", "GMAIL"].includes(triggerType)) return sendJson(res, 400, { error: "Invalid trigger." }, corsOrigin);
        const status = ["DRAFT", "ACTIVE", "PAUSED"].includes(body.status) ? body.status : row.status;
        if(opts.cloud&&status==="ACTIVE"&&body.nodes.some(n=>n.type==="SCHEDULE_TRIGGER"&&n.config?.cloudDaily===true)&&(!require("./scheduler").dailyEligible({nodes_json:JSON.stringify(body.nodes)})||triggerType!=="SCHEDULE"))return sendJson(res,400,{error:"Cloud daily workflow must use a schedule trigger and only eligible read-only nodes (max 10)."},corsOrigin);
        const secret = triggerType === "WEBHOOK" ? (row.webhook_secret || generateToken(16)) : row.webhook_secret;
        const updated = await db.prepare(
          "UPDATE workflows SET name=?, description=?, status=?, trigger_type=?, schedule_expr=?, schedule_timezone=?, webhook_secret=?, requires_approval=?, nodes_json=?, edges_json=?, version=version+1, updated_at=? WHERE id=? AND user_id=? AND version=? AND NOT EXISTS (SELECT 1 FROM executions WHERE workflow_id=? AND status IN ('RUNNING','AWAITING_APPROVAL'))"
        ).run(String(body.name || row.name).slice(0,100), String(body.description ?? row.description ?? "").slice(0,500), status,
          triggerType, body.scheduleExpr ?? row.schedule_expr, body.scheduleTimezone || row.schedule_timezone, secret,
          (row.requires_approval || body.nodes.some(n => n.type === "GMAIL_SEND")) ? 1 : 0, JSON.stringify(body.nodes), JSON.stringify(body.edges), Date.now(), row.id, user.id, row.version, row.id);
        if (!updated.changes) return sendJson(res, 409, { error: "Workflow changed or an execution is running/awaiting approval." }, corsOrigin);
        await logAudit(db, { userId: user.id, actorEmail: user.email, action: "WORKFLOW_UPDATED", target: row.id, summary: "Workflow graph updated" });
        return sendJson(res, 200, { workflow: formatWorkflowRow(await db.prepare("SELECT * FROM workflows WHERE id=?").get(row.id)) }, corsOrigin);
      }

      if (wfIdMatch && req.method === "DELETE") {
        const user = (await requireAuth(req, res, corsOrigin));
        if (!user) return;
        const row = (await db.prepare("SELECT * FROM workflows WHERE id = ?").get(wfIdMatch[1]));
        if (!row) return sendJson(res, 404, { error: "Workflow not found." }, corsOrigin);
        if (row.user_id !== user.id && user.role !== "SUPER_ADMIN") return sendJson(res, 403, { error: "Forbidden." }, corsOrigin);
        (await db.prepare("DELETE FROM workflows WHERE id = ?").run(row.id));
        (await logAudit(db, { userId: user.id, actorEmail: user.email, action: "WORKFLOW_DELETED", target: row.id, summary: `Deleted '${row.name}'`, severity: "WARN" }));
        return sendJson(res, 200, { ok: true }, corsOrigin);
      }

      const wfRunMatch = pathname.match(/^\/api\/workflows\/([A-Za-z0-9_\-]+)\/run$/);
      if (wfRunMatch && req.method === "POST") {
        const user = (await requireAuth(req, res, corsOrigin));
        if (!user) return;
        const row = (await db.prepare("SELECT * FROM workflows WHERE id = ?").get(wfRunMatch[1]));
        if (!row) return sendJson(res, 404, { error: "Workflow not found." }, corsOrigin);
        if (row.user_id !== user.id && user.role !== "SUPER_ADMIN") return sendJson(res, 403, { error: "Forbidden." }, corsOrigin);
        const body = await readJsonBody(req);
        const result = await runWorkflowExecution(db, row, {
          mode: body.mode || "MANUAL",
          triggerSummary: body.triggerSummary || "Manual API run",
          triggerPayload: body.payload,
          idempotencyKey: body.idempotencyKey || `run_${row.id}_${Date.now()}_${generateToken(4)}`,
          bypassApprovalOnce: Boolean(body.bypassApprovalOnce),
          allowLocalMock,
          activeControllers,
          isCancelled: (execId) => cancelledExecs.has(execId) || cancelledExecs.has(body.cancelToken || ""),
        });
        return sendJson(res, 200, result, corsOrigin);
      }

      // ── Executions & Control ──────────────────────────────────────
      if (pathname === "/api/executions" && req.method === "GET") {
        const user = (await requireAuth(req, res, corsOrigin));
        if (!user) return;
        await browserJobs.expireJobs(db,user.id);
        const rows = (await db.prepare("SELECT * FROM executions WHERE user_id = ? ORDER BY created_at DESC LIMIT 100").all(user.id));
        return sendJson(res, 200, {
          executions: await Promise.all(rows.map(async (r) => ({
            ...r,
            logs: (await db.prepare("SELECT * FROM execution_logs WHERE execution_id = ? ORDER BY id ASC").all(r.id)),
          }))),
        }, corsOrigin);
      }

      const execCancelMatch = pathname.match(/^\/api\/executions\/([A-Za-z0-9_\-]+)\/cancel$/);
      if (execCancelMatch && req.method === "POST") {
        const user = (await requireAuth(req, res, corsOrigin));
        if (!user) return;
        const ex = (await db.prepare("SELECT * FROM executions WHERE id = ?").get(execCancelMatch[1]));
        if (!ex) return sendJson(res, 404, { error: "Execution not found." }, corsOrigin);
        if (ex.user_id !== user.id && user.role !== "SUPER_ADMIN") return sendJson(res, 403, { error: "Forbidden." }, corsOrigin);
        const bj=await db.prepare("SELECT id FROM browser_jobs WHERE execution_id=? AND status IN ('QUEUED','RUNNING')").get(ex.id);
        if(bj)await browserJobs.cancelJob(db,ex.user_id,bj.id);
        cancelledExecs.add(ex.id);
        activeControllers.get(ex.id)?.forEach((c) => c.abort());
        (await db.prepare("UPDATE executions SET status = 'CANCELLED', error_summary = 'Cancelled by user', finished_at = ?, updated_at = ? WHERE id = ? AND status IN ('RUNNING','AWAITING_APPROVAL','INTERRUPTED')")
          .run(Date.now(), Date.now(), ex.id));
        return sendJson(res, 200, { ok: true }, corsOrigin);
      }

      const execResumeMatch = pathname.match(/^\/api\/executions\/([A-Za-z0-9_\-]+)\/resume$/);
      if (execResumeMatch && req.method === "POST") {
        const user = (await requireAuth(req, res, corsOrigin));
        if (!user) return;
        const ex = (await db.prepare("SELECT * FROM executions WHERE id = ?").get(execResumeMatch[1]));
        if (!ex) return sendJson(res, 404, { error: "Execution not found." }, corsOrigin);
        if (ex.user_id !== user.id && user.role !== "SUPER_ADMIN") return sendJson(res, 403, { error: "Forbidden." }, corsOrigin);
        if(await db.prepare("SELECT id FROM browser_jobs WHERE execution_id=?").get(ex.id))return sendJson(res,409,{error:"Browser tasks are completed by your paired worker, not resumed."},corsOrigin);
        const wf = (await db.prepare("SELECT * FROM workflows WHERE id = ?").get(ex.workflow_id));
        if (!wf) return sendJson(res, 404, { error: "Source workflow deleted." }, corsOrigin);
        const result = await runWorkflowExecution(db, wf, {
          mode: "RESUMED",
          existingExecutionId: ex.id,
          bypassApprovalOnce: true,
          allowLocalMock,
          activeControllers,
        });
        return sendJson(res, 200, result, corsOrigin);
      }

      // ── Scheduler Status & Tick ───────────────────────────────────
      if (pathname === "/api/scheduler/cloud-daily" && req.method === "GET") {
        const expected=process.env.CRON_SECRET||"";
        const received=String(req.headers.authorization||"");
        const receivedBytes=Buffer.from(received),expectedBytes=Buffer.from("Bearer "+expected);
        const authorized=expected.length>=16 && receivedBytes.length===expectedBytes.length &&
          crypto.timingSafeEqual(receivedBytes,expectedBytes);
        if(!opts.cloud||!authorized)return sendJson(res,401,{error:"Scheduler authorization required."},corsOrigin);
        const outcomes=await tickCloudDaily(db,new Date(),{activeControllers});
        return sendJson(res,200,{ok:true,processed:outcomes.length},corsOrigin);
      }

      if (pathname === "/api/scheduler/status" && req.method === "GET") {
        const user = (await requireAuth(req, res, corsOrigin));
        if (!user) return;
        const runs = (await db.prepare(
          "SELECT sr.* FROM scheduler_runs sr JOIN workflows w ON w.id = sr.workflow_id WHERE w.user_id = ? ORDER BY sr.recorded_at DESC LIMIT 50"
        ).all(user.id));
        return sendJson(res, 200, { runs }, corsOrigin);
      }

      if (pathname === "/api/scheduler/tick" && req.method === "POST") {
        const admin = (await requireSuperAdmin(req, res, corsOrigin));
        if (!admin) return;
        const body = await readJsonBody(req);
        const nowDate = body.nowIso ? new Date(body.nowIso) : new Date();
        const outcomes = await tickScheduler(db, nowDate, { checkMissed: Boolean(body.checkMissed), allowLocalMock, activeControllers });
        return sendJson(res, 200, { outcomes }, corsOrigin);
      }

      // ── Verified Local Backups (Zero Secrets / SHA-256) ───────────
      if (pathname === "/api/backups" && req.method === "GET") {
        const user = (await requireAuth(req, res, corsOrigin));
        if (!user) return;
        const rows = (await db.prepare("SELECT * FROM backups WHERE user_id = ? ORDER BY created_at DESC").all(user.id));
        return sendJson(res, 200, { backups: rows }, corsOrigin);
      }

      if (pathname === "/api/backups" && req.method === "POST") {
        const user = (await requireAuth(req, res, corsOrigin));
        if (!user) return;
        const workflows = (await db.prepare("SELECT id,name,description,status,trigger_type,schedule_expr,schedule_timezone,missed_run_policy,requires_approval,nodes_json,edges_json,version FROM workflows WHERE user_id = ?").all(user.id));
        const executions = (await db.prepare("SELECT id,workflow_id,workflow_name,mode,status,trigger_summary,total_duration_ms,error_summary,created_at FROM executions WHERE user_id = ? ORDER BY created_at DESC LIMIT 200").all(user.id));
        const executionLogs = (await db.prepare(
          "SELECT l.* FROM execution_logs l JOIN executions e ON e.id = l.execution_id WHERE e.user_id = ? ORDER BY l.id ASC LIMIT 1000"
        ).all(user.id));
        const agents = (await db.prepare("SELECT * FROM agents WHERE user_id = ?").all(user.id));
        const connectors = (await db.prepare("SELECT * FROM connectors WHERE user_id = ?").all(user.id));
        const cleanData = JSON.parse(redactSecrets(JSON.stringify({
          userSettings: { displayName: user.display_name, workspaceName: user.workspace_name },
          workspaceName: user.workspace_name,
          workflows,
          executions,
          executionLogs,
          agents,
          connectors,
        })));
        const dataStr = JSON.stringify(cleanData);
        const checksum = sha256Hex(dataStr);
        const id = `bk_${Date.now()}_${generateToken(4)}`;
        const fileName = `${id}.json`;
        const envelope = JSON.stringify({ format: "aiflow-desktop-backup-v3", secretsIncluded: false, sha256: checksum, createdAt: Date.now(), data: cleanData }, null, 2);
        const filePath = path.resolve(backupDir, fileName);
        if (!filePath.startsWith(backupDir + path.sep)) {
          return sendJson(res, 400, { error: "Invalid backup target path." }, corsOrigin);
        }
        if (!opts.cloud) fs.writeFileSync(filePath, envelope, "utf8");
        const sizeBytes = Buffer.byteLength(envelope, "utf8");
        (await db.prepare("INSERT INTO backups (id, user_id, file_name, sha256, size_bytes, workflow_count, execution_count, created_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?)")
          .run(id, user.id, fileName, checksum, sizeBytes, workflows.length, executions.length, Date.now()));
        if (opts.cloud) await db.prepare("INSERT INTO cloud_backup_payloads (backup_id,envelope_json) VALUES (?,?)").run(id, envelope);
        (await logAudit(db, { userId: user.id, actorEmail: user.email, action: "BACKUP_CREATED", target: id, summary: `SHA-256 ${checksum.slice(0, 12)} (${workflows.length} wf, ${executions.length} exec, ${agents.length} agents, ${connectors.length} connectors)`, severity: "SECURITY" }));
        return sendJson(res, 201, { id, fileName, sha256: checksum, sizeBytes, secretsIncluded: false, workflowCount: workflows.length, executionCount: executions.length, agentCount: agents.length, connectorCount: connectors.length }, corsOrigin);
      }

      if (pathname === "/api/backups/import" && req.method === "POST") {
        const user = (await requireAuth(req, res, corsOrigin));
        if (!user) return;
        const env = await readJsonBody(req, MAX_JSON_BYTES * 2);
        const outcome = (await restoreBackupEnvelope(db, user, env));
        if (!outcome.ok) {
          (await logAudit(db, { userId: user.id, actorEmail: user.email, action: "BACKUP_IMPORT_REJECTED", target: "import", summary: outcome.error, severity: "SECURITY" }));
          return sendJson(res, 422, { error: outcome.error }, corsOrigin);
        }
        (await logAudit(db, { userId: user.id, actorEmail: user.email, action: "BACKUP_IMPORTED", target: "import", summary: `Imported ${outcome.restored} wf, ${outcome.executionsRestored} exec, ${outcome.agentsRestored} agents, ${outcome.connectorsRestored} connectors`, severity: "SECURITY" }));
        return sendJson(res, 200, outcome, corsOrigin);
      }

      const bkRestoreMatch = pathname.match(/^\/api\/backups\/([A-Za-z0-9_\-]+)\/restore$/);
      if (bkRestoreMatch && req.method === "POST") {
        const user = (await requireAuth(req, res, corsOrigin));
        if (!user) return;
        const bk = (await db.prepare("SELECT * FROM backups WHERE id = ?").get(bkRestoreMatch[1]));
        if (!bk) return sendJson(res, 404, { error: "Backup not found." }, corsOrigin);
        if (bk.user_id !== user.id && user.role !== "SUPER_ADMIN") return sendJson(res, 403, { error: "Forbidden." }, corsOrigin);
        const safeName = path.basename(bk.file_name);
        const filePath = path.resolve(backupDir, safeName);
        let envelopeText;
        if (opts.cloud) {
          const saved = await db.prepare("SELECT envelope_json FROM cloud_backup_payloads WHERE backup_id=?").get(bk.id);
          if (!saved) return sendJson(res, 404, { error: "Backup payload missing." }, corsOrigin);
          envelopeText = saved.envelope_json;
        } else {
          if (!filePath.startsWith(backupDir + path.sep) || !fs.existsSync(filePath)) {
            return sendJson(res, 404, { error: "Backup file missing." }, corsOrigin);
          }
          envelopeText = fs.readFileSync(filePath, "utf8");
        }
        const env = JSON.parse(envelopeText);
        const outcome = (await restoreBackupEnvelope(db, user, env));
        if (!outcome.ok) {
          (await logAudit(db, { userId: user.id, actorEmail: user.email, action: "BACKUP_CORRUPT_REJECTED", target: bk.id, summary: "SHA-256 mismatch blocked restore", severity: "SECURITY" }));
          return sendJson(res, 422, { error: outcome.error }, corsOrigin);
        }
        (await logAudit(db, { userId: user.id, actorEmail: user.email, action: "BACKUP_RESTORED", target: bk.id, summary: `Restored ${outcome.restored}, skipped ${outcome.skipped} duplicate(s)`, severity: "SECURITY" }));
        return sendJson(res, 200, outcome, corsOrigin);
      }

      // ── SUPER ADMIN API (100% Server-Enforced RBAC) ───────────────
      if (pathname === "/api/admin/users" && req.method === "GET") {
        const admin = (await requireSuperAdmin(req, res, corsOrigin));
        if (!admin) return;
        const rows = (await db.prepare("SELECT * FROM users ORDER BY created_at DESC").all());
        return sendJson(res, 200, { users: rows.map(safeUser) }, corsOrigin);
      }

      const admUserPatch = pathname.match(/^\/api\/admin\/users\/([A-Za-z0-9_\-]+)$/);
      if (admUserPatch && req.method === "PATCH") {
        const admin = (await requireSuperAdmin(req, res, corsOrigin));
        if (!admin) return;
        const target = (await db.prepare("SELECT * FROM users WHERE id = ?").get(admUserPatch[1]));
        if (!target) return sendJson(res, 404, { error: "User not found." }, corsOrigin);
        const body = await readJsonBody(req);
        const nextStatus = ["ACTIVE", "SUSPENDED"].includes(body.status) ? body.status : target.status;
        const nextRole = ["USER", "ADMIN", "SUPER_ADMIN"].includes(body.role) ? body.role : target.role;
        const nextPerms = Array.isArray(body.permissions) ? JSON.stringify(body.permissions) : target.permissions_json;
        (await db.prepare("UPDATE users SET status = ?, role = ?, permissions_json = ?, updated_at = ? WHERE id = ?")
          .run(nextStatus, nextRole, nextPerms, Date.now(), target.id));
        if (nextStatus === "SUSPENDED") {
          (await db.prepare("DELETE FROM sessions WHERE user_id = ?").run(target.id));
        }
        (await logAudit(db, { userId: admin.id, actorEmail: admin.email, action: "ADMIN_USER_UPDATED", target: target.email, summary: `status=${nextStatus}, role=${nextRole}`, severity: "SECURITY" }));
        return sendJson(res, 200, { user: safeUser((await db.prepare("SELECT * FROM users WHERE id = ?").get(target.id))) }, corsOrigin);
      }

      const admRecMatch = pathname.match(/^\/api\/admin\/users\/([A-Za-z0-9_\-]+)\/recovery-token$/);
      if (admRecMatch && req.method === "POST") {
        const admin = (await requireSuperAdmin(req, res, corsOrigin));
        if (!admin) return;
        const target = (await db.prepare("SELECT * FROM users WHERE id = ?").get(admRecMatch[1]));
        if (!target) return sendJson(res, 404, { error: "User not found." }, corsOrigin);
        const recToken = generateToken(16);
        const expiresAt = Date.now() + 3600_000;
        (await db.prepare("UPDATE users SET recovery_token_hash = ?, recovery_expires_at = ?, updated_at = ? WHERE id = ?")
          .run(sha256Hex(recToken), expiresAt, Date.now(), target.id));
        (await logAudit(db, { userId: admin.id, actorEmail: admin.email, action: "ADMIN_RECOVERY_ISSUED", target: target.email, summary: "Issued single-use account recovery token", severity: "SECURITY" }));
        return sendJson(res, 200, { recoveryToken: recToken, expiresAt }, corsOrigin);
      }

      if (pathname === "/api/admin/workspaces" && req.method === "GET") {
        const admin = (await requireSuperAdmin(req, res, corsOrigin));
        if (!admin) return;
        const rows = (await db.prepare(`
          SELECT u.id, u.email, u.workspace_name, u.status, u.role,
            (SELECT COUNT(*) FROM workflows w WHERE w.user_id = u.id) AS workflow_count,
            (SELECT COUNT(*) FROM executions e WHERE e.user_id = u.id) AS execution_count
          FROM users u ORDER BY u.created_at DESC
        `).all());
        return sendJson(res, 200, { workspaces: rows }, corsOrigin);
      }

      if (pathname === "/api/admin/workflows" && req.method === "GET") {
        const admin = (await requireSuperAdmin(req, res, corsOrigin));
        if (!admin) return;
        const rows = (await db.prepare("SELECT w.*, u.email AS owner_email FROM workflows w JOIN users u ON u.id = w.user_id ORDER BY w.updated_at DESC LIMIT 200").all());
        return sendJson(res, 200, { workflows: rows.map((r) => ({ ...formatWorkflowRow(r), ownerEmail: r.owner_email })) }, corsOrigin);
      }

      if (pathname === "/api/admin/executions" && req.method === "GET") {
        const admin = (await requireSuperAdmin(req, res, corsOrigin));
        if (!admin) return;
        const rows = (await db.prepare("SELECT e.*, u.email AS owner_email FROM executions e JOIN users u ON u.id = e.user_id ORDER BY e.created_at DESC LIMIT 200").all());
        return sendJson(res, 200, { executions: rows }, corsOrigin);
      }

      if (pathname === "/api/admin/audit-logs" && req.method === "GET") {
        const admin = (await requireSuperAdmin(req, res, corsOrigin));
        if (!admin) return;
        const rows = (await db.prepare("SELECT * FROM audit_logs ORDER BY created_at DESC LIMIT 250").all());
        return sendJson(res, 200, { logs: rows }, corsOrigin);
      }

      if (pathname === "/api/admin/config" && req.method === "GET") {
        const admin = (await requireSuperAdmin(req, res, corsOrigin));
        if (!admin) return;
        const rows = (await db.prepare("SELECT * FROM app_config").all());
        const config = Object.fromEntries(rows.map((r) => [r.key, JSON.parse(r.value_json)]));
        return sendJson(res, 200, { config }, corsOrigin);
      }

      if (pathname === "/api/admin/config" && req.method === "PUT") {
        const admin = (await requireSuperAdmin(req, res, corsOrigin));
        if (!admin) return;
        const body = await readJsonBody(req);
        const allowedKeys = new Set(["registration_enabled", "default_timezone", "webhook_max_bytes"]);
        for (const [k, v] of Object.entries(body)) {
          if (!allowedKeys.has(k)) continue;
          (await db.prepare("INSERT INTO app_config (key, value_json, updated_at) VALUES (?, ?, ?) ON CONFLICT(key) DO UPDATE SET value_json = excluded.value_json, updated_at = excluded.updated_at")
            .run(k, JSON.stringify(v), Date.now()));
        }
        (await logAudit(db, { userId: admin.id, actorEmail: admin.email, action: "ADMIN_CONFIG_UPDATED", target: "app_config", summary: Object.keys(body).join(", "), severity: "SECURITY" }));
        return sendJson(res, 200, { ok: true }, corsOrigin);
      }

      return sendJson(res, 404, { error: "Endpoint not found." }, corsOrigin);
    } catch (e) {
      const status = e.statusCode || (e instanceof SyntaxError ? 400 : 500);
      return sendJson(res, status, { error: redactSecrets(e.message || "Internal error") }, corsOrigin);
    }
  });

  return {
    server,
    db,
    adminBoot,
    recoveredCount,
    activeControllers,
    start(port = Number(process.env.PORT || 4321), host = process.env.HOST || "127.0.0.1") {
      return new Promise((resolve) => server.listen(port, host, () => resolve(server.address())));
    },
    close() {
      return new Promise((resolve) => {
        server.close(() => {
          try { db.close(); } catch {}
          resolve();
        });
      });
    },
  };
}

function workflowGraphError(nodes, edges) {
  if (!Array.isArray(nodes) || !Array.isArray(edges) || nodes.length > 100 || edges.length > 300) return "Graph must contain at most 100 nodes and 300 edges.";
  const ids = new Set(), edgeIds = new Set();
  const validId = (id) => typeof id === "string" && /^[A-Za-z0-9_-]{1,100}$/.test(id) && !["__proto__", "constructor", "prototype"].includes(id);
  for (const n of nodes) {
    if (!n || !validId(n.id) || ids.has(n.id) || typeof n.type !== "string" || (n.config != null && (typeof n.config !== "object" || Array.isArray(n.config)))) return "Invalid or duplicate node.";
    if(n.type==="BROWSER_TASK"){try{browserJobs.validateSpec(n.config);}catch(e){return e.message;}}
    ids.add(n.id);
  }
  for (const e of edges) {
    if (!e || !validId(e.id) || edgeIds.has(e.id) || !ids.has(e.fromNodeId) || !ids.has(e.toNodeId)) return "Invalid or duplicate connection.";
    edgeIds.add(e.id);
  }
  const browserNodes=nodes.filter(n=>n.type==="BROWSER_TASK");
  if(browserNodes.length>1)return "One browser task per workflow is supported.";
  if(browserNodes.length&&(edges.some(e=>e.fromNodeId===browserNodes[0].id)||nodes.some(n=>["APPROVAL_GATE","SUB_WORKFLOW","GMAIL_SEND","TELEGRAM_NOTIFY","SLACK_POST","DISCORD_POST"].includes(n.type))))return "A browser task must be terminal and cannot be combined with another approval, send, or sub-workflow node.";
  return topologicalSort(nodes, edges) ? null : "Workflow graph contains a cycle.";
}

function formatWorkflowRow(r) {
  return {
    id: r.id,
    userId: r.user_id,
    name: r.name,
    description: r.description,
    status: r.status,
    triggerType: r.trigger_type,
    scheduleExpr: r.schedule_expr,
    scheduleTimezone: r.schedule_timezone,
    missedRunPolicy: r.missed_run_policy,
    requiresApproval: Boolean(r.requires_approval),
    nodes: JSON.parse(r.nodes_json || "[]"),
    edges: JSON.parse(r.edges_json || "[]"),
    version: r.version,
    runCount: r.run_count,
    lastRunStatus: r.last_run_status,
    createdAt: r.created_at,
    updatedAt: r.updated_at,
  };
}

function formatAgentRow(r) {
  return {
    id: r.id,
    userId: r.user_id,
    name: r.name,
    description: r.description,
    objective: r.objective,
    provider: r.provider,
    modelName: r.model_name,
    requiresApproval: Boolean(r.requires_approval),
    createdAt: r.created_at,
    updatedAt: r.updated_at,
  };
}

async function restoreBackupEnvelope(db, user, env) {
  if (!env || !env.data || !env.sha256) {
    return { ok: false, error: "Invalid backup envelope format." };
  }
  const actual = sha256Hex(JSON.stringify(env.data));
  if (actual !== env.sha256) {
    return { ok: false, error: "Backup integrity check failed (SHA-256 mismatch)." };
  }
  const now = Date.now();
  if (env.data.userSettings?.workspaceName) {
    (await db.prepare("UPDATE users SET workspace_name = ?, updated_at = ? WHERE id = ?")
      .run(String(env.data.userSettings.workspaceName).slice(0, 80), now, user.id));
  }
  const existingNames = new Set(
    (await db.prepare("SELECT lower(name) AS n FROM workflows WHERE user_id = ?").all(user.id)).map((r) => r.n)
  );
  let restored = 0;
  let skipped = 0;
  for (const wf of (env.data.workflows || [])) {
    const norm = String(wf.name || "").trim().toLowerCase();
    if (!norm || existingNames.has(norm)) { skipped++; continue; }
    (await db.prepare(
      "INSERT INTO workflows (id, user_id, name, description, status, trigger_type, schedule_expr, schedule_timezone, missed_run_policy, requires_approval, nodes_json, edges_json, version, created_at, updated_at) VALUES (?, ?, ?, ?, 'DRAFT', ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)"
    ).run(`wf_${generateToken(6)}`, user.id, wf.name, wf.description || "", wf.trigger_type || "MANUAL", wf.schedule_expr || null, wf.schedule_timezone || "Asia/Kolkata", wf.missed_run_policy || "SKIP", wf.requires_approval ? 1 : 0, wf.nodes_json || "[]", wf.edges_json || "[]", wf.version || 1, now, now));
    existingNames.add(norm);
    restored++;
  }
  let executionsRestored = 0;
  for (const ex of (env.data.executions || [])) {
    const r = (await db.prepare(
      "INSERT OR IGNORE INTO executions (id, user_id, workflow_id, workflow_name, mode, status, trigger_summary, idempotency_key, total_duration_ms, error_summary, started_at, finished_at, created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)"
    ).run(`exr_${sha256Hex(String(ex.id)).slice(0, 12)}`, user.id, ex.workflow_id || "restored", ex.workflow_name || "Restored", ex.mode || "LIVE", ex.status || "SUCCESS", ex.trigger_summary || "", `bk_${ex.id}`, ex.total_duration_ms || 0, ex.error_summary || null, ex.created_at || now, ex.created_at || now, ex.created_at || now, now));
    if (r.changes > 0) executionsRestored++;
  }
  let agentsRestored = 0;
  const existingAgents = new Set((await db.prepare("SELECT lower(name) AS n FROM agents WHERE user_id = ?").all(user.id)).map((r) => r.n));
  for (const ag of (env.data.agents || [])) {
    const norm = String(ag.name || "").trim().toLowerCase();
    if (!norm || existingAgents.has(norm)) continue;
    (await db.prepare(
      "INSERT INTO agents (id, user_id, name, description, objective, provider, model_name, requires_approval, created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)"
    ).run(`ag_${generateToken(6)}`, user.id, ag.name, ag.description || "", ag.objective || "", ag.provider || "GROQ", ag.model_name || DEFAULT_GROQ_MODEL, ag.requires_approval ? 1 : 0, now, now));
    existingAgents.add(norm);
    agentsRestored++;
  }
  let connectorsRestored = 0;
  const existingConn = new Set((await db.prepare("SELECT lower(connector_key) AS k FROM connectors WHERE user_id = ?").all(user.id)).map((r) => r.k));
  for (const cn of (env.data.connectors || [])) {
    const norm = String(cn.connector_key || "").trim().toLowerCase();
    if (!norm || existingConn.has(norm)) continue;
    (await db.prepare(
      "INSERT INTO connectors (id, user_id, connector_key, name, category, base_url, auth_type, status, mode_label, created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)"
    ).run(`cn_${generateToken(6)}`, user.id, cn.connector_key, cn.name || cn.connector_key, cn.category || "API", cn.base_url || "", cn.auth_type || "NONE", "AVAILABLE", cn.mode_label || "CONFIG_REQUIRED", now, now));
    existingConn.add(norm);
    connectorsRestored++;
  }
  return {
    ok: true,
    sha256Verified: true,
    restored,
    skipped,
    executionsRestored,
    agentsRestored,
    connectorsRestored,
  };
}

if (require.main === module && !process.env.VERCEL) {
  const bindHost = process.env.HOST || "127.0.0.1";
  if (bindHost === "0.0.0.0" || bindHost === "::") {
    console.warn("[SECURITY WARNING] AIFlow Desktop Host is binding to a non-loopback interface. Ensure firewall rules restrict LAN access.");
  }
  const app = createAiflowServer();
  app.start(Number(process.env.PORT || 4321), bindHost).then((addr) => {
    console.log(`AIFlow V3 Desktop Host listening at http://${addr.address}:${addr.port}`);
    if (app.adminBoot.bootstrapToken) {
      console.log(`[FIRST-RUN] Super Admin (${app.adminBoot.email}) recovery/setup token: ${app.adminBoot.bootstrapToken}`);
    }
  });
}

let cloudAppPromise;
async function cloudHandler(req, res) {
  const pathname = new URL(req.url || "/", "https://aiflow.invalid").pathname;
  if (req.method === "GET" && (pathname === "/" || pathname === "/index.html")) {
    res.writeHead(200, { "Content-Type": "text/html; charset=utf-8", "X-Content-Type-Options": "nosniff", "Cache-Control": "no-store" });
    return res.end(fs.readFileSync(path.join(__dirname, "public", "index.html"), "utf8"));
  }
  if (!pathname.startsWith("/api/")) return sendJson(res, 404, { error: "Endpoint not found." }, null);
  try {
    if (!cloudAppPromise) {
      cloudAppPromise = require("./cloud-db").openCloudDatabase()
        .then(async ({db, adminBoot}) => {
          const app = createAiflowServer({ db, adminBoot, cloud: true, allowLocalMock: false, allowedOrigins: "" });
          if (process.env.AIFLOW_CLOUD_BROWSER_SMOKE_ID && process.env.AIFLOW_ADMIN_PASSWORD) {
            try{await require("./cloud-smoke").runCloudSmokeTest(app,{id:process.env.AIFLOW_CLOUD_BROWSER_SMOKE_ID,email:adminBoot.email,password:process.env.AIFLOW_ADMIN_PASSWORD,browserOnly:true});}
            catch{console.warn("AIFlow browser worker smoke could not complete.");}
          }
          if (process.env.AIFLOW_CLOUD_STUDIO_SMOKE_ID && process.env.AIFLOW_ADMIN_PASSWORD) {
            try{await require("./cloud-smoke").runCloudSmokeTest(app,{id:process.env.AIFLOW_CLOUD_STUDIO_SMOKE_ID,email:adminBoot.email,password:process.env.AIFLOW_ADMIN_PASSWORD,studioOnly:true});}
            catch{console.warn("AIFlow studio smoke could not complete.");}
          }
          if (process.env.AIFLOW_CLOUD_SMOKE_TEST_ID && process.env.AIFLOW_ADMIN_PASSWORD) {
            try {
              await require("./cloud-smoke").runCloudSmokeTest(app, {
                id: process.env.AIFLOW_CLOUD_SMOKE_TEST_ID,
                email: adminBoot.email,
                password: process.env.AIFLOW_ADMIN_PASSWORD,
              });
            } catch { console.warn("AIFlow production smoke test could not complete."); }
          }
          if (process.env.AIFLOW_CLOUD_INTEGRATION_SMOKE_ID && process.env.AIFLOW_ADMIN_PASSWORD) {
            try {
              await require("./cloud-smoke").runCloudSmokeTest(app, {
                id:process.env.AIFLOW_CLOUD_INTEGRATION_SMOKE_ID,email:adminBoot.email,password:process.env.AIFLOW_ADMIN_PASSWORD,integrationsOnly:true,
              });
            } catch { console.warn("AIFlow production integration smoke test could not complete."); }
          }
          if (process.env.AIFLOW_CLOUD_EMAIL_SMOKE_ID && process.env.AIFLOW_ADMIN_PASSWORD) {
            try {
              await require("./cloud-smoke").runCloudSmokeTest(app,{
                id:process.env.AIFLOW_CLOUD_EMAIL_SMOKE_ID,email:adminBoot.email,password:process.env.AIFLOW_ADMIN_PASSWORD,gmailOnly:true,
              });
            } catch { console.warn("AIFlow production mail smoke test could not complete."); }
          }
          if (process.env.AIFLOW_CLOUD_GMAIL_READ_SMOKE_ID && process.env.AIFLOW_ADMIN_PASSWORD) {
            try {
              await require("./cloud-smoke").runCloudSmokeTest(app,{id:process.env.AIFLOW_CLOUD_GMAIL_READ_SMOKE_ID,email:adminBoot.email,password:process.env.AIFLOW_ADMIN_PASSWORD,gmailReadOnly:true});
            } catch {console.warn("AIFlow Gmail read smoke test could not complete.");}
          }
          if (process.env.AIFLOW_CLOUD_EXTERNAL_MAIL_TEST && process.env.AIFLOW_ADMIN_PASSWORD) {
            try {
              const externalMailTest=JSON.parse(process.env.AIFLOW_CLOUD_EXTERNAL_MAIL_TEST);
              await require("./cloud-smoke").runCloudSmokeTest(app,{id:externalMailTest.id,email:adminBoot.email,password:process.env.AIFLOW_ADMIN_PASSWORD,externalMailTest});
            } catch {console.warn("AIFlow external mail smoke test could not complete.");}
          }
          return app;
        })
        .catch((error) => { cloudAppPromise = null; throw error; });
    }
    const app = await cloudAppPromise;
    return await new Promise((resolve, reject) => {
      res.once("finish", resolve);
      res.once("error", reject);
      app.server.emit("request", req, res);
    });
  } catch (error) {
    // Never expose cloud connection strings, secrets, or stack traces.
    console.error("AIFlow cloud request failed:", redactSecrets(error.message, [process.env.TURSO_AUTH_TOKEN, process.env.TURSO_DATABASE_URL, process.env.AIFLOW_ADMIN_PASSWORD].filter(Boolean)));
    if (!res.headersSent) return sendJson(res, 503, { error: "Cloud backend is not ready. Check secured Vercel configuration.", storageMode: "cloud" }, null);
    if (!res.writableEnded) res.end();
  }
}

module.exports = cloudHandler;
module.exports.createAiflowServer = createAiflowServer;
module.exports.readJsonBody = readJsonBody;

