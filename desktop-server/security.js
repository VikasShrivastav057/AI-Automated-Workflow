"use strict";

const crypto = require("node:crypto");
const dns = require("node:dns").promises;
const net = require("node:net");

const SECRET_PATTERNS = [
  /sk-[A-Za-z0-9_\-]{10,}/g,
  /AIza[0-9A-Za-z_\-]{20,}/g,
  /ghp_[0-9A-Za-z]{20,}/g,
  /xox[baprs]-[0-9A-Za-z\-]{10,}/g,
  /gsk_[0-9A-Za-z]{16,}/g,
  /Bearer\s+[A-Za-z0-9._\-]{12,}/gi,
  /Basic\s+[A-Za-z0-9+/=]{8,}/gi,
  /\b\d{8,12}:[A-Za-z0-9_\-]{25,}\b/g,
  /("(?:api_?key|authorization|token|secret|password|access_?token|refresh_?token|password_hash)"\s*:\s*")[^"]+(")/gi,
];

function redactSecrets(input, known = []) {
  if (input === null || input === undefined) return "";
  let out = String(input);
  for (const s of known) {
    if (typeof s === "string" && s.length >= 6) out = out.split(s).join("[REDACTED]");
  }
  SECRET_PATTERNS.forEach((re, idx) => {
    out = idx === SECRET_PATTERNS.length - 1
      ? out.replace(re, "$1[REDACTED]$2")
      : out.replace(re, "[REDACTED]");
  });
  return out;
}

function hashPassword(password) {
  if (typeof password !== "string" || password.length < 8) {
    throw new Error("Password must be at least 8 characters.");
  }
  const salt = crypto.randomBytes(16).toString("hex");
  const hash = crypto.scryptSync(password, salt, 64).toString("hex");
  return `scrypt:${salt}:${hash}`;
}

function verifyPassword(password, stored) {
  if (typeof password !== "string" || typeof stored !== "string") return false;
  const parts = stored.split(":");
  if (parts.length !== 3 || parts[0] !== "scrypt") return false;
  const derived = crypto.scryptSync(password, parts[1], 64);
  const expected = Buffer.from(parts[2], "hex");
  if (derived.length !== expected.length) return false;
  return crypto.timingSafeEqual(derived, expected);
}

function sha256Hex(str) {
  return crypto.createHash("sha256").update(str, "utf8").digest("hex");
}

function generateToken(bytes = 32) {
  return crypto.randomBytes(bytes).toString("hex");
}

function signWebhookPayload(secret, rawBody) {
  return "sha256=" + crypto.createHmac("sha256", secret).update(rawBody, "utf8").digest("hex");
}

function verifyWebhookSignature(secret, rawBody, headerSig) {
  if (!secret || !headerSig) return false;
  const expected = signWebhookPayload(secret, rawBody);
  const a = Buffer.from(expected, "utf8");
  const b = Buffer.from(String(headerSig).trim(), "utf8");
  if (a.length !== b.length) return false;
  return crypto.timingSafeEqual(a, b);
}

const BLOCKED_HOSTS = new Set([
  "localhost", "localhost.localdomain", "metadata.google.internal",
  "metadata", "169.254.169.254", "0.0.0.0", "::1",
]);

function isPrivateIp(ip) {
  if (!ip) return true;
  if (ip.startsWith("::ffff:")) ip = ip.slice(7);
  if (net.isIPv4(ip)) {
    const [a, b] = ip.split(".").map(Number);
    if (a === 0 || a === 10 || a === 127) return true;
    if (a === 169 && b === 254) return true;
    if (a === 172 && b >= 16 && b <= 31) return true;
    if (a === 192 && b === 168) return true;
    if (a === 100 && b >= 64 && b <= 127) return true;
    if (a >= 224) return true;
    return false;
  }
  if (net.isIPv6(ip)) {
    const low = ip.toLowerCase();
    if (low === "::" || low === "::1") return true;
    if (low.startsWith("fc") || low.startsWith("fd")) return true;
    if (low.startsWith("fe8") || low.startsWith("fe9") || low.startsWith("fea") || low.startsWith("feb")) return true;
    if (low.startsWith("ff")) return true;
    return false;
  }
  return true;
}

async function validateOutboundUrl(rawUrl, options = {}) {
  const allowLocalMock = Boolean(options.allowLocalMock);
  if (!rawUrl || typeof rawUrl !== "string") return { ok: false, reason: "Empty URL" };
  let parsed;
  try {
    parsed = new URL(rawUrl.trim());
  } catch {
    return { ok: false, reason: "Malformed URL" };
  }
  if (parsed.protocol !== "https:" && parsed.protocol !== "http:") {
    return { ok: false, reason: "Only http/https schemes allowed" };
  }
  // Reject raw integer/hex/octal obfuscated IPv4 literals BEFORE URL normalization turns them into 127.0.0.1
  const rawHostMatch = rawUrl.trim().match(/^https?:\/\/(?:[^/@?#]*@)?(\[[^\]]+\]|[^:/?#]+)/i);
  const rawHost = rawHostMatch ? rawHostMatch[1].toLowerCase() : "";
  if (
    /^\d+$/.test(rawHost) ||
    /^0x[0-9a-f]+$/i.test(rawHost) ||
    /^0x[0-9a-f]+\./i.test(rawHost) ||
    /^0\d+\./.test(rawHost) ||
    /\.0\d+/.test(rawHost)
  ) {
    return { ok: false, reason: `Blocked obfuscated IP literal '${rawHost}'` };
  }
  const host = parsed.hostname.toLowerCase().replace(/^\[|\]$/g, "");
  if (allowLocalMock && (host === "127.0.0.1" || host === "localhost")) {
    return { ok: true, url: parsed.toString() };
  }
  if (BLOCKED_HOSTS.has(host) || host.endsWith(".local") || host.endsWith(".internal")) {
    return { ok: false, reason: `Blocked internal host '${host}'` };
  }
  if (net.isIP(host)) {
    if (isPrivateIp(host)) return { ok: false, reason: `Blocked private/reserved IP '${host}'` };
    return { ok: true, url: parsed.toString() };
  }
  try {
    const records = await dns.lookup(host, { all: true });
    for (const r of records) {
      if (isPrivateIp(r.address)) {
        return { ok: false, reason: `Host '${host}' resolves to blocked IP ${r.address}` };
      }
    }
  } catch (e) {
    return { ok: false, reason: `DNS resolution failed for '${host}': ${e.message}` };
  }
  return { ok: true, url: parsed.toString() };
}

function csvNeutralize(raw) {
  const s = redactSecrets(raw).replace(/[\r\n]/g, " ");
  if (s.length > 0 && "=+-@\t".includes(s[0])) return `'${s}`;
  return s;
}

module.exports = {
  redactSecrets,
  hashPassword,
  verifyPassword,
  sha256Hex,
  generateToken,
  signWebhookPayload,
  verifyWebhookSignature,
  validateOutboundUrl,
  isPrivateIp,
  csvNeutralize,
};
