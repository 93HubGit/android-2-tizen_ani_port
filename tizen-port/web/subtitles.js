// SPDX-License-Identifier: GPL-3.0-only
// Standalone adapter for the extracted Tessel parsers and media-clock poller.
(function(root){
'use strict';
const C=typeof module==='object'&&module.exports?require('./tessel-cues.js'):root.TesselCues;
function clean(text){return String(text||'').replace(/<[^>]*>/g,'').replace(/\{\\[^}]*\}/g,'').replace(/\\N/gi,'\n').slice(0,4000);}
async function readTrack(track,fetcher=fetch,signal){
  const r=await fetcher(track.url,{signal,credentials:'omit',redirect:'error'});
  if(!r.ok)throw Error('Subtitle HTTP '+r.status);
  if(!r.body||!r.body.getReader)throw Error('Streaming subtitle response unavailable');
  const reader=r.body.getReader(), decoder=new TextDecoder();let size=0, body='';
  try{for(;;){const {done,value}=await reader.read();if(done)break;size+=value.byteLength;if(size>2097152)throw Error('Subtitle exceeds 2 MiB');body+=decoder.decode(value,{stream:true});}body+=decoder.decode();}
  finally{await reader.cancel().catch(()=>{});}
  const parse={srt:C.parseSrtCues,vtt:C.parseVttCues,ass:C.parseAssCues,ssa:C.parseAssCues}[track.format];
  if(!parse)throw Error('Unsupported subtitle format');
  const cues=parse(body).filter(c=>Number.isFinite(c.start)&&Number.isFinite(c.end)).sort((a,b)=>a.start-b.start);
  if(!cues.length)throw Error('No readable subtitle cues');
  return cues;
}
class Subtitles{
  constructor({paint,time,status}){Object.assign(this,{paint,time,status});this.serial=0;this.cues=[];this.mode='off';}
  clear(){++this.serial;if(this.abort)this.abort.abort();clearInterval(this.timer);this.timer=null;this.cues=[];this.mode='off';this.paint('');}
  native(){this.clear();this.mode='native';this.timer=setInterval(()=>this.tick(),100);}
  nativeCue(duration,text){if(this.mode!=='native')return;const t=this.time();if(!Number.isFinite(t))return;this.cues=[{start:t,end:t+Math.max(0,Number(duration)||0)/1000,text}];this.tick();}
  seek(){if(this.mode==='native')this.cues=[];this.paint('');}
  tick(){const t=this.time();if(!Number.isFinite(t)){this.paint('');return;}this.paint(C.activeCues(this.cues,t).map(c=>clean(c.text)).join('\n'));}
  async external(track){this.clear();this.mode='external';const token=this.serial, ac=this.abort=new AbortController();const timer=setTimeout(()=>ac.abort(),15000);
    try{const cues=await readTrack(track,fetch,ac.signal);if(token!==this.serial)return;this.cues=cues;this.tick();this.timer=setInterval(()=>this.tick(),100);}
    catch(e){if(token===this.serial){this.clear();this.status('Subtitle failed: '+e.message);}}
    finally{clearTimeout(timer);}
  }
}
const api={Subtitles,readTrack,clean};if(typeof module==='object'&&module.exports)module.exports=api;else root.PortSubtitles=api;
})(typeof window!=='undefined'?window:globalThis);
