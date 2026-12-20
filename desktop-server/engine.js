"use strict";

const { validateOutboundUrl, redactSecrets, generateToken } = require("./security");
const { logAudit } = require("./db");
const { callGroq } = require("./adapters/groq");
const { invokeConnector } = require("./adapters/integrations");

// Older web and Android clients may omit optional display labels.
function nodeLabel(node) {
  return typeof node.label === "string" && node.label.trim()
    ? node.label.trim().slice(0, 160)
    : String(node.type || node.id || "Workflow node").replace(/_/g, " ").slice(0, 160);
}

function topologicalSort(nodes, edges) {
  const nodeMap = new Map(nodes.map((n) => [n.id, n]));
  const inDegree = new Map(nodes.map((n) => [n.id, 0]));
  const adj = new Map(nodes.map((n) => [n.id, []]));
  for (const e of edges) {
    if (nodeMap.has(e.fromNodeId) && nodeMap.has(e.toNodeId)) {
      adj.get(e.fromNodeId).push(e.toNodeId);
      inDegree.set(e.toNodeId, (inDegree.get(e.toNodeId) || 0) + 1);
    }
  }
  const queue = [];
  for (const n of nodes) {
    if ((inDegree.get(n.id) || 0) === 0) queue.push(n.id);
  }
  const out = [];
  while (queue.length > 0) {
    const id = queue.shift();
    out.push(nodeMap.get(id));
    for (const next of adj.get(id) || []) {
      const deg = (inDegree.get(next) || 1) - 1;
      inDegree.set(next, deg);
      if (deg === 0) queue.push(next);
    }
  }
  return out.length === nodes.length ? out : null;
}

function interpolate(template, ctx, last) {
  if (template === null || template === undefined) return "";
  return String(template).replace(/\{\{\s*([A-Za-z0-9_\-]+)(?:\.([A-Za-z0-9_\-]+))?\s*}}/g, (m, nodeId, field) => {
    const key = field || "output";
    if (nodeId === "last") return String(last ?? "");
    const rec = ctx[nodeId];
    if (!rec) return m;
    return String(rec[key] ?? rec.output ?? m);
  });
}

function evalAtom(leftRaw, opRaw, rightRaw, ctx, last) {
  const left = interpolate(leftRaw, ctx, last);
  const right = interpolate(rightRaw, ctx, last);
  const op = String(opRaw || "contains").toLowerCase();
  let ok = false;
  switch (op) {
    case "equals":
    case "==": ok = left.toLowerCase() === right.toLowerCase(); break;
    case "not_equals":
    case "!=": ok = left.toLowerCase() !== right.toLowerCase(); break;
    case "not_contains": ok = !left.toLowerCase().includes(right.toLowerCase()); break;
    case "not_empty": ok = left.trim().length > 0; break;
    case "is_empty": ok = left.trim().length === 0; break;
    case "gt":
    case ">": ok = Number(left) > Number(right); break;
    case "gte":
    case ">=": ok = Number(left) >= Number(right); break;
    case "lt":
    case "<": ok = Number(left) < Number(right); break;
    case "lte":
    case "<=": ok = Number(left) <= Number(right); break;
    case "regex":
      try { ok = new RegExp(right.slice(0, 200), "i").test(left); } catch { ok = false; }
      break;
    default:
      ok = left.toLowerCase().includes(right.toLowerCase());
  }
  return { ok, expr: `(${left} ${op} ${right})` };
}

function evaluateCondition(config = {}, ctx, last) {
  const first = evalAtom(config.left ?? last, config.operator, config.right ?? "", ctx, last);
  const comb = String(config.combinator || "").trim().toUpperCase();
  const hasSecond = (comb === "AND" || comb === "OR") && (config.left2 !== undefined || config.right2 !== undefined || config.operator2 !== undefined);
  if (!hasSecond) return first;
  const second = evalAtom(config.left2 ?? last, config.operator2, config.right2 ?? "", ctx, last);
  return {
    ok: comb === "AND" ? (first.ok && second.ok) : (first.ok || second.ok),
    expr: `${first.expr} ${comb} ${second.expr}`,
  };
}

