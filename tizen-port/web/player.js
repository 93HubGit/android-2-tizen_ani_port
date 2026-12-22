// SPDX-License-Identifier: GPL-3.0-only
(function(root){
'use strict';
const C=typeof module==='object'&&module.exports?require('./tessel-cues.js'):root.TesselCues;
const S=typeof module==='object'&&module.exports?require('./subtitles.js'):root.PortSubtitles;
class Player {
  constructor({native,video,object,status,rect,paint=()=>{},tracks=()=>{}}) {Object.assign(this,{native,video,object,status,rect});this.generation=0;this.active=null;this.seekSerial=0;this.wantPlaying=false;this.pendingSeek=null;
    this.tracksChanged=tracks;this.sources=[];this.subs=new S.Subtitles({paint,time:()=>this.time(),status});
    if(video.addEventListener){video.addEventListener('ended',()=>{if(this.active==='html'){this.wantPlaying=false;this.status('Completed — rewind or Play to restart');}});video.addEventListener('pause',()=>{if(this.active==='html'&&!this.wantPlaying&&!video.ended)this.status('Paused');});video.addEventListener('playing',()=>{if(this.active==='html')this.status('Playing (HTML5)');});}}
  close(){
    ++this.generation;++this.seekSerial;if(this.pendingSeek)this.pendingSeek.cancel();this.wantPlaying=false;this.subs.clear();this.sources=[];this.tracksChanged({audio:[],subtitle:[]});
    if(this.active==='native'){try{this.native.stop();}catch(_){}try{this.native.close();}catch(_){}}
    this.video.pause();this.video.removeAttribute('src');this.video.load();
    this.object.hidden=true;this.video.hidden=true;this.active=null;
  }
  async open(source){
    this.close();this.sources=source.subtitles||[];const token=this.generation;this.status('Opening media…');
    if(this.native&&source.url!=='test.mp4'){
      this.active='native';this.object.hidden=false;
      try {
        const a=this.native;a.open(source.url);
        a.setListener({onsubtitlechange:(duration,text)=>{if(token===this.generation)this.subs.nativeCue(duration,text);},onbufferingstart:()=>{if(token===this.generation)this.status('Buffering…');},onbufferingcomplete:()=>{if(token===this.generation)this.status('Ready');},onstreamcompleted:()=>{if(token===this.generation){this.close();this.status('Completed');}},onerror:e=>{if(token===this.generation){this.close();this.status('AVPlay error: '+e);}}});
        a.setDisplayRect(...this.rect());a.setDisplayMethod('PLAYER_DISPLAY_MODE_LETTER_BOX');
        await new Promise((ok,bad)=>{const timer=setTimeout(()=>bad(Error('AVPlay prepare timeout')),20000);a.prepareAsync(()=>{clearTimeout(timer);ok();},e=>{clearTimeout(timer);bad(Error(String(e)));});});
        if(token!==this.generation)return;
        try{a.setSilentSubtitle(true);}catch(_){}
        a.play();this.publishTracks();this.status('Playing (AVPlay)');return;
      }catch(e){if(token!==this.generation)return;this.close();this.status('AVPlay failed: '+e.message);throw e;}
    }
    this.active='html';this.wantPlaying=true;this.video.hidden=false;this.video.src=source.url;
    try {await this.video.play();if(token===this.generation){this.publishTracks();this.status('Playing (HTML5)');}}
    catch(e){if(token===this.generation){this.close();this.status('HTML5 failed: '+e.message);}throw e;}
  }
  time(){try{return this.active==='native'?this.native.getCurrentTime()/1000:this.active==='html'?this.video.currentTime:NaN;}catch(_){return NaN;}}
  publishTracks(){const list=this.active==='native'?C.nativeTracks(this.native):[];
    this.tracksChanged({audio:list.filter(x=>x.type==='AUDIO'),subtitle:[...list.filter(x=>x.type==='TEXT').map(x=>({...x,key:'native:'+x.index})),...this.sources.map((x,i)=>({...x,key:'external:'+i}))]});
  }
  selectAudio(index){if(this.active!=='native')return;try{this.native.setSelectTrack('AUDIO',Number(index));}catch(e){this.status('Audio selection failed: '+e.message);}}
  selectSubtitle(key){this.subs.clear();if(this.active==='native'){try{this.native.setSilentSubtitle(true);}catch(_){}}
    if(key==='off')return;
    if(key.startsWith('external:')){const track=this.sources[Number(key.slice(9))];if(track)this.subs.external(track);return;}
    if(key.startsWith('native:')&&this.active==='native'){try{this.subs.native();this.native.setSilentSubtitle(false);try{this.native.setSelectTrack('TEXT',Number(key.slice(7)));}catch(_){this.native.setSelectTrack('SUBTITLE',Number(key.slice(7)));}}catch(e){this.subs.clear();try{this.native.setSilentSubtitle(true);}catch(_){}this.status('Embedded subtitle selection failed: '+e.message);}}
  }
  toggle(){if(this.active==='native'){const s=this.native.getState();if(s==='PLAYING')this.native.pause();else if(s==='PAUSED'||s==='READY')this.native.play();}else if(this.active==='html'){if(this.pendingSeek){this.wantPlaying=!this.wantPlaying;this.status(this.wantPlaying?'Will resume after seek':'Will stay paused after seek');return;}if(this.wantPlaying&&!this.video.ended){this.wantPlaying=false;this.video.pause();this.status('Paused');}else{this.wantPlaying=true;if(this.video.ended)this.video.currentTime=0;this.video.play().catch(e=>{this.wantPlaying=false;this.status(e.message);});}}}
  seek(delta){
    if(!Number.isFinite(delta))return;this.subs.seek();
    if(this.active==='native'&&['PLAYING','PAUSED'].includes(this.native.getState())){try{const at=C.nativeSeekTarget(this.native,delta*1000);this.native.seekTo(at);this.status('Seek requested: '+Math.round(at/1000)+' s');}catch(e){this.status('Seek failed: '+e.message);}return;}
    if(this.active!=='html'||!Number.isFinite(this.video.duration)||this.video.duration<=0){this.status('Media not ready to seek');return;}
    if(this.pendingSeek){this.status('Seek in progress');return;}
    const v=this.video, token=this.generation, serial=++this.seekSerial;
    if(v.ended&&delta<0)this.wantPlaying=true;
    // Sample the playhead before pausing: resume must not add another seek.
    const from=v.currentTime, at=Math.max(0,Math.min(v.duration,from+delta));
    if(at>=v.duration)this.wantPlaying=false;
    const wasRunning=!v.paused, hasEvents=typeof v.addEventListener==='function', realEvents=hasEvents&&typeof v.removeEventListener==='function';
    let pausedTimer, seekTimer, finished=false, started=false;
    const valid=()=>token===this.generation&&serial===this.seekSerial&&this.active==='html';
    const cleanup=()=>{
      clearTimeout(pausedTimer);clearTimeout(seekTimer);
      if(realEvents){v.removeEventListener('seeked',onSeeked);v.removeEventListener('pause',onPause);}
      if(this.pendingSeek===pending)this.pendingSeek=null;
    };
    const pending={cancel:()=>{finished=true;cleanup();}};
    const finish=(error)=>{
      if(finished)return;finished=true;cleanup();if(!valid())return;
      if(error){this.wantPlaying=false;this.status(error);return;}
      this.status('Seek '+from.toFixed(1)+' → '+at.toFixed(1)+' s (actual '+v.currentTime.toFixed(1)+' s)');
      if(this.wantPlaying&&v.paused)v.play().catch(e=>{this.wantPlaying=false;this.status('Resume failed: '+e.message);});
    };
    const onSeeked=()=>{if(started)finish();};
    const start=()=>{
      if(finished||started||!valid())return;started=true;clearTimeout(pausedTimer);
      if(realEvents)v.removeEventListener('pause',onPause);
      if(Math.abs(v.currentTime-at)<0.001){finish();return;}
      if(hasEvents)v.addEventListener('seeked',onSeeked,{once:true});
      try{v.currentTime=at;}catch(e){finish('Seek failed: '+e.message);return;}
      this.status('Seek requested: '+from.toFixed(1)+' → '+at.toFixed(1)+' s');
      // On the TV wait for seeked, even if the seeking flag initially lags.
      // A timeout never blindly resumes a decoder still seeking.
      if(!realEvents&&!v.seeking){finish();return;}
      if(!finished)seekTimer=setTimeout(()=>finish(v.seeking?'Seek timed out — press Play to resume':undefined),5000);
    };
    // Briefly allow the underlying decoder to settle after the pause event.
    const onPause=()=>{clearTimeout(pausedTimer);pausedTimer=setTimeout(start,100);};
    this.pendingSeek=pending;
    if(wasRunning&&realEvents){
      v.addEventListener('pause',onPause,{once:true});pausedTimer=setTimeout(start,250);
      try{v.pause();}catch(e){finish('Pause before seek failed: '+e.message);}
    }else{
      if(wasRunning)v.pause();
      start();
    }

  }
}
if(typeof module==='object'&&module.exports)module.exports=Player;else root.PortPlayer=Player;
})(typeof window!=='undefined'?window:globalThis);
