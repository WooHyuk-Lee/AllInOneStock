"""Read-only, loopback-only insights checks. Real-provider checks are opt-in and reported separately."""
import argparse,json,time
from pathlib import Path
from urllib.request import urlopen
from urllib.error import HTTPError
from urllib.parse import urlparse

def run(base,output,live):
    assert urlparse(base).hostname in {'127.0.0.1','localhost'} and urlparse(base).scheme=='http'
    checks={};external={}
    def check(name,ok):
        checks[name]='PASS' if ok else 'FAIL'
        if not ok:raise AssertionError(name)
    def get(path):
        with urlopen(base+path,timeout=10) as r:return json.load(r),dict(r.headers)
    market,_=get('/api/stocks/market-status');check('demo-live-orders-disabled',market['mode']=='DEMO' and not market['liveOrdersEnabled'])
    macro,h=get('/api/market/insights/indicators');risk,_=get('/api/market/insights/indicators?group=risk')
    check('public-readonly-catalog',len(macro)==6 and len(risk)==5 and not any(x['indicatorId'] in {'kr-employment','kr-unemployment'} for x in macro))
    check('no-http-cache','no-store' in h.get('Cache-Control',''))
    for provider,expected in [('NAVER','NOT_CONFIGURED'),('GOOGLE','UNSUPPORTED')]:
        n,_=get('/api/market/insights/news?provider='+provider);check(provider+'-honest-unavailable',n['status']==expected and not n['items'])
    for query in ['months=1000','country=BAD','group=orders']:
        try:get('/api/market/insights/indicators?'+query);ok=False
        except HTTPError as e:ok=e.code==400
        check('invalid-query-'+query,ok)
    a,_=get('/api/market/insights/indicators?group=risk&country=JP');check('empty-country',a==[])
    a,_=get('/api/market/insights/indicators?country=KR');check('unconfigured-no-numbers',all(x['value'] is None and not x['history'] for x in a))
    if not live:
        # CI uses the base DEMO compose only: no egress overlay and no provider keys.
        supported=[x for x in macro+risk if x['provider'] in {'BLS','BTS','FRED','ECOS'}]
        check('external-providers-disabled',{x['indicatorId'] for x in supported}=={'us-unemployment','us-payroll','kr-rate','us-rate-lower','us-rate-upper','us-freight','us-trucking'} and len(supported)==7 and all(x['status']=='NOT_CONFIGURED' and x['value'] is None and not x['history'] and x['fetchedAt'] is None for x in supported))
    if live:
        for group,ids in [('macro',['us-unemployment','us-payroll']),('risk',['us-freight'])]:
            for attempt in range(10):
                rows,_=get('/api/market/insights/indicators?group='+group)
                if not any(x['reason']=='REFRESHING' for x in rows):break
                time.sleep(2)
            for x in rows:
                if x['indicatorId'] in ids:
                    external[x['indicatorId']]={'status':x['status'],'period':x['period'],'historyCount':len(x['history']),'fetchedAt':x['fetchedAt'],'reason':x['reason']}
                    check(x['indicatorId']+'-actual-provider',x['status']=='OK' and x['value'] is not None and len(x['history'])>1)
                    periods=[p['period'] for p in x['history']];check(x['indicatorId']+'-sorted-unique',periods==sorted(set(periods)))
                    check(x['indicatorId']+'-no-fabricated-release',x['releasedAt'] is None)
            if group=='macro':
                again,_=get('/api/market/insights/indicators?group=macro');check('cache-hit-timestamp',next(x['fetchedAt'] for x in rows if x['indicatorId']=='us-unemployment')==next(x['fetchedAt'] for x in again if x['indicatorId']=='us-unemployment'))
        short,_=get('/api/market/insights/indicators?country=US&months=6');long,_=get('/api/market/insights/indicators?country=US&months=24')
        check('period-window',len(short[0]['history'])<len(long[0]['history']))
    output.parent.mkdir(parents=True,exist_ok=True);output.write_text(json.dumps({'checks':checks,'passed':len(checks),'failed':0,'realProviders':external,'liveRequested':live},indent=2))
    print(json.dumps({'passed':len(checks),'failed':0,'realProviders':external}))
if __name__=='__main__':
    p=argparse.ArgumentParser();p.add_argument('--base',default='http://127.0.0.1:18088');p.add_argument('--output',type=Path,default=Path('artifacts/insights-results.json'));p.add_argument('--live',action='store_true');a=p.parse_args();run(a.base.rstrip('/'),a.output,a.live)
