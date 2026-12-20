"use strict";

const { SCHEMA_SQL, logAudit } = require("./db");
const { generateToken, hashPassword } = require("./security");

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

async function initializeCloudDatabase(client, { adminEmail, adminPassword } = {}) {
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
    });
  } catch (error) {
    client.close();
    throw error;
  }
}
module.exports = { adaptLibsql, initializeCloudDatabase, openCloudDatabase };
