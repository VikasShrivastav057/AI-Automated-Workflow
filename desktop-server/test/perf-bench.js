"use strict";

const fs = require("node:fs");
const os = require("node:os");
const path = require("node:path");
const { performance } = require("node:perf_hooks");
const { createAiflowServer } = require("../server");

function percentile(sorted, p) {
  if (!sorted.length) return 0;
  const idx = Math.min(sorted.length - 1, Math.ceil((p / 100) * sorted.length) - 1);
  return Number(sorted[idx].toFixed(2));
}

async function runBatch(concurrency, fn) {
  const start = performance.now();
  const cpuStart = process.cpuUsage();
  const latencies = [];
  let errors = 0;

  await Promise.all(
    Array.from({ length: concurrency }, async (_, i) => {
      const t0 = performance.now();
      try {
        await fn(i);
      } catch {
        errors++;
      } finally {
        latencies.push(performance.now() - t0);
      }
    })
  );

  const elapsedMs = performance.now() - start;
  const cpu = process.cpuUsage(cpuStart);
  latencies.sort((a, b) => a - b);
  const avg = latencies.reduce((a, b) => a + b, 0) / latencies.length;
  const mem = process.memoryUsage();
  return {
    concurrency,
    errors,
    minMs: Number(latencies[0].toFixed(2)),
    avgMs: Number(avg.toFixed(2)),
    p95Ms: percentile(latencies, 95),
    maxMs: Number(latencies[latencies.length - 1].toFixed(2)),
    rps: Number(((concurrency / Math.max(elapsedMs, 0.1)) * 1000).toFixed(1)),
    rssMb: Number((mem.rss / 1048576).toFixed(1)),
    heapMb: Number((mem.heapUsed / 1048576).toFixed(1)),
    cpuMs: Number(((cpu.user + cpu.system) / 1000).toFixed(1)),
  };
}

async function main() {
  const tmpDir = fs.mkdtempSync(path.join(os.tmpdir(), "aiflow-bench-"));
  const app = createAiflowServer({
    dbPath: path.join(tmpDir, "bench.sqlite"),
    backupDir: path.join(tmpDir, "backups"),
    adminEmail: "vikas.shrivastav524@gmail.com",
    adminPassword: "BenchPassword!2026",
  });
  const addr = await app.start(0, "127.0.0.1");
  const baseUrl = `http://127.0.0.1:${addr.port}`;

  try {
    const loginRes = await fetch(`${baseUrl}/api/auth/login`, {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ email: "vikas.shrivastav524@gmail.com", password: "BenchPassword!2026" }),
    });
    const { token } = await loginRes.json();

    const wfRes = await fetch(`${baseUrl}/api/workflows`, {
      method: "POST",
      headers: { "Content-Type": "application/json", Authorization: `Bearer ${token}` },
      body: JSON.stringify({
        name: "Bench DAG",
        status: "ACTIVE",
        requiresApproval: false,
        nodes: [
          { id: "t", type: "MANUAL_TRIGGER", label: "Start", config: { samplePayload: "ok" } },
          { id: "if1", type: "IF_CONDITION", label: "Check", config: { left: "ok", operator: "equals", right: "ok" } },
          { id: "a", type: "TRANSFORM_JSON", label: "TruePath", config: { template: "DONE:{{last}}" } },
          { id: "b", type: "TRANSFORM_JSON", label: "FalsePath", config: { template: "SKIP" } },
        ],
        edges: [
          { id: "e1", fromNodeId: "t", toNodeId: "if1" },
          { id: "e2", fromNodeId: "if1", toNodeId: "a", conditionLabel: "true" },
          { id: "e3", fromNodeId: "if1", toNodeId: "b", conditionLabel: "false" },
        ],
      }),
    });
    const wfId = (await wfRes.json()).workflow.id;

    // Warmup
    await fetch(`${baseUrl}/api/health`);
    await fetch(`${baseUrl}/api/workflows/${wfId}/run`, {
      method: "POST",
      headers: { "Content-Type": "application/json", Authorization: `Bearer ${token}` },
      body: JSON.stringify({}),
    });

    const levels = [1, 5, 10, 25, 50];
    console.log("=== AIFlow V2 Desktop Backend Controlled Concurrency Benchmark ===");
    console.log(`Node.js ${process.version} | SQLite WAL | Real local HTTP + DB`);

    const healthResults = [];
    const runResults = [];
    const dbResults = [];

    for (const c of levels) {
      healthResults.push(
        await runBatch(c, async () => {
          const r = await fetch(`${baseUrl}/api/health`);
          if (!r.ok) throw new Error(`HTTP ${r.status}`);
          await r.text();
        })
      );
      runResults.push(
        await runBatch(c, async () => {
          const r = await fetch(`${baseUrl}/api/workflows/${wfId}/run`, {
            method: "POST",
            headers: { "Content-Type": "application/json", Authorization: `Bearer ${token}` },
            body: JSON.stringify({}),
          });
          if (!r.ok) throw new Error(`HTTP ${r.status}`);
          const j = await r.json();
          if (j.status !== "SUCCESS") throw new Error(j.status);
        })
      );
      dbResults.push(
        await runBatch(c, async () => {
          const row = app.db.prepare("SELECT COUNT(*) AS c FROM executions").get();
          if (typeof row.c !== "number") throw new Error("DB error");
        })
      );
    }

    console.log("\n[1] GET /api/health (API Latency)");
    console.table(healthResults);
    console.log("\n[2] POST /api/workflows/:id/run (DAG Execution + SQLite Persistence)");
    console.table(runResults);
    console.log("\n[3] Direct SQLite Query (COUNT executions)");
    console.table(dbResults);
  } finally {
    await app.close();
    fs.rmSync(tmpDir, { recursive: true, force: true });
  }
}

main().catch((err) => {
  console.error(err);
  process.exit(1);
});
