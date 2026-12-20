"use strict";

const { runWorkflowExecution } = require("./engine");
const { logAudit } = require("./db");

/** Computes slot key (YYYY-MM-DDTHH:mm) in the requested IANA timezone. */
function formatSlotKey(date, timezone = "Asia/Kolkata") {
  const parts = new Intl.DateTimeFormat("en-CA", {
    timeZone: timezone,
    year: "numeric", month: "2-digit", day: "2-digit",
    hour: "2-digit", minute: "2-digit", hour12: false,
  }).formatToParts(date);
  const get = (t) => parts.find((p) => p.type === t)?.value || "00";
  const hh = get("hour") === "24" ? "00" : get("hour");
  return `${get("year")}-${get("month")}-${get("day")}T${hh}:${get("minute")}`;
}

function parseCronField(field, value, min, max) {
  if (!field || field === "*") return true;
  if (field.startsWith("*/")) {
    const step = Number(field.slice(2));
    return Number.isInteger(step) && step > 0 && value % step === 0;
  }
  return field.split(",").some((part) => {
    const n = Number(part.trim());
    return Number.isInteger(n) && n >= min && n <= max && n === value;
  });
}

function matchesCron(expr, date, timezone = "Asia/Kolkata") {
  const fields = String(expr || "").trim().split(/\s+/);
  if (fields.length !== 5) return false;
  const parts = new Intl.DateTimeFormat("en-US", {
    timeZone: timezone,
    minute: "numeric", hour: "numeric", day: "numeric", month: "numeric", weekday: "short", hour12: false,
  }).formatToParts(date);
  const getNum = (t) => Number(parts.find((p) => p.type === t)?.value ?? -1);
  const weekdayMap = { Sun: 0, Mon: 1, Tue: 2, Wed: 3, Thu: 4, Fri: 5, Sat: 6 };
  const dow = weekdayMap[parts.find((p) => p.type === "weekday")?.value] ?? -1;
  const hour = getNum("hour") === 24 ? 0 : getNum("hour");
  return (
    parseCronField(fields[0], getNum("minute"), 0, 59) &&
    parseCronField(fields[1], hour, 0, 23) &&
    parseCronField(fields[2], getNum("day"), 1, 31) &&
    parseCronField(fields[3], getNum("month"), 1, 12) &&
    parseCronField(fields[4], dow, 0, 6)
  );
}

/**
 * Evaluates all ACTIVE SCHEDULE workflows at `nowDate`.
 * Prevents duplicate runs per slot via SQLite PRIMARY KEY (workflow_id, slot_key),
 * and enforces missedRunPolicy ('SKIP', 'RUN_ON_RESUME', 'ALERT').
 */
async function tickScheduler(db, nowDate = new Date(), options = {}) {
  const workflows = (await db.prepare(
    "SELECT * FROM workflows WHERE status = 'ACTIVE' AND trigger_type = 'SCHEDULE' AND schedule_expr IS NOT NULL AND schedule_expr != ''"
  ).all());

  const results = [];
  for (const wf of workflows) {
    const tz = wf.schedule_timezone || "Asia/Kolkata";
    const slotKey = formatSlotKey(nowDate, tz);
    const alreadyRan = (await db.prepare("SELECT outcome FROM scheduler_runs WHERE workflow_id = ? AND slot_key = ?").get(wf.id, slotKey));
    if (alreadyRan) {
      results.push({ workflowId: wf.id, slotKey, outcome: "DUPLICATE_SKIPPED" });
      continue;
    }

    const dueNow = matchesCron(wf.schedule_expr, nowDate, tz);
    let missedDetected = false;
    if (!dueNow && options.checkMissed && wf.last_scheduled_slot && wf.last_scheduled_slot < slotKey) {
      // Check previous minute only (lightweight deterministic missed-run check)
      const prevDate = new Date(nowDate.getTime() - 60_000);
      const prevSlot = formatSlotKey(prevDate, tz);
      if (prevSlot > wf.last_scheduled_slot && matchesCron(wf.schedule_expr, prevDate, tz)) {
        const ranPrev = (await db.prepare("SELECT outcome FROM scheduler_runs WHERE workflow_id = ? AND slot_key = ?").get(wf.id, prevSlot));
        if (!ranPrev) missedDetected = true;
      }
    }

    if (!dueNow && !missedDetected) continue;

    if (missedDetected && wf.missed_run_policy === "SKIP") {
      (await db.prepare("INSERT OR IGNORE INTO scheduler_runs (workflow_id, slot_key, outcome, recorded_at) VALUES (?, ?, 'MISSED_SKIPPED', ?)")
        .run(wf.id, slotKey, Date.now()));
      results.push({ workflowId: wf.id, slotKey, outcome: "MISSED_SKIPPED" });
      continue;
    }
    if (missedDetected && wf.missed_run_policy === "ALERT") {
      (await db.prepare("INSERT OR IGNORE INTO scheduler_runs (workflow_id, slot_key, outcome, recorded_at) VALUES (?, ?, 'MISSED_ALERTED', ?)")
        .run(wf.id, slotKey, Date.now()));
      (await logAudit(db, { userId: wf.user_id, actorEmail: "scheduler", action: "SCHEDULE_MISSED_ALERT", target: wf.id, summary: `Missed schedule slot ${slotKey} (${tz})`, severity: "WARN" }));
      results.push({ workflowId: wf.id, slotKey, outcome: "MISSED_ALERTED" });
      continue;
    }

    const claim = (await db.prepare("INSERT OR IGNORE INTO scheduler_runs (workflow_id, slot_key, outcome, recorded_at) VALUES (?, ?, 'RUNNING', ?)")
      .run(wf.id, slotKey, Date.now()));
    if (claim.changes === 0) {
      results.push({ workflowId: wf.id, slotKey, outcome: "DUPLICATE_SKIPPED" });
      continue;
    }

    const runRes = await runWorkflowExecution(db, wf, {
      mode: missedDetected ? "MISSED_RECOVERY" : "SCHEDULED",
      triggerSummary: `Cron '${wf.schedule_expr}' (${tz}) slot ${slotKey}`,
      idempotencyKey: `sched_${wf.id}_${slotKey}`,
      allowLocalMock: options.allowLocalMock,
      activeControllers: options.activeControllers,
    });
    (await db.prepare("UPDATE scheduler_runs SET execution_id = ?, outcome = ? WHERE workflow_id = ? AND slot_key = ?")
      .run(runRes.executionId, runRes.status, wf.id, slotKey));
    (await db.prepare("UPDATE workflows SET last_scheduled_slot = ? WHERE id = ?").run(slotKey, wf.id));
    results.push({ workflowId: wf.id, slotKey, outcome: runRes.status, executionId: runRes.executionId });
  }
  return results;
}

