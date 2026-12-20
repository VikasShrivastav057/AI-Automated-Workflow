"use strict";

const { DatabaseSync } = require("node:sqlite");
const fs = require("node:fs");
const path = require("node:path");
const { hashPassword, generateToken, sha256Hex, redactSecrets } = require("./security");

const SCHEMA_SQL = `
    CREATE TABLE IF NOT EXISTS users (
      id TEXT PRIMARY KEY,
      email TEXT NOT NULL UNIQUE,
      display_name TEXT NOT NULL DEFAULT '',
      workspace_name TEXT NOT NULL DEFAULT 'Personal Workspace',
      password_hash TEXT NOT NULL,
      role TEXT NOT NULL CHECK(role IN ('USER', 'ADMIN', 'SUPER_ADMIN')) DEFAULT 'USER',
      status TEXT NOT NULL CHECK(status IN ('ACTIVE', 'SUSPENDED')) DEFAULT 'ACTIVE',
      permissions_json TEXT NOT NULL DEFAULT '["workflows:rw","executions:r","backups:rw"]',
      recovery_token_hash TEXT,
      recovery_expires_at INTEGER,
      created_at INTEGER NOT NULL,
      updated_at INTEGER NOT NULL
    );

    CREATE TABLE IF NOT EXISTS sessions (
      token_hash TEXT PRIMARY KEY,
      user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
      expires_at INTEGER NOT NULL,
      created_at INTEGER NOT NULL
    );

    CREATE TABLE IF NOT EXISTS workflows (
      id TEXT PRIMARY KEY,
      user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
      name TEXT NOT NULL,
      description TEXT NOT NULL DEFAULT '',
      status TEXT NOT NULL CHECK(status IN ('DRAFT', 'ACTIVE', 'PAUSED')) DEFAULT 'DRAFT',
      trigger_type TEXT NOT NULL DEFAULT 'MANUAL',
      schedule_expr TEXT,
      schedule_timezone TEXT NOT NULL DEFAULT 'Asia/Kolkata',
      missed_run_policy TEXT NOT NULL CHECK(missed_run_policy IN ('SKIP', 'RUN_ON_RESUME', 'ALERT')) DEFAULT 'SKIP',
      last_scheduled_slot TEXT,
      webhook_secret TEXT,
      requires_approval INTEGER NOT NULL DEFAULT 1,
      nodes_json TEXT NOT NULL DEFAULT '[]',
      edges_json TEXT NOT NULL DEFAULT '[]',
      version INTEGER NOT NULL DEFAULT 1,
      run_count INTEGER NOT NULL DEFAULT 0,
      last_run_status TEXT NOT NULL DEFAULT 'NEVER',
      created_at INTEGER NOT NULL,
      updated_at INTEGER NOT NULL
    );

    CREATE TABLE IF NOT EXISTS executions (
      id TEXT PRIMARY KEY,
      user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
      workflow_id TEXT NOT NULL,
      workflow_name TEXT NOT NULL,
      mode TEXT NOT NULL DEFAULT 'LIVE',
      status TEXT NOT NULL CHECK(status IN ('RUNNING', 'AWAITING_APPROVAL', 'SUCCESS', 'FAILED', 'CANCELLED', 'INTERRUPTED')),
      trigger_summary TEXT NOT NULL DEFAULT '',
      idempotency_key TEXT NOT NULL,
      total_duration_ms INTEGER NOT NULL DEFAULT 0,
      error_summary TEXT,
      started_at INTEGER NOT NULL,
      finished_at INTEGER,
      created_at INTEGER NOT NULL,
      updated_at INTEGER NOT NULL
    );

    CREATE TABLE IF NOT EXISTS execution_logs (
      id INTEGER PRIMARY KEY AUTOINCREMENT,
      execution_id TEXT NOT NULL REFERENCES executions(id) ON DELETE CASCADE,
      node_id TEXT NOT NULL,
      label TEXT NOT NULL,
      type_name TEXT NOT NULL,
      status TEXT NOT NULL,
      duration_ms INTEGER NOT NULL DEFAULT 0,
      input_preview TEXT NOT NULL DEFAULT '',
      output_preview TEXT NOT NULL DEFAULT '',
      error TEXT NOT NULL DEFAULT '',
      created_at INTEGER NOT NULL
    );

    CREATE TABLE IF NOT EXISTS agents (
      id TEXT PRIMARY KEY,
      user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
      name TEXT NOT NULL,
      description TEXT NOT NULL DEFAULT '',
      objective TEXT NOT NULL DEFAULT '',
      provider TEXT NOT NULL DEFAULT 'GEMINI',
      model_name TEXT NOT NULL DEFAULT 'gemini-4-hydrogen',
      requires_approval INTEGER NOT NULL DEFAULT 1,
      created_at INTEGER NOT NULL,
      updated_at INTEGER NOT NULL
    );

    CREATE TABLE IF NOT EXISTS connectors (
      id TEXT PRIMARY KEY,
      user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
      connector_key TEXT NOT NULL,
      name TEXT NOT NULL,
      category TEXT NOT NULL DEFAULT 'API',
      base_url TEXT NOT NULL DEFAULT '',
      auth_type TEXT NOT NULL DEFAULT 'NONE',
      status TEXT NOT NULL DEFAULT 'AVAILABLE',
      mode_label TEXT NOT NULL DEFAULT 'CONFIG_REQUIRED',
      created_at INTEGER NOT NULL,
      updated_at INTEGER NOT NULL
    );

    CREATE TABLE IF NOT EXISTS browser_workers (
      id TEXT PRIMARY KEY,
      user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
      name TEXT NOT NULL,
      token_hash TEXT NOT NULL UNIQUE,
      created_at INTEGER NOT NULL,
      expires_at INTEGER NOT NULL,
      revoked_at INTEGER
    );

    CREATE TABLE IF NOT EXISTS browser_jobs (
      id TEXT PRIMARY KEY,
      user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
      workflow_id TEXT NOT NULL,
      node_id TEXT NOT NULL,
      execution_id TEXT NOT NULL REFERENCES executions(id) ON DELETE CASCADE,
      worker_id TEXT REFERENCES browser_workers(id),
      status TEXT NOT NULL CHECK(status IN ('QUEUED','RUNNING','SUCCESS','FAILED','CANCELLED','EXPIRED')),
      spec_json TEXT NOT NULL,
      result_json TEXT,
      created_at INTEGER NOT NULL,
      updated_at INTEGER NOT NULL,
      expires_at INTEGER NOT NULL,
      lease_until INTEGER,
      UNIQUE(execution_id,node_id)
    );

    CREATE INDEX IF NOT EXISTS idx_browser_jobs_owner ON browser_jobs(user_id,status,created_at);

    CREATE TABLE IF NOT EXISTS api_credentials (
      id TEXT PRIMARY KEY,
      user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
      name TEXT NOT NULL,
      origin TEXT NOT NULL,
      token_encrypted TEXT NOT NULL,
      updated_at INTEGER NOT NULL
    );

    CREATE TABLE IF NOT EXISTS gmail_oauth_states (
      state_hash TEXT PRIMARY KEY,
      user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
      verifier TEXT NOT NULL,
      expires_at INTEGER NOT NULL
    );
    CREATE TABLE IF NOT EXISTS gmail_credentials (
      user_id TEXT PRIMARY KEY REFERENCES users(id) ON DELETE CASCADE,
      refresh_encrypted TEXT NOT NULL,
      updated_at INTEGER NOT NULL
    );

    CREATE TABLE IF NOT EXISTS audit_logs (
      id TEXT PRIMARY KEY,
      user_id TEXT,
      actor_email TEXT NOT NULL DEFAULT 'system',
      action TEXT NOT NULL,
      target TEXT NOT NULL,
      summary TEXT NOT NULL,
      severity TEXT NOT NULL CHECK(severity IN ('INFO', 'WARN', 'SECURITY')) DEFAULT 'INFO',
      created_at INTEGER NOT NULL
    );

    CREATE TABLE IF NOT EXISTS webhooks_seen (
      workflow_id TEXT NOT NULL,
      idempotency_key TEXT NOT NULL,
      received_at INTEGER NOT NULL,
      PRIMARY KEY (workflow_id, idempotency_key)
    );

    CREATE TABLE IF NOT EXISTS scheduler_runs (
      workflow_id TEXT NOT NULL,
      slot_key TEXT NOT NULL,
      execution_id TEXT,
      outcome TEXT NOT NULL,
      recorded_at INTEGER NOT NULL,
      PRIMARY KEY (workflow_id, slot_key)
    );

    CREATE TABLE IF NOT EXISTS app_config (
      key TEXT PRIMARY KEY,
      value_json TEXT NOT NULL,
      updated_at INTEGER NOT NULL
    );

    CREATE TABLE IF NOT EXISTS backups (
      id TEXT PRIMARY KEY,
      user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
      file_name TEXT NOT NULL,
      sha256 TEXT NOT NULL,
      size_bytes INTEGER NOT NULL,
      workflow_count INTEGER NOT NULL,
      execution_count INTEGER NOT NULL,
      created_at INTEGER NOT NULL
    );

    CREATE TABLE IF NOT EXISTS ai_usage_logs (
      id TEXT PRIMARY KEY,
      user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
      agent_id TEXT,
      provider TEXT NOT NULL,
      model TEXT NOT NULL,
      execution_mode TEXT NOT NULL,
      prompt_tokens INTEGER NOT NULL DEFAULT 0,
      completion_tokens INTEGER NOT NULL DEFAULT 0,
      total_tokens INTEGER NOT NULL DEFAULT 0,
      duration_ms INTEGER NOT NULL DEFAULT 0,
      success INTEGER NOT NULL CHECK(success IN (0, 1)) DEFAULT 0,
      error_message TEXT NOT NULL DEFAULT '',
      created_at INTEGER NOT NULL
    );

    CREATE TABLE IF NOT EXISTS cloud_rate_limits (
      bucket TEXT PRIMARY KEY,
      minute_slot INTEGER NOT NULL,
      hits INTEGER NOT NULL
    );

    CREATE TABLE IF NOT EXISTS cloud_backup_payloads (
      backup_id TEXT PRIMARY KEY REFERENCES backups(id) ON DELETE CASCADE,
      envelope_json TEXT NOT NULL
    );

    CREATE INDEX IF NOT EXISTS idx_wf_user ON workflows(user_id);
    CREATE INDEX IF NOT EXISTS idx_exec_user ON executions(user_id, created_at DESC);
    CREATE INDEX IF NOT EXISTS idx_exec_logs_exec ON execution_logs(execution_id);
    CREATE INDEX IF NOT EXISTS idx_audit_created ON audit_logs(created_at DESC);
    CREATE INDEX IF NOT EXISTS idx_ai_usage_user_created ON ai_usage_logs(user_id, created_at DESC);
    CREATE INDEX IF NOT EXISTS idx_ai_usage_provider ON ai_usage_logs(provider, created_at DESC);
    CREATE UNIQUE INDEX IF NOT EXISTS idx_exec_idem ON executions(user_id, idempotency_key);
  `;

