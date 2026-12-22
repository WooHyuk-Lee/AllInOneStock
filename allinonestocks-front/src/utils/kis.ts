export interface KisTick {code:string;source:string;price:number;sourceTime:number;receivedAt:number;cumulativeVolume:number;valid:boolean;generation:string;marketState:string}
export const KIS_METRICS = ['tradeReceived','tradeAccepted','tradeRejected','bookReceived','bookAccepted','bookRejected','tradeReactCommits','bookReactCommits','dailyHistoryApplied','minuteHistoryApplied','minuteChartApplied','stompSequenceRegressions'] as const;
export type KisMetric = typeof KIS_METRICS[number];
export function createKisMetrics(now=Date.now()): {startedAt:number;counts:Record<KisMetric,number>} {
 return {startedAt:now,counts:Object.fromEntries(KIS_METRICS.map(k=>[k,0])) as Record<KisMetric,number>};
}
export function countKisMetric(metrics:ReturnType<typeof createKisMetrics>,key:KisMetric):void {
 if(Object.hasOwn(metrics.counts,key))metrics.counts[key]=Math.min(Number.MAX_SAFE_INTEGER,metrics.counts[key]+1);
}
export function validKisTick(q:KisTick,code:string,now=Date.now()):boolean {
 return q.code===code && q.source==='KIS' && q.valid && !!q.generation && Number.isSafeInteger(q.price) && q.price>0 && Number.isSafeInteger(q.cumulativeVolume) && q.cumulativeVolume>=0 && [q.sourceTime,q.receivedAt].every(t=>Number.isSafeInteger(t)&&t>0&&t<=now+2000&&now-t<=20000) && q.sourceTime<=q.receivedAt+2000;
}

export interface KisBook {code:string;source:string;sourceTime:number;receivedAt:number;askLevels:{price:number|string;quantity:number|string}[];bidLevels:{price:number|string;quantity:number|string}[]}
export function validKisBook(b:KisBook,code:string,now=Date.now()):boolean {
 return b.code===code && b.source==='KIS' && [b.sourceTime,b.receivedAt].every(t=>Number.isSafeInteger(t)&&t>0&&t<=now+2000&&now-t<=20000) && [b.askLevels,b.bidLevels].every(levels=>Array.isArray(levels)&&levels.length===10&&levels.every(x=>x!=null&&[x.price,x.quantity].every(v=>String(v).match(/^[0-9]+$/)&&Number.isSafeInteger(Number(v)))));
}

export const KIS_REASONS = ['GENERATION','SEQUENCE','DUPLICATE','OLDER_TIME','FUTURE','SYMBOL','SOURCE','INVALID_FIELD','STALE','CONTRACT'] as const;
export type KisReason = typeof KIS_REASONS[number];
export interface KisCursor {sequence:number;sourceTime:number}
export interface KisEnvelope {generation:string;sequence:number;environment:string;market:string;channel:'TRADE'|'ORDERBOOK';sourceTime:number;receivedAt:number}
export function kisRejection(value:unknown,channel:KisEnvelope['channel'],code:string,environment:string,generation:string|null,last:KisCursor|null,now=Date.now()):KisReason|null {
 if(!value||typeof value!=='object')return 'INVALID_FIELD';
 const q=value as KisTick&KisBook&KisEnvelope;
 if(q.code!==code)return 'SYMBOL';
 if(q.source!=='KIS'||q.environment!==environment||q.market!=='KRX')return 'SOURCE';
 if(!generation||q.generation!==generation)return 'GENERATION';
 if(q.channel!==channel)return 'CONTRACT';
 if(!Number.isSafeInteger(q.sequence)||q.sequence<1||![q.sourceTime,q.receivedAt].every(t=>Number.isSafeInteger(t)&&t>0))return 'INVALID_FIELD';
 if(q.sourceTime>now+2000||q.receivedAt>now+2000||q.sourceTime>q.receivedAt+2000)return 'FUTURE';
 if(now-q.sourceTime>20000||now-q.receivedAt>20000)return 'STALE';
 if(last&&q.sequence===last.sequence)return 'DUPLICATE';
 if(last&&q.sequence<last.sequence)return 'SEQUENCE';
 if(last&&q.sourceTime<last.sourceTime)return 'OLDER_TIME';
 try { if(!(channel==='TRADE'?validKisTick(q,code,now):validKisBook(q,code,now)))return 'INVALID_FIELD'; }
 catch {return 'INVALID_FIELD';}
 return null;
}
export function createKisRejections():Record<KisReason,number>{return Object.fromEntries(KIS_REASONS.map(k=>[k,0])) as Record<KisReason,number>;}
export function countKisRejection(counts:Record<KisReason,number>,reason:KisReason){if(Object.hasOwn(counts,reason))counts[reason]=Math.min(Number.MAX_SAFE_INTEGER,counts[reason]+1);}
