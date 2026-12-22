// SPDX-License-Identifier: GPL-3.0-only
(function(root){
'use strict';
class Player {
  constructor({native,video,object,status,rect}) {Object.assign(this,{native,video,object,status,rect});this.generation=0;this.active=null;}
  close(){
    ++this.generation;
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
    this.active='html';this.video.hidden=false;this.video.src=source.url;
    try {await this.video.play();if(token===this.generation)this.status('Playing (HTML5)');}
    catch(e){if(token===this.generation){this.close();this.status('HTML5 failed: '+e.message);}throw e;}
  }
  toggle(){if(this.active==='native'){const s=this.native.getState();if(s==='PLAYING')this.native.pause();else if(s==='PAUSED'||s==='READY')this.native.play();}else if(this.active==='html'){if(this.video.paused)this.video.play().catch(e=>this.status(e.message));else this.video.pause();}}
  seek(delta){if(this.active==='native'&&['PLAYING','PAUSED'].includes(this.native.getState()))this.native.seekTo(Math.max(0,Math.min(this.native.getDuration(),this.native.getCurrentTime()+delta*1000)));else if(this.active==='html'&&Number.isFinite(this.video.duration))this.video.currentTime=Math.max(0,Math.min(this.video.duration,this.video.currentTime+delta));}
}
if(typeof module==='object'&&module.exports)module.exports=Player;else root.PortPlayer=Player;
})(typeof window!=='undefined'?window:globalThis);
