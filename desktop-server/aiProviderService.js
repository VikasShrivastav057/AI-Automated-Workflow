"use strict";

const { logAudit } = require("./db");
const { generateToken, redactSecrets } = require("./security");
const { callGroq, listGroqModels, DEFAULT_GROQ_MODEL } = require("./adapters/groq");

// Preserved exact Gemini model constants matching app/src/main/java/com/example/data/GeminiAiService.kt
const GEMINI_PRIMARY_MODEL = "gemini-4-hydrogen";
const GEMINI_FALLBACK_MODEL = "gemini-3.5-flash-lite";
const GEMINI_MODELS = Object.freeze([GEMINI_PRIMARY_MODEL, GEMINI_FALLBACK_MODEL]);
const SUPPORTED_PROVIDERS = Object.freeze(["GROQ", "GEMINI"]);

function defaultProviderConfig() {
  return {
    defaultProvider: "GROQ",
    autoSwitch: false,
    providers: {
      GROQ: {
        enabled: true,
        defaultModel: process.env.GROQ_MODEL || DEFAULT_GROQ_MODEL,
        runtime: "node-server-api",
      },
      GEMINI: {
        enabled: true,
        defaultModel: GEMINI_PRIMARY_MODEL,
        fallbackModel: GEMINI_FALLBACK_MODEL,
        runtime: "android-firebase-ai-logic",
      },
    },
  };
}

async function getProviderConfig(db) {
  const row = (await db.prepare("SELECT value_json FROM app_config WHERE key = 'ai_providers'").get());
  const base = defaultProviderConfig();
  if (!row) return base;
  try {
    const saved = JSON.parse(row.value_json);
    const defaultProvider = SUPPORTED_PROVIDERS.includes(String(saved.defaultProvider || "").toUpperCase())
      ? String(saved.defaultProvider).toUpperCase()
      : base.defaultProvider;
    const groqSaved = saved.providers?.GROQ || {};
    const geminiSaved = saved.providers?.GEMINI || {};
    const geminiDefault = GEMINI_MODELS.includes(geminiSaved.defaultModel)
      ? geminiSaved.defaultModel
      : GEMINI_PRIMARY_MODEL;
    const geminiFallback = GEMINI_MODELS.includes(geminiSaved.fallbackModel)
      ? geminiSaved.fallbackModel
      : GEMINI_FALLBACK_MODEL;
    return {
      defaultProvider,
      autoSwitch: Boolean(saved.autoSwitch === true),
      providers: {
        GROQ: {
          enabled: groqSaved.enabled !== false,
          defaultModel: String(groqSaved.defaultModel || base.providers.GROQ.defaultModel).trim().slice(0, 120) || DEFAULT_GROQ_MODEL,
          runtime: "node-server-api",
        },
        GEMINI: {
          enabled: geminiSaved.enabled !== false,
          defaultModel: geminiDefault,
          fallbackModel: geminiFallback,
          runtime: "android-firebase-ai-logic",
        },
      },
    };
  } catch {
    return base;
  }
}

