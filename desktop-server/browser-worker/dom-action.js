// This function is serialized by chrome.scripting into the active tab's
// isolated world. It has no access to the extension's pairing token.
function performBrowserStep(expectedOrigin,step,operation,localValue,expectedFingerprint){
  const fail=message=>({ok:false,message});
  if(location.origin!==expectedOrigin||location.protocol!=="https:")return fail("Open the exact task website in your active tab.");
  let matches;
  try{matches=[...document.querySelectorAll(step.selector)];}catch{return fail("Invalid CSS selector.");}
  if(matches.length!==1)return fail("Expected exactly one matching element; found "+matches.length+".");
  const el=matches[0];
  const rect=el.getBoundingClientRect(),style=getComputedStyle(el);
  if(rect.width<=0||rect.height<=0||style.visibility!=="visible"||style.display==="none"||el.closest("[hidden],[inert],[aria-hidden=true]")||style.opacity==="0")return fail("Target must be visible and enabled.");
  if(el.disabled||el.getAttribute("aria-disabled")==="true")return fail("Target is disabled.");
  const tag=el.tagName.toLowerCase(),type=(el.getAttribute("type")||"").toLowerCase();
  const label=(el.getAttribute("aria-label")||el.labels?.[0]?.innerText||el.getAttribute("placeholder")||el.innerText||el.getAttribute("name")||tag).trim().slice(0,120);
  const sensitive=type==="password"||/password|passcode|otp|secret|token|credit.card|cvv|pin\b/i.test(label+" "+step.selector);
  const href=tag==="a"?el.href||"":"";
  const form=el.form||el.closest("form");
  const formAction=form?(el.getAttribute("formaction")?new URL(el.getAttribute("formaction"),location.href).href:form.action):"";
  const method=form?(el.getAttribute("formmethod")||form.method||"get").toUpperCase():"";
  const fp=JSON.stringify([location.href,tag,type,label,href,formAction,method,step.selector]);
  if(operation==="review")return {ok:true,label,tag,type,sensitive,href,formAction,method,origin:location.origin,fingerprint:fp};
  if(fp!==expectedFingerprint)return fail("The target or page changed. Review the step again.");
  if(step.action==="wait")return {ok:true};
  if(step.action==="extract"){
    if(sensitive||["input","textarea","select","option","script","style"].includes(tag)||el.isContentEditable)return fail("Credentials and editable fields cannot be extracted.");
    return {ok:true,output:String(el.innerText||"").trim().slice(0,2000)};
  }
  if(step.action==="fill"||step.action==="select"){
    if(step.action==="select"&&tag!=="select")return fail("Select action requires a select element.");
    if(step.action==="fill"&&!(tag==="textarea"||tag==="input"&&!["file","hidden","checkbox","radio","button","submit","reset","image","range","color"].includes(type)))return fail("Fill action requires a visible standard input or textarea.");
    if(el.readOnly)return fail("Target is read-only.");
    if(sensitive&&step.value!==undefined)return fail("Sensitive fields must use local input, not a workflow value.");
    const value=String(localValue??"");
    if(value.length>4000)return fail("Input exceeds 4000 characters.");
    if(tag==="select"&&![...el.options].some(o=>o.value===value&&!o.disabled))return fail("No enabled matching option value.");
    const proto=tag==="input"?HTMLInputElement.prototype:tag==="textarea"?HTMLTextAreaElement.prototype:HTMLSelectElement.prototype;
    const setter=Object.getOwnPropertyDescriptor(proto,"value")?.set;
    if(!setter)return fail("Target has no supported value setter.");
    setter.call(el,value);el.dispatchEvent(new Event("input",{bubbles:true}));el.dispatchEvent(new Event("change",{bubbles:true}));
    return {ok:true};
  }
  if(step.action==="click"||step.action==="submit"){
    const clickable=tag==="button"||tag==="a"||tag==="input"&&["button","submit","checkbox","radio"].includes(type)||el.getAttribute("role")==="button";
    if(!clickable)return fail("Choose a visible button, link or input control.");
    if(step.action==="submit"&&!(tag==="button"&&(type==="submit"||!type)||tag==="input"&&type==="submit"))return fail("Submit requires a submit button.");
    for(const target of [href,formAction])if(target){try{if(new URL(target,location.href).origin!==expectedOrigin)return fail("Cross-origin navigation/submission must be performed manually.");}catch{return fail("Invalid action destination.");}}
    if(href&&el.target&&el.target!=="_self")return fail("Open links targeting other tabs manually.");
    el.click();return {ok:true};
  }
  return fail("Unsupported action.");
}
if(typeof module!=="undefined")module.exports={performBrowserStep};
