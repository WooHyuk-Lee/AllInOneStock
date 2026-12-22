import { useCallback, useEffect, useRef, useSyncExternalStore } from 'react';
import api from '../api/axios';
import { InsightsCache } from '../utils/insightsCache';
import { newsPolicy, indicatorPolicy } from '../utils/insightsPolicy';
import type { InsightNews, InsightSeries } from '../utils/insights';

const newsCache = new InsightsCache<InsightNews>(newsPolicy);
const indicatorCache = new InsightsCache<InsightSeries[]>(indicatorPolicy);
// Only a boolean survives reload: never persist results, query text, URLs or credentials.
let newsRequested=false;
try { newsRequested=sessionStorage.getItem('insights-news-requested')==='1'; } catch { /* memory fallback */ }
const reloaded=performance.getEntriesByType('navigation').some(e=>(e as PerformanceNavigationTiming).type==='reload');
let confirmNews=newsRequested||reloaded;
window.addEventListener('auth-change',()=>{newsCache.reset();indicatorCache.reset();confirmNews=true;});
window.addEventListener('pageshow',()=>{newsCache.sweep();indicatorCache.sweep();});
document.addEventListener('visibilitychange',()=>{newsCache.sweep();indicatorCache.sweep();});

export function useNews(provider:string,region:string,topic:string) {
  const key=JSON.stringify([provider,region,topic]);
  const snapshot=useCallback(()=>newsCache.snapshot(key),[key]);
  const state=useSyncExternalStore(newsCache.subscribe,snapshot);
  const load=useCallback((explicit=false)=>newsCache.load(key,async signal=>{
    try { sessionStorage.setItem('insights-news-requested','1'); } catch { /* no news persistence */ }
    return (await api.get<InsightNews>('/market/insights/news',{params:{provider,region,topic},signal,timeout:10000})).data;
  },explicit,!confirmNews),[key,provider,region,topic]);
  useEffect(()=>{void load();},[load]);
  return {...state,refresh:()=>{confirmNews=false;void load(true);}};
}
export function useIndicators(group:string,country:string,months:number) {
  const key=JSON.stringify([group,country,months]);
  const snapshot=useCallback(()=>indicatorCache.snapshot(key),[key]);
  const state=useSyncExternalStore(indicatorCache.subscribe,snapshot);
  const polls=useRef({key,count:0});
  const load=useCallback((explicit=false)=>indicatorCache.load(key,async signal=>(await api.get<InsightSeries[]>('/market/insights/indicators',{params:{group,country,months},signal,timeout:10000})).data,explicit),[key,group,country,months]);
  useEffect(()=>{void load();},[load]);
  // Server refresh is asynchronous; bounded status polls never apply to news.
  useEffect(()=>{
    if(polls.current.key!==key)polls.current={key,count:0};
    if(state.error!=='REFRESHING'||polls.current.count>=10)return;
    const timer=setTimeout(()=>{polls.current.count++;void load(true);},3000);
    return()=>clearInterval(timer);
  },[state.error,load,key]);
  return {...state,refresh:()=>{void load(true);}};
}
