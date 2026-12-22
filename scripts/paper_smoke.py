"""Exercise HTTP and independent InnoDB state on a disposable synthetic PAPER stack."""
import concurrent.futures as cf
import json,secrets,time,threading,subprocess,uuid
from urllib.request import urlopen,Request
from urllib.error import HTTPError
from paper_ci import sql, out as o, container, endpoint, record
from urllib.parse import urlsplit

base = endpoint()

checks={}
policy='STRICT_MARKET'
def is_quote():return policy=='QUOTE_SIMULATION'
def check(name,ok):
    record('quote-results.json' if is_quote() else 'paper-results.json', checks, name, ok)

def api(method,path,body=None,token=None,key=None):
    headers={'Content-Type':'application/json'}
    if token:headers['Authorization']='Bearer '+token
    if key:headers['Idempotency-Key']=key
    r=Request(base+'/api/'+path,data=None if body is None else json.dumps(body).encode(),headers=headers,method=method)
    try:
        with urlopen(r,timeout=45) as s:status=s.status;raw=s.read().decode()
    except HTTPError as e:status=e.code;raw=e.read().decode()
    try:return status,json.loads(raw)
    except ValueError:return status,raw
def user():
    login={'email':secrets.token_hex(8)+'@demo.invalid','password':secrets.token_hex(16)}
    assert api('POST','auth/signup',dict(login,nickname='Synthetic PAPER'))[0]==200
    s,t=api('POST','auth/login',login);assert s==200
    return login,t
def together(ops):
    barrier=threading.Barrier(len(ops))
    def go(f):barrier.wait(timeout=10);return f()
    with cf.ThreadPoolExecutor(max_workers=len(ops)) as pool:return list(pool.map(go,ops))
def issue(token):
    s,d=api('PUT','paper/account',token=token);assert s==200;return d['id']
def send(token,id,key,side='BUY',qty=1,**extra):
    return api('POST','paper/accounts/'+id+'/orders',dict({'symbol':'005930','side':side,'quantity':qty},**extra),token,key)
def account(token):return api('GET','paper/account',token=token)[1]
def quote(token):return api('GET','paper/quote?side=BUY',token=token)[1]
def state(id):
    uuid.UUID(id)
    return sql("SELECT cash,shares,cost_basis,realized,(SELECT COUNT(*) FROM paper_fills WHERE account_id=p.account_id) FROM paper_accounts p WHERE account_id='"+id+"'")
def set_market(t,state='NORMAL',ask=70000,bid=69900,mark=70000,size=100000,epoch='fixed',expect=None,opening=''):
    p=o/'controls/market.properties';tmp=p.with_suffix('.tmp')
    control=uuid.uuid4().hex
    tmp.write_text(f"control={control}\nopening={opening}\npolicy={policy}\nepoch={epoch}\nstate={state}\nask={ask}\nbid={bid}\nmark={mark}\nsize={size}\n")
    for i in range(40):
        try:tmp.replace(p);break
        except PermissionError:
            if i==39:raise
            time.sleep(.025)
    end=time.monotonic()+(25 if state=='STALE' else 7)
    while time.monotonic()<end:
        if api('GET','paper/fixture-control',token=t)[1].get('id')!=control:
            time.sleep(.08);continue
        q=quote(t);c=q['candidate']
        assert q['policy']==policy
        if expect is not None:
            if q['decision']==expect and q['available']==(expect=='AVAILABLE'):return
            time.sleep(.08);continue
        if state=='NORMAL':
            if q['decision']=='AVAILABLE' and c['price']==ask and c['availableQuantity']==size and int(account(t)['mark'])==mark:return
        elif state=='STALE':
            if c['reason']=='STALE':return
        elif state=='NO_DATA' and c['reason'] in ('NO_DATA','GENERATION'):return
        elif state=='GENERATION' and q['decision']=='SESSION_UNVERIFIED':return
        elif state in ('VI_UNCONFIRMED','PHASE_CONFLICT','STATUS_EXPIRED'):
            expected = 'SESSION_UNVERIFIED' if state=='STATUS_EXPIRED' else 'UNKNOWN'
            if q['decision']==expected and q['evidence']['state']=='UNKNOWN' and not q['available']:return
        elif state in ('AVAILABLE','OTHER',''):
            if q['evidence']['state']==state and q['decision']=='SESSION_UNVERIFIED' and not q['available']:return
        elif q['decision']==state and not q['available']:return
        time.sleep(.08)
    raise AssertionError('fixture did not reach '+state)
