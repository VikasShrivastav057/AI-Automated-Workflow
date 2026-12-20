"use strict";
const {generateToken,sha256Hex,redactSecrets}=require("./security");
const DAY=24*60*60*1000, LEASE=30*60*1000;
const allowedActions=new Set(["wait","fill","select","click","submit","extract","manual"]);
function validateSpec(config){
  if(!config||typeof config!=="object")throw Error("Browser task configuration required.");
  let url;
  try{url=new URL(String(config.startUrl||""));}catch{throw Error("Enter a valid public HTTPS website URL.");}
  if(url.protocol!=="https:"||url.username||url.password||url.port||!url.hostname.includes(".")||/^(?:\d+\.){3}\d+$/.test(url.hostname)||/\.(?:local|internal|localhost)$/i.test(url.hostname)||url.hostname==="localhost")throw Error("Browser tasks require a public HTTPS website hostname.");
  if(url.search.length>500||url.href.length>1000)throw Error("Website URL is too long.");
  if([...url.searchParams.keys()].some(k=>/token|password|secret|api.?key|access.?code|session/i.test(k)))throw Error("Do not put credentials in website URLs.");
  if(!Array.isArray(config.steps)||config.steps.length<1||config.steps.length>20)throw Error("Add 1–20 browser steps.");
  const steps=config.steps.map((s,i)=>{
    if(!s||!allowedActions.has(s.action))throw Error("Unsupported browser action at step "+(i+1));
    const selector=String(s.selector||"").trim();
    if(s.action!=="manual"&&(!selector||selector.length>300))throw Error("CSS selector required at step "+(i+1));
    const label=String(s.label||s.action).slice(0,120);
    if(Object.keys(s).some(k=>!["action","selector","label","value"].includes(k)))throw Error("Unsupported step property. Use local entry for passwords and other secrets.");
    if(s.value!==undefined&&(!["fill","select"].includes(s.action)||typeof s.value!=="string"||s.value.length>2000))throw Error("Only fill/select can contain a non-secret text value.");
    if(s.value!==undefined&&/password|passcode|otp|secret|token|credit.card|cvv|pin\b/i.test(selector+" "+label))throw Error("Enter sensitive fields locally in your browser, not in workflow configuration.");
    return {action:s.action,selector,label,...(s.value===undefined?{}:{value:s.value})};
  });
  return {startUrl:url.href,origin:url.origin,steps};
}
function jobView(j){return {id:j.id,executionId:j.execution_id,workflowId:j.workflow_id,nodeId:j.node_id,status:j.status,spec:JSON.parse(j.spec_json),result:j.result_json?JSON.parse(j.result_json):null,createdAt:j.created_at,updatedAt:j.updated_at,expiresAt:j.expires_at};}
async function queueJob(db,{userId,workflowId,nodeId,executionId,config}){
  const spec=validateSpec(config),id="bj_"+generateToken(12),now=Date.now();
  await db.prepare("INSERT OR IGNORE INTO browser_jobs(id,user_id,workflow_id,node_id,execution_id,status,spec_json,created_at,updated_at,expires_at) VALUES(?,?,?,?,?,'QUEUED',?,?,?,?)").run(id,userId,workflowId,nodeId,executionId,JSON.stringify(spec),now,now,now+DAY);
  const row=await db.prepare("SELECT * FROM browser_jobs WHERE execution_id=? AND node_id=?").get(executionId,nodeId);
  return jobView(row);
}
async function pairWorker(db,userId,name){
  const id="bw_"+generateToken(12),token="bw1_"+generateToken(32),now=Date.now();
  // Tokens grant job access only, not an account session or mail/API credentials.
  const active=await db.prepare("SELECT COUNT(*) AS n FROM browser_workers WHERE user_id=? AND revoked_at IS NULL AND expires_at>?").get(userId,now);
  if(Number(active.n)>=5)throw Error("Revoke an existing worker before pairing another (maximum 5 active workers).");
  await db.prepare("INSERT INTO browser_workers(id,user_id,name,token_hash,created_at,expires_at) VALUES(?,?,?,?,?,?)").run(id,userId,String(name||"My browser").slice(0,80),sha256Hex(token),now,now+7*DAY);
  return {id,token,expiresAt:now+7*DAY};
}
async function authenticateWorker(db,auth){
  if(!/^Bearer bw1_[a-f0-9]{64}$/.test(String(auth||"")))return null;
  return await db.prepare("SELECT w.id,w.user_id FROM browser_workers w JOIN users u ON u.id=w.user_id WHERE w.token_hash=? AND w.revoked_at IS NULL AND w.expires_at>? AND u.status='ACTIVE'").get(sha256Hex(auth.slice(7)),Date.now())||null;
}
async function finalizeExecution(db,job){
  if(!["SUCCESS","FAILED","CANCELLED","EXPIRED"].includes(job.status))return;
  const final=job.status==="SUCCESS"?"SUCCESS":job.status==="CANCELLED"?"CANCELLED":"FAILED";
  const result=job.result_json?JSON.parse(job.result_json):null;
  const summary=final==="SUCCESS"?"Browser worker completed all reviewed steps.":final==="CANCELLED"?"Browser task cancelled.":"Browser worker did not complete the task.";
  const now=Date.now();
  const updated=await db.prepare("UPDATE executions SET status=?,error_summary=?,finished_at=?,updated_at=?,total_duration_ms=?-started_at WHERE id=? AND user_id=? AND status='AWAITING_APPROVAL'").run(final,final==="SUCCESS"?null:summary,now,now,now,job.execution_id,job.user_id);
  if(updated.changes){
    await db.prepare("UPDATE execution_logs SET status=?,output_preview=?,error=? WHERE execution_id=? AND node_id=? AND status='QUEUED_BROWSER'").run(final,result?.output?redactSecrets(result.output).slice(0,2000):summary,final==="SUCCESS"?"":summary,job.execution_id,job.node_id);
    await db.prepare("UPDATE workflows SET last_run_status=?,updated_at=? WHERE id=? AND user_id=?").run(final,now,job.workflow_id,job.user_id);
  }
}
async function expireJobs(db,userId){
  const now=Date.now();
  await db.prepare("UPDATE browser_jobs SET status='EXPIRED',updated_at=? WHERE user_id=? AND ((status='QUEUED' AND expires_at<=?) OR (status='RUNNING' AND lease_until<=?))").run(now,userId,now,now);
  const terminal=await db.prepare("SELECT j.* FROM browser_jobs j JOIN executions e ON e.id=j.execution_id WHERE j.user_id=? AND e.status='AWAITING_APPROVAL' AND j.status IN ('SUCCESS','FAILED','CANCELLED','EXPIRED')").all(userId);
  for(const j of terminal)await finalizeExecution(db,j);
}
async function listJobs(db,userId,workerId=null){
  await expireJobs(db,userId);
  const base="SELECT j.* FROM browser_jobs j JOIN executions e ON e.id=j.execution_id WHERE j.user_id=?";
  const rows=workerId?await db.prepare(base+" AND e.status='AWAITING_APPROVAL' AND (j.status='QUEUED' OR (j.status='RUNNING' AND j.worker_id=?)) ORDER BY j.created_at DESC LIMIT 30").all(userId,workerId):await db.prepare(base+" ORDER BY j.created_at DESC LIMIT 50").all(userId);
  return rows.map(jobView);
}
async function claimJob(db,worker,id){
  await expireJobs(db,worker.user_id);
  const now=Date.now();
  const r=await db.prepare("UPDATE browser_jobs SET status='RUNNING',worker_id=?,lease_until=?,updated_at=? WHERE id=? AND user_id=? AND status='QUEUED' AND expires_at>? AND EXISTS(SELECT 1 FROM executions WHERE id=browser_jobs.execution_id AND status='AWAITING_APPROVAL')").run(worker.id,now+LEASE,now,id,worker.user_id,now);
  if(!r.changes)return null;
  return jobView(await db.prepare("SELECT * FROM browser_jobs WHERE id=?").get(id));
}
async function checkJob(db,worker,id){
  await expireJobs(db,worker.user_id);
  const j=await db.prepare("SELECT j.* FROM browser_jobs j JOIN executions e ON e.id=j.execution_id WHERE j.id=? AND j.user_id=? AND j.worker_id=? AND j.status='RUNNING' AND j.lease_until>? AND e.status='AWAITING_APPROVAL'").get(id,worker.user_id,worker.id,Date.now());
  return j?jobView(j):null;
}
async function finishJob(db,worker,id,input){
  await expireJobs(db,worker.user_id);
  const j=await db.prepare("SELECT * FROM browser_jobs WHERE id=? AND user_id=? AND worker_id=?").get(id,worker.user_id,worker.id);
  if(!j)return null;
  if(["SUCCESS","FAILED"].includes(j.status)){await finalizeExecution(db,j);return jobView(j);}
  const count=JSON.parse(j.spec_json).steps.length;
  if(!["SUCCESS","FAILED"].includes(input.status)||!Number.isInteger(input.completedSteps)||input.completedSteps<0||input.completedSteps>count||(input.status==="SUCCESS"&&input.completedSteps!==count))throw Error("Invalid browser completion.");
  const output=redactSecrets(String(input.output||"")).slice(0,4000);
  const result=JSON.stringify({completedSteps:input.completedSteps,output});
  const now=Date.now();
  const r=await db.prepare("UPDATE browser_jobs SET status=?,result_json=?,updated_at=? WHERE id=? AND user_id=? AND worker_id=? AND status='RUNNING' AND lease_until>? AND EXISTS(SELECT 1 FROM executions WHERE id=browser_jobs.execution_id AND status='AWAITING_APPROVAL')").run(input.status,result,now,id,worker.user_id,worker.id,now);
  if(!r.changes)return null;
  const updated=await db.prepare("SELECT * FROM browser_jobs WHERE id=?").get(id);await finalizeExecution(db,updated);return jobView(updated);
}
async function cancelJob(db,userId,id){
  const r=await db.prepare("UPDATE browser_jobs SET status='CANCELLED',updated_at=? WHERE id=? AND user_id=? AND status IN ('QUEUED','RUNNING')").run(Date.now(),id,userId);
  if(!r.changes)return false;
  await finalizeExecution(db,await db.prepare("SELECT * FROM browser_jobs WHERE id=?").get(id));return true;
}
module.exports={validateSpec,queueJob,pairWorker,authenticateWorker,listJobs,claimJob,checkJob,finishJob,cancelJob,expireJobs};