async function updateProviderConfig(db, patch, adminUser) {
  const current = (await getProviderConfig(db));
  const next = JSON.parse(JSON.stringify(current));

  if (patch.defaultProvider !== undefined) {
    const dp = String(patch.defaultProvider || "").trim().toUpperCase();
    if (!SUPPORTED_PROVIDERS.includes(dp)) {
      return { ok: false, statusCode: 400, error: `Unsupported defaultProvider '${dp}'. Allowed: ${SUPPORTED_PROVIDERS.join(", ")}.` };
    }
    next.defaultProvider = dp;
  }

  if (patch.autoSwitch !== undefined) {
    next.autoSwitch = Boolean(patch.autoSwitch);
  }

  if (patch.providers && typeof patch.providers === "object") {
    for (const [rawKey, val] of Object.entries(patch.providers)) {
      const key = String(rawKey).trim().toUpperCase();
      if (!SUPPORTED_PROVIDERS.includes(key)) {
        return { ok: false, statusCode: 400, error: `Unsupported provider '${key}'. Allowed: ${SUPPORTED_PROVIDERS.join(", ")}.` };
      }
      if (!val || typeof val !== "object") continue;
      if (val.enabled !== undefined) {
        next.providers[key].enabled = Boolean(val.enabled);
      }
      if (val.defaultModel !== undefined) {
        const modelStr = String(val.defaultModel || "").trim().slice(0, 120);
        if (!modelStr) {
          return { ok: false, statusCode: 400, error: `defaultModel for ${key} cannot be empty.` };
        }
        if (key === "GEMINI" && !GEMINI_MODELS.includes(modelStr)) {
          return {
            ok: false,
            statusCode: 400,
            error: `Unsupported Gemini model '${modelStr}'. Allowed preserved models: ${GEMINI_MODELS.join(", ")}.`,
          };
        }
        next.providers[key].defaultModel = modelStr;
      }
      if (key === "GEMINI" && val.fallbackModel !== undefined) {
        const fb = String(val.fallbackModel || "").trim();
        if (!GEMINI_MODELS.includes(fb)) {
          return {
            ok: false,
            statusCode: 400,
            error: `Unsupported Gemini fallbackModel '${fb}'. Allowed preserved models: ${GEMINI_MODELS.join(", ")}.`,
          };
        }
        next.providers.GEMINI.fallbackModel = fb;
      }
    }
  }

  (await db.prepare(
    "INSERT INTO app_config (key, value_json, updated_at) VALUES ('ai_providers', ?, ?) ON CONFLICT(key) DO UPDATE SET value_json = excluded.value_json, updated_at = excluded.updated_at"
  ).run(JSON.stringify(next), Date.now()));

  if (adminUser) {
    (await logAudit(db, {
      userId: adminUser.id,
      actorEmail: adminUser.email,
      action: "AI_PROVIDER_CONFIG_UPDATED",
      target: "ai_providers",
      summary: `default=${next.defaultProvider} autoSwitch=${next.autoSwitch} groq=${next.providers.GROQ.enabled}:${next.providers.GROQ.defaultModel} gemini=${next.providers.GEMINI.enabled}:${next.providers.GEMINI.defaultModel}`,
      severity: "SECURITY",
    }));
  }

  return { ok: true, config: next };
}

async function getProviderStatus(db, { probe = false, groqOpts = {} } = {}) {
  const config = (await getProviderConfig(db));
  const effectiveGroqKey = groqOpts.apiKey !== undefined ? String(groqOpts.apiKey || "").trim() : String(process.env.GROQ_API_KEY || "").trim();
  const groqConfigured = Boolean(effectiveGroqKey);

  let groqProbe = null;
  if (probe) {
    groqProbe = await listGroqModels(groqOpts);
  }

  const groqExecutionMode = !config.providers.GROQ.enabled
    ? "DISABLED"
    : !groqConfigured
      ? "CONFIGURATION_REQUIRED"
      : groqProbe
        ? (groqProbe.ok ? groqProbe.executionMode : "ERROR")
        : "CONFIGURED_UNPROBED";

  const geminiExecutionMode = !config.providers.GEMINI.enabled
    ? "DISABLED"
    : "ON_DEVICE_ANDROID";

  return {
    defaultProvider: config.defaultProvider,
    autoSwitch: config.autoSwitch,
    providers: [
      {
        id: "GROQ",
        label: "Groq Cloud API",
        enabled: config.providers.GROQ.enabled,
        runtime: "node-server-api",
        configured: groqConfigured,
        defaultModel: config.providers.GROQ.defaultModel,
        executionMode: groqExecutionMode,
        reachable: groqProbe ? groqProbe.ok : null,
        probeDurationMs: groqProbe ? groqProbe.durationMs : null,
        probeError: groqProbe && !groqProbe.ok ? groqProbe.error : "",
        availableModelCount: groqProbe && groqProbe.ok ? groqProbe.models.length : null,
        availableModels: groqProbe && groqProbe.ok ? groqProbe.models : null,
      },
      {
        id: "GEMINI",
        label: "Gemini (Firebase AI Logic)",
        enabled: config.providers.GEMINI.enabled,
        runtime: "android-firebase-ai-logic",
        configured: true,
        defaultModel: config.providers.GEMINI.defaultModel,
        fallbackModel: config.providers.GEMINI.fallbackModel,
        executionMode: geminiExecutionMode,
        reachable: null,
        probeDurationMs: null,
        probeError: "",
        availableModelCount: GEMINI_MODELS.length,
        availableModels: [...GEMINI_MODELS],
        note: "Runs inside the Android runtime via Firebase.ai + App Check. Validate using the Android Health tab.",
      },
    ],
  };
}

