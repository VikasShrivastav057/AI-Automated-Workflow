"use strict";
const https=require("node:https");
const net=require("node:net");
const dns=require("node:dns/promises");
const crypto=require("node:crypto");
const {isPrivateIp,redactSecrets}=require("../security");
const MAX_BYTES=256*1024;

function vaultKey(){
  const value=process.env.AIFLOW_CONNECTOR_KEY||"";
  if(!/^[a-f0-9]{64}$/i.test(value)) throw new Error("Secure connector storage is not configured.");
  return Buffer.from(value,"hex");
}
function seal(token,id,userId){
  const iv=crypto.randomBytes(12),cipher=crypto.createCipheriv("aes-256-gcm",vaultKey(),iv);
  cipher.setAAD(Buffer.from(userId+":"+id));
  return [iv,cipher.update(token,"utf8"),cipher.final(),cipher.getAuthTag()].map(x=>x.toString("base64url")).join(".");
}
function unseal(value,id,userId){
  const parts=value.split(".").map(x=>Buffer.from(x,"base64url"));
  if(parts.length!==4)throw Error("Invalid stored credential.");
  const d=crypto.createDecipheriv("aes-256-gcm",vaultKey(),parts[0]);
  d.setAAD(Buffer.from(userId+":"+id));d.setAuthTag(parts[3]);
  return Buffer.concat([d.update(parts[1]),d.update(parts[2]),d.final()]).toString("utf8");
}
function originOf(raw){
  const u=new URL(raw);
  if(u.protocol!=="https:"||u.username||u.password||u.port&&u.port!=="443"||u.pathname!=="/"||u.search||u.hash)throw Error("Enter an HTTPS origin only, e.g. https://api.example.com.");
  return u.origin;
}
function validateRequestUrl(raw){
  const u=new URL(raw);
  if(u.protocol!=="https:"||u.username||u.password||u.port&&u.port!=="443"||u.hash)throw Error("Only public HTTPS requests on port 443 are allowed.");
  if(!u.hostname.includes(".")||u.hostname.endsWith(".internal")||u.hostname.endsWith(".local")||net.isIP(u.hostname.replace(/^\[|\]$/g,"")))throw Error("Only public DNS hostnames are allowed.");
  return u;
}
async function publicRequest(url,{method="GET",token="",body="",timeout=12000,lookup=dns.lookup,request=https.request}={}){
  const u=validateRequestUrl(url);
  const m=String(method).toUpperCase();
  if(!["GET","HEAD","POST","PUT","PATCH","DELETE"].includes(m))throw Error("Unsupported HTTP method.");
  if(Buffer.byteLength(String(body))>64*1024)throw Error("Request body exceeds 64 KB.");
  // Validate and pin the address used for the TLS connection, preventing DNS rebinding.
  const records=await lookup(u.hostname,{all:true});
  if(!records.length||records.some(r=>isPrivateIp(r.address)||/^(?:192\.0\.|198\.(?:18|19)\.|203\.0\.113\.|198\.51\.100\.)/.test(r.address)))throw Error("Private or reserved network destination blocked.");
  const address=records.find(r=>net.isIPv4(r.address));
  if(!address)throw Error("No public IPv4 address is available.");
  return new Promise((resolve,reject)=>{
    const headers={accept:"application/json, text/html, text/plain;q=0.9", "user-agent":"AIFlow/3.1"};
    if(token)headers.authorization="Bearer "+token;
    const hasBody=!["GET","HEAD"].includes(m)&&body!=="";
    if(hasBody){headers["content-type"]="application/json";headers["content-length"]=Buffer.byteLength(body);}
    const rq=request(u,{method:m,headers,agent:false,lookup:(_host,opts,cb)=>{
      if(opts?.all)cb(null,[address]);else cb(null,address.address,address.family);
    }},res=>{
      let size=0;const chunks=[];
      res.on("data",chunk=>{size+=chunk.length;if(size>MAX_BYTES){rq.destroy(new Error("Response exceeds 256 KB."));return;}chunks.push(chunk);});
      res.on("error",reject);
      res.on("end",()=>{const status=res.statusCode||0;if(status>=300&&status<400)return reject(Error("Redirect not followed; enter the final public HTTPS URL."));resolve({status,text:Buffer.concat(chunks).toString("utf8"),contentType:String(res.headers["content-type"]||"")});});
    });
    const timer=setTimeout(()=>rq.destroy(new Error("Request timed out.")),Math.min(15000,Math.max(1000,timeout)));
    rq.on("error",reject);rq.on("close",()=>clearTimeout(timer));
    rq.end(hasBody?body:undefined);
  });
}
function cleanText(raw){
  return String(raw).replace(/<!--[\s\S]*?-->/g," ").replace(/<(script|style|noscript|template)\b[^>]*>[\s\S]*?<\/\1\s*>/gi," ").replace(/<[^>]+>/g," ").replace(/&(?:amp|lt|gt|quot|apos|nbsp);/g,m=>({"&amp;":"&","&lt;":"<","&gt;":">","&quot;":'"',"&apos;":"'","&nbsp;":" "})[m]).replace(/\s+/g," ").trim();
}
function extractPage(html,url){
 const title=cleanText(/<title\b[^>]*>([\s\S]*?)<\/title>/i.exec(html)?.[1]||"").slice(0,300);
 const links=[];for(const m of html.matchAll(/<a\b[^>]*\bhref\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s>]+))/gi)){
   try{const u=new URL(m[1]||m[2]||m[3],url);if(u.protocol==="https:"&&!u.username&&!u.password){u.hash="";if(!links.includes(u.href))links.push(u.href);}}catch{}
   if(links.length===20)break;
 }
 return {title,text:cleanText(html).slice(0,8000),links};
}
async function runWebNode({db,userId,type,config,interpolate,request=publicRequest}){
 let token="";
 try{
   const url=interpolate(String(config.url||"")); const u=validateRequestUrl(url);
   let method="GET";
   if(type==="AUTH_API_REQUEST"){
     const credential=await db.prepare("SELECT * FROM api_credentials WHERE id=? AND user_id=?").get(String(config.credentialId||""),userId);
     if(!credential)return {ok:false,mode:"CONFIGURATION_REQUIRED",error:"Choose your own saved API credential."};
     if(u.origin!==credential.origin)throw Error("URL origin does not match the saved credential.");
     token=unseal(credential.token_encrypted,credential.id,userId);method=String(config.method||"GET").toUpperCase();
   }
   const result=await request(u.href,{method,token,body:type==="AUTH_API_REQUEST"?interpolate(String(config.body||"")):""});
   if(result.status<200||result.status>=300)return {ok:false,mode:"LIVE",error:"HTTP "+result.status,status:result.status};
   let text=result.text;
   if(type==="WEB_PAGE_EXTRACT"){
     if(!/html|text\/plain/i.test(result.contentType))throw Error("Page is not HTML or plain text.");
     text=JSON.stringify(extractPage(text,u.href));
   }
   return {ok:true,mode:"LIVE",status:result.status,text:redactSecrets(text,[token].filter(Boolean)).slice(0,16000)};
 }catch(e){return {ok:false,mode:"LIVE",error:redactSecrets(String(e.message||"Request failed."),[token].filter(Boolean)).slice(0,300)};}
}
module.exports={seal,unseal,originOf,validateRequestUrl,publicRequest,extractPage,runWebNode};