def main():
    login,t=user();other,t2=user()
    check('anonymous',api('GET','paper/account')[0]==401)
    check('explicit-issuance',api('GET','paper/account',token=t)[0]==404)
    ids=together([lambda:issue(t)]*6);a=ids[0];b=issue(t2)
    check('concurrent-issuance',len(set(ids))==1 and state(a)=='50000000\t0\t0\t0\t0' and a!=b)
    initial = 'PHASE_UNKNOWN' if is_quote() else 'NORMAL'
    opts = dict(state=initial,expect='AVAILABLE') if is_quote() else {}
    set_market(t,**opts)
    key='shared'
    check('first-buy',send(t,a,key,qty=100)[1]['gross']=='7000000')
    set_market(t,ask=72000,**opts)
    check('second-buy',send(t,a,'second',qty=100)[1]['price']=='72000')
    check('weighted-cost',account(t)['cost']=='14200000' and account(t)['average']=='71000')
    set_market(t,ask=75100,bid=75000,mark=74000,**opts)
    sold=send(t,a,'sell','SELL',80)[1]
    check('partial-position-sale',sold['disposedCost']=='5680000' and sold['realizedDelta']=='320000')
    if is_quote():
        check('attribution-on-fill', sold['source']=='SYNTHETIC' and sold['environment']=='SYNTHETIC' and
              sold['policy']==policy and sold['marketPhase']=='UNKNOWN' and sold['viState']=='UNKNOWN' and sold['availableQuantity']==100000)
    p=account(t);expected=dict(shares=120,cash='41800000',cost='8520000',average='71000',stockValue='8880000',realized='320000',unrealized='360000',totalAssets='50680000',totalPnl='680000',returnPercent='1.36')
    check('independent-ledger',all(p[k]==v for k,v in expected.items()))
    check('persisted-assets',state(a)=='41800000\t120\t8520000\t320000\t3')
    before=state(a)
    for name,data,expected_status in [('zero',dict(qty=0),400),('negative',dict(qty=-1),400),('fraction',dict(qty=1.5),400),
       ('quantity-overflow',dict(qty=2**31),400),('cash',dict(qty=10000),400),('shares',dict(side='SELL',qty=121),400),
       ('wrong-symbol',dict(symbol='D00001'),400),('client-price',dict(price=1),400),('environment-injection',dict(environment='DEMO'),400)]:
        check(name,send(t,a,name,**data)[0]==expected_status and state(a)==before)
    check('foreign-account',send(t2,a,'bad')[0]==404 and state(b)=='50000000\t0\t0\t0\t0')
    check('wrong-environment-account',send(t,'1','wrong-account')[0]==404)
    check('foreign-history',api('GET','paper/accounts/'+a+'/orders',token=t2)[0]==404)
    check('key-conflict',send(t,a,key,qty=99)[0]==409 and state(a)==before)
    check('same-key-replay',send(t,a,key,qty=100)[1]['price']=='70000' and state(a)==before)
    def snapshot():
        rows = sql("SELECT * FROM paper_fills WHERE account_id='"+a+"' ORDER BY fill_id")
        return state(a), rows

    original = snapshot()
    invalid = [0,1,-1,2,0.0,"0","1","buy","Sell"," BUY ","UNKNOWN","",None,True,False,[],{}]
    for i, direction in enumerate(invalid):
        result = send(t,a,'invalid-side',side=direction)
        check('strict-side-'+str(i), result[0]==400 and snapshot()==original)
    response = api('POST','paper/accounts/'+a+'/orders',{'symbol':'005930','quantity':1},t,'missing-side')
    check('missing-side',response[0]==400 and snapshot()==original)
    for status in ('AVAILABLE','OTHER','','VI','UNKNOWN'):
        if is_quote():set_market(t)
        set_market(t,state=status,expect=('VI' if status=='VI' else 'SESSION_UNVERIFIED') if is_quote() else None)
        check('blocked-session-'+(status or 'empty'),send(t,a,'session-retry')[0]==422 and snapshot()==original)
        check('confirmed-during-'+(status or 'empty'),send(t,a,key,qty=100)[1]['price']=='70000' and snapshot()==original)
    set_market(t)
    for status in (('PHASE_CONFLICT','STATUS_EXPIRED','UNKNOWN_HALT') if is_quote() else ('VI_UNCONFIRMED','PHASE_CONFLICT','STATUS_EXPIRED')):
        set_market(t,state=status,expect={'PHASE_CONFLICT':'AUCTION','STATUS_EXPIRED':'SESSION_UNVERIFIED','UNKNOWN_HALT':'UNKNOWN_HALT'}.get(status) if is_quote() else None)
        check('readiness-'+status, send(t,a,'readiness')[0]==422 and snapshot()==original)
        check('recover-'+status, send(t,a,key,qty=100)[1]['price']=='70000' and snapshot()==original)
        set_market(t)
    _,retry_token=user()
    retry_id=issue(retry_token)
    set_market(t,state='UNKNOWN',expect='SESSION_UNVERIFIED' if is_quote() else None)
    check('rejected-key-not-stored',send(retry_token,retry_id,'retry')[0]==422 and state(retry_id).endswith('\t0'))
    set_market(t)
    check('rejected-key-can-settle',send(retry_token,retry_id,'retry')[0]==200 and state(retry_id).endswith('\t1'))
    set_market(t,size=4)
    check('quote-size',send(t,a,'size',qty=5)[0]==422 and state(a)==before)
    for status in ('VI','UNKNOWN_DAY','HOLIDAY','OPENING_AUCTION','CLOSING_AUCTION','HALTED','UNKNOWN','DISCONNECTED','UNACKNOWLEDGED','GENERATION'):
        if is_quote():set_market(t)
        set_market(t,state=status,expect=({'HOLIDAY':'SESSION_UNVERIFIED','OPENING_AUCTION':'SESSION_UNVERIFIED','CLOSING_AUCTION':'SESSION_UNVERIFIED','UNKNOWN':'SESSION_UNVERIFIED','GENERATION':'SESSION_UNVERIFIED'}.get(status,status)) if is_quote() else None)
        check('reject-'+status,send(t,a,'state')[0]==422 and state(a)==before)
    set_market(t,state='NO_DATA',epoch='empty')
    p=account(t)
    check('no-data-and-no-valuation',send(t,a,'no-data')[0]==422 and state(a)==before and p['markStatus'] in ('GENERATION','UNAVAILABLE') and p['totalAssets'] is None)
    check('offline-replay',send(t,a,key,qty=100)[1]['price']=='70000')
    set_market(t)
    check('liquidate',send(t,a,'liquidate','SELL',120)[0]==200 and account(t)['cost']=='0' and account(t)['shares']==0)
    demo=lambda:api('POST','orders/buy',{'stockCode':'D00001','quantity':1},t,key)
    x=together([demo,lambda:send(t,a,'demo-parallel')])
    check('two-environments-same-user',all(s==200 for s,_ in x) and len(api('GET','orders',token=t)[1]['content'])==1)
    fills=together([lambda:send(t2,b,'parallel',qty=2)]*8)
    check('parallel-same-key',len({v['id'] for s,v in fills if s==200})==1 and all(s==200 for s,v in fills) and state(b)=='49860000\t2\t140000\t0\t1')
    _,t3=user();c=issue(t3)
    result=together([lambda:send(t3,c,'one',qty=600),lambda:send(t3,c,'two',qty=600)])
    check('concurrent-overdraft',sorted(s for s,_ in result)==[200,400] and state(c)=='8000000\t600\t42000000\t0\t1')
    result=together([lambda:send(t3,c,'s1','SELL',400),lambda:send(t3,c,'s2','SELL',400)])
    check('concurrent-oversell',sorted(s for s,_ in result)==[200,400] and state(c)=='35960000\t200\t14000000\t-40000\t2')
    result=together([lambda:send(t3,c,'mixed-buy',qty=1),lambda:send(t3,c,'mixed-sell','SELL',1)])
    check('concurrent-buy-sell',all(s==200 for s,_ in result) and state(c)=='35959900\t200\t14000000\t-40100\t4')
    result=together([lambda:send(t3,c,'across'),lambda:send(t2,b,'across')])
    check('concurrent-different-accounts',all(s==200 for s,_ in result) and state(c)=='35889900\t201\t14070000\t-40100\t5' and state(b)=='49790000\t3\t210000\t0\t2')
    for op,table,event in [('before-assets','paper_accounts','BEFORE UPDATE'),('after-assets','paper_accounts','AFTER UPDATE'),('before-fill','paper_fills','BEFORE INSERT'),('after-fill','paper_fills','AFTER INSERT')]:
        before=state(a)
        sql(f"CREATE TRIGGER paper_fault {event} ON {table} FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='paper fixture'")
        try:check('rollback-'+op,send(t,a,'rollback')[0]>=500 and state(a)==before)
        finally:sql('DROP TRIGGER paper_fault')
    check('rollback-retry',send(t,a,'rollback')[0]==200)
    def locked(name,change,expected,**kwargs):
        before=snapshot()
        proc=subprocess.Popen(['docker','exec','-i',container,'sh','-c','MYSQL_PWD="$MYSQL_ROOT_PASSWORD" exec mysql -uroot -NB --unbuffered allinone_demo'],stdin=subprocess.PIPE,stdout=subprocess.PIPE,text=True)
        try:
            proc.stdin.write("START TRANSACTION; SELECT account_id FROM paper_accounts WHERE account_id='"+a+"' FOR UPDATE;\n");proc.stdin.flush()
            assert proc.stdout.readline().strip()==a
            with cf.ThreadPoolExecutor(max_workers=1) as pool:
                job=pool.submit(send,t,a,name)
                try:
                    for i in range(30):
                        if int(sql('SELECT COUNT(*) FROM performance_schema.data_lock_waits')):break
                        time.sleep(.08)
                    else:raise AssertionError('no observed DB lock wait')
                    set_market(t,change,**kwargs)
                finally:
                    proc.stdin.write('COMMIT;\n');proc.stdin.flush()
                s,v=job.result(timeout=40)
            check('lock-wait-'+name,(s==200 and int(v['price'])==expected) if expected else (s==422 and snapshot()==before))
        finally:proc.stdin.close();proc.wait(timeout=8)
        set_market(t)
    if is_quote():
        locked('active-vi','VI',None,expect='VI')
        locked('changed-size','NORMAL',None,size=0,expect='MISSING_SIDE')
    locked('reserved-state','AVAILABLE',None,expect='SESSION_UNVERIFIED' if is_quote() else None)
    locked('unknown-state','UNKNOWN',None,expect='SESSION_UNVERIFIED' if is_quote() else None)
    if not is_quote():locked('vi-unconfirmed','VI_UNCONFIRMED',None)
    locked('changed-price','NORMAL',72000,ask=72000)
    locked('generation','GENERATION',None,epoch='next')
    locked('halt','HALTED',None);locked('expired','STALE',None)
    # The caller deliberately discards the first response, then looks up the persistent key.
    import http.client
    con=http.client.HTTPConnection('127.0.0.1',urlsplit(base).port,timeout=5)
    con.request('POST','/api/paper/accounts/'+a+'/orders',json.dumps(dict(symbol='005930',side='BUY',quantity=1)),{'Content-Type':'application/json','Authorization':'Bearer '+t,'Idempotency-Key':'lost'})
    # Wait for HTTP headers (transaction committed), drop socket before consuming any fill payload.
    reply=con.getresponse();assert reply.status==200
    con.close();reply.close()
    for _ in range(40):
        if api('GET','paper/accounts/'+a+'/orders/by-key?key=lost',token=t)[1]['outcome']=='CONFIRMED':break
        time.sleep(.1)
    recovered=api('GET','paper/accounts/'+a+'/orders/by-key?key=lost',token=t)[1]
    check('response-loss-recovery',recovered['outcome']=='CONFIRMED' and send(t,a,'lost')[1]==recovered['order'])
    check('unconfirmed-key',api('GET','paper/accounts/'+a+'/orders/by-key?key=notyet',token=t)[1]['outcome']=='NOT_FOUND_YET')
    if is_quote():
        set_market(t,state='VI',expect='VI')
        set_market(t,state='STALE')
        set_market(t,state='VI_UNCONFIRMED',epoch='again',expect='VI')
        blocked=state(a)
        check('vi-survives-expiry-reconnect',send(t,a,'held')[0]==422 and state(a)==blocked)
        check('replay-during-held-vi',send(t,a,'lost')[1]==recovered['order'] and state(a)==blocked)
    (o/('quote-restart.private.json' if is_quote() else 'restart-fixture.private.json')).write_text(json.dumps(dict(login=login,id=a,state=state(a),fill=recovered['order'])))
    print(len(checks),'independent checks PASS')
if __name__=='__main__':
    import sys
    if sys.argv[1:]==['--quote']:policy='QUOTE_SIMULATION'
    elif sys.argv[1:]:raise SystemExit('Expected --quote or no arguments')
    main()