async function listProviderModels(providerRaw, groqOpts = {}) {
  const provider = String(providerRaw || "").trim().toUpperCase();
  if (provider === "GROQ") {
    return listGroqModels(groqOpts);
  }
  if (provider === "GEMINI") {
    return {
      ok: true,
      provider: "GEMINI",
      executionMode: "ON_DEVICE_ANDROID",
      statusCode: 200,
      models: [...GEMINI_MODELS],
      durationMs: 0,
      error: "",
      note: "Preserved Gemini Firebase AI Logic models configured in Android GeminiAiService.kt.",
    };
  }
  return {
    ok: false,
    provider,
    executionMode: "INVALID_PROVIDER",
    statusCode: 400,
    models: [],
    durationMs: 0,
    error: `Unknown provider '${provider}'. Allowed: ${SUPPORTED_PROVIDERS.join(", ")}.`,
  };
}

async function recordAiUsage(db, entry) {
  const id = `aiu_${Date.now()}_${generateToken(4)}`;
  const promptTokens = Math.max(0, Number(entry.promptTokens || 0));
  const completionTokens = Math.max(0, Number(entry.completionTokens || 0));
  const totalTokens = Math.max(0, Number(entry.totalTokens || (promptTokens + completionTokens)));
  const durationMs = Math.max(0, Math.round(Number(entry.durationMs || 0)));
  const success = entry.success ? 1 : 0;
  const errMsg = redactSecrets(String(entry.errorMessage || "")).slice(0, 500);
  (await db.prepare(
    `INSERT INTO ai_usage_logs
      (id, user_id, agent_id, provider, model, execution_mode, prompt_tokens, completion_tokens, total_tokens, duration_ms, success, error_message, created_at)
     VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`
  ).run(
    id,
    entry.userId,
    entry.agentId || null,
    String(entry.provider || "UNKNOWN").toUpperCase().slice(0, 40),
    String(entry.model || "unknown").slice(0, 120),
    String(entry.executionMode || "UNKNOWN").slice(0, 40),
    promptTokens,
    completionTokens,
    totalTokens,
    durationMs,
    success,
    errMsg,
    Date.now()
  ));
  return id;
}

