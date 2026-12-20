"use strict";
const {test}=require("node:test");
const assert=require("node:assert/strict");
const {openDatabase}=require("../db");
const gmail=require("../adapters/gmail");
test("Google OAuth state is one-time, owner-scoped, refresh token encrypted and MIME sent to fixed Gmail endpoint",async()=>{
  const db=openDatabase(":memory:");
  try {
    for(const id of ["a","b"])db.prepare("INSERT INTO users(id,email,password_hash,created_at,updated_at) VALUES(?,?,?,?,?)").run(id,id+"@example.test","unused",1,1);
    const env={GMAIL_OAUTH_CLIENT_ID:"client",GMAIL_OAUTH_CLIENT_SECRET:"test-only",AIFLOW_CREDENTIAL_ENCRYPTION_KEY:"ab".repeat(32),AIFLOW_PUBLIC_URL:"https://example.test"};
    const url=new URL(await gmail.begin(db,"a",env));
    assert.equal(url.searchParams.get("scope"),gmail.SCOPE);assert.equal(url.searchParams.get("code_challenge_method"),"S256");
    const state=url.searchParams.get("state");
    let refresh=false, delivered=false;
    const mock=async(u,req)=>{
      if(u==="https://oauth2.googleapis.com/token"){
        if(req.body.get("grant_type")==="authorization_code")return new Response(JSON.stringify({refresh_token:"REFRESH_TEST_SECRET",scope:gmail.SCOPE}));
        assert.equal(req.body.get("refresh_token"),"REFRESH_TEST_SECRET");refresh=true;
        return new Response(JSON.stringify({access_token:"ACCESS_TEST_SECRET",scope:gmail.SCOPE}));
      }
      assert.equal(u,"https://gmail.googleapis.com/gmail/v1/users/me/messages/send");
      assert.equal(req.headers.Authorization,"Bearer ACCESS_TEST_SECRET");
      const mime=Buffer.from(JSON.parse(req.body).raw,"base64url").toString();
      assert.match(mime,/To: a@example.test/);delivered=true;
      return new Response(JSON.stringify({id:"test-message"}));
    };
    await gmail.finish(db,state,"test-code",env,mock);
    await assert.rejects(gmail.finish(db,state,"test-code",env,mock),/Invalid or expired/);
    assert.ok((await gmail.status(db,"a",env)).connected);
    assert.equal((await gmail.status(db,"b",env)).connected,false);
    assert.doesNotMatch(db.prepare("SELECT refresh_encrypted FROM gmail_credentials WHERE user_id='a'").get().refresh_encrypted,/REFRESH_TEST_SECRET/);
    assert.equal((await gmail.send(db,"b",{to:"a@example.test"},env,mock)).ok,false);
    assert.equal((await gmail.send(db,"a",{to:"a@example.test\r\nBcc: bad@example.test"},env,mock)).statusCode,400);
    const res=await gmail.send(db,"a",{to:"a@example.test",subject:"Test",body:"Hello"},env,mock);
    assert.equal(res.ok,true);assert.ok(refresh&&delivered);
  } finally{db.close();}
});
