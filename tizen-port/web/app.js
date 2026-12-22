// SPDX-License-Identifier: GPL-3.0-only
(function(){
'use strict';
const $=id=>document.getElementById(id), status=s=>$('status').textContent=s;
const demo={version:1,name:'Built-in diagnostics',titles:[{id:'test',title:'Playback diagnostics',description:'Original generated test pattern.',episodes:[{id:'1',number:1,title:'H.264 / AAC test',category:'sub',sources:[{id:'local',label:'Bundled test clip',url:'test.mp4',container:'mp4',subtitles:[{label:'English diagnostic',format:'vtt',url:'test.vtt'}]}]}]}]};
let session=new PortProvider.CatalogueSession(demo,true), screen='browse', level='titles', title=null, episode=null, page=1, query='', request=0;
const trackControls={
  audio:new PortRemote.TrackCycle({label:'Default audio',key:''},row=>{if(row.index!==undefined)player.selectAudio(row.index);},(row,enabled)=>{$('audioTrack').textContent='Audio: '+row.label;$('audioTrack').disabled=!enabled;},false),
  subtitle:new PortRemote.TrackCycle({label:'Off',key:'off'},row=>player.selectSubtitle(row.key),(row,enabled)=>{$('subtitleTrack').textContent='CC: '+row.label;$('subtitleTrack').disabled=!enabled;})
};
function populateTracks(lists){trackControls.audio.set(lists.audio);trackControls.subtitle.set(lists.subtitle);}
let player=new PortPlayer({native:window.webapis&&webapis.avplay,object:$('native'),video:$('video'),status,paint:text=>{$('subtitleOverlay').textContent=text;},tracks:populateTracks,rect:()=>{let r=$('frame').getBoundingClientRect();return [Math.round(r.left*1920/innerWidth),Math.round(r.top*1080/innerHeight),Math.round(r.width*1920/innerWidth),Math.round(r.height*1080/innerHeight)];}});
function focus(e){if(e){e.focus();e.scrollIntoView({block:'nearest'});}}
function show(s){if(screen==='watch'&&s!=='watch')player.close();screen=s;['browse','configure','watch'].forEach(x=>$(x).hidden=x!==s);}
function buttons(rows,click,label){$('items').textContent='';rows.forEach(r=>{let b=document.createElement('button');b.textContent=label?label(r):r.title;b.onclick=()=>click(r);$('items').appendChild(b);});focus($('items').firstElementChild||$('home'));}
async function run(task){const n=++request;try{await task(()=>n===request);}catch(e){if(n===request)status(e.message);}}
function library(p=1){show('browse');level='titles';page=p;$('heading').textContent='Library';$('searchForm').hidden=false;$('language').hidden=true;$('more').hidden=true;run(async current=>{let r=await session.call('search',[query,page]);if(!current())return;buttons(r.items,openTitle);$('more').hidden=!r.hasMore;status(r.items.length?session.data.name:'No matching titles.');});}
function openTitle(t){title=t;show('browse');level='episodes';$('heading').textContent=t.title;$('searchForm').hidden=true;$('language').hidden=false;$('more').hidden=true;run(async current=>{const rows=await session.call('getEpisodes',[t.url,{category:$('category').value}]);if(!current())return;buttons(rows,openEpisode,e=>e.number+' · '+e.title);status(rows.length?'Choose an episode':'No episodes for this audio category.');});}
function openEpisode(e){episode=e;show('browse');level='servers';$('heading').textContent=e.title+' · Servers';$('language').hidden=true;run(async current=>{const rows=await session.call('getVideoSources',[e.url,{category:$('category').value}]);if(!current())return;buttons(rows,s=>{show('watch');$('now').textContent=e.title+' / '+s.label;focus($('play'));player.open(s).catch(()=>{});},s=>s.label+' · '+s.container.toUpperCase());status(rows.length?'Select a playback server':'No supported sources.');});}
function back(){++request;if(screen==='watch'){openEpisode(episode);return;}if(screen==='configure'){library();return;}if(level==='servers'){openTitle(title);return;}if(level==='episodes'){library(page);return;}focus($('exit'));}
$('home').onclick=()=>library();$('settings').onclick=()=>{++request;show('configure');focus($('endpoint'));};$('exit').onclick=()=>{++request;player.close();if(window.tizen)tizen.application.getCurrentApplication().exit();};
$('searchForm').onsubmit=e=>{e.preventDefault();query=$('query').value.trim();library();};$('more').onclick=()=>library(page+1);$('category').onchange=()=>openTitle(title);
$('importForm').onsubmit=e=>{e.preventDefault();status('Loading catalogue…');run(async current=>{const next=await PortProvider.loadCatalogue($('endpoint').value);if(!current()){next.close();return;}session.close();session=next;query='';library();});};
$('demo').onclick=()=>{session.close();session=new PortProvider.CatalogueSession(demo,true);query='';library();};
const watchActions=new PortRemote.RemoteActions({play:()=>player.toggle(),rewind:()=>player.seek(-10),forward:()=>player.seek(10),back:back,audioTrack:()=>trackControls.audio.next(),subtitleTrack:()=>trackControls.subtitle.next()});
const watchIds=['play','rewind','forward','back','audioTrack','subtitleTrack'];
watchIds.forEach(id=>{$(id).onclick=()=>watchActions.click(id);});
function watchKey(e){if(screen!=='watch')return false;const k=e.keyCode;let id=k===10252?'play':k===412?'rewind':k===417?'forward':k===413?'back':k===13&&watchIds.includes(document.activeElement.id)?document.activeElement.id:null;if(!id||$(id).disabled)return false;return watchActions.key(e,id);}
document.addEventListener('keyup',e=>{watchKey(e);watchActions.release(e);},true);
window.addEventListener('blur',()=>watchActions.reset());
try{if(window.tizen)tizen.tvinputdevice.registerKeyBatch(['MediaPlayPause','MediaStop','MediaRewind','MediaFastForward']);}catch(_){}
document.addEventListener('keydown',e=>{const k=e.keyCode;if(watchKey(e))return;if(k===10009||k===27){e.preventDefault();back();return;}if(![37,38,39,40].includes(k))return;if(['INPUT','SELECT'].includes(document.activeElement.tagName)&&[37,39].includes(k))return;
e.preventDefault();if(screen==='watch'&&[37,39].includes(k)&&watchIds.includes(document.activeElement.id)){const order=['play','rewind','forward','audioTrack','subtitleTrack','back'].map($).filter(e=>!e.disabled);focus(PortRemote.nextControl(order,document.activeElement,k===39?1:-1));return;}let els=Array.from(document.querySelectorAll('button,input,select')).filter(el=>el.getClientRects().length&&!el.disabled), from=document.activeElement;if(!els.includes(from)){focus(els[0]);return;}const center=el=>{const r=el.getBoundingClientRect();return [r.left+r.width/2,r.top+r.height/2];}, a=center(from), dx=k===37?-1:k===39?1:0,dy=k===38?-1:k===40?1:0;let best=null,score=Infinity;els.forEach(el=>{if(el===from)return;const b=center(el),f=dx*(b[0]-a[0])+dy*(b[1]-a[1]),c=Math.abs(dy*(b[0]-a[0])-dx*(b[1]-a[1]));if(f>2&&f+3*c<score){score=f+3*c;best=el;}});focus(best);});
document.addEventListener('visibilitychange',()=>{if(document.hidden&&screen==='watch'){player.close();status('Playback stopped when app left foreground.');}});
setInterval(()=>{if(screen==='watch'){const t=player.time();$('clock').textContent=Number.isFinite(t)?Math.floor(t/60)+':'+String(Math.floor(t%60)).padStart(2,'0'): '—';}},200);
library();
})();
