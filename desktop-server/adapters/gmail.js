"use strict";
const crypto = require("node:crypto");
const bridge = require("./mail-bridge");
const { generateToken, sha256Hex } = require("../security");
const SCOPE = "https://www.googleapis.com/auth/gmail.send";
const TOKEN_URL = "https://oauth2.googleapis.com/token";
const SEND_URL = "https://gmail.googleapis.com/gmail/v1/users/me/messages/send";

function settings(env = process.env) {
  const clientId = env.GMAIL_OAUTH_CLIENT_ID || "", clientSecret = env.GMAIL_OAUTH_CLIENT_SECRET || "";
  const key = env.AIFLOW_CREDENTIAL_ENCRYPTION_KEY || "";
  const origin = env.AIFLOW_PUBLIC_URL || "";
  const configured = !!(clientId && clientSecret && /^[a-f0-9]{64}$/i.test(key) && /^https:\/\/[^/?#]+$/.test(origin));
  return { configured, clientId, clientSecret, key, redirectUri: origin + "/api/integrations/gmail/callback" };
}
function encrypt(value,key) {
  const iv=crypto.randomBytes(12), cipher=crypto.createCipheriv("aes-256-gcm",Buffer.from(key,"hex"),iv);
  return [iv.toString("hex"),cipher.update(value,"utf8","hex")+cipher.final("hex"),cipher.getAuthTag().toString("hex")].join(":");
}
function decrypt(value,key) {
  const [iv,ct,tag]=value.split(":"), decipher=crypto.createDecipheriv("aes-256-gcm",Buffer.from(key,"hex"),Buffer.from(iv,"hex"));
  decipher.setAuthTag(Buffer.from(tag,"hex"));
  return decipher.update(ct,"hex","utf8")+decipher.final("utf8");
}
async function begin(db,userId,env=process.env) {
  const c=settings(env);
  if (!c.configured) throw new Error("Gmail OAuth is not configured on the server.");
  const state=generateToken(32), verifier=generateToken(32), challenge=crypto.createHash("sha256").update(verifier).digest("base64url");
  await db.prepare("DELETE FROM gmail_oauth_states WHERE expires_at < ? OR user_id = ?").run(Date.now(),userId);
  await db.prepare("INSERT INTO gmail_oauth_states(state_hash,user_id,verifier,expires_at) VALUES (?,?,?,?)").run(sha256Hex(state),userId,verifier,Date.now()+600000);
  const url=new URL("https://accounts.google.com/o/oauth2/v2/auth");
  url.search=new URLSearchParams({client_id:c.clientId,redirect_uri:c.redirectUri,response_type:"code",scope:SCOPE,access_type:"offline",prompt:"consent",state,code_challenge:challenge,code_challenge_method:"S256"}).toString();
  return url.href;
}
async function exchange(params,fetchImpl) {
  const r=await fetchImpl(TOKEN_URL,{method:"POST",headers:{"Content-Type":"application/x-www-form-urlencoded"},body:new URLSearchParams(params),redirect:"error",signal:AbortSignal.timeout(10000)});
  if (!r.ok) throw new Error("Google OAuth token exchange rejected ("+r.status+").");
  const j=await r.json();
  if (j.scope && !j.scope.split(" ").includes(SCOPE)) throw new Error("Gmail send permission was not granted.");
  return j;
}
async function finish(db,state,code,env=process.env,fetchImpl=fetch) {
  const c=settings(env);
  if (!c.configured || !/^[a-f0-9]{64}$/.test(state||"") || !code || code.length>2048) throw new Error("Invalid or expired Gmail authorization.");
  // Atomic consumption prevents callback replay.
  const saved=await db.prepare("DELETE FROM gmail_oauth_states WHERE state_hash=? AND expires_at>? RETURNING user_id,verifier").get(sha256Hex(state),Date.now());
  if (!saved) throw new Error("Invalid or expired Gmail authorization.");
  const t=await exchange({client_id:c.clientId,client_secret:c.clientSecret,code,grant_type:"authorization_code",redirect_uri:c.redirectUri,code_verifier:saved.verifier},fetchImpl);
  if (!t.refresh_token) throw new Error("Google did not issue offline authorization. Reconnect with consent.");
  await db.prepare("INSERT INTO gmail_credentials(user_id,refresh_encrypted,updated_at) VALUES(?,?,?) ON CONFLICT(user_id) DO UPDATE SET refresh_encrypted=excluded.refresh_encrypted,updated_at=excluded.updated_at").run(saved.user_id,encrypt(t.refresh_token,c.key),Date.now());
}
async function status(db,userId,env=process.env) {
  const c=settings(env);
  const row=await db.prepare("SELECT updated_at FROM gmail_credentials WHERE user_id=?").get(userId);
  if(c.configured && row) return {configured:true,connected:true,scope:SCOPE,method:"oauth"};
  const b=await bridge.status(db,userId,env);
  return b.configured?b:{configured:c.configured,connected:false,scope:SCOPE,method:"oauth"};
}
async function send(db,userId,message,env=process.env,fetchImpl=fetch) {
  const c=settings(env);
  const row=await db.prepare("SELECT refresh_encrypted FROM gmail_credentials WHERE user_id=?").get(userId);
  if (!c.configured || !row) return bridge.send(db,userId,message,env,fetchImpl);
  const to=String(message.to||"").trim(), subject=String(message.subject||""), body=String(message.body||"");
  if (!/^[^\s@<>,;]+@[^\s@<>,;]+\.[^\s@<>,;]+$/.test(to) || /[\r\n]/.test(subject) || subject.length>200 || body.length>100000) return {ok:false,executionMode:"LIVE",statusCode:400,error:"Specify one valid recipient, a subject (max 200 characters), and a body (max 100,000 characters)."};
  try {
    const t=await exchange({client_id:c.clientId,client_secret:c.clientSecret,refresh_token:decrypt(row.refresh_encrypted,c.key),grant_type:"refresh_token"},fetchImpl);
    if (!t.access_token) throw new Error("Google did not issue an access token.");
    const mime=["To: "+to,"Subject: =?UTF-8?B?"+Buffer.from(subject).toString("base64")+"?=","MIME-Version: 1.0","Content-Type: text/plain; charset=UTF-8","Content-Transfer-Encoding: base64","",Buffer.from(body).toString("base64").match(/.{1,76}/g)?.join("\r\n")||""].join("\r\n");
    const r=await fetchImpl(SEND_URL,{method:"POST",headers:{Authorization:"Bearer "+t.access_token,"Content-Type":"application/json"},body:JSON.stringify({raw:Buffer.from(mime).toString("base64url")}),redirect:"error",signal:AbortSignal.timeout(15000)});
    if (!r.ok) return {ok:false,executionMode:"LIVE",statusCode:r.status,error:"Gmail API rejected delivery ("+r.status+"). Reconnect if authorization expired."};
    const result=await r.json();
    if (!result.id) return {ok:false,executionMode:"LIVE",statusCode:r.status,error:"Gmail did not confirm a message ID."};
    return {ok:true,executionMode:"LIVE",statusCode:r.status,output:"Gmail accepted message "+result.id,messageId:result.id,error:""};
  } catch { return {ok:false,executionMode:"LIVE",statusCode:0,error:"Gmail request failed; reconnect or check delivery before retrying."}; }
}
module.exports={settings,begin,finish,status,send,SCOPE};
