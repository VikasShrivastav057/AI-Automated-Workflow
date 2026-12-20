"use strict";

const { SCHEMA_SQL, logAudit } = require("./db");
const { generateToken, hashPassword, verifyPassword } = require("./security");

/** Narrow async adapter preserving SQLite SQL and parameter binding.
 * @libsql/client is loaded only in cloud mode; the desktop host remains zero-dependency.
 */
function adaptLibsql(client) {
  return {
    prepare(sql) {
      const execute = (args) => client.execute({ sql, args });
      const rows = (result) => result.rows.map((row) =>
        Object.fromEntries(result.columns.map((col, i) => [col, row[i]])));
      return {
        async get(...args) { return rows(await execute(args))[0]; },
        async all(...args) { return rows(await execute(args)); },
        async run(...args) {
          const result = await execute(args);
          return { changes: result.rowsAffected, lastInsertRowid: result.lastInsertRowid };
        },
      };
    },
    close() { client.close(); },
  };
}

async function initializeCloudDatabase(client, { adminEmail, adminPassword, adminPasswordRotationId } = {}) {
  // All statements are fixed schema DDL, not user input.
  const statements = SCHEMA_SQL.split(";").map(sql => sql.trim()).filter(Boolean);
  await client.batch(statements.map(sql => ({ sql, args: [] })), "write");
  const db = adaptLibsql(client);
  const email = String(adminEmail || "").trim().toLowerCase();
  if (!email || !email.includes("@")) throw new Error("AIFLOW_ADMIN_EMAIL is required for cloud setup.");
  const current = await db.prepare("SELECT id, role FROM users WHERE email = ?").get(email);
  if (current && current.role !== "SUPER_ADMIN") {
    throw new Error("Configured cloud admin email is already used by a non-admin account.");
  }
  if (!current) {
    if (typeof adminPassword !== "string" || adminPassword.length < 12) {
      throw new Error("AIFLOW_ADMIN_PASSWORD must be set to a new password of at least 12 characters.");
    }
    const id = "usr_admin_" + generateToken(6);
    const now = Date.now();
    const created = await db.prepare(
      "INSERT OR IGNORE INTO users (id,email,display_name,workspace_name,password_hash,role,status,permissions_json,created_at,updated_at) VALUES (?,?,?, ?,?,'SUPER_ADMIN','ACTIVE',?,?,?)"
    ).run(id, email, "Super Admin", "AIFlow Cloud Workspace", hashPassword(adminPassword), JSON.stringify(["*"]), now, now);
    if (created.changes) await logAudit(db, {
      userId: id, actorEmail: "system", action: "ADMIN_BOOTSTRAPPED",
      target: email, summary: "Created cloud admin from secured configuration", severity: "SECURITY",
    });
  }
  const admin = await db.prepare("SELECT id, role FROM users WHERE email = ?").get(email);
  if (admin?.role !== "SUPER_ADMIN") throw new Error("Cloud administrator unavailable.");
  // An explicit, one-use operator rotation; normal redeploys never reset passwords.
  if (adminPasswordRotationId) {
    if (!/^[a-f0-9]{32}$/.test(adminPasswordRotationId)) throw new Error("Invalid cloud password rotation ID.");
    if (typeof adminPassword !== "string" || adminPassword.length < 12) throw new Error("Cloud admin password rotation requires at least 12 characters.");
    const marker = "cloud_admin_password_rotation:" + adminPasswordRotationId;
    if (!(await db.prepare("SELECT key FROM app_config WHERE key = ?").get(marker))) {
      const now = Date.now();
      const notApplied = "NOT EXISTS (SELECT 1 FROM app_config WHERE key = ?)";
      // Turso write batch is atomic; all concurrent cold starts use the same marker.
      await client.batch([
        { sql: "UPDATE users SET password_hash = ?, recovery_token_hash = NULL, recovery_expires_at = NULL, updated_at = ? WHERE id = ? AND role = 'SUPER_ADMIN' AND " + notApplied,
          args: [hashPassword(adminPassword), now, admin.id, marker] },
        { sql: "DELETE FROM sessions WHERE user_id = ? AND " + notApplied, args: [admin.id, marker] },
        { sql: "INSERT INTO audit_logs (id,user_id,actor_email,action,target,summary,severity,created_at) SELECT ?,?,'system','ADMIN_PASSWORD_ROTATED',?,'Cloud admin password rotated by operator','SECURITY',? WHERE " + notApplied,
          args: ["log_" + generateToken(16), admin.id, email, now, marker] },
        { sql: "INSERT OR IGNORE INTO app_config (key,value_json,updated_at) VALUES (?,'true',?)", args: [marker, now] },
      ], "write");
      console.info("AIFlow cloud administrator password rotation applied or already completed.");
    }
  }
  // Diagnostic reports only booleans; never log passwords, hashes, email addresses
  // or tokens. Confirms the actual cloud database agrees with the operator setting.
  if (adminPasswordRotationId) {
    const row = await db.prepare("SELECT password_hash,status FROM users WHERE id = ?").get(admin.id);
    const failure = await db.prepare("SELECT actor_email FROM audit_logs WHERE action = 'LOGIN_FAILED' ORDER BY created_at DESC LIMIT 1").get();
    console.info("AIFlow cloud administrator credential check", {
      configuredPasswordMatches: verifyPassword(adminPassword, row.password_hash),
      active: row.status === "ACTIVE",
      previousLoginMatchedAdmin: failure ? failure.actor_email === email : null,
      previousLoginMissingEmail: failure ? failure.actor_email === "unknown" : null,
    });
  }
  const defaults = {
    storage_mode: "cloud-turso-sqlite",
    webhook_max_bytes: 1024 * 1024,
    default_timezone: "Asia/Kolkata",
    registration_enabled: false,
    super_admin_email: email,
  };
  await client.batch(Object.entries(defaults).map(([key,value]) => ({
    sql: "INSERT OR IGNORE INTO app_config (key,value_json,updated_at) VALUES (?,?,?)",
    args: [key, JSON.stringify(value), Date.now()],
  })), "write");
  return { db, adminBoot: { id: admin.id, email, created: !current, bootstrapToken: null } };
}

async function openCloudDatabase() {
  if (!process.env.TURSO_DATABASE_URL || !process.env.TURSO_AUTH_TOKEN) {
    throw new Error("Configure TURSO_DATABASE_URL and TURSO_AUTH_TOKEN in Vercel.");
  }
  const { createClient } = require("@libsql/client");
  const client = createClient({ url: process.env.TURSO_DATABASE_URL, authToken: process.env.TURSO_AUTH_TOKEN });
  try {
    return await initializeCloudDatabase(client, {
      adminEmail: process.env.AIFLOW_ADMIN_EMAIL,
      adminPassword: process.env.AIFLOW_ADMIN_PASSWORD,
      adminPasswordRotationId: process.env.AIFLOW_ADMIN_PASSWORD_ROTATION_ID,
    });
  } catch (error) {
    client.close();
    throw error;
  }
}
module.exports = { adaptLibsql, initializeCloudDatabase, openCloudDatabase };
