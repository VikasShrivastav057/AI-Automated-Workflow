"use strict";
const {test}=require("node:test");
const assert=require("node:assert/strict");
const fs=require("node:fs"),path=require("node:path"),os=require("node:os");
const {createAiflowServer}=require("../server");
const {seal,unseal,originOf,publicRequest,extractPage,runWebNode}=require("../adapters/web-api");
const {tickCloudDaily}=require("../scheduler");

test("vault encryption isolates owners, URLs and request secrets; static page extraction",async()=>{
 process.env.AIFLOW_CONNECTOR_KEY="91".repeat(32);
 const ciphertext=seal("test-token-not-real","cred_a","user_a");
 assert.doesNotMatch(ciphertext,/test-token/);assert.equal(unseal(ciphertext,"cred_a","user_a"),"test-token-not-real");
 assert.throws(()=>unseal(ciphertext,"cred_a","user_b"));
 assert.equal(originOf("https://example.com"),"https://example.com");
 assert.throws(()=>originOf("https://example.com/path"));
 await assert.rejects(publicRequest("https://internal.example.com",{lookup:async()=>[{address:"127.0.0.1",family:4}]}),/blocked/i);
 assert.deepEqual(extractPage('<title>Test &amp; more</title><script>bad</script><a href="/a">Link</a>',"https://example.com"),{title:"Test & more",text:"Test & more Link",links:["https://example.com/a"]});
 const db={prepare:()=>({get:async(id,user)=>user==="user_a"&&id==="cred_a"?{id,origin:"https://example.com",token_encrypted:ciphertext}:undefined})};
 let requests=0;
 const args={db,userId:"user_a",type:"AUTH_API_REQUEST",config:{url:"https://example.com/api",credentialId:"cred_a",method:"GET"},interpolate:x=>x,request:async(u,opts)=>{requests++;assert.equal(opts.token,"test-token-not-real");return {status:200,text:'{"value":"test-token-not-real"}',contentType:"application/json"};}};
 const res=await runWebNode(args);assert.equal(res.ok,true);assert.doesNotMatch(res.text,/test-token/);
 assert.equal((await runWebNode({...args,userId:"user_b"})).ok,false);
 assert.equal((await runWebNode({...args,config:{...args.config,url:"https://wrong.example.com"}})).ok,false);
 assert.equal(requests,1);
});

test("daily schedule only runs opted-in active safe graphs once per UTC day; vault API never returns secrets",async()=>{
 const dir=fs.mkdtempSync(path.join(os.tmpdir(),"aiflow-daily-"));let app;
 try{
  process.env.AIFLOW_CONNECTOR_KEY="92".repeat(32);
  app=createAiflowServer({dbPath:path.join(dir,"db.sqlite"),backupDir:path.join(dir,"backups"),adminEmail:"qa@example.test",adminPassword:"QA-Test-Password-123"});
  const addr=await app.start(0,"127.0.0.1");
  const base="http://127.0.0.1:"+addr.port;
  let token;
  async function call(method,route,body,auth=token){const res=await fetch(base+route,{method,headers:{"Content-Type":"application/json",...(auth?{authorization:"Bearer "+auth}:{})},...(body===undefined?{}:{body:JSON.stringify(body)})});return {status:res.status,json:await res.json()};}
  token=(await call("POST","/api/auth/login",{email:"qa@example.test",password:"QA-Test-Password-123"})).json.token;assert.ok(token);
  const cred=await call("POST","/api/integrations/api-credentials",{name:"Test",origin:"https://example.com",token:"only-a-fixture-token"});assert.equal(cred.status,201);
  const list=await call("GET","/api/integrations/api-credentials");assert.equal(list.json.credentials.length,1);assert.doesNotMatch(JSON.stringify(list),/only-a-fixture-token|token_encrypted/);
  assert.equal((await call("GET","/api/integrations/api-credentials",undefined,"")).status,401);
  const baseGraph={triggerType:"SCHEDULE",status:"ACTIVE",nodes:[{id:"t",type:"SCHEDULE_TRIGGER",config:{cloudDaily:true,samplePayload:"ok"}},{id:"x",type:"TRANSFORM_JSON",config:{template:"{{t.output}}!"}}],edges:[{id:"e",fromNodeId:"t",toNodeId:"x"}]};
  const saved=(await call("POST","/api/workflows",{...baseGraph,name:"daily"})).json.workflow;
  const inactive=(await call("POST","/api/workflows",{...baseGraph,name:"inactive",status:"PAUSED"})).json.workflow;
  const notOpted=(await call("POST","/api/workflows",{...baseGraph,name:"not opted",nodes:[{id:"t",type:"SCHEDULE_TRIGGER",config:{cloudDaily:false}}],edges:[]})).json.workflow;
  const unsafe=(await call("POST","/api/workflows",{...baseGraph,name:"unsafe",nodes:[baseGraph.nodes[0],{id:"x",type:"AUTH_API_REQUEST",config:{method:"POST"}}]})).json.workflow;
  const date=new Date("2026-12-22T03:40:00Z");
  const first=await tickCloudDaily(app.db,date);assert.deepEqual(first.map(x=>[x.workflowId,x.outcome]),[[saved.id,"SUCCESS"]]);
  const second=await tickCloudDaily(app.db,date);assert.equal(second[0].outcome,"DUPLICATE_SKIPPED");
  const rows=app.db.prepare("SELECT workflow_id,status FROM executions").all();assert.deepEqual(rows.map(r=>[r.workflow_id,r.status]),[[saved.id,"SUCCESS"]]);
  assert.equal((await call("GET","/api/scheduler/cloud-daily")).status,401);
  const backup=await call("POST","/api/backups",{});assert.equal(backup.status,201);assert.equal(backup.json.secretsIncluded,false);
  assert.equal((await call("DELETE","/api/integrations/api-credentials/"+cred.json.credential.id)).status,200);
 }finally{if(app)await app.close();fs.rmSync(dir,{recursive:true,force:true});}
});
