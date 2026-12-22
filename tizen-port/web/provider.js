// SPDX-License-Identifier: GPL-3.0-only
// Unofficial Tizen adaptation of the Anilife SourceSession anime contract.
(function (root) {
  'use strict';
  const fail = message => { throw new Error(message); };
  const text = (v, max=512) => typeof v === 'string' && v.length > 0 && v.length <= max && !/[\x00-\x1f]/.test(v) ? v : fail('Invalid text');
  function list(v, max) { if (!Array.isArray(v) || v.length > max) fail('Invalid list'); return v; }
  function https(value) {
    const u = new URL(text(value,8192));
    if (u.protocol !== 'https:' || u.username || u.password) fail('HTTPS without embedded credentials required');
    return u.href;
  }
  function unique(items) { if(new Set(items.map(x=>x.id)).size!==items.length) fail('Duplicate identifier'); return items; }
  function normalize(input, bundled=false) {
    if (!input || input.version!==1) fail('Catalogue schema version must be 1');
    return Object.freeze({name:text(input.name), titles:unique(list(input.titles,300).map(t=>({
      id:text(t.id,128), title:text(t.title), description:typeof t.description==='string'?t.description.slice(0,5000):'',
      episodes:unique(list(t.episodes,1000).map(e=>({
        id:text(e.id,128), number:Number.isFinite(e.number)&&e.number>=0?e.number:fail('Invalid episode number'),
        title:text(e.title), category:['sub','dub'].includes(e.category)?e.category:fail('Invalid audio category'),
        sources:unique(list(e.sources,50).map(s=>{
          if (!['mp4','hls','dash'].includes(s.container)) fail('Unsupported media type');
          if (s.drm || s.parts || s.audioTracks || Object.keys(s.headers||{}).length) fail('Typed transport not supported');
          return {id:text(s.id,128), label:text(s.label), container:s.container,
            url:bundled&&s.url==='test.mp4'?'test.mp4':https(s.url),
            subtitles:list(s.subtitles===undefined?[]:s.subtitles,30).map(sub=>{
              if(!sub||!['srt','vtt','ass','ssa'].includes(sub.format)||sub.headers||sub.drm)fail('Unsupported subtitle transport');
              return {label:text(sub.label,128),format:sub.format,url:bundled&&sub.url==='test.vtt'?'test.vtt':https(sub.url)};
            })};
        }))
      })))
    })))});
  }
  class CatalogueSession {
    constructor(input, bundled=false) { this.data=normalize(input,bundled); this.closed=false; }
    title(id){return this.data.titles.find(t=>t.id===id)||fail('Unknown title');}
    async call(method,args=[]) {
      if(this.closed)fail('Session closed');
      const [id,options]=args;
      const summary=t=>({id:t.id,url:t.id,title:t.title,type:'anime'});
      switch(method){
        case 'getInfo': return {name:this.data.name,id:'catalogue',lang:'en'};
        case 'search': {
          const q=String(id||'').toLowerCase(), page=Number(options||1);
          if(!Number.isInteger(page)||page<1) fail('Invalid page');
          const all=this.data.titles.filter(t=>t.title.toLowerCase().includes(q));
          return {items:all.slice((page-1)*24,page*24).map(summary),hasMore:all.length>page*24};
        }
        case 'getDetail': return {...summary(this.title(id)),description:this.title(id).description};
        case 'getEpisodes': return this.title(id).episodes.filter(e=>e.category===(options?.category||'sub')).map(e=>({id:e.id,url:JSON.stringify([id,e.id]),number:e.number,title:e.title}));
        case 'getVideoSources': {
          let pair;try{pair=JSON.parse(id);}catch(_){fail('Invalid episode locator');}
          if(!Array.isArray(pair)||pair.length!==2)fail('Invalid episode locator');
          const ep=this.title(pair[0]).episodes.find(e=>e.id===pair[1]&&e.category===(options?.category||'sub'));
          if(!ep)fail('Unknown episode');
          return ep.sources.map(s=>({...s,kind:ep.category}));
        }
        default: fail('Source method unavailable: '+method);
      }
    }
    close(){this.closed=true;}
  }
  async function loadCatalogue(url, fetcher=fetch) {
    const endpoint=https(url), controller=new AbortController(), timer=setTimeout(()=>controller.abort(),15000);
    try {
      const r=await fetcher(endpoint,{signal:controller.signal,credentials:'omit',redirect:'error'});
      if(!r.ok)fail('Catalogue HTTP '+r.status);
      if(Number(r.headers.get('content-length'))>1048576)fail('Catalogue too large');
      if(!r.body || !r.body.getReader)fail('Streaming response limit unsupported');
      const reader=r.body.getReader();let bytes=0; const decoder=new TextDecoder();let body='';
      try {for(;;){const {done,value}=await reader.read();if(done)break;bytes+=value.length;if(bytes>1048576)fail('Catalogue too large');body+=decoder.decode(value,{stream:true});}body+=decoder.decode();}
      finally {await reader.cancel().catch(()=>{});}
      return new CatalogueSession(JSON.parse(body));
    } finally {clearTimeout(timer);}
  }
  const api={CatalogueSession,loadCatalogue,https};
  if(typeof module==='object'&&module.exports)module.exports=api;else root.PortProvider=api;
})(typeof window!=='undefined'?window:globalThis);
