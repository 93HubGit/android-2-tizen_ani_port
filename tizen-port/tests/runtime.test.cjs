// SPDX-License-Identifier: GPL-3.0-only
const {test}=require('node:test'), assert=require('node:assert/strict');
const {CatalogueSession,loadCatalogue}=require('../web/provider.js'), Player=require('../web/player.js');
const fixture=()=>({version:1,name:'Authorised catalogue',titles:[{id:'a',title:'Example anime',episodes:[{id:'1',number:1,title:'First',category:'sub',sources:[{id:'s',label:'Server A',url:'https://example.org/video.m3u8',container:'hls'},{id:'b',label:'Server B',url:'https://example.org/video.mp4',container:'mp4'}]}]}]});
test('Anilife contract: search, detail, episodes, sources and server selection',async()=>{const s=new CatalogueSession(fixture());assert.equal((await s.call('getInfo')).name,'Authorised catalogue');const {items}=await s.call('search',['example',1]);assert.equal(items.length,1);assert.equal((await s.call('getDetail',[items[0].url])).title,'Example anime');const episodes=await s.call('getEpisodes',[items[0].url,{category:'sub'}]);const streams=await s.call('getVideoSources',[episodes[0].url,{category:'sub'}]);assert.equal(streams.length,2);assert.equal(streams[1].container,'mp4');assert.deepEqual(await s.call('getEpisodes',['a',{category:'dub'}]),[]);});
test('closed session, unknown locator and unsupported method fail',async()=>{let s=new CatalogueSession(fixture());await assert.rejects(s.call('getVideoSources',['["a","bad"]']),/Unknown episode/);await assert.rejects(s.call('getSettings'),/unavailable/);s.close();await assert.rejects(s.call('search',['']),/closed/);});
test('reject executable schemes, plaintext and credentials',()=>{for(const u of ['javascript:alert(1)','http://example.org/a','https://a:b@example.org/a','test.mp4']){const f=fixture();f.titles[0].episodes[0].sources[0].url=u;assert.throws(()=>new CatalogueSession(f));}});
test('reject transport requiring privileged header or DRM capabilities',()=>{for(const extra of [{headers:{Cookie:'secret'}},{drm:{type:'widevine'}},{subtitles:[{url:'https://example.org/s.vtt'}]}]){const f=fixture();Object.assign(f.titles[0].episodes[0].sources[0],extra);assert.throws(()=>new CatalogueSession(f),/Typed transport/);}});
test('remote JSON adapter fetches without credentials and rejects failures',async()=>{const s=await loadCatalogue('https://example.org/catalogue.json',async(u,opts)=>{assert.equal(opts.credentials,'omit');assert.equal(opts.redirect,'error');return new Response(JSON.stringify(fixture()));});assert.equal((await s.call('search',['',1])).items.length,1);await assert.rejects(loadCatalogue('https://example.org/catalogue.json',async()=>new Response('error',{status:403})),/403/);});
test('AVPlay adapter invokes native prepare/play, pause, seek and close',async()=>{const calls=[];const native={open:u=>calls.push(['open',u]),setListener:()=>{},setDisplayRect:()=>{},setDisplayMethod:()=>{},prepareAsync:ok=>ok(),play:()=>calls.push('play'),pause:()=>calls.push('pause'),getState:()=> 'PLAYING',getCurrentTime:()=>10000,getDuration:()=>60000,seekTo:v=>calls.push(v),stop:()=>calls.push('stop'),close:()=>calls.push('close')};const video={pause(){},removeAttribute(){},load(){}};const p=new Player({native,video,object:{},status:()=>{},rect:()=>[0,0,1920,1080]});await p.open({url:'https://example.org/video.m3u8'});p.toggle();p.seek(10);p.close();assert.deepEqual(calls,[['open','https://example.org/video.m3u8'],'play','pause',20000,'stop','close']);});

test('HTML5 seeking preserves play intent, clamps range and resumes after seek pause',async()=>{
const v={duration:60,currentTime:20,paused:true,ended:false,seeking:false,playCalls:0,pause(){this.paused=true;},play(){this.paused=false;this.ended=false;this.playCalls++;return Promise.resolve();},removeAttribute(){},load(){}};
const p=new Player({video:v,object:{},status:()=>{},rect:()=>[]});await p.open({url:'test.mp4'});
p.seek(10);assert.equal(v.currentTime,30);assert.equal(v.paused,false);p.seek(-10);assert.equal(v.currentTime,20);
v.paused=true;p.seek(10);assert.equal(v.paused,false);
p.toggle();assert.equal(v.paused,true);p.seek(-10);assert.equal(v.paused,true);
v.currentTime=60;v.ended=true;p.seek(-10);assert.equal(v.currentTime,50);assert.equal(v.paused,false);
p.seek(99);assert.equal(v.currentTime,60);
});
test('HTML5 asynchronous seek resumes only if still playing',async()=>{
let listener;const v={duration:60,currentTime:20,paused:true,ended:false,seeking:true,addEventListener(n,fn){if(n==='seeked')listener=fn;},pause(){this.paused=true;},play(){this.paused=false;return Promise.resolve();},removeAttribute(){},load(){}};
const p=new Player({video:v,object:{},status:()=>{},rect:()=>[]});await p.open({url:'test.mp4'});p.seek(10);v.paused=true;listener();assert.equal(v.paused,false);p.seek(-10);p.toggle();listener();assert.equal(v.paused,true);
});
