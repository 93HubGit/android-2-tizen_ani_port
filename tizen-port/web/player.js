// SPDX-License-Identifier: GPL-3.0-only
(function(root){
'use strict';
class Player {
  constructor({native,video,object,status,rect}) {Object.assign(this,{native,video,object,status,rect});this.generation=0;this.active=null;this.seekSerial=0;this.wantPlaying=false;
    if(video.addEventListener){video.addEventListener('ended',()=>{if(this.active==='html'){this.wantPlaying=false;this.status('Completed — rewind or Play to restart');}});video.addEventListener('pause',()=>{if(this.active==='html'&&!this.wantPlaying&&!video.ended)this.status('Paused');});video.addEventListener('playing',()=>{if(this.active==='html')this.status('Playing (HTML5)');});}}
  close(){
    ++this.generation;++this.seekSerial;this.wantPlaying=false;
    if(this.active==='native'){try{this.native.stop();}catch(_){}try{this.native.close();}catch(_){}}
    this.video.pause();this.video.removeAttribute('src');this.video.load();
    this.object.hidden=true;this.video.hidden=true;this.active=null;
  }
  async open(source){
    this.close();const token=this.generation;this.status('Opening media…');
    if(this.native&&source.url!=='test.mp4'){
      this.active='native';this.object.hidden=false;
      try {
        const a=this.native;a.open(source.url);
        a.setListener({onbufferingstart:()=>{if(token===this.generation)this.status('Buffering…');},onbufferingcomplete:()=>{if(token===this.generation)this.status('Ready');},onstreamcompleted:()=>{if(token===this.generation){this.close();this.status('Completed');}},onerror:e=>{if(token===this.generation){this.close();this.status('AVPlay error: '+e);}}});
        a.setDisplayRect(...this.rect());a.setDisplayMethod('PLAYER_DISPLAY_MODE_LETTER_BOX');
        await new Promise((ok,bad)=>{const timer=setTimeout(()=>bad(Error('AVPlay prepare timeout')),20000);a.prepareAsync(()=>{clearTimeout(timer);ok();},e=>{clearTimeout(timer);bad(Error(String(e)));});});
        if(token!==this.generation)return;
        a.play();this.status('Playing (AVPlay)');return;
      }catch(e){if(token!==this.generation)return;this.close();this.status('AVPlay failed: '+e.message);throw e;}
    }
    this.active='html';this.wantPlaying=true;this.video.hidden=false;this.video.src=source.url;
    try {await this.video.play();if(token===this.generation)this.status('Playing (HTML5)');}
    catch(e){if(token===this.generation){this.close();this.status('HTML5 failed: '+e.message);}throw e;}
  }
  toggle(){if(this.active==='native'){const s=this.native.getState();if(s==='PLAYING')this.native.pause();else if(s==='PAUSED'||s==='READY')this.native.play();}else if(this.active==='html'){if(this.wantPlaying&&!this.video.ended){this.wantPlaying=false;this.video.pause();this.status('Paused');}else{this.wantPlaying=true;if(this.video.ended)this.video.currentTime=0;this.video.play().catch(e=>{this.wantPlaying=false;this.status(e.message);});}}}
  seek(delta){
    if(!Number.isFinite(delta))return;
    if(this.active==='native'&&['PLAYING','PAUSED'].includes(this.native.getState())){try{const at=Math.max(0,Math.min(this.native.getDuration(),this.native.getCurrentTime()+delta*1000));this.native.seekTo(at);this.status('Seek requested: '+Math.round(at/1000)+' s');}catch(e){this.status('Seek failed: '+e.message);}return;}
    if(this.active!=='html'||!Number.isFinite(this.video.duration)||this.video.duration<=0){this.status('Media not ready to seek');return;}
    const v=this.video, token=this.generation, serial=++this.seekSerial;
    if(v.ended&&delta<0)this.wantPlaying=true;
    const at=Math.max(0,Math.min(v.duration,v.currentTime+delta));
    try{v.currentTime=at;}catch(e){this.status('Seek failed: '+e.message);return;}
    this.status('Seek: '+at.toFixed(1)+' / '+v.duration.toFixed(1)+' s');
    if(at>=v.duration){this.wantPlaying=false;return;}
    const resume=()=>{if(token===this.generation&&serial===this.seekSerial&&this.wantPlaying&&v.paused)v.play().catch(e=>{this.wantPlaying=false;this.status('Resume failed: '+e.message);});};
    if(v.seeking&&v.addEventListener)v.addEventListener('seeked',resume,{once:true});else resume();
  }
}
if(typeof module==='object'&&module.exports)module.exports=Player;else root.PortPlayer=Player;
})(typeof window!=='undefined'?window:globalThis);
