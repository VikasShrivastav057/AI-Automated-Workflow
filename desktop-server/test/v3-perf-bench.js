"use strict";

/**
 * AIFlow V3 Controlled Concurrency Benchmark (Capped at 100 concurrent users) + Sustained Soak Test.
 * Reports REAL measured latencies, P95/P99, throughput, HTTP errors, CPU, RSS/heap, DB lock errors,
 * failed workflow rate, and stuck RUNNING jobs. Local results do NOT guarantee cloud capacity.
 */

const fs = require("node:fs");
const os = require("node:os");
const path = require("node:path");
const { performance } = require("node:perf_hooks");
const { createAiflowServer } = require("../server");

function pct(sorted, p) {
  if (!sorted.length) return 0;
  const i = Math.min(sorted.length - 1, Math.ceil((p / 100) * sorted.length) - 1);
  return Number(sorted[i].toFixed(2));
}

async function runBatch(concurrency, totalRequests, fn) {
  const start = performance.now();
  const cpuStart = process.cpuUsage();
  const latencies = [];
  let httpErrors = 0;
  let dbLockErrors = 0;
  let failedWorkflows = 0;
  let nextIdx = 0;

  await Promise.all(
    Array.from({ length: concurrency }, async () => {
      while (true) {
        const idx = nextIdx++;
        if (idx >= totalRequests) break;
        const t0 = performance.now();
        try {
          const out = await fn(idx);
          if (out?.failedWorkflow) failedWorkflows++;
        } catch (e) {
          const msg = String(e?.message || "");
          if (/SQLITE_BUSY|locked/i.test(msg)) dbLockErrors++;
          else httpErrors++;
        } finally {
          latencies.push(performance.now() - t0);
        }
      }
    })
  );

  const elapsedMs = performance.now() - start;
  const cpu = process.cpuUsage(cpuStart);
  latencies.sort((a, b) => a - b);
  const avg = latencies.reduce((a, b) => a + b, 0) / latencies.length;
  const mem = process.memoryUsage();
  return {
    users: concurrency,
    requests: totalRequests,
    durationMs: Number(elapsedMs.toFixed(1)),
    avgMs: Number(avg.toFixed(2)),
    p95Ms: pct(latencies, 95),
    p99Ms: pct(latencies, 99),
    rps: Number(((totalRequests / Math.max(elapsedMs, 0.1)) * 1000).toFixed(1)),
    httpErrPct: Number(((httpErrors / totalRequests) * 100).toFixed(2)),
    wfFailPct: Number(((failedWorkflows / totalRequests) * 100).toFixed(2)),
    dbLocks: dbLockErrors,
    cpuMs: Number(((cpu.user + cpu.system) / 1000).toFixed(1)),
    rssMb: Number((mem.rss / 1048576).toFixed(1)),
    heapMb: Number((mem.heapUsed / 1048576).toFixed(1)),
  };
}

