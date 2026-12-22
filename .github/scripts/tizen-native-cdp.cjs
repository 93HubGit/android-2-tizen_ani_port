// SPDX-License-Identifier: GPL-3.0-only
// Run against the installed app via an SDB-forwarded Samsung Web Inspector.
// Never launch a desktop browser or replace Tizen APIs with mocks.
const assert=require('node:assert/strict'),fs=require('node:fs');
const port=Number(process.argv[2]), out=process.argv[3]||'native-results/runtime.json';
assert.ok(Number.isInteger(port)&&port>0&&port<65536);
const delay=ms=>new Promise(r=>setTimeout(r,ms));
const results=[];let socket,sequence=0;const pending=new Map();
async function retry(fn,ms=15000){
  const end=Date.now()+ms; let last;
  do{try{const value=await fn();if(value)return value;}catch(e){last=e;}await delay(200);}while(Date.now()<end);
  throw new Error('Timed out: '+(last||fn));
}
function send(method,params={}){
  const id=++sequence;return new Promise((resolve,reject)=>{
    const timer=setTimeout(()=>{pending.delete(id);reject(new Error('CDP timeout: '+method));},10000);
    pending.set(id,{resolve,reject,timer});socket.send(JSON.stringify({id,method,params}));
  });
}
async function evaluate(expression){
  const response=await send('Runtime.evaluate',{expression,returnByValue:true,awaitPromise:true});
  if(response.exceptionDetails)throw new Error(JSON.stringify(response.exceptionDetails));
  return response.result?.value;
}
async function key(key,code){
  for(const type of ['rawKeyDown','keyUp'])
    await send('Input.dispatchKeyEvent',{type,key,code:key,windowsVirtualKeyCode:code,nativeVirtualKeyCode:code});
  await delay(250);
}
async function step(name,fn){
  const start=Date.now();try{await fn();results.push({name,status:'passed',ms:Date.now()-start});console.log('PASS '+name);}
  catch(e){results.push({name,status:'failed',error:String(e.stack||e)});throw e;}
}
const focus=id=>retry(()=>evaluate('document.activeElement.id==='+JSON.stringify(id)));
async function openClip(){
  for(const label of ['Playback diagnostics','H.264 / AAC test','Bundled test clip']){
    await retry(()=>evaluate('(()=>{const b=[...document.querySelectorAll("#items button")].find(b=>b.textContent.includes('+JSON.stringify(label)+'));if(!b)return false;b.focus();return true;})()'));
    await key('Enter',13);
  }
  await retry(()=>evaluate('(()=>{const v=document.getElementById("video");return v&&!v.paused&&v.readyState>=2&&v.currentTime>0.05})()'));
  await focus('play');
}
async function seek(delta,playing){
  const before=await evaluate('document.getElementById("video").currentTime');
  await evaluate('window.qaSeeks=[];document.getElementById("video").addEventListener("seeking",()=>window.qaSeeks.push(document.getElementById("video").currentTime));true');
  await key('Enter',13);
  const target=before+delta;
  await retry(()=>evaluate('(()=>{const v=document.getElementById("video");return !v.seeking&&v.paused!=='+playing+'&&Math.abs(v.currentTime-'+target+')<1.5})()'),8000);
  const actual=await evaluate('document.getElementById("video").currentTime');
  assert.ok(Math.abs(actual-target)<1.6,JSON.stringify({before,target,actual}));
  const seeks=await evaluate('window.qaSeeks');assert.equal(seeks.length,1,JSON.stringify(seeks));console.log(JSON.stringify({before,delta,target,actual,seeks}));
}
(async()=>{
 try{
  const target=await retry(async()=>{
    const response=await fetch('http://127.0.0.1:'+port+'/json/list');
    if(!response.ok)return null;
    const list=await response.json();
    return list.find(x=>x.webSocketDebuggerUrl&&/anilife/i.test(x.title||''))||list.find(x=>x.type==='page'&&x.webSocketDebuggerUrl&&/index\.html/.test(x.url||''));
  },30000);
  const url=new URL(target.webSocketDebuggerUrl);url.hostname='127.0.0.1';url.port=String(port);
  socket=new WebSocket(url);socket.addEventListener('message',({data})=>{const m=JSON.parse(data);const p=pending.get(m.id);if(p){clearTimeout(p.timer);pending.delete(m.id);m.error?p.reject(new Error(JSON.stringify(m.error))):p.resolve(m.result);}});
  await new Promise((resolve,reject)=>{socket.addEventListener('open',resolve,{once:true});socket.addEventListener('error',reject,{once:true});});
  await step('Installed application exposes real Tizen API',async()=>{
    const identity=await evaluate('({title:document.title,url:location.href,tizen:typeof window.tizen,webapis:typeof window.webapis})');
    console.log(JSON.stringify(identity));assert.match(identity.title,/Anilife/i);assert.equal(identity.tizen,'object');
  });
  await step('Bundled clip plays in installed Tizen app',openClip);
  await step('Playing near zero: plus ten seeks once and resumes',async()=>{
    await key('ArrowRight',39);await focus('rewind');await key('ArrowRight',39);await focus('forward');
    assert.ok(await evaluate('document.getElementById("video").currentTime')<3);await seek(10,true);
  });
  await step('Pause, rewind, preserve pause state',async()=>{
    await key('ArrowLeft',37);await key('ArrowLeft',37);await focus('play');await key('Enter',13);
    await retry(()=>evaluate('document.getElementById("video").paused'));
    await key('ArrowRight',39);await focus('rewind');await seek(-10,false);
  });
  await step('English subtitle choice does not trap focus',async()=>{
    await key('ArrowRight',39);await focus('forward');await key('ArrowRight',39);await focus('subtitleTrack');await key('Enter',13);
    await key('ArrowRight',39);await focus('back');await key('ArrowLeft',37);await focus('subtitleTrack');await key('Enter',13);
    await retry(()=>evaluate('document.getElementById("subtitleOverlay").textContent===""'));
  });
 }catch(e){console.error(e);process.exitCode=1;}
 finally{if(socket)socket.close();fs.writeFileSync(out,JSON.stringify({engine:'Samsung Tizen Web Inspector over SDB',results},null,2));}
})();
