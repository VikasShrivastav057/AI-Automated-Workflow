#!/usr/bin/env node
"use strict";

/**
 * Controlled live verification script for Groq (primary AI engine).
 * Sends at most 2 lightweight requests to respect free-tier limits.
 * Reads GROQ_API_KEY strictly from process.env — NEVER falls back to Gemini.
 */

const { loadEnv } = require("../../desktop-server/env");
loadEnv();
const { callGroq } = require("../../desktop-server/adapters/groq");

async function main() {
  if (!process.env.GROQ_API_KEY) {
    console.log("STATUS: CONFIGURATION REQUIRED — GROQ_API_KEY is not set in environment.");
    process.exit(0);
  }
  console.log("Running controlled Groq LIVE verification (2 requests max)...");

  const textRes = await callGroq({
    prompt: "Reply with the exact word: VERIFIED",
    maxTokens: 256,
    temperature: 0,
    timeoutMs: 15_000,
  });
  console.log("Test 1 (text):", JSON.stringify({
    ok: textRes.ok,
    executionMode: textRes.executionMode,
    model: textRes.model,
    statusCode: textRes.statusCode,
    durationMs: textRes.durationMs,
    usage: textRes.usage,
    output: textRes.text,
    error: textRes.error,
  }));

  const jsonRes = await callGroq({
    prompt: 'Return JSON only with keys "priority" (high|low) and "summary" (short string) for: "Server down urgent"',
    jsonMode: true,
    maxTokens: 512,
    temperature: 0,
    timeoutMs: 15_000,
  });
  console.log("Test 2 (structured JSON):", JSON.stringify({
    ok: jsonRes.ok,
    executionMode: jsonRes.executionMode,
    model: jsonRes.model,
    statusCode: jsonRes.statusCode,
    durationMs: jsonRes.durationMs,
    usage: jsonRes.usage,
    parsedJson: jsonRes.parsedJson,
    error: jsonRes.error,
  }));

  if (!textRes.ok || !jsonRes.ok) process.exit(1);
}

main().catch((e) => {
  console.error("GROQ LIVE TEST FAILED:", e.message);
  process.exit(1);
});
