"use strict";

const { redactSecrets } = require("../security");

const DEFAULT_GROQ_ENDPOINT = "https://api.groq.com/openai/v1/chat/completions";
const DEFAULT_GROQ_MODEL = "openai/gpt-oss-20b";

/**
 * Primary Groq AI adapter.
 * - Reads API key strictly from server-side process.env.GROQ_API_KEY (or explicit opt-in override for tests).
 * - NEVER falls back to Gemini or any other provider on error.
 * - Reports exact HTTP status, error message, latency, and token usage.
 */
async function callGroq({
  prompt,
  systemPrompt = "You are a concise automation assistant.",
  model = process.env.GROQ_MODEL || DEFAULT_GROQ_MODEL,
  jsonMode = false,
  temperature = 0.2,
  maxTokens = 512,
  timeoutMs = 15_000,
  maxRetries = 1,
  apiKey = process.env.GROQ_API_KEY || "",
  endpoint = process.env.GROQ_API_ENDPOINT || DEFAULT_GROQ_ENDPOINT,
  fetchImpl = globalThis.fetch,
} = {}) {
  const key = String(apiKey || "").trim();
  if (!key) {
    return {
      ok: false,
      provider: "GROQ",
      model,
      executionMode: "CONFIGURATION_REQUIRED",
      statusCode: 0,
      text: "",
      parsedJson: null,
      usage: { promptTokens: 0, completionTokens: 0, totalTokens: 0 },
      attempts: 0,
      durationMs: 0,
      error: "GROQ_API_KEY is not configured in the server environment.",
    };
  }

  const isMockEndpoint = /^https?:\/\/(127\.0\.0\.1|localhost)(:\d+)?\//i.test(endpoint);
  const startAll = Date.now();
  const boundedRetries = Math.min(Math.max(Number(maxRetries) || 0, 0), 3);
  const boundedTimeout = Math.min(Math.max(Number(timeoutMs) || 15_000, 100), 60_000);

  const payload = {
    model,
    temperature: Math.min(Math.max(Number(temperature) || 0, 0), 2),
    max_tokens: Math.min(Math.max(Number(maxTokens) || 512, 16), 8192),
    messages: [
      { role: "system", content: String(systemPrompt) },
      { role: "user", content: String(prompt || "") },
    ],
  };
  if (jsonMode) {
    payload.response_format = { type: "json_object" };
  }

  let lastErr = "";
  let lastStatus = 0;

  for (let attempt = 1; attempt <= boundedRetries + 1; attempt++) {
    const controller = new AbortController();
    const timer = setTimeout(() => controller.abort(), boundedTimeout);
    try {
      const resp = await fetchImpl(endpoint, {
        method: "POST",
        headers: {
          "Content-Type": "application/json",
          Authorization: `Bearer ${key}`,
        },
        body: JSON.stringify(payload),
        redirect: "manual",
        signal: controller.signal,
      });
      lastStatus = resp.status;
      const rawText = await resp.text();

      let json = null;
      try {
        json = JSON.parse(rawText);
      } catch {
        // leave null
      }

      if (!resp.ok) {
        const apiMsg = json?.error?.message || rawText.slice(0, 300) || `HTTP ${resp.status}`;
        lastErr = redactSecrets(`Groq API error (HTTP ${resp.status}): ${apiMsg}`, [key]);
        // Retry only on transient rate-limit (429) or server errors (5xx)
        const retryable = resp.status === 429 || (resp.status >= 500 && resp.status <= 599);
        if (retryable && attempt <= boundedRetries) {
          const retryAfterSec = Number(resp.headers?.get?.("retry-after") || 0);
          const waitMs = retryAfterSec > 0 ? Math.min(retryAfterSec * 1000, 3000) : 150 * attempt;
          await new Promise((r) => setTimeout(r, waitMs));
          continue;
        }
        return {
          ok: false,
          provider: "GROQ",
          model,
          executionMode: isMockEndpoint ? "MOCK" : "LIVE",
          statusCode: resp.status,
          text: "",
          parsedJson: null,
          usage: { promptTokens: 0, completionTokens: 0, totalTokens: 0 },
          attempts: attempt,
          durationMs: Date.now() - startAll,
          error: lastErr,
        };
      }

      const content = json?.choices?.[0]?.message?.content ?? "";
      let parsedJson = null;
      if (jsonMode) {
        try {
          parsedJson = JSON.parse(content);
        } catch (e) {
          return {
            ok: false,
            provider: "GROQ",
            model: json?.model || model,
            executionMode: isMockEndpoint ? "MOCK" : "LIVE",
            statusCode: resp.status,
            text: redactSecrets(String(content).slice(0, 2000), [key]),
            parsedJson: null,
            usage: extractUsage(json?.usage),
            attempts: attempt,
            durationMs: Date.now() - startAll,
            error: `Structured JSON output invalid: ${e.message}`,
          };
        }
      }

      return {
        ok: true,
        provider: "GROQ",
        model: json?.model || model,
        executionMode: isMockEndpoint ? "MOCK" : "LIVE",
        statusCode: resp.status,
        text: redactSecrets(String(content), [key]),
        parsedJson,
        usage: extractUsage(json?.usage),
        attempts: attempt,
        durationMs: Date.now() - startAll,
        error: "",
      };
    } catch (e) {
      const isTimeout = e?.name === "AbortError";
      lastErr = isTimeout
        ? `Groq request timed out after ${boundedTimeout}ms.`
        : redactSecrets(e?.message || "Network error calling Groq.", [key]);
      if (!isTimeout && attempt <= boundedRetries) {
        await new Promise((r) => setTimeout(r, 150 * attempt));
        continue;
      }
      return {
        ok: false,
        provider: "GROQ",
        model,
        executionMode: isMockEndpoint ? "MOCK" : "LIVE",
        statusCode: lastStatus,
        text: "",
        parsedJson: null,
        usage: { promptTokens: 0, completionTokens: 0, totalTokens: 0 },
        attempts: attempt,
        durationMs: Date.now() - startAll,
        error: lastErr,
      };
    } finally {
      clearTimeout(timer);
    }
  }

  return {
    ok: false,
    provider: "GROQ",
    model,
    executionMode: isMockEndpoint ? "MOCK" : "LIVE",
    statusCode: lastStatus,
    text: "",
    parsedJson: null,
    usage: { promptTokens: 0, completionTokens: 0, totalTokens: 0 },
    attempts: boundedRetries + 1,
    durationMs: Date.now() - startAll,
    error: lastErr || "Groq request failed.",
  };
}

