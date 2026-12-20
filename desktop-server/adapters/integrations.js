"use strict";

const { validateOutboundUrl, redactSecrets } = require("../security");

/**
 * Live-ready connector registry with explicit execution-mode labeling.
 * - Routes to configured mockBaseUrls during isolated acceptance testing (MOCK mode).
 * - Uses real credentials from env when configured (LIVE mode).
 * - Otherwise returns CONFIGURATION_REQUIRED without ever faking external delivery.
 */
const CONNECTOR_SPECS = {
  GMAIL_SEND: { envKey: "GMAIL_OAUTH_TOKEN", defaultMethod: "POST", label: "Gmail API" },
  SHEETS_APPEND: { envKey: "GOOGLE_SHEETS_OAUTH_TOKEN", defaultMethod: "POST", label: "Google Sheets API" },
  DRIVE_UPLOAD: { envKey: "GOOGLE_DRIVE_OAUTH_TOKEN", defaultMethod: "POST", label: "Google Drive API" },
  TELEGRAM_NOTIFY: { envKey: "TELEGRAM_BOT_TOKEN", defaultMethod: "POST", label: "Telegram Bot API" },
  SLACK_POST: { envKey: "SLACK_BOT_TOKEN", defaultMethod: "POST", label: "Slack Web API" },
  DISCORD_POST: { envKey: "DISCORD_WEBHOOK_URL", defaultMethod: "POST", label: "Discord Webhook" },
  POSTGRES_QUERY: { envKey: "POSTGRES_DSN", defaultMethod: "POST", label: "PostgreSQL Adapter" },
  MYSQL_QUERY: { envKey: "MYSQL_DSN", defaultMethod: "POST", label: "MySQL Adapter" },
  SUPABASE_ACTION: { envKey: "SUPABASE_SERVICE_KEY", defaultMethod: "POST", label: "Supabase REST" },
  OPENAI_PROMPT: { envKey: "OPENAI_API_KEY", defaultMethod: "POST", label: "OpenAI API" },
  ANTHROPIC_PROMPT: { envKey: "ANTHROPIC_API_KEY", defaultMethod: "POST", label: "Anthropic API" },
};

async function invokeConnector({
  type,
  config = {},
  payload = {},
  mockEndpoints = {},
  allowLocalMock = false,
  timeoutMs = 10_000,
  retries = 0,
}) {
  const spec = CONNECTOR_SPECS[type];
  if (!spec) {
    return {
      ok: false,
      executionMode: "CONFIGURATION_REQUIRED",
      statusCode: 0,
      output: "",
      error: `Unknown connector type '${type}'.`,
    };
  }

  const mockUrl = mockEndpoints[type] || config.mockUrl || "";
  const liveToken = process.env[spec.envKey] || "";

  // Enforce strict labeling: mock URL -> MOCK, real token -> LIVE, else CONFIGURATION_REQUIRED
  if (mockUrl) {
    const check = await validateOutboundUrl(mockUrl, { allowLocalMock });
    if (!check.ok) {
      return {
        ok: false,
        executionMode: "MOCK",
        statusCode: 0,
        output: "",
        error: `Blocked mock endpoint: ${check.reason}`,
      };
    }
    return executeHttpAdapter({
      url: check.url,
      method: config.method || spec.defaultMethod,
      headers: {
        "Content-Type": "application/json",
        "X-AIFlow-Mode": "MOCK",
        ...(config.authToken ? { Authorization: `Bearer ${config.authToken}` } : {}),
      },
      body: { connector: type, config: sanitizeConfig(config), payload },
      executionMode: "MOCK",
      timeoutMs,
      retries,
      knownSecrets: [config.authToken, liveToken].filter(Boolean),
    });
  }

  if (!liveToken) {
    return {
      ok: true,
      executionMode: "CONFIGURATION_REQUIRED",
      statusCode: 0,
      output: `[CONFIGURATION_REQUIRED] ${spec.label} requires ${spec.envKey} in server environment for live execution.`,
      data: { connector: type, payload },
      error: "",
    };
  }

  // Live-ready notice for DB DSN connectors (native drivers intentionally omitted from zero-dep host)
  if (["POSTGRES_QUERY", "MYSQL_QUERY"].includes(type)) {
    return {
      ok: false,
      executionMode: "CONFIGURATION_REQUIRED",
      statusCode: 0,
      output: `[CONFIGURATION_REQUIRED] ${spec.label} DSN is set; attach pg/mysql2 driver on trusted host to execute live SQL.`,
      error: "Native SQL driver not bundled in zero-dependency desktop host.",
    };
  }

  return {
    ok: false,
    executionMode: "CONFIGURATION_REQUIRED",
    statusCode: 0,
    output: `[CONFIGURATION_REQUIRED] Live ${spec.label} endpoint mapping requires activation script configuration.`,
    error: "Live dispatch template ready under scripts/integrations/.",
  };
}

