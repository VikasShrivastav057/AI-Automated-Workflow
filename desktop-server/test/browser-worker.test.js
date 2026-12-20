"use strict";
const {test}=require("node:test");
const assert=require("node:assert/strict");
const fs=require("node:fs"),os=require("node:os"),path=require("node:path");
const {createAiflowServer}=require("../server");
const {validateSpec}=require("../browser-jobs");
const {performBrowserStep}=require("../browser-worker/dom-action");
const spec={startUrl:"https://example.com/form",steps:[{action:"fill",selector:"#name",label:"Name",value:"Test user"},{action:"submit",selector:"#submit",label:"Submit"},{action:"extract",selector:"#result",label:"Result"}]};
test("Browser spec accepts reviewed form steps and rejects secret values and unsafe URLs",()=>{
 assert.equal(validateSpec(spec).steps.length,3);
 for(const url of ["http://example.com","https://127.0.0.1/","javascript:alert(1)","https://user:secret@example.com","https://example.com/?token=xx"])assert.throws(()=>validateSpec({...spec,startUrl:url}));
 assert.throws(()=>validateSpec({...spec,steps:[{action:"fill",selector:"#password",value:"secret123"}]}));
 assert.throws(()=>validateSpec({...spec,steps:[{action:"eval",selector:"body"}]}));
});
test("Worker DOM action checks exact origin and visible unique elements, detects changed form, and performs reviewed form submission",()=>{
 const old={location:global.location,document:global.document,getComputedStyle:global.getComputedStyle,HTMLInputElement:global.HTMLInputElement,HTMLTextAreaElement:global.HTMLTextAreaElement,HTMLSelectElement:global.HTMLSelectElement};
 class Input {set value(v){this._value=v;}get value(){return this._value;}}
 const form={action:"https://example.com/form",method:"post"};
 let submits=0;
 const element=(tag,attrs={},text="")=>({tagName:tag.toUpperCase(),innerText:text,disabled:false,readOnly:false,form,getAttribute:k=>attrs[k]??null,closest:k=>null,getBoundingClientRect:()=>({width:90,height:30}),dispatchEvent:()=>{},click:()=>{submits++;}});
 const name=Object.assign(new Input(),element("input",{type:"text",name:"name"})), submit=element("button",{type:"submit"},"Submit demo");
 const result=element("div",{},"Submitted");
 try{
  global.location={origin:"https://example.com",protocol:"https:",href:"https://example.com/form"};
  global.document={querySelectorAll:s=>s==="#name"?[name]:s==="#submit"?[submit]:s==="#result"?[result]:[]};
  global.getComputedStyle=()=>({visibility:"visible",display:"block",opacity:"1"});
  global.HTMLInputElement=Input;global.HTMLTextAreaElement=Input;global.HTMLSelectElement=Input;
  const [f,b,x]=spec.steps;
  assert.equal(performBrowserStep("https://wrong.example.com",f,"review").ok,false);
  let reviewed=performBrowserStep("https://example.com",f,"review");assert.equal(reviewed.ok,true);
  assert.equal(performBrowserStep("https://example.com",f,"apply","Test user",reviewed.fingerprint).ok,true);assert.equal(name.value,"Test user");
  reviewed=performBrowserStep("https://example.com",b,"review");assert.equal(submits,0);
  form.action="https://other.example.com/receive";assert.equal(performBrowserStep("https://example.com",b,"apply",null,reviewed.fingerprint).ok,false);assert.equal(submits,0);
  form.action="https://example.com/form";assert.equal(performBrowserStep("https://example.com",b,"apply",null,reviewed.fingerprint).ok,true);assert.equal(submits,1);
  reviewed=performBrowserStep("https://example.com",x,"review");assert.equal(performBrowserStep("https://example.com",x,"apply",null,reviewed.fingerprint).output,"Submitted");
 }finally{for(const [key,val] of Object.entries(old)){if(val===undefined)delete global[key];else global[key]=val;}}
});
test("End-to-end browser job queue: scoped worker tokens, exclusive claim, cancellation, completion, execution history",async()=>{
 const dir=fs.mkdtempSync(path.join(os.tmpdir(),"aiflow-browser-test-"));
 const app=createAiflowServer({dbPath:path.join(dir,"db.sqlite"),backupDir:path.join(dir,"backups"),adminEmail:"browser-test@example.com",adminPassword:"TestPassword123!"});
 try{
  const addr=await app.start(0,"127.0.0.1");const base="http://127.0.0.1:"+addr.port;
  async function call(m,route,body,token,extra={}){const r=await fetch(base+route,{method:m,headers:{"content-type":"application/json",...(token?{authorization:"Bearer "+token}:{}),...extra},...(body===undefined?{}:{body:JSON.stringify(body)})});return {status:r.status,json:await r.json()};}
  const login=await call("POST","/api/auth/login",{email:"browser-test@example.com",password:"TestPassword123!"});assert.equal(login.status,200);const admin=login.json.token;
  const other=(await call("POST","/api/auth/register",{email:"other-browser@example.com",password:"OtherPassword123!"})).json.token;assert.ok(other);
  const w1=await call("POST","/api/browser/workers",{name:"Worker 1"},admin);assert.equal(w1.status,201);const worker=w1.json.token;
  const w2=(await call("POST","/api/browser/workers",{name:"Worker 2"},admin)).json;
  const otherWorker=(await call("POST","/api/browser/workers",{name:"Other"},other)).json.token;
  assert.equal((await call("GET","/api/browser/workers",undefined,worker)).status,401);
  assert.equal((await call("GET","/api/workflows",undefined,worker)).status,401);
  assert.equal((await call("GET","/api/browser/worker/jobs",undefined,admin)).status,401);
  const workerList=await call("GET","/api/browser/workers",undefined,admin);assert.doesNotMatch(JSON.stringify(workerList),/token_hash|bw1_/);
  const graph={name:"Form test",triggerType:"MANUAL",nodes:[{id:"t",type:"MANUAL_TRIGGER",config:{}},{id:"b",type:"BROWSER_TASK",config:spec}],edges:[{id:"e",fromNodeId:"t",toNodeId:"b"}]};
  const c=await call("POST","/api/workflows",graph,admin);assert.equal(c.status,201,JSON.stringify(c.json));
  const invalid=await call("POST","/api/workflows",{...graph,triggerType:"SCHEDULE"},admin);assert.equal(invalid.status,400);
  const downstream=await call("POST","/api/workflows",{...graph,nodes:[...graph.nodes,{id:"x",type:"TRANSFORM_JSON"}],edges:[...graph.edges,{id:"e2",fromNodeId:"b",toNodeId:"x"}]},admin);assert.equal(downstream.status,400);
  const wf=c.json.workflow.id;
  const run=await call("POST","/api/workflows/"+wf+"/run",{},admin);assert.equal(run.status,200);assert.equal(run.json.status,"AWAITING_BROWSER");assert.equal(run.json.logs[1].status,"QUEUED_BROWSER");
  const jobs=await call("GET","/api/browser/worker/jobs",undefined,worker);assert.equal(jobs.json.jobs.length,1);const id=jobs.json.jobs[0].id;
  assert.equal((await call("GET","/api/browser/worker/jobs",undefined,otherWorker)).json.jobs.length,0);
  const prefix="/api/browser/worker/jobs/"+id;
  assert.equal((await call("POST",prefix+"/claim",{},otherWorker)).status,409);
  const origin={origin:"chrome-extension://abcdefghijklmnopabcdefghijklmnop"};
  assert.equal((await call("POST",prefix+"/claim",{},worker,origin)).status,200);
  assert.equal((await call("POST",prefix+"/claim",{},w2.token)).status,409);
  assert.equal((await call("POST",prefix+"/check",{},worker,origin)).status,200);
  assert.equal((await call("POST",prefix+"/finish",{status:"SUCCESS",completedSteps:2},worker,origin)).status,400);
  assert.equal((await call("POST",prefix+"/finish",{status:"SUCCESS",completedSteps:3,output:"Submitted test form"},w2.token)).status,409);
  assert.equal((await call("POST","/api/executions/"+run.json.executionId+"/resume",{},admin)).status,409);
  const finish=await call("POST",prefix+"/finish",{status:"SUCCESS",completedSteps:3,output:"Submitted test form"},worker,origin);assert.equal(finish.status,200);
  const history=await call("GET","/api/executions",undefined,admin);assert.equal(history.json.executions[0].status,"SUCCESS");assert.match(history.json.executions[0].logs[1].output_preview,/Submitted test form/);
  const next=await call("POST","/api/workflows/"+wf+"/run",{},admin);assert.equal(next.json.status,"AWAITING_BROWSER");
  const job2=(await call("GET","/api/browser/worker/jobs",undefined,worker)).json.jobs[0].id;
  assert.equal((await call("POST","/api/browser/worker/jobs/"+job2+"/claim",{},worker)).status,200);
  assert.equal((await call("POST","/api/browser/workers/"+w1.json.id+"/revoke",{},admin)).status,200);
  assert.equal((await call("GET","/api/browser/worker/jobs",undefined,worker)).status,401);
  const final=(await call("GET","/api/browser/jobs",undefined,admin)).json.jobs.find(j=>j.id===job2);assert.equal(final.status,"CANCELLED");
  const zip=await fetch(base+"/api/browser/download");assert.equal(zip.status,200);assert.equal(Buffer.from(await zip.arrayBuffer()).subarray(0,2).toString(),"PK");
  const demo=await fetch(base+"/api/browser/demo");assert.equal(demo.status,200);assert.match(await demo.text(),/demo-submit/);
 }finally{await app.close();fs.rmSync(dir,{recursive:true,force:true});}
});
