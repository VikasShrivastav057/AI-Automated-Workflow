"use strict";
const BASE="https://desktop-server-zeta.vercel.app", $=id=>document.getElementById(id);
let token="",jobs=[],run=null,review=null,busy=false;
function make(tag,text,cls){const e=document.createElement(tag);if(text!==undefined)e.textContent=text;if(cls)e.className=cls;return e;}
function button(text,handler,cls){const b=make("button",text,cls);b.onclick=()=>taskAction(handler);return b;}
function msg(s){$("message").textContent=s;}
async function taskAction(fn){if(busy)return;busy=true;try{await fn();}catch(e){msg(e.message||"Action failed.");}finally{busy=false;}}
async function api(path,body){
 const res=await fetch(BASE+"/api/browser/worker/"+path,{method:body===undefined?"GET":"POST",credentials:"omit",cache:"no-store",redirect:"error",headers:{Authorization:"Bearer "+token,...(body===undefined?{}:{"Content-Type":"application/json"})},...(body===undefined?{}:{body:JSON.stringify(body)})});
 let data;try{data=await res.json();}catch{throw Error("AIFlow did not return a valid response.");}
 if(!res.ok)throw Error(data.error||"AIFlow request failed.");return data;
}
async function save(){if(run)await chrome.storage.session.set({run});else await chrome.storage.session.remove("run");}
function paired(on){$("pair").hidden=on;$("paired").hidden=!on;}
async function load(){
 jobs=(await api("jobs")).jobs;const box=$("jobs");box.replaceChildren();
 if(!jobs.length)box.append(make("p","No queued browser jobs. Run a Browser Task workflow in AIFlow."));
 for(const j of jobs){
   const d=make("div",undefined,"job");d.append(make("strong",new URL(j.spec.startUrl).hostname),make("p",j.status+" · "+j.spec.steps.length+" steps"));
   if(j.status==="QUEUED")d.append(button("Claim job",async()=>{if(run)throw Error("Finish or cancel the current task before claiming another.");const x=(await api("jobs/"+j.id+"/claim",{})).job;run={job:x,index:0,outputs:[],inFlight:false};await save();render();}));
   else d.append(button("Continue",async()=>{if(run?.job.id!==j.id)throw Error("Local progress is unavailable. Cancel this job in AIFlow and run it again; never replay a submitted form.");render();}));
   box.append(d);
 }
}
async function activeTab(){
 const [tab]=await chrome.tabs.query({active:true,currentWindow:true});
 if(!tab?.id||!tab.url)throw Error("Open the task website, then click the extension again.");
 if(new URL(tab.url).origin!==run.job.spec.origin)throw Error("Open "+run.job.spec.origin+" in the active tab and click the extension again.");
 return tab;
}
async function perform(operation,step,value,fp){
 const tab=await activeTab();
 const [{result}]=await chrome.scripting.executeScript({target:{tabId:tab.id},func:performBrowserStep,args:[run.job.spec.origin,step,operation,value??null,fp??""]});
 if(!result?.ok)throw Error(result?.message||"Browser action did not complete.");
 return result;
}
async function verified(){await api("jobs/"+run.job.id+"/check",{});}
async function advance(){run.index++;run.inFlight=false;review=null;await save();render();msg("Step completed.");}
function render(){
 $("task").hidden=!run;$("paired").hidden=!!run||!token;if(!run)return;
 $("taskTitle").textContent="Browser task";$("target").textContent=run.job.spec.startUrl;$("progress").textContent=run.index+" / "+run.job.spec.steps.length+" steps completed";
 const stepBox=$("step"),rev=$("review"),resultBox=$("result");stepBox.replaceChildren();rev.replaceChildren();resultBox.replaceChildren();
 if(run.index>=run.job.spec.steps.length){
   stepBox.append(make("p","All steps marked complete. Review the output before returning it to AIFlow."));
   const ta=make("textarea");ta.value=run.outputs.join("\n").slice(0,4000);ta.rows=5;ta.setAttribute("aria-label","Output to share");stepBox.append(ta);
   stepBox.append(button("Send reviewed result & complete",async()=>{await verified();await api("jobs/"+run.job.id+"/finish",{status:"SUCCESS",completedSteps:run.index,output:ta.value});run=null;await save();render();await load();msg("AIFlow received the completed task.");}));return;
 }
 const step=run.job.spec.steps[run.index];
 stepBox.append(make("h2",step.label+" · "+step.action),make("p",step.selector||"Complete this action manually in the target tab."));
 stepBox.append(button("Open task website",async()=>{await verified();await chrome.tabs.create({url:run.job.spec.startUrl});},"secondary"));
 if(run.inFlight){
   stepBox.append(make("p","The last action may already have happened. Inspect the website before deciding. Do not repeat a successful submission."));
   stepBox.append(button("I verified it completed",async()=>{await verified();await advance();}),button("It did not happen — review again",async()=>{await verified();run.inFlight=false;await save();render();},"secondary"));return;
 }
 if(step.action==="manual"){
   stepBox.append(make("p","Sign in or complete the manual action in your own browser. Never share website passwords with AIFlow."));
   stepBox.append(button("I completed the manual step",async()=>{await verified();await activeTab();await advance();}));return;
 }
 stepBox.append(button("Review target",async()=>{
   await verified();review=await perform("review",step);rev.replaceChildren();const card=make("div",undefined,"review");
   card.append(make("strong","Target: "+review.label),make("p","Website: "+review.origin+" · "+review.tag+(review.type?" ("+review.type+")":"")));
   if(review.href)card.append(make("p","Link: "+review.href));
   if(review.formAction)card.append(make("p","Form destination: "+review.formAction+" · "+review.method));
   let field=null;
   if(["fill","select"].includes(step.action)){
     field=make("input");field.type=review.sensitive?"password":"text";field.autocomplete="off";field.value=review.sensitive?"":step.value||"";
     field.placeholder=review.sensitive?"Enter locally (never sent to AIFlow)":"Enter or review local value";field.setAttribute("aria-label","Local field value");card.append(field);
   }
   const wording=step.action==="submit"?"Confirm final form submission":step.action==="click"?"Confirm click":step.action==="extract"?"Extract visible text":step.action==="wait"?"Confirm element is present":"Apply reviewed input";
   card.append(button(wording,async()=>{
     await verified();
     // Persist an uncertain state BEFORE a possible navigation. Do not replay automatically.
     if(["click","submit"].includes(step.action)){run.inFlight=true;await save();}
     let x;
     try{x=await perform("apply",step,field?.value,review.fingerprint);}catch(e){if(field)field.value="";render();throw e;}
     if(field)field.value="";
     if(x.output!==undefined)run.outputs.push(x.output.slice(0,2000));
     if(step.action==="submit"||step.action==="click"&&review.formAction){render();msg("Inspect the website to verify the action succeeded before marking it complete.");return;}
     await advance();
   }));rev.append(card);msg("Review the actual target before proceeding.");
 }));
}
$("connect").onclick=()=>taskAction(async()=>{token=$("token").value.trim();if(!/^bw1_[a-f0-9]{64}$/.test(token)){token="";throw Error("Enter a valid AIFlow pairing token.");}try{await api("jobs");}catch(e){token="";throw e;}await chrome.storage.local.set({workerToken:token});$("token").value="";paired(true);await load();msg("Connected.");});
$("disconnect").onclick=()=>taskAction(async()=>{if(!confirm("Disconnect this browser? Revoke the old token in AIFlow for permanent removal."))return;token="";run=null;await chrome.storage.local.remove("workerToken");await save();$("task").hidden=true;paired(false);msg("Disconnected.");});
$("refresh").onclick=()=>taskAction(load);
$("leave").onclick=()=>taskAction(async()=>{$("task").hidden=true;$("paired").hidden=false;await load();});
$("fail").onclick=()=>taskAction(async()=>{if(!run||!confirm("Mark the task failed without retrying actions?"))return;await api("jobs/"+run.job.id+"/finish",{status:"FAILED",completedSteps:run.index,output:""});run=null;await save();render();await load();msg("Task marked failed.");});
(async()=>{const stored=await chrome.storage.local.get("workerToken");token=stored.workerToken||"";const state=await chrome.storage.session.get("run");run=state.run||null;paired(!!token);if(token){try{await load();if(run){await verified();render();}}catch(e){msg(e.message);}}})().catch(e=>msg(e.message));