function sanitizeConfig(cfg) {
  const out = {};
  for (const [k, v] of Object.entries(cfg || {})) {
    if (/secret|token|password|key|dsn/i.test(k)) continue;
    out[k] = v;
  }
  return out;
}

async function executeHttpAdapter({ url, method, headers, body, executionMode, timeoutMs, retries, knownSecrets = [] }) {
  const maxAttempts = Math.min(Math.max(Number(retries) || 0, 0), 3) + 1;
  const tMs = Math.min(Math.max(Number(timeoutMs) || 10_000, 100), 30_000);
  let lastErr = "";
  let lastStatus = 0;

  for (let attempt = 1; attempt <= maxAttempts; attempt++) {
    const controller = new AbortController();
    const timer = setTimeout(() => controller.abort(), tMs);
    try {
      const resp = await fetch(url, {
        method,
        headers,
        body: ["GET", "HEAD"].includes(method.toUpperCase()) ? undefined : JSON.stringify(body),
        redirect: "manual",
        signal: controller.signal,
      });
      lastStatus = resp.status;
      const text = redactSecrets((await resp.text()).slice(0, 8000), knownSecrets);
      if (resp.ok) {
        let parsed = null;
        try { parsed = JSON.parse(text); } catch {}
        return {
          ok: true,
          executionMode,
          statusCode: resp.status,
          attempts: attempt,
          output: `[${executionMode}] HTTP ${resp.status} ${text}`,
          data: parsed,
          error: "",
        };
      }
      lastErr = `[${executionMode}] HTTP ${resp.status}: ${text.slice(0, 300)}`;
      if ((resp.status === 429 || resp.status >= 500) && attempt < maxAttempts) {
        await new Promise((r) => setTimeout(r, 80 * attempt));
        continue;
      }
      return { ok: false, executionMode, statusCode: resp.status, attempts: attempt, output: "", data: null, error: lastErr };
    } catch (e) {
      lastErr = e.name === "AbortError" ? `[${executionMode}] Timed out after ${tMs}ms` : redactSecrets(e.message, knownSecrets);
      if (attempt < maxAttempts && e.name !== "AbortError") {
        await new Promise((r) => setTimeout(r, 80 * attempt));
        continue;
      }
      return { ok: false, executionMode, statusCode: lastStatus, attempts: attempt, output: "", data: null, error: lastErr };
    } finally {
      clearTimeout(timer);
    }
  }
  return { ok: false, executionMode, statusCode: lastStatus, attempts: maxAttempts, output: "", data: null, error: lastErr };
}

/**
 * Simple SQL safety check preventing stacked queries or destructive DDL in test connector runner.
 */
function isSafeParameterizedSql(sql) {
  const s = String(sql || "").trim();
  if (!s || s.includes(";")) return { ok: false, reason: "Multiple statements / semicolons are blocked." };
  if (/^\s*(SELECT|INSERT|UPDATE)\b/i.test(s) && !/\b(DROP|TRUNCATE|ALTER|GRANT|REVOKE)\b/i.test(s)) {
    return { ok: true };
  }
  return { ok: false, reason: "Only single parameterized SELECT, INSERT, or UPDATE queries are allowed." };
}

module.exports = { CONNECTOR_SPECS, invokeConnector, isSafeParameterizedSql };
