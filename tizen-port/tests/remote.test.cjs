// SPDX-License-Identifier: GPL-3.0-only
const {test}=require('node:test'),assert=require('node:assert/strict');
const {RemoteActions,TrackCycle,nextControl}=require('../web/remote.js');
const event=(type,keyCode,repeat=false)=>({type,keyCode,repeat,preventDefault(){this.prevented=true;}});
test('one physical OK plus synthetic click requests exactly ten seconds',()=>{
 let t=0,pos=10;const r=new RemoteActions({forward:()=>pos+=10,rewind:()=>pos-=10},()=>t);
 const down=event('keydown',13);assert.equal(r.key(down,'forward'),true);assert.equal(down.prevented,true);r.key(event('keyup',13),'forward');t=30;r.click('forward');assert.equal(pos,20);
 t=400;r.key(event('keydown',13),'forward');r.key(event('keyup',13),'forward');assert.equal(pos,30);
 t=430;r.dispatch('rewind');assert.equal(pos,20);
});
test('held media key and duplicate synthetic activation do not seek twice',()=>{
 let t=0,n=0;const r=new RemoteActions({forward:()=>n++},()=>t);
 r.key(event('keydown',417),'forward');t=500;r.key(event('keydown',417,true),'forward');r.key(event('keydown',417),'forward');assert.equal(n,1);
 r.key(event('keyup',417),'forward');r.key(event('keydown',417),'forward');assert.equal(n,2);
});
test('subtitle button cycles English and off without native select',()=>{
 const selected=[],rendered=[];let c=new TrackCycle({label:'Off',key:'off'},r=>selected.push(r.key),(r,enabled)=>rendered.push([r.label,enabled]));
 c.set([{label:'English diagnostic',key:'external:0'}]);c.next();c.next();
 assert.deepEqual(selected,['external:0','off']);assert.deepEqual(rendered.at(-1),['Off',true]);
});
test('audio cycling selects actual native tracks only',()=>{
 let selected=[];let c=new TrackCycle({label:'Default'},r=>selected.push(r.index),()=>{},false);
 c.set([{label:'English',index:1,active:true},{label:'Japanese',index:2}]);c.next();c.next();assert.deepEqual(selected,[2,1]);
});
test('watch screen contains no select elements and both track buttons',()=>{
 const html=require('node:fs').readFileSync(__dirname+'/../web/index.html','utf8');const watch=html.split('<section id="watch"')[1].split('</section>')[0];assert.doesNotMatch(watch,/<select/);assert.match(watch,/<button id="subtitleTrack"/);assert.match(watch,/<button id="audioTrack"/);
});

test('long-held OK suppresses click emitted at release',()=>{let t=0,n=0;const r=new RemoteActions({forward:()=>n++},()=>t);r.key(event('keydown',13),'forward');t=800;r.click('forward');r.key(event('keyup',13),'forward');t=810;r.click('forward');assert.equal(n,1);t=1200;r.click('forward');assert.equal(n,2);});
test('left and right leave CC control and wrap at the edges',()=>{const order=['play','rewind','forward','subtitleTrack','back'];assert.equal(nextControl(order,'subtitleTrack',-1),'forward');assert.equal(nextControl(order,'subtitleTrack',1),'back');assert.equal(nextControl(order,'back',1),'play');});
