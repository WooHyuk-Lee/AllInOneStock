// Application memory only: HTTP no-store and provider budgets remain authoritative.
export interface CacheState<T> {
  data: T | null; loading: boolean; attempted: boolean; error: string;
  succeededAt: number | null; expiresAt: number | null;
}
interface Entry<T> { state: CacheState<T>; nextAllowed?:number; controller?: AbortController; flight?: Promise<void>; timer?: ReturnType<typeof setTimeout> }
export interface CachePolicy<T> {
  capacity: number; ttl: number; interval: number; backoff: number;
  sharedCooldown?: boolean;
  classify: (data: T) => 'success' | 'failure' | 'disabled';
  reason: (data: T) => string;
  retain?: (previous: T, response: T) => T;
}
const empty = Object.freeze({data:null,loading:false,attempted:false,error:'',succeededAt:null,expiresAt:null});
export class InsightsCache<T> {
  private entries = new Map<string, Entry<T>>();
  private listeners = new Set<() => void>();
  private nextAllowed = 0;
  private lastClock = 0;
  private policy: CachePolicy<T>;
  private clock: () => number;
  constructor(policy: CachePolicy<T>, clock = Date.now) { this.policy=policy; this.clock=clock; }
  subscribe = (listener: () => void) => { this.listeners.add(listener); return () => { this.listeners.delete(listener); }; };
  snapshot = (key: string): CacheState<T> => this.entries.get(key)?.state ?? empty;
  private emit() { this.listeners.forEach(fn=>fn()); }
  private drop(key: string) { const e=this.entries.get(key); if(e){e.controller?.abort();clearTimeout(e.timer);this.entries.delete(key);} }
  reset() { for(const key of this.entries.keys())this.drop(key); this.emit(); }
  // Call on focus/visibility too: suspended tabs must not extend retention.
  sweep() {
    const now=this.clock();
    for(const e of this.entries.values()) if(e.state.expiresAt!==null && (now>=e.state.expiresAt || now<this.lastClock)) {
      e.controller?.abort(); e.controller=undefined; e.flight=undefined; clearTimeout(e.timer);
      e.state={...empty,attempted:true,error:'EXPIRED'};
    }
    this.lastClock=now;this.emit();
  }
  async load(key: string, loader: (signal: AbortSignal)=>Promise<T>, explicit=false, automatic=true) {
    this.sweep();
    let e=this.entries.get(key);
    if(!e) {
      while(this.entries.size>=this.policy.capacity)this.drop(this.entries.keys().next().value!);
      e={state:empty};this.entries.set(key,e);
    } else { this.entries.delete(key);this.entries.set(key,e); }
    if(e.flight)return e.flight;
    if(!explicit && e.state.attempted)return;
    const now=this.clock();
    const budget=this.policy.sharedCooldown?this.nextAllowed:(e.nextAllowed??0);
    const defer=(until:number)=>{if(this.policy.sharedCooldown)this.nextAllowed=Math.max(this.nextAllowed,until);else e.nextAllowed=Math.max(e.nextAllowed??0,until);};
    if((!explicit&&!automatic)||now<budget){
      e.state={...e.state,attempted:true,error:!explicit&&!automatic?'RELOAD_CONFIRM':'LOCAL_COOLDOWN'};this.emit();return;
    }
    defer(now+this.policy.interval);
    const controller=new AbortController(); e.controller=controller;
    const current=e;
    const active=()=>this.entries.get(key)===current && current.controller===controller && !controller.signal.aborted;
    current.state={...current.state,loading:true,attempted:true,error:''};this.emit();
    current.flight=(async()=>{
      try {
        const response=await loader(controller.signal);if(!active())return;
        const kind=this.policy.classify(response);
        if(kind==='success') {
          const at=this.clock();clearTimeout(current.timer);
          current.state={data:response,loading:false,attempted:true,error:'',succeededAt:at,expiresAt:at+this.policy.ttl};
          current.timer=setTimeout(()=>this.sweep(),this.policy.ttl);
        } else if(kind==='disabled') {
          clearTimeout(current.timer);
          current.state={...empty,data:response,attempted:true};
        } else {
          if(this.policy.reason(response)!=='REFRESHING')defer(this.clock()+this.policy.backoff);
          const old=current.state.data;
          current.state={...current.state,loading:false,error:this.policy.reason(response),
            data:old && current.state.succeededAt!==null ? (this.policy.retain?.(old,response) ?? old) : response};
          // A first partial response can already contain valid indicator values.
          // It must have a retention deadline even without an all-success snapshot.
          if(current.state.expiresAt===null) {
            current.state={...current.state,expiresAt:this.clock()+this.policy.ttl};
            current.timer=setTimeout(()=>this.sweep(),this.policy.ttl);
          }
        }
      } catch {
        if(!active())return;
        defer(this.clock()+this.policy.backoff);
        current.state={...current.state,loading:false,error:'CONNECTION_FAILED'};
      } finally {
        if(active()){current.flight=undefined;current.controller=undefined;this.sweep();}
      }
    })();
    return current.flight;
  }
}
