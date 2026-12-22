import json
from paper_ci import inspect
from paper_smoke import o,state,api,account,send,quote
d=json.loads((o/'restart-fixture.private.json').read_text())
s,t=api('POST','auth/login',d['login'])
assert s==200
a=d['id'];before=d['state']
results={}
def check(k,v):
    results[k]='PASS' if v else 'FAIL'
    (o/'paper-restart.json').write_text(json.dumps(results,indent=2))
    assert v,k
check('db-state-survived',state(a)==before)
check('same-account',account(t)['id']==a)
check('standard-mounts-removed',not inspect('backend')['Mounts'])
check('provider-off',quote(t)['decision']=='OFF')
check('no-test-chart',api('GET','paper/fixture-chart?code=005930&interval=1d',token=t)[0]==404)
check('valuation-unavailable',account(t)['mark'] is None and account(t)['totalAssets'] is None)
check('lookup-after-restart',api('GET','paper/accounts/'+a+'/orders/by-key?key=lost',token=t)[1]['order']==d['fill'])
check('confirmed-key-while-off',send(t,a,'lost')[1]==d['fill'])
check('new-order-rejected',send(t,a,'off-new')[0]==422)
check('replay-and-rejection-preserve-assets',state(a)==before)
print(len(results),'PASS')
