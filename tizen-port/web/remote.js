// SPDX-License-Identifier: GPL-3.0-only
(function(root){
'use strict';
// TV firmware can deliver an OK activation as a key event followed by a
// synthetic click. Keep one dispatch path and suppress rapid duplicates.
class RemoteActions {
  constructor(actions,now=()=>performance.now(),windowMs=300){
    this.actions=actions;this.now=now;this.windowMs=windowMs;this.last=new Map();this.held=new Map();this.released=new Map();
  }
  dispatch(id){
    if(typeof this.actions[id]!=='function')return false;
    const now=this.now(), last=this.last.get(id);
    if(last!==undefined&&now-last<this.windowMs)return false;
    this.last.set(id,now);this.actions[id]();return true;
  }
  click(id){const now=this.now(),last=this.released.get(id);if([...this.held.values()].includes(id)||last!==undefined&&now-last<this.windowMs)return false;return this.dispatch(id);}
  key(event,id){
    if(typeof this.actions[id]!=='function')return false;
    event.preventDefault();
    const key=event.keyCode;
    if(event.type==='keyup'){this.release(event);return true;}
    if(event.repeat||this.held.has(key))return true;
    this.held.set(key,id);this.dispatch(id);return true;
  }
  reset(){this.held.clear();this.released.clear();}
  release(event){const id=this.held.get(event.keyCode);if(id!==undefined)this.released.set(id,this.now());this.held.delete(event.keyCode);}
}
class TrackCycle {
  constructor(initial,apply,render,includeInitial=true){this.includeInitial=includeInitial;this.initial=initial;this.apply=apply;this.render=render;this.set([]);}
  set(rows){this.rows=this.includeInitial||!rows.length?[this.initial,...rows]:rows;this.index=Math.max(0,this.rows.findIndex(r=>r.active));this.render(this.rows[this.index],this.rows.length>1);}
  next(){if(this.rows.length<2)return;this.index=(this.index+1)%this.rows.length;const row=this.rows[this.index];this.render(row,true);this.apply(row);}
}
function nextControl(order,current,direction){if(!order.length)return null;const pos=order.indexOf(current);return order[pos<0?0:(pos+direction+order.length)%order.length];}
const api={RemoteActions,TrackCycle,nextControl};
if(typeof module==='object'&&module.exports)module.exports=api;else root.PortRemote=api;
})(typeof window!=='undefined'?window:globalThis);