function resolveOutgoingEdges(node, outgoing, outcome) {
  if (!outgoing.length) return new Set();
  if (!outcome.isSuccess) {
    return new Set(outgoing.filter((e) => String(e.conditionLabel || "").toLowerCase() === "error").map((e) => e.id));
  }
  if (node.type === "IF_CONDITION") {
    const isTrue = outcome.routeDecision === "TRUE";
    return new Set(
      outgoing
        .filter((e) => {
          const lbl = String(e.conditionLabel || "").trim().toLowerCase();
          return isTrue ? (lbl === "true" || lbl === "") : lbl === "false";
        })
        .map((e) => e.id)
    );
  }
  if (node.type === "SWITCH") {
    const target = String(outcome.routeDecision || outcome.outputPreview || "").trim().toLowerCase();
    const exact = outgoing.filter((e) => {
      const lbl = String(e.conditionLabel || "").trim().toLowerCase();
      return lbl !== "" && lbl !== "default" && lbl === target;
    });
    if (exact.length > 0) return new Set(exact.map((e) => e.id));
    return new Set(outgoing.filter((e) => String(e.conditionLabel || "").trim().toLowerCase() === "default").map((e) => e.id));
  }
  return new Set(outgoing.filter((e) => String(e.conditionLabel || "").toLowerCase() !== "error").map((e) => e.id));
}

const INTEGRATION_STATUS_NOTES = {
  GMAIL_SEND: { mode: "PREVIEW_ONLY", note: "Requires Google OAuth gmail.send scope for live delivery." },
  SHEETS_APPEND: { mode: "PREVIEW_ONLY", note: "Requires Google OAuth spreadsheets scope for live write." },
  DRIVE_UPLOAD: { mode: "PREVIEW_ONLY", note: "Requires Google OAuth drive.file scope for live upload." },
  TELEGRAM_NOTIFY: { mode: "PREVIEW_ONLY", note: "Requires @BotFather bot token & chatId for live dispatch." },
  SLACK_POST: { mode: "PREVIEW_ONLY", note: "Requires Slack chat:write bot token for live post." },
  DISCORD_POST: { mode: "PREVIEW_ONLY", note: "Requires Discord webhook URL or bot token for live post." },
  POSTGRES_QUERY: { mode: "CONFIG_REQUIRED", note: "Requires external PostgreSQL DSN configured on host." },
  MYSQL_QUERY: { mode: "CONFIG_REQUIRED", note: "Requires external MySQL DSN configured on host." },
  SUPABASE_ACTION: { mode: "CONFIG_REQUIRED", note: "Requires external Supabase URL & service key on host." },
  FIREBASE_ACTION: { mode: "CONFIG_REQUIRED", note: "Requires Firebase Admin SDK credentials on host." },
};