async function main() {
  const tmpDir = fs.mkdtempSync(path.join(os.tmpdir(), "aiflow-v3-bench-"));
  const app = createAiflowServer({
    dataDir: tmpDir,
    adminEmail: "vikas.shrivastav524@gmail.com",
    adminPassword: "BenchV3Password!2026",
    rateLimitMax: 0, // disable rate limiter solely inside isolated local benchmark
    authRateLimitMax: 0,
  });
  const addr = await app.start(0, "127.0.0.1");
  const baseUrl = `http://127.0.0.1:${addr.port}`;

  try {
    console.log("=== AIFlow V3 Local Benchmark (Capped at 100 Concurrent Users) ===");
    console.log(`Hardware : ${os.cpus().length} vCPU (${os.cpus()[0]?.model || "unknown"}) | ${Math.round(os.totalmem() / 1048576)} MB RAM | ${os.platform()} ${os.release()} | Node ${process.version}`);
    console.log("Notice   : Local loopback + SQLite WAL benchmark; does NOT guarantee cloud deployment capacity.");

    const loginRes = await fetch(`${baseUrl}/api/auth/login`, {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ email: "vikas.shrivastav524@gmail.com", password: "BenchV3Password!2026" }),
    });
    const { token } = await loginRes.json();

    const wfRes = await fetch(`${baseUrl}/api/workflows`, {
      method: "POST",
      headers: { "Content-Type": "application/json", Authorization: `Bearer ${token}` },
      body: JSON.stringify({
        name: "V3 Bench DAG",
        status: "ACTIVE",
        requiresApproval: false,
        nodes: [
          { id: "t", type: "MANUAL_TRIGGER", label: "Start", config: { samplePayload: '{"k":"ok"}' } },
          { id: "jp", type: "JSON_PARSE", label: "Parse", config: { extractPath: "$.k" } },
          { id: "if1", type: "IF_CONDITION", label: "Check", config: { left: "{{jp.k}}", operator: "equals", right: "ok" } },
          { id: "a", type: "TRANSFORM_JSON", label: "True", config: { template: "DONE" } },
          { id: "b", type: "TRANSFORM_JSON", label: "False", config: { template: "SKIP" } },
        ],
        edges: [
          { id: "e1", fromNodeId: "t", toNodeId: "jp" },
          { id: "e2", fromNodeId: "jp", toNodeId: "if1" },
          { id: "e3", fromNodeId: "if1", toNodeId: "a", conditionLabel: "true" },
          { id: "e4", fromNodeId: "if1", toNodeId: "b", conditionLabel: "false" },
        ],
      }),
    });
    const wfId = (await wfRes.json()).workflow.id;

    // Warm-up: 10 health + 5 workflow runs
    for (let i = 0; i < 10; i++) await fetch(`${baseUrl}/api/health`);
    for (let i = 0; i < 5; i++) {
      await fetch(`${baseUrl}/api/workflows/${wfId}/run`, {
        method: "POST",
        headers: { "Content-Type": "application/json", Authorization: `Bearer ${token}` },
        body: "{}",
      });
    }
    console.log("Warm-up  : 10 health requests + 5 DAG workflow runs completed.\n");

    const levels = [1, 5, 10, 25, 50, 100];
    const runRows = [];
    for (const c of levels) {
      const total = Math.max(c, c <= 10 ? 20 : c);
      runRows.push(
        await runBatch(c, total, async () => {
          const r = await fetch(`${baseUrl}/api/workflows/${wfId}/run`, {
            method: "POST",
            headers: { "Content-Type": "application/json", Authorization: `Bearer ${token}` },
            body: "{}",
          });
          if (!r.ok) throw new Error(`HTTP ${r.status}`);
          const j = await r.json();
          if (j.status !== "SUCCESS") return { failedWorkflow: true };
          return { failedWorkflow: false };
        })
      );
    }
    console.log("[1] POST /api/workflows/:id/run (DAG Execution + SQLite Persistence)");
    console.table(runRows);

    // Sustained 5-second soak test (10 concurrent workers)
    const heapBefore = process.memoryUsage().heapUsed / 1048576;
    const soakEnd = Date.now() + 5000;
    let soakRuns = 0;
    let soakErrors = 0;
    await Promise.all(
      Array.from({ length: 10 }, async () => {
        while (Date.now() < soakEnd) {
          try {
            const r = await fetch(`${baseUrl}/api/workflows/${wfId}/run`, {
              method: "POST",
              headers: { "Content-Type": "application/json", Authorization: `Bearer ${token}` },
              body: "{}",
            });
            const j = await r.json();
            if (!r.ok || j.status !== "SUCCESS") soakErrors++;
            soakRuns++;
          } catch {
            soakErrors++;
          }
        }
      })
    );
    const heapAfter = process.memoryUsage().heapUsed / 1048576;
    const stuckRunning = app.db.prepare("SELECT COUNT(*) AS c FROM executions WHERE status = 'RUNNING'").get().c;
    console.log("\n[2] Sustained Soak Test (5s, 10 concurrent workers)");
    console.log(JSON.stringify({
      durationSec: 5,
      totalRuns: soakRuns,
      errors: soakErrors,
      heapBeforeMb: Number(heapBefore.toFixed(1)),
      heapAfterMb: Number(heapAfter.toFixed(1)),
      heapDeltaMb: Number((heapAfter - heapBefore).toFixed(1)),
      stuckRunningJobs: stuckRunning,
    }, null, 2));
  } finally {
    await app.close();
    fs.rmSync(tmpDir, { recursive: true, force: true });
  }
}

main().catch((e) => {
  console.error(e);
  process.exit(1);
});