function openDatabase(dbPath) {
  const resolved = dbPath === ":memory:" ? ":memory:" : path.resolve(dbPath);
  if (resolved !== ":memory:") {
    fs.mkdirSync(path.dirname(resolved), { recursive: true });
  }
  const db = new DatabaseSync(resolved);
  if (resolved !== ":memory:") {
    db.exec("PRAGMA journal_mode = WAL;");
    db.exec("PRAGMA busy_timeout = 5000;");
  }
  db.exec("PRAGMA foreign_keys = ON;");

  db.exec(SCHEMA_SQL);

  const now = Date.now();
  const upsertConfig = db.prepare(
    "INSERT OR IGNORE INTO app_config (key, value_json, updated_at) VALUES (?, ?, ?)"
  );
  upsertConfig.run("storage_mode", JSON.stringify("desktop-local-sqlite"), now);
  upsertConfig.run("webhook_max_bytes", JSON.stringify(1024 * 1024), now);
  upsertConfig.run("default_timezone", JSON.stringify("Asia/Kolkata"), now);
  upsertConfig.run("registration_enabled", JSON.stringify(true), now);
  upsertConfig.run("super_admin_email", JSON.stringify(process.env.AIFLOW_ADMIN_EMAIL || "vikas.shrivastav524@gmail.com"), now);
  upsertConfig.run("ai_providers", JSON.stringify({
    defaultProvider: "GROQ",
    autoSwitch: false,
    providers: {
      GROQ: {
        enabled: true,
        defaultModel: process.env.GROQ_MODEL || "openai/gpt-oss-20b",
        runtime: "node-server-api",
      },
      GEMINI: {
        enabled: true,
        defaultModel: "gemini-4-hydrogen",
        fallbackModel: "gemini-3.5-flash-lite",
        runtime: "android-firebase-ai-logic",
      },
    },
  }), now);

  return db;
}