async function executeNode(node, ctx, lastOutput, opts) {
  const cfg = node.config || {};
  const { db, userId, allowLocalMock, mockEndpoints = {}, groqOpts = {}, depth, triggerPayload, isCancelled, activeControllers, executionId, workflowId } = opts;

  switch (node.type) {
    case "MANUAL_TRIGGER":
    case "WEBHOOK_TRIGGER":
    case "SCHEDULE_TRIGGER":
    case "API_TRIGGER":
    case "GMAIL_TRIGGER": {
      const payload = triggerPayload !== undefined
        ? (typeof triggerPayload === "string" ? triggerPayload : JSON.stringify(triggerPayload))
        : (cfg.samplePayload || JSON.stringify({ trigger: node.type, status: "received" }));
      return { isSuccess: true, inputPreview: node.type, outputPreview: payload, fields: { body: payload, output: payload } };
    }

    case "GMAIL_SEARCH": {
      // Workflows receive counts only; personal email text is not persisted or forwarded.
      try{
        const messages=await require("./adapters/mail-bridge").search(db,userId,interpolate(cfg.query||"",ctx,lastOutput),Math.min(10,Math.max(1,Number(cfg.limit)||10)));
        const output=JSON.stringify({matchCount:messages.length,limit:Math.min(10,Math.max(1,Number(cfg.limit)||10))});
        return {isSuccess:true,inputPreview:"Gmail inbox filter",outputPreview:output,fields:{output,body:output,count:String(messages.length)},executionMode:"LIVE"};
      }catch{return {isSuccess:false,inputPreview:"Gmail inbox filter",outputPreview:"",error:"Gmail search could not be completed.",executionMode:"LIVE"};}
    }

    case "TRANSFORM_JSON": {
      const out = interpolate(cfg.template || lastOutput, ctx, lastOutput);
      return { isSuccess: true, inputPreview: String(lastOutput).slice(0, 300), outputPreview: out, fields: { output: out, body: out } };
    }

    case "IF_CONDITION": {
      const { ok, expr } = evaluateCondition(cfg, ctx, lastOutput);
      const val = ok ? "TRUE" : "FALSE";
      return { isSuccess: true, inputPreview: expr, outputPreview: val, fields: { output: val, result: val, body: lastOutput }, routeDecision: val };
    }

    case "SWITCH": {
      const val = interpolate(cfg.expression || lastOutput, ctx, lastOutput).trim();
      return { isSuccess: true, inputPreview: `SWITCH(${val})`, outputPreview: val, fields: { output: val, case: val, body: lastOutput }, routeDecision: val };
    }

    case "WAIT_DELAY": {
      const ms = Math.min(Math.max(Number(cfg.ms ?? (Number(cfg.seconds || 0) * 1000)) || 0, 0), 5000);
      await new Promise((r) => setTimeout(r, ms));
      return { isSuccess: true, inputPreview: `Wait ${ms}ms`, outputPreview: lastOutput, fields: { output: lastOutput, body: lastOutput } };
    }

    case "APPROVAL_GATE":
      return { isSuccess: true, inputPreview: "Approval gate passed", outputPreview: lastOutput, fields: { output: lastOutput, body: lastOutput } };

    case "FAIL_TEST":
      return { isSuccess: false, inputPreview: cfg.reason || "Intentional failure", outputPreview: "", error: cfg.reason || "Simulated branch failure" };

    case "BROWSER_TASK": {
      try{
        if(depth>0)throw Error("Browser tasks must be run directly, not as sub-workflows.");
        const job=await require("./browser-jobs").queueJob(db,{userId,workflowId,nodeId:node.id,executionId,config:cfg});
        return {isSuccess:true,browserPending:true,executionMode:"BROWSER_WORKER",inputPreview:"Browser task",outputPreview:"Queued for your paired browser: "+job.id,fields:{output:job.id}};
      }catch(e){return {isSuccess:false,inputPreview:"Browser task",outputPreview:"",error:String(e.message||"Unable to queue browser task.")};}
    }

    case "WEB_PAGE_EXTRACT":
    case "AUTH_API_REQUEST": {
      const r=await require("./adapters/web-api").runWebNode({db,userId,type:node.type,config:cfg,interpolate:v=>interpolate(v,ctx,lastOutput)});
      return {isSuccess:r.ok,inputPreview:node.type,outputPreview:r.text||"",error:r.error||"",executionMode:r.mode,fields:{output:r.text||"",body:r.text||"",status:String(r.status||0)}};
    }

    case "HTTP_REQUEST": {
      const url = interpolate(cfg.url || "", ctx, lastOutput);
      const check = await validateOutboundUrl(url, { allowLocalMock });
      if (!check.ok) {
        return { isSuccess: false, inputPreview: `${cfg.method || "GET"} ${url}`, outputPreview: "", error: `SSRF blocked: ${check.reason}` };
      }
      const method = String(cfg.method || "GET").toUpperCase();
      const controller = new AbortController();
      activeControllers.get(executionId)?.add(controller);
      const timeoutMs = Math.min(Math.max(Number(node.timeoutSec || 15) * 1000, 100), 60_000);
      const timer = setTimeout(() => controller.abort(), timeoutMs);
      try {
        const headers = {};
        if (cfg.headers && typeof cfg.headers === "object") {
          for (const [k, v] of Object.entries(cfg.headers)) {
            if (!/^host$/i.test(k) && /^[A-Za-z0-9!#$%&'*+.^_`|~-]+$/.test(k)) {
              headers[k] = String(v).replace(/[\r\n]/g, "");
            }
          }
        }
        const fetchOpts = { method, headers, redirect: "manual", signal: controller.signal };
        if (["POST", "PUT", "PATCH"].includes(method)) {
          fetchOpts.body = interpolate(cfg.body || "{}", ctx, lastOutput);
          if (!headers["content-type"] && !headers["Content-Type"]) {
            headers["Content-Type"] = "application/json";
          }
        }
        const resp = await fetch(check.url, fetchOpts);
        const text = redactSecrets((await resp.text()).slice(0, 16_000));
        return {
          isSuccess: resp.ok,
          inputPreview: `${method} ${url}`,
          outputPreview: text,
          fields: { output: text, body: text, status: String(resp.status) },
          error: resp.ok ? "" : `HTTP ${resp.status}`,
        };
      } catch (e) {
        return { isSuccess: false, inputPreview: `${method} ${url}`, outputPreview: "", error: e.name === "AbortError" ? `Timed out after ${timeoutMs}ms` : redactSecrets(e.message) };
      } finally {
        clearTimeout(timer);
        activeControllers.get(executionId)?.delete(controller);
      }
    }

    case "SUB_WORKFLOW": {
      if (depth >= 4) {
        return { isSuccess: false, inputPreview: cfg.targetWorkflowId || "", outputPreview: "", error: "Max sub-workflow depth (4) exceeded." };
      }
      const target = (await db.prepare("SELECT * FROM workflows WHERE id = ? AND user_id = ?").get(cfg.targetWorkflowId, userId));
      if (!target) {
        return { isSuccess: false, inputPreview: cfg.targetWorkflowId || "", outputPreview: "", error: "Target sub-workflow not found or unauthorized." };
      }
      const subRes = await runWorkflowExecution(db, target, {
        mode: "CHAINED",
        triggerSummary: `Chained from ${executionId}`,
        triggerPayload: lastOutput,
        allowLocalMock,
        depth: depth + 1,
        isCancelled,
        activeControllers,
      });
      const out = subRes.logs.filter((l) => l.status === "SUCCESS").slice(-1)[0]?.outputPreview || "";
      return {
        isSuccess: subRes.status === "SUCCESS",
        inputPreview: `Chain -> ${target.name}`,
        outputPreview: out,
        fields: { output: out, body: out, executionId: subRes.executionId },
        error: subRes.errorSummary || "",
      };
    }

    case "JSON_PARSE": {
      const raw = cfg.source !== undefined ? interpolate(cfg.source, ctx, lastOutput) : String(lastOutput || "");
      let parsed;
      try {
        parsed = JSON.parse(raw);
      } catch (e) {
        return { isSuccess: false, inputPreview: raw.slice(0, 300), outputPreview: "", error: `JSON parse failed: ${e.message}` };
      }
      const fields = { output: JSON.stringify(parsed), body: JSON.stringify(parsed) };
      if (parsed && typeof parsed === "object" && !Array.isArray(parsed)) {
        for (const [k, v] of Object.entries(parsed)) {
          if (/^[A-Za-z0-9_]+$/.test(k)) {
            fields[k] = typeof v === "object" ? JSON.stringify(v) : String(v ?? "");
          }
        }
      }
      const pathKey = String(cfg.extractPath || "").replace(/^\$\.?/, "").trim();
      const extracted = pathKey ? lookupPath(parsed, pathKey) : parsed;
      const outStr = extracted === undefined ? "" : (typeof extracted === "object" ? JSON.stringify(extracted) : String(extracted));
      fields.extracted = outStr;
      return {
        isSuccess: true,
        inputPreview: raw.slice(0, 300),
        outputPreview: outStr.slice(0, 2000),
        fields,
        executionMode: "LIVE",
      };
    }

    case "LOOP": {
      const maxIter = Math.min(Math.max(Number(cfg.maxIterations || 20), 1), 50);
      let items = [];
      if (Array.isArray(cfg.items)) {
        items = cfg.items;
      } else {
        const raw = cfg.source !== undefined ? interpolate(cfg.source, ctx, lastOutput) : String(lastOutput || "[]");
        try {
          const parsed = JSON.parse(raw);
          items = Array.isArray(parsed) ? parsed : [parsed];
        } catch {
          items = String(raw).split(/\r?\n/).map((s) => s.trim()).filter(Boolean);
        }
      }
      if (items.length > maxIter) {
        return { isSuccess: false, inputPreview: `${items.length} items`, outputPreview: "", error: `Loop exceeded maxIterations (${maxIter}).` };
      }
      const template = String(cfg.template || "{{item}}");
      const results = [];
      for (let i = 0; i < items.length; i++) {
        if (isCancelled(executionId)) {
          return { isSuccess: false, inputPreview: `iter ${i}`, outputPreview: "", error: "Loop cancelled." };
        }
        const itemStr = typeof items[i] === "object" ? JSON.stringify(items[i]) : String(items[i]);
        results.push(template.replace(/\{\{\s*item\s*}}/g, itemStr).replace(/\{\{\s*index\s*}}/g, String(i)));
      }
      const joined = JSON.stringify(results);
      return {
        isSuccess: true,
        inputPreview: `LOOP(${items.length} items, max ${maxIter})`,
        outputPreview: joined.slice(0, 2000),
        fields: { output: joined, body: joined, count: String(results.length) },
        executionMode: "LIVE",
      };
    }

    case "GROQ_PROMPT":
    case "AI_PROMPT": {
      const prompt = interpolate(cfg.prompt || lastOutput, ctx, lastOutput);
      const res = await callGroq({
        prompt,
        systemPrompt: cfg.systemPrompt || "You are a concise, factual automation assistant.",
        model: cfg.model || process.env.GROQ_MODEL || "openai/gpt-oss-20b",
        jsonMode: Boolean(cfg.jsonMode),
        temperature: cfg.temperature ?? 0.2,
        maxTokens: cfg.maxTokens ?? 512,
        timeoutMs: cfg.timeoutMs ?? Number(node.timeoutSec || 15) * 1000,
        maxRetries: node.retryCount ?? 1,
        ...groqOpts,
      });
      const outFields = {
        output: res.text,
        body: res.text,
        mode: res.executionMode,
        model: res.model,
        promptTokens: String(res.usage.promptTokens),
        completionTokens: String(res.usage.completionTokens),
        totalTokens: String(res.usage.totalTokens),
      };
      if (res.parsedJson && typeof res.parsedJson === "object") {
        for (const [k, v] of Object.entries(res.parsedJson)) {
          if (/^[A-Za-z0-9_]+$/.test(k)) {
            outFields[k] = typeof v === "object" ? JSON.stringify(v) : String(v ?? "");
          }
        }
      }
      return {
        isSuccess: res.ok,
        inputPreview: `[${res.executionMode}] GROQ(${res.model}): ${redactSecrets(prompt).slice(0, 250)}`,
        outputPreview: res.ok ? res.text.slice(0, 2000) : "",
        fields: outFields,
        executionMode: res.executionMode,
        usage: res.usage,
        error: res.ok ? "" : res.error,
      };
    }

    default: {
      const payload = interpolate(cfg.text || cfg.body || cfg.row || cfg.payload || lastOutput, ctx, lastOutput);
      // Gmail access is owner-scoped; never use another user's OAuth token.
      const gmailConnected = node.type === "GMAIL_SEND" && !mockEndpoints[node.type] && !cfg.mockUrl &&
        (await require("./adapters/gmail").status(db,userId)).connected;
      const res = gmailConnected
        ? await require("./adapters/gmail").send(db,userId,{
          to:interpolate(cfg.to||"",ctx,lastOutput),subject:interpolate(cfg.subject||"",ctx,lastOutput),body:payload,
        })
        : await invokeConnector({
        type: node.type,
        config: cfg,
        payload,
        mockEndpoints,
        allowLocalMock,
        timeoutMs: Number(node.timeoutSec || 10) * 1000,
        retries: node.retryCount || 0,
      });
      return {
        isSuccess: res.ok,
        inputPreview: redactSecrets(String(payload)).slice(0, 300),
        outputPreview: redactSecrets(res.output || "").slice(0, 2000),
        fields: { output: res.output || String(payload), body: String(payload), mode: res.executionMode, status: String(res.statusCode || 0) },
        executionMode: res.executionMode,
        error: res.error || "",
      };
    }
  }
}

function lookupPath(obj, dotPath) {
  let cur = obj;
  for (const part of dotPath.split(".")) {
    if (cur === null || cur === undefined) return undefined;
    cur = cur[part];
  }
  return cur;
}

async function runWorkflowExecution(db, workflow, options = {}) {
  const {
    mode = "LIVE",
    triggerSummary = `${workflow.trigger_type} trigger`,
    triggerPayload = undefined,
    idempotencyKey = `idem_${workflow.id}_${Date.now()}_${generateToken(4)}`,
    existingExecutionId = null,
    bypassApprovalOnce = false,
    allowLocalMock = process.env.AIFLOW_ALLOW_LOCAL_HTTP_MOCKS === "true",
    mockEndpoints = {},
    groqOpts = {},
    depth = 0,
    isCancelled = () => false,
    activeControllers = new Map(),
  } = options;

  const nodes = JSON.parse(workflow.nodes_json || "[]");
  const edges = JSON.parse(workflow.edges_json || "[]");
  const ordered = topologicalSort(nodes, edges);
  const browsers=nodes.filter(n=>n.type==="BROWSER_TASK");
  const browserInvalid=browsers.length&&(browsers.length!==1||workflow.trigger_type!=="MANUAL"||depth>0||edges.some(e=>e.fromNodeId===browsers[0].id)||nodes.some(n=>["APPROVAL_GATE","SUB_WORKFLOW","GMAIL_SEND","TELEGRAM_NOTIFY","SLACK_POST","DISCORD_POST"].includes(n.type)));

  const executionId = existingExecutionId || `exec_${Date.now()}_${generateToken(6)}`;
  const now = Date.now();
  if (!existingExecutionId) {
    (await db.prepare(
      "INSERT INTO executions (id, user_id, workflow_id, workflow_name, mode, status, trigger_summary, idempotency_key, total_duration_ms, started_at, created_at, updated_at) VALUES (?, ?, ?, ?, ?, 'RUNNING', ?, ?, 0, ?, ?, ?)"
    ).run(executionId, workflow.user_id, workflow.id, workflow.name, mode, redactSecrets(triggerSummary).slice(0, 300), idempotencyKey, now, now, now));
  } else {
    (await db.prepare("UPDATE executions SET status = 'RUNNING', updated_at = ? WHERE id = ?").run(now, executionId));
  }

  activeControllers.set(executionId, new Set());
  const startMs = Date.now();

  if (!ordered || browserInvalid) {
    const err = browserInvalid ? "Browser tasks require one terminal browser node and a manual workflow without other approval/send/sub-workflow nodes." : "Cannot execute workflow: graph contains a cycle.";
    (await db.prepare("UPDATE executions SET status = 'FAILED', error_summary = ?, finished_at = ?, updated_at = ? WHERE id = ?")
      .run(err, Date.now(), Date.now(), executionId));
    activeControllers.delete(executionId);
    return { executionId, status: "FAILED", logs: [], totalDurationMs: 0, errorSummary: err };
  }

  const nodeMap = new Map(ordered.map((n) => [n.id, n]));
  const validEdges = edges.filter((e) => nodeMap.has(e.fromNodeId) && nodeMap.has(e.toNodeId));
  const incomingBy = new Map(ordered.map((n) => [n.id, validEdges.filter((e) => e.toNodeId === n.id)]));
  const outgoingBy = new Map(ordered.map((n) => [n.id, validEdges.filter((e) => e.fromNodeId === n.id)]));

  const completed = new Set();
  const resolvedEdges = new Set();
  const edgeState = new Map();
  const ctx = {};
  const logs = [];
  const branchErrors = [];
  let lastOutput = "";
  let paused = null;
  let bypassedUsed = false;
  let browserPending = false;

  const insertLog = db.prepare(
    "INSERT INTO execution_logs (execution_id, node_id, label, type_name, status, duration_ms, input_preview, output_preview, error, created_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)"
  );

  while (completed.size < ordered.length) {
    if (isCancelled(executionId)) {
      const dur = Date.now() - startMs;
      (await db.prepare("UPDATE executions SET status = 'CANCELLED', total_duration_ms = ?, error_summary = ?, finished_at = ?, updated_at = ? WHERE id = ?")
        .run(dur, "Cancelled by user.", Date.now(), Date.now(), executionId));
      activeControllers.delete(executionId);
      return { executionId, status: "CANCELLED", logs, totalDurationMs: dur, errorSummary: "Cancelled by user." };
    }

    const ready = ordered.filter((n) => !completed.has(n.id) && incomingBy.get(n.id).every((e) => resolvedEdges.has(e.id)));
    if (ready.length === 0) break;

    for (const node of ready) {
      const inc = incomingBy.get(node.id);
      const activeInc = inc.length === 0 || inc.some((e) => edgeState.get(e.id) === true);
      const isGate = node.type === "APPROVAL_GATE" || (workflow.requires_approval && ["GMAIL_SEND", "TELEGRAM_NOTIFY", "SLACK_POST", "DISCORD_POST"].includes(node.type));
      if (activeInc && isGate && (!bypassApprovalOnce || bypassedUsed)) {
        const dur = Date.now() - startMs;
        const pLog = {
          nodeId: node.id, label: nodeLabel(node), typeName: node.type, status: "AWAITING_APPROVAL",
          durationMs: 0, inputPreview: redactSecrets(lastOutput).slice(0, 500), outputPreview: "Paused waiting for human approval.", error: "",
        };
        logs.push(pLog);
        (await insertLog.run(executionId, pLog.nodeId, pLog.label, pLog.typeName, pLog.status, 0, pLog.inputPreview, pLog.outputPreview, "", Date.now()));
        (await db.prepare("UPDATE executions SET status = 'AWAITING_APPROVAL', total_duration_ms = ?, updated_at = ? WHERE id = ?")
          .run(dur, Date.now(), executionId));
        activeControllers.delete(executionId);
        paused = node;
        return { executionId, status: "AWAITING_APPROVAL", logs, totalDurationMs: dur, pausedNode: paused };
      }
      if (activeInc && isGate && bypassApprovalOnce && !bypassedUsed) {
        bypassedUsed = true;
      }
    }

    const ctxSnap = { ...ctx };
    const lastSnap = lastOutput;

    const waveResults = await Promise.all(
      ready.map(async (node) => {
        const inc = incomingBy.get(node.id);
        const activeInc = inc.length === 0 || inc.some((e) => edgeState.get(e.id) === true);
        if (!activeInc) {
          return {
            node, skipped: true, outcome: null,
            log: { nodeId: node.id, label: nodeLabel(node), typeName: node.type, status: "SKIPPED", durationMs: 0, inputPreview: "", outputPreview: "Skipped (inactive branch)", error: "" },
          };
        }
        const activeInputs = inc.filter((e) => edgeState.get(e.id) === true).map((e) => ctxSnap[e.fromNodeId]?.output).filter((v) => v !== undefined);
        const nodeLast = activeInputs.length > 1 ? activeInputs.join("\n") : (activeInputs[0] ?? lastSnap);

        const t0 = Date.now();
        const retries = node.type === "GMAIL_SEND" ? 0 : Math.min(Math.max(Number(node.retryCount || 0), 0), 3);
        let outcome;
        for (let attempt = 0; attempt <= retries; attempt++) {
          outcome = await executeNode(node, ctxSnap, nodeLast, {
            db, userId: workflow.user_id, allowLocalMock, mockEndpoints, groqOpts, depth, triggerPayload, isCancelled, activeControllers, executionId, workflowId:workflow.id,
          });
          if (outcome.isSuccess || attempt === retries) break;
          await new Promise((r) => setTimeout(r, 20 * (attempt + 1)));
        }
        return {
          node, skipped: false, outcome,
          log: {
            nodeId: node.id, label: nodeLabel(node), typeName: node.type,
            status: outcome.browserPending ? "QUEUED_BROWSER" : outcome.isSuccess ? "SUCCESS" : "FAILED",
            executionMode: outcome.executionMode || "LIVE",
            usage: outcome.usage || null,
            durationMs: Date.now() - t0,
            inputPreview: redactSecrets(outcome.inputPreview).slice(0, 1000),
            outputPreview: redactSecrets(outcome.outputPreview).slice(0, 2000),
            error: redactSecrets(outcome.error).slice(0, 600),
          },
        };
      })
    );

    for (const r of waveResults) {
      completed.add(r.node.id);
      logs.push(r.log);
      (await insertLog.run(executionId, r.log.nodeId, r.log.label, r.log.typeName, r.log.status, r.log.durationMs, r.log.inputPreview, r.log.outputPreview, r.log.error, Date.now()));
      const outgoing = outgoingBy.get(r.node.id);
      if (r.skipped) {
        for (const e of outgoing) { resolvedEdges.add(e.id); edgeState.set(e.id, false); }
        continue;
      }
      if (r.outcome.browserPending) browserPending=true;
      if (r.outcome.isSuccess) {
        ctx[r.node.id] = r.outcome.fields;
        lastOutput = r.outcome.outputPreview;
      } else {
        const hasErrorEdge = outgoing.some((e) => String(e.conditionLabel || "").toLowerCase() === "error");
        if (!hasErrorEdge && !r.node.config?.continueOnError) {
          branchErrors.push(`Node '${nodeLabel(r.node)}' failed: ${r.log.error}`);
        }
      }
      const activeIds = resolveOutgoingEdges(r.node, outgoing, r.outcome);
      for (const e of outgoing) {
        resolvedEdges.add(e.id);
        edgeState.set(e.id, activeIds.has(e.id) || (!r.outcome.isSuccess && Boolean(r.node.config?.continueOnError) && String(e.conditionLabel || "").toLowerCase() !== "error"));
      }
    }
  }

  const totalDur = Date.now() - startMs;
  const finalStatus = branchErrors.length === 0 ? (browserPending?"AWAITING_APPROVAL":"SUCCESS") : "FAILED";
  const errSummary = branchErrors.length === 0 ? null : branchErrors.join(" | ");
  const endNow = Date.now();
  (await db.prepare("UPDATE executions SET status = ?, total_duration_ms = ?, error_summary = ?, finished_at = ?, updated_at = ? WHERE id = ?")
    .run(finalStatus, totalDur, errSummary, browserPending&&finalStatus==="AWAITING_APPROVAL"?null:endNow, endNow, executionId));
  if(browserPending&&finalStatus==="FAILED")await db.prepare("UPDATE browser_jobs SET status='CANCELLED',updated_at=? WHERE execution_id=? AND status='QUEUED'").run(endNow,executionId);
  (await db.prepare("UPDATE workflows SET run_count = run_count + 1, last_run_status = ?, updated_at = ? WHERE id = ?")
    .run(finalStatus, endNow, workflow.id));
  activeControllers.delete(executionId);

  if (finalStatus === "FAILED") {
    (await logAudit(db, { userId: workflow.user_id, actorEmail: "engine", action: "WORKFLOW_FAILED", target: workflow.id, summary: errSummary || "Run failed", severity: "WARN" }));
  }

  return { executionId, status: finalStatus==="AWAITING_APPROVAL"&&browserPending?"AWAITING_BROWSER":finalStatus, logs, totalDurationMs: totalDur, errorSummary: errSummary };
}

module.exports = {
  topologicalSort,
  evaluateCondition,
  resolveOutgoingEdges,
  runWorkflowExecution,
};