async function getAiAnalytics(db, { userId, isSuperAdmin = false, scopeAll = false, limit = 50 }) {
  const boundedLimit = Math.min(Math.max(Number(limit) || 50, 1), 200);
  const useAll = Boolean(isSuperAdmin && scopeAll);
  const where = useAll ? "" : "WHERE user_id = ?";
  const params = useAll ? [] : [userId];

  const summary = (await db.prepare(`
    SELECT
      COUNT(*) AS total_requests,
      COALESCE(SUM(CASE WHEN success = 1 THEN 1 ELSE 0 END), 0) AS success_count,
      COALESCE(SUM(CASE WHEN success = 0 THEN 1 ELSE 0 END), 0) AS failure_count,
      COALESCE(SUM(prompt_tokens), 0) AS prompt_tokens,
      COALESCE(SUM(completion_tokens), 0) AS completion_tokens,
      COALESCE(SUM(total_tokens), 0) AS total_tokens,
      COALESCE(AVG(duration_ms), 0) AS avg_duration_ms
    FROM ai_usage_logs
    ${where}
  `).get(...params));

  const byProvider = (await db.prepare(`
    SELECT
      provider,
      COUNT(*) AS total_requests,
      COALESCE(SUM(CASE WHEN success = 1 THEN 1 ELSE 0 END), 0) AS success_count,
      COALESCE(SUM(CASE WHEN success = 0 THEN 1 ELSE 0 END), 0) AS failure_count,
      COALESCE(SUM(prompt_tokens), 0) AS prompt_tokens,
      COALESCE(SUM(completion_tokens), 0) AS completion_tokens,
      COALESCE(SUM(total_tokens), 0) AS total_tokens,
      COALESCE(AVG(duration_ms), 0) AS avg_duration_ms,
      MAX(created_at) AS last_request_at
    FROM ai_usage_logs
    ${where}
    GROUP BY provider
    ORDER BY provider ASC
  `).all(...params));

  const recentRows = useAll
    ? (await db.prepare(`
        SELECT l.*, u.email AS owner_email
        FROM ai_usage_logs l
        LEFT JOIN users u ON u.id = l.user_id
        ORDER BY l.created_at DESC
        LIMIT ?
      `).all(boundedLimit))
    : (await db.prepare(`
        SELECT l.*
        FROM ai_usage_logs l
        WHERE l.user_id = ?
        ORDER BY l.created_at DESC
        LIMIT ?
      `).all(userId, boundedLimit));

  return {
    scope: useAll ? "ALL_USERS" : "USER_SCOPED",
    totals: {
      totalRequests: Number(summary?.total_requests || 0),
      successCount: Number(summary?.success_count || 0),
      failureCount: Number(summary?.failure_count || 0),
      promptTokens: Number(summary?.prompt_tokens || 0),
      completionTokens: Number(summary?.completion_tokens || 0),
      totalTokens: Number(summary?.total_tokens || 0),
      avgDurationMs: Math.round(Number(summary?.avg_duration_ms || 0)),
    },
    providers: byProvider.map((r) => ({
      provider: r.provider,
      totalRequests: Number(r.total_requests || 0),
      successCount: Number(r.success_count || 0),
      failureCount: Number(r.failure_count || 0),
      promptTokens: Number(r.prompt_tokens || 0),
      completionTokens: Number(r.completion_tokens || 0),
      totalTokens: Number(r.total_tokens || 0),
      avgDurationMs: Math.round(Number(r.avg_duration_ms || 0)),
      lastRequestAt: r.last_request_at || null,
    })),
    history: recentRows.map((r) => ({
      id: r.id,
      userId: r.user_id,
      ownerEmail: r.owner_email || undefined,
      agentId: r.agent_id,
      provider: r.provider,
      model: r.model,
      executionMode: r.execution_mode,
      promptTokens: Number(r.prompt_tokens || 0),
      completionTokens: Number(r.completion_tokens || 0),
      totalTokens: Number(r.total_tokens || 0),
      durationMs: Number(r.duration_ms || 0),
      success: Boolean(r.success),
      errorMessage: r.error_message || "",
      createdAt: r.created_at,
    })),
  };
}

/**
 * Routes an AI request strictly according to explicit provider/agent/admin config.
 * - NEVER silently switches between Groq and Gemini on disablement or failure.
 */