function logAudit(db, { userId = null, actorEmail = "system", action, target, summary, severity = "INFO" }) {
  const id = `log_${Date.now()}_${generateToken(4)}`;
  const result = db.prepare(
    "INSERT INTO audit_logs (id, user_id, actor_email, action, target, summary, severity, created_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?)"
  ).run(id, userId, String(actorEmail).slice(0, 120), String(action).slice(0, 100), String(target).slice(0, 200), redactSecrets(summary).slice(0, 1000), severity, Date.now());
  return result && typeof result.then === "function" ? result.then(() => id) : id;
}

function bootstrapSuperAdmin(db, { adminEmail, adminPassword }) {
  const email = (adminEmail || "vikas.shrivastav524@gmail.com").trim().toLowerCase();
  const existing = db.prepare("SELECT id, role FROM users WHERE email = ?").get(email);
  if (existing) {
    if (existing.role !== "SUPER_ADMIN") {
      db.prepare("UPDATE users SET role = 'SUPER_ADMIN', status = 'ACTIVE', updated_at = ? WHERE id = ?")
        .run(Date.now(), existing.id);
    }
    return { created: false, id: existing.id, email, bootstrapToken: null };
  }
  const now = Date.now();
  const id = `usr_admin_${generateToken(6)}`;
  if (adminPassword && adminPassword.length >= 8) {
    db.prepare(
      "INSERT INTO users (id, email, display_name, workspace_name, password_hash, role, status, permissions_json, created_at, updated_at) VALUES (?, ?, ?, ?, ?, 'SUPER_ADMIN', 'ACTIVE', ?, ?, ?)"
    ).run(id, email, "Super Admin", "AIFlow Admin Control Plane", hashPassword(adminPassword), JSON.stringify(["*"]), now, now);
    logAudit(db, { userId: id, actorEmail: "system", action: "ADMIN_BOOTSTRAPPED", target: email, summary: "Initialized designated Super Admin from environment password", severity: "SECURITY" });
    return { created: true, id, email, bootstrapToken: null };
  }
  // No password provided via env — generate a random one-time recovery/setup token (NEVER a hardcoded password!)
  const lockedHash = hashPassword(generateToken(24));
  const setupToken = generateToken(16);
  db.prepare(
    "INSERT INTO users (id, email, display_name, workspace_name, password_hash, role, status, permissions_json, recovery_token_hash, recovery_expires_at, created_at, updated_at) VALUES (?, ?, ?, ?, ?, 'SUPER_ADMIN', 'ACTIVE', ?, ?, ?, ?, ?)"
  ).run(id, email, "Super Admin", "AIFlow Admin Control Plane", lockedHash, JSON.stringify(["*"]), sha256Hex(setupToken), now + 24 * 3600_000, now, now);
  logAudit(db, { userId: id, actorEmail: "system", action: "ADMIN_SETUP_TOKEN_ISSUED", target: email, summary: "Super Admin created without env password; use one-time recovery token to set password", severity: "SECURITY" });
  return { created: true, id, email, bootstrapToken: setupToken };
}

/** Recovers any in-flight RUNNING executions left behind after a crash/restart. */
function recoverInterruptedExecutions(db) {
  const rows = db.prepare("SELECT id, user_id, workflow_id, workflow_name FROM executions WHERE status = 'RUNNING'").all();
  const now = Date.now();
  for (const row of rows) {
    db.prepare(
      "UPDATE executions SET status = 'INTERRUPTED', error_summary = ?, finished_at = ?, updated_at = ? WHERE id = ?"
    ).run("Recovered after server restart — safe to resume or rerun.", now, now, row.id);
    logAudit(db, {
      userId: row.user_id,
      actorEmail: "system",
      action: "EXECUTION_RECOVERED",
      target: row.id,
      summary: `Marked interrupted run '${row.workflow_name}' on restart`,
      severity: "WARN",
    });
  }
  return rows.length;
}

module.exports = {
  SCHEMA_SQL,
  openDatabase,
  logAudit,
  bootstrapSuperAdmin,
  recoverInterruptedExecutions,
};
