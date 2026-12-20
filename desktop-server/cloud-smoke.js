"use strict";

// Operator-only one-time verification. No network endpoint, external service
// calls, or credential output. Uses the same server route handlers and cloud DB.
async function runCloudSmokeTest(app, { id, email, password, integrationsOnly = false, gmailOnly = false, gmailReadOnly = false, externalMailTest = null, studioOnly = false, browserOnly = false }) {
  if (!/^[a-f0-9]{32}$/.test(id || "")) throw new Error("Invalid cloud smoke test ID.");
  const marker = "cloud_smoke_test:" + id;
  const claim = await app.db.prepare("INSERT OR IGNORE INTO app_config (key,value_json,updated_at) VALUES (?,?,?)").run(marker, JSON.stringify({ status: "STARTED" }), Date.now());
  if (!claim.changes) return null;
  const results = {};
  let token = "";
  function call(method, url, body, auth = token) {
    return new Promise((resolve, reject) => {
      const req = { method, url, headers: { host: "aiflow.internal", ...(auth ? {authorization:"Bearer "+auth} : {}) }, body, readableEnded: true, socket: {remoteAddress:"cloud-operator-check"} };
      let status;
      const res = { writeHead(code) { status=code; }, setHeader() {}, end(value) {
        try { resolve({status, json:JSON.parse(value || "{}")}); } catch(err) {reject(err);}
      }};
      app.server.emit("request", req, res);
    });
  }
  function expect(name, condition) {
    results[name] = Boolean(condition);
    if (!condition) throw new Error("Cloud smoke test failed at " + name);
  }
  let passed = false;
  try {
    const login = await call("POST","/api/auth/login",{email,password});
    expect("login", login.status === 200 && login.json.user?.role === "SUPER_ADMIN" && !!login.json.token);
    token=login.json.token;
    if(browserOnly){
      const connection=await call("POST","/api/browser/workers",{name:"QA — temporary browser protocol worker"});
      expect("workerPaired",connection.status===201&&!!connection.json.token);
      const workerToken=connection.json.token;
      let jobId;
      try{
        expect("workerNotAccountSession",(await call("GET","/api/workflows",undefined,workerToken)).status===401);
        const w=await call("POST","/api/workflows",{name:"QA — browser worker protocol (fixture only)",triggerType:"MANUAL",nodes:[{id:"t",type:"MANUAL_TRIGGER",config:{}},{id:"b",type:"BROWSER_TASK",config:{startUrl:"https://desktop-server-zeta.vercel.app/api/browser/demo",steps:[{action:"extract",selector:"#confirmation",label:"QA fixture"}]}}],edges:[{id:"e",fromNodeId:"t",toNodeId:"b"}]});
        expect("browserWorkflowCreated",w.status===201);
        const run=await call("POST","/api/workflows/"+w.json.workflow.id+"/run",{});
        expect("browserAwaitingWorker",run.status===200&&run.json.status==="AWAITING_BROWSER");
        const listed=await call("GET","/api/browser/worker/jobs",undefined,workerToken);
        jobId=listed.json.jobs?.find(j=>j.executionId===run.json.executionId)?.id;
        expect("browserJobListed",listed.status===200&&!!jobId);
        const route="/api/browser/worker/jobs/"+jobId;
        expect("browserJobClaimed",(await call("POST",route+"/claim",{},workerToken)).status===200);
        expect("browserLeaseVerified",(await call("POST",route+"/check",{},workerToken)).status===200);
        const completed=await call("POST",route+"/finish",{status:"SUCCESS",completedSteps:1,output:"QA simulated protocol result; no website action performed."},workerToken);
        expect("workerProtocolCompletion",completed.status===200&&completed.json.job?.status==="SUCCESS");
        const history=await call("GET","/api/executions",undefined);
        expect("executionResultPersisted",history.json.executions?.some(e=>e.id===run.json.executionId&&e.status==="SUCCESS"&&e.logs.some(l=>l.output_preview.includes("QA simulated protocol result"))));
        passed=true;
      }finally{
        if(jobId)await call("POST","/api/browser/jobs/"+jobId+"/cancel",{});
        const revoked=await call("POST","/api/browser/workers/"+connection.json.id+"/revoke",{});
        expect("workerRevoked",revoked.status===200&&(await call("GET","/api/browser/worker/jobs",undefined,workerToken)).status===401);
      }
    } else if(studioOnly){
      const created=await call("POST","/api/workflows",{name:"QA — Workflow Studio daily check",status:"DRAFT",triggerType:"SCHEDULE",nodes:[{id:"t",type:"SCHEDULE_TRIGGER",label:"Daily",config:{cloudDaily:true,samplePayload:"ok"},position:{x:60,y:80}}],edges:[]});
      expect("studioCreated",created.status===201);
      const w=created.json.workflow;
      const edited=await call("PUT","/api/workflows/"+w.id,{...w,status:"ACTIVE",nodes:[...w.nodes,{id:"x",type:"TRANSFORM_JSON",label:"Verify",config:{template:"{{t.output}} verified"},position:{x:300,y:80}}],edges:[{id:"e",fromNodeId:"t",toNodeId:"x"}]});
      expect("studioEditPersisted",edited.status===200&&edited.json.workflow.version===2&&edited.json.workflow.nodes[1].position.x===300);
      try{
        const result=await require("./scheduler").tickCloudDaily(app.db,new Date(),{workflowId:w.id});
        expect("cloudDailyExecuted",result.some(x=>x.workflowId===w.id&&x.outcome==="SUCCESS"));
        const duplicate=await require("./scheduler").tickCloudDaily(app.db,new Date(),{workflowId:w.id});
        expect("cloudDailyDeduplicated",duplicate.some(x=>x.workflowId===w.id&&x.outcome==="DUPLICATE_SKIPPED"));
      }finally{await call("PUT","/api/workflows/"+w.id,{...edited.json.workflow,status:"PAUSED"});}
      const list=await call("GET","/api/integrations/api-credentials");
      expect("secureVaultReady",list.status===200&&list.json.configured===true);
      const credential=await call("POST","/api/integrations/api-credentials",{name:"QA fixture",origin:"https://example.com",token:"not-a-real-credential-fixture"});
      expect("vaultSaved",credential.status===201);
      const after=await call("GET","/api/integrations/api-credentials");
      expect("vaultTokenNotReturned",after.status===200&&after.json.credentials.some(c=>c.id===credential.json.credential.id)&&!JSON.stringify(after.json).includes("not-a-real-credential-fixture"));
      await call("DELETE","/api/integrations/api-credentials/"+credential.json.credential.id);
      const web=await call("POST","/api/workflows",{name:"QA — Public website extraction",nodes:[{id:"t",type:"MANUAL_TRIGGER",config:{}},{id:"web",type:"WEB_PAGE_EXTRACT",config:{url:"https://example.com/"}}],edges:[{id:"e",fromNodeId:"t",toNodeId:"web"}]});
      expect("websiteCreated",web.status===201);
      const run=await call("POST","/api/workflows/"+web.json.workflow.id+"/run",{});
      expect("websiteExtractionLive",run.status===200&&run.json.status==="SUCCESS"&&run.json.logs.some(l=>l.nodeId==="web"&&/Example Domain/i.test(l.outputPreview)));
      passed=true;
    } else if (externalMailTest) {
      // Operator supplies a specific, time-limited, approved test message.
      expect("mailOwnerMatched",email.trim().toLowerCase()===(process.env.GMAIL_BRIDGE_OWNER||"").trim().toLowerCase());
      expect("approvalFresh",Number.isSafeInteger(externalMailTest.expiresAt)&&Date.now()<externalMailTest.expiresAt);
      const p=await call("POST","/api/integrations/gmail/preview",{to:externalMailTest.to,subject:externalMailTest.subject,body:externalMailTest.body});
      expect("previewCreated",p.status===200&&!!p.json.token);
      expect("exactMessageVerified",p.json.message?.to===externalMailTest.to&&p.json.message?.subject===externalMailTest.subject&&p.json.message?.body===externalMailTest.body);
      const result=await call("POST","/api/integrations/gmail/send-approved",{...p.json.message,token:p.json.token,confirm:true});
      results.externalMailHttpStatus=result.status;
      expect("externalMailAccepted",result.status===200&&result.json.ok===true&&!!result.json.deliveryRef);
      passed=true;
    } else if (gmailReadOnly) {
      expect("mailOwnerMatched",email.trim().toLowerCase()===(process.env.GMAIL_BRIDGE_OWNER||"").trim().toLowerCase());
      const search=await call("POST","/api/integrations/gmail/search",{query:'subject:"AIFlow connection test"',limit:5});
      results.inboxHttpStatus=search.status;
      expect("priorEmailFound",search.status===200 && search.json.messages?.some(m=>m.subject==="AIFlow connection test"));
      const p=await call("POST","/api/integrations/gmail/preview",{to:email,subject:"Preview only",body:"No email is sent."});
      expect("previewCreated",p.status===200&&!!p.json.token);
      const denied=await call("POST","/api/integrations/gmail/send-approved",{...p.json.message,token:p.json.token,confirm:false});
      expect("unapprovedSendRejected",denied.status===400);
      const wf=await call("POST","/api/workflows",{name:"QA — Gmail inbox count",requiresApproval:true,nodes:[{id:"t",type:"MANUAL_TRIGGER",label:"Manual trigger",config:{}},{id:"mail",type:"GMAIL_SEARCH",label:"Count verified test email",config:{query:'subject:"AIFlow connection test"',limit:5}}],edges:[{id:"e",fromNodeId:"t",toNodeId:"mail"}]});
      expect("gmailWorkflowCreated",wf.status===201 && !!wf.json.workflow?.id);
      const run=await call("POST","/api/workflows/"+wf.json.workflow.id+"/run",{});
      expect("gmailWorkflowRan",run.status===200&&run.json.status==="SUCCESS"&&run.json.logs?.some(x=>x.nodeId==="mail"&&x.status==="SUCCESS"));
      passed=true;
    } else if (gmailOnly) {
      // Only the authorized owner can receive the fixed single test message.
      expect("mailOwnerMatched",email.trim().toLowerCase() === (process.env.GMAIL_BRIDGE_OWNER||"").trim().toLowerCase());
      const status=await call("GET","/api/integrations/gmail");
      expect("bridgeConfigured",status.status===200 && status.json.configured===true && status.json.method==="apps-script");
      const connect=await call("POST","/api/integrations/gmail/connect",{});
      results.bridgeConnectHttpStatus=connect.status;
      expect("bridgeConnected",connect.status===200 && connect.json.connected===true);
      const test=await call("POST","/api/integrations/gmail/test",{confirm:true});
      results.mailHttpStatus=test.status;
      expect("mailAccepted",test.status===200 && test.json.ok===true && test.json.receiptType==="bridge-reference");
      passed=true;
    } else if (integrationsOnly) {
      const groq=await call("POST","/api/ai/groq/generate",{prompt:"Reply only with OK.",maxTokens:128});
      results.groqLive = groq.status===200 && groq.json.ok===true && groq.json.executionMode==="LIVE" && typeof groq.json.text==="string" && groq.json.text.length>0;
      results.groqHttpStatus=groq.status;
      const web=await call("POST","/api/workflows",{
        name:"QA — Public website connectivity",description:"Read-only GET of example.com for cloud integration verification.",requiresApproval:false,
        nodes:[{id:"t",label:"Manual trigger",type:"MANUAL_TRIGGER",config:{}},{id:"web",label:"Public website GET",type:"HTTP_REQUEST",config:{method:"GET",url:"https://example.com/"}}],
        edges:[{id:"e",fromNodeId:"t",toNodeId:"web"}],
      });
      expect("websiteWorkflowCreated",web.status===201 && !!web.json.workflow?.id);
      const run=await call("POST","/api/workflows/"+web.json.workflow.id+"/run",{});
      results.websiteWorkflowSucceeded=run.status===200 && run.json.status==="SUCCESS";
      const response=run.json.logs?.find(n=>n.nodeId==="web");
      results.websiteReturnedContent=response?.status==="SUCCESS" && /Example Domain/i.test(response.outputPreview||"");
      passed=results.groqLive && results.websiteWorkflowSucceeded && results.websiteReturnedContent;
    } else {
    const unauthorized = await call("GET","/api/workflows",undefined,"");
    expect("unauthorizedRejected", unauthorized.status === 401);
    const created = await call("POST","/api/workflows",{
      name:"QA — Cloud workflow verification",description:"Automated internal acceptance check; no external actions.",requiresApproval:false,
      nodes:[{id:"t",label:"Manual Trigger",type:"MANUAL_TRIGGER",config:{samplePayload:"ok"}},{id:"x",label:"Transform",type:"TRANSFORM_JSON",config:{template:"QA: {{t.output}}"}}],
      edges:[{id:"e",fromNodeId:"t",toNodeId:"x"}],
    });
    expect("workflowCreated", created.status === 201 && !!created.json.workflow?.id);
    const wf=created.json.workflow.id;
    const run = await call("POST","/api/workflows/"+wf+"/run",{});
    expect("workflowRan", run.status === 200 && run.json.status === "SUCCESS");
    const saved = await call("GET","/api/workflows/"+wf);
    expect("workflowPersisted", saved.status === 200 && saved.json.workflow?.runCount === 1 && saved.json.workflow?.edges?.length === 1);
    const history = await call("GET","/api/executions");
    expect("executionLogged", history.status === 200 && history.json.executions.some(e=>e.id===run.json.executionId && e.status==="SUCCESS" && e.logs.length===2));
    const admin=await call("GET","/api/admin/users");
    expect("administratorAccess", admin.status===200);
    passed=true;
    }
  } catch (err) {
    // Report only the predefined stage booleans, never exception contents.
    passed=false;
  } finally {
    if (token) {
      const logout=await call("POST","/api/auth/logout",{},token);
      const revoked=await call("GET","/api/auth/me",undefined,token);
      results.sessionRevoked=logout.status===200 && revoked.status===401;
      passed=passed && results.sessionRevoked;
    }
    const result={status:passed?"PASS":"FAIL",checks:results};
    await app.db.prepare("UPDATE app_config SET value_json=?,updated_at=? WHERE key=?").run(JSON.stringify(result),Date.now(),marker);
    console.info("AIFlow production smoke test result",result);
    return result;
  }
}
module.exports={runCloudSmokeTest};
