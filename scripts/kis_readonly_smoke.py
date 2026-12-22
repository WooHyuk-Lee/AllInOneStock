"""Loopback base-DEMO safety probe. Never enables KIS or calls an external provider."""
import argparse,json
from pathlib import Path
from urllib.request import urlopen,Request
from urllib.error import HTTPError
from urllib.parse import urlparse

def run(base,output):
    assert urlparse(base).hostname in {'localhost','127.0.0.1'} and urlparse(base).scheme=='http'
    checks={}
    def request(path,method='GET',headers=None):
        try:
            with urlopen(Request(base+path,method=method,headers=headers or {}),timeout=10) as r:return r.status,json.load(r),dict(r.headers)
        except HTTPError as e:return e.code,json.loads(e.read() or '{}'),dict(e.headers)
    def check(name,ok):
        checks[name]='PASS' if ok else 'FAIL'
        if not ok:raise AssertionError(name)
    try:
        from paper_ci import diagnostic_actor
        with diagnostic_actor(base) as token:
            code,s,h=request('/api/market/kis/status',headers={'Authorization':'Bearer '+token})
        check('default-off',code==200 and not s['enabled'] and not s['active'])
        check('no-order-capability',s['readOnly'] and not s['orderEnabled'])
        check('zero-outbound',s['restAttempts']==s['tokenAttempts']==s['approvalAttempts']==s['orderAttempts']==0)
        check('no-store',h.get('Cache-Control')=='no-store')
        check('no-token-in-status',not any(k in s for k in ['token','appKey','appSecret','approvalKey']))
        for path in ['snapshot?code=005930','chart?code=005930&interval=1d','chart?code=005930&interval=1m']:
            code,data,_=request('/api/market/kis/'+path);check('off-'+path,code==503 and data['status']=='NOT_CONFIGURED')
        code,_,_=request('/api/market/kis/snapshot?code=D00001');check('demo-symbol-refused',code==400)
        _,market,_=request('/api/stocks/market-status');check('demo-contract-preserved',market['mode']=='DEMO' and not market['liveOrdersEnabled'])
    finally:
        output.parent.mkdir(parents=True,exist_ok=True);output.write_text(json.dumps({'checks':checks,'passed':sum(v=='PASS' for v in checks.values()),'failed':sum(v=='FAIL' for v in checks.values()),'actualKisCalls':0},indent=2))
    print(json.dumps({'passed':len(checks),'failed':0,'actualKisCalls':0}))
if __name__=='__main__':
    p=argparse.ArgumentParser();p.add_argument('--base',default='http://127.0.0.1:18088');p.add_argument('--output',type=Path,default=Path('artifacts/kis-readonly-results.json'));a=p.parse_args();run(a.base.rstrip('/'),a.output)