async function routeAiRequest(db, {
  user,
  agentId = null,
  provider = null,
  model = null,
  prompt,
  systemPrompt,
  jsonMode = false,
  temperature,
  maxTokens,
  timeoutMs,
  groqOpts = {},
}) {
  const config = (await getProviderConfig(db));
  let resolvedAgent = null;
  if (agentId) {
    const row = (await db.prepare("SELECT * FROM agents WHERE id = ?").get(String(agentId)));
    if (!row) {
      return { ok: false, statusCode: 404, error: `Agent '${agentId}' not found.`, executionMode: "NOT_FOUND" };
    }
    if (row.user_id !== user.id && user.role !== "SUPER_ADMIN") {
      return { ok: false, statusCode: 403, error: "Forbidden: agent belongs to another user.", executionMode: "FORBIDDEN" };
    }
    resolvedAgent = row;
  }

  const chosenProvider = String(
    provider || resolvedAgent?.provider || config.defaultProvider
  ).trim().toUpperCase();

  if (!SUPPORTED_PROVIDERS.includes(chosenProvider)) {
    return {
      ok: false,
      statusCode: 400,
      provider: chosenProvider,
      executionMode: "INVALID_PROVIDER",
      error: `Unsupported provider '${chosenProvider}'. Allowed: ${SUPPORTED_PROVIDERS.join(", ")}.`,
    };
  }

  const providerCfg = config.providers[chosenProvider];
  const chosenModel = String(
    model || resolvedAgent?.model_name || providerCfg.defaultModel
  ).trim().slice(0, 120);

  if (!providerCfg.enabled) {
    const msg = `Provider '${chosenProvider}' is disabled by Super Admin. Automatic provider switching is disabled.`;
    (await recordAiUsage(db, {
      userId: user.id,
      agentId: resolvedAgent?.id || null,
      provider: chosenProvider,
      model: chosenModel,
      executionMode: "DISABLED",
      durationMs: 0,
      success: false,
      errorMessage: msg,
    }));
    (await logAudit(db, {
      userId: user.id,
      actorEmail: user.email,
      action: "AI_ROUTE_BLOCKED_DISABLED",
      target: `${chosenProvider}/${chosenModel}`,
      summary: "Blocked call to disabled provider (no automatic switch)",
      severity: "WARN",
    }));
    return {
      ok: false,
      statusCode: 403,
      provider: chosenProvider,
      model: chosenModel,
      executionMode: "DISABLED",
      autoSwitched: false,
      text: "",
      parsedJson: null,
      usage: { promptTokens: 0, completionTokens: 0, totalTokens: 0 },
      durationMs: 0,
      error: msg,
    };
  }

  if (chosenProvider === "GEMINI") {
    const msg = "Gemini runs via Firebase AI Logic + App Check inside the Android app runtime; the Node.js desktop backend will not silently switch to Groq.";
    (await recordAiUsage(db, {
      userId: user.id,
      agentId: resolvedAgent?.id || null,
      provider: "GEMINI",
      model: chosenModel,
      executionMode: "ON_DEVICE_ANDROID",
      durationMs: 0,
      success: false,
      errorMessage: msg,
    }));
    return {
      ok: false,
      statusCode: 422,
      provider: "GEMINI",
      model: chosenModel,
      executionMode: "ON_DEVICE_ANDROID",
      autoSwitched: false,
      text: "",
      parsedJson: null,
      usage: { promptTokens: 0, completionTokens: 0, totalTokens: 0 },
      durationMs: 0,
      error: msg,
    };
  }

  // GROQ server-side route
  const groqRes = await callGroq({
    prompt,
    systemPrompt: systemPrompt || (resolvedAgent?.objective ? `Agent objective: ${resolvedAgent.objective}` : undefined),
    model: chosenModel,
    jsonMode: Boolean(jsonMode),
    temperature,
    maxTokens,
    timeoutMs,
    maxRetries: 1,
    ...groqOpts,
  });

  (await recordAiUsage(db, {
    userId: user.id,
    agentId: resolvedAgent?.id || null,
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
    action: groqRes.ok ? "AI_ROUTE_OK" : "AI_ROUTE_FAILED",
    target: `GROQ/${groqRes.model || chosenModel}`,
    summary: `${groqRes.executionMode} tokens=${groqRes.usage?.totalTokens || 0} ms=${groqRes.durationMs}`,
    severity: groqRes.ok ? "INFO" : "WARN",
  }));

  return {
    ok: groqRes.ok,
    statusCode: groqRes.ok ? 200 : (groqRes.executionMode === "CONFIGURATION_REQUIRED" ? 503 : (groqRes.statusCode || 502)),
    provider: "GROQ",
    model: groqRes.model || chosenModel,
    agentId: resolvedAgent?.id || null,
    executionMode: groqRes.executionMode,
    autoSwitched: false,
    text: groqRes.text,
    parsedJson: groqRes.parsedJson,
    usage: groqRes.usage,
    durationMs: groqRes.durationMs,
    error: groqRes.error,
  };
}

module.exports = {
  GEMINI_PRIMARY_MODEL,
  GEMINI_FALLBACK_MODEL,
  GEMINI_MODELS,
  SUPPORTED_PROVIDERS,
  getProviderConfig,
  updateProviderConfig,
  getProviderStatus,
  listProviderModels,
  recordAiUsage,
  getAiAnalytics,
  routeAiRequest,
};
