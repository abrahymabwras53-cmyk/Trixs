// بديل مكتبة PeerJS: نفس الواجهة، لكن الرسائل تمر عبر الخادم المحلي
(()=>{
const BASE=(new URLSearchParams(location.search).get('server')||'').replace(/\/$/,'');
const rnd=()=>Math.random().toString(36).slice(2,12);
class Emitter{constructor(){this.h={}}on(e,f){this.h[e]=f}fire(e,a){this.h[e]?.(a)}}
class Conn extends Emitter{
  constructor(peer,cid){super();this.peer=peer;this.cid=cid;this.open=false}
  send(d){if(this.open)this.peer.post({kind:'data',cid:this.cid,d}).then(ok=>{if(!ok)this.drop()})}
  drop(){if(!this.peer.conns.delete(this.cid))return;this.open=false;this.fire('close')}
  close(){if(!this.peer.conns.has(this.cid))return;this.peer.post({kind:'close',cid:this.cid});this.drop()}
}
window.Peer=class extends Emitter{
  constructor(id){
    super();this.id=id||'p'+rnd();this.conns=new Map();this.queue=Promise.resolve();this.destroyed=false;this.disconnected=false;
    let opened=false;
    this.es=new EventSource(BASE+'/events?id='+encodeURIComponent(this.id));
    this.es.onmessage=e=>{
      const m=JSON.parse(e.data);
      if(m.kind==='ready'){if(!opened){opened=true;this.fire('open')}return}
      if(m.kind==='open'){const c=new Conn(this,m.cid);c.open=true;this.conns.set(m.cid,c);this.fire('connection',c);this.post({kind:'ack',cid:m.cid});return}
      const c=this.conns.get(m.cid);if(!c)return;
      if(m.kind==='ack'){c.open=true;c.fire('open')}
      else if(m.kind==='data')c.fire('data',m.d);
      else if(m.kind==='close')c.drop();
    };
    this.es.onerror=()=>{for(const c of [...this.conns.values()])c.drop()};
  }
  post(m){ // بالترتيب، رسالة بعد رسالة
    const body=JSON.stringify({...m,from:this.id});
    const q=new URLSearchParams({kind:m.kind,cid:m.cid,from:this.id,to:m.to||''});
    return this.queue=this.queue.then(()=>fetch(BASE+'/msg?'+q,{method:'POST',body}).then(r=>r.ok,()=>false));
  }
  connect(to){
    const c=new Conn(this,rnd());this.conns.set(c.cid,c);
    this.post({kind:'open',cid:c.cid,to}).then(ok=>{if(!ok){this.conns.delete(c.cid);this.fire('error',{type:'peer-unavailable'})}});
    return c;
  }
  reconnect(){}
  destroy(){this.destroyed=true;this.es.close()}
};
})();
