// SPDX-License-Identifier: GPL-3.0-only
// Browser integration QA: exercises the actual unpacked WGT in Chrome.
// Samsung firmware and AVPlay are NOT emulated by this suite.
const {chromium}=require('playwright');
const assert=require('node:assert/strict');
const fs=require('node:fs'), path=require('node:path'), http=require('node:http');
const root=path.resolve(process.argv[2]||''), out=path.resolve(process.argv[3]||'qa-results');
assert.ok(fs.existsSync(path.join(root,'test.mp4')),'Pass an extracted WGT directory');
fs.mkdirSync(out,{recursive:true});
const mime={'.html':'text/html; charset=utf-8','.js':'application/javascript','.mp4':'video/mp4','.vtt':'text/vtt; charset=utf-8','.png':'image/png'};
const server=http.createServer((req,res)=>{
  const name=decodeURIComponent(new URL(req.url,'http://localhost').pathname);
  // The SDK injects this script on real TVs. Browser suite explicitly does not simulate AVPlay.
  if(name==='/\$WEBAPIS/webapis/webapis.js'){res.writeHead(200,{'Content-Type':'application/javascript'});return res.end('// Browser-only QA');}
  const file=path.resolve(root,'.'+(name==='/'?'/index.html':name));
  if(!file.startsWith(root+path.sep)||!fs.existsSync(file)||!fs.statSync(file).isFile()){res.writeHead(404);return res.end();}
  const size=fs.statSync(file).size;
  const head={'Content-Type':mime[path.extname(file)]||'application/octet-stream','Accept-Ranges':'bytes','Cache-Control':'no-store'};
  const match=/^bytes=(\d+)-(\d*)$/.exec(req.headers.range||'');
  if(match){const start=Number(match[1]),end=Math.min(size-1,match[2]?Number(match[2]):size-1);if(start>end){res.writeHead(416,{'Content-Range':'bytes */'+size});return res.end();}res.writeHead(206,{...head,'Content-Range':'bytes '+start+'-'+end+'/'+size,'Content-Length':end-start+1});return fs.createReadStream(file,{start,end}).pipe(res);}
  res.writeHead(200,{...head,'Content-Length':size});fs.createReadStream(file).pipe(res);
});
const results=[], pageErrors=[];
let browser,context,page;
async function step(name,fn){const start=Date.now();try{await fn();results.push({name,status:'passed',ms:Date.now()-start});console.log('PASS '+name);}catch(e){results.push({name,status:'failed',ms:Date.now()-start,error:String(e.stack||e)});throw e;}}
async function focused(id){await page.waitForFunction(id=>document.activeElement.id===id,id);}
async function key(k){await page.keyboard.press(k);if(k==='Enter')await page.waitForTimeout(350);}
async function position(){return page.locator('#video').evaluate(v=>v.currentTime);}
async function openClip(){
  await page.goto(url);
  for(const label of ['Playback diagnostics','H.264 / AAC test','Bundled test clip']){
    const button=page.locator('#items button').filter({hasText:label}).first();
    await button.waitFor({state:'visible'});await button.focus();await key('Enter');
  }
  await page.waitForFunction(()=>{const v=document.getElementById('video');return !v.paused&&v.readyState>=2&&v.currentTime>0.05;});
  await focused('play');
}
async function assertSeek(delta,playing){
  const before=await position();
  await page.evaluate(()=>{window.qaSeeks=[];const v=document.getElementById('video');v.onseeking=()=>window.qaSeeks.push(v.currentTime);});
  await key('Enter');
  const target=before+delta;
  await page.waitForFunction(({target,playing})=>{const v=document.getElementById('video');return !v.seeking&&v.paused!==playing&&Math.abs(v.currentTime-target)<1.3;},{target,playing},{timeout:8000});
  const actual=await position(), seeks=await page.evaluate(()=>window.qaSeeks);
  assert.ok(Math.abs(actual-target)<1.5,JSON.stringify({before,delta,target,actual,seeks}));
  assert.equal(seeks.length,1,'Expected one actual seeking event: '+JSON.stringify(seeks));
  console.log(JSON.stringify({before,delta,target,actual,seeks}));
}
let url;
(async()=>{
 try{
  await new Promise(resolve=>server.listen(0,'127.0.0.1',resolve));url='http://127.0.0.1:'+server.address().port;
  const channel=process.env.QA_BROWSER_CHANNEL||'chrome';
  browser=await chromium.launch({channel,headless:true,args:['--autoplay-policy=no-user-gesture-required']});
  context=await browser.newContext({viewport:{width:1920,height:1080}});
  await context.tracing.start({screenshots:true,snapshots:true,sources:true});
  page=await context.newPage();page.setDefaultTimeout(10000);page.on('pageerror',e=>pageErrors.push(String(e)));
  await step('WGT starts and diagnostic H264/AAC actually plays',openClip);
  await step('Playing from ~5 seconds: +10 seeks once and resumes',async()=>{
    await key('ArrowRight');await focused('rewind');await key('ArrowRight');await focused('forward');
    await page.waitForFunction(()=>document.getElementById('video').currentTime>=5);
    await assertSeek(10,true);
  });
  await step('Pause, rewind ten seconds and stay paused',async()=>{
    await key('ArrowLeft');await key('ArrowLeft');await focused('play');await key('Enter');
    await page.waitForFunction(()=>document.getElementById('video').paused);
    await key('ArrowRight');await focused('rewind');await assertSeek(-10,false);
  });
  await step('CC English renders a real VTT cue and focus can leave it',async()=>{
    await key('ArrowRight');await focused('forward');await key('ArrowRight');await focused('subtitleTrack');
    await key('Enter');await page.waitForFunction(()=>document.getElementById('subtitleOverlay').textContent.includes('Cue two'));
    await key('ArrowRight');await focused('back');await key('ArrowLeft');await focused('subtitleTrack');
    await page.screenshot({path:path.join(out,'subtitles.png')});
  });
  await step('Seek with CC enabled updates cue while paused',async()=>{
    await key('ArrowLeft');await focused('forward');await assertSeek(10,false);
    // Target should be approximately fifteen seconds; tolerate boundary overlap until we explicitly seek past it.
    const t=await position();assert.ok(t>14&&t<18);
    if(t>=15)await page.waitForFunction(()=>document.getElementById('subtitleOverlay').textContent.includes('Cue four'));
    else await page.waitForFunction(()=>document.getElementById('subtitleOverlay').textContent.includes('Cue three'));
  });
  await step('CC off clears the overlay and keyboard focus remains navigable',async()=>{
    await key('ArrowRight');await focused('subtitleTrack');await key('Enter');
    await page.waitForFunction(()=>document.getElementById('subtitleOverlay').textContent==='');
    await key('ArrowRight');await focused('back');await key('Enter');
    await page.locator('#items button').filter({hasText:'Bundled test clip'}).waitFor({state:'visible'});
    assert.ok(await page.locator('#video').evaluate(v=>v.paused));
  });
  await step('Fresh playback, immediate +10 from near the beginning',async()=>{
    await openClip();await key('ArrowRight');await key('ArrowRight');await focused('forward');
    assert.ok(await position()<3,'Initial seek must begin near zero');
    await assertSeek(10,true);await page.screenshot({path:path.join(out,'seek.png')});
  });
  await step('No uncaught browser errors',async()=>assert.deepEqual(pageErrors,[]));
 }catch(e){process.exitCode=1;console.error(e);if(page)await page.screenshot({path:path.join(out,'failure.png')}).catch(()=>{});}
 finally{
   if(context)await context.tracing.stop({path:path.join(out,'trace.zip')}).catch(()=>{});
   if(browser)await browser.close().catch(()=>{});
   fs.writeFileSync(path.join(out,'report.json'),JSON.stringify({engine:'Chromium/Chrome, real HTML5 playback; no Tizen firmware',results,pageErrors},null,2));
   server.close();
 }
})();
