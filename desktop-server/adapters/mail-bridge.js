"use strict";
const crypto=require("node:crypto");
function settings(env=process.env){
  const url=env.GMAIL_BRIDGE_URL||"",secret=env.GMAIL_BRIDGE_SECRET||"",owner=(env.GMAIL_BRIDGE_OWNER||"").trim().toLowerCase();
  return {url,secret,owner,configured:/^https:\/\/script\.google\.com\/macros\/s\/[A-Za-z0-9_-]+\/exec$/.test(url)&&/^[a-f0-9]{64}$/i.test(secret)&&/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(owner)};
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
  return {configured,connected:configured&&row?.value_json==="true",method:"apps-script",recipientRestricted:true};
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
module.exports={settings,status,connect,disconnect,send};