function extractUsage(u) {
  return {
    promptTokens: Number(u?.prompt_tokens || 0),
    completionTokens: Number(u?.completion_tokens || 0),
    totalTokens: Number(u?.total_tokens || 0),
  };
}

const DEFAULT_GROQ_MODELS_ENDPOINT = "https://api.groq.com/openai/v1/models";

function resolveModelsEndpoint(chatEndpoint) {
  const raw = String(chatEndpoint || "").trim();
  if (!raw) return DEFAULT_GROQ_MODELS_ENDPOINT;
  if (/\/models\/?$/i.test(raw)) return raw;
  if (/\/chat\/completions\/?$/i.test(raw)) {
    return raw.replace(/\/chat\/completions\/?$/i, "/models");
  }
  return raw.replace(/\/+$/, "") + "/models";
}

/**
 * Fetches active model IDs directly from Groq's /openai/v1/models API.
 * Never returns invented or hardcoded fallback model lists.
 */
async function listGroqModels({
  apiKey = process.env.GROQ_API_KEY || "",
  endpoint = process.env.GROQ_MODELS_ENDPOINT || resolveModelsEndpoint(process.env.GROQ_API_ENDPOINT || DEFAULT_GROQ_ENDPOINT),
  timeoutMs = 10_000,
  fetchImpl = globalThis.fetch,
} = {}) {
  const key = String(apiKey || "").trim();
  const modelsUrl = resolveModelsEndpoint(endpoint);
  if (!key) {
    return {
      ok: false,
      provider: "GROQ",
      executionMode: "CONFIGURATION_REQUIRED",
      statusCode: 0,
      models: [],
      durationMs: 0,
      error: "GROQ_API_KEY is not configured in the server environment.",
    };
  }
  const isMockEndpoint = /^https?:\/\/(127\.0\.0\.1|localhost)(:\d+)?\//i.test(modelsUrl);
  const start = Date.now();
  const boundedTimeout = Math.min(Math.max(Number(timeoutMs) || 10_000, 100), 30_000);
  const controller = new AbortController();
  const timer = setTimeout(() => controller.abort(), boundedTimeout);
  try {
    const resp = await fetchImpl(modelsUrl, {
      method: "GET",
      headers: {
        Authorization: `Bearer ${key}`,
      },
      redirect: "manual",
      signal: controller.signal,
    });
    const rawText = await resp.text();
    let json = null;
    try { json = JSON.parse(rawText); } catch {}
    if (!resp.ok) {
      const msg = json?.error?.message || rawText.slice(0, 300) || `HTTP ${resp.status}`;
      return {
        ok: false,
        provider: "GROQ",
        executionMode: isMockEndpoint ? "MOCK" : "LIVE",
        statusCode: resp.status,
        models: [],
        durationMs: Date.now() - start,
        error: redactSecrets(`Groq models API error (HTTP ${resp.status}): ${msg}`, [key]),
      };
    }
    const models = Array.isArray(json?.data)
      ? json.data
          .filter((m) => m && typeof m.id === "string" && m.id.trim() && m.active !== false)
          .map((m) => m.id.trim())
          .sort()
      : [];
    return {
      ok: true,
      provider: "GROQ",
      executionMode: isMockEndpoint ? "MOCK" : "LIVE",
      statusCode: resp.status,
      models,
      durationMs: Date.now() - start,
      error: "",
    };
  } catch (e) {
    const isTimeout = e?.name === "AbortError";
    return {
      ok: false,
      provider: "GROQ",
      executionMode: isMockEndpoint ? "MOCK" : "LIVE",
      statusCode: 0,
      models: [],
      durationMs: Date.now() - start,
      error: isTimeout
        ? `Groq models request timed out after ${boundedTimeout}ms.`
        : redactSecrets(e?.message || "Network error fetching Groq models.", [key]),
    };
  } finally {
    clearTimeout(timer);
  }
}

module.exports = {
  callGroq,
  listGroqModels,
  resolveModelsEndpoint,
  DEFAULT_GROQ_MODEL,
  DEFAULT_GROQ_ENDPOINT,
  DEFAULT_GROQ_MODELS_ENDPOINT,
};