// Hobby-hosted daily runner: opt-in only, bounded and idempotent. No
// existing desktop schedules are activated by the deployment.
function dailyEligible(wf) {
  try {
    const nodes=JSON.parse(wf.nodes_json||"[]");
    const safe=new Set(["SCHEDULE_TRIGGER","MANUAL_TRIGGER","TRANSFORM_JSON","JSON_PARSE","IF_CONDITION","SWITCH","LOOP","WEB_PAGE_EXTRACT","AUTH_API_REQUEST","GMAIL_SEARCH","GROQ_PROMPT","AI_PROMPT"]);
    return nodes.length>0 && nodes.length<=10 && nodes.some(n=>n.type==="SCHEDULE_TRIGGER"&&n.config?.cloudDaily===true)
      && nodes.every(n=>safe.has(n.type)&&(n.type!=="AUTH_API_REQUEST"||["GET","HEAD"].includes(String(n.config?.method||"GET").toUpperCase())));
  } catch {return false;}
}
async function tickCloudDaily(db,nowDate=new Date(),options={}) {
  const slotKey="daily:"+nowDate.toISOString().slice(0,10);
  const workflows=await db.prepare("SELECT w.* FROM workflows w JOIN users u ON u.id=w.user_id WHERE w.status='ACTIVE' AND w.trigger_type='SCHEDULE' AND u.status='ACTIVE' ORDER BY w.last_scheduled_slot ASC,w.id ASC").all();
  const results=[];
  // A short, predictable batch avoids exhausting a free serverless invocation.
  for(const wf of workflows.filter(w=>!options.workflowId||w.id===options.workflowId)) {
    if(!dailyEligible(wf))continue;
    if(results.filter(r=>r.outcome!=="DUPLICATE_SKIPPED").length>=3)break;
    const claim=await db.prepare("INSERT OR IGNORE INTO scheduler_runs(workflow_id,slot_key,outcome,recorded_at) VALUES(?,?,'RUNNING',?)").run(wf.id,slotKey,Date.now());
    if(!claim.changes){results.push({workflowId:wf.id,outcome:"DUPLICATE_SKIPPED",slotKey});continue;}
    let run;
    try{run=await runWorkflowExecution(db,wf,{mode:"SCHEDULED",triggerSummary:"Daily cloud schedule "+slotKey,idempotencyKey:"cloud_"+wf.id+"_"+slotKey,allowLocalMock:false,activeControllers:options.activeControllers});}
    catch{run={status:"FAILED",executionId:null};}
    await db.prepare("UPDATE scheduler_runs SET execution_id=?,outcome=? WHERE workflow_id=? AND slot_key=?").run(run.executionId,run.status,wf.id,slotKey);
    await db.prepare("UPDATE workflows SET last_scheduled_slot=? WHERE id=?").run(slotKey,wf.id);
    results.push({workflowId:wf.id,outcome:run.status,slotKey,executionId:run.executionId});
  }
  return results;
}
module.exports = { formatSlotKey, matchesCron, tickScheduler, tickCloudDaily, dailyEligible };
