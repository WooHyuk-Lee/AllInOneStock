import type { CachePolicy } from './insightsCache.ts';
import type { InsightNews, InsightSeries } from './insights.ts';
export const newsPolicy: CachePolicy<InsightNews> = {
  capacity:1, ttl:15*60_000, interval:30_000, backoff:5*60_000, sharedCooldown:true,
  classify:n=>n.status==='OK'?'success':['NOT_CONFIGURED','UNSUPPORTED'].includes(n.status)?'disabled':'failure',
  reason:n=>n.reason || 'PROVIDER_ERROR',
};
export const indicatorPolicy: CachePolicy<InsightSeries[]> = {
  capacity:12, ttl:60*60_000, interval:1000, backoff:30_000,
  classify:rows=>rows.some(r=>r.status==='UNAVAILABLE'||r.reason==='REFRESHING')?'failure':rows.some(r=>r.value!==null)?'success':'disabled',
  reason:rows=>rows.find(r=>r.reason==='REFRESHING'||r.status==='UNAVAILABLE')?.reason || 'PROVIDER_ERROR',
  retain:(old,rows)=>rows.map(r=>{
    const previous=old.find(p=>p.indicatorId===r.indicatorId);
    return r.status==='UNAVAILABLE'&&previous?.value!=null?{...previous,status:'STALE',reason:r.reason,lastAttemptAt:r.lastAttemptAt}:r;
  }),
};
