"use strict";
const {test}=require("node:test");
const assert=require("node:assert/strict");
const crypto=require("node:crypto");
const {openDatabase}=require("../db");
const bridge=require("../adapters/mail-bridge");
test("bridge is restricted to designated active admin, verifies signed requests and supports disconnect",async()=>{
 const db=openDatabase(":memory:");
 const env={GMAIL_BRIDGE_URL:"https://script.google.com/macros/s/fake/exec",GMAIL_BRIDGE_SECRET:"ab".repeat(32),GMAIL_BRIDGE_OWNER:"owner@example.test"};
 try{
  db.prepare("INSERT INTO users(id,email,password_hash,role,status,created_at,updated_at) VALUES(?,?,?,?,?,?,?)").run("owner","owner@example.test","x","SUPER_ADMIN","ACTIVE",1,1);
  db.prepare("INSERT INTO users(id,email,password_hash,role,status,created_at,updated_at) VALUES(?,?,?,?,?,?,?)").run("other","other@example.test","x","SUPER_ADMIN","ACTIVE",1,1);
  let sends=0,requestCount=0;
  const mock=async(url,req)=>{
    requestCount++;
    assert.equal(url,env.GMAIL_BRIDGE_URL);
    assert.equal(req.redirect,"manual");
    const {payload,signature}=JSON.parse(req.body);
    assert.equal(signature,crypto.createHmac("sha256",env.GMAIL_BRIDGE_SECRET).update(payload).digest("hex"));
    const p=JSON.parse(payload);
    assert.match(p.nonce,/^[a-f0-9]{32}$/);
    if(p.action==="ping")return new Response(JSON.stringify({ok:true,mode:"send-only"}));
    assert.equal(p.to,env.GMAIL_BRIDGE_OWNER);sends++;
    return new Response(JSON.stringify({ok:true,deliveryRef:p.nonce}));
  };
  assert.equal((await bridge.status(db,"owner",env)).connected,false);
  assert.equal((await bridge.status(db,"other",env)).configured,false);
  await assert.rejects(bridge.connect(db,"other",env,mock));
  await bridge.connect(db,"owner",env,mock);
  assert.equal((await bridge.send(db,"other",{to:env.GMAIL_BRIDGE_OWNER},env,mock)).ok,false);
  assert.equal((await bridge.send(db,"owner",{to:"other@example.test"},env,mock)).statusCode,400);
  assert.equal((await bridge.send(db,"owner",{to:env.GMAIL_BRIDGE_OWNER,subject:"Test",body:"Hi"},env,mock)).ok,true);
  assert.equal(sends,1);assert.equal(requestCount,2);
  const badRedirect=async()=>new Response(null,{status:302,headers:{Location:"https://example.test/steal"}});
  assert.equal((await bridge.send(db,"owner",{to:env.GMAIL_BRIDGE_OWNER},env,badRedirect)).ok,false);
  await bridge.disconnect(db,"owner");
  assert.equal((await bridge.status(db,"owner",env)).connected,false);
 }finally{db.close();}
});

test("expanded inbox search and approved send enforce admin, exact message, one use, and no automatic send",async()=>{
 const db=openDatabase(":memory:");
 const env={GMAIL_BRIDGE_URL:"https://script.google.com/macros/s/fake/exec",GMAIL_BRIDGE_V2_URL:"https://script.google.com/macros/s/expanded/exec",GMAIL_BRIDGE_SECRET:"ab".repeat(32),GMAIL_BRIDGE_OWNER:"owner@example.test"};
 try{
  db.prepare("INSERT INTO users(id,email,password_hash,role,status,created_at,updated_at) VALUES(?,?,?,?,?,?,?)").run("owner","owner@example.test","x","SUPER_ADMIN","ACTIVE",1,1);
  db.prepare("INSERT INTO users(id,email,password_hash,role,status,created_at,updated_at) VALUES(?,?,?,?,?,?,?)").run("other","other@example.test","x","SUPER_ADMIN","ACTIVE",1,1);
  let sent=0, searches=0;
  const mock=async(url,req)=>{
    const {payload,signature}=JSON.parse(req.body);
    assert.equal(signature,crypto.createHmac("sha256",env.GMAIL_BRIDGE_SECRET).update(payload).digest("hex"));
    const p=JSON.parse(payload);
    if(p.action==="ping")return new Response(JSON.stringify({ok:true,mode:"send-only"}));
    assert.equal(url,env.GMAIL_BRIDGE_V2_URL);
    if(p.action==="search"){searches++;return new Response(JSON.stringify({ok:true,messages:[{id:"m1",subject:"Test",from:"owner@example.test",date:"Today",snippet:"Hi"}]}));}
    assert.equal(p.action,"send-approved");assert.equal(p.to,"recipient@example.test");sent++;
    return new Response(JSON.stringify({ok:true,deliveryRef:p.nonce}));
  };
  await bridge.connect(db,"owner",env,mock);
  assert.equal((await bridge.status(db,"owner",env)).inboxAvailable,true);
  await assert.rejects(bridge.search(db,"other","",5,env,mock));
  assert.equal((await bridge.search(db,"owner","subject:Test",5,env,mock))[0].subject,"Test");
  const p=await bridge.preview(db,"owner",{to:"recipient@example.test",subject:"Test",body:"Private text"},env);
  await assert.rejects(bridge.approvedSend(db,"owner",{...p.message,token:p.token,confirm:false},env,mock));
  await assert.rejects(bridge.approvedSend(db,"owner",{...p.message,body:"Altered",token:p.token,confirm:true},env,mock));
  await assert.rejects(bridge.approvedSend(db,"other",{...p.message,token:p.token,confirm:true},env,mock));
  assert.equal(sent,0);
  assert.equal((await bridge.approvedSend(db,"owner",{...p.message,token:p.token,confirm:true},env,mock)).ok,true);
  await assert.rejects(bridge.approvedSend(db,"owner",{...p.message,token:p.token,confirm:true},env,mock));
  assert.equal(sent,1);assert.equal(searches,1);
 }finally{db.close();}
});
