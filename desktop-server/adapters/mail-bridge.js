"use strict";
const crypto=require("node:crypto");
const validUrl=url=>/^https:\/\/script\.google\.com\/macros\/s\/[A-Za-z0-9_-]+\/exec$/.test(url);
function settings(env=process.env){
  const url=env.GMAIL_BRIDGE_URL||"",secret=env.GMAIL_BRIDGE_SECRET||"",owner=(env.GMAIL_BRIDGE_OWNER||"").trim().toLowerCase();
  const v2Url=env.GMAIL_BRIDGE_V2_URL||"";
  return {url,v2Url,secret,owner,expanded:validUrl(v2Url),configured:/^https:\/\/script\.google\.com\/macros\/s\/[A-Za-z0-9_-]+\/exec$/.test(url)&&/^[a-f0-9]{64}$/i.test(secret)&&/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(owner)};
}
async function ownerAllowed(db,userId,env=process.env){
  const c=settings(env);
  if(!c.configured)return false;
  const row=await db.prepare("SELECT email,role,status FROM users WHERE id=?").get(userId);
  return !!row&&row.email.toLowerCase()===c.owner&&row.role==="SUPER_ADMIN"&&row.status==="ACTIVE";
}
const configKey=id=>"gmail_bridge_enabled:"+id;
async function status(db,userId,env=process.env){
  const configured=await ownerAllowed(db,userId,env);
  const row=configured?await db.prepare("SELECT value_json FROM app_config WHERE key=?").get(configKey(userId)):null;
  const connected=configured&&row?.value_json==="true";
  return {configured,connected,method:"apps-script",recipientRestricted:true,inboxAvailable:connected&&settings(env).expanded,manualExternalSend:connected&&settings(env).expanded};
}
async function request(c,message,fetchImpl=fetch){
  const nonce=crypto.randomBytes(16).toString("hex");
  const payload=JSON.stringify({...message,ts:Date.now(),nonce});
  const signature=crypto.createHmac("sha256",c.secret).update(payload).digest("hex");
  const signal=AbortSignal.timeout(20000);
  let res=await fetchImpl(c.url,{method:"POST",headers:{"Content-Type":"application/json"},body:JSON.stringify({payload,signature}),redirect:"manual",signal});
  if([301,302,303].includes(res.status)){
    const u=new URL(res.headers.get("location")||"");
    if(u.protocol!=="https:"||u.hostname!=="script.googleusercontent.com"||u.port||u.username||u.password)throw new Error("Unexpected mail bridge redirect.");
    res=await fetchImpl(u.href,{method:"GET",redirect:"error",signal});
  }
  if(!res.ok)throw new Error("Mail bridge rejected request.");
  const j=await res.json();
  return {j,nonce};
}
async function connect(db,userId,env=process.env,fetchImpl=fetch){
  if(!await ownerAllowed(db,userId,env))throw new Error("Mail bridge is not configured for your account.");
  const {j}=await request(settings(env),{action:"ping"},fetchImpl);
  if(j.ok!==true||j.mode!=="send-only")throw new Error("Mail bridge could not verify authorization.");
  await db.prepare("INSERT INTO app_config(key,value_json,updated_at) VALUES(?,?,?) ON CONFLICT(key) DO UPDATE SET value_json=excluded.value_json,updated_at=excluded.updated_at").run(configKey(userId),"true",Date.now());
  return {connected:true};
}
async function disconnect(db,userId){await db.prepare("DELETE FROM app_config WHERE key=?").run(configKey(userId));}
async function send(db,userId,message,env=process.env,fetchImpl=fetch){
  const c=settings(env),s=await status(db,userId,env);
  if(!s.connected)return {ok:false,executionMode:"CONFIGURATION_REQUIRED",statusCode:0,error:"Connect the mail bridge first."};
  const to=String(message.to||"").trim().toLowerCase(),subject=String(message.subject||""),body=String(message.body||"");
  if(to!==c.owner||subject.length>200||/[\r\n]/.test(subject)||body.length>100000)return {ok:false,executionMode:"LIVE",statusCode:400,error:"This mail bridge is restricted to your own email address; subject and body must be valid."};
  try{
    const {j,nonce}=await request(c,{action:"send",to,subject,body},fetchImpl);
    if(j.ok!==true||j.deliveryRef!==nonce)return {ok:false,executionMode:"LIVE",statusCode:502,error:"Mail bridge did not confirm delivery. Check your inbox before retrying."};
    return {ok:true,executionMode:"LIVE",statusCode:200,output:"Google MailApp accepted delivery (reference "+nonce+")",messageId:nonce,receiptType:"bridge-reference",error:""};
  }catch{return {ok:false,executionMode:"LIVE",statusCode:0,error:"Mail bridge request failed; check delivery before retrying."};}
}
async function expandedSettings(db,userId,env){
  const c=settings(env),s=await status(db,userId,env);
  if(!s.connected||!c.expanded)throw new Error("Expanded Gmail integration is not activated.");
  return {...c,url:c.v2Url};
}
async function search(db,userId,query,limit=10,env=process.env,fetchImpl=fetch){
  const c=await expandedSettings(db,userId,env);
  if(typeof query!=="string"||query.length>200||!Number.isInteger(limit)||limit<1||limit>10)throw new Error("Invalid Gmail search.");
  const {j}=await request(c,{action:"search",query,limit},fetchImpl);
  if(j.ok!==true||!Array.isArray(j.messages)||j.messages.length>limit)throw new Error("Gmail search failed.");
  return j.messages.map(m=>({id:String(m.id||"").slice(0,100),from:String(m.from||"").slice(0,320),subject:String(m.subject||"").slice(0,300),date:String(m.date||"").slice(0,100),snippet:String(m.snippet||"").slice(0,400)}));
}
function messageOf(input){
  const to=String(input.to||"").trim().toLowerCase(),subject=String(input.subject||""),body=String(input.body||"");
  if(!/^[^\s@<>,;]+@[^\s@<>,;]+\.[^\s@<>,;]+$/.test(to)||!subject.trim()||subject.length>200||/[\r\n]/.test(subject)||!body.trim()||body.length>10000)throw new Error("Enter one valid recipient, a subject, and message body.");
  return {to,subject,body};
}
const approvalDigest=m=>crypto.createHash("sha256").update(JSON.stringify(m)).digest("hex");
async function preview(db,userId,input,env=process.env){
  await expandedSettings(db,userId,env);
  const message=messageOf(input), token=crypto.randomBytes(32).toString("hex");
  const key="gmail_approval:"+userId+":"+crypto.createHash("sha256").update(token).digest("hex");
  // Do not retain email contents; only a digest and expiration.
  await db.prepare("DELETE FROM app_config WHERE key LIKE ? AND updated_at < ?").run("gmail_approval:"+userId+":%",Date.now()-300000);
  await db.prepare("INSERT INTO app_config(key,value_json,updated_at) VALUES(?,?,?)").run(key,JSON.stringify(approvalDigest(message)),Date.now());
  return {message,token,expiresInSeconds:300};
}
async function approvedSend(db,userId,input,env=process.env,fetchImpl=fetch){
  const c=await expandedSettings(db,userId,env),message=messageOf(input);
  if(input.confirm!==true||! /^[a-f0-9]{64}$/.test(input.token||""))throw new Error("Explicit message approval is required.");
  const key="gmail_approval:"+userId+":"+crypto.createHash("sha256").update(input.token).digest("hex");
  const claimed=await db.prepare("DELETE FROM app_config WHERE key=? AND value_json=? AND updated_at>=? RETURNING key").get(key,JSON.stringify(approvalDigest(message)),Date.now()-300000);
  if(!claimed)throw new Error("Approval expired, already used, or message changed.");
  try{
    const {j,nonce}=await request(c,{action:"send-approved",...message},fetchImpl);
    if(j.ok!==true||j.deliveryRef!==nonce)return {ok:false,error:"Delivery not confirmed. Check Gmail before retrying."};
    return {ok:true,deliveryRef:nonce};
  }catch{return {ok:false,error:"Delivery not confirmed. Check Gmail before retrying."};}
}
module.exports={settings,status,connect,disconnect,send,search,preview,approvedSend};
