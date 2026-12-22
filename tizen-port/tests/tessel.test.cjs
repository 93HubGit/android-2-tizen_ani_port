// SPDX-License-Identifier: GPL-3.0-only
const {test}=require('node:test'),assert=require('node:assert/strict');
const C=require('../web/tessel-cues.js'), S=require('../web/subtitles.js'), P=require('../web/player.js');
const {CatalogueSession}=require('../web/provider.js');
const fs=require('node:fs');
test('Tessel VTT/SRT timecodes, overlaps, boundary and seek backwards',()=>{
  const cues=C.parseVttCues(fs.readFileSync(__dirname+'/../web/test.vtt','utf8'));
  assert.equal(C.activeCues(cues,7).length,2);
  assert.equal(C.activeCues(cues,8).length,2);
  assert.equal(C.activeCues(cues,59).length,0);
  assert.equal(C.activeCues(cues,1)[0].text,'Subtitle diagnostics: beginning');
  assert.equal(C.parseSrtCues('1\n00:00:01,50 --> 00:00:03,000\nhello')[0].start,1.5);
});
test('Tessel ASS event parsing falls back to safe plain text',()=>{
  let a=C.parseAssCues('[Events]\nFormat: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text\nDialogue: 0,0:00:01.00,0:00:03.00,Default,,0,0,0,,{\\b1}hello, world\\Nnext');
  assert.equal(a[0].text,'hello, world\nnext');assert.equal(a[0].start,1);
});
test('native track inventory handles SUBTITLE and firmware JSON casing',()=>{
  const a=C.nativeTracks({getCurrentStreamInfo:()=>[{type:'AUDIO',index:2}],getTotalTrackInfo:()=>[{type:'AUDIO',index:2,extra_info:'{"Language":"eng","Codec":"AAC"}'},{type:'SUBTITLE',index:5,extra_info:'{}'}]});
  assert.equal(a[0].active,true);assert.equal(a[0].label,'eng · AAC');assert.equal(a[1].type,'TEXT');
  assert.equal(C.nativeSeekTarget({getCurrentTime:()=>59000,getDuration:()=>60000},10000),59000);
});
test('external cues fetched without credentials and invalid response rejected',async()=>{
  const track={url:'https://example.org/s.vtt',format:'vtt'};
  let cues=await S.readTrack(track,async(u,o)=>{assert.equal(o.credentials,'omit');assert.equal(o.redirect,'error');return new Response('WEBVTT\n\n00:00.000 --> 00:05.000\nhello');});
  assert.equal(cues[0].text,'hello');
  await assert.rejects(S.readTrack(track,async()=>new Response('bad')),/No readable/);
});
test('native subtitle clock pauses naturally; seek and off clear old cue',()=>{
  let t=3,paint='';let s=new S.Subtitles({time:()=>t,paint:v=>paint=v,status:()=>{}});
  try{s.native();s.nativeCue(2000,'<b>hello</b>');assert.equal(paint,'hello');s.tick();assert.equal(paint,'hello');t=5;s.tick();assert.equal(paint,'');s.nativeCue(5000,'old');s.seek();s.tick();assert.equal(paint,'');}finally{s.clear();}
});
test('catalogue validates external subtitle transport',()=>{
  const fixture=subtitle=>({version:1,name:'test',titles:[{id:'a',title:'a',episodes:[{id:'1',number:1,title:'e',category:'sub',sources:[{id:'s',label:'s',url:'https://example.org/v.mp4',container:'mp4',subtitles:[subtitle]}]}]}]});
  const good={label:'English',format:'vtt',url:'https://example.org/s.vtt'};
  assert.equal(new CatalogueSession(fixture(good)).data.titles[0].episodes[0].sources[0].subtitles[0].format,'vtt');
  for(const bad of [{...good,url:'http://example.org/s'},{...good,format:'exe'},{...good,headers:{Cookie:'x'}}])assert.throws(()=>new CatalogueSession(fixture(bad)));
});
test('player uses AVPlay track selection and disables native subtitles on off',async()=>{
  const calls=[];const native={open(){},setListener(){},setDisplayRect(){},setDisplayMethod(){},prepareAsync(ok){ok()},play(){},stop(){},close(){},setSilentSubtitle(v){calls.push(v)},setSelectTrack(t,i){calls.push([t,i])},getCurrentTime(){return 1000}};
  const p=new P({native,video:{pause(){},removeAttribute(){},load(){}},object:{},status:()=>{},rect:()=>[]});
  try{await p.open({url:'https://example.org/v.mp4'});p.selectAudio(1);p.selectSubtitle('native:2');p.selectSubtitle('off');assert.deepEqual(calls,[true,['AUDIO',1],true,false,['TEXT',2],true]);}finally{p.close();}
});
